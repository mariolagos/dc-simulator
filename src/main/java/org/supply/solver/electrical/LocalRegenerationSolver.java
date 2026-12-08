package org.supply.solver.electrical;

import org.apache.commons.math3.linear.*;
import org.supply.domain.SystemParameters;
import org.supply.math.Real;
import org.supply.solver.model.*;
import java.util.*;

/** Solves local hard voltage limits together with network KCL.
 * Injection q is positive for regeneration. Each terminal pair satisfies
 * 0 <= q <= |P_req|/U; a partial injection requires U = U_max.
 * No common scaling factor is applied to electrically distinct terminals.
 */
final class LocalRegenerationSolver {
    private static final double RELAXATION = 0.2;
    private enum Mode { FULL_POWER, VOLTAGE_LIMIT, ZERO_CURRENT }

    private record Group(int feeding, int returning, List<CalculationTrainLoad> trains,
                         double requestedW) { }

    static SingleTimestepSolver.NetworkResult solve(SystemParameters parameters,
                                                    CalculationNetwork network, String referenceNodeId,
                                                    Map<String, Double> requests, int maxIterations, double toleranceV,
                                                    Map<String, Real> initialVoltages) {
        Map<String, Real> guess = new LinkedHashMap<>();
        for (CalculationNode node : network.nodes()) guess.put(node.id(), Real.fromDouble(0.0));
        for (CalculationTrainLoad load : network.trainLoads()) {
            guess.put(load.feedingNodeId(), Real.fromDouble(parameters.uNominalV()));
        }
        for (ElectricalElement element : network.elements()) {
            if (element instanceof DiodeSubstationElement source) {
                guess.put(source.feedingNodeId(), Real.fromDouble(source.emfV().asDouble()));
            } else if (element instanceof ThyristorSubstationElement source) {
                guess.put(source.feedingNodeId(), Real.fromDouble(source.emfV().asDouble()));
            } else if (element instanceof FixedLoadElement load) {
                guess.put(load.feedingNodeId(), Real.fromDouble(parameters.uNominalV()));
            }
        }
        if (initialVoltages != null) {
            for (var entry : initialVoltages.entrySet()) {
                if (guess.containsKey(entry.getKey()) && Double.isFinite(entry.getValue().asDouble()))
                    guess.put(entry.getKey(), entry.getValue());
            }
        }
        guess.put(referenceNodeId, Real.fromDouble(0.0));
        List<Group> groups = null;
        Mode[] modes = null;
        Map<String, Real> solved = guess;
        Map<String, Double> accepted = Map.of();
        for (int iteration = 1; iteration <= maxIterations; iteration++) {
            List<ElectricalElement> elements = new ArrayList<>();
            for (ElectricalElement element : network.elements()) {
                if (!(element instanceof TrainLoadElement)
                        && !(element instanceof RegenerativeTrainElement)) elements.add(element);
            }
            for (CalculationTrainLoad load : network.trainLoads()) {
                double powerW = request(load, requests);
                if (powerW >= 0.0) elements.add(new TrainLoadElement(load.trainId(),
                        load.feedingNodeId(), load.returnNodeId(), powerW,
                        voltage(guess, load), parameters, load.iTrainMaxA(), load.currentCurve()));
            }
            AdmittanceSystem system = new AdmittanceSystemBuilder().build(
                    new CalculationNetwork(network.nodes(), network.branches(),
                            network.trainLoads(), elements), referenceNodeId, List.of(), guess);
            if (groups == null) {
                groups = groups(network, requests, system);
                modes = new Mode[groups.size()];
                Arrays.fill(modes, Mode.FULL_POWER);
            }
            int n = system.size(), size = n + groups.size();
            double[][] a = new double[size][size];
            double[] b = new double[size];
            for (int r = 0; r < n; r++) {
                b[r] = system.currentVector()[r].asDouble();
                for (int c = 0; c < n; c++) a[r][c] = system.conductanceMatrix()[r][c].asDouble();
            }
            for (int k = 0; k < groups.size(); k++) {
                Group group = groups.get(k);
                int row = n + k;
                a[group.feeding][row] -= 1.0;
                a[group.returning][row] += 1.0;
                double u = Math.max(1.0, voltage(guess, group.trains.get(0)));
                double fullA = group.requestedW / u;
                if (modes[k] == Mode.ZERO_CURRENT) {
                    a[row][row] = 1.0; // zero regeneration above the limit
                } else if (modes[k] == Mode.FULL_POWER) {
                    // Newton linearization of q = |P_req| / U.
                    double derivative = group.requestedW / (u * u);
                    a[row][group.feeding] += derivative;
                    a[row][group.returning] -= derivative;
                    a[row][row] = 1.0;
                    b[row] = 2.0 * fullA;
                } else {
                    a[row][group.feeding] = 1.0;
                    a[row][group.returning] = -1.0;
                    b[row] = parameters.uMaxV();
                }
            }
            // Solve voltage increments. Evaluate network KCL using voltage
            // differences to avoid cancellation across near-ideal branches.
            double[] previous = new double[n];
            for (var entry : system.nodeIndexById().entrySet())
                previous[entry.getValue()] = guess.get(entry.getKey()).asDouble();
            for (int r = 0; r < n; r++) {
                for (int c = 0; c < n; c++) if (c != r)
                    b[r] -= a[r][c] * (previous[c] - previous[r]);
            }
            for (int k = 0; k < groups.size(); k++) {
                Group group = groups.get(k);
                b[n + k] -= a[n + k][group.feeding]
                        * (previous[group.feeding] - previous[group.returning]);
            }
            int reference = system.referenceNodeIndex();
            Arrays.fill(a[reference], 0.0);
            a[reference][reference] = 1.0;
            b[reference] = 0.0;
            double[] solution;
            try {
                solution = new LUDecomposition(new Array2DRowRealMatrix(a, false), 1e-12)
                        .getSolver().solve(new ArrayRealVector(b, false)).toArray();
            } catch (SingularMatrixException ex) {
                return new SingleTimestepSolver.NetworkResult(guess, iteration, false);
            }
            solved = new LinkedHashMap<>();
            double changeV = 0.0;
            for (var entry : system.nodeIndexById().entrySet()) {
                double value = previous[entry.getValue()] + solution[entry.getValue()];
                if (!Double.isFinite(value)) return new SingleTimestepSolver.NetworkResult(guess, iteration, false);
                solved.put(entry.getKey(), Real.fromDouble(value));
                changeV = Math.max(changeV, Math.abs(value - guess.get(entry.getKey()).asDouble()));
            }
            boolean localLimitsSatisfied = true;
            accepted = new LinkedHashMap<>();
            for (int k = 0; k < groups.size(); k++) {
                Group group = groups.get(k);
                double u = voltage(solved, group.trains.get(0));
                double q = solution[n + k];
                double fullA = group.requestedW / Math.max(1.0, u);
                double toleranceA = Math.max(1e-6, fullA * 1e-8);
                localLimitsSatisfied &= u > 0.0 && q >= -toleranceA && q <= fullA + toleranceA
                        && (q <= toleranceA || u <= parameters.uMaxV() + toleranceV)
                        && (q >= fullA - toleranceA || u >= parameters.uMaxV() - toleranceV);
                for (CalculationTrainLoad load : group.trains) {
                    accepted.put(load.trainId(), -q * u * (-request(load, requests) / group.requestedW));
                }
                Mode oldMode = modes[k];
                if (oldMode == Mode.FULL_POWER && u > parameters.uMaxV() + toleranceV) {
                    modes[k] = Mode.VOLTAGE_LIMIT;
                } else if (oldMode == Mode.VOLTAGE_LIMIT && changeV <= toleranceV) {
                    // Decide from a settled voltage iterate: near-ideal lines
                    // can otherwise produce a transient current sign error.
                    if (q < -toleranceA) modes[k] = Mode.ZERO_CURRENT;
                    else if (q > fullA + toleranceA) modes[k] = Mode.FULL_POWER;
                } else if (oldMode == Mode.ZERO_CURRENT && u < parameters.uMaxV() - toleranceV) {
                    modes[k] = Mode.FULL_POWER;
                }
                localLimitsSatisfied &= modes[k] == oldMode;
            }
            // The diode state used in stamping must also match the solved state.
            for (ElectricalElement element : network.elements()) {
                if (element instanceof DiodeSubstationElement source && source.enabled()) {
                    double oldU = guess.get(source.feedingNodeId()).asDouble()
                            - guess.get(source.returnNodeId()).asDouble();
                    double newU = solved.get(source.feedingNodeId()).asDouble()
                            - solved.get(source.returnNodeId()).asDouble();
                    double blockingV = source.emfV().asDouble() + 1e-3;
                    localLimitsSatisfied &= (oldU > blockingV) == (newU > blockingV);
                }
            }
            // Tighten the voltage iteration to keep power/KCL errors small even
            // when thousands of amperes flow through low-resistance lines.
            if (changeV <= Math.min(toleranceV, 1e-6) && localLimitsSatisfied) {
                return new SingleTimestepSolver.NetworkResult(solved, iteration, true, accepted);
            }
            for (var entry : solved.entrySet()) {
                double old = guess.get(entry.getKey()).asDouble();
                guess.put(entry.getKey(), Real.fromDouble(old + RELAXATION * (entry.getValue().asDouble() - old)));
            }
        }
        return new SingleTimestepSolver.NetworkResult(solved, maxIterations, false, accepted);
    }

