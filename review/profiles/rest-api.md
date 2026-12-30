# REST API

Use when changing HTTP routes, clients, inputs, outputs, errors, permissions
or side effects. Start at an existing caller. Record the request, status,
relevant headers, response fields and resulting state using synthetic data.
Use the [shared criteria](../quality-criteria.md) for scoring.

| Check IDs | Baseline | Additional challenge |
| --- | --- | --- |
| Q01.01, Q01.02, Q13.01 | Send a valid request using the existing method and path. Assert status, media type, body and any persisted effect. | Follow the returned resource reference with an independent client. Compare the exact target or representation. |
| Q08.01, Q08.03 | Exercise the published limit and the first invalid size. Check the error code and absence of unintended writes. | Repeat without a declared content length when the protocol permits streaming. |
| Q09.01, Q09.03 | Exercise allowed, anonymous and wrong-owner calls where applicable. Inspect both response and state. | Use a valid identity whose permissions changed during the session. Verify that the current policy applies. |
| Q01.03, Q10.01, Q10.02 | Define the effect of a repeated request for this operation. Check identifiers and persisted results. | Release competing requests together. Check every response and count final effects independently. |
| Q08.02, Q09.02, Q14.01 | Cause a known failure. Check the client-facing reason, diagnostics and absence of private values. | Simulate a malformed upstream response. Verify the fallback and a subsequent valid request. |
| Q11.03, Q13.01 | For changed performance budgets or contracts, replay a representative existing client workload. | Compare response time and error rate under the same concurrent load before and after the change. |

Derive expected statuses and retry behavior from the operation's contract.
A test client that follows redirects automatically can hide the initial status
and location. Capture the first response when those fields matter.
