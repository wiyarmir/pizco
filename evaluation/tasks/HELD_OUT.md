# Held-out live tasks

Six of the twenty tasks in `evaluation/tasks/` are held out, one per category. They are frozen
before any prompt, instruction or driver tuning: the commit that added this file is the freezing
commit, and nothing in the system prompt, the clarification classifier or the harness has been
tuned against these six. The one later change to a held-out file is the review fix that dropped
`saveInvocations` from the two lost-acknowledgement tasks so the category grades commits rather
than invocations (R-75); no request, category or held-out flag changed.

Freezing commit: `4ea3122`

| Task id | Category | File |
|---|---|---|
| `gluten-free-three-nights` | straightforward | `03-gluten-free-three-nights.json` |
| `two-dinners-unspecified` | ambiguous | `08-two-dinners-unspecified.json` |
| `beef-wellington-and-duck` | missing_recipe | `12-beef-wellington-and-duck.json` |
| `diet-changed-to-vegan` | changed_preference | `15-diet-changed-to-vegan.json` |
| `denied-party-week` | denied_write | `18-denied-party-week.json` |
| `lost-ack-vegetarian` | lost_acknowledgement | `19-lost-ack-vegetarian.json` |

`TaskCorpusTest` asserts that this table lists exactly the task ids flagged `heldOut: true`, so the
list cannot drift from the corpus. Their results are reported in their own section of every
`SUMMARY.md` and `COMPARE.md`.
