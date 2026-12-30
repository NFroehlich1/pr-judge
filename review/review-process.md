# Risk-based code review

Review one independently verifiable change at a time. A behavior, its tests and
its documentation normally form one change. Include refactors, configuration,
test helpers and the review process itself. Start before editing.

To reuse this standard, copy this directory into a project and link this file
from its contributor or agent instructions. Keep project commands and required
checks in those instructions. Start with the shared categories even when the
project has no matching profile.

## Before writing code

Start the [review template](pull-request-template.md#scope-and-cases) while
planning. For each new behavior, abstraction or dependency, use Q07.02 to
record one short reuse decision. Group additions that serve the same purpose.
Reviewers repeat the comparison on the final candidate. If a contribution
arrives without planning notes, reconstruct the comparison from the base
and record what you verified.

1. Read a caller and a test. Identify the owner and search the base revision
   for the operation and data type, including synonyms, helpers and fixtures.
2. Try the existing path or its supported extension points first. Check the
   standard library and existing packages. Link the best match or record
   where you searched if none exists.
3. Choose reuse, extension or a new implementation. For new code, name the
   concrete unmet requirement and a case that exposes it. For a new dependency,
   plan the Q15 comparison before adding it.

Example — The existing tick conversion rounds down. A timeout must round up
so it cannot fire early. With a 10 ms tick, a 1 ms request needs one tick.
Keep the elapsed-time counter at zero for that same input.

## Select the checks

1. List the affected callers, outputs, stored state and files. Write down what
   could go wrong, who would notice and how hard recovery would be.
2. Consider all [16 categories](quality-criteria.md). For each applicable category,
   select the relevant check IDs and define a way to observe the result. Record
   why any category is out of scope. Cover all material risks even if several
   fall under one category.
3. Read every profile whose trigger matches the behavior, including indirect
   effects. A profile adds cases to existing IDs. It does not add a second score.
   Use local project instructions for commands and constraints.

| Profile | When to use it |
| --- | --- |
| [Java](profiles/java.md) | Java types, services, framework wiring, tests or runtime behavior change. |
| [Frontend](profiles/frontend.md) | Users interact with a changed view, input, navigation flow or client-side state. |
| [REST API](profiles/rest-api.md) | A change affects an HTTP contract, client, request handling or response. |
| [Database](profiles/database.md) | Queries, persistence, migrations, grants, transactions or stored data change. |
| [Edge](profiles/edge.md) | A change can affect a resource-constrained target, its budgets, build, enabled features or runtime workload. |
| [Web security](profiles/web-security.md) | A web application or API is reviewed, or a change can affect its trust boundaries, client, stored data, configuration, dependencies, build or operations. |

A change may use several profiles or none. For uncovered technologies, derive a
case from the actual interface and failure modes. For example, a CLI export
needs checks for exit status, output and partial files on failure. A model
evaluation needs checks for independent evaluation data and a comparable baseline.
Add a profile only when those cases recur.

## Apply seven steps

| Step | Action | Evidence to keep |
| --- | --- | --- |
| 1. Inspection | Read the caller and test before the implementation. Trace the rule, dependencies and data flow. Complete the [reuse decision](#before-writing-code) for additions. | Starting revision or snapshot, entry point, rule owner and closest match |
| 2. Expectation | Define the intended outcome from an independent requirement, contract or example. | Starting state, action and observable result |
| 3. Verification | Run or inspect the smallest case that can confirm the expectation. Check the result and side effects. | Method, command or code location and actual observation |
| 4. Challenge | Try a case that could disprove the conclusion, such as a boundary, competing operation or deliberate fault. | Specific challenge and result, or what could not be checked |
| 5. Alternative analysis | Independently check the proposed alternative against the implementation. Try removing extra layers and compare behavior and cost under the same constraints. | Both locations, distinguishing case and observed trade-off |
| 6. Regression check | Exercise an unchanged neighbor. Reconcile every changed file. Recheck overlap and budgets on the current merge candidate after fixes or base changes. | Tested revision, prior behavior, final result and remaining gaps |
| 7. Evidence | Apply the [scoring rules](scoring.md) to the final version. Use the [PR template](pull-request-template.md). | Findings, evidence per category and decision per change |

For each change include a success, a failure or boundary, and a neighboring
behavior that must remain stable. One case can answer several questions.
For a high-impact risk such as irreversible data loss, require an explicit
negative or recovery case in the plan. That required case is part of the baseline.
If an important risk emerges later, add it to the plan and recheck the change.

At review time, verify the author's rationale against the actual diff, callers
and tests. A similarity search or AI suggestion can locate candidates. Confirm
the shared contract and the avoidable work before raising a finding. Search
generated or vendored changes by origin and include their delivered cost.
Line count alone cannot establish waste. Preserve useful names, independent
tests and explanations of non-obvious constraints.

## Plan a case

Use the format **ID · Given · When · Expected**. After verification add
**Observed · Method · Reference**. State the environment when it affects the result.
Keep personal data and secrets out of examples and reports.

Example plan for a tool that exports a CSV file, with no technology profile required.

| Check | Given | When | Expected |
| --- | --- | --- | --- |
| Q01.01 | Two rows, one containing a comma | Export and read with an independent CSV reader | Two rows with original values in order |
| Q08.03 | An existing export and a simulated write failure | Try to replace the export | Nonzero exit, original bytes intact, no partial file |
| Q13.01 | An existing script that reads standard output | Run its original command | The same columns and exit status |

These are expectations. Enter observations only after checking the actual change.

## Check the review itself

Trace each claim to a named observation on the final version. Read at least one
test assertion or reproduce a case that would reveal a false pass. For a manual
rule, try a counterexample. A successful build alone cannot establish readability,
response times or permission boundaries. Correct the evidence or the score if
a second reviewer could not reproduce the reasoning.
