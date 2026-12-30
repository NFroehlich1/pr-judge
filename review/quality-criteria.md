# Quality criteria

Use these IDs in plans, findings and the [review matrix](pull-request-template.md).
Consider every category for each change. Use the [review process](review-process.md)
to select the relevant checks and record the reason for exclusions. One observation
can support several IDs if it actually answers each question.

## Q01 Functional Correctness

- **Q01.01 Expected behavior** — Trace a representative input through the public interface. Compare the result with the stated requirement.
- **Q01.02 Side effects** — Check both the returned result and the resulting state, including files, events and persistent data.
- **Q01.03 Invariants** — Identify what must remain true across operations. Check a neighboring case that should stay unchanged.

## Q02 Algorithmic Quality

- **Q02.01 Time complexity** — Identify the input sizes and count the dominant operations as each size grows.
- **Q02.02 Space complexity** — Identify what stays in memory, for how long and how peak storage grows.
- **Q02.03 Data structure selection** — Compare lookup, insertion, ordering and deletion needs with the chosen structure.
- **Q02.04 Redundant computation** — Trace repeated parsing, scans, queries and conversions on one operation. Can an existing pass or computed result serve the next step without changing ordering or freshness?
- **Q02.05 Scalability** — Predict the first limiting operation at 10× or 100× input. Verify material claims under Q11.
- **Q02.06 Alternative solutions** — Compare the current approach with the simplest viable alternative on the same inputs.
- **Q02.07 Worst case** — Try skewed, repeated, empty or unusually large inputs. Check termination and growth.
- **Q02.08 Trade-offs** — State what extra complexity buys and which assumption would change the decision.
- **Q02.09 Work per operation** — Locate copies, allocations, locks and I/O inside repeated paths. Check which work can move out of a loop and which protects data lifetime or isolation. Measure material costs under Q11.

## Q03 Human Readability

- **Q03.01 Intent clarity** — Read the caller and test first. Explain what the operation does and how failure is signaled.
- **Q03.02 Cognitive complexity** — Count the decisions and pieces of state a reader must remember together. Simplify where they interact.
- **Q03.03 Magic values** — Give opaque limits, sentinel values and repeated policy values a meaningful name. Keep obvious examples local.
- **Q03.04 Intermediate variables** — Name meaningful steps in chained expressions. Remove aliases that simply repeat another name.
- **Q03.05 Control flow** — Trace the common path and each early exit. Look for hidden fall-through and nested conditions.
- **Q03.06 Abstraction level** — Check whether orchestration is interrupted by unrelated low-level details.
- **Q03.07 Unit clarity** — Identify the unit of each duration, size, amount and rate at the call site.
- **Q03.08 Comment quality** — Verify that comments explain a current constraint, decision or edge case.
- **Q03.09 Beginner comprehension** — Follow one example from input to result as a newcomer. Record where the reader must guess. Label a reviewer walkthrough as inspection.

## Q04 Naming & Semantics

- **Q04.01 Domain vocabulary** — Trace the same concept across callers, tests and documentation. Check that different concepts have distinct names.
- **Q04.02 Operation names** — Check that verbs reveal side effects and predicates make both branches understandable.
- **Q04.03 Parameters and results** — Read a real call. Can a reader distinguish similar arguments, flags, missing results and empty results?

## Q05 Software Design

- **Q05.01 Single responsibility** — Describe the component's responsibility and what would make it change.
- **Q05.02 Encapsulation** — Try to construct or update a value through another path. Can it bypass its invariant?
- **Q05.03 Separation of concerns** — Trace where decisions, I/O, presentation and persistence meet.
- **Q05.04 Cohesion** — Check whether operations grouped together serve the same purpose.
- **Q05.05 Coupling** — Trace which unrelated components would have to change if one rule changed.
- **Q05.06 Dependency direction** — Follow imports and runtime dependencies. Check for cycles and forbidden shortcuts.
- **Q05.07 Domain modeling** — Identify concepts that can be confused or combined incorrectly. Check how the chosen types represent them.
- **Q05.08 Appropriate abstraction** — For a new type, interface or forwarding layer, try calling the existing owner directly. Which current behavior, invariant or boundary would be lost? Show the caller or contract that needs it.
- **Q05.09 Language idioms** — Compare with idiomatic constructs in this language and nearby code. Choose the simplest fitting representation.
- **Q05.10 Public surface** — Identify a present consumer of each new public operation, extension point or setting. Check whether an existing option or a narrower internal change meets the same need.

## Q06 Maintainability

- **Q06.01 Change locality** — Walk through a plausible follow-up change. List the places needing edits and why.
- **Q06.02 Safe evolution** — Check how a maintainer can find, exercise and safely change the affected behavior.
- **Q06.03 Scope** — Account for every changed file. Identify unrelated edits, unused branches and obsolete configuration.
- **Q06.04 Superseded paths** — Trace the callers and supported versions of the old implementation. Remove obsolete paths and switches. For a temporary fallback, name the owner and the condition for removal.

## Q07 Reusability & Consistency

