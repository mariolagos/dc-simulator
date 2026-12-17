
package org.supply.loader;

import java.util.*;

public final class TrafficTemplateGenerator {

    private static final double EPSILON_S = 1e-6;

    // ---------------------------------------------------------
    // Data model
    // ---------------------------------------------------------

    public record ScheduledLeg(
            BaLegCatalog.Leg leg,
            double departureS
    ) {

        public double arrivalS() {
            return departureS + leg.durationS();
        }
    }

    public record ExpandedRun(
            String id,
            List<ScheduledLeg> legs
    ) {

        public double durationS() {
            return legs.get(legs.size() - 1).arrivalS();
        }

        public double stationDepartureS(String stationId) {

            Double departure = null;

            for (ScheduledLeg leg : legs) {

                String id = leg.leg().id();

                String suffix =
                        id.substring(id.indexOf(':') + 1);

                int separator = suffix.indexOf('-');

                if (separator <= 0) {
                    throw new IllegalArgumentException(
                            "Cannot identify stations in leg: " + id
                    );
                }

                String origin =
                        suffix.substring(0, separator);

                if (origin.equals(stationId)) {

                    if (departure != null) {
                        throw new IllegalArgumentException(
                                "Run " + this.id
                                        + ": ambiguous departure from "
                                        + stationId
                        );
                    }

                    departure = leg.departureS();
                }
            }

            if (departure == null) {
                throw new IllegalArgumentException(
                        "Run " + id
                                + ": no departure from station "
                                + stationId
                );
            }

            return departure;
        }
    }

    public record Synchronization(
            String stationId,
            double departureS
    ) {}

    public record ScheduledRun(
            ExpandedRun run,
            double departureS
    ) {

        public double arrivalS() {
            return departureS + run.durationS();
        }

        public double stationDepartureS(String stationId) {
            return departureS
                    + run.stationDepartureS(stationId);
        }

        public List<ScheduledLeg> legs() {

            List<ScheduledLeg> result = new ArrayList<>();

            for (ScheduledLeg leg : run.legs()) {

                result.add(new ScheduledLeg(
                        leg.leg(),
                        departureS + leg.departureS()
                ));
            }

            return List.copyOf(result);
        }
    }

    public record Turnaround(
            String templateId,
            int runSequence,
            String previousRunId,
            String nextRunId,
            ExcelTrafficReader.TurnaroundStrategy strategy,
            double actualTimeS,
            Long requiredTimeS
    ) {

        public boolean isNegative() {
            return actualTimeS < -EPSILON_S;
        }

        public boolean isValid() {

            if (isNegative()) {
                return false;
            }

            return requiredTimeS == null
                    || actualTimeS + EPSILON_S >= requiredTimeS;
        }
    }

    public record ExpandedTemplate(
            String id,
            List<ScheduledRun> runs,
            List<Turnaround> turnarounds
    ) {

        public double departureS() {
            return runs.get(0).departureS();
        }

        public double arrivalS() {
            return runs.get(runs.size() - 1).arrivalS();
        }

        public double durationS() {
            return arrivalS() - departureS();
        }

        public boolean isValid() {
            return turnarounds.stream()
                    .allMatch(Turnaround::isValid);
        }

        public List<ScheduledLeg> relativeLegs() {

            double origin = departureS();

            List<ScheduledLeg> result = new ArrayList<>();

            for (ScheduledRun run : runs) {

                for (ScheduledLeg leg : run.legs()) {

                    result.add(new ScheduledLeg(
                            leg.leg(),
                            leg.departureS() - origin
                    ));
                }
            }

            return List.copyOf(result);
        }
    }

    // ---------------------------------------------------------
    // Run expansion
    // ---------------------------------------------------------

    public Map<String, ExpandedRun> expandRuns(
            ExcelTrafficReader.TrafficInput input,
            BaLegCatalog catalog
    ) {

        Map<String, ExpandedRun> result =
                new LinkedHashMap<>();

        for (ExcelTrafficReader.Run run
                : input.runs().values()) {

            result.put(
                    run.id(),
                    expandRun(run, catalog)
            );
        }

        return Collections.unmodifiableMap(result);
    }

