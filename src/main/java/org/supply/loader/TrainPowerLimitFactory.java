package org.supply.loader;

import com.typesafe.config.Config;
import org.supply.domain.SystemParameters;
import org.supply.domain.TrainPowerLimits;
import java.util.*;

/** Each bound independently resolves train > system. */
public final class TrainPowerLimitFactory {
    public Map<String, TrainPowerLimits> buildForStudy(Config dcsim, SystemParameters parameters) {
        TrainPowerLimits defaults = TrainPowerLimits.system(parameters);
        Map<String, TrainPowerLimits> limits = new LinkedHashMap<>();
        Config traffic = dcsim.getConfig("traffic");
        if (!traffic.hasPath("timetable.trains")) return Map.of();
        for (Config train : traffic.getConfigList("timetable.trains")) {
            String id = train.getString("id");
            TrainPowerLimits effective;
            try {
                effective = new TrainPowerLimits(
                        train.hasPathOrNull("p_max_W") ? train.getDouble("p_max_W") : null,
                        train.hasPathOrNull("p_min_W") ? train.getDouble("p_min_W") : null).withDefaults(defaults);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Invalid power limits for train " + id + ": " + ex.getMessage(), ex);
            }
            int count = train.getInt("count");
            if (count <= 0) throw new IllegalArgumentException("count must be > 0 for train " + id);
            for (int i = 0; i < count; i++) {
                String expanded = count == 1 ? id : String.format(Locale.ROOT, "%s-%03d", id, i + 1);
                if (limits.putIfAbsent(expanded, effective) != null)
                    throw new IllegalArgumentException("Duplicate expanded train ID: " + expanded);
            }
        }
        return Map.copyOf(limits);
    }
}
