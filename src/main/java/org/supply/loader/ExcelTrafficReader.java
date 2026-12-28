
package org.supply.loader;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class ExcelTrafficReader {

    public enum TurnaroundStrategy {
        FIXED,
        SYNCHRONIZED
    }

    public record Address(
            String id,
            Path folder,
            String prefix,
            String sheet
    ) {}

    public record LegSettings(
            String address,
            boolean motoringAndAuxiliariesInSameModel,
            double auxiliaryPowerW
    ) {}

    public record Run(
            String id,
            List<String> legIds
    ) {}

    public record TemplateRun(
            String runId,
            TurnaroundStrategy turnaroundStrategy,
            Long turnaroundTimeS,
            String stationId,
            Long synchronizationTimeS
    ) {}

    public record Template(
            String id,
            List<TemplateRun> runs
    ) {}

    public record TrafficInput(
            Map<String, Address> addresses,
            Map<String, LegSettings> legSettings,
            Map<String, Run> runs,
            Map<String, Template> templates
    ) {}

    public TrafficInput read(Path input) throws IOException {

        Path file = input.toAbsolutePath().normalize();

        try (InputStream stream = Files.newInputStream(file);
             Workbook workbook = new XSSFWorkbook(stream)) {

            FormulaEvaluator evaluator =
                    workbook.getCreationHelper()
                            .createFormulaEvaluator();

            Map<String, Address> addresses =
                    readAddresses(workbook, evaluator, file.getParent());

            Map<String, LegSettings> legSettings =
                    readLegSettings(workbook, evaluator, addresses);

            Map<String, Run> runs =
                    readRuns(workbook, evaluator, legSettings);
            runs.putAll(readTrips(workbook, evaluator, runs));

            Map<String, Template> templates =
                    readTemplates(workbook, evaluator, runs);

            return new TrafficInput(
                    immutableMap(addresses),
                    immutableMap(legSettings),
                    immutableMap(runs),
                    immutableMap(templates)
            );
        }
    }

    // ---------------------------------------------------------
    // Addresses
    // ---------------------------------------------------------

    private Map<String, Address> readAddresses(
            Workbook workbook,
            FormulaEvaluator evaluator,
            Path baseDirectory
    ) {

        Map<String, Address> result = new LinkedHashMap<>();

        for (ExcelRow row : rows(
                workbook, evaluator, "addresses",
                "id", "folder", "prefix", "sheet")) {

            String id = row.required("id");

            if (id.contains(":")) {
                throw row.error(
                        "Address id must not contain ':'"
                );
            }

            Path folder = Path.of(row.required("folder"));

            if (!folder.isAbsolute()) {
                folder = baseDirectory.resolve(folder);
            }

            Address address = new Address(
                    id,
                    folder.normalize(),
                    row.required("prefix"),
                    row.required("sheet")
            );

            putUnique(result, id, address, row);
        }

        return result;
    }

    // ---------------------------------------------------------
    // Leg settings
    // ---------------------------------------------------------

    private Map<String, LegSettings> readLegSettings(
            Workbook workbook,
            FormulaEvaluator evaluator,
            Map<String, Address> addresses
    ) {

        Map<String, LegSettings> result = new LinkedHashMap<>();

        for (ExcelRow row : rows(
                workbook, evaluator, "legs",
                "address",
                "motoring_and_auxiliaries_in_same_model",
                "auxiliary_power_W")) {

            String address = row.required("address");

            if (!addresses.containsKey(address)) {
                throw row.error("Unknown address: " + address);
            }

            double auxiliaryPower =
                    row.number("auxiliary_power_W");

            if (auxiliaryPower < 0.0) {
                throw row.error(
                        "auxiliary_power_W must be non-negative"
                );
            }

            LegSettings settings = new LegSettings(
                    address,
                    row.bool(
                        "motoring_and_auxiliaries_in_same_model"
                    ),
                    auxiliaryPower
            );

            putUnique(result, address, settings, row);
        }

        for (String address : addresses.keySet()) {
            if (!result.containsKey(address)) {
                throw new IllegalArgumentException(
                        "Missing leg settings for address: "
                                + address
                );
            }
        }

        return result;
    }

    // ---------------------------------------------------------
    // Runs
    // ---------------------------------------------------------

    private Map<String, Run> readRuns(
            Workbook workbook,
            FormulaEvaluator evaluator,
            Map<String, LegSettings> legSettings
    ) {

        Map<String, TreeMap<Integer, String>> grouped =
                new LinkedHashMap<>();

        for (ExcelRow row : rows(
                workbook, evaluator, "runs",
                "id", "sequence", "legId")) {

            String id = row.required("id");
            int sequence = row.sequence();
            String legId = row.required("legId");

            int separator = legId.indexOf(':');

            if (separator <= 0
                    || separator == legId.length() - 1
                    || separator != legId.lastIndexOf(':')) {

                throw row.error("Invalid legId: " + legId);
            }

            String address = legId.substring(0, separator);

            if (!legSettings.containsKey(address)) {
                throw row.error(
                        "Unknown leg address: " + address
                );
            }

            TreeMap<Integer, String> entries =
                    grouped.computeIfAbsent(
                            id, key -> new TreeMap<>()
                    );

            putUnique(entries, sequence, legId, row);
        }

        Map<String, Run> result = new LinkedHashMap<>();

        grouped.forEach((id, entries) ->
                result.put(
                        id,
                        new Run(id, ordered(id, entries))
                )
        );

        return result;
    }

    private Map<String, Run> readTrips(
            Workbook workbook,
            FormulaEvaluator evaluator,
            Map<String, Run> runs
    ) {
        if (workbook.getSheet("trips") == null) {
            return Collections.emptyMap();
        }

        Map<String, TreeMap<Integer, Run>> grouped = new LinkedHashMap<>();

        for (ExcelRow row : rows(
                workbook, evaluator, "trips",
                "id", "sequence", "runId")) {
            String id = row.required("id");
            if (runs.containsKey(id)) {
                throw row.error("Trip ID is already defined in runs: " + id);
            }

            String runId = row.required("runId");
            Run run = runs.get(runId);
            if (run == null) {
                throw row.error("Unknown runId in trip " + id + ": " + runId);
            }

            TreeMap<Integer, Run> entries =
                    grouped.computeIfAbsent(id, key -> new TreeMap<>());
            putUnique(entries, row.sequence(), run, row);
        }

        Map<String, Run> trips = new LinkedHashMap<>();
        grouped.forEach((id, entries) -> {
            List<String> legIds = new ArrayList<>();
            for (Run run : ordered("Trip " + id, entries)) {
                legIds.addAll(run.legIds());
            }
            trips.put(id, new Run(id, List.copyOf(legIds)));
        });
        return trips;
    }

    // ---------------------------------------------------------
    // Templates
    // ---------------------------------------------------------

    private Map<String, Template> readTemplates(
            Workbook workbook,
            FormulaEvaluator evaluator,
            Map<String, Run> runs
    ) {

        Map<String, TreeMap<Integer, TemplateRun>> grouped =
                new LinkedHashMap<>();

        for (ExcelRow row : rows(
                workbook, evaluator, "templates",
                "id", "sequence", "runId",
                "turnaroundStrategy",
                "turnaroundTime_hms",
                "stationId",
                "synchronizationTime_hms")) {

            String id = row.required("id");
            int sequence = row.sequence();
            String runId = row.required("runId");

            if (!runs.containsKey(runId)) {
                throw row.error("Unknown runId: " + runId);
            }

            String strategyText =
                    row.optional("turnaroundStrategy");

            Long turnaroundTime =
                    row.timeSeconds("turnaroundTime_hms");

            String stationId = row.optional("stationId");

            Long synchronizationTime =
                    row.timeSeconds("synchronizationTime_hms");

            TurnaroundStrategy strategy = null;

            if (sequence == 1) {

                if (strategyText != null
                        || turnaroundTime != null
                        || stationId != null
                        || synchronizationTime != null) {

                    throw row.error(
                            "First run must not define turnaround"
                    );
                }

            } else {

                if (strategyText == null) {
                    throw row.error(
                            "Missing turnaroundStrategy"
                    );
                }

                try {
                    strategy = TurnaroundStrategy.valueOf(
                            strategyText.toUpperCase(Locale.ROOT)
                    );
                } catch (IllegalArgumentException ex) {
                    throw row.error(
                            "Unknown turnaroundStrategy: "
                                    + strategyText
                    );
                }

                if (strategy == TurnaroundStrategy.FIXED) {

                    if (turnaroundTime == null) {
                        throw row.error(
                                "FIXED requires turnaroundTime_hms"
                        );
                    }

                    if (stationId != null
                            || synchronizationTime != null) {

                        throw row.error(
                                "FIXED must not define synchronization"
                        );
                    }

                } else {

                    if (stationId == null
                            || synchronizationTime == null) {

                        throw row.error(
                                "SYNCHRONIZED requires stationId "
                                + "and synchronizationTime_hms"
                        );
                    }
                }
            }

            TemplateRun templateRun = new TemplateRun(
                    runId,
                    strategy,
                    turnaroundTime,
                    stationId,
                    synchronizationTime
            );

            TreeMap<Integer, TemplateRun> entries =
                    grouped.computeIfAbsent(
                            id, key -> new TreeMap<>()
                    );

            putUnique(entries, sequence, templateRun, row);
        }

        Map<String, Template> result = new LinkedHashMap<>();

        grouped.forEach((id, entries) ->
                result.put(
                        id,
                        new Template(id, ordered(id, entries))
                )
        );

        return result;
    }

    // ---------------------------------------------------------
    // General validation
    // ---------------------------------------------------------

    private static <K, V> void putUnique(
            Map<K, V> map,
            K key,
            V value,
            ExcelRow row
    ) {

        if (map.putIfAbsent(key, value) != null) {
            throw row.error("Duplicate key: " + key);
        }
    }

    private static <T> List<T> ordered(
            String id,
            TreeMap<Integer, T> entries
    ) {

        int expected = 1;

        for (int sequence : entries.keySet()) {

            if (sequence != expected) {
                throw new IllegalArgumentException(
                        id + ": expected sequence "
                                + expected + ", found " + sequence
                );
            }

            expected++;
        }

        return List.copyOf(entries.values());
    }

    private static <K, V> Map<K, V> immutableMap(
            Map<K, V> map
    ) {
        return Collections.unmodifiableMap(
                new LinkedHashMap<>(map)
        );
    }

    // ---------------------------------------------------------
    // Excel helpers
    // ---------------------------------------------------------

    private static List<ExcelRow> rows(
            Workbook workbook,
            FormulaEvaluator evaluator,
            String sheetName,
            String... requiredColumns
    ) {

        Sheet sheet = workbook.getSheet(sheetName);

        if (sheet == null) {
            throw new IllegalArgumentException(
                    "Missing Excel sheet: " + sheetName
            );
        }

        Row header = sheet.getRow(0);

        if (header == null) {
            throw new IllegalArgumentException(
                    "Missing header in sheet: " + sheetName
            );
        }

        DataFormatter formatter =
                new DataFormatter(Locale.ROOT);

        Map<String, Integer> columns = new LinkedHashMap<>();

        for (Cell cell : header) {

            String name = formatter.formatCellValue(
                    cell, evaluator
            ).trim();

            if (!name.isEmpty()) {

                if (columns.putIfAbsent(
                        name, cell.getColumnIndex()) != null) {

                    throw new IllegalArgumentException(
                            sheetName
                                    + ": duplicate column " + name
                    );
                }
            }
        }

        for (String column : requiredColumns) {

            if (!columns.containsKey(column)) {
                throw new IllegalArgumentException(
                        sheetName + ": missing column " + column
                );
            }
        }

        List<ExcelRow> result = new ArrayList<>();

        for (int index = 1;
             index <= sheet.getLastRowNum();
             index++) {

            Row row = sheet.getRow(index);

            if (row == null) {
                continue;
            }

            ExcelRow excelRow = new ExcelRow(
                    sheetName, row, columns,
                    formatter, evaluator
            );

            boolean empty = true;

            for (String column : requiredColumns) {
                if (excelRow.optional(column) != null) {
                    empty = false;
                    break;
                }
            }

            if (!empty) {
                result.add(excelRow);
            }
        }

        if (result.isEmpty()) {
            throw new IllegalArgumentException(
                    "No data in sheet: " + sheetName
            );
        }

        return result;
    }

    private record ExcelRow(
            String sheet,
            Row row,
            Map<String, Integer> columns,
            DataFormatter formatter,
            FormulaEvaluator evaluator
    ) {

        private Cell cell(String column) {
            return row.getCell(columns.get(column));
        }

        String optional(String column) {

            Cell cell = cell(column);

            if (cell == null) {
                return null;
            }

            String value = formatter.formatCellValue(
                    cell, evaluator
            ).trim();

            return value.isEmpty() ? null : value;
        }

        String required(String column) {

            String value = optional(column);

            if (value == null) {
                throw error("Missing value: " + column);
            }

            return value;
        }

        double number(String column) {

            String value = required(column);
            CellValue evaluated = evaluator.evaluate(cell(column));

            double result;

            try {
                result = evaluated != null
                        && evaluated.getCellType() == CellType.NUMERIC
                        ? evaluated.getNumberValue()
                        : Double.parseDouble(value);

            } catch (NumberFormatException ex) {
                throw error("Invalid number in " + column);
            }

            if (!Double.isFinite(result)) {
                throw error("Non-finite number in " + column);
            }

            return result;
        }

        int sequence() {

            double value = number("sequence");

            if (value < 1
                    || value > Integer.MAX_VALUE
                    || value != Math.rint(value)) {

                throw error(
                        "sequence must be a positive integer"
                );
            }

            return (int) value;
        }

        boolean bool(String column) {

            String value = required(column);

            if ("true".equalsIgnoreCase(value)) {
                return true;
            }

            if ("false".equalsIgnoreCase(value)) {
                return false;
            }

            throw error("Invalid boolean in " + column);
        }

        Long timeSeconds(String column) {

            String text = optional(column);

            if (text == null) {
                return null;
            }

            CellValue value = evaluator.evaluate(cell(column));

            if (value != null
                    && value.getCellType() == CellType.NUMERIC) {

                double seconds =
                        value.getNumberValue() * 86400.0;

                if (!Double.isFinite(seconds)
                        || seconds < 0
                        || seconds >= Long.MAX_VALUE
                        || Math.abs(seconds - Math.rint(seconds))
                                > 1e-6) {

                    throw error("Invalid time in " + column);
                }

                return Math.round(seconds);
            }

            if (!text.matches("\\d+:\\d{2}:\\d{2}")) {
                throw error(
                        "Expected hh:mm:ss in " + column
                );
            }

            String[] parts = text.split(":");

            try {
                long hours = Long.parseLong(parts[0]);
                long minutes = Long.parseLong(parts[1]);
                long seconds = Long.parseLong(parts[2]);

                if (minutes > 59 || seconds > 59) {
                    throw error("Invalid time in " + column);
                }

                return Math.addExact(
                        Math.multiplyExact(hours, 3600L),
                        minutes * 60L + seconds
                );

            } catch (NumberFormatException | ArithmeticException ex) {
                throw error("Invalid time in " + column);
            }
        }

        IllegalArgumentException error(String message) {

            return new IllegalArgumentException(
                    sheet + ", row "
                            + (row.getRowNum() + 1)
                            + ": " + message
            );
        }
    }
}
