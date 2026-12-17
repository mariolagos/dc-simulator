
package org.supply.loader;

import org.junit.Test;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Locale;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class TrafficInputIntegrationTest {

    @Test
    public void readWeTrafficInput() throws Exception {

        Path inputFile = Path.of(
                "D:/studies/dc-simulator-verifiering",
                "conf/WE/WE_traffic_input.xlsx"
        );

        assumeTrue(
                "WE traffic input not available",
                Files.isRegularFile(inputFile)
        );

        var input = new ExcelTrafficReader().read(inputFile);

        System.out.println();
        System.out.println("TRAFFIC INPUT");
        System.out.println("Input: " + inputFile);
        System.out.println();

        System.out.println("Addresses: " + input.addresses().size());
        System.out.println("Settings:  " + input.legSettings().size());
        System.out.println("Runs:      " + input.runs().size());
        System.out.println("Templates: " + input.templates().size());

        assertEquals(2, input.addresses().size());
        assertEquals(2, input.legSettings().size());
        assertEquals(4, input.runs().size());
        assertEquals(4, input.templates().size());

        System.out.println();
        System.out.println("RUNS");

        for (var run : input.runs().values()) {
            System.out.println(
                    run.id() + ": " + run.legIds()
            );
        }

        System.out.println();
        System.out.println("TEMPLATES");

        for (var template : input.templates().values()) {

            System.out.println(template.id());

            for (var run : template.runs()) {
                System.out.println("  " + run);
            }
        }

        var catalog = BaLegCatalog.build(input);

        assertEquals(8, catalog.size());

        System.out.println();
        System.out.println("BA LEG CATALOG");
        System.out.println("Legs: " + catalog.size());
        System.out.println();

        System.out.printf(
                "%-18s %12s %12s %12s %12s %10s%n",
                "Leg ID",
                "Departure",
                "First",
                "Last",
                "Duration",
                "Samples"
        );

        for (var leg : catalog.legs().values()) {

            System.out.printf(
                    Locale.ROOT,
                    "%-18s %12.3f %12.3f %12.3f %12.3f %10d%n",
                    leg.id(),
                    leg.sourceDepartureS(),
                    leg.firstSampleTimeS(),
                    leg.lastSampleTimeS(),
                    leg.durationS(),
                    leg.sampleCount()
            );

            assertTrue(leg.durationS() > 0);
        }

        int runLegReferences = 0;

        for (var run : input.runs().values()) {

            for (String legId : run.legIds()) {
                assertNotNull(catalog.get(legId));
                runLegReferences++;
            }
        }

        assertEquals(12, runLegReferences);

        int templateLegReferences = 0;

        for (var template : input.templates().values()) {

            for (var templateRun : template.runs()) {

                var run = input.runs().get(templateRun.runId());

                assertNotNull(run);

                templateLegReferences += run.legIds().size();
            }
        }

        assertEquals(24, templateLegReferences);

        System.out.println();
        System.out.println("Run leg references:      "
                + runLegReferences);
        System.out.println("Template leg references: "
                + templateLegReferences);

        System.out.println();
        System.out.println("TRAFFIC INPUT: PASS");
    }
}
