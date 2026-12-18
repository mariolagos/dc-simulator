package org.supply.report;

import com.typesafe.config.ConfigFactory;
import org.apache.poi.ss.usermodel.*;
import org.supply.loader.RunCsvInputFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Writes requested running energy, pre-departure dwell energy and DC differences per leg. */
public final class TrainLegGlobal {
    private static final String CONSUMED = "consumed energy [kWh]";
    private static final String REGENERATED = "regenerated energy [kWh]";
    private static final String NET = "net electric energy [kWh]";
    private static final String BEFORE_DEPARTURE = "requested energy before departure [kWh]";
    private static final String ACTUAL_BEFORE_DEPARTURE = "actual energy before departure [kWh]";
    private static final String REQUESTED_CONSUMED = "requested consumed energy [kWh]";
    private static final String DEV_CONSUMED = "dev consumed energy [kWh]";
    private static final String REQUESTED_REGENERATED = "requested regenerated energy [kWh]";
    private static final String DEV_REGENERATED = "dev regenerated energy [kWh]";
    private static final String REQUESTED_NET = "requested net electric energy [kWh]";
    private static final String ACTUAL_NET = "actual net electric energy [kWh]";
    private static final String SCHEMA = "requested-actual-v2";
    private static final String BA_SHEET = "BA Summaries";
    private static final List<String> ENERGY_COLUMNS = List.of(BEFORE_DEPARTURE,
            ACTUAL_BEFORE_DEPARTURE, REQUESTED_CONSUMED, DEV_CONSUMED,
            REQUESTED_REGENERATED, DEV_REGENERATED, REQUESTED_NET, ACTUAL_NET);
    private static final double POSITION_TOLERANCE_M = 2.0;
    private static final double DURATION_TOLERANCE_S = 2.0;
    private static final double J_PER_KWH = 3_600_000.0;

    private TrainLegGlobal() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            throw new IllegalArgumentException(
                    "Usage: TrainLegGlobal <global.xlsx> <longtable.csv> <output.xlsx>"
                            + " <calcType> [sampleInterval_s; default 1] [--study-conf <path>]"
                            + " [--profile-prefix <prefix>] [--verbose true|false]");
        }
        int index = 4;
        double sampleInterval = 1.0;
        if (index < args.length && !args[index].startsWith("--")) {
            sampleInterval = Double.parseDouble(args[index++]);
        }
        Path studyConf = null;
        String profilePrefix = null;
        Boolean verbose = null;
        while (index < args.length) {
            String option = args[index++];
            if (index >= args.length) {
                throw new IllegalArgumentException("Missing value for " + option);
            }
            String value = args[index++];
            switch (option) {
                case "--study-conf" -> {
                    if (studyConf != null) throw new IllegalArgumentException("Duplicate " + option);
                    studyConf = Path.of(value).toAbsolutePath().normalize();
                }
                case "--profile-prefix" -> {
                    if (profilePrefix != null || value.isBlank()) {
                        throw new IllegalArgumentException("Supply one nonblank profile prefix");
                    }
                    profilePrefix = value.strip();
                }
                case "--verbose" -> {
                    if (verbose != null || !("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value))) {
                        throw new IllegalArgumentException("Supply --verbose once with true or false");
                    }
                    verbose = Boolean.parseBoolean(value);
                }
                default -> throw new IllegalArgumentException("Unknown option: " + option);
            }
        }
        if (profilePrefix != null && studyConf == null) {
            throw new IllegalArgumentException("--profile-prefix requires --study-conf");
        }
        Map<String, List<TrainGlobal.Leg>> plan = null;
        if (studyConf != null) {
            Path conf = studyConf;
            var config = ConfigFactory.parseFile(conf.toFile()).resolve().getConfig("dcsim");
            var input = new RunCsvInputFactory().build(config, conf);
            plan = TrainGlobal.collectLegs(input, new HashSet<>(input.trainIds()));
        }
        write(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]), args[3], sampleInterval, plan, profilePrefix, Boolean.TRUE.equals(verbose));
    }

    public static void write(Path source, Path longtable, Path output, String calcType,
                             double sampleInterval) throws IOException {
        write(source, longtable, output, calcType, sampleInterval, null, null);
    }

    static void write(Path source, Path longtable, Path output, String calcType,
                      double sampleInterval, Map<String, List<TrainGlobal.Leg>> plan, String profilePrefix)
            throws IOException {
        write(source, longtable, output, calcType, sampleInterval, plan, profilePrefix, false);
    }

    private static void write(Path source, Path longtable, Path output, String calcType,
                              double sampleInterval, Map<String, List<TrainGlobal.Leg>> plan,
                              String profilePrefix, boolean verbose) throws IOException {
        if (!Double.isFinite(sampleInterval) || sampleInterval <= 0 || calcType.isBlank()) {
            throw new IllegalArgumentException("Supply a calculation type and positive sample interval");
        }
        Path destination = output.toAbsolutePath().normalize();
        if (source.toAbsolutePath().normalize().equals(destination)
                || longtable.toAbsolutePath().normalize().equals(destination)
                || (Files.exists(destination) && (Files.isSameFile(source, destination)
                || Files.isSameFile(longtable, destination)))) {
            throw new IllegalArgumentException("Use a separate output workbook");
        }

        Map<String, NavigableMap<Double, Tick>> ticks = readTrainTicks(longtable);
        List<Passage> passages = new ArrayList<>();
        if (plan == null) {
            ticks.forEach((train, samples) -> collectPassages(train, samples, sampleInterval, passages));
        }
        boolean existing = Files.exists(destination);
        try (var original = readWorkbook(source);
             var prior = existing ? readWorkbook(destination) : null;
             var result = readWorkbook(source)) {
            Sheet sourceSheet = summaries(original);
            if (prior != null) verifySource(sourceSheet, summaries(prior), prior.getSheet(BA_SHEET));
            Sheet sheet = buildSummary(result, sourceSheet, prior);
            int updated = update(sheet, calcType, passages, plan, ticks, sampleInterval, profilePrefix, verbose);
            if (updated == 0) throw new IllegalArgumentException(
                    "No complete matching legs for " + calcType
                            + "; INPUT p_req_W and RESULT p_W with full running coverage are required");
            writeEnergyBasis(result, prior, calcType, sampleInterval);
            save(result, destination);
            System.out.printf("Updated %d leg(s) for %s%n", updated, calcType);
        }
    }

    private static void writeEnergyBasis(Workbook book, Workbook prior, String calcType, double interval) {
        ValueCopier copier = new ValueCopier();
        Sheet old = prior == null ? null : prior.getSheet("DC energy basis");
        if (book.getSheet("DC energy basis") != null)
            book.removeSheetAt(book.getSheetIndex("DC energy basis"));
        Sheet sheet = book.createSheet("DC energy basis");
        String[] names = {"calc type", "running energy signal", "before departure", "sample interval [s]", "schema", "deviation convention", "net energy"};
        Row h = sheet.createRow(0);
        for (int i = 0; i < names.length; i++) h.createCell(i).setCellValue(names[i]);
        int rowIndex = 1;
        if (old != null && isCurrentSchema(prior)) {
            for (Row row : old) {
                if (row.getRowNum() == 0 || calcType.strip().equalsIgnoreCase(value(row, 0).strip())) continue;
                Row copied = sheet.createRow(rowIndex++);
                for (int i = 0; i < names.length; i++) copier.copy(row.getCell(i), copied.createCell(i));
            }
        }
        Row row = sheet.createRow(rowIndex);
        row.createCell(0).setCellValue(calcType);
        row.createCell(1).setCellValue("INPUT p_req_W and RESULT p_W; independently split positive/negative, integrated over the same profile leg");
        row.createCell(2).setCellValue("Separate complete preceding dwell, requested and actual; blank when unavailable; first leg has no preceding arrival");
        row.createCell(3).setCellValue(interval);
        row.createCell(4).setCellValue(SCHEMA);
        row.createCell(5).setCellValue("Requested minus actual, separately for consumed and signed regenerated running energy");
        row.createCell(6).setCellValue("Requested = requested dwell + requested consumed + requested regenerated; actual = actual dwell + requested consumed - dev consumed + requested regenerated - dev regenerated. Blank if the corresponding dwell is unknown.");
        for (int i = 0; i < names.length; i++) sheet.setColumnWidth(i, (i == 0 ? 14 : 60) * 256);
        book.setForceFormulaRecalculation(true);
    }

    private static boolean isCurrentSchema(Workbook book) {
        Sheet basis = book.getSheet("DC energy basis");
        if (basis == null) return false;
        for (Row row : basis) if (SCHEMA.equals(value(row, 4))) return true;
        return false;
    }

    /** Keep source BA data separate; never label untouched BA energies as requested DC values. */
    private static Sheet buildSummary(Workbook result, Sheet source, Workbook prior) {
        ValueCopier copier = new ValueCopier();
        Row sourceHeader = header(source);
        List<String> names = new ArrayList<>();
        boolean energyInserted = false;
        for (Cell cell : sourceHeader) {
            String name = cell.toString().strip();
            if (name.equalsIgnoreCase(CONSUMED)) {
                names.addAll(ENERGY_COLUMNS.subList(0, 6)); energyInserted = true;
            } else if (name.equalsIgnoreCase(NET)) {
                names.add(REQUESTED_NET); names.add(ACTUAL_NET);
            } else if (!name.equalsIgnoreCase(REGENERATED)) names.add(outputName(name));
        }
        if (!energyInserted) throw new IllegalArgumentException("Source must be the original RunExcel global workbook, not a DC output");
        if (!names.contains(REQUESTED_NET)) { names.add(REQUESTED_NET); names.add(ACTUAL_NET); }
        int sheetIndex = result.getSheetIndex("Summaries");
        result.removeSheetAt(sheetIndex);
        Sheet sheet = result.createSheet("Summaries");
        result.setSheetOrder("Summaries", sheetIndex);
        if (result.getSheet(BA_SHEET) != null) result.removeSheetAt(result.getSheetIndex(BA_SHEET));
        Sheet ba = result.createSheet(BA_SHEET);
        Row h = sheet.createRow(0), bh = ba.createRow(0);
        for (int i = 0; i < names.size(); i++) h.createCell(i).setCellValue(names.get(i));
        for (Cell c : sourceHeader) copier.copy(c, bh.createCell(c.getColumnIndex()));
        Sheet previous = prior != null && isCurrentSchema(prior) ? summaries(prior) : null;
        Row previousHeader = previous == null ? null : header(previous);
        if (prior != null && previous == null) System.err.println(
                "Migrating legacy output: old BA/difference values are not reused under the new energy schema; rerun each required calculation type.");
        for (int offset = 1; offset <= source.getLastRowNum() - sourceHeader.getRowNum(); offset++) {
            Row input = source.getRow(sourceHeader.getRowNum() + offset);
            if (input == null) continue;
            Row row = sheet.createRow(offset), bar = ba.createRow(offset);
            row.setHeight(input.getHeight());
            Row previousRow = previous == null ? null : previous.getRow(previousHeader.getRowNum() + offset);
            for (Cell c : input) copier.copy(c, bar.createCell(c.getColumnIndex()));
            for (int col = 0; col < names.size(); col++) {
                String name = names.get(col);
                Cell cell = row.createCell(col);
                if (ENERGY_COLUMNS.contains(name)) {
                    if (previousRow != null) copier.copy(previousRow.getCell(column(previousHeader, name)), cell);
                } else {
                    String originalName = name.startsWith("BA ") ? name.substring(3) : name;
                    copier.copy(input.getCell(column(sourceHeader, originalName)), cell);
                }
            }
        }
        CellStyle energyStyle = result.createCellStyle();
        energyStyle.setDataFormat(result.createDataFormat().getFormat("0.000000"));
        for (int col = 0; col < names.size(); col++) {
            String name = names.get(col);
            sheet.setColumnWidth(col, Math.min(60, Math.max(12, name.length() + 2)) * 256);
            if (ENERGY_COLUMNS.contains(name)) for (Row row : sheet)
                if (row.getRowNum() > 0) row.getCell(col, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK).setCellStyle(energyStyle);
        }
        sheet.createFreezePane(0, 1);
        ba.createFreezePane(0, 1);
        for (int i = 0; i < sourceHeader.getLastCellNum(); i++)
            ba.setColumnWidth(i, Math.min(60, Math.max(12, value(sourceHeader, i).length() + 2)) * 256);
        return sheet;
    }

    private static String outputName(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "mechanical energy [kwh]", "cost [sek]", "consumed fuel [l]" -> "BA " + name;
            default -> name;
        };
    }

    /** Copy cached values and reuse styles; formulas must not shift with the new columns. */
    private static final class ValueCopier {
        private final Map<Workbook, Map<Short, CellStyle>> styles = new IdentityHashMap<>();
        void copy(Cell from, Cell to) {
            if (from == null) return;
            CellType type = from.getCellType() == CellType.FORMULA
                    ? from.getCachedFormulaResultType() : from.getCellType();
            switch (type) {
                case NUMERIC -> to.setCellValue(from.getNumericCellValue());
                case STRING -> to.setCellValue(from.getStringCellValue());
                case BOOLEAN -> to.setCellValue(from.getBooleanCellValue());
                case ERROR -> to.setCellErrorValue(from.getErrorCellValue());
                default -> to.setBlank();
            }
            CellStyle style = styles.computeIfAbsent(from.getSheet().getWorkbook(), k -> new HashMap<>())
                    .computeIfAbsent(from.getCellStyle().getIndex(), k -> {
                        CellStyle cloned = to.getSheet().getWorkbook().createCellStyle();
                        cloned.cloneStyleFrom(from.getCellStyle());
                        return cloned;
                    });
            to.setCellStyle(style);
        }
    }

    private static Workbook readWorkbook(Path path) throws IOException {
        try (var stream = Files.newInputStream(path)) {
            return new XSSFWorkbook(stream);
        }
    }

    private static Sheet summaries(Workbook book) {
        Sheet sheet = book.getSheet("Summaries");
        if (sheet == null) throw new IllegalArgumentException("Missing Summaries sheet");
        header(sheet);
        return sheet;
    }

    /** RunExcel workbooks may contain a manually added summary above the table. */
    private static Row header(Sheet sheet) {
        Row found = null;
        for (Row row : sheet) {
            if (hasColumn(row, "calc type") && hasColumn(row, "train")
                    && hasColumn(row, "from") && hasColumn(row, "to")
                    && ((hasColumn(row, CONSUMED) && hasColumn(row, REGENERATED))
                    || (hasColumn(row, REQUESTED_CONSUMED) && hasColumn(row, REQUESTED_REGENERATED)))) {
                if (found != null) throw new IllegalArgumentException("Multiple Summaries table headers");
                found = row;
            }
        }
        if (found == null) throw new IllegalArgumentException(
                "Missing Summaries header with calc type, train, from, to and energy columns");
        return found;
    }

    private static int column(Row header, String name) {
        for (Cell cell : header) {
            if (name.equalsIgnoreCase(cell.toString().strip())) {
                return cell.getColumnIndex();
            }
        }
        throw new IllegalArgumentException("Missing column: " + name);
    }

    private static boolean hasColumn(Row header, String name) {
        for (Cell cell : header) if (name.equalsIgnoreCase(cell.toString().strip())) return true;
        return false;
    }

    private static void verifySource(Sheet source, Sheet target, Sheet baSnapshot) {
        // New outputs retain the complete original data table, including original BA energies.
        Sheet reference = baSnapshot == null ? target : baSnapshot;
        Row inputHeader = header(source), out = header(reference);
        if (source.getLastRowNum() - inputHeader.getRowNum() != reference.getLastRowNum() - out.getRowNum())
            throw new IllegalArgumentException("Output workbook does not match the RunExcel source row count");
        for (Cell h : inputHeader) {
            String name = h.toString().strip();
            if (baSnapshot == null && (name.equalsIgnoreCase(CONSUMED)
                    || name.equalsIgnoreCase(REGENERATED) || name.equalsIgnoreCase(NET))) continue;
            int outputColumn = column(out, name);
            for (int offset = 1; offset <= source.getLastRowNum() - inputHeader.getRowNum(); offset++) {
                if (!sourceValue(source.getRow(inputHeader.getRowNum() + offset), h.getColumnIndex())
                        .equals(sourceValue(reference.getRow(out.getRowNum() + offset), outputColumn)))
                    throw new IllegalArgumentException("Output differs from source at data row " + offset + ", column " + name);
            }
        }
    }

    private static String sourceValue(Row row, int column) {
        Cell c = row == null ? null : row.getCell(column);
        if (c == null) return "";
        CellType type = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        return switch (type) {
            case NUMERIC -> Double.toString(c.getNumericCellValue());
            case STRING -> c.getStringCellValue();
            case BOOLEAN -> Boolean.toString(c.getBooleanCellValue());
            case ERROR -> "ERROR:" + c.getErrorCellValue();
            default -> "";
        };
    }

    private static String value(Row row, int column) {
        Cell cell = row == null ? null : row.getCell(column);
        return cell == null ? "" : cell.toString();
    }

    private static double number(Row row, int column) {
        Cell cell = row.getCell(column);
        if (cell != null && cell.getCellType() == CellType.NUMERIC) {
            return cell.getNumericCellValue();
        }
        return Double.parseDouble(value(row, column));
    }

    private static int update(Sheet sheet, String calcType, List<Passage> passages,
                              Map<String, List<TrainGlobal.Leg>> plan,
                              Map<String, NavigableMap<Double, Tick>> ticks, double interval, String profilePrefix, boolean verbose) {
        Row header = header(sheet);
        int calc = column(header, "calc type");
        int train = column(header, "train");
        int from = column(header, "from");
        int to = column(header, "to");
        int start = column(header, "start position [m]");
        int end = column(header, "end position [m]");
        int duration = column(header, "achieved end time [s]");
        int consumed = column(header, DEV_CONSUMED);
        int regenerated = column(header, DEV_REGENERATED);
        int requestedConsumed = column(header, REQUESTED_CONSUMED);
        int requestedRegenerated = column(header, REQUESTED_REGENERATED);
        int beforeDeparture = column(header, BEFORE_DEPARTURE);
        int updated = 0;
        for (Row row : sheet) {
            if (row.getRowNum() <= header.getRowNum() || !calcType.strip().equalsIgnoreCase(value(row, calc).strip())) {
                continue;
            }
            String pattern = new DataFormatter(Locale.ROOT).formatCellValue(row.getCell(train)).strip();
            double startM = number(row, start);
            double endM = number(row, end);
            double durationS = number(row, duration);
            MatchDiagnostics diagnostics = new MatchDiagnostics();
            Optional<Passage> match = plan != null
                    ? plannedPassage(plan, ticks, pattern, value(row, from), value(row, to), calcType, interval, profilePrefix, diagnostics)
                    : passages.stream()
                    .filter(p -> p.matches(pattern, startM, endM, durationS))
                    .min(Comparator.comparing(Passage::endsBeforeStop)
                            .thenComparingDouble(Passage::startS)
                            .thenComparing(Passage::train));
            if (match.isEmpty()) {
                // Never leave BA energy masquerading as requested DC energy on an unmatched row.
                for (String name : ENERGY_COLUMNS) row.getCell(column(header, name)).setBlank();
                System.err.printf("No complete match for row %d (%s %s to %s)%n",
                        row.getRowNum() + 1, pattern, value(row, from), value(row, to));
                if (plan != null) {
                    diagnostics.printReason();
                    if (verbose) diagnostics.print();
                    else System.err.println("Use --verbose true for detailed matching diagnostics.");
                }
                continue;
            }
            Passage p = match.get();
            row.getCell(requestedConsumed).setCellValue(p.requestedConsumedJ / J_PER_KWH);
            row.getCell(requestedRegenerated).setCellValue(p.requestedRegeneratedJ / J_PER_KWH);
            setEnergy(row, beforeDeparture, p.dwell == null ? null : p.dwell.requestedJ);
            setEnergy(row, column(header, ACTUAL_BEFORE_DEPARTURE), p.dwell == null ? null : p.dwell.actualJ);
            if (p.dwell == null || p.dwell.requestedJ == null || p.dwell.actualJ == null)
                System.err.printf("Row %d: incomplete pre-departure coverage; unknown dwell and total-net cells remain blank%n", row.getRowNum() + 1);
            row.getCell(consumed).setCellValue(p.devConsumedJ() / J_PER_KWH);
            row.getCell(regenerated).setCellValue(p.devRegeneratedJ() / J_PER_KWH);
            setEnergy(row, column(header, REQUESTED_NET), p.dwell == null || p.dwell.requestedJ == null
                    ? null : p.requestedConsumedJ + p.requestedRegeneratedJ + p.dwell.requestedJ);
            setEnergy(row, column(header, ACTUAL_NET), p.dwell == null || p.dwell.actualJ == null
                    ? null : p.actualConsumedJ + p.actualRegeneratedJ + p.dwell.actualJ);
            System.out.printf(Locale.ROOT, "Row %d: %s %.3f to %.3f s%n",
                    row.getRowNum() + 1, p.train, p.startS, p.endS);
            if (p.endsBeforeStop) {
                System.out.printf(Locale.ROOT,
                        "  Terminal sample accepted: %.3f s before profile end, %.3f m from endpoint%n",
                        durationS - (p.endS - p.startS), Math.abs(endM - p.endM));
            }
            updated++;
        }
        return updated;
    }

    private static void setEnergy(Row row, int column, Double joules) {
        Cell cell = row.getCell(column, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
        if (joules == null) cell.setBlank(); else cell.setCellValue(joules / J_PER_KWH);
    }

    private static Map<String, NavigableMap<Double, Tick>> readTrainTicks(Path file) throws IOException {
        Map<String, NavigableMap<Double, Tick>> trains = new HashMap<>();
        try (var reader = Files.newBufferedReader(file)) {
            String expected = "time_s,project,scenario,base_hash,object_type,object_id,signal,value,unit,stage,iter,note";
            if (!expected.equals(reader.readLine())) {
                throw new IllegalArgumentException("Unexpected longtable header");
            }
            String line;
            while ((line = reader.readLine()) != null) {
                // The free-text note is the final field and may contain commas.
                String[] fields = line.split(",", 12);
                if (fields.length != 12) {
                    throw new IllegalArgumentException("Invalid longtable row: " + line);
                }
                if (fields[0].isEmpty() || !"TRAIN".equals(fields[4])) continue;
                String signal = fields[6];
                String stage = fields[9];
                boolean selected = switch (signal) {
                    case "p_W" -> "RESULT".equals(stage);
                    case "electric_route_id", "electric_route_position_m", "speed_mps", "p_req_W" -> "INPUT".equals(stage);
                    default -> false;
                };
                if (!selected) continue;
                double time = finite(fields[0]);
                Tick tick = trains.computeIfAbsent(fields[5], ignored -> new TreeMap<>())
                        .computeIfAbsent(time, ignored -> new Tick());
                tick.set(signal, fields[7]);
            }
        }

        return trains;
    }

    private static Optional<Passage> plannedPassage(
            Map<String, List<TrainGlobal.Leg>> plan, Map<String, NavigableMap<Double, Tick>> ticks,
            String sourceTrain, String from, String to, String calcType, double interval,
            String profilePrefix, MatchDiagnostics diagnostics) {
        Passage best = null;
        TrainGlobal.Profile matchedProfile = null;
        String prefix = profilePrefix == null ? sourceTrain + "_" : profilePrefix;
        diagnostics.requiredPrefix = prefix;
        for (var entry : plan.entrySet()) {
            for (TrainGlobal.Leg leg : entry.getValue()) {
                TrainGlobal.Profile profile = leg.profile();
                String filename = profile.file().getFileName().toString();
                diagnostics.examined++;
                if (!filename.regionMatches(true, 0, prefix, 0, prefix.length())) {
                    diagnostics.rejectedFilenames.add(filename);
                    diagnostics.reject("PREFIX_MISMATCH");
                    continue;
                }
                if (!leg.from().strip().equalsIgnoreCase(from.strip())) {
                    diagnostics.reject("FROM_MISMATCH");
                    continue;
                }
                if (!leg.to().strip().equalsIgnoreCase(to.strip())) {
                    diagnostics.reject("TO_MISMATCH");
                    continue;
                }
                if (!matchesSheet(calcType.strip(), profile.sheet())) {
                    diagnostics.reject("SHEET_MISMATCH");
                    continue;
                }
                diagnostics.profileMatches++;
                if (matchedProfile != null && !matchedProfile.equals(profile)) {
                    throw new IllegalArgumentException("Ambiguous profiles for " + sourceTrain + " " + from + " to " + to);
                }
                matchedProfile = profile;
                Passage candidate = integrateLeg(entry.getKey(), leg, ticks.get(entry.getKey()), interval, diagnostics);
                if (candidate != null) {
                    Double dwellStart = null;
                    for (TrainGlobal.Leg previous : entry.getValue()) {
                        if (previous.endS() <= leg.startS()
                                && previous.to().strip().equalsIgnoreCase(leg.from().strip())
                                && (dwellStart == null || previous.endS() > dwellStart))
                            dwellStart = previous.endS();
                    }
                    candidate = candidate.withBeforeDeparture(dwellStart == null ? null
                            : integrateDwell(ticks.get(entry.getKey()), dwellStart, leg.startS(), leg.route(), interval));
                }
                if (candidate != null && (best == null
                        || (candidate.hasCompleteDwell() && !best.hasCompleteDwell())
                        || ((candidate.hasCompleteDwell()) == (best.hasCompleteDwell())
                        && (candidate.startS < best.startS
                        || (candidate.startS == best.startS && candidate.train.compareTo(best.train) < 0))))) {
                    best = candidate;
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean matchesSheet(String calcType, String sheet) {
        return calcType.equalsIgnoreCase(sheet)
                || ("Follow".equalsIgnoreCase(calcType) && "followCalc_".equalsIgnoreCase(sheet));
    }

    private static final class MatchDiagnostics {
        String requiredPrefix;
        final Set<String> rejectedFilenames = new TreeSet<>();
        int examined;
        int profileMatches;
        final Map<String, Integer> rejected = new LinkedHashMap<>();

        Passage reject(String reason) {
            rejected.merge(reason, 1, Integer::sum);
            return null;
        }

        void printReason() {
            if (examined > 0 && rejected.getOrDefault("PREFIX_MISMATCH", 0) == examined) {
                System.err.println("Reason: No BA profile matches the required filename prefix.");
                System.err.println("Required prefix: " + requiredPrefix);
                System.err.println("Available BA filenames (up to 10): "
                        + rejectedFilenames.stream().limit(10).toList());
                System.err.println("Check --profile-prefix (include the underscore explicitly if required).");
            }
        }

        void print() {
            System.err.println("LEG MATCH DIAGNOSTICS (first rejection per planned leg)");
            System.err.println("PLANNED_LEGS=" + examined);
            System.err.println("PROFILE_MATCHES=" + profileMatches);
            rejected.forEach((reason, count) -> System.err.println(reason + "=" + count));
            System.err.println("COMPLETE_MATCHES=0");
        }
    }

    static Passage integrateLeg(String train, TrainGlobal.Leg leg,
                                NavigableMap<Double, Tick> samples, double interval) {
        return integrateLeg(train, leg, samples, interval, new MatchDiagnostics());
    }

    private static Passage integrateLeg(String train, TrainGlobal.Leg leg,
                                NavigableMap<Double, Tick> samples, double interval,
                                MatchDiagnostics diagnostics) {
        if (samples == null || samples.isEmpty()) return diagnostics.reject("NO_SAMPLES");
        if (samples.floorKey(leg.startS()) == null) return diagnostics.reject("START_NOT_COVERED");
        if (samples.lastKey() < leg.endS() - TrainGlobal.ARRIVAL_TIME_TOLERANCE_S)
            return diagnostics.reject("END_NOT_COVERED");
        Double endSample = samples.ceilingKey(leg.endS());
        double availableEnd = endSample != null ? endSample : samples.lastKey();
        double end = Math.min(leg.endS(), availableEnd);
        if (end <= leg.startS()) return diagnostics.reject("INVALID_TIME_BOUNDS");

        double previous = samples.floorKey(leg.startS());
        double actualConsumed = 0, actualRegenerated = 0, requestedConsumed = 0, requestedRegenerated = 0;
        for (var entry : samples.subMap(previous, false, availableEnd, true).entrySet()) {
            double time = entry.getKey();
            Tick tick = entry.getValue();
            if (Math.abs(time - previous - interval) > Math.max(1e-8, interval * 1e-6))
                return diagnostics.reject("SAMPLE_INTERVAL_MISMATCH");
            if (tick.actualW == null) return diagnostics.reject("MISSING_ACTUAL_POWER");
            if (tick.requestedW == null) return diagnostics.reject("MISSING_REQUESTED_POWER");
            if (!leg.route().equalsIgnoreCase(tick.route)) return diagnostics.reject("ROUTE_MISMATCH");
            double dt = Math.min(time, end) - Math.max(previous, leg.startS());
            actualConsumed += Math.max(tick.actualW, 0) * dt;
            actualRegenerated += Math.min(tick.actualW, 0) * dt;
            requestedConsumed += Math.max(tick.requestedW, 0) * dt;
            requestedRegenerated += Math.min(tick.requestedW, 0) * dt;
            previous = time;
        }
        return new Passage(train, leg.route(), leg.startS(), end, 0, 0, requestedConsumed, requestedRegenerated,
                actualConsumed, actualRegenerated, null, false);
    }

    /** Validate standstill strictly inside the dwell; integrate its full time bounds. */
    static Dwell integrateDwell(NavigableMap<Double, Tick> samples, double start, double end,
                                String route, double interval) {
        if (!Double.isFinite(start) || !Double.isFinite(end) || end < start
                || !Double.isFinite(interval) || interval <= 0) {
            throw new IllegalArgumentException("Invalid dwell time bounds or sample interval");
        }
        if (start == end) return new Dwell(0.0, 0.0);
        if (samples == null || samples.isEmpty()) return null;

        // Arrival/departure samples may still/already have a nonzero speed.
        // Only strictly interior samples establish and validate standstill.
        NavigableMap<Double, Tick> interior = samples.subMap(start, false, end, false);
        if (interior.isEmpty()) {
            System.err.printf(Locale.ROOT,
                    "Dwell %.6f to %.6f s: no interior sample; dwell energy unavailable%n", start, end);
            return null;
        }
        Tick reference = interior.firstEntry().getValue();
        if (reference.position == null) return null;
        for (Tick tick : interior.values()) {
            if (!route.equalsIgnoreCase(tick.route)
                    || tick.speed == null || tick.speed != 0 || tick.position == null
                    || Math.abs(tick.position - reference.position) > POSITION_TOLERANCE_M) return null;
        }

        Double floor = samples.floorKey(start), ceiling = samples.ceilingKey(end);
        if (floor == null || ceiling == null) return null;
        double previous = floor, requested = 0, actual = 0;
        boolean requestedCovered = true, actualCovered = true;
        // Retain the running-energy right-endpoint convention and clip the
        // boundary intervals. Do not shorten the energy interval to the interior.
        for (var entry : samples.subMap(floor, false, ceiling, true).entrySet()) {
            Tick tick = entry.getValue();
            double time = entry.getKey();
            if (Math.abs(time - previous - interval) > Math.max(1e-8, interval * 1e-6)
                    || !route.equalsIgnoreCase(tick.route)) return null;
            double dt = Math.min(time, end) - Math.max(previous, start);
            if (tick.requestedW == null) requestedCovered = false; else requested += tick.requestedW * dt;
            if (tick.actualW == null) actualCovered = false; else actual += tick.actualW * dt;
            previous = time;
        }
        return new Dwell(requestedCovered ? requested : null, actualCovered ? actual : null);
    }

    private static void collectPassages(String train, NavigableMap<Double, Tick> ticks,
                                        double interval, List<Passage> passages) {
        Map.Entry<Double, Tick> departure = null;
        double previous = Double.NaN;
        boolean moving = false;
        boolean covered = true;
        double actualConsumed = 0;
        double actualRegenerated = 0;
        double requestedConsumed = 0, requestedRegenerated = 0;
        double lastTime = ticks.lastKey();
        for (var entry : ticks.entrySet()) {
            Tick tick = entry.getValue();
            double time = entry.getKey();
            double dt = time - previous;
            previous = time;
            if (departure != null) {
                covered &= Math.abs(dt - interval) <= Math.max(1e-8, interval * 1e-6)
                        && tick.actualW != null && tick.requestedW != null && tick.speed != null
                        && departure.getValue().route.equalsIgnoreCase(tick.route);
                if (covered) {
                    actualConsumed += Math.max(tick.actualW, 0) * dt;
                    actualRegenerated += Math.min(tick.actualW, 0) * dt;
                    requestedConsumed += Math.max(tick.requestedW, 0) * dt;
                    requestedRegenerated += Math.min(tick.requestedW, 0) * dt;
                }
            }
            boolean stopped = tick.speed != null && tick.speed == 0;
            // A run may end between export ticks, before a zero-speed sample is written.
            boolean terminalSample = time == lastTime;
            if ((stopped || terminalSample) && departure != null && covered
                    && (moving || !stopped) && tick.position != null) {
                passages.add(new Passage(train, tick.route, departure.getKey(), time,
                        departure.getValue().position, tick.position, requestedConsumed, requestedRegenerated,
                        actualConsumed, actualRegenerated, null, !stopped));
            }
            if (!stopped) {
                moving = true;
                continue;
            }
            departure = tick.route != null && tick.position != null ? entry : null;
            moving = false;
            covered = true;
            actualConsumed = 0;
            actualRegenerated = 0;
            requestedConsumed = 0;
            requestedRegenerated = 0;
        }
    }

    private static double finite(String value) {
        double number = Double.parseDouble(value);
        if (!Double.isFinite(number)) {
            throw new IllegalArgumentException("Non-finite longtable value: " + value);
        }
        return number;
    }

    private static void save(Workbook book, Path destination) throws IOException {
        Path parent = destination.getParent();
        Files.createDirectories(parent);
        Path temp = Files.createTempFile(parent, "train-leg-global-", ".xlsx");
        try {
            try (var stream = Files.newOutputStream(temp)) {
                book.write(stream);
            }
            try {
                Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    record Dwell(Double requestedJ, Double actualJ) { }

    record Passage(String train, String route, double startS, double endS,
                   double startM, double endM, double requestedConsumedJ, double requestedRegeneratedJ,
                   double actualConsumedJ, double actualRegeneratedJ, Dwell dwell, boolean endsBeforeStop) {
        double devConsumedJ() { return requestedConsumedJ - actualConsumedJ; }
        double devRegeneratedJ() { return requestedRegeneratedJ - actualRegeneratedJ; }
        boolean hasCompleteDwell() { return dwell != null && dwell.requestedJ != null && dwell.actualJ != null; }
        Passage withBeforeDeparture(Dwell energy) {
            return new Passage(train, route, startS, endS, startM, endM, requestedConsumedJ, requestedRegeneratedJ,
                    actualConsumedJ, actualRegeneratedJ, energy, endsBeforeStop);
        }
        boolean matches(String pattern, double expectedStartM, double expectedEndM, double durationS) {
            double remainingS = durationS - (endS - startS);
            return (route.equalsIgnoreCase(pattern) || train.equalsIgnoreCase(pattern)
                    || train.regionMatches(true, 0, pattern + "-", 0, pattern.length() + 1))
                    && Math.abs(startM - expectedStartM) <= POSITION_TOLERANCE_M
                    && Math.abs(endM - expectedEndM) <= POSITION_TOLERANCE_M
                    && Math.abs(remainingS) <= DURATION_TOLERANCE_S
                    && (!endsBeforeStop || remainingS >= 0);
        }
    }

    static final class Tick {
        String route;
        Double position;
        Double speed;
        Double actualW;
        Double requestedW;

        void set(String signal, String value) {
            switch (signal) {
                case "electric_route_id" -> route = once(route, value);
                case "electric_route_position_m" -> position = once(position, finite(value));
                case "speed_mps" -> speed = once(speed, finite(value));
                case "p_req_W" -> requestedW = once(requestedW, finite(value));
                case "p_W" -> actualW = once(actualW, finite(value));
                default -> throw new IllegalArgumentException("Unexpected signal: " + signal);
            }
        }

        private static <T> T once(T previous, T value) {
            if (previous != null) {
                throw new IllegalArgumentException("Duplicate longtable signal at one train timestep");
            }
            return value;
        }
    }
}
