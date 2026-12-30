# Java

Use for Java production code, tests, helpers and framework configuration.
Read a caller and a test before opening the implementation. Select rows that
can expose a regression and report them under the [shared criteria](../quality-criteria.md).

| Check IDs | Baseline | Additional challenge |
| --- | --- | --- |
| Q03.03, Q03.04, Q03.07, Q04.03 | Read constructor and method calls. Name meaningful intermediate results, opaque fixture values and limits with their units. | Try to distinguish adjacent arguments of the same type using only the call site. |
| Q05.02, Q05.07, Q05.09 | Place invariants on the type responsible for them. Check construction, mutation and equality. Consider a record for a value with stable components. | Change an input collection after construction. Confirm that the object retains its intended state. |
| Q05.03, Q05.06, Q06.01 | Trace dependencies between domain logic, transports, frameworks and persistence. Identify the owner of a likely rule change. | Check the compiled dependency graph for cycles and accidental shortcuts. |
| Q05.08, Q07.02, Q07.04 | Before a new type or utility, check the owning class, existing test helpers and JDK APIs. Exercise the closest alternative on an invalid or boundary input. | Bypass a forwarding class in a trial. Check whether validation, transactions or resource ownership change. |
| Q08.02, Q10.03 | Trace exceptions, causes and resource ownership. Verify cleanup on success and failure. | Simulate a failure during a write and verify that the next operation can acquire the resource. |
| Q10.02, Q12.03 | For shared state, coordinate concurrent callers with explicit signals and bounded waits. Assert results and side effects. | Reverse completion order or fail one caller. Check that a later operation still succeeds. |
| Q07.03, Q12.02 | Keep test setup reusable and expected contract values independent. Verify the specific failure reason. | Change the production limit in an isolated copy. The boundary assertion should fail for that value. |
| Q13.03, Q15.03 | Check supported JDKs, build configuration and the packaged artifact when relevant. | Inspect the artifact for test-only classes, resources and configuration. |
| Q15.01, Q15.04, Q15.05 | Compare resolved modules and plugins by scope. Confirm direct imports have a declared dependency. Inspect the packaged JAR or image for duplicate versions and optional features. | Disable a proposed module or feature in an isolated build. Check the relevant path, packaged size and a neighboring operation. |

Use the project's configured build tool and supported JDK. For wiring or
transaction changes, exercise the real framework path. A test that calls a
constructor directly cannot establish that the container applies its configuration.
