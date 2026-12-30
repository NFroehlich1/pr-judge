# Pull request review

Use this outline in the response or PR. Replace the prompts and remove unused
example columns. Put one independently reviewable change in each column.
Use [check IDs](quality-criteria.md) and [evidence codes](scoring.md).

## Findings

List open findings by severity with file, location, affected behavior, expected
result, actual result and recommended fix. State when no findings remain.

## Scope and cases

- **Change A** — Intended behavior, affected callers and files, principal risk and selected profiles.
- **Before coding** — For additions, link the closest existing implementation or name the search scope. Record reuse, extension or the unmet need and a distinguishing case. See [Q07.02](review-process.md#before-writing-code).
- **Independent review** — Compare the simplest alternative against the final diff. Record both locations where available, the observed trade-off and any overlap with parallel changes.
- **Baseline** — Starting revision or snapshot, final version and relevant environment.

| Change | Check ID | Given | When | Expected | Observed | Evidence |
| --- | --- | --- | --- | --- | --- | --- |
| A | … | … | … | … | … | … |

Include success, failure or boundary, and an unchanged neighbor. Add a case for
each further material risk. Identify extra challenges separately.

## Dependency and resource evidence

Keep only applicable rows. Reference an existing report once for shared
observations. Record missing required evidence as `?` in the results.

- **Q15** — Requirement, alternatives, direct and transitive additions and removals by scope, duplicate or unused components, licensing, advisories, update owner, clean build time and shipped size.
- **Q11** — For each budget, identify the release reference, base and tested merge revision. Use one row per target, configuration, workload and metric. Include units, limit direction and evidence for each measurement. See the [edge profile](profiles/edge.md).

| Target and workload | Metric and unit | Release | Base | Candidate | Change vs release / base | Limit | Margin | Evidence |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| … | … | ? | ? | ? | ? | ? | ? | … |

## Web security

For each change covered by the [web security profile](profiles/web-security.md),
state the environment, protected data and trust boundary. Complete all rows.
Reference the cases above with the method, observation and location. For each
gap include its impact, next check and responsible role. For an unrelated
change omit this table and explain the scope in Q09.

| OWASP Top 10:2025 | Result | Evidence or reason for exclusion | Remaining action |
| --- | --- | --- | --- |
| A01 Access control | ? | | |
| A02 Configuration | ? | | |
| A03 Supply chain | ? | | |
| A04 Cryptography | ? | | |
| A05 Injection | ? | | |
| A06 Design | ? | | |
| A07 Authentication | ? | | |
| A08 Integrity | ? | | |
| A09 Logging and alerting | ? | | |
| A10 Exceptional conditions | ? | | |

Use the [category rules](scoring.md#category-scores) to combine the applicable
rows with the shared privacy and isolation checks into one Q09 result.

## Results

Replace each question mark with a score, method and brief outcome or evidence
reference. Keep a question mark with a reason for an unverified check.
Give a scope reason for each N/A. Example entry — **2 · IT · E1**.

| Quality category | Change A | Change B |
| --- | --- | --- |
| Q01 Functional Correctness | ? | ? |
| Q02 Algorithmic Quality | ? | ? |
| Q03 Human Readability | ? | ? |
| Q04 Naming & Semantics | ? | ? |
| Q05 Software Design | ? | ? |
| Q06 Maintainability | ? | ? |
| Q07 Reusability & Consistency | ? | ? |
| Q08 Error Handling | ? | ? |
| Q09 Security & Privacy | ? | ? |
| Q10 Reliability & Resilience | ? | ? |
| Q11 Performance & Efficiency | ? | ? |
| Q12 Testability & Test Quality | ? | ? |
| Q13 Compatibility | ? | ? |
| Q14 Observability | ? | ? |
| Q15 Dependency Management | ? | ? |
| Q16 Documentation & Accessibility | ? | ? |
| **Decision** | Unverified | Unverified |

## Evidence and decision

- **Inspected** — Evidence ID, method, file or rule and observation.
- **Executed** — Evidence ID, method, command or test, result, environment and any skips.
- **Remaining gaps** — Missing evidence, failed challenges and their effects.
- **PR decision** — Apply the [decision rules](scoring.md#decisions). Default to Unverified until the matrix is complete.

For small changes, put evidence directly in the matrix and omit duplicate tables
or notes. Keep all 16 categories, the observed outcomes and the decision.