- **Q07.01 Rule ownership** — Locate the authoritative definition of each rule. Trace all consumers, including configuration.
- **Q07.02 Existing building blocks** — Before adding code, find the nearest rule, helper, fixture or extension point by behavior and data type. Check the standard library and supported dependencies. Record the chosen path or the specific gap in the closest alternative.
- **Q07.03 Independent expectations** — Reuse setup while keeping expected public results independent of the implementation.
- **Q07.04 Equivalent behavior** — When a plausible match exists, compare both paths on a normal input and a distinguishing boundary. Check errors, side effects, ownership and cost. Reuse a matching path. Explain any material difference that warrants separation.
- **Q07.05 Parallel changes** — Check new definitions against the latest base and other changes in the merge candidate. Repeat the comparison if either changes. Locate both definitions before reporting a duplicate.

## Q08 Error Handling

- **Q08.01 Boundaries** — Exercise the limit, the nearest invalid value and missing or malformed input where relevant.
- **Q08.02 Failure semantics** — Cause a specific failure. Verify the reported reason and the caller's next action.
- **Q08.03 State after failure** — Inspect persisted changes, output and cleanup after a rejection or partial operation.

## Q09 Security & Privacy

- **Q09.01 Trust and permissions** — Identify the actor and permitted actions. Test an allowed operation, missing authority and a different owner where applicable.
- **Q09.02 Data exposure** — Inspect output, errors, logs, metrics and artifacts for sensitive inputs using synthetic data.
- **Q09.03 Isolation** — Verify that denied operations leave protected state unchanged and that data stays within its intended scope.
- **Q09.04 Web application risks** — For web applications and their delivery paths, apply the [OWASP Top 10:2025 profile](profiles/web-security.md). Record the outcome and evidence for each risk under Q09.

## Q10 Reliability & Resilience

- **Q10.01 Repetition** — Repeat an operation or deliver an event twice. Check the intended number of effects.
- **Q10.02 Concurrency** — Control the order of overlapping operations, including a late completion. Inspect final state.
- **Q10.03 Recovery** — Simulate interruption, timeout or dependency failure. Check bounded retries, cleanup and the next successful operation.

## Q11 Performance & Efficiency

- **Q11.01 Workload and budget** — Define representative sizes, a metric, units and an acceptance threshold or baseline before measuring.
- **Q11.02 Resource use** — Check relevant CPU, peak memory, I/O, network or query counts. Identify repeated or unbounded work.
- **Q11.03 Measurement** — Compare like-for-like runs. Record conditions, variation and throughput or latency at the relevant load. Distinguish estimates from measurements.
- **Q11.04 Cumulative cost** — For a budgeted resource, compare the actual merge candidate with the current base, the fixed release reference and each applicable limit. Report the remaining margin per target. Apply the [edge profile](profiles/edge.md) for constrained deployments.

## Q12 Testability & Test Quality

- **Q12.01 Observable assertions** — Check success, failure and a neighboring behavior using independently known outcomes.
- **Q12.02 Fault detection** — Reproduce the original bug or introduce one isolated fault. Verify that the intended assertion detects it for the right reason.
- **Q12.03 Isolation** — Repeat tests or vary execution order. Check that clocks, resources, fixtures and shared state are controlled.
- **Q12.04 Coverage of the actual path** — Trace the test to the changed code. Check what mocks, skipped tests or disabled features leave unverified.

## Q13 Compatibility

- **Q13.01 Existing consumers** — Run an existing caller, saved example or documented command against the change.
- **Q13.02 Stored data** — Exercise an upgrade with representative existing data and inspect it after the transition.
- **Q13.03 Deployment** — Check relevant platform versions, mixed-version operation, rollout order and recovery from an interrupted upgrade.

## Q14 Observability

- **Q14.01 Diagnosis** — Trigger a known failure. Can the operator distinguish its cause and locate the affected operation?
- **Q14.02 Measurement semantics** — Check units, aggregation, missing values versus zero and double counting.
- **Q14.03 Operational impact** — Check that diagnostic volume and label sets stay bounded. Apply Q09 to their contents.

## Q15 Dependency Management

- **Q15.01 Necessity** — For each new dependency or optional feature, state the requirement left open by Q07.02. Compare the smallest supported feature set and a simple local solution where safe. Distinguish a new capability from explicitly declaring an existing direct use.
- **Q15.02 Impact** — Check direct and transitive version compatibility, maintenance, licensing, relevant security advisories and distribution terms. Name the update owner and what replacement or removal would involve.
- **Q15.03 Reproducibility** — Exercise setup or packaging from a clean environment when inputs change. Check that test-only dependencies stay isolated.
- **Q15.04 Dependency graph** — Compare resolved dependencies before and after, separately for build, test and runtime. Count direct and transitive changes. Investigate unused packages, duplicate capabilities, multiple versions and direct imports relying on transitive availability.
- **Q15.05 Delivery cost** — Inspect what reaches the release artifact, including bundled code and default features. Attribute changes in clean build time and shipped size. Check whether narrower features remove the cost while preserving behavior.

## Q16 Documentation & Accessibility

- **Q16.01 Instructions** — Follow changed instructions from the stated starting point. Check links, prerequisites and expected output.
- **Q16.02 User interaction** — Complete the affected flow with the relevant input methods and assistive features. Verify that feedback is perceivable.
- **Q16.03 Recovery guidance** — Check that a user can understand an error, correct it and resume without losing unrelated work.
