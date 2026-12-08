package org.supply.app;

import org.junit.Test;
import org.supply.domain.SystemParameters;
import org.supply.math.Real;
import org.supply.solver.model.*;
import java.util.*;
import static org.junit.Assert.*;

public class LocalRegenerationTest {
    private final SystemParameters parameters = new SystemParameters(750, 500, 600, 780,
            7000, 10e6, 0, "R");

    private CalculationNode node(String id) {
        return new CalculationNode(id, id, "1", "N", 0, CalculationNodeType.GRID_NODE);
    }
    private CalculationBranch branch(String id, String a, String b, double resistance) {
        return new CalculationBranch(id, id, a, b, Real.fromDouble(resistance));
    }
    private CalculationTrainLoad train(String id, String node, double power) {
        return new CalculationTrainLoad(id, node, "R", Real.fromDouble(power));
    }
    private CalculationNetwork network(List<CalculationTrainLoad> trains, boolean diode) {
        var branches = List.of(branch("near", "S", "B", 0.001), branch("far", "B", "A", 0.1));
        List<ElectricalElement> elements = new ArrayList<>(branches);
        elements.add(diode ? new DiodeSubstationElement("SS", "S", "R", Real.fromDouble(750),
                Real.fromDouble(0.01), true) : new ThyristorSubstationElement("SS", "S", "R",
                Real.fromDouble(750), Real.fromDouble(0.01), true));
        return new CalculationNetwork(List.of(node("R"), node("S"), node("A"), node("B")),
                branches, trains, elements);
    }
    private DcSolver.SolveResult solve(CalculationNetwork network) {
        return solve(network, Map.of());
    }
    private DcSolver.SolveResult solve(CalculationNetwork network, Map<String, Real> initial) {
        Map<String, Double> requests = new LinkedHashMap<>();
        for (var train : network.trainLoads()) requests.put(train.trainId(), train.pReqW().asDouble());
        return DcSolver.solveWithFallback(parameters, network, requests, initial);
    }
    private double voltage(DcSolver.SolveResult result, String node) {
        return result.networkResult().voltages().get(node).asDouble()
                - result.networkResult().voltages().get("R").asDouble();
    }

    @Test public void limitsRemoteTrainWithoutScalingNearTrain() {
        var result = solve(network(List.of(train("far", "A", -1e6), train("near", "B", -100000)), false));
        assertEquals(-100000, result.allocatedPowersW().get("near"), 0.1);
        assertEquals(780, voltage(result, "A"), 1e-3);
        assertTrue(voltage(result, "B") < 780 - 1);
        assertTrue(result.allocatedPowersW().get("far") > -1e6 + 1000);
        assertTrue(result.allocatedPowersW().get("far") < 0);
        // Independent KCL: the remote train's only path is the A-B line.
        double q = -result.allocatedPowersW().get("far") / voltage(result, "A");
        assertEquals((voltage(result, "A") - voltage(result, "B")) / 0.1, q, 1e-6);
    }

    @Test public void fullyReceptiveNetworkAcceptsAllRequestedRegeneration() {
        var result = solve(network(List.of(train("far", "A", -10000), train("near", "B", -20000)), false));
        assertTrue(voltage(result, "A") < 780);
        assertEquals(-10000, result.allocatedPowersW().get("far"), 0.01);
        assertEquals(-20000, result.allocatedPowersW().get("near"), 0.01);
    }

    @Test public void diodeBlocksReversePowerAndTractionReceivesRegeneration() {
        var result = solve(network(List.of(train("far", "A", -1e6), train("near", "B", -100000),
                train("traction", "B", 200000)), true));
        assertEquals(-100000, result.allocatedPowersW().get("near"), 0.1);
        assertEquals(780, voltage(result, "A"), 1e-3);
        assertTrue(voltage(result, "B") < 780 - 1);
        double sourceV = voltage(result, "S");
        assertTrue(sourceV >= 750);
        double generation = -result.allocatedPowersW().get("far") - result.allocatedPowersW().get("near");
        double loss = Math.pow((voltage(result, "A") - voltage(result, "B")) / 0.1, 2) * 0.1;
        assertEquals(200000 + loss, generation, 0.2);
    }

    @Test public void noReceiverAllowsZeroRegenerationAtLimit() {
        var result = solve(network(List.of(train("far", "A", -1e6)), true));
        assertEquals(780, voltage(result, "A"), 1e-3);
        assertEquals(0, result.allocatedPowersW().get("far"), 0.1);
    }

    @Test public void orderAndWarmStartDoNotChangeAllocation() {
        var loads = new ArrayList<>(List.of(train("far", "A", -1e6), train("near", "B", -100000),
                train("traction", "B", 200000)));
        var first = solve(network(loads, true));
        Collections.reverse(loads);
        var reversed = solve(network(loads, true));
        var warm = solve(network(loads, true), first.networkResult().voltages());
        for (String id : List.of("far", "near")) {
            assertEquals(first.allocatedPowersW().get(id), reversed.allocatedPowersW().get(id), 0.1);
            assertEquals(first.allocatedPowersW().get(id), warm.allocatedPowersW().get(id), 0.1);
        }
    }

