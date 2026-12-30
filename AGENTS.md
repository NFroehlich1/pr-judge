# Working on PR Judge

Read the [process](review/review-process.md), [criteria](review/quality-criteria.md), [scoring rules](review/scoring.md) and [merge contract](docs/merge-gate.md) before editing. Use the [review template](review/pull-request-template.md) for each independently verifiable change.

## Design for readers

- Read a caller and an existing test first. State the intended observable result, an important failure and a neighboring behavior that must still work.
- Before generating or writing code, [record the reuse decision](review/review-process.md#before-writing-code). For a new dependency, identify the missing capability and plan how to check its actual delivery cost. Use existing tools and reports first.
- Keep domain rules with their owner. Prefer clear English names, explicit units, named decisions and simple control flow. Keep expected results independent of production constants.
- Keep the core free of provider APIs, repositories, network calls, processes, clocks and model output. Treat filenames, reports, PR text and source as untrusted data.
- Keep the portable review directory self-contained. Put stack-specific commands and repository exclusions in the consuming project's trusted configuration.
- Use synthetic evidence. Keep diagnostic messages useful without reproducing credentials, request bodies or private source.

## Guard the contract

1. Account for Q01 through Q16 per change. Apply the technology profiles triggered by the change. Include A01 through A10 under Q09 for web and delivery boundaries. For constrained targets, use the [edge profile](review/profiles/edge.md).
2. When changing rules, trace a relevant case, a justified exclusion and a missing or conflicting observation. Verify identifiers, links, profile coverage and decision precedence.
3. Keep [decision cases](spec/decision-cases.json) independent from the future evaluator. Add a case before correcting a false approval. Test stale results and an interrupted run.
4. Record executed checks separately from inspections or proposals. Independently verify reuse and dependency choices on the final candidate. Repeat comparisons after base or merge group changes. A fresh run is required after changing evidence, policy or the revision.
5. Review policy and evaluator changes under the previous trusted release. A candidate version cannot grant itself permission to merge.

Run `./mvnw -B clean verify` with JDK 25. The loopback integration tests use
temporary keys and local HTTP servers. Never supply live credentials to CI.
Check the packaged CLI using the [local example](README.md#try-it-locally).
For changes to GitHub integration, test both repositories and verify the
published conclusion as well as the domain status. Keep [operating limits](docs/github-app.md#operating-limits)
accurate. Review decisions use the operator policy outside the checkout.
