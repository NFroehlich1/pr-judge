# Database

Use for queries, constraints, migrations, roles and transaction boundaries.
For behavior specific to the database engine, use a disposable instance of the
target engine with representative roles and synthetic data. Record engine
version, schema state and transaction conditions. Use the
[shared criteria](../quality-criteria.md) for scoring.

| Check IDs | Baseline | Additional challenge |
| --- | --- | --- |
| Q01.02, Q08.01 | Check empty, valid and invalid rows, including nulls or exact time boundaries. Read back the committed state. | Exercise the same constraint through a second write path. |
| Q09.01, Q09.03 | Test permitted and forbidden operations as the runtime role. Assert the database's specific reason and unchanged protected data. | Repeat a forbidden action with a predicate matching zero rows. Distinguish denied access from an empty result. |
| Q10.02, Q10.03 | Use separate connections for competing writers. Check commits, rollbacks, uniqueness and final row counts. | Reverse commit order or interrupt a writer while another waits. Verify recovery and lock release. |
| Q13.02, Q13.03 | Test a fresh schema and an upgrade from supported older data. Verify retained values, constraints and effective grants. | Reapply a repeatable setup or simulate a failed upgrade and exercise the documented recovery path. |
| Q02.04, Q11.02, Q11.03 | Inspect query count, plan and representative row volumes. Measure comparable workloads for performance claims. | Change data distribution or selectivity and check whether the chosen plan still fits the budget. |
| Q12.03, Q12.04 | Check isolation between cases. Verify which connection and role each assertion actually uses. | Reorder tests and verify that a failed case does not leave modified data or privileges behind. |

Separate setup privileges from application access. A successful administrator
query says little about the runtime role. Check that a rejection came from the
expected rule before relying on the result.