    @Test public void coincidentTrainsShareOnlyTheirCommonTerminalLimit() {
        var result = solve(network(List.of(train("far1", "A", -1e6), train("far2", "A", -2e6),
                train("near", "B", -100000)), false));
        assertEquals(780, voltage(result, "A"), 1e-3);
        assertEquals(2 * result.allocatedPowersW().get("far1"),
                result.allocatedPowersW().get("far2"), 0.01);
        assertEquals(-100000, result.allocatedPowersW().get("near"), 0.1);
    }

    @Test public void severalVoltageLimitedTrainsAreSolvedTogether() {
        var result = solve(network(List.of(train("far", "A", -1e6), train("near", "B", -5e6)), false));
        assertEquals(780, voltage(result, "A"), 1e-3);
        assertEquals(780, voltage(result, "B"), 1e-3);
        assertEquals(0, result.allocatedPowersW().get("far"), 0.1);
        assertTrue(result.allocatedPowersW().get("near") > -5e6);
    }

    @Test public void tractionOnlyRetainsExistingCurrentLimit() {
        var result = solve(network(List.of(train("traction", "B", 6e6)), false));
        double u = voltage(result, "B");
        assertEquals(7000, DcSolver.trainCurrentA(parameters, 6e6, u), 1e-6);
        assertEquals(6e6, result.allocatedPowersW().get("traction"), 0);
    }

    @Test public void usesTerminalDifferenceWithExplicitReturnNetwork() {
        var base = network(List.of(), false);
        var nodes = new ArrayList<>(base.nodes()); nodes.add(node("RA"));
        var branches = new ArrayList<>(base.branches());
        var returnLine = branch("returnA", "RA", "R", 0.02); branches.add(returnLine);
        var elements = new ArrayList<>(base.elements()); elements.add(returnLine);
        var load = new CalculationTrainLoad("far", "A", "RA", Real.fromDouble(-1e6));
        var result = solve(new CalculationNetwork(nodes, branches, List.of(load), elements));
        double terminalU = result.networkResult().voltages().get("A").asDouble()
                - result.networkResult().voltages().get("RA").asDouble();
        assertEquals(780, terminalU, 1e-3);
        double q = -result.allocatedPowersW().get("far") / terminalU;
        assertEquals(-q * 0.02, result.networkResult().voltages().get("RA").asDouble(), 1e-5);
    }

    @Test public void operatingRangeSatisfiesLocalLimitsAndPowerBalance() {
        for (boolean diode : List.of(false, true)) {
            for (double demand : new double[]{0, 100000, 300000, 700000, 2000000}) {
                var result = solve(network(List.of(train("far", "A", -1e6), train("near", "B", -100000),
                        train("traction", "B", demand)), diode));
                double generatedW = 0;
                for (String id : List.of("far", "near")) {
                    double requestW = id.equals("far") ? 1e6 : 100000;
                    double acceptedW = -result.allocatedPowersW().get(id);
                    double u = voltage(result, id.equals("far") ? "A" : "B");
                    assertTrue(acceptedW >= -0.01 && acceptedW <= requestW + 0.01);
                    assertTrue(u <= 780 + 1e-3);
                    if (acceptedW < requestW - 0.01) assertEquals(780, u, 1e-3);
                    generatedW += acceptedW;
                }
                double ssU = voltage(result, "S");
                double sourceA = (750 - ssU) / 0.01;
                if (diode) sourceA = Math.max(0, sourceA);
                double lossW = Math.pow((voltage(result, "A") - voltage(result, "B"))/0.1, 2)*0.1
                        + Math.pow((ssU-voltage(result, "B"))/0.001, 2)*0.001;
                double tractionW = voltage(result, "B") * DcSolver.trainCurrentA(parameters,
                        demand, voltage(result, "B"));
                assertEquals(tractionW + lossW, ssU*sourceA + generatedW, 0.05);
            }
        }
    }
    @Test public void nearIdealBranchesDoNotCreateRegenerativeCurrentWithoutReceiver() {
        var branches = List.of(branch("SB", "S", "B", 1e-9),
                branch("BA", "B", "A", 0.02));
        List<ElectricalElement> elements = new ArrayList<>(branches);
        elements.add(new DiodeSubstationElement("SS", "S", "R", Real.fromDouble(750),
                Real.fromDouble(0.01), true));
        var network = new CalculationNetwork(List.of(node("R"), node("S"), node("B"), node("A")),
                branches, List.of(train("brake", "A", -4e6)), elements);
        for (var initial : List.of(Map.<String, Real>of(), Map.of("S", Real.fromDouble(740),
                "B", Real.fromDouble(741), "A", Real.fromDouble(745), "R", Real.ZERO))) {
            var result = solve(network, initial);
            assertEquals(780, voltage(result, "A"), 1e-3);
            assertEquals(0, result.allocatedPowersW().get("brake"), 0.01);
            assertEquals(voltage(result, "S"), voltage(result, "A"), 1e-5);
        }
    }

}
