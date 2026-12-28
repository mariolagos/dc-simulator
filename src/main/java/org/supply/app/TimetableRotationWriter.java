package org.supply.app;

import com.typesafe.config.Config;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Explicit rotation membership for planned timetable colors. */
final class TimetableRotationWriter {
    private TimetableRotationWriter() { }

    static void write(Config dcsim, Path directory) throws IOException {
        List<String> rows = new ArrayList<>();
        rows.add("train_id\trotation_id");
        Set<String> trainIds = new HashSet<>();
        for (Config train : dcsim.getConfigList("traffic.timetable.trains")) {
            if (!train.hasPath("rotation_id")) continue;
            String rotation = train.getString("rotation_id");
            String id = train.getString("id");
            validate(rotation, "rotation_id");
            validate(id, "train id");
            int count = train.getInt("count");
            if (count < 1) throw new IllegalArgumentException("count must be positive for train " + id);
            for (int i = 1; i <= count; i++) {
                String suffix = count == 1 ? "" : String.format(Locale.ROOT, "-%03d", i);
                String expandedId = id + suffix;
                if (!trainIds.add(expandedId)) {
                    throw new IllegalArgumentException("Duplicate timetable train ID: " + expandedId);
                }
                rows.add(expandedId + "\t" + rotation + suffix);
            }
        }
        Files.createDirectories(directory);
        Files.write(directory.resolve("timetable_rotations.tsv"), rows, StandardCharsets.UTF_8);
    }

    private static void validate(String value, String field) {
        if (value.isBlank() || value.indexOf('\t') >= 0
                || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("Invalid " + field + ": " + value);
        }
    }
}
