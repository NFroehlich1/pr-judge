# Scoring and evidence

Score each [category](quality-criteria.md) for each independent change. Assess
the reviewed version. Report the overall decision separately from the evidence
that supports each score.

## Evidence methods

| Code | Method | What to record |
| --- | --- | --- |
| CR | Code review | File and symbol or section, inspected path and conclusion |
| SA | Static analysis | Check or tool, inspected scope and finding |
| UT | Unit test | Test name, input and observed assertion |
| IT | Integration test | Components, environment and observed result |
| E2E | End-to-end test | Entry point, user-visible result and environment |
| MT | Mutation test | Deliberate change and the exact assertion that detected it |
| BM | Benchmark | Baseline, workload, environment, unit and comparable measurements |
| LT | Load test | Concurrency, duration, workload and results against the budget |
| FT | Fault injection | Simulated failure, observable outcome and recovery |

Identify manual walkthroughs explicitly. A test name read in source is CR.
Use UT, IT or E2E for an executed case. Use SA for a static check that actually
ran. Reference a shared evidence entry when several scores rely on it.

## Category scores

| Score | Status | Required justification |
| --- | --- | --- |
| 0 | 🔴 Fail | A required outcome failed. Show expected and observed behavior. |
| 1 | 🟡 Needs improvement | Direct evidence shows a partial result or a concrete coverage defect. Describe what needs correction. |
| ? | 🔵 Unverified | The check applies but usable evidence is missing, stale, skipped or inconclusive. State the missing check. |
| 2 | 🟢 Pass | Every applicable baseline check is supported by direct, relevant evidence. |
| 3 | 🟢 Excellent | The baseline passes and an additional relevant challenge passes. Name the extra case and its outcome. |
| N/A | ⚪ Not applicable | The change cannot affect this category. Explain why. |

For a category with several checks, report 0 if any required outcome fails.
Otherwise, a confirmed shortcoming takes precedence over missing evidence.
If only evidence is missing, use ?. List every remaining gap.

When all relevant baseline checks pass, award 2. Raise that score to 3 only
if an extra challenge tests a material risk in that category and passes.
Repeating the same assertion adds no challenge. A failed challenge is a finding.

A missing result differs from an observed defect. For example, a skipped browser
test leaves behavior unverified. A test that passes despite a reproduced defect
shows a test-quality failure. A known defect cannot become N/A by narrowing scope.

For reuse and cost checks, distinguish a lead from a finding. A similarity
match, larger diff or new dependency alone has no score. Require the applicable
comparison. A missing required comparison leaves a gap. A reviewer can resolve
a lead by showing a real contract difference. A confirmed, avoidable duplicate
needs correction even if the build passes.

## Decisions

Use the first matching row for each change. For the full PR, any **Revise**
takes priority, followed by **Unverified**. Mark the PR **Ready** only when
all changes are ready. Keep each decision visible. Never average scores.

| Priority | Condition | Decision |
| --- | --- | --- |
| 1 | Any 0 or 1 | **Revise** |
| 2 | Any ?, missing category, unsupported score, unexplained N/A or no applicable checks | **Unverified** |
| 3 | All applicable categories have supported scores of 2 or 3 and all exclusions are justified | **Ready** |

If a claimed 3 has evidence only for the baseline, record 2. If the baseline
itself lacks evidence, record ?. Fix in-scope defects and rerun the affected
checks before changing the decision. Report any remaining unknowns even when
a higher priority finding already determines the decision.

For a change covered by the [web security profile](profiles/web-security.md),
apply the same rules within Q09. An omitted risk or unsupported exclusion
counts as missing evidence. Exclude justified N/A rows. Check first for a
failure (0), then a shortcoming (1), then a gap (?). If all applicable
baselines pass, use 2, or 3 with a verified additional challenge. Keep
the individual findings visible.

## Check the scoring rules

Assume other categories have supported scores of 2 unless specified.

| Example | Expected outcome |
| --- | --- |
| A successful operation and an independently verified extra boundary | 3 for the relevant category, Ready |
| A confirmed regression plus an unexecuted load test | 0 and ?, Revise with the load test still open |
| An error message omits required recovery guidance | 1 for incomplete guidance, Revise |
| A performance claim supported only by functional tests | ? for Q11, Unverified |
| A helper has a similar name but a boundary test demonstrates a different required rounding rule | 2 for Q07 if the remaining checks pass, Ready |
| A supported parser already meets the same contract and review confirms a redundant dependency | 1 for Q15, Revise |
| The build graph proves a new test fixture cannot reach the device | Device measurement excluded with that reason. Keep applicable build and test checks. |
| One target exceeds its hard memory limit despite savings on another | 0 for Q11, Revise |
| An updated base invalidates the last measurement or the agreed method cannot resolve a noisy result | ? for Q11 on the current candidate, Unverified |
| A documentation-only edit cannot change execution time | N/A for Q11 with that reason, Ready |
| A blank row or all rows marked N/A | Unverified |
| One change is Ready and a second has an unsupported score | Unverified |
| One change is Unverified and a second has a confirmed defect | Revise |
| A web review omits A03 or reports a dependency inventory without checking required advisories | ? for Q09, Unverified |
| A protected operation discloses data after role revocation while alert delivery is unverified | 0 for Q09, Revise and retain the alert gap |
