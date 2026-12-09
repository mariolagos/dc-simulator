package org.supply.domain;

/** Constant terminal electrical power bounds. Null means inherit/no bound. */
public record TrainPowerLimits(Double pMaxW, Double pMinW) {
    public TrainPowerLimits {
        if (pMaxW != null && (!Double.isFinite(pMaxW) || pMaxW < 0))
            throw new IllegalArgumentException("p_max_W must be finite and >= 0");
        if (pMinW != null && (!Double.isFinite(pMinW) || pMinW > 0))
            throw new IllegalArgumentException("p_min_W must be finite and <= 0");
    }
    public static TrainPowerLimits system(SystemParameters parameters) {
        return new TrainPowerLimits(parameters.pTrainMaxW(), parameters.pTrainMinW());
    }
    public TrainPowerLimits withDefaults(TrainPowerLimits defaults) {
        return new TrainPowerLimits(pMaxW != null ? pMaxW : defaults.pMaxW,
                pMinW != null ? pMinW : defaults.pMinW);
    }
    public double limit(double requestedW) {
        if (!Double.isFinite(requestedW)) throw new IllegalArgumentException("Requested power must be finite");
        double limited = pMaxW == null ? requestedW : Math.min(pMaxW, requestedW);
        return pMinW == null ? limited : Math.max(pMinW, limited);
    }
}
