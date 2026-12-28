# Traffic Preprocessor

## Purpose

The traffic preprocessor generates DC simulator traffic templates from an Excel workbook and existing BA calculation files.

It enables reuse of BA legs across multiple runs and train templates without duplicating source data or manually maintaining extensive HOCON configurations.

## Input structure

The Excel workbook contains four sheets:

| Sheet | Columns |
|---|---|
| addresses | id, folder, prefix, sheet |
| legs | address, motoring_and_auxiliaries_in_same_model, auxiliary_power_W |
| runs | id, sequence, legId |
| templates | id, sequence, runId, turnaroundStrategy, turnaroundTime_hms, stationId, synchronizationTime_hms |

### Addresses

An address identifies a collection of BA files through a folder, filename prefix and Excel sheet name.

### Legs

The leg catalogue is generated automatically from the files associated with each address.

Each leg is identified by `addressId:legId`.

The leg identifier is derived from the filename by removing the configured prefix and file extension.

Auxiliary power settings are defined per address.

### Runs

A run is an ordered sequence of legs.

A leg may be reused in multiple runs.

Relative departure times are derived from the BA timetable data.

### Templates

A template is an ordered sequence of runs representing a physical train's operating cycle.

The first run is synchronized using the existing traffic timetable configuration. Subsequent runs are scheduled according to their turnaround strategy.

## Turnaround strategies

### FIXED

The next run starts after a prescribed turnaround time following the arrival of the previous run.

### SYNCHRONIZED

The next run is synchronized to a prescribed departure time at a specified station.

The resulting turnaround time is calculated and checked against the configured minimum turnaround time, if provided.

Synchronization times are not automatically adjusted to resolve turnaround violations.

## Output modes

| Mode | Description |
|---|---|
| CHAINED | Generates one traffic template per physical operating cycle. |
| SPLIT | Generates one traffic template per run. |

SPLIT provides compatibility with the current simulator's handling of directional routes.

The generated configuration uses the existing `dcsim.traffic.templates` structure.

## Execution

Run the preprocessor from the DC simulator project directory:

```bat
set "studyId=<studyId>"
set "scenarioId=<scenariId>"
set "sourceStudyId=<sourceStudyId>"
set "splotProjectDir=C:/pvcs_worktrees/itsolutions-splot/allProjects"
gradlew.bat trafficPreprocess --console=plain ^
  -Pinput="%confDir%/WE_traffic_input.xlsx" ^
  -PtrafficConf="%confDir%/WE_traffic.conf" ^
  -Poutput="%confDir%/WE_traffic_generated.conf" ^
  -Pmode=CHAINED ^
  -Poverwrite=true
```

Supported Gradle properties:

| Property | Description |
|---|---|
| input | Traffic input Excel workbook |
| trafficConf | Existing traffic timetable configuration |
| output | Generated HOCON configuration |
| mode | CHAINED (default) or SPLIT |
| overwrite | Allows replacement of an existing output file |

The preprocessor reports input counts, scheduled runs, turnaround times and validation results.

## Verification

The WE verification scenario contains:

- 2 addresses
- 8 unique BA legs
- 4 runs
- 4 physical train templates
- 24 leg references across the physical train templates

Both output modes have been generated successfully.

The SPLIT configuration has passed traffic-only input validation with zero errors and zero warnings. Graphical timetables have been generated for both WE and NW�SE base routes.

## Current limitations

- Direction reversal while preserving physical train identity is not yet supported by the simulator.
- SPLIT does not represent auxiliary energy consumption during turnaround.
- Energy aggregation across split runs requires separate handling.
- SPLIT timetable entries must be maintained separately.
- Exported departure times are rounded to whole seconds.
- Negative turnaround test cases require additional verification.
- Full semantic equivalence of the CHAINED reference configuration has not been verified.

The preprocessor adapts installation-specific input data to the existing simulator input model. It does not define or extend the simulator's traffic model.
