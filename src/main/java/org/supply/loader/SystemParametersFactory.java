package org.supply.loader;

import com.typesafe.config.Config;
import org.supply.domain.SystemParameters;

public final class SystemParametersFactory {
    /** Legacy p_train_max_W remains accepted; conflicting aliases are rejected. */
    public static double maximumPowerW(Config grid) {
        if (grid.hasPathOrNull("p_max_W")) {
            double value = grid.getDouble("p_max_W");
            if (grid.hasPathOrNull("p_train_max_W") && value != grid.getDouble("p_train_max_W"))
                throw new IllegalArgumentException("Conflicting p_max_W and p_train_max_W; specify one system maximum");
            return value;
        }
        return grid.getDouble("p_train_max_W");
    }
    public SystemParameters build(Config dcsim) {
        Config grid = dcsim.getConfig("grid");

        double uMinV = grid.getDouble("u_min_V");
        double uCutoffV = grid.getDouble("u_cutoff_V");
        double uMaxV = grid.getDouble("u_max_V");

        if (!(uMinV < uCutoffV && uCutoffV < uMaxV)) {
            throw new IllegalArgumentException(
                    "Expected u_min_V < u_cutoff_V < u_max_V"
                            + "; got u_min_V=" + uMinV
                            + ", u_cutoff_V=" + uCutoffV
                            + ", u_max_V=" + uMaxV
            );
        }

        return new SystemParameters(
                grid.getDouble("u_nominal_V"),
                uMinV,
                uCutoffV,
                uMaxV,
                grid.getDouble("i_train_max_A"),
                maximumPowerW(grid),
                grid.getDouble("p_allow_W"),
                grid.hasPath("reference_node_id")
                        ? grid.getString("reference_node_id")
                        : "R1",
                grid.hasPathOrNull("p_min_W") ? grid.getDouble("p_min_W") : null
        );
    }
}