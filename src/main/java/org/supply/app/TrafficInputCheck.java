package org.supply.app;

import org.supply.domain.RunSample;
import org.supply.solver.build.TrainPositionFactory;
import org.supply.solver.model.CalculationTrainPosition;
import org.supply.track.TrackTransformService;
import java.util.*;
import java.util.function.Consumer;

/** Traffic validation and track positioning without electrical input or a solver. */
final class TrafficInputCheck {
    private TrafficInputCheck() { }
    record LocatedSample(RunSample sample, CalculationTrainPosition train) { }

    static void inspect(List<RunSample> samples, TrackTransformService transform,
                        List<String> errors, StringBuilder detail) {
        inspect(samples, transform, errors, detail, located -> { });
    }

    static void inspect(List<RunSample> samples, TrackTransformService transform,
                        List<String> errors, StringBuilder detail, Consumer<LocatedSample> action) {
        List<String> trafficErrors = new ArrayList<>();
        int positioned = 0;
        Map<Double, Set<String>> trainIdsByTime = new HashMap<>();
        TrainPositionFactory positions = transform == null ? null : new TrainPositionFactory(transform);
        for (RunSample sample : samples) {
            if (!Double.isFinite(sample.timeS())) {
                trafficErrors.add("Traffic contains non-finite time_s: " + sample.timeS());
                continue;
            }
            if (!trainIdsByTime.computeIfAbsent(sample.timeS(), ignored -> new HashSet<>()).add(sample.trainId()))
                trafficErrors.add("Duplicate train " + sample.trainId() + " at time_s=" + sample.timeS());
            if (!Double.isFinite(sample.positionM()) || !Double.isFinite(sample.pReqW())) {
                trafficErrors.add("Non-finite position or requested power for train " + sample.trainId()
                        + " at time_s=" + sample.timeS());
                continue;
            }
            if (positions == null) continue;
            try {
                for (CalculationTrainPosition train : positions.fromRunSamples(List.of(sample))) {
                    if (!Double.isFinite(train.positionM()))
                        throw new IllegalArgumentException("Non-finite model position");
                    action.accept(new LocatedSample(sample, train));
                    positioned++;
                }
            } catch (Exception failure) {
                trafficErrors.add("Traffic at time_s=" + sample.timeS() + ": "
                        + (failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage()));
            }
        }
        errors.addAll(trafficErrors);
        detail.append(trafficErrors.isEmpty() ? "PASS Traffic samples\n" : "FAIL Traffic samples\n");
        detail.append("Traffic: ").append(samples.size()).append(" samples; ")
                .append(positioned).append(" positioned against track data\n");
        if (transform == null) detail.append("SKIP Traffic positioning: track input unavailable\n");
    }
}
