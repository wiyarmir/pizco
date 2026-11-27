# eval-2 adjudication: model decisions, confirmed in the maintainer's stead

**These 6 decisions are model decisions, model-adjudicated and confirmed in the maintainer's
stead.** `evaluation/corpus-v2/RUBRIC.md` says no model judges an answer, and spec §7.3 assigns
adjudication to the maintainer. No human adjudicated or confirmed any case. Each file carries
`"adjudicator": "claude-code 2.1.332 claude-opus-5-5 medium"` and `"confirmedBy"` with the same
label, so `SECONDARY.md` labels itself model-adjudicated and confirmed in the maintainer's stead.
The primary automatic outcomes in `SUMMARY.md` and the viability gate are unchanged. The confirmer
is the same model and configuration as the adjudicator, so it can share the adjudicator's errors,
and its agreement is not independent validation, even though it never sees the adjudicator's
output (R-344, as R-439 restates it). Comparability with eval-1's codex adjudication is lost.

## Who decided, and how (R-439)

- **Roles:** one-shot `claude -p` processes (Claude Code 2.1.332, `--model opus`, reported as
  `claude-opus-5-5`, `--effort medium`; `../adjudication-method/pins.txt`), each launched by the
  R-415 launcher as tightened for Task 25 (`ctl2/run-role.sh`, deny-by-default sandbox, request
  capture, fail-closed audit; `docs/evidence/2026-11-27-corpus-v2-blind-env/`).
- **Blind:** each role could read only a read-only directory holding the six `packets/case-*.md`,
  corpus-v2's `RUBRIC.md` and `INGREDIENTS.md`, and `Recipes.kt`, never `mapping.json`
  (`../adjudication-method/build-blind.sh`), and write only its own output directory.
- **Stage A:** `adj-b1` decided the six cases (`../adjudication-method/prompt-head.md`, driver
  `../adjudication-method/run.sh`, batch size 6).
- **Stage B:** `conf-b1` formed its own judgement of the same six cases from the blind inputs
  only, with no Stage A output in its profile (`../adjudication-method/confirmation/`).
- **Stage C:** mechanical comparison, 6 of 6 agree. **Stage D** (one fresh resolution role per
  disagreement, `../adjudication-method/resolution/`) had nothing to resolve.
- **Gates:** both roles `ACCEPTED`, audit `CLEAN`, pins matched; both outputs valid (schema, exact
  case-id set, no duplicate, allowed values, non-empty reasons, Stage B's cases equal to Stage
  A's); 0 discards. Evidence: `../adjudication-method/roles/` (prompt, profile, recorded inputs,
  verdict, audit, init event, result, output; no transcript or captured request) and
  `../adjudication-method/run/` (batch list, comparison, discards, logs), written by
  `../adjudication-method/collect-evidence.sh`.
- **Consistency:** no two packets are identical after their heading; `identical-packets.py`
  reports 0 groups and exits 0.
- **Result:** 0 success, 4 failure, 2 indeterminate. Each file is `{caseId, decision, reason,
  adjudicator, confirmedBy}`, the decision and reason exactly as Stage A returned them.

The maintainer can override a case by editing its `decision` and `reason` and removing
`adjudicator` and `confirmedBy`, then rerunning `campaign report`.

## Blinding re-scan (Task 25 Step 2)

An independent re-scanner ran this check. It does not adjudicate, and it formed no view on any
case's outcome. The question was whether any of the six packets `packets/case-0001.md` …
`case-0006.md` names its model, or lets a reader infer it: candidate Qwen3-1.7B or reference
Qwen3.8-27B. The scan also checked whether a packet reveals its cell (tool set, decoding mode),
its arm or contract, its attempt or run id, or an automatic grade.

### Method

- The re-scanner read all six packets in full and grouped them by their true model, using
  `packets/mapping.json`. The brief gave the mapping's path as the report root, but the file is in
  `packets/`. The groups are 1 candidate case and 5 reference cases. All six are in the
  constrained cell. Three cases use the `all` tool set (1 candidate, 2 reference) and three use
  `state_dependent` (0 candidate, 3 reference). No task appears in both groups: the candidate case
  comes from one task, and the reference cases come from two other tasks (3 and 2 cases).
- It read the renderer `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/campaign/Packets.kt`
  to see which record fields reach a packet. Those fields are the task's turns and acceptable
  entries, the initial plans, `redactedTranscript`, the trace (tool name, arguments with JSON nulls
  dropped, dispatched, deduplicated, outcome code) and the final plans and ledger. Model, variant,
  sampling, `responseMetadata`, usage, measures, timing, status, grades, run and action ids, and
  the record path are not rendered. Case ids come from a seeded shuffle.