    private static double request(CalculationTrainLoad load, Map<String, Double> requests) {
        return requests.getOrDefault(load.trainId(), load.pReqW().asDouble());
    }

    private static double voltage(Map<String, Real> voltages, CalculationTrainLoad load) {
        return voltages.get(load.feedingNodeId()).asDouble() - voltages.get(load.returnNodeId()).asDouble();
    }

    private static List<Group> groups(CalculationNetwork network, Map<String, Double> requests,
                                      AdmittanceSystem system) {
        // Ideal connections can give different node IDs the same electrical terminals.
        Map<String, List<CalculationTrainLoad>> byTerminals = new LinkedHashMap<>();
        for (CalculationTrainLoad load : network.trainLoads()) if (request(load, requests) < 0.0) {
            String key = system.nodeIndex(load.feedingNodeId()) + ":" + system.nodeIndex(load.returnNodeId());
            byTerminals.computeIfAbsent(key, ignored -> new ArrayList<>()).add(load);
        }
        List<Group> groups = new ArrayList<>();
        for (List<CalculationTrainLoad> loads : byTerminals.values()) {
            CalculationTrainLoad first = loads.get(0);
            groups.add(new Group(system.nodeIndex(first.feedingNodeId()), system.nodeIndex(first.returnNodeId()),
                    loads, loads.stream().mapToDouble(load -> -request(load, requests)).sum()));
        }
        return groups;
    }
}
