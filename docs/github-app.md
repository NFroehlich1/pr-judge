# Running PR Judge as a GitHub App

## Register once

Follow [GitHub's registration guide](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app). For personal use, limit installation to your own account. Open installation to others only once you can operate the service for other owners.

| Setting | Value |
| --- | --- |
| Webhook | For polling, turn off Active. For webhook delivery, use an HTTPS endpoint ending in `/github` with TLS verification enabled. |
| Secret | Webhook mode only. A unique random secret of at least 32 bytes, identical on GitHub and the server. |
| Repository permissions | Metadata read, pull requests read, checks read and write. Add contents read to subscribe to base pushes in webhook mode. |
| Events | Webhook mode only. Pull request, push, check run. |
| Installation | Only selected repositories |

Use the App client ID and a generated App private key. No personal token is required. The server signs [short-lived app JWTs](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/obtaining-a-json-web-token-jwt-for-a-github-app) and requests a [token for one repository](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app) at a time. It verifies [webhook signatures](https://docs.github.com/en/webhooks/using-webhooks/validating-webhook-deliveries) over the original request bytes.

## Configure the operator

Keep the policy and credentials outside all reviewed worktrees. Make the files readable only by the service account. Convert the downloaded RSA key to unencrypted PKCS#8 for the JDK, protecting the resulting file as a secret.

```sh
umask 077
mkdir -p "$HOME/.config/pr-judge"
openssl pkcs8 -topk8 -nocrypt -in /path/to/downloaded-app.pem -out "$HOME/.config/pr-judge/app.pem"
export GITHUB_APP_CLIENT_ID='replace-with-app-client-id'
export GITHUB_APP_KEY_FILE="$HOME/.config/pr-judge/app.pem"
```

For webhook mode and default polling, run Ollama locally with **qwen3.5:9b-q4_K_M** installed. The client uses only the loopback chat endpoint on port 11434, bypasses proxies, follows no redirects and provides no tools. It sends the packaged rubric and text patches. GitHub installation credentials stay in the GitHub client.

All example IDs are illustrative. Use numeric repository IDs. Remove any legacy reviewer list when updating the policy. The loader accepts it for compatibility but ignores it.

- **web** adds A01 through A10 under Q09. Required categories cannot disappear from the generated output.
- **budgets** is an empty object for general projects. The automatic reviewer cannot supply hardware measurements. Projects with required budgets stay unverified unless a more severe finding takes priority.

## Local polling

Use this mode without any incoming network connections. Create a private
`~/.config/pr-judge/targets.json` using the structure below. Get the numeric
App ID from developer settings and the installation ID from the installation
settings URL. Each target must be selected in GitHub and explicitly listed
locally. Use a single target per repository. Only run one delivery mode.

```json
{
  "appId": 51,
  "targets": [
    {
      "installationId": 19,
      "repositoryId": 41,
      "fullName": "team/device",
      "policy": { "web": true, "budgets": {} }
    }
  ]
}
```

```sh
java -jar target/pr-judge.jar poll "$HOME/.config/pr-judge/targets.json"
```

One invocation lists open PRs and checks the latest result from the installed app before downloading patches. A matching completed result for the same PR, head, base, engine and policy is reused across restarts. Local model errors are retried on the next pass. For paid reviews see the retry limits below. A negative quality result is a successful poll. Errors reaching GitHub are reported per repository.

### OpenAI for public repositories

The external reviewer requires a numbered text patch for every pass, defect and improvement. Only unclear or unrelated observations may use file zero. The response schema enforces this during generation, and the adapter still rejects unsupported passes. The new OpenAI engine (diff-v12) and local engine (diff-v6) invalidate older checks. The first OpenAI poll after an upgrade can incur charges for every open PR. Previous baseline files stay on disk. Run a fresh scan to use baseline context with the new engine.

To opt in, add a top-level `"openAiKeyFile": "/absolute/path/to/openai.key"` alongside `appId` in the private polling file. The setting applies to **every target in that file**. Use a separate list for local reviews. Removing the property returns polling to Ollama. An invalid key configuration stops the run. The webhook server continues to use Ollama.

Keep a dedicated API key outside the checkout in a private directory (mode 700). Use a regular file with mode 600 or 400 and an absolute path. Do not put the key itself into JSON or the LaunchAgent. The GitHub App key is a separate credential.

Before uploading a patch, polling verifies public visibility of both repositories and checks the revision again. The client submits numbered filenames and text patches, public criterion IDs and titles, a generic review prompt and an output schema. Follow-up reviews also include changed filenames, prior finding descriptions for files still present and optional operator test counts. A context check can resend selected patches and the questions they need to answer. The internal checklist stays local. The [token count](https://developers.openai.com/api/reference/resources/responses/subresources/input_tokens/methods/count) receives the input first. All primary batches and the interaction check must fit before the first [Responses API](https://developers.openai.com/api/reference/resources/responses/methods/create) generation. Each uses `store: false` and no tools. Polling rechecks both repositories and the revision before every upload. [OpenAI data controls](https://developers.openai.com/api/docs/guides/your-data) describe retention including abuse monitoring.

- The model is [GPT-6.3 Astra](https://developers.openai.com/api/docs/models/gpt-6.3-astra) on the standard tier. The ceilings are 32,000 input tokens and 12,000 output tokens per generation. Usage counts appear in the local log when available.
- Each multi-file primary request includes one extra file-specific answer per patch. Both providers use F1 for the first file, F2 for the second and so on. The reviewer must cite the corresponding file and explain its effect. Missing or misassigned evidence blocks approval. File-specific risks contribute to Q01. A single-file request needs a direct primary citation. Neither a prior finding nor an interaction excerpt can stand in for file evidence.
- A small PR uses one generation. A fresh batched review uses three to five generations. Reused batches need no remote request. The larger scorecard may increase output tokens per generation. Each new revision, changed base or changed matching test record can incur a charge, including contributions from forks. There is no cumulative spending cap in this program. Monitor provider usage and protect public repositories against excessive requests.
- A matching remote check never automatically repeats a paid generation. If GitHub missed the final write, the next poll retries the saved result after checking identity, visibility and revision. Without a matching receipt an in-progress check expires after two hours and fails closed. Inspect service logs before retrying on a new revision. Use one poller per repository. A changed model or policy triggers a new evaluation.

### Repository baseline

Use the [baseline command](../README.md#scan-a-repository) on a trusted checkout of the desired base commit. Start with a private directory outside the repository (mode 700). Only the CLI initiates a full scan. OpenAI polling consumes a matching report when you place it alongside `targets.json`. Keep a separate directory for standalone reviews.

- **What leaves the machine** includes all committed text paths and their contents, including dotfiles, CI definitions and documentation. The normal PR visibility checks do not apply to this explicit local command. Inspect the commit before use. The scanner never checks out or runs submitted code.
- **Coverage** includes every regular file in the Git tree. Empty files and recognized binary images are inventoried separately. Unsupported binaries, invalid UTF-8, submodules, symlinks and unresolved LFS pointers stop the scan. A directory under the repository root is rejected as a scan target.
- **Limits** are 500 text files, a 4 MiB Git tree listing and 32 MiB of regular blobs including images. Each whole file, including its path and patch formatting, must fit a 64 KiB batch with at most 40 text files. Token counting may split a batch at file boundaries. At most 15 batches plus one interaction check can run. Set `PR_JUDGE_BASELINE_MAX_GENERATIONS` to a value from 1 to 16 to cap a single invocation. The cap includes the interaction check. Input token counting is separate. The complete plan must fit before generation begins. An oversized or incomplete input cannot produce a passing report.
- **Validity** requires the same commit, engine, catalogue and policy. A changed HEAD invalidates an in-progress scan. A completed review can contain defects or inconclusive observations. A failed service request or incomplete response cannot replace a complete report. An operating system lock (`scan.lock`) permits one active scanner per output directory. Interrupted attempts may have incurred charges.
- **PR context** applies to OpenAI polling with the web profile enabled and no hardware budgets. Only findings on the current patch paths or their previous names are included as background. The model must assess the change independently. Existing problems never grant an exemption or an automatic failure. Adding or removing a matching baseline invalidates cached checks. A changed base needs a new explicit scan for that context. Without one, normal diff review continues.

The JSON file contains file hashes, inferred Java and JavaScript dependencies, exclusions, criterion observations, findings, token counts and a scorecard. If the full Markdown exceeds 60,000 bytes, the terminal shows a compact scorecard. The report retains every assessment in `observations` and the open findings in `snapshot.open`. Keep it private. A completed scan covers static review only. Run the project’s own tests separately.

### Comparing revisions in OpenAI polling

Use a private operator directory (mode 700) for the polling file. Keep this directory
outside every checkout. Before publishing a complete result the poller atomically
replaces `state-<repositoryId>-<pr>.json` there. It stores the latest head, patch
hashes and open findings, including paths and model descriptions. Restrict access
and remove old records when retiring a PR. The first PR review starts the revision history. A different base, engine or policy starts a new history.

The first primary review asks for a separate static verdict, cited file when
applicable and brief evidence for each of 137 [public criteria](../src/main/resources/public-criteria.txt).
The web profile adds ten OWASP rows. A missing row blocks approval. The scorecard
uses the worst observation per category. The internal prose checklist stays local.
Ollama and the offline evidence evaluator still take category-level rows.

On later revisions a primary batch may be reused only in a multi-batch review.
The cache binds the repository, PR, base, engine, policy, previous head, ordered
full patches, other filenames and requested criteria. Batches with findings,
unanswered questions or previous findings to verify are ineligible. Matching
operator test totals disable reuse. Each multi-batch revision receives a fresh
interaction assessment at category level. A single batch always runs in full.
This is reuse of patch observations within a PR. It does not establish that
all unchanged files in the repository have passed.

For each open finding the model must answer a separate question. A passing answer
must cite the affected file with changed added or removed lines. The model still
judges whether those edits fix the cause. A fix made solely in a different file
cannot close the original finding automatically. GitHub rename metadata or a
unique matching edit fingerprint carries a finding to its new path. An ambiguous
move blocks the review. Separate a rename from edits when possible. A path that
leaves the diff without a replacement is recorded as out of scope.

Findings with the same cause identifier and path share a heading. The scorecard
retains the worst observation in each category. Cause matching depends on model
output, so different descriptions of a defect can still appear separately.

For a specific missing file, the model can request an exact path or unique filename
already present in the PR. At most one additional generation checks these questions
against complete patches, subject to the 64 KiB batch limit, token preflight and
five-generation total. It can replace only the original unknown with a result citing
the requested file. Ambiguity, unavailable context or exhausted budget leaves the
question open. The service never reads model-supplied paths from disk or fetches
arbitrary URLs.

#### Optional operator test results

An independent, trusted test runner can write `tests-<repositoryId>-<pr>.json`
next to the polling file using an atomic rename. Bind the results to the exact clean
checkout and base tested. Use full lowercase Git SHAs. The example represents
a successful run on a synthetic revision.

```json
{
  "head": "cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd",
  "base": "abababababababababababababababababababab",
  "passed": 100,
  "failed": 0,
  "skipped": 0
}
```

Include errors in the failed count. Only the counts are supplied to the model and
public report. Failures produce FAILED. Skips or zero passes with no failures produce
UNVERIFIED. All three stop the review before generation. Different head or base counts are ignored. A change during analysis
invalidates the result. Without a matching record the check remains static.
The judge does not execute PR code, discover test reports in a checkout, or verify
who produced a local file. Never give an untrusted job write access to this directory.
A passing record cannot override a finding or establish coverage of a specific case.

### macOS scheduling

On macOS use a per-user LaunchAgent. Keep the verified JAR and its sibling
`lib/` outside the checkout. The local setup uses `~/.config/pr-judge/`,
`RunAtLoad`, a 120-second `StartInterval`, and the label
`io.github.prjudge.poll`. A one-shot agent normally shows as idle between
runs. Check the run count and last exit code. Logs are in `poll.log` and
`errors.log` under the app configuration directory.

```sh
launchctl print "gui/$(id -u)/io.github.prjudge.poll"
launchctl bootout "gui/$(id -u)/io.github.prjudge.poll"
launchctl bootstrap "gui/$(id -u)" "$HOME/Library/LaunchAgents/io.github.prjudge.poll.plist"
```

These commands inspect, stop for this login, and restart the agent respectively.
Move the plist out of LaunchAgents after stopping to disable future logins.
Polling needs an awake, signed-in, connected Mac. Events between polls may be
missed, including PRs opened and closed before the next pass. A manual rerun
with an unchanged result does not force another check. Keep the project CI
and branch protections independent of the poller.

## Webhook server

Copy the [sample policy](../examples/policy.json) into the operator directory
and replace the example IDs. Generate the secret once and set the exact same
single line in the GitHub App's webhook settings.

```sh
openssl rand -hex 32 > "$HOME/.config/pr-judge/webhook-secret"
export GITHUB_WEBHOOK_SECRET_FILE="$HOME/.config/pr-judge/webhook-secret"
export PORT=8080
java -jar target/pr-judge.jar serve "$HOME/.config/pr-judge/policy.json"
```

The policy directory must have mode 700 and allow writes by the service account. A single process holds `webhooks.lock`. Before acknowledging a delivery with HTTP 202 the server atomically replaces `webhooks.json` with the pending job included. It stores delivery and repository identifiers, event type and routing fields. It fetches current PR data when processing the job. Raw webhook bodies, signatures and installation tokens stay out of the queue.

After creating a check, the worker verifies its identity before publishing. If the check is missing from the list, the worker repeats the lookup after 250 ms and then after another second. These lookups keep the same check and analysis. If the worker still cannot confirm the check, it logs the check and delivery IDs and leaves the delivery eligible for manual redelivery. Inspect the check in GitHub before redelivering. A manual redelivery starts a fresh attempt.

On restart, pending jobs resume and the last 2,048 completed delivery IDs remain deduplicated. Delivery is at least once. A crash after a GitHub update and before a local acknowledgement can repeat a check. Monitor errors and redeliver exhausted jobs from GitHub after fixing the cause.

Forward only HTTPS POST requests to `http://127.0.0.1:8080/github` through a reverse proxy on the same host. Preserve the body and GitHub headers. Set request timeouts, a 2 MiB body limit and rate limits. Run one instance. Restart after changing the policy and re-request checks on all open PRs before relying on the new policy.

## Review a pull request

The GitHub check starts on a draft, ordinary PR or pushed revision. In webhook mode a base push, reopening or a check rerequest also triggers evaluation. Review submissions and dismissals have no effect. Polling uses the next scheduled pass.

Open **PR Judge / Merge Gate** under Checks. Findings include the affected file, evidence and suggested action. The table covers the entire text diff and is tied to the displayed head and base. With Ollama, a second pass of the same model checks correctness, security and any red, yellow or unresolved items by comparing the old and new lines of the diff. It receives the selected categories without the first pass’s conclusions. A failed second pass cannot produce green. The app never runs the submitted code. Push fixes to receive an updated review. Use the [local command](../README.md#try-it-locally) before publishing a branch.

## Verify before enforcement

In a sandbox repository test an ordinary PR, a fork, a draft, a stale base, a new commit, a model outage, an incomplete patch, a clean diff and a deliberately failing budget. Inspect [webhook deliveries](https://docs.github.com/en/webhooks/testing-and-troubleshooting-webhooks/viewing-webhook-deliveries) and the resulting [check runs](https://docs.github.com/en/rest/checks/runs).

After a live pilot, use [branch rules](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets) to require PRs, an up-to-date base and **PR Judge / Merge Gate** from this specific App. Require independent project CI too. Disable routine bypasses. Verify an absent check and a cancelled build block a merge. Never grant the App write access to source.

## Operating limits

- This is an AI assessment of the supplied patch and surrounding lines. It cannot verify the whole repository, test runs, deployment or external services. Model suggestions can be wrong. Treat the output as public in public repositories and keep secrets out of commits.
- The service evaluates one diff at a time per repository. It expects 1–100 files. Ollama accepts up to 48 KiB. OpenAI accepts up to 256 KiB total in at most four primary batches of 64 KiB and 40 files each. A single file patch must fit one batch. GitHub reviews count UTF-8 paths and normalized patches. The CLI also caps the raw diff, including headers, at the same limit. Each OpenAI batch is independently token counted. Dense batches split at file boundaries. A single request including its schema over 32,000 input tokens or a plan needing more than four batches stops the review. It reports excluded binary images. Missing text, incomplete inventories and image-only changes cannot pass. Split larger PRs. Local input must be an ordinary unified Git diff.
- For large changes, related extensions are grouped before packing. When a matching scan exists, the planner can move a changed caller into a batch with more of its changed dependencies. File and byte limits still apply. The inferred graph cannot add an unchanged file or exempt a change from review. Every text patch requires a full primary assessment or matching stored observations. A separate interaction pass checks contracts and data flow using excerpts from all files (up to 48 KiB, or 16 KiB if the token count is too high). Excerpts can miss interactions outside their visible lines. They never count toward file coverage.
- One scorecard keeps the worst result per category and lists distinct findings with original paths. Related findings are grouped in the report. Missing coverage, a failed call or an interrupted review cannot pass. Once the agent has recorded an external attempt, polling will not retry that revision automatically.
- The local model has a 24,576-token context. Both clients bound output size and use a four-minute timeout per request. Keep the Mac awake while the check runs. Confirm that the model fits the host before enabling more repositories.
- The gate targets a PR head and rechecks its base. There is no merge-queue evaluation. GitHub checks are attached to a commit. Keep one open PR per head SHA. Do not rely on this pilot as the sole protection for shared heads or concurrent merges.
- Up to four repositories can process webhook deliveries concurrently. Jobs for one repository run serially. HTTP 503 indicates the queue is unavailable or has 64 pending jobs. Except for exhausted check lookups, processing exceptions trigger up to two retries with delays of one and four seconds. Completed review verdicts end the job, including failed checks. There is no distributed queue or automatic reconciliation of missed events.
- The worker compares the latest GitHub check ID, app, head and review identity before publication. This narrows the race window for superseded attempts. GitHub reads and writes are separate requests. A check can change between them. OpenAI pollers sharing an operator directory use one lock per PR. Use one host and one delivery mode per repository.

## Evidence store

With OpenAI polling, the operator directory contains the following files per
repository ID and PR number. Use one poller, keep this directory outside all
checkouts with mode 700 and restrict the reports as you would the original
code review. Remove the records and exports when retiring a PR.

| File prefix | Contents |
| --- | --- |
| `state-` | Atomic snapshot containing the review history, eligible batch evidence, publication receipt and up to 24 archived attempts within a 16 MiB archive. No raw patches. |
| `poll-` | Per-PR lock held through analysis and publication. Leave the file in place while polling. |
| `lookups-` | Cumulative counts of matching completed GitHub checks and cache misses for the PR. In-progress matches are excluded. |
| `scan-` | Optional full repository review bound to a base commit and scan version |
| `baseline-` | Local Git inventory for the base commit at export time |
| `report-` | Local HTML and JSON snapshots for the selected PR. Re-export to refresh. |

A review with missing or conflicting rows retains its open findings for the next revision. The archive marks the attempt incomplete. The affected batch cannot be reused, and an incomplete response cannot become a repository baseline.

The first successful state write incorporates compatible data from the old `review-`, `publication-`, `batches-` and `evidence-` files. Once the new state exists, those files are ignored. Keep backups private. Retire the older files after verifying the upgrade. Do not mix worker versions against a shared directory.

### Create the offline report

Use a trusted local Git repository with the full base and head commits available.
Create a plan in the [existing format](../examples/plan.json) with the repository
ID, PR number, exact reviewed SHAs and operator policy. The export uses the
recorded file inventory, so the plan's files array can be empty.

```sh
java -jar "$JUDGE" evidence PLAN.json /path/to/checkout /path/to/private-poller-directory
```

Open the printed HTML path locally. Search observations by criterion, file or
cause. Expand a repository file to follow incoming and outgoing references.
The baseline records Git object IDs. The graph matches Java type names and
relative JavaScript imports heuristically. Comments, ambiguous names, dynamic
imports and unsupported languages can yield missing or extra links. Its digest
covers the entire sorted tree and graph. The index reads committed objects only,
with limits of 4 MiB of tree metadata, 32 MiB of Java and JavaScript source per
revision and 30,000 edges. It never executes a build or performs a new AI review.

Each observation is bound to its run, criterion, cited file where available,
method and verdict. The view joins the source blob and patch hashes, reviewer,
policy, full graph digest and validity conditions. The context hash binds the
repository, PR, revisions, reviewer, policy, test evidence and patch inventory.
A missing matching archive can fall back to a same-engine snapshot with
only open findings. An incomplete record cannot establish full coverage.

New, persistent, explicitly resolved and regressed findings use path, criterion
and cause within one review scope. Missing cause IDs fall back to observation
and fix text. A removed path leaves scope. It supplies no proof of resolution.
A changed base, policy or reviewer starts a separate history for comparison.
The dashboard and graph do not grant passes or skip review of changed commits.
Cache hit rate measures duplicate polling. Review coverage counts reused primary
observations separately. Neither is a measure of money saved. Timing runs from the start
of review through the final revision check. Token counts sum returned generation
usage including follow-ups. Missing usage and unavailable metrics stay unknown.

### Measure detection quality

Detection metrics are withheld when observations are missing or inconclusive.
An independent operator may supply a complete labelled reference set in
`benchmark-<repositoryId>-<pr>.json`. Copy the context hash from Validity
conditions. Example for a synthetic benchmark:

```json
{
  "contextHash": "<review context hash>",
  "expected": [
    {"path":"src/App.java","criterion":"Q03.07","cause":"missing-unit"}
  ]
}
```

Matches require the same path, criterion and cause. Precision divides matches by
unique open predictions. Recall divides them by unique reference findings. A zero
denominator, missing cause IDs, incomplete review, missing reference or stale hash
leaves the affected metric unknown. Do not derive reference labels from the
review under test. Benchmarks have no effect on merge decisions.