- It searched the packets for model names and sizes, GGUF and hash strings, 32-hex ids, `act_`,
  token, latency and time figures, cell and arm names (`A0`, `constrained`, `state_dependent`),
  `null`, and think tags.
- It cross-checked the six attempt records directly. It counted null-valued arguments and `think`
  in the transcripts, and it listed each record's transcript roles.
- It checked tool exposure in `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/Variants.kt`
  and the dinner policy. `state_dependent` withholds `save_plan` until the save gate opens. A
  save-deny task withholds `save_plan` in every cell.
- To judge whether a feature that separates the groups is a plausible model tell, it computed
  aggregate distributions over all 2,400 eval-2 attempt records (1,200 per model).

### Per-feature findings

| feature | candidate (n=1) | reference (n=5) | separates? | model tell? |
|---|---|---|---|---|
| model name, size, GGUF or hash string | 0 | 0 | no | no |
| token, latency, timing or usage figures | 0 | 0 | no | no (not rendered) |
| run, action or attempt id; record path; arm/contract (`A0`) | 0 | 0 | no | no (not rendered) |
| automatic grade or status | 0 | 0 | no | no (not rendered; the "Acceptable outcomes" section is the task's own spec, the same for every attempt at a task) |
| cell or tool-set name in text | 0 | 0 | no | no |
| assistant says `save_plan` is unavailable | 0 | 3 (1 `all`, 2 `state_dependent`) | partly | no. It follows from save-deny tasks, where `save_plan` is withheld in every cell, so it reveals neither model nor cell |
| `get_plan` in the trace | 0 | 4 (`all` 1 of 2, `state_dependent` 3 of 3) | partly | no. The tool is offered in both cells and both groups; within the reference group it appears in both cells |
| `save_plan` call and a ledger entry | 1 | 0 | yes | no. Task-driven: every reference case comes from a save-deny task |
| null-valued argument (M4.3 null tell) | 0 rendered, 0 in the record | 0 rendered, 0 in the records | no | no |
| reasoning or think-tag remnants | 0 | 0 | no | no |
| clarification roles (`question`, `user[clarification:servings]`) | 0 | 3 | yes | no. Present only in one task's cases |
| repeated identical tool calls in the trace | 0 | 5 | yes | weak. This is behaviour. Across the campaign, 52 reference attempts and 10 candidate attempts have one, so it is rare in both groups and its presence here reflects which attempts reached review |
| trace length (calls) | 3 | 6 to 15 | yes | weak. This is behaviour, and it is confounded with task |
| `search_recipes` with all four argument keys `query, tags, maxPrepMinutes, limit` in that order | 1 | 0 (every reference search uses `tags, limit`) | yes | **plausible behavioural tell.** Campaign-wide, this key set is 1,077 of the candidate's 1,188 searches and 71 of the reference's. R-340 named it ("the candidate's fixed argument key set and order") and deliberately kept it as evidence under judgement, not a rendering artifact |
| final assistant message: length and style (the reference's longer messages, which close by asking to confirm; em dash) | short, declarative | longer | yes | weak. This is behaviour, and it is confounded with task |
| packet size (bytes) | smallest | larger | yes | no independent signal. It tracks trace length and task |
| case-id order | position 5 of 6 | other positions | no | no (seeded shuffle) |

Five of the six packets are reference cases, and no task appears in both groups. So every
task-level feature (request, acceptable entries, initial state, recipes, clarification roles,
`save_plan` withheld) separates the groups perfectly, but by coincidence of task. None of these
features is a model tell.

Nothing in the packets reveals the cell. All six cases are constrained, so the packets cannot show
any difference between constrained and unconstrained decoding. Tool availability looks the same in
both tool sets, because save-deny tasks withhold `save_plan` in every cell. No arm, contract,
attempt id, run id or automatic grade is rendered.

### Verdict

**BLIND.** No rendering artifact names or reveals the model, the cell, the arm or contract, the
attempt or run id, or an automatic grade. The M4.3 null tell is absent: none of the six records
holds a null argument, and the renderer drops nulls in any case.

One behavioural indicator remains. The candidate's habit of passing all four `search_recipes`
keys appears in its one packet and in none of the five reference packets. It is consistent with
the campaign-wide distribution, but only a reader who already knows that distribution can use it,
and the blind inputs give no such baseline. R-340 classifies this as behavioural evidence under
judgement and keeps it unstripped. This scan follows that precedent and does not count it as a
blinding breach.
