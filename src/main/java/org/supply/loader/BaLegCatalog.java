
package org.supply.loader;

import org.supply.domain.RunSource;
import org.supply.io.export.RunCsvFromExcel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

public final class BaLegCatalog {

    public record Leg(
            String id,
            String addressId,
            Path file,
            String sheet,
            boolean motoringAndAuxiliariesInSameModel,
            double auxiliaryPowerW,
            double sourceDepartureS,
            double firstSampleTimeS,
            double lastSampleTimeS,
            int sampleCount
    ) {

        public double durationS() {
            return lastSampleTimeS - firstSampleTimeS;
        }
    }

    private final Map<String, Leg> legs;

    private BaLegCatalog(Map<String, Leg> legs) {

        this.legs = Collections.unmodifiableMap(
                new LinkedHashMap<>(legs)
        );
    }

    // ---------------------------------------------------------
    // Public API
    // ---------------------------------------------------------

    public static BaLegCatalog build(
            ExcelTrafficReader.TrafficInput input
    ) throws Exception {

        Map<String, Leg> result = new LinkedHashMap<>();

        RunCsvFromExcel reader = new RunCsvFromExcel();

        for (ExcelTrafficReader.Address address
                : input.addresses().values()) {

            ExcelTrafficReader.LegSettings settings =
                    input.legSettings().get(address.id());

            if (settings == null) {
                throw new IllegalArgumentException(
                        "Missing leg settings for address: "
                                + address.id()
                );
            }

            List<Path> files = discoverFiles(address);

            for (Path file : files) {

                String legId = createLegId(address, file);

                if (result.containsKey(legId)) {
                    throw new IllegalArgumentException(
                            "Duplicate legId: " + legId
                    );
                }

                Leg leg = readLeg(
                        reader,
                        address,
                        settings,
                        file,
                        legId
                );

                result.put(legId, leg);
            }
        }

        BaLegCatalog catalog = new BaLegCatalog(result);

        catalog.validateReferences(input);

        return catalog;
    }

    public Map<String, Leg> legs() {
        return legs;
    }

    public Leg get(String legId) {

        Leg leg = legs.get(legId);

        if (leg == null) {
            throw new IllegalArgumentException(
                    "Unknown legId: " + legId
            );
        }

        return leg;
    }

    public int size() {
        return legs.size();
    }

    // ---------------------------------------------------------
    // BA file discovery
    // ---------------------------------------------------------

    private static List<Path> discoverFiles(
            ExcelTrafficReader.Address address
    ) throws IOException {

        Path folder = address.folder();

        if (!Files.isDirectory(folder)) {
            throw new IllegalArgumentException(
                    "Address " + address.id()
                            + ": folder does not exist: " + folder
            );
        }

        List<Path> files;

        try (Stream<Path> stream = Files.list(folder)) {

            files = stream
                    .filter(Files::isRegularFile)
                    .filter(file -> matches(address, file))
                    .sorted(Comparator.comparing(
                            file -> file.getFileName().toString()
                    ))
                    .toList();
        }

        if (files.isEmpty()) {
            throw new IllegalArgumentException(
                    "Address " + address.id()
                            + ": no BA files matching prefix '"
                            + address.prefix()
                            + "' in " + folder
            );
        }

        return files;
    }

    private static boolean matches(
            ExcelTrafficReader.Address address,
            Path file
    ) {

        String name = file.getFileName().toString();

        return !name.startsWith("~$")
                && name.startsWith(address.prefix())
                && name.toLowerCase(Locale.ROOT)
                        .endsWith(".xlsx");
    }

    private static String createLegId(
            ExcelTrafficReader.Address address,
            Path file
    ) {

        String name = file.getFileName().toString();

        String suffix = name.substring(
                address.prefix().length(),
                name.length() - ".xlsx".length()
        );

        if (suffix.isBlank() || suffix.contains(":")) {
            throw new IllegalArgumentException(
                    "Invalid leg suffix in file: " + file
            );
        }

        return address.id() + ":" + suffix;
    }

    // ---------------------------------------------------------
    // BA reading
    // ---------------------------------------------------------

    private static Leg readLeg(
            RunCsvFromExcel reader,
            ExcelTrafficReader.Address address,
            ExcelTrafficReader.LegSettings settings,
            Path file,
            String legId
    ) throws Exception {

        try {

            var result = reader.read(
                    RunSource.excel(file, address.sheet())
            );

            var samples = result.samples();

            if (samples.size() < 2) {
                throw new IllegalArgumentException(
                        "At least two BA samples are required"
                );
            }

            Double departure = result.relativeDepartureS();

            if (departure == null
                    || !Double.isFinite(departure)) {

                throw new IllegalArgumentException(
                        "Missing or invalid BA timetable departure"
                );
            }

            double previousTime = Double.NEGATIVE_INFINITY;

            for (var sample : samples) {

                double time = sample.timeS();

                if (!Double.isFinite(time)) {
                    throw new IllegalArgumentException(
                            "Non-finite sample time"
                    );
                }

                if (time <= previousTime) {
                    throw new IllegalArgumentException(
                            "BA sample times must be "
                                    + "strictly increasing"
                    );
                }

                if (!Double.isFinite(sample.positionM())
                        || !Double.isFinite(sample.powerW())) {

                    throw new IllegalArgumentException(
                            "Non-finite position or power"
                    );
                }

                previousTime = time;
            }

            double firstTime = samples.get(0).timeS();

            double lastTime =
                    samples.get(samples.size() - 1).timeS();

            return new Leg(
                    legId,
                    address.id(),
                    file.toAbsolutePath().normalize(),
                    address.sheet(),
                    settings.motoringAndAuxiliariesInSameModel(),
                    settings.auxiliaryPowerW(),
                    departure,
                    firstTime,
                    lastTime,
                    samples.size()
            );

        } catch (Exception ex) {

            throw new IllegalArgumentException(
                    "Cannot read BA leg " + legId
                            + " from " + file
                            + ", sheet " + address.sheet()
                            + ": " + ex.getMessage(),
                    ex
            );
        }
    }

    // ---------------------------------------------------------
    // Reference validation
    // ---------------------------------------------------------

    private void validateReferences(
            ExcelTrafficReader.TrafficInput input
    ) {

        for (ExcelTrafficReader.Run run
                : input.runs().values()) {

            for (String legId : run.legIds()) {

                if (!legs.containsKey(legId)) {
                    throw new IllegalArgumentException(
                            "Run " + run.id()
                                    + ": unknown legId " + legId
                    );
                }
            }
        }
    }
}
