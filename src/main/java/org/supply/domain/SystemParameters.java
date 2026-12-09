package org.supply.domain;

import org.supply.solver.io.LongTableWriter;

public record SystemParameters(
        double uNominalV,
        double uMinV,
        double uCutoffV,
        double uMaxV,
        double iMaxA,
        double pTrainMaxW,
        double pAllowW,
        String referenceNodeId,
        Double pTrainMinW
) {
    public SystemParameters {
        new TrainPowerLimits(pTrainMaxW, pTrainMinW);
    }
    public SystemParameters(double uNominalV, double uMinV, double uCutoffV, double uMaxV,
            double iMaxA, double pTrainMaxW, double pAllowW, String referenceNodeId) {
        this(uNominalV, uMinV, uCutoffV, uMaxV, iMaxA, pTrainMaxW, pAllowW, referenceNodeId, null);
    }
    public SystemParameters(
            double uNominalV,
            double uMinV,
            double uCutoffV,
            double uMaxV,
            double iMaxA,
            double pTrainMaxW,
            double pAllowW
    ) {
        this(
                uNominalV,
                uMinV,
                uCutoffV,
                uMaxV,
                iMaxA,
                pTrainMaxW,
                pAllowW,
                "R1"
        );
    }

    public void saveStaticData(LongTableWriter writer) {
        writer.signalRow(null, "SYSTEM", "DC", "p_max_W", pTrainMaxW, "W", "STATIC", null, null);
        if (pTrainMinW != null)
            writer.signalRow(null, "SYSTEM", "DC", "p_min_W", pTrainMinW, "W", "STATIC", null, null);
        writer.signalRow(
                null,
                "SYSTEM",
                "DC",
                "u_nominal_V",
                uNominalV,
                "V",
                "STATIC",
                null,
                null
        );
        writer.signalRow(
                null,
                "SYSTEM",
                "DC",
                "u_min_V",
                uMinV,
                "V",
                "STATIC",
                null,
                null
        );
        writer.signalRow(
                null,
                "SYSTEM",
                "DC",
                "u_cutoff_V",
                uCutoffV,
                "V",
                "STATIC",
                null,
                null
        );
        writer.signalRow(
                null,
                "SYSTEM",
                "DC",
                "u_max_V",
                uMaxV,
                "V",
                "STATIC",
                null,
                null
        );

    }
}
