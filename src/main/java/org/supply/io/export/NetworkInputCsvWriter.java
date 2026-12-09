package org.supply.io.export;

import com.typesafe.config.Config;
import org.supply.domain.Load;
import org.supply.domain.Node;
import org.supply.domain.InstallationConnection;
import org.supply.loader.GridModelLoader;
import org.supply.loader.ElectricalObjectExpander;
import org.supply.model.GridModel;
import org.supply.track.DefaultTrackTransformService;
import org.supply.track.LoadedTrackModel;
import org.supply.track.ModelCoordinate;
import org.supply.track.RouteSegment;
import org.supply.track.RwyCoordinate;
import org.supply.track.Station;
import org.supply.track.TrackJunction;
import org.supply.track.TrackSection;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class NetworkInputCsvWriter {

    private static final int C1_LEGACY_NODE_EXPORT_OFFSET_M = -100;
    static final boolean DEBUG_VERBOSITY = false;

    public void writeAll(Config dcsim, GridModel model, LoadedTrackModel trackModel, Path exportDir) throws IOException {
        writeNodes(model, exportDir.resolve("nodes.csv"));
        writeLines(dcsim, exportDir.resolve("lines.csv"));
        writePowerInstallations(dcsim, exportDir.resolve("powerInstallations.csv"));
        writeInstallationConnections(model, exportDir.resolve("installationConnections.csv"));
        writeSystemParameters(dcsim, exportDir.resolve("systemParameters.csv"));

        writeTrackStations(trackModel, exportDir.resolve("track_stations.csv"));
        writeTrackSegments(trackModel, exportDir.resolve("track_segments.csv"));
        writeTrackJunctions(trackModel, exportDir.resolve("track_junctions.csv"));
        writeFixedLoads(model, exportDir.resolve("fixed_loads.csv")
        );
    }

    public void writeSystemParameters(Config dcsim, Path file) throws IOException {
        createParent(file);

        Config grid = dcsim.getConfig("grid");

        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("parameter,value");
            writer.newLine();

            writeParameter(writer, "u_nominal_V", grid.getDouble("u_nominal_V"));
            writeParameter(writer, "u_min_V", grid.getDouble("u_min_V"));
            writeParameter(writer, "u_cutoff_V", grid.getDouble("u_cutoff_V"));
            writeParameter(writer, "u_max_V", grid.getDouble("u_max_V"));
            writeParameter(writer, "i_train_max_A", grid.getDouble("i_train_max_A"));
            if (grid.hasPathOrNull("p_max_W") || grid.hasPathOrNull("p_train_max_W"))
                writeParameter(writer, "p_max_W", org.supply.loader.SystemParametersFactory.maximumPowerW(grid));
            if (grid.hasPathOrNull("p_min_W")) writeParameter(writer, "p_min_W", grid.getDouble("p_min_W"));
            if (grid.hasPath("p_allow_W")) writeParameter(writer, "p_allow_W", grid.getDouble("p_allow_W"));
        }
    }

    private void writeParameter(BufferedWriter writer, String name, double value) throws IOException {
        writer.write(name + "," + value);
        writer.newLine();
    }

    public void writeNodes(Config dcsim, Path file) throws IOException {
        writeNodes(new GridModelLoader().load(dcsim), file);
    }

    public void writeNodes(GridModel model, Path file) throws IOException {
        createParent(file);
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("node_id,track_id,position_m");
            writer.newLine();
            java.util.List<Node> nodes = new java.util.ArrayList<>(model.getNodes());
            nodes.sort(java.util.Comparator.comparing(Node::getNodeId));
            for (Node node : nodes) {
                RwyCoordinate rwy = parseRwyCoordinate(node.getPositionRwy());
                writer.write(node.getNodeId() + "," + rwy.getSectionId() + "," + rwy.getPositionM());
                writer.newLine();
            }
        }
    }

    public void writeLines(Config dcsim, Path file) throws IOException {
        dcsim = ElectricalObjectExpander.expand(dcsim);
        createParent(file);

        Config grid = dcsim.getConfig("grid");

        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("node_from_id,node_to_id,resistance_per_m");
            writer.newLine();

            for (Config line : grid.getConfigList("lines")) {
                writer.write(
                        line.getString("node_from_id") + "," +
                                line.getString("node_to_id") + "," +
                                line.getDouble("resistance_ohm_per_m")
                );
                writer.newLine();
            }
        }
    }

    public void writePowerInstallations(Config dcsim, Path file) throws IOException {
        dcsim = ElectricalObjectExpander.expand(dcsim);
        createParent(file);

        Config grid = dcsim.getConfig("grid");

        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("installation_id,installation_category,enabled,emf_V,internal_resistance_ohm,rectifier_type");
            writer.newLine();

            for (Config installation : grid.getConfigList("power_installations")) {
                String installationId =
                        installation.getString("installation_id");

                String installationCategory =
                        installation.getString("installation_category");

                boolean enabled =
                        installation.hasPath("enabled")
                                ? installation.getBoolean("enabled")
                                : true;

                if ("SUBSTATION".equalsIgnoreCase(installationCategory)) {
                    writer.write(
                            installationId + ","
                                    + installationCategory + ","
                                    + enabled + ","
                                    + installation.getDouble("emf_V") + ","
                                    + installation.getDouble("internal_resistance_ohm") + ","
                                    + installation.getString("rectifier_type")
                    );
                } else {
                    writer.write(
                            installationId + ","
                                    + installationCategory + ","
                                    + enabled + ",,,"
                    );
                }

                writer.newLine();
            }
        }
    }

    public void writeInstallationConnections(Config dcsim, Path file) throws IOException {
        writeInstallationConnections(new GridModelLoader().load(dcsim), file);
    }

    public void writeInstallationConnections(GridModel model, Path file) throws IOException {
        createParent(file);
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("installation_id,node_id,connection_type");
            writer.newLine();
            for (InstallationConnection connection : model.getInstallationConnections()) {
                writer.write(connection.getInstallationId() + ","
                        + connection.getNodeId() + ","
                        + connection.getConnectionType().name());
                writer.newLine();
            }
        }
    }

    public void writeTrackStations(LoadedTrackModel trackModel, Path file) throws IOException {

        DefaultTrackTransformService trackService = new DefaultTrackTransformService(trackModel);

        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {

            // header
            writer.write("name,position_rwy,model_position_m");
            writer.newLine();

            for (Station station : trackModel.getStations()) {

                for (RwyCoordinate rwy : stationCoordinates(trackModel, station)) {
                    int modelPositionM;
                    try {
                        ModelCoordinate model = trackService.toModel(rwy.getSectionId(), rwy);
                        modelPositionM = model.getPositionM();
                    } catch (Exception e) {
                        throw new IllegalStateException(
                                "Failed to map station: " + station.getName() + " @ " + rwy,
                                e
                        );
                    }

                    writer.write(
                            station.getName() + "," +
                                    rwy.toDisplayString() + "," +
                                    modelPositionM
                    );
                    writer.newLine();
                }
            }
        }
    }

    /** Unspecified configured stations apply to each track that covers their coordinate. */
    private static java.util.List<RwyCoordinate> stationCoordinates(LoadedTrackModel model, Station station) {
        RwyCoordinate position = station.getPosition();
        if (position.getTrackId() != null && !position.getTrackId().isBlank()) return java.util.List.of(position);
        TrackSection section = model.getSectionsById().get(position.getSectionId());
        if (section == null) throw new IllegalArgumentException("Unknown station section: " + position);
        java.util.Set<String> tracks = new java.util.TreeSet<>();
        for (RouteSegment segment : section.getSegments()) {
            String track = segment.getStartRwy().getTrackId();
            int low = Math.min(segment.getStartRwy().getPositionM(), segment.getEndRwy().getPositionM());
            int high = Math.max(segment.getStartRwy().getPositionM(), segment.getEndRwy().getPositionM());
            if (track != null && !track.isBlank() && position.getPositionM() >= low && position.getPositionM() <= high)
                tracks.add(track);
        }
        if (tracks.isEmpty()) return java.util.List.of(position); // Original mapping reports missing coverage.
        return tracks.stream().map(track -> new RwyCoordinate(position.getSectionId(),
                position.getPositionText(), position.getPositionM(), track)).toList();
    }

    public void writeTrackSegments(LoadedTrackModel trackModel, Path file) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("section,from_rwy,to_rwy,start_model_m,length_m");
            writer.newLine();

            for (TrackSection section : trackModel.getSectionsById().values()) {
                for (RouteSegment segment : section.getSegments()) {
                    writer.write(
                            section.getSectionId() + "," +
                                    segment.getStartRwy().toDisplayString() + "," +
                                    segment.getEndRwy().toDisplayString() + "," +
                                    segment.getStartModelM() + "," +
                                    segment.getLengthM()
                    );
                    writer.newLine();
                }
            }
        }
    }

    public void writeTrackJunctions(LoadedTrackModel trackModel, Path file) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("from_section,from_rwy,to_section,to_rwy");
            writer.newLine();

            for (TrackJunction junction : trackModel.getJunctions()) {
                RwyCoordinate from = junction.getFrom();
                RwyCoordinate to = junction.getTo();

                writer.write(
                        from.getSectionId() + "," +
                                from.toDisplayString() + "," +
                                to.getSectionId() + "," +
                                to.toDisplayString()
                );
                writer.newLine();
            }
        }
    }

    private void writeFixedLoads(
            GridModel model,
            Path file
    ) throws IOException {

        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("id,position_rwy,power_W");
            writer.newLine();

            for (Load.FixedLoad load : model.fixedLoads()) {
                writer.write(
                        load.id() + ","
                                + load.position().getPositionText() + ","
                                + load.powerW()
                );
                writer.newLine();
            }
        }
    }

    private void createParent(Path file) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
    }

    private RwyCoordinate parseRwyCoordinate(String raw) {
        String[] parts = raw.trim().split("\\s+");
        if (parts.length < 2 || parts.length > 3) {
            throw new IllegalArgumentException("Invalid railway coordinate: " + raw);
        }

        String sectionId = parts[0];
        String positionText = parts[1];
        String trackId = parts.length == 3 ? parts[2] : null;

        int positionM = parseKmTextToMeters(positionText);

        return new RwyCoordinate(sectionId, positionText, positionM, trackId);
    }

    private int parseKmTextToMeters(String kmText) {
        String[] parts = kmText.split("\\+");
        if (parts.length != 2) {
            throw new IllegalArgumentException("Invalid km format: " + kmText);
        }

        int km = Integer.parseInt(parts[0]);
        int meters = Integer.parseInt(parts[1]);

        return km * 1000 + meters;
    }
}