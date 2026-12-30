# Merge gate contract

This is the target contract for an enforced deployment. See the [current pilot limits](github-app.md#operating-limits) before enabling it. The App generates a static assessment for a specific PR head and base, including drafts. The AI score applies to this check alone. This version persists webhook work and OpenAI polling state on one host. Distributed attempt coordination, independent CI evidence ingestion and merge group evaluation remain outside this version.

A review asks whether the evidence supports each change. The gate answers one narrower question. May this exact revision merge under the active policy?

```text
allowsMerge = status == APPROVED
```

The gate never merges code. A green result satisfies this one check. Other repository rules still apply.

## Identity and lifecycle

Create a review key from repository ID, pull request number, head commit, base commit, tested revision, policy digest, evaluator version and plan digest. The tested revision may be GitHub's proposed merge commit. Record each attempt separately. A new attempt supersedes an older one even if the commits match.

1. On open, reopen, synchronization or change of target, create a pending run. On base changes, invalidate affected decisions and require an up-to-date branch or test the merge group. Analyze draft and ready PRs identically.
2. Freeze the expected changes, files, profiles, questions, evidence providers and justified exclusions before collecting results. Unclassified files and uncovered changes block approval.
3. Accept observations for the active review key and attempt only. Deduplicate repeated deliveries. Keep conflicting inputs visible.
4. Recheck the active key before publishing. Late events can update history only. A rerun starts from pending and cannot inherit a green result from another attempt.
5. A policy update requires fresh evaluations of open PRs. Invalidate affected checks before activating the new policy. GitHub alone cannot infer an internal policy change on an unchanged commit.

## Status precedence

Take the first matching row, retaining all findings and gaps. The first six rows handle identity and execution. Only a complete run reaches the quality decision. A cancelled or failed attempt cannot become green through a partial report.

| Priority | Status | Condition | Next action |
| --- | --- | --- | --- |
| 1 | `STALE` | A newer revision, policy, plan or attempt superseded this run | Keep its history and evaluate the current key |
| 2 | `CANCELLED` | Execution was explicitly cancelled | Start a new attempt |
| 3 | `ERROR` | The evaluator crashed, timed out or cannot safely parse the input | Fix the tool or invalid input and retry |
| 4 | `PENDING` | The active run is queued | Wait for a worker |
| 5 | `RUNNING` | Required work is still in progress before the deadline | Wait for bounded completion |
| 6 | `ERROR` | The execution state is unknown or inconsistent | Reject the input |
| 7 | `FAILED` | At least one trusted required check failed or scored 0 | Fix the demonstrated failure |
| 8 | `CHANGES_REQUIRED` | At least one score is 1 or a confirmed improvement remains open | Resolve the finding |
| 9 | `UNVERIFIED` | Evidence, coverage or a justified exclusion is missing | Supply the missing proof |
| 10 | `APPROVED` | Every change satisfies every applicable requirement and all findings are resolved | Allow this check to pass |

A test assertion failing is `FAILED`. A missing required test, an inconclusive measurement or an unsupported score is `UNVERIFIED`. A broken evaluator is `ERROR`. A running attempt has a deadline. Silence never becomes success.

## Evidence and scores

Use the [scoring rules](../review/scoring.md) for each independent change. Each of Q01 through Q16 needs a row. Check every applicable question in the plan, including required profile cases. The collector verifies the producer and revision before accepting a result. The evaluator derives category scores from the evidence.

- **0 or 1** blocks the PR. Aggregate the worst confirmed outcome first, then list evidence gaps. A later pass from an unrelated check cannot cancel a failure.
- **2** requires all baseline observations. **3** adds a distinct, verified challenge. Without that extra evidence use 2 if all baselines passed.
- **?** includes skipped, missing, contradictory or stale proof. A verified failure remains a failure even if a report also claims success.
- **N/A** requires a scope reason accepted by the trusted plan. A disabled job, missing adapter or absent tool cannot supply that reason. Reject a change with no applicable category.
- For the web profile require A01 through A10 individually under Q09 alongside privacy and isolation checks. An absent A09 blocks a claimed green Q09. A required web profile cannot disappear because the submitted report omits it.
- Each dependency file requires its own Q15 comparison. Manual reports group at most one dependency file per change. A multi-file model batch supplies an additional D row for each dependency file, bound to its local file number. The Q15 category remains mandatory. A single-file batch uses its own Q15 assessment.
- For additions, require the [reuse comparison](../review/review-process.md#before-writing-code) and the applicable Q15 evidence. Similarity alone cannot establish duplication. A confirmed unnecessary dependency scores 1. A missing required comparison leaves a gap.
- For [budgeted targets](../review/profiles/edge.md), bind the release reference, target, configuration, metric, unit, bound and measurement method to the trusted plan. Require observations for the actual merge candidate. A verified hard breach on any target scores 0. Never substitute an earlier PR result or a sum of individual deltas.
- A review with no changes, a missing planned file or an unresolved finding cannot pass. Model suggestions cannot stand in for CI outcomes or configured budget measurements.

Keep the manual decisions for compatibility. `Revise` maps to `FAILED` or `CHANGES_REQUIRED` according to severity. `Unverified` maps to `UNVERIFIED`. `Ready` is eligible for `APPROVED` only after the execution and identity checks pass. No averaging or percentage threshold applies.

## GitHub enforcement

Use one stable required check named **PR Judge / Merge Gate**. Queue it for the exact revision being evaluated. Publish a summary with the state, reviewed commit, changed behaviors, failed check IDs, missing observations and next steps.

| Domain state | GitHub representation |
| --- | --- |
| PENDING or RUNNING | Queued or in progress |
| APPROVED | Completed with `success` |
| Any other completed result for the active revision | Completed with `failure` and the specific reason |
| Superseded attempt | Discard the obsolete publication and require a fresh check on the active revision |

GitHub can accept `skipped` and `neutral` for required checks. Never emit either for the gate. For an Actions implementation use an unconditional final job with `needs` and `if: always()`, explicitly verify every expected result and reject skipped prerequisites. Avoid path filters on the gate. A cancelled workflow may prevent the final job from running. Verify that a missing or cancelled result blocks the merge. [GitHub status check behavior](https://docs.github.com/en/pull-requests/how-tos/merge-and-close-pull-requests/troubleshooting-required-status-checks)

For mandatory enforcement configure a ruleset requiring a PR, the exact check and an up-to-date base on the protected branch. Restrict the source to the expected GitHub App where available, disable routine bypasses and prohibit force pushes. Verify the full check name in the repository after the first run. A check name alone does not authenticate a workflow. [GitHub rulesets](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets)

If using a merge queue, also evaluate `merge_group` on the queued revision. Do not reuse the individual PR result. Before enabling enforcement, demonstrate a green merge candidate, a blocked yellow candidate, an omitted prerequisite, a changed base and a late completion. [GitHub workflow events](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows)

## Acceptance fixture format

The [decision cases](../spec/decision-cases.json) exercise the gate **after evidence validation**. They describe synthetic inputs for unit tests. Never expose them as a way to submit self-certified results.

Start every case with a deep copy of `baseline`. Recursively merge objects from `patch`, replace scalar values and lists, and delete keys with a null patch value. Compare the result with the literal `expected` state. Assert that only `APPROVED` permits a merge.

The optional `citedFiles` fixture field lists files with primary evidence. Omitting it uses the planned file for each synthetic change. The test builder creates the specified planned changes and all 16 category rows for each. `scores` and `risks` override the default score of 2. The literal `missing` removes a row. A web profile adds ten expected risks. Exclusions require matching, nonempty entries in `approvedExclusions`. An unlisted change, an unexpected ID or malformed score is invalid input. These shortcuts belong only to the test builder. Production evidence must be explicit.
