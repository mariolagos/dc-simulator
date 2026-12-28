
package org.supply.loader;

import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import com.typesafe.config.ConfigValueFactory;

import java.util.*;

public final class TrafficConfigWriter {

    public enum Mode {
        CHAINED,
        SPLIT
    }

    public Config build(
            Map<String, TrafficTemplateGenerator.ExpandedTemplate>
                    templates,
            Mode mode
    ) {

        Map<String, Object> result = new LinkedHashMap<>();

        for (var template : templates.values()) {

            switch (mode) {

                case CHAINED -> result.put(
                        template.id(),
                        createTemplate(template.relativeLegs())
                );

                case SPLIT -> {

                    int sequence = 0;

                    for (var run : template.runs()) {

                        String id = template.runs().size() == 1
                                ? template.id()
                                : template.id() + "-r" + (++sequence);

                        result.put(
                                id,
                                createTemplate(run.run().legs())
                        );
                    }
                }
            }
        }

        return ConfigFactory.empty().withValue(
                "dcsim.traffic.templates",
                ConfigValueFactory.fromMap(result)
        );
    }

    private Map<String, Object> createTemplate(
            List<TrafficTemplateGenerator.ScheduledLeg> legs
    ) {

        List<Map<String, Object>> result =
                new ArrayList<>();

        for (var scheduled : legs) {

            var leg = scheduled.leg();

            Map<String, Object> entry =
                    new LinkedHashMap<>();

            entry.put(
                    "run_excel",
                    leg.file().toString().replace('\\', '/')
            );

            entry.put(
                    "run_excel_sheet",
                    leg.sheet()
            );

            entry.put(
                    "departure",
                    formatTime(scheduled.departureS())
            );

            entry.put(
                    "motoring_and_auxiliaries_in_same_model",
                    leg.motoringAndAuxiliariesInSameModel()
            );

            entry.put(
                    "auxiliary_power_W",
                    leg.auxiliaryPowerW()
            );

            result.add(entry);
        }

        return Map.of("legs", result);
    }

    public static String formatTime(double seconds) {

        if (!Double.isFinite(seconds) || seconds < 0) {

            throw new IllegalArgumentException(
                    "Invalid departure time: " + seconds
            );
        }

        long rounded = Math.round(seconds);

        return String.format(
                Locale.ROOT,
                "%02d:%02d:%02d",
                rounded / 3600,
                (rounded / 60) % 60,
                rounded % 60
        );
    }
}
