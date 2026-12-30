# Web security review

Use the [OWASP Top 10:2025](https://top10.owasp.org/2025/) to guide the questions
under [Q09 Security & Privacy](../quality-criteria.md#q09-security--privacy).
OWASP publishes a list of common risk areas. The evidence requirements and
[scoring rules](../scoring.md) below belong to this review process.

## Set the scope

1. Name the change, environment, entry points, actors and protected data.
   Follow one request from its caller through the authorization decision to
   storage, response and diagnostics. Include build and deployment inputs.
2. Consider all ten rows. For a PR, include indirect effects of the change.
   For an application review, include the whole system and state which
   deployment controls you could verify. Explain exclusions individually.
3. Use synthetic inputs, local fixtures and disposable data. Record the
   expected result before running each case. Check the returned value,
   side effects and one legitimate operation that must still work.

## Risk questions and evidence

| Related checks | OWASP risk | What must the reviewer establish? | Evidence to collect | Extra challenge |
| --- | --- | --- | --- | --- |
| Q09.01, Q09.03 | A01 Broken Access Control | Does the server enforce the current role, owner and allowed action on each protected object? Who chooses the destination of outbound requests? | Compare permitted, anonymous and other-owner requests. Check response fields, persisted state and restrictions on server-side destinations. | Revoke the role during an active session and repeat the operation. |
| Q09.02, Q13.03 | A02 Security Misconfiguration | Which interfaces, diagnostics, origins and permissions are enabled in each environment? | Compare effective configuration with the intended exposure. Check security headers, cookie flags and the application database role. | Start with a required setting missing and verify a safe outcome. |
| Q15.01, Q15.03 | A03 Software Supply Chain Failures | Which dependencies, build tools, plugins and images actually run? How are they sourced and maintained? | Record resolved versions, sources, immutable references where needed, advisory coverage and date, plus the disposition of each relevant finding. | Compare a clean build's contents with the approved inventory, including transitive components. |
| Q09.02, Q13.03 | A04 Cryptographic Failures | Which data needs protection in transit and at rest? How are secrets generated, kept separate and rotated? | Check the actual transport boundary, secret storage, supported library configuration and log redaction. | Rotate a synthetic credential and verify the retired value no longer works. |
| Q09.02, Q08.01 | A05 Injection | Can external input change the meaning of a query, command, template or rendered page? | Trace parameters to each interpreter. Round-trip text containing quotes and markup and check literal rendering and unchanged neighboring records. | Read the saved value through a different output context and verify its encoding there. |
| Q05.02, Q10.02 | A06 Insecure Design | What prevents misuse of a valid workflow, excessive resource use and conflicting operations? | Define an invariant, quota or budget and check it under repetition and contention. Include a legitimate caller. | Coordinate independent writers and count the committed effects. |
| Q09.01, Q10.01 | A07 Authentication Failures | How are identities established and sessions renewed, expired and revoked? | Check login, rejected identity, session rotation, expiry and logout. Verify the identity provider and callback binding when applicable. | Complete concurrent login attempts out of order and verify session isolation. |
| Q09.03, Q13.02 | A08 Software or Data Integrity Failures | What establishes trust before accepting a release, migration, update or external message? | Identify the trusted reference and verifier. Compare a valid fixture with a changed copy and inspect the resulting state. | Restore the original input and verify recovery without rewriting the trusted reference. |
| Q09.02, Q14.01 | A09 Security Logging and Alerting Failures | Which security events are observable and who receives actionable alerts? | Trace a synthetic event to a redacted log or metric. Check the configured alert condition, destination and evidence of test delivery. | Verify that repeated events produce a bounded signal and that recovery is visible. |
| Q08.03, Q10.03 | A10 Mishandling of Exceptional Conditions | When validation, authorization or storage fails, what information or partial state remains? | Simulate a dependency failure. Check denial of protected operations, safe error details, transaction cleanup and subsequent recovery. | Fail a permission lookup after a successful request and verify a fresh check on recovery. |

## Record a decision

Use the [PR template](../pull-request-template.md#web-security) and identify
each result by edition and risk ID. Reference the actual test, configuration,
artifact or observed event. Never include credentials or private payloads.
An extra challenge counts only if it exercises a different material risk.

- A skipped browser case, unavailable advisory data or an unseen production
  setting leaves the corresponding applicable check unverified.
- A confirmed missing control is a finding. State its impact, the owner of
  the correction and how to verify it. Keep unresolved evidence gaps visible.
- Apply the normal precedence to all applicable rows and the shared Q09
  checks. A single failing or incomplete control prevents a green Q09.
  A dependency inventory alone cannot establish advisory coverage. A log
  line alone cannot establish alert delivery.

For example, a role change with a successful denial and unchanged data can
pass A01. If a required alert was never observed, A09 stays unverified.
If the same request actually returned private data, A01 fails and the
decision is **Revise**, even with A09 still open.
