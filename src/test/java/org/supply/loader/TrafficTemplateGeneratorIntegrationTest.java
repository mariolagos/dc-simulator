
package org.supply.loader;

import org.junit.Test;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class TrafficTemplateGeneratorIntegrationTest {

    private static final double TOLERANCE_S = 1e-6;

    @Test
    public void expandWeTrafficTemplates() throws Exception {

        Path inputFile = Path.of(
                "D:/studies/dc-simulator-verifiering",
                "conf/WE/WE_traffic_input.xlsx"
        );

        assumeTrue(
                "WE traffic input not available",
                Files.isRegularFile(inputFile)
        );

        var input = new ExcelTrafficReader().read(inputFile);

        var catalog = BaLegCatalog.build(input);

        var generator = new TrafficTemplateGenerator();

        // -----------------------------------------------------
        // Run expansion
        // -----------------------------------------------------

        var runs = generator.expandRuns(input, catalog);

        assertEquals(4, runs.size());

        assertEquals(
                1038.500,
                runs.get("WE").durationS(),
                TOLERANCE_S
        );

        assertEquals(
                1062.065,
                runs.get("EW").durationS(),
                TOLERANCE_S
        );

        assertEquals(
                352.069,
                runs.get("CWCE").durationS(),
                TOLERANCE_S
        );

        assertEquals(
                389.700,
                runs.get("CECW").durationS(),
                TOLERANCE_S
        );

        assertEquals(
                550.0,
                runs.get("WE").stationDepartureS("C"),
                TOLERANCE_S
        );

        assertEquals(
                563.0,
                runs.get("EW").stationDepartureS("C"),
                TOLERANCE_S
        );

        assertEquals(
                193.0,
                runs.get("CWCE").stationDepartureS("C"),
                TOLERANCE_S
        );

        assertEquals(
                199.0,
                runs.get("CECW").stationDepartureS("C"),
                TOLERANCE_S
        );

        System.out.println();
        System.out.println("EXPANDED RUNS");
        System.out.println();

        for (var run : runs.values()) {

            System.out.printf(
                    Locale.ROOT,
                    "%s: duration=%.3f s%n",
                    run.id(),
                    run.durationS()
            );

            for (var leg : run.legs()) {

                System.out.printf(
                        Locale.ROOT,
                        "  %-18s dep=%10.3f arr=%10.3f%n",
                        leg.leg().id(),
                        leg.departureS(),
                        leg.arrivalS()
                );
            }
        }

        // -----------------------------------------------------
        // First-run synchronization from timetable
        // -----------------------------------------------------

        var synchronizations = Map.of(

                "t1",
                new TrafficTemplateGenerator.Synchronization(
                        "C", 21600
                ),

                "t2",
                new TrafficTemplateGenerator.Synchronization(
                        "C", 21900
                ),

                "t3",
                new TrafficTemplateGenerator.Synchronization(
                        "C", 21750
                ),

                "t4",
                new TrafficTemplateGenerator.Synchronization(
                        "C", 22050
                )
        );

        // -----------------------------------------------------
        // Template expansion
        // -----------------------------------------------------

        var templates = generator.expandTemplates(
                input,
                runs,
                synchronizations
        );

        assertEquals(4, templates.size());

        System.out.println();
        System.out.println("EXPANDED TEMPLATES");
        System.out.println();

        int totalLegs = 0;

        for (var template : templates.values()) {

            System.out.printf(
                    Locale.ROOT,
                    "%s: dep=%s arr=%s duration=%.3f s%n",
                    template.id(),
                    hms(template.departureS()),
                    hms(template.arrivalS()),
                    template.durationS()
            );

            for (var run : template.runs()) {

                System.out.printf(
                        Locale.ROOT,
                        "  %-8s dep=%s arr=%s C=%s%n",
                        run.run().id(),
                        hms(run.departureS()),
                        hms(run.arrivalS()),
                        hms(run.stationDepartureS("C"))
                );
            }

            for (var turnaround : template.turnarounds()) {

                System.out.printf(
                        Locale.ROOT,
                        "  Turnaround: %s actual=%.3f s "
                                + "required=%s valid=%s%n",
                        turnaround.strategy(),
                        turnaround.actualTimeS(),
                        turnaround.requiredTimeS(),
                        turnaround.isValid()
                );
            }

            System.out.println("  Relative leg departures:");

            for (var leg : template.relativeLegs()) {

                System.out.printf(
                        Locale.ROOT,
                        "    %-18s %s%n",
                        leg.leg().id(),
                        hms(leg.departureS())
                );

                totalLegs++;
            }

            assertTrue(
                    "Invalid template: " + template.id(),
                    template.isValid()
            );

            System.out.println();
        }

        assertEquals(24, totalLegs);

        // -----------------------------------------------------
        // Turnaround verification
        // -----------------------------------------------------

        assertEquals(
                300.000,
                turnaround(templates, "t1"),
                TOLERANCE_S
        );

        assertEquals(
                300.935,
                turnaround(templates, "t2"),
                TOLERANCE_S
        );

        assertEquals(
                391.931,
                turnaround(templates, "t3"),
                TOLERANCE_S
        );

        assertEquals(
                240.000,
                turnaround(templates, "t4"),
                TOLERANCE_S
        );

        assertEquals(
                23250.0,
                templates.get("t2").runs().get(1)
                        .stationDepartureS("C"),
                TOLERANCE_S
        );

        assertEquals(
                22500.0,
                templates.get("t3").runs().get(1)
                        .stationDepartureS("C"),
                TOLERANCE_S
        );

        System.out.println("TRAFFIC TEMPLATE GENERATION: PASS");
    }

    private static double turnaround(
            Map<String,
                    TrafficTemplateGenerator.ExpandedTemplate>
                    templates,
            String id
    ) {

        return templates.get(id)
                .turnarounds()
                .get(0)
                .actualTimeS();
    }

    private static String hms(double seconds) {

        String sign = seconds < 0 ? "-" : "";

        long millis = Math.round(
                Math.abs(seconds) * 1000.0
        );

        long hours = millis / 3600000;
        long minutes = (millis / 60000) % 60;
        long secs = (millis / 1000) % 60;
        long fraction = millis % 1000;

        return String.format(
                Locale.ROOT,
                "%s%02d:%02d:%02d.%03d",
                sign,
                hours,
                minutes,
                secs,
                fraction
        );
    }
}
