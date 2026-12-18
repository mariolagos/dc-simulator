# Troubleshooting Train Leg Global Calculations

## Purpose

The `dcTrainLegGlobal` task calculates electrical energy and energy deviations for individual train legs.

When a complete matching leg cannot be found, the task provides diagnostic information to help users identify and correct input and configuration errors.

## Profile prefix

The `--profile-prefix` parameter specifies the literal filename prefix used to select BA profiles.

Example:

```bat
--profile-prefix NorRos25_timetable_
```

An explicitly supplied prefix is used without adding separators or wildcard characters. Matching is case-insensitive.

Include an underscore or another separator explicitly when required to distinguish between similar filenames.

If the parameter is omitted, the default prefix is the train identifier from the global workbook followed by an underscore.

## Detailed diagnostics

Detailed matching diagnostics are disabled by default.

To enable them, supply:

```bat
--verbose true
```

To explicitly disable them, supply:

```bat
--verbose false
```

When using a batch script, ensure that the parameter is forwarded to the Java application.

## Diagnostic codes

| Code | Description |
|---|---|
| `PLANNED_LEGS` | Number of planned leg candidates examined. |
| `PROFILE_MATCHES` | Candidates matching the prefix, departure station, arrival station and calculation type. |
| `PREFIX_MISMATCH` | Filename does not start with the required prefix. |
| `FROM_MISMATCH` | Departure station does not match. |
| `TO_MISMATCH` | Arrival station does not match. |
| `SHEET_MISMATCH` | Calculation type does not match the profile sheet. |
| `NO_SAMPLES` | No simulation samples are available for the candidate train. |
| `START_NOT_COVERED` | Simulation samples do not cover the leg start. |
| `END_NOT_COVERED` | Simulation samples do not cover the required leg end. |
| `INVALID_TIME_BOUNDS` | No valid integration interval is available. |
| `SAMPLE_INTERVAL_MISMATCH` | Recorded samples do not follow the expected sampling interval. |
| `MISSING_ACTUAL_POWER` | Required actual power samples are missing. |
| `MISSING_REQUESTED_POWER` | Required requested power samples are missing. |
| `ROUTE_MISMATCH` | Recorded electrical route does not match the planned route. |
| `COMPLETE_MATCHES` | Number of complete matches when matching fails (zero). |

Only the first rejection reason is recorded for each candidate.

Detailed diagnostics currently apply to matching based on a supplied study configuration (`--study-conf`).

Diagnostic blocks are printed only when no complete matching leg is found.

## Troubleshooting procedure

1. Read the ordinary error message.
2. Check the required prefix against the available BA filenames.
3. Enable detailed diagnostics if the cause remains unclear.
4. Identify the rejection reason.
5. Check and correct the relevant input or configuration.
6. Repeat the calculation.

Do not modify numerical tolerances or matching criteria to compensate for incorrect input data.

## Example: incorrect profile prefix

```text
LEG MATCH DIAGNOSTICS (first rejection per planned leg)
PLANNED_LEGS=100
PROFILE_MATCHES=0
PREFIX_MISMATCH=100
COMPLETE_MATCHES=0
```

All candidates were rejected during prefix matching. Check the `--profile-prefix` parameter against the filenames used in the traffic configuration.

There is no reason to investigate simulation coverage, power samples or electrical routes until the prefix mismatch has been resolved.

When all candidates are rejected due to a prefix mismatch, the ordinary error message displays the required prefix and up to ten available BA filenames, even when detailed diagnostics are disabled.

## Data confidentiality

Ordinary error messages may contain station names, profile identifiers and filenames.

The detailed diagnostic counter block can be shared separately when requesting technical assistance.

Review all output before sharing it externally.