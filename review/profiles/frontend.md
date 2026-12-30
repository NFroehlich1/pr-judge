# Frontend

Use for views, input, client-side validation, navigation, styling and asynchronous
state. Record the browser or platform, viewport and input method. Map outcomes
to the [shared criteria](../quality-criteria.md).

| Check IDs | Baseline | Additional challenge |
| --- | --- | --- |
| Q01.01, Q01.02, Q08.02 | Walk through loading, success, empty and error states. Verify what the user sees and what was saved. | Retry after failure with an existing draft. Check preserved input and cleared stale feedback. |
| Q07.01, Q08.01 | Compare field hints and validation with the server contract. Try the last valid and first invalid values. | Paste Unicode text or finish an input composition with Enter. Check submission count and selection. |
| Q09.02, Q09.03, Q10.02 | Start a request, change the active view or session, then complete the request. Verify that private results stay hidden. | Delay the body after the headers arrive. Check rendered text, links and copy targets. |
| Q10.03, Q11.02 | Reopen the view. Check pending work, subscriptions, timers and duplicate requests. | Hide the tab during an update and resume. Count requests after returning. |
| Q16.02, Q16.03 | Use the keyboard alone. Inspect accessible names, focus order, visible errors and focus restoration after closing a dialog. | Repeat at a narrow width with zoom and long labels. Check clipping, overflow and reachability. |
| Q05.06, Q13.01 | Trace module boundaries and exercise an existing navigation route. | Open a bookmarked route directly, then use browser back and forward. |

Record which checks used a rendered interface, a simulated response or a real
service. A DOM assertion can verify focus and content. Inspect layout directly
when a change could hide controls or disrupt reading order.
