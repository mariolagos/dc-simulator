package org.supply.solver.model;

import org.supply.math.Real;
import org.supply.domain.TrainCurrentCurve;

public record CalculationTrainLoad(
        String trainId,
        String feedingNodeId,
        String returnNodeId,
        Real pReqW,
        Double iTrainMaxA,
        TrainCurrentCurve currentCurve,
        org.supply.domain.TrainPowerLimits powerLimits
) {
    public CalculationTrainLoad(String trainId, String feedingNodeId, String returnNodeId,
            Real pReqW, Double iTrainMaxA, TrainCurrentCurve currentCurve) {
        this(trainId, feedingNodeId, returnNodeId, pReqW, iTrainMaxA, currentCurve, null);
    }
    public CalculationTrainLoad {
        if (currentCurve != null) iTrainMaxA = currentCurve.maximumA();
        if (iTrainMaxA != null && (!Double.isFinite(iTrainMaxA) || iTrainMaxA <= 0))
            throw new IllegalArgumentException("i_train_max_A must be finite and > 0 for train " + trainId);
    }
    public CalculationTrainLoad(String trainId, String feedingNodeId, String returnNodeId, Real pReqW, Double iTrainMaxA) {
        this(trainId, feedingNodeId, returnNodeId, pReqW, iTrainMaxA, null);
    }
    public CalculationTrainLoad(String trainId, String feedingNodeId, String returnNodeId, Real pReqW) {
        this(trainId, feedingNodeId, returnNodeId, pReqW, null, null);
    }
}