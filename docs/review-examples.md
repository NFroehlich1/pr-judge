# Review examples for reuse and resource costs

Use the [review process](../review/review-process.md#before-writing-code) and
[PR template](../review/pull-request-template.md). These examples show what
to look for with the tools already in a project.

## A proposed Java parser dependency

A contributor wants to flag calls with adjacent boolean literals. Before
writing code, search the target branch in a local Git checkout. Replace
`origin/main` if the project uses a different base. Use the current remote
revision and record its ID. Run both command blocks in the same shell.

```sh
base=$(git rev-parse --verify 'origin/main^{commit}')
git grep -l -E 'JavacTask|TreeScanner|extends JavaSourceCheck' "$base" -- '*.java'
```

In the pilot project this finds a JDK parser in `JavaSourceCheck.findIn`.
Three checks extend it. Reading the tests reveals that
`HumanReadabilityTest.AdjacentFlagFinder` already visits method calls and
constructors. An empty search elsewhere calls for a search by behavior and
a look at neighboring tests.

**Contributor decision · Q07.02** — Keep the existing rule and parser. If
only the message needs improvement, change the assertion text. A second
parser would need a concrete case the supported traversal cannot handle.

**Independent check · Q07.04, Q15.01** — Exercise isolated inputs and inspect
the actual report. The expected outcomes are independent of the analyzer.

| Input | Expected reports |
| --- | --- |
| `send(true, false)` | One at the second literal |
| `new Job(false, true)` | One at the second literal |
| `send(true, attempts, false)` | None |
| `"send(true, false)"` inside a string | None |

For a committed candidate, compare the tested revision with the current base.
The commands below assume the candidate is checked out at `HEAD`. For a merge
queue use the actual group revision. A diff can locate changes, but cannot
replace tests or a resolved dependency report.

```sh
candidate=$(git rev-parse --verify 'HEAD^{commit}')
git diff --no-ext-diff --no-textconv --stat "$base" "$candidate"
git grep -l -E 'JavacTask|TreeScanner|extends JavaSourceCheck' "$candidate" -- '*.java'
```

If the base moves, refresh both revisions and repeat the comparison. Check
whether a parallel change already supplies the required behavior.

## How to assess a dependency change

A direct declaration can make an existing import explicit while leaving the
resolved versions and shipped artifact unchanged. Check the clean build and
remaining Q15 obligations before scoring it. A second decoder
that duplicates the supported contract and adds avoidable maintenance earns
1 under Q15. A new package name alone proves neither outcome.

[Envoy](https://github.com/envoyproxy/envoy/blob/main/DEPENDENCY_POLICY.md) restricts duplicate dependencies in its core. [Chromium](https://chromium.googlesource.com/chromium/src/+/main/docs/adding_to_third_party.md) asks for alternatives and the cost in build time and binary size. [Bazel](https://bazel.build/concepts/dependencies) explains why relying on an indirect import is fragile. [Google’s review guide](https://google.github.io/eng-practices/review/reviewer/looking-for.html) calls out speculative abstractions.

## Two changes share one flash budget

Use the [edge profile](../review/profiles/edge.md) for constrained deployments.
The following synthetic measurements use the same build and workload.

| Tested revision | Release | Base | Candidate | Change vs release / base | Ceiling | Margin | Q11 result |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| Change A alone | 250 KiB | 252 KiB | 255 KiB | +5 / +3 KiB | 256 KiB | +1 KiB | Within limit |
| Change B alone | 250 KiB | 252 KiB | 255 KiB | +5 / +3 KiB | 256 KiB | +1 KiB | Within limit |
| Combined build | 250 KiB | 252 KiB | 258 KiB | +8 / +6 KiB | 256 KiB | −2 KiB | 0 · Failed |

Use the measured combined build. Adding the two individual deltas can give a
wrong answer when the linker shares or removes code. Missing combined evidence
leaves the new review unverified.

Use existing reports first. [ESP-IDF](https://docs.espressif.com/projects/esp-idf/en/stable/esp32/api-guides/tools/idf-size.html) can compare sizes by component. Zephyr separates [ROM and RAM reports](https://docs.zephyrproject.org/latest/develop/optimizations/tools.html) from [runtime thread measurements](https://docs.zephyrproject.org/latest/services/debugging/thread-analyzer.html). [Abseil](https://abseil.io/fast/70) discusses validating local optimizations in the application. The [Rust compiler project](https://rustc-dev-guide.rust-lang.org/tests/perf.html) combines individual PR runs with longer-term performance tracking.

## Why line count is a poor acceptance test

In a local C experiment, three functions returned the smaller of an unsigned byte and 100. Apple Clang 21.0.0 compiled each separately for Cortex-M4 with `-target arm-none-eabi -mcpu=cortex-m4 -mthumb -ffreestanding -c`. Both `-Oz` and `-O2` gave these section sizes.

| Implementation | Source lines | .text | .rodata |
| --- | ---: | ---: | ---: |
| Single conditional expression | 1 | 8 B | 0 B |
| Named limit, early return | 7 | 8 B | 0 B |
| Precomputed lookup for all 256 inputs | 19 | 12 B | 256 B |

The first two produced identical instruction bytes at each optimization level. All three passed all 256 inputs on the macOS ARM64 host. Each object also contained the same 8 B of unwind index data, excluded above. This experiment measures object sections only. Final firmware size, device timing and energy require separate observations.
