# Independent traffic and electrical input checks

`dcCheck` supports three modes. No timestep is solved in any mode.

| Mode | Required input | Checks and output |
| --- | --- | --- |
| `all` (default) | Track, traffic and grid | Existing combined preflight, electrical route checks, train placement and planned graphical timetable |
| `traffic-only` | Track, traffic profiles and timetable | Traffic export and existing leg-timing checks; finite samples, duplicate train/time keys, positioning against track routes; track diagrams and planned graphical timetable |
| `grid-only` | Grid, electrical system parameters and track coordinates | Grid/loaders, input line uniqueness, calculation-network construction, reference node and topology; configured electrical routes if supplied; diagrams |

Track coordinates/views are loaded where needed. These modes do not invoke the
separate comprehensive `trackdataCheck` utility.

## Selecting a mode

With the Java entry point:

```text
DcCheck --traffic-only <study.conf>
DcCheck --grid-only <study.conf>
DcCheck <study.conf>
```

The two mode flags are mutually exclusive. `--check` and `--route <routeId>` remain
supported. The route option filters diagram/topology output; all supplied traffic
and routes are still validated.

For existing Gradle commands that pass only a configuration file, select the mode
at the top level of that configuration:

```hocon
check.mode = "traffic-only"
```

or:

```hocon
check.mode = "grid-only"
```

Then use the normal `dcCheck` invocation, for example:

```bat
gradlew.bat dcCheck --console=plain -Pargs="D:/studies/my-study/conf/run/traffic.conf" -PworkingDir="D:/studies/my-study"
```

An explicit CLI mode takes precedence over `check.mode`. Omit the setting or use
`check.mode = "all"` for the combined check. Invalid mode names are rejected.
The existing Java `run(context, routeId)` API reads that setting; an overload
`run(context, routeId, Mode)` selects a mode explicitly.

## Preparing partial configurations

A traffic-only configuration does not need `dcsim.grid` or electrical system
parameters. Include track and traffic definitions plus study/simulation settings.
Keep the graphical-timetable base-route settings when generating a planned GT.
There is no need to invent an empty grid.

A grid-only configuration does not need a timetable, traffic profiles, or simulation
times. Electrical route definitions under `dcsim.traffic.routes` can still be
supplied without `traffic.timetable` or `traffic.templates`. If they are absent,
the base network is inspected and the report warns that route topology could not
be checked. System reference-node/parameter validation remains enabled.

Required HOCON includes are resolved before checks run. A partial configuration
must omit `include required(...)` entries for unavailable inputs; a mode cannot
make a missing required file parse successfully.

## Reports and planned GT

Reports are written under the existing study `checks` directory:

- Combined: `<studyId>_input_check.txt` (existing name).
- Traffic only: `<studyId>_traffic_input_check.txt`.
- Grid only: `<studyId>_grid_input_check.txt`.

Each report identifies its mode and scope. PASS in a partial mode covers only that
scope. No timestep, network-convergence or power-availability verification occurs.
No new platform-conflict, vehicle-circulation or turnaround-allocation analysis is
introduced; leg timing uses the existing traffic exporter checks.

Traffic-only GT output uses the existing `<studyId>_graphical_timetable*.csv` names.
Electrical markers are omitted, including when a grid was also supplied. GT marker
writing now accepts absent grid data even when electrical route definitions exist.
Grid-only mode creates no timetable CSV or GT manifest.

The checker uses temporary traffic export files and writes permanent output only
to `checks`; existing `exports` and `results` are not modified. Creating/checking GT
CSV is tested here; external sPlot rendering through Gradle is not end-to-end tested.