    private ExpandedRun expandRun(
            ExcelTrafficReader.Run run,
            BaLegCatalog catalog
    ) {

        if (run.legIds().isEmpty()) {
            throw new IllegalArgumentException(
                    "Run has no legs: " + run.id()
            );
        }

        double origin = catalog.get(
                run.legIds().get(0)
        ).sourceDepartureS();

        List<ScheduledLeg> legs = new ArrayList<>();

        double previousArrival =
                Double.NEGATIVE_INFINITY;

        for (String legId : run.legIds()) {

            BaLegCatalog.Leg leg = catalog.get(legId);

            double departure =
                    leg.sourceDepartureS() - origin;

            if (departure < -EPSILON_S) {

                throw new IllegalArgumentException(
                        "Run " + run.id()
                                + ": negative relative departure "
                                + "for leg " + legId
                );
            }

            if (departure + EPSILON_S < previousArrival) {

                throw new IllegalArgumentException(
                        "Run " + run.id()
                                + ": overlapping leg " + legId
                                + ", departure=" + departure
                                + ", previous arrival="
                                + previousArrival
                );
            }

            ScheduledLeg scheduled =
                    new ScheduledLeg(leg, departure);

            legs.add(scheduled);

            previousArrival = scheduled.arrivalS();
        }

        return new ExpandedRun(
                run.id(),
                List.copyOf(legs)
        );
    }

    // ---------------------------------------------------------
    // Template expansion
    // ---------------------------------------------------------

    public Map<String, ExpandedTemplate> expandTemplates(
            ExcelTrafficReader.TrafficInput input,
            Map<String, ExpandedRun> runs,
            Map<String, Synchronization> synchronizations
    ) {

        Map<String, ExpandedTemplate> result =
                new LinkedHashMap<>();

        for (ExcelTrafficReader.Template template
                : input.templates().values()) {

            Synchronization synchronization =
                    synchronizations.get(template.id());

            if (synchronization == null) {

                throw new IllegalArgumentException(
                        "Missing first-run synchronization "
                                + "for template " + template.id()
                );
            }

            result.put(
                    template.id(),
                    expandTemplate(
                            template,
                            runs,
                            synchronization
                    )
            );
        }

        return Collections.unmodifiableMap(result);
    }

    private ExpandedTemplate expandTemplate(
            ExcelTrafficReader.Template template,
            Map<String, ExpandedRun> runs,
            Synchronization synchronization
    ) {

        List<ScheduledRun> scheduledRuns =
                new ArrayList<>();

        List<Turnaround> turnarounds =
                new ArrayList<>();

        ScheduledRun previous = null;

        int sequence = 0;

        for (ExcelTrafficReader.TemplateRun definition
                : template.runs()) {

            sequence++;

            ExpandedRun run = runs.get(definition.runId());

            if (run == null) {

                throw new IllegalArgumentException(
                        "Unknown run: " + definition.runId()
                );
            }

            double departure;

            if (previous == null) {

                departure =
                        synchronization.departureS()
                        - run.stationDepartureS(
                                synchronization.stationId()
                        );

            } else {

                departure = calculateDeparture(
                        definition,
                        run,
                        previous
                );

                double actualTurnaround =
                        departure - previous.arrivalS();

                turnarounds.add(new Turnaround(
                        template.id(),
                        sequence,
                        previous.run().id(),
                        run.id(),
                        definition.turnaroundStrategy(),
                        actualTurnaround,
                        definition.turnaroundTimeS()
                ));
            }

            ScheduledRun scheduled =
                    new ScheduledRun(run, departure);

            scheduledRuns.add(scheduled);

            previous = scheduled;
        }

        return new ExpandedTemplate(
                template.id(),
                List.copyOf(scheduledRuns),
                List.copyOf(turnarounds)
        );
    }

    // ---------------------------------------------------------
    // Turnaround strategies
    // ---------------------------------------------------------

    private double calculateDeparture(
            ExcelTrafficReader.TemplateRun definition,
            ExpandedRun run,
            ScheduledRun previous
    ) {

        return switch (definition.turnaroundStrategy()) {

            case FIXED ->
                    previous.arrivalS()
                            + definition.turnaroundTimeS();

            case SYNCHRONIZED ->
                    definition.synchronizationTimeS()
                            - run.stationDepartureS(
                                    definition.stationId()
                            );
        };
    }
}
