package org.supply.app;

import org.supply.domain.Route;
import org.supply.domain.RunSample;
import org.supply.domain.SystemParameters;
import org.supply.io.export.RunCsvWriter;
import org.supply.io.export.NetworkInputCsvWriter;
import org.supply.loader.GridModelLoader;
import org.supply.loader.RouteFactory;
import org.supply.loader.RunSampleLoader;
import org.supply.loader.SystemParametersFactory;
import org.supply.loader.TrainCurrentLimitFactory;
import org.supply.model.GridModel;
import org.supply.solver.build.CalculationNetworkBuilder;
import org.supply.solver.build.ElectricalRouteCheck;
import org.supply.solver.build.ElectricalTopologyGraph;
import org.supply.solver.build.TrainNodeInserter;
import org.supply.solver.model.CalculationNetwork;
import org.supply.solver.model.CalculationTrainPosition;
import org.supply.track.DefaultTrackTransformService;
import org.supply.track.LoadedTrackModel;
import org.supply.track.TrackConfigLoader;
import org.supply.track.TrackTransformService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/** Input preflight. Never invokes DcSolver or writes into exports/results. */
public final class DcCheck {
    private DcCheck() { }

    public enum Mode { ALL, TRAFFIC_ONLY, GRID_ONLY;
        static Mode parse(String value) {
            return switch (value.toLowerCase(Locale.ROOT)) {
                case "all" -> ALL;
                case "traffic-only" -> TRAFFIC_ONLY;
                case "grid-only" -> GRID_ONLY;
                default -> throw new IllegalArgumentException("Unknown check mode: " + value);
            };
        }
    }

    public record CheckResult(List<String> errors, List<String> warnings,
                              String report, Path reportPath) {
        public boolean valid() { return errors.isEmpty(); }
    }

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println("DcCheck [--check] [--traffic-only | --grid-only] <study.conf> [--route <routeId>]");
            return;
        }
        String conf = null;
        String routeId = null;
        Mode selectedMode = null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--check".equals(arg)) {
                continue;
            } else if ("--traffic-only".equals(arg) || "--grid-only".equals(arg)) {
                Mode next = Mode.parse(arg.substring(2));
                if (selectedMode != null && selectedMode != next)
                    throw new IllegalArgumentException("--traffic-only and --grid-only are mutually exclusive");
                selectedMode = next;
            } else if ("--route".equals(arg)) {
                if (++i == args.length || args[i].isBlank()) {
                    throw new IllegalArgumentException("--route requires a route ID");
                }
                routeId = args[i];
            } else if (arg.startsWith("--") || conf != null) {
                throw new IllegalArgumentException("Unexpected argument: " + arg);
            } else {
                conf = arg;
            }
        }
        if (conf == null) {
            throw new IllegalArgumentException("Usage: DcCheck <study.conf> [--route <routeId>]");
        }
        DcStudyContext context = DcStudyContextLoader.load(conf);
        CheckResult result = selectedMode == null ? run(context, routeId) : run(context, routeId, selectedMode);
        System.out.print(InputCheckDiagnostics.consoleSummary(result.report(), result.errors(), result.warnings()));
        System.out.println("Check report: " + result.reportPath());
        if (!result.valid()) {
            throw new IllegalArgumentException("Input check failed: " + result.errors().size() + " error(s)");
        }
    }

    static List<org.supply.track.TrackRouteDiagram.ObjectPoint> supplyPoints(GridModel grid, CalculationNetwork network) {
        List<org.supply.track.TrackRouteDiagram.ObjectPoint> objects = new ArrayList<>();
        for (var element : network.elements()) {
            String id, nodeId;
            if (element instanceof org.supply.solver.model.DiodeSubstationElement sub) {
                id = sub.id(); nodeId = sub.feedingNodeId();
            } else if (element instanceof org.supply.solver.model.ThyristorSubstationElement sub) {
                id = sub.id(); nodeId = sub.feedingNodeId();
            } else { continue; }
            Set<String> terminals = new HashSet<>(List.of(nodeId));
            boolean changed;
            do {
                changed = false;
                for (var branch : network.branches()) {
                    if (!branch.id().startsWith("internal_")) { continue; }
                    if (terminals.contains(branch.fromNodeId())) changed |= terminals.add(branch.toNodeId());
                    if (terminals.contains(branch.toNodeId())) changed |= terminals.add(branch.fromNodeId());
                }
            } while (changed);
            // Include external switchgear terminals on both tracks. The source
            // node itself may be anchored to just one of those tracks.
            for (var gear : grid.getSwitchGears()) {
                if (!gear.installationId().equals(id)) continue;
                Set<String> lineNodes = new HashSet<>();
                for (var line : grid.getLines()) {
                    lineNodes.add(line.getFromNode().getNodeId());
                    lineNodes.add(line.getToNode().getNodeId());
                }
                terminals.clear();
                for (var terminal : gear.terminals())
                    if (lineNodes.contains(terminal.nodeId())) terminals.add(terminal.nodeId());
            }
            // Diagram coordinates must be railway coordinates from input, not model metres.
            for (var node : grid.getNodes()) {
                if (terminals.contains(node.getNodeId())) {
                    objects.add(new org.supply.track.TrackRouteDiagram.ObjectPoint("substation", id,
                            org.supply.track.RwyCoordinateParser.parse(node.getPositionRwy())));
                }
            }
        }
        return objects;
    }

    /** selectedRouteId filters only topology output; all routes and traffic are checked. */
    public static CheckResult run(DcStudyContext context, String selectedRouteId) throws Exception {
        Mode mode = context.scenario().hasPath("check.mode")
                ? Mode.parse(context.scenario().getString("check.mode")) : Mode.ALL;
        return run(context, selectedRouteId, mode);
    }

    public static CheckResult run(DcStudyContext context, String selectedRouteId, Mode mode) throws Exception {
        Objects.requireNonNull(mode, "mode");
        boolean checkGrid = mode != Mode.TRAFFIC_ONLY;
        boolean checkTraffic = mode != Mode.GRID_ONLY;
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        StringBuilder detail = new StringBuilder();
        // Validate original definitions: split calculation branches may legitimately share sourceId.
        if (checkGrid && context.dcsim().hasPath("grid.lines")) {
            Set<String> lineIds = new HashSet<>();
            stage("Unique input line IDs", errors, detail, () -> {
                Set<String> duplicates = new LinkedHashSet<>();
                for (var line : context.dcsim().getConfigList("grid.lines")) {
                    String id = line.getString("line_id");
                    if (!lineIds.add(id)) { duplicates.add(id); }
                }
                if (!duplicates.isEmpty()) {
                    throw new IllegalArgumentException("Duplicate input line_id: " + String.join(", ", duplicates));
                }
                return Boolean.TRUE;
            });
        }

        GridModel grid = checkGrid ? stage("Grid and installation input", errors, detail,
                () -> new GridModelLoader().load(context.dcsim())) : null;
        LoadedTrackModel track = stage("Track input", errors, detail,
                () -> new TrackConfigLoader().load(context.dcsim(), context.confFile()));
        SystemParameters parameters = checkGrid ? stage("System parameters", errors, detail,
                () -> new SystemParametersFactory().build(context.dcsim())) : null;
        List<Route> routes = !checkGrid ? null : stage("Route definitions", errors, detail,
                () -> mode == Mode.GRID_ONLY && !context.dcsim().hasPath("traffic.routes")
                        ? List.of() : new RouteFactory().build(context.dcsim().getConfig("traffic")));

        TrainCurrentLimitFactory.Limits currentLimits = !checkTraffic || parameters == null ? null
                : stage("Train current limits", errors, detail,
                () -> new TrainCurrentLimitFactory().buildForStudy(context.dcsim(), parameters.iMaxA()));

        TrackTransformService transform = track == null ? null : new DefaultTrackTransformService(track);
        CalculationNetwork network = null;
        if (checkGrid && grid != null && transform != null) {
            network = stage("Calculation network (no solve)", errors, detail,
                    () -> new CalculationNetworkBuilder(transform).buildBase(grid));
        } else {
            detail.append(checkGrid ? "SKIP Calculation network: grid or track input failed\n"
                    : "SKIP Electrical checks: traffic-only mode\n");
        }
        if (track != null) {
            List<org.supply.track.TrackRouteDiagram.ObjectPoint> objects = new ArrayList<>();
            if (network != null) {
                objects.addAll(supplyPoints(grid, network));
            } else if (checkGrid) {
                warnings.add("Track band diagrams omit substations: calculation network unavailable");
            }
            try {
                org.supply.track.TrackRouteDiagram.write(track, selectedRouteId,
                        context.exportDirectory().getParent().resolve("checks"), detail, warnings, objects);
            } catch (IOException failure) {
                warnings.add("Track route diagram export failed: " + failure.getMessage());
            }
        }
        if (network != null && routes != null) {
            ElectricalRouteCheck.Result routeCheck =
                    ElectricalRouteCheck.inspect(network, routes, selectedRouteId);
            errors.addAll(routeCheck.errors());
            warnings.addAll(routeCheck.warnings());
            detail.append("Network: ").append(network.nodes().size()).append(" nodes, ")
                    .append(network.branches().size()).append(" branches\n");
            detail.append(routeCheck.topology());
            try {
                Map<String,Double> ohmPerM = new LinkedHashMap<>();
                for (var line : context.dcsim().getConfigList("grid.lines")) {
                    ohmPerM.put(line.getString("line_id"), line.getDouble("resistance_ohm_per_m"));
                }
                Map<String,org.supply.track.RwyCoordinate> railwayPositions=new LinkedHashMap<>();
                for(var node:grid.getNodes()) {
                    railwayPositions.put(node.getNodeId(),
                            org.supply.track.RwyCoordinateParser.parse(node.getPositionRwy()));
                }
                var schematicContext=new org.supply.solver.build.RouteSchematic.Context(
                        railwayPositions,track.getJunctions());
                ElectricalTopologyGraph.write(network, routes, selectedRouteId,
                        context.exportDirectory().getParent().resolve("checks"), detail, warnings, ohmPerM,schematicContext);
            } catch (IOException failure) {
                warnings.add("Topology graph export failed: " + failure.getMessage());
            }
        } else {
            if (checkGrid) detail.append("SKIP Electrical route topology: network or routes unavailable\n");
        }
        if (network != null && parameters != null && network.nodes().stream()
                .noneMatch(node -> Objects.equals(node.id(), parameters.referenceNodeId()))) {
            errors.add("Unknown system reference node: " + parameters.referenceNodeId());
        }

        if (checkTraffic) {
            Path temporary = Files.createTempDirectory("dc-input-check-");
            try {
                Path runCsv = stage("RunExcel traffic export and leg timing", errors, detail, () -> {
                    new RunCsvWriter().write(context.dcsim(), context.confFile(), temporary);
                    return temporary.resolve("run.csv");
                });
                if (runCsv != null) {
                    List<RunSample> samples = stage("Generated traffic CSV", errors, detail,
                            () -> new RunSampleLoader().load(runCsv));
                    if (samples != null) {
                        if (samples.isEmpty()) {
                            warnings.add("No train samples in the simulation window; train placement was not checked");
                        } else if (mode == Mode.TRAFFIC_ONLY) {
                            TrafficInputCheck.inspect(samples, transform, errors, detail);
                        } else if (network != null && parameters != null && routes != null && currentLimits != null) {
                            checkPlacements(samples, network, transform, parameters, routes, currentLimits,
                                    errors, detail);
                        } else {
                            TrafficInputCheck.inspect(samples, transform, errors, detail);
                            detail.append("SKIP Train placement: network, routes or parameters unavailable\n");
                        }
                        if (track != null) {
                            stage("Planned graphical timetable", errors, detail, () -> {
                                NetworkInputCsvWriter inputWriter =
                                        new NetworkInputCsvWriter();
                                inputWriter.writeTrackStations(
                                        track, temporary.resolve("track_stations.csv")
                                );
                                inputWriter.writeTrackSegments(
                                        track, temporary.resolve("track_segments.csv")
                                );
                                TimetableRotationWriter.write(
                                        context.dcsim(),
                                        context.exportDirectory().getParent().resolve("checks")
                                );
                                DcReporter.writePlannedGraphicalTimetable(
                                        mode == Mode.TRAFFIC_ONLY ? withoutGrid(context) : context,
                                        temporary,
                                        samples,
                                        transform,
                                        context.exportDirectory().getParent()
                                                .resolve("checks")
                                );
                                return Boolean.TRUE;
                            });
                        } else {
                            detail.append("SKIP Planned graphical timetable: track input failed\n");
                        }
                    }
                }
            } finally {
                try {
                    deleteTemporary(temporary);
                } catch (IOException failure) {
                    warnings.add("Could not remove temporary check directory " + temporary
                            + ": " + failure.getMessage());
                }
            }

        } else {
            detail.append("SKIP Traffic export, train placement and planned graphical timetable: grid-only mode\n");
        }

        StringBuilder report = new StringBuilder("DC INPUT CHECK\n");
        report.append("Mode: ").append(mode).append('\n');
        report.append("Study: ").append(context.studyId()).append('\n');
        report.append("Configuration: ").append(context.confFile()).append('\n');
        report.append("Status: ").append(errors.isEmpty() ? "PASS" : "FAIL")
                .append("; errors=").append(errors.size())
                .append("; warnings=").append(warnings.size()).append("\n\n");
        for (String error : errors) { report.append("ERROR ").append(error).append('\n'); }
        for (String warning : warnings) { report.append("WARNING ").append(warning).append('\n'); }
        report.append("\n").append(detail);
        report.append("\nScope: ").append(switch (mode) {
                    case ALL -> "input parsing, existing loader validation, route adjacency and exported train placement.";
                    case TRAFFIC_ONLY -> "traffic export, leg timing and positioning against track data; no electrical checks.";
                    case GRID_ONLY -> "grid input, system parameters, network topology and configured electrical routes; no timetable checks.";
                }).append("\n")
                .append("No timestep was solved. PASS does not guarantee convergence or power availability.\n")
                .append("Each input loader reports its first failure; later dependent checks may be skipped.\n");
        if (checkGrid) report.append("Routes are checked for electrical adjacency, not a unique directed traversal.\n");

        Path checkDirectory = context.exportDirectory().getParent().resolve("checks");
        Files.createDirectories(checkDirectory);
        String suffix = switch (mode) {
            case ALL -> "_input_check.txt";
            case TRAFFIC_ONLY -> "_traffic_input_check.txt";
            case GRID_ONLY -> "_grid_input_check.txt";
        };
        Path reportPath = checkDirectory.resolve(context.studyId() + suffix);
        Files.writeString(reportPath, report, StandardCharsets.UTF_8);
        return new CheckResult(List.copyOf(errors), List.copyOf(warnings),
                report.toString(), reportPath);
    }

    private static void checkPlacements(List<RunSample> samples, CalculationNetwork network,
                                        TrackTransformService transform, SystemParameters parameters,
                                        List<Route> routes, TrainCurrentLimitFactory.Limits currentLimits, List<String> errors, StringBuilder detail) {
        TrainNodeInserter inserter = new TrainNodeInserter(parameters, routes, currentLimits.maxima(), currentLimits.curves());
        Set<String> knownRoutes = new HashSet<>();
        for (Route route : routes) knownRoutes.add(route.id());
        int errorsBeforePlacement = errors.size();
        Set<PlacementKey> checked = new HashSet<>();
        TrafficInputCheck.inspect(samples, transform, errors, detail, located -> {
            RunSample sample = located.sample();
            CalculationTrainPosition train = located.train();
            if (!routes.isEmpty() && !knownRoutes.contains(train.routeId())) {
                errors.add("Train " + train.trainId() + ": unknown route " + train.routeId());
                return;
            }
            PlacementKey key = new PlacementKey(train.routeId(), train.sectionId(), train.trackId(), train.positionM());
            if (!checked.add(key)) return;
            try {
                inserter.insertTrainNodes(network, List.of(train));
            } catch (Exception failure) {
                errors.add(InputCheckDiagnostics.placementFailure(sample.timeS(), train, failure));
            }
        });
        detail.append(errors.size() == errorsBeforePlacement ? "PASS Train placement\n" : "FAIL Train placement\n");
        detail.append("Electrical placement: ").append(checked.size())
                .append(" distinct route/track/position combinations checked\n");
    }

    /** In traffic-only mode even a supplied grid must not influence the GT. */
    private static DcStudyContext withoutGrid(DcStudyContext context) {
        return new DcStudyContext(context.confFile(), context.workingDirectory(),
                context.scenario().withoutPath("dcsim.grid"), context.dcsim().withoutPath("grid"),
                context.studyId(), context.studyName(), context.studyDescription(),
                context.exportDirectory(), context.resultDirectory());
    }

    private record PlacementKey(String routeId, String sectionId, String trackId, double positionM) { }

    private interface CheckedSupplier<T> { T get() throws Exception; }

    private static <T> T stage(String name, List<String> errors, StringBuilder detail,
                               CheckedSupplier<T> action) {
        try {
            T result = action.get();
            detail.append("PASS ").append(name).append('\n');
            return result;
        } catch (Exception failure) {
            errors.add(name + ": " + message(failure));
            detail.append("FAIL ").append(name).append('\n');
            return null;
        }
    }

    private static String message(Exception failure) {
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    private static void deleteTemporary(Path directory) throws IOException {
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
