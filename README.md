# PR Judge

**Find out what needs fixing before you merge.** PR Judge is a self-hosted Java application that reviews a Git diff in your terminal or publishes a GitHub check. Each finding points to a file, explains the consequence and suggests a fix. On later pushes, the OpenAI polling worker checks whether the original problem was addressed.

[Quick start](#try-it-locally) · [Baseline scan](#scan-a-repository) · [GitHub setup](#run-as-a-github-app) · [How it works](#how-it-works) · [147 review questions](#review-criteria) · [Review reuse](#when-can-a-review-be-reused)

## What a review looks like

A pull request caps the retry delay at five minutes. What happens when a server asks the client to wait ten? The client retries five minutes early. PR Judge groups this finding under **Q10.04 Retry Policy** and fails the check.

![Sample review showing the retry defect in RetryPolicy.java, a suggested boundary test and a red Q10 score](docs/images/review.png)

*Excerpt from the review Markdown, rendered with a synthetic patch and a simulated model response.*

## Try it locally

Use Git and **JDK 25**. The repository includes the Maven wrapper. The test suite runs against local fixtures without a GitHub account, API key or model server.

```sh
git clone https://github.com/NFroehlich1/pr-judge.git
cd pr-judge
./mvnw -B clean verify
export JUDGE="$PWD/target/pr-judge.jar"
```

Keep `target/lib/` next to the JAR. On Windows use `mvnw.cmd` for the build.

### Try the decision logic offline

Generate an empty report from the [example plan](examples/plan.json) and evaluate it.

```sh
java -jar "$JUDGE" plan examples/plan.json > target/template.json
java -jar "$JUDGE" evaluate examples/plan.json target/template.json
```

Expect **`UNVERIFIED` and exit code 2**. The template contains no evidence, so it cannot pass. These commands never post to GitHub.

### Review staged changes with Ollama

Start Ollama locally on port 11434 and install the model used by the local adapter.

```sh
ollama pull qwen3.5:9b-q4_K_M
```

From the repository you want to review, run one of the following commands in the same shell.

```sh
# Changes staged for the next commit
git diff --no-ext-diff --no-textconv --cached | java -jar "$JUDGE" review --web

# All commits on the current branch since it diverged from origin/main
git diff --no-ext-diff --no-textconv origin/main...HEAD | java -jar "$JUDGE" review --web
```

The CLI prints Markdown. Omit `--web` to skip the ten web security checks. Exit codes are `0` for approval, `1` for findings, `2` for incomplete evidence and `3` for an input or service error.

## Choose a reviewer

| | Ollama · default | OpenAI · opt-in |
| --- | --- | --- |
| Where it runs | Local model server | External API, billed per generation |
| Available modes | CLI, polling, webhook | CLI, repository scan, polling of public repositories |
| Primary assessment | 16 categories | 137 individual quality criteria |
| Web profile | 10 additional OWASP risks | 10 additional OWASP risks |
| Diff limit | 48 KiB | Up to four 64 KiB batches |
| Revision history | No persistent comparison | Available in polling mode |

For example, a finding on **Q03.15 Predictability** contributes to **Q03 Human Readability**. A missing required ID blocks approval. The [public criterion list](src/main/resources/public-criteria.txt) defines the individual checks. The [web profile](review/profiles/web-security.md) covers OWASP Top 10:2025 under Q09.

### Optional OpenAI review

The CLI sends the supplied filenames and patches to OpenAI. Check the diff for private data before using this mode. GitHub polling checks that both repositories are public. Local CLI input has no visibility information.

Keep a dedicated key outside the checkout. On macOS or Linux use an absolute path to a key file with mode `600` or `400`. A process-scoped `OPENAI_API_KEY` also works when no key file is set.

```sh
git diff --no-ext-diff --no-textconv origin/main...HEAD |
  OPENAI_API_KEY_FILE="$HOME/.config/pr-judge/openai.key" java -jar "$JUDGE" review --web --openai
```

Large reviews may use multiple generations. Review the [cost and data controls](docs/github-app.md#openai-for-public-repositories) before enabling automated polling.

## Scan a repository

Before reviewing a pull request, you can check the entire committed project for existing issues. Run this once from the **root of the checkout** you want to review. The command reads `HEAD` and ignores staged, unstaged and untracked changes.

**This opt-in command sends all committed text to OpenAI**, including tests, documentation and configuration. Check the selected commit for sensitive content and confirm you can share it. The CLI cannot verify the visibility of a local repository.

```sh
git rev-parse HEAD
mkdir -p -m 700 "$HOME/.pr-judge-scans"
OPENAI_API_KEY_FILE="$HOME/.config/pr-judge/openai.key" \
  java -jar "$JUDGE" baseline "$PWD" "$HOME/.pr-judge-scans" --openai
```

Each batch gets 137 quality checks and 10 web security checks. The scanner reads whole files and checks interactions across batches using excerpts. A run uses at most **15 primary generations plus one interaction check**. Set `PR_JUDGE_BASELINE_MAX_GENERATIONS` to a lower limit if needed. The scanner prints a scorecard and saves a private JSON report. Repeating a completed scan of the same commit with the same reviewer and policy reuses that report.

To give the GitHub worker this context, use the [private polling directory](docs/github-app.md#repository-baseline) as the output directory. The worker considers earlier findings on files touched by the PR only when the base commit matches. Every PR still needs its own verdict. After a confirmed merge, polling can carry forward advisory findings for the exact merge commit. It never transfers approvals or initiates a full scan.

## Run as a GitHub App

1. [Register the app](docs/github-app.md#register-once) and install it on selected repositories. Keep credentials and review policy outside the checkout.
2. Choose [local polling](docs/github-app.md#local-polling) for a machine without a public endpoint or [webhook delivery](docs/github-app.md#webhook-server) for an HTTPS service.
3. Open a draft or regular PR. Look under **Checks → PR Judge / Merge Gate**. Push a correction to trigger a new review.
4. [Verify the setup](docs/github-app.md#verify-before-enforcement) before making the check required in your branch rules.

The [GitHub Actions workflow](.github/workflows/verify.yml) builds and tests PR Judge itself. Installing the app and running a worker are separate steps.

## How it works

A model inspects the changes. Java code validates the response, applies the review policy and decides whether the check passes. The diagram follows a GitHub App running in polling mode.

```mermaid
flowchart TD
    PR["Open or updated pull request"] --> Match{"Completed check matches this revision and policy?"}
    Match -->|Yes| Keep["Keep the existing result"]
    Match -->|No| Diff["Fetch patches and verify coverage"]
    Scan["Optional scan of the base commit"] -.-> Context["Relevant findings from a matching baseline"]
    Context -.-> Review
    Diff --> Ready{"Complete and within limits?"}
    Ready -->|No| Gap["Report incomplete evidence"]
    Ready -->|Yes| Scope["Check scope and eligible cached batches"]
    Scope --> Review["Review outstanding criteria and interactions"]
    Review --> Evidence["Validate answers and check prior findings where available"]
    Evidence --> Gate["Apply the quality gate"]
    Gate --> Current{"Head and base still current?"}
    Gap --> Current
    Current -->|No| Discard["Discard stale review"]
    Current -->|Yes| Publish["Publish PR Judge / Merge Gate"]
    Publish --> Confirm{"GitHub confirms a matching merge?"}
    Confirm -->|Yes| Save["Save advisory context for the merge SHA"]
    Save -.-> Context
```

### Reading the scorecard

| Signal | Meaning | Effect on the check |
| --- | --- | --- |
| 🔴 0 | Defect | Fails |
| 🟡 1 | Actionable improvement | Fails |
| 🔵 ? | Missing or inconclusive evidence | Blocks approval |
| 🟢 2 | No finding in the reviewed changes | Passes that criterion |
| ⚪ N/A | Outside the scope of the change | Requires a reason |

Only `APPROVED` produces a successful GitHub check. A green result covers the supplied diff. Keep builds, tests and deployment checks independent. PR Judge never executes submitted code or merges a pull request.

Red takes precedence over yellow, and yellow over blue. Scores are never averaged. For example, missing evidence of alert delivery under A09 can leave Q09 blue even when every other category is green. To block merges in GitHub, make **PR Judge / Merge Gate** a required check in the target branch rules.

## Review criteria

The OpenAI adapter accounts for **137 individual quality criteria** in each primary batch. The optional web profile adds **10 OWASP Top 10:2025 risks** under Q09.04. Ollama reviews the 16 parent categories and, when enabled, the ten web risks. The questions below explain the [criterion names](src/main/resources/public-criteria.txt) in plain English. The model assesses the diff statically. A claim about runtime behavior still needs a test or measurement.

| ID | Category | Checks | Main question |
| --- | --- | ---: | --- |
| Q01 | Functional Correctness | 8 | Does the change deliver the required result? |
| Q02 | Algorithmic Quality | 9 | How does the amount of work grow with the input size? |
| Q03 | Human Readability | 15 | How much mental effort does the code demand? |
| Q04 | Naming & Semantics | 12 | Do names accurately describe the concepts and operations? |
| Q05 | Software Design | 10 | Which component owns the behaviour and its constraints? |
| Q06 | Maintainability | 7 | How safely can the next maintainer change this code? |
| Q07 | Reusability & Consistency | 6 | Can existing code satisfy the same contract? |
| Q08 | Error Handling | 7 | What happens when a specific operation fails? |
| Q09 | Security & Privacy | 7 | Who can do what, and which data crosses which boundary? |
| Q10 | Reliability & Resilience | 9 | Does the system remain usable under repetition, delay and interruption? |
| Q11 | Performance & Efficiency | 8 | Does the change meet measured performance budgets? |
| Q12 | Testability & Test Quality | 9 | Would the tests detect a meaningful regression? |
| Q13 | Compatibility | 7 | Will supported consumers and existing data still work? |
| Q14 | Observability | 7 | Can operators detect, understand and verify recovery from a problem? |
| Q15 | Dependency Management | 8 | Is each dependency necessary and worth its full cost? |
| Q16 | Documentation & Accessibility | 8 | Can people discover, use and recover from the changed behaviour? |

### Explore the checks

Expand any category to see its review questions. The web profile follows Q09.

<details>
<summary><strong>Q01 · Functional Correctness</strong> · 8 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q01.01 | Expected Behaviour | Does a representative input produce the result specified by the public contract? |
| Q01.02 | Side Effects | Which writes, events and external calls occur, and do their values and counts match the requirement? |
| Q01.03 | Invariants | Which facts must remain true after every operation, including an unchanged neighbouring case? |
| Q01.04 | Boundary Behaviour | Do inclusive and exclusive limits produce the intended result exactly at the boundary? |
| Q01.05 | State Transitions | Can each permitted transition be reached, and are invalid transitions prevented? |
| Q01.06 | Selection & Ordering | Do filters, ordering and page boundaries include each eligible record exactly as promised? |
| Q01.07 | Time Semantics | Which instant governs expiry or eligibility, and what happens when time advances between steps? |
| Q01.08 | End-to-End Outcome | Does the user see the committed result after reopening the affected workflow? |

</details>

<details>
<summary><strong>Q02 · Algorithmic Quality</strong> · 9 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q02.01 | Time Complexity | Which input dimensions drive the dominant operations, and how does the operation count grow? |
| Q02.02 | Space Complexity | Which values stay live together, and how does peak storage grow with input size? |
| Q02.03 | Data Structure Selection | Does the structure fit the required lookups, updates, ordering and deletions? |
| Q02.04 | Redundant Computation | Can an earlier result or pass replace repeated parsing, scanning or querying without losing freshness? |
| Q02.05 | Scalability | What limits the operation first when each significant input dimension grows tenfold? |
| Q02.06 | Alternative Solutions | How does the simplest viable alternative compare on the same inputs and constraints? |
| Q02.07 | Worst Case | Does the algorithm terminate within acceptable bounds on empty, skewed, repeated and large inputs? |
| Q02.08 | Trade-offs | Which constraint justifies the added complexity, and what change would reverse that choice? |
| Q02.09 | Work per Operation | Which copies, allocations, locks or I/O calls can safely move out of the repeated path? |

</details>

<details>
<summary><strong>Q03 · Human Readability</strong> · 15 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q03.01 | Intent Clarity | Can a reader explain what the code achieves, why it exists and what outcome to expect? |
| Q03.02 | Cognitive Complexity | Can a reader follow the logic without tracking too many interacting conditions, dependencies or states at once? |
| Q03.03 | Magic Values | Do meaningful names explain opaque literals, thresholds and configuration values wherever they improve understanding? |
| Q03.04 | Intermediate Variables | Do named intermediate steps clarify complex expressions while avoiding aliases that add no meaning? |
| Q03.05 | Control Flow | Can a reader identify the main path, alternatives, early exits and termination conditions? |
| Q03.06 | Abstraction Consistency | Does each function stay at a consistent level of abstraction and delegate unrelated implementation details? |
| Q03.07 | Unit Clarity | Are units, scales and measurement conventions clear wherever ambiguity could cause a mistake? |
| Q03.08 | Comment Quality | Do comments explain current decisions, constraints, assumptions and exceptions without repeating obvious code? |
| Q03.09 | Beginner Comprehension | Can a developer new to the project follow one complete use case from input to output without undocumented knowledge? |
| Q03.10 | Local Reasoning | Can a reader understand the unit without unnecessary jumps across files, classes or layers? |
| Q03.11 | Explicitness of Behaviour | Where can a reader see which dependencies run, what state changes and how failures propagate? |
| Q03.12 | Code Structure & Visual Clarity | Do grouping, spacing and formatting make related operations and their order easy to scan? |
| Q03.13 | Unnecessary Complexity | Could a simpler implementation preserve the same correctness, maintainability and performance? |
| Q03.14 | Information Density | Does each expression or block convey a manageable amount of information without excessive compression or repetition? |
| Q03.15 | Predictability | Can a reader predict the next state and observable outcome from the interface and surrounding flow? |

</details>

<details>
<summary><strong>Q04 · Naming &amp; Semantics</strong> · 12 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q04.01 | Domain Vocabulary | Does the same business concept use the same term across code, tests and documentation? |
| Q04.02 | Operation Names | Does the verb reveal the action and its effects, including writes, network calls or consumption of a value? |
| Q04.03 | Parameters & Results | Can callers distinguish similar arguments, flags, missing results and empty results? |
| Q04.04 | Intent-Revealing Names | Does a name convey the role of the value or component in this context? |
| Q04.05 | Semantic Accuracy | Does the name describe the actual scope, units, lifetime and guarantees of the value or operation? |
| Q04.06 | Naming Consistency | Do equivalent roles use the same naming pattern across comparable modules? |
| Q04.07 | Meaningful Distinctions | Can a reader distinguish related concepts such as owner, creator and current user without opening their definitions? |
| Q04.08 | Boolean Naming | Does the condition read as an unambiguous statement in both its positive and negated forms? |
| Q04.09 | Abbreviation Clarity | Would the intended reader recognise each abbreviation without guessing its expansion? |
| Q04.10 | Naming Scope | Is the name specific enough for the distance between its definition and its use? |
| Q04.11 | Language Conventions | Do names follow the conventions of the language, framework and surrounding public API? |
| Q04.12 | Semantic Redundancy | Can a repeated qualifier be removed while preserving the distinction the caller needs? |

</details>

<details>
<summary><strong>Q05 · Software Design</strong> · 10 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q05.01 | Single Responsibility | Can the component’s purpose and reason to change be stated in one precise sentence? |
| Q05.02 | Encapsulation | Can any constructor, alternate update path or exposed mutable reference bypass an invariant? |
| Q05.03 | Separation of Concerns | Are business decisions, presentation, persistence and transport handled at clear boundaries? |
| Q05.04 | Cohesion | Do the operations and data grouped together support one coherent purpose? |
| Q05.05 | Coupling | Which unrelated components must change when this rule changes, and why? |
| Q05.06 | Dependency Direction | Do imports and runtime dependencies respect architectural boundaries and avoid cycles? |
| Q05.07 | Domain Modelling | Do types represent meaningful domain distinctions and prevent invalid combinations where practical? |
| Q05.08 | Appropriate Abstraction | What current behaviour, invariant or boundary would be lost by removing the new layer? |
| Q05.09 | Language Idioms | Does the implementation use the simplest idiomatic construct that expresses the intended behaviour? |
| Q05.10 | Public Surface | Which current caller needs each new public method, option or extension point? |

</details>

<details>
<summary><strong>Q06 · Maintainability</strong> · 7 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q06.01 | Change Locality | Would changing one policy require edits only in places that genuinely own part of it? |
| Q06.02 | Safe Evolution | Can a maintainer locate and exercise the behaviour before changing it? |
| Q06.03 | Scope | Does every changed file, branch and setting serve the stated change? |
| Q06.04 | Superseded Paths | Which callers still need the old path, and who removes a temporary fallback under what condition? |
| Q06.05 | Configuration Ownership | Can a maintainer determine the effective value, default, override order and owner of a setting? |
| Q06.06 | Stable Identifiers | Do references survive unrelated changes to display text, CSS order or file layout? |
| Q06.07 | Change Isolation | Can the change be reviewed or reverted without undoing unrelated work? |

</details>

<details>
<summary><strong>Q07 · Reusability &amp; Consistency</strong> · 6 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q07.01 | Rule Ownership | Where is the authoritative rule defined, and do all consumers use it? |
| Q07.02 | Existing Building Blocks | Which existing helper, type, fixture, standard API or supported package comes closest, and what gap remains? |
| Q07.03 | Independent Expectations | Does shared test setup leave the expected public result independent of the implementation? |
| Q07.04 | Equivalent Behaviour | Do both paths agree on normal and boundary inputs, errors, effects, ownership and material cost? |
| Q07.05 | Parallel Changes | Does the latest merge candidate already contain an equivalent implementation from another change? |
| Q07.06 | Appropriate Sharing | Do the proposed consumers share a contract and reason to change, or would sharing force unrelated policies together? |

</details>

<details>
<summary><strong>Q08 · Error Handling</strong> · 7 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q08.01 | Boundaries | How are missing, malformed and just-outside-limit inputs handled at the boundary? |
| Q08.02 | Failure Semantics | Can the caller identify the reason for failure and the correct next action? |
| Q08.03 | State After Failure | Which outputs or changes survive a partial operation, and are temporary resources released? |
| Q08.04 | Failure Propagation | Does each layer preserve the cause needed for diagnosis while exposing only suitable details? |
| Q08.05 | Recovery Guidance | Can the caller distinguish a correctable input error from a temporary or permanent failure? |
| Q08.06 | Cleanup Failures | If cleanup itself fails, does the original failure remain visible and do independent cleanup steps still run? |
| Q08.07 | Partial Results | Can a caller distinguish a complete result from an incomplete, stale or unavailable one? |

</details>

<details>
<summary><strong>Q09 · Security &amp; Privacy</strong> · 7 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q09.01 | Trust & Permissions | Does each actor have exactly the required permissions, including when authority is missing or the owner differs? |
| Q09.02 | Data Exposure | Can synthetic sensitive values appear in responses, errors, logs, metrics or build artifacts? |
| Q09.03 | Isolation | Do rejected operations preserve protected state and keep each user’s data within its intended scope? |
| Q09.04 | Web Application Risks | Which OWASP Top 10:2025 risks are affected directly or indirectly, and what evidence or exclusion reason supports each row? |
| Q09.05 | Data Minimisation | Is each collected, transferred or retained field necessary for a stated purpose? |
| Q09.06 | Retention & Deletion | Do expiry, deletion and export rules cover derived copies and retained records within the stated policy? |
| Q09.07 | Trust Boundaries | Where do data and authority cross systems, and which component verifies them before use? |

</details>

<details>
<summary><strong>Q09.04 · OWASP Top 10:2025 web profile</strong> · 10 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| A01 | Broken Access Control | Does the server enforce the current role, ownership, permitted action and any restrictions on outbound destinations? |
| A02 | Security Misconfiguration | Do the effective interfaces, origins, diagnostics and permissions match the intended environment? |
| A03 | Software Supply Chain Failures | Are resolved components, tools and images from approved sources with current advisory coverage and documented decisions? |
| A04 | Cryptographic Failures | Do supported libraries and effective settings protect sensitive data in transit and at rest throughout the credential lifecycle? |
| A05 | Injection | Does external input remain data in every query, command, template and rendering context it reaches? |
| A06 | Insecure Design | Which enforced invariant, quota or limit prevents misuse of an otherwise valid workflow? |
| A07 | Authentication Failures | Are identity, session renewal, expiry, revocation and logout enforced at the relevant boundaries? |
| A08 | Software or Data Integrity Failures | What trusted reference or validation step establishes integrity before an update, release or message is accepted? |
| A09 | Security Logging and Alerting Failures | Can a synthetic security event be traced to a redacted signal and, where required, confirmed alert delivery? |
| A10 | Mishandling of Exceptional Conditions | When a dependency fails, do protected actions remain denied, error details safe and state recoverable? |

</details>

<details>
<summary><strong>Q10 · Reliability &amp; Resilience</strong> · 9 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q10.01 | Repetition | How many effects occur if the same request or event arrives twice? |
| Q10.02 | Concurrency | Can overlapping operations or late completions overwrite a newer decision? |
| Q10.03 | Recovery | After a timeout, interruption or outage, can the next valid operation succeed with bounded recovery work? |
| Q10.04 | Retry Policy | Do retry limits, delays and server instructions prevent both premature retries and indefinite blocking? |
| Q10.05 | Cancellation | Does cancellation release resources, restore controls and prevent a late response from committing state? |
| Q10.06 | Clock Behaviour | Do deadlines remain meaningful across clock adjustments, device sleep and wake-up? |
| Q10.07 | Backpressure | When a consumer slows down, are queues bounded and overload outcomes visible? |
| Q10.08 | Degraded Operation | Can unaffected functions continue while stale or unavailable results remain clearly identified? |
| Q10.09 | Restart Safety | After a restart, can interrupted work resume or roll back without loss or duplicate effects? |

</details>

<details>
<summary><strong>Q11 · Performance &amp; Efficiency</strong> · 8 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q11.01 | Workload & Budget | Which workload, unit, metric and acceptance limit were selected before measurement? |
| Q11.02 | Resource Use | How much CPU, peak memory, I/O and network traffic does each completed operation require? |
| Q11.03 | Measurement Quality | Are builds, environments, inputs, repetitions and observed variation comparable? |
| Q11.04 | Cumulative Cost | How much headroom remains against each target’s limit compared with the release and current base? |
| Q11.05 | Tail Latency | What happens to high-percentile latency, maximum delay and missed deadlines at the required load? |
| Q11.06 | Useful Throughput | How many operations complete correctly per unit of time, including retries, drops and timeouts in the report? |
| Q11.07 | Sustained Load | Do memory, handles, queues and throughput stabilise over a representative run? |
| Q11.08 | Startup & Energy | On the target device, do cold start, wake-up time and energy per useful operation meet their budgets? |

</details>

<details>
<summary><strong>Q12 · Testability &amp; Test Quality</strong> · 9 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q12.01 | Observable Assertions | Do independent expectations cover success, a relevant failure or boundary and an unchanged neighbour? |
| Q12.02 | Fault Detection | Does the intended assertion fail for the right reason when the original defect or an isolated fault is present? |
| Q12.03 | Isolation | Do tests remain independent when repeated or reordered, with controlled fixtures, clocks and cleanup? |
| Q12.04 | Coverage of the Actual Path | Which changed paths execute, and which are hidden by mocks, skipped tests or disabled settings? |
| Q12.05 | Deterministic Synchronisation | Does the test wait for an observable event or completion signal before checking asynchronous state? |
| Q12.06 | Test Double Fidelity | Does the substitute preserve the real contract for ordering, cancellation, identity and failure? |
| Q12.07 | Scenario Clarity | Can a reader identify the starting state, action and expected outcome from the test itself? |
| Q12.08 | Failure Diagnostics | Would a failing assertion reveal the relevant input, expected result and actual result? |
| Q12.09 | Appropriate Test Level | Does each material risk have a test at the smallest level that can actually expose it? |

</details>

<details>
<summary><strong>Q13 · Compatibility</strong> · 7 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q13.01 | Existing Consumers | Does a supported client, saved command or documented example still produce the promised result? |
| Q13.02 | Stored Data | Can representative existing data be upgraded and read without unintended loss or reinterpretation? |
| Q13.03 | Deployment | Can supported versions coexist during rollout and recover after an interrupted upgrade? |
| Q13.04 | Interface Contracts | Are names, types, defaults, error formats and optional fields compatible with the supported contract? |
| Q13.05 | Platform Support | Does the change work on the affected runtimes, devices, browsers or architectures? |
| Q13.06 | Configuration Compatibility | What happens with an existing configuration that omits a new setting or uses a legacy value? |
| Q13.07 | Deprecation & Migration | Is there a tested migration path and a clear support window for affected consumers? |

</details>

<details>
<summary><strong>Q14 · Observability</strong> · 7 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q14.01 | Diagnosis | Can an operator identify the affected operation and distinguish the cause of a known failure? |
| Q14.02 | Measurement Semantics | Are units, aggregation, absent values, zero values and counting rules unambiguous? |
| Q14.03 | Operational Impact | Are diagnostic volume, label cardinality and overhead bounded under sustained failures? |
| Q14.04 | Correlation | Can related events be followed across components using an appropriate, privacy-preserving reference? |
| Q14.05 | Alert Actionability | Does the required alert reach the intended destination with enough context to take action? |
| Q14.06 | Recovery Visibility | Can operators distinguish genuine recovery from lost telemetry or a silent service? |
| Q14.07 | Signal Continuity | Do existing dashboards, alerts and operational queries still work after signal or label changes? |

</details>

<details>
<summary><strong>Q15 · Dependency Management</strong> · 8 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q15.01 | Necessity | Which requirement remains unmet by existing code, supported APIs or a small safe local solution? |
| Q15.02 | Impact | Are versions, licences, distribution terms, advisories, maintenance ownership and removal costs acceptable? |
| Q15.03 | Reproducibility | Can a clean environment resolve and package the intended versions while keeping test dependencies isolated? |
| Q15.04 | Dependency Graph | Which direct and transitive dependencies changed in build, test and runtime scopes, including duplicate versions and undeclared direct use? |
| Q15.05 | Delivery Cost | What changed in clean build time and shipped size, and which components account for the difference? |
| Q15.06 | Feature Selection | Can a smaller supported feature set deliver the same required behaviour? |
| Q15.07 | Dependency Removal | Can obsolete or overlapping packages be removed while preserving supported builds and consumers? |
| Q15.08 | Upgrade Path | Can the responsible maintainer update or replace this dependency and verify the affected contracts? |

</details>

<details>
<summary><strong>Q16 · Documentation &amp; Accessibility</strong> · 8 checks</summary>

| ID | Criterion | Review question |
| --- | --- | --- |
| Q16.01 | Instructions | Can a new user follow the prerequisites, links and steps to reach the stated result? |
| Q16.02 | User Interaction | Can users complete the workflow with the required input methods and perceive the outcome? |
| Q16.03 | Recovery Guidance | Can a user understand the error, correct it and resume without losing unrelated work? |
| Q16.04 | Examples & Contracts | Do published examples match the actual inputs, defaults, outputs and relevant limitations? |
| Q16.05 | Keyboard & Focus | Can a keyboard user reach, operate and leave each control with visible, predictable focus? |
| Q16.06 | Accessible Semantics | Do assistive technologies expose appropriate names, roles, states and dynamic feedback? |
| Q16.07 | Visual Accessibility | Do content and controls remain usable at relevant zoom levels and narrow widths, with cues beyond colour? |
| Q16.08 | Operational Guidance | Can the intended operator verify setup, diagnose a known failure and follow the documented recovery steps? |

</details>

### How to apply the criteria

**Q03 Human Readability and Q04 Naming & Semantics.** In `scheduleRetry(300_000)`, a reader has to guess the unit and the purpose of the delay. If the scheduler expects milliseconds, the following change makes both explicit while preserving the value.

```java
private static final Duration DEFAULT_RETRY_DELAY = Duration.ofMinutes(5);

// Inside the retry handler
scheduleRetry(DEFAULT_RETRY_DELAY.toMillis());
```

Q04 asks whether the name describes the value. Q03.07 asks whether a reader can see the units. To fix the [sample defect](#what-a-review-looks-like) under Q10.04, the client also has to honor a longer server delay.

**Q07 Reusability & Consistency and Q15 Dependency Management.** Before adding a package, identify one concrete case the current implementation cannot handle. Use that case to compare alternatives.

```mermaid
flowchart TD
    Need["Define the requirement and a boundary case"] --> Project{"Existing project code covers both?"}
    Project -->|Yes| Reuse["Reuse it and verify both cases"]
    Project -->|No| Library{"Supported standard library API?"}
    Library -->|Yes| Reuse
    Library -->|No| Package{"Existing dependency covers both?"}
    Package -->|Yes| Reuse
    Package -->|No| Compare["Compare a small local solution with a new package"]
    Compare --> Cost["Check transitive dependencies, delivery cost and maintenance"]
    Cost --> Test["Verify the chosen solution against both cases"]
```

This is a review guide. Provide build output and size measurements separately when delivery cost affects the decision.

## When can a review be reused?

A [repository scan](#scan-a-repository) is optional. Polling reviews the supplied diff and keeps all required criteria even when a baseline is available. The OpenAI polling worker can save model calls in two situations.

```mermaid
flowchart TD
    Poll["Poll an open pull request"] --> Exact{"Matching completed check?"}
    Exact -->|Yes| Skip["No model call"]
    Exact -->|No| Split{"Multiple patch batches?"}
    Split -->|No| Full["Determine local scope and review the remaining questions"]
    Split -->|Yes| Each{"For each batch, is reuse safe?"}
    Each -->|Yes| Reuse["Reuse its observations"]
    Each -->|No| Fresh["Review its full patches"]
    Fresh --> Cross["Recheck interactions across batches"]
    Reuse --> Cross
    Full --> Score["Combine results by worst score"]
    Cross --> Score
```

1. **Same revision.** A completed check must match the PR, head, base, reviewer and policy. A failed quality check can also match. Repeated polling alone will not turn it green.
2. **New revision of a multi-batch PR.** The worker checks the previous review, ordered patches, surrounding filenames, requested criteria and review settings. Open findings, unanswered questions and matching operator test totals prevent reuse. A fresh review of excerpts checks interactions between batches.

For a follow-up edit containing only plain prose in the same single Markdown file under `docs/`, Java can mark the 17 algorithm and performance criteria out of scope locally. A web review then requests 130 model answers and records all 147 decisions. New PRs, mixed changes, code examples and open findings keep full review. These counts describe questions, not measured token savings.

When a fix spans files, the reviewer must connect the original cause to a named call and a changed method. The current [recheck rules](docs/github-app.md#comparing-revisions-in-openai-polling) support a narrow Java case. An ambiguous link keeps the finding open.

In the [two-batch integration test](src/test/java/io/github/prjudge/ai/OpenAiReviewTest.java), the first revision takes **three simulated model calls**. The next takes **two** because one batch is unchanged. The fresh interaction check still catches a defect. This measures calls in one fixture. Token use and cost vary with the patches and responses.

```sh
./mvnw -Dtest='OpenAiReviewTest#unchangedBatchCanBeReusedButInteractionsMustBeRechecked' test
```

## Measure detection quality

The optional [detection benchmark](src/test/java/io/github/prjudge/DetectionBenchmark.java) pairs three regressions with three equivalent changes in Java, JavaScript and Python. The fixtures test deadline equality, unit conversion and subtraction order. Run it after the build from the project root. Choose one provider.

~~~sh
java -cp 'target/test-classes:target/classes:target/lib/*' io.github.prjudge.DetectionBenchmark --ollama

# Paid option. Six synthetic single-file reviews plus input token counts.
java -cp 'target/test-classes:target/classes:target/lib/*' io.github.prjudge.DetectionBenchmark --openai "$HOME/.config/pr-judge/openai.key"
~~~

The benchmark prints defect explanations for inspection, expected category hits, false approvals, clean approvals and inconclusive results. Check that each reported defect matches the intended cause. Six examples cannot establish production precision or recall. Use [independent reference findings](docs/github-app.md#measure-detection-quality) to evaluate real PRs. The benchmark never runs during polling or CI.

## Develop and contribute

- Follow a review from the [CLI entry point](src/main/java/io/github/prjudge/Main.java) through the [model adapters](src/main/java/io/github/prjudge/ai), [decision rules](src/main/java/io/github/prjudge/domain) and [GitHub integration](src/main/java/io/github/prjudge/github).
- Add a failing case before changing a gate decision. Use the [decision fixtures](spec/decision-cases.json) and [loopback integration tests](src/test/java/io/github/prjudge). Run `./mvnw -B clean verify` with synthetic credentials.
- The [review process](review/review-process.md), [75 manual review questions](review/quality-criteria.md), [scoring rules](review/scoring.md) and [worked examples](docs/review-examples.md) explain how to assess a contribution.

This is a single-process pilot. Read the [operating limits](docs/github-app.md#operating-limits) and [target merge contract](docs/merge-gate.md) before relying on it for merge enforcement.

## License

PR Judge is available under the [MIT License](LICENSE). The Maven wrapper scripts
`mvnw` and `mvnw.cmd` retain their [Apache License 2.0](docs/apache-2.0.txt) notices.
