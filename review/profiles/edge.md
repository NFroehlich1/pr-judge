# Edge software

Use this profile when code, configuration, a dependency or a build change can
affect a constrained device or gateway. Select affected targets and rows before
testing. Record the reason for exclusions. A documentation edit or a test-only
change with demonstrated isolation can leave device metrics out of scope.

## Set the budget

Use the project's trusted limits and release reference. For each applicable
metric, record the unit, upper or lower bound, workload, measurement window,
repetitions and how variation is handled. Include configured limits on growth.
Review changes to limits separately under the existing policy.

Build the current base and the proposed merge with matching toolchains,
optimization flags and feature sets. Compare with the fixed release using
equivalent conditions. Record revisions, board or host, configuration and
inputs. Separate feature-on and feature-off comparisons.

## Select observations

| Check IDs | Baseline | Additional challenge |
| --- | --- | --- |
| Q11.02, Q15.05 | Compare linked binary, flash and static RAM by component. Inspect bundled libraries and generated code. | Disable the new feature and check which symbols and allocations remain. |
| Q02.09, Q11.02 | Under sustained load, measure peak heap, stack per thread, allocations and bytes copied per completed operation. | Alternate small and maximum payloads to expose retained buffers or fragmentation. |
| Q11.01, Q11.03 | At equal offered load, record throughput, dropped work, CPU per completion and p99 latency. For deadlines include maximum observed delay and misses. | Apply a burst during concurrent background activity and check recovery. |
| Q11.02, Q13.03 | Where startup or battery use matters, measure cold start and energy per useful operation on the target. | Repeat after an interrupted start or a sleep and wake cycle. |
| Q10.03, Q14.03 | Disconnect the consumer and fill the queue. Check bounded backlog, retries and log volume, visible losses and recovery time. | Reconnect repeatedly with diagnostics enabled. Verify the next valid operation. |
| Q07.05, Q11.04 | Rebuild the actual combined revision after a base change. Check overlapping additions and all affected budgets. | Combine two individually passing changes that compete for the same remaining memory. |

A material risk belongs in the baseline even when listed as a challenge.
A percentile alone cannot establish a hard deadline. Object sizes cannot
establish final firmware size or timing on a device.

## Report the result

Use the [PR budget table](../pull-request-template.md#dependency-and-resource-evidence).
For each metric, subtract the release and the base from the candidate separately.
For a ceiling, margin equals limit minus candidate. For a floor, margin equals
candidate minus limit. A negative margin violates an inclusive hard bound.
Apply each configured growth limit as well. Do not average across targets.

For example, a measured 258 KiB build with a 256 KiB flash ceiling has a
margin of −2 KiB. Score Q11 as 0 even when other boards have space.

Use the [shared scores](../scoring.md). If required inputs are missing,
incomparable or inconclusive, record the gap as `?`. Retain any verified
failure. A new target without a release history needs a justified exclusion
for that comparison and still needs its applicable limits and measurements.
