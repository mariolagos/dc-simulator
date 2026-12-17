
package org.supply.app;

import com.typesafe.config.*;

import org.supply.loader.BaLegCatalog;
import org.supply.loader.ExcelTrafficReader;
import org.supply.loader.TrafficTemplateGenerator;
import org.supply.loader.TrafficConfigWriter;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public final class TrafficPreprocessor {

    public static void main(String[] args) throws Exception {

        if (args.length < 3 || args.length > 5) {

            throw new IllegalArgumentException(
                    "Usage: TrafficPreprocessor "
                            + "<input.xlsx> <traffic.conf> "
                            + "<output.conf> "
                            + "[--split] [--overwrite]"
            );
        }

        Path input = Path.of(args[0])
                .toAbsolutePath().normalize();

        Path trafficConf = Path.of(args[1])
                .toAbsolutePath().normalize();

        Path output = Path.of(args[2])
                .toAbsolutePath().normalize();

        boolean overwrite = false;

        TrafficConfigWriter.Mode mode =
                TrafficConfigWriter.Mode.CHAINED;

        for (int i = 3; i < args.length; i++) {

            switch (args[i]) {

                case "--overwrite" -> overwrite = true;

                case "--split" ->
                        mode = TrafficConfigWriter.Mode.SPLIT;

                default -> throw new IllegalArgumentException(
                        "Unknown argument: " + args[i]
                );
            }
        }

        checkOutput(input, output);
        checkOutput(trafficConf, output);

        if (Files.exists(output) && !overwrite) {

            throw new IllegalArgumentException(
                    "Output already exists: " + output
            );
        }

        // -----------------------------------------------------
        // Read traffic input
        // -----------------------------------------------------

        var trafficInput =
                new ExcelTrafficReader().read(input);

        var catalog =
                BaLegCatalog.build(trafficInput);

        // -----------------------------------------------------
        // Expand runs and templates
        // -----------------------------------------------------

        var generator =
                new TrafficTemplateGenerator();

        var runs = generator.expandRuns(
                trafficInput,
                catalog
        );

        var synchronizations =
                readSynchronizations(trafficConf);

        var templates = generator.expandTemplates(
                trafficInput,
                runs,
                synchronizations
        );

        // -----------------------------------------------------
        // Diagnostics
        // -----------------------------------------------------

        System.out.println("TRAFFIC PREPROCESSOR");
        System.out.println("Input: " + input);
        System.out.println("Timetable: " + trafficConf);
        System.out.println("Output: " + output);
        System.out.println("Mode: " + mode);

        System.out.println();

        System.out.println(
                "Addresses: " + trafficInput.addresses().size()
        );

        System.out.println(
                "Unique legs: " + catalog.size()
        );

        System.out.println(
                "Runs: " + runs.size()
        );

        System.out.println(
                "Templates: " + templates.size()
        );

        System.out.println();

        int errors = printDiagnostics(templates);

        // -----------------------------------------------------
        // Generate HOCON
        // -----------------------------------------------------

        Config config = new TrafficConfigWriter()
                .build(templates, mode);

        String content = config.root().render(
                ConfigRenderOptions.defaults()
                        .setJson(false)
                        .setFormatted(true)
                        .setComments(false)
                        .setOriginComments(false)
        );

        Files.createDirectories(output.getParent());

        if (overwrite) {

            Files.writeString(
                    output,
                    content + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
            );

        } else {

            Files.writeString(
                    output,
                    content + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
            );
        }

        System.out.println();
        System.out.println("Generated: " + output);

        if (errors == 0) {

            System.out.println(
                    "TRAFFIC PREPROCESSOR: PASS"
            );

        } else {

            System.out.println(
                    "TRAFFIC PREPROCESSOR: FAIL; errors="
                            + errors
            );

            System.exit(1);
        }
    }

    // ---------------------------------------------------------
    // Read existing timetable without generated includes
    // ---------------------------------------------------------

    private static Map<String,
            TrafficTemplateGenerator.Synchronization>
    readSynchronizations(Path file) {

        Config config = ConfigFactory.parseFile(
                file.toFile(),
                ConfigParseOptions.defaults()
                        .setAllowMissing(false)
                        .setIncluder(new IgnoreIncludes())
        );

        Config timetable = config.getConfig(
                "dcsim.traffic.timetable"
        );

        Config synchronization =
                timetable.getConfig("synchronization");

        String station =
                synchronization.getString("station");

        Map<String, String> templateByTrain =
                new LinkedHashMap<>();

        for (Config train : timetable.getConfigList("trains")) {

            templateByTrain.put(
                    train.getString("id"),
                    train.getString("template_id")
            );
        }

        Map<String,
                TrafficTemplateGenerator.Synchronization>
                result = new LinkedHashMap<>();

        for (Config train
                : synchronization.getConfigList("trains")) {

            String trainId = train.getString("id");

            String templateId =
                    templateByTrain.get(trainId);

            if (templateId == null) {

                throw new IllegalArgumentException(
                        "Unknown synchronization train: "
                                + trainId
                );
            }

            long departure = parseTime(
                    train.getString("first_departure")
            );

            var value =
                    new TrafficTemplateGenerator.Synchronization(
                            station,
                            departure
                    );

            var previous = result.putIfAbsent(
                    templateId,
                    value
            );

            if (previous != null
                    && !previous.equals(value)) {

                throw new IllegalArgumentException(
                        "Conflicting first departures for template "
                                + templateId
                );
            }
        }

        return result;
    }

    private static long parseTime(String value) {

        if (!value.matches("\\d+:\\d{2}:\\d{2}")) {

            throw new IllegalArgumentException(
                    "Invalid time: " + value
            );
        }

        String[] parts = value.split(":");

        long hours = Long.parseLong(parts[0]);
        long minutes = Long.parseLong(parts[1]);
        long seconds = Long.parseLong(parts[2]);

        if (minutes > 59 || seconds > 59) {

            throw new IllegalArgumentException(
                    "Invalid time: " + value
            );
        }

        return hours * 3600 + minutes * 60 + seconds;
    }

    // ---------------------------------------------------------
    // Diagnostics
    // ---------------------------------------------------------

    private static int printDiagnostics(
            Map<String,
                    TrafficTemplateGenerator.ExpandedTemplate>
                    templates
    ) {

        int errors = 0;

        for (var template : templates.values()) {

            System.out.println(
                    "Template: " + template.id()
            );

            int sequence = 0;

            for (var run : template.runs()) {

                sequence++;

                System.out.printf(
                        Locale.ROOT,
                        "  %s-r%d %-8s dep=%s arr=%s%n",
                        template.id(),
                        sequence,
                        run.run().id(),
                        TrafficConfigWriter.formatTime(
                                run.departureS()
                        ),
                        TrafficConfigWriter.formatTime(
                                run.arrivalS()
                        )
                );
            }

            for (var turnaround : template.turnarounds()) {

                boolean valid = turnaround.isValid();

                if (!valid) {
                    errors++;
                }

                System.out.printf(
                        Locale.ROOT,
                        "  Turnaround: %s actual=%.3f s "
                                + "required=%s %s%n",
                        turnaround.strategy(),
                        turnaround.actualTimeS(),
                        turnaround.requiredTimeS(),
                        valid ? "PASS" : "FAIL"
                );
            }
        }

        return errors;
    }

    private static void checkOutput(
            Path source,
            Path output
    ) throws Exception {

        if (source.equals(output)
                || (Files.exists(output)
                && Files.isSameFile(source, output))) {

            throw new IllegalArgumentException(
                    "Output must not overwrite input: "
                            + source
            );
        }
    }

    private static final class IgnoreIncludes
            implements ConfigIncluder {

        @Override
        public ConfigObject include(
                ConfigIncludeContext context,
                String what
        ) {

            return ConfigFactory.empty().root();
        }

        @Override
        public ConfigIncluder withFallback(
                ConfigIncluder fallback
        ) {

            return this;
        }
    }
}
