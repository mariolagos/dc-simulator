package org.supply.solver.electrical;

import org.supply.domain.SystemParameters;
import org.supply.math.Real;
import org.supply.solver.model.*;


import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class SingleTimestepSolver {

    private static final double RELAXATION = 0.1;
    private final SystemParameters systemParameters;
    private final LinearSystemSolver linearSystemSolver;

    public SingleTimestepSolver(SystemParameters systemParameters, LinearSystemSolver linearSystemSolver) {
        this.systemParameters = systemParameters;
        this.linearSystemSolver = linearSystemSolver;
    }

    public Result solveConstantPowerTrain(
            CalculationNetwork baseNetwork,
            String referenceNodeId,
            String trainId,
            String feedingNodeId,
            String returnNodeId,
            double requestedPowerW,
            double initialVoltageV,
            int maxIterations,
            double toleranceV
    ) {
        requestedPowerW = org.supply.domain.TrainPowerLimits.system(systemParameters).limit(requestedPowerW);
        if (requestedPowerW < 0.0) {
            List<CalculationTrainLoad> loads = new ArrayList<>(baseNetwork.trainLoads());
            loads.removeIf(load -> load.trainId().equals(trainId));
            loads.add(new CalculationTrainLoad(trainId, feedingNodeId, returnNodeId,
                    Real.fromDouble(requestedPowerW)));
            CalculationNetwork network = new CalculationNetwork(baseNetwork.nodes(),
                    baseNetwork.branches(), loads, baseNetwork.elements());
            NetworkResult result = solve(network, referenceNodeId,
                    Map.of(trainId, requestedPowerW), maxIterations, toleranceV);
            double voltageV = result.voltages().containsKey(feedingNodeId)
                    ? voltageBetween(result.voltages(), feedingNodeId, returnNodeId) : Double.NaN;
            return new Result(result.voltages(), voltageV, result.iterations(), result.converged());
        }
        double voltageGuessV = initialVoltageV;
        Map<String, Real> voltages = null;

        for (int iteration = 1; iteration <= maxIterations; iteration++) {
            CalculationNetwork network = withTrainLoad(
                    trainId,
                    baseNetwork,
                    feedingNodeId,
                    returnNodeId,
                    requestedPowerW,
                    voltageGuessV
            );

            AdmittanceSystem system =
                    new AdmittanceSystemBuilder().build(
                            network,
                            referenceNodeId
                    );

            voltages =
                    linearSystemSolver.solveVoltages(system);

            double newVoltageV =
                    voltageBetween(
                            voltages,
                            feedingNodeId,
                            returnNodeId
                    );

            if (Math.abs(newVoltageV - voltageGuessV) <= toleranceV) {
                return new Result(
                        voltages,
                        newVoltageV,
                        iteration,
                        true
                );
            }

            voltageGuessV = newVoltageV;
        }

        return new Result(
                voltages,
                voltageGuessV,
                maxIterations,
                false
        );
    }

    private CalculationNetwork withTrainLoads(
            CalculationNetwork baseNetwork,
            Map<String, Double> requestedPowersW,
            Map<String, Double> voltageGuessByTrain
    ) {
        List<ElectricalElement> elements =
                new ArrayList<>();

        for (ElectricalElement element : baseNetwork.elements()) {
            if (!(element instanceof TrainLoadElement)) {
                elements.add(element);
            }
        }

        for (CalculationTrainLoad load : baseNetwork.trainLoads()) {

            double requestedPowerW =
                    requestedPowersW.getOrDefault(
                            load.trainId(),
                            load.pReqW().asDouble()
                    );

            double voltageV =
                    voltageGuessByTrain.get(load.trainId());

            elements.add(new TrainLoadElement(
                    load.trainId(),
                    load.feedingNodeId(),
                    load.returnNodeId(),
                    requestedPowerW,
                    voltageV,
                    systemParameters,
                    load.iTrainMaxA(),
                    load.currentCurve()
            ));
        }

        return new CalculationNetwork(
                baseNetwork.nodes(),
                baseNetwork.branches(),
                baseNetwork.trainLoads(),
                elements
        );
    }

    private static double voltageBetween(
            Map<String, Real> voltages,
            String positiveNodeId,
            String negativeNodeId
    ) {
        return voltages.get(positiveNodeId).asDouble()
                - voltages.get(negativeNodeId).asDouble();
    }

    public record Result(
            Map<String, Real> voltages,
            double trainVoltageV,
            int iterations,
            boolean converged
    ) {
    }

    public record NetworkResult(
            Map<String, Real> voltages,
            int iterations,
            boolean converged,
            Map<String, Double> regenerativePowersW
    ) {
        public NetworkResult(Map<String, Real> voltages, int iterations, boolean converged) {
            this(voltages, iterations, converged, Map.of());
        }
    }

    public NetworkResult solve(
            CalculationNetwork baseNetwork,
            String referenceNodeId,
            Map<String, Double> requestedPowersW,
            int maxIterations,
            double toleranceV
    ) {
        return solve(
                baseNetwork,
                referenceNodeId,
                requestedPowersW,
                maxIterations,
                toleranceV,
                Map.of()
        );
    }

    public NetworkResult solve(
            CalculationNetwork baseNetwork,
            String referenceNodeId,
            Map<String, Double> requestedPowersW,
            int maxIterations,
            double toleranceV,
            Map<String, Real> initialVoltages
    ) {
        Map<String, Double> limited = limitedPowers(systemParameters, baseNetwork, requestedPowersW);
        return solveLimited(baseNetwork, referenceNodeId, limited, maxIterations, toleranceV, initialVoltages);
    }

    public static Map<String, Double> limitedPowers(SystemParameters parameters,
            CalculationNetwork network, Map<String, Double> requests) {
        Map<String, Double> limited = new java.util.LinkedHashMap<>(requests);
        var defaults = org.supply.domain.TrainPowerLimits.system(parameters);
        for (var load : network.trainLoads()) {
            var bounds = load.powerLimits() == null ? defaults : load.powerLimits().withDefaults(defaults);
            limited.put(load.trainId(), bounds.limit(requests.getOrDefault(load.trainId(), load.pReqW().asDouble())));
        }
        return limited;
    }

    private NetworkResult solveLimited(CalculationNetwork baseNetwork, String referenceNodeId,
            Map<String, Double> requestedPowersW, int maxIterations, double toleranceV,
            Map<String, Real> initialVoltages) {
        if (baseNetwork.trainLoads().stream().anyMatch(load ->
                requestedPowersW.getOrDefault(load.trainId(), load.pReqW().asDouble()) < 0.0)) {
            return LocalRegenerationSolver.solve(systemParameters, baseNetwork, referenceNodeId,
                    requestedPowersW, maxIterations, toleranceV, initialVoltages);
        }
        Map<String, Double> voltageGuessByTrain =
                initialVoltageGuesses(
                        baseNetwork,
                        requestedPowersW
                );
        Map<String, Real> previousVoltages =
                initialVoltages == null
                        ? Map.of()
                        : initialVoltages;

        Map<String, Real> voltages = null;

        for (int iteration = 1; iteration <= maxIterations; iteration++) {

            CalculationNetwork network =
                    withTrainLoads(
                            baseNetwork,
                            requestedPowersW,
                            voltageGuessByTrain
                    );

            AdmittanceSystem system =
                    new AdmittanceSystemBuilder().build(
                            network,
                            referenceNodeId,
                            List.of(),
                            previousVoltages
                    );

            try {
                voltages =
                        linearSystemSolver.solveVoltages(system);
            } catch (IllegalArgumentException e) {

                if (!e.getMessage().startsWith("Singular admittance matrix")) {
                    throw e;
                }

//                System.out.println(
//                        "SINGULAR at iteration=" + iteration
//                                + ", voltageGuessByTrain=" + voltageGuessByTrain
//                );

                return new NetworkResult(
                        previousVoltages,
                        iteration,
                        false
                );
            }

            double maxVoltageChangeV = 0.0;

            Map<String, Double> newVoltageGuessByTrain =
                    new java.util.LinkedHashMap<>();

            for (CalculationTrainLoad load : baseNetwork.trainLoads()) {

                double newVoltageV =
                        voltageBetween(
                                voltages,
                                load.feedingNodeId(),
                                load.returnNodeId()
                        );

                double oldVoltageV =
                        voltageGuessByTrain.get(load.trainId());

                double iterationTargetV = newVoltageV;

                maxVoltageChangeV =
                        Math.max(
                                maxVoltageChangeV,
                                Math.abs(iterationTargetV - oldVoltageV)
                        );

                double relaxedVoltageV =
                        oldVoltageV
                                + RELAXATION
                                * (iterationTargetV - oldVoltageV);

                newVoltageGuessByTrain.put(
                        load.trainId(),
                        relaxedVoltageV
                );
            }

            if (maxVoltageChangeV <= toleranceV) {
                return new NetworkResult(
                        voltages,
                        iteration,
                        true
                );
            }

            voltageGuessByTrain = newVoltageGuessByTrain;
            previousVoltages = voltages;
        }

        return new NetworkResult(
                voltages,
                maxIterations,
                false
        );
    }


    private Map<String, Double> initialVoltageGuesses(
            CalculationNetwork network, Map<String, Double> requestedPowersW) {
        Map<String, Double> guesses = new java.util.LinkedHashMap<>();
        for (CalculationTrainLoad load : network.trainLoads()) {
            guesses.put(load.trainId(), systemParameters.uNominalV());
        }
        return guesses;
    }

    private CalculationNetwork withTrainLoad(
            String trainId,
            CalculationNetwork baseNetwork,
            String feedingNodeId,
            String returnNodeId,
            double requestedPowerW,
            double voltageV
    ) {
        List<ElectricalElement> elements =
                new ArrayList<>(baseNetwork.elements());

        elements.add(new TrainLoadElement(
                trainId,
                feedingNodeId,
                returnNodeId,
                requestedPowerW,
                voltageV,
                systemParameters
        ));

        return new CalculationNetwork(
                baseNetwork.nodes(),
                baseNetwork.branches(),
                baseNetwork.trainLoads(),
                elements
        );
    }
}