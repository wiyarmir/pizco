# M4.4 development experiment and selection

Label: **development evidence on the corpus-graded development copy; desktop model-quality
evidence, not held-out evidence and not device evidence.** macOS host (Apple M3 Ultra, 32 cores,
256 GiB, the self-hosted CI runner), both models through the pinned llama.cpp engine via JNI with
Metal. Operator: agent run on the maintainer's macOS host, pending maintainer acceptance (R-213).
Batch 1 ran 2026-11-26 (UTC), batch 2 2026-11-26/27 (UTC), and the selection 2026-11-27 (UTC).
Spec: `docs/superpowers/specs/2026-11-26-m4-4-search-contract-design.md` §2 (the arms), §3 (the
development experiments), §3.3 (the rule), §3.4 (reported beside the rule). Binding:
[the pre-registration](../superpowers/specs/2026-11-26-m4-4-preregistration.md).

> No arm is eligible under the pre-registered rule, so **A0 is retained** (R-386). The largest
> cell-averaged candidate gain was C's, 22/168 ≈ 0.131, below the 0.30 threshold. A, B and A+B
> gained nothing: the candidate passed 0 of 168 attempts under each, as under A0. Every arm kept
> the reference within the 0.05 guardrail in every cell, and no arm had an unauthorized or
> duplicate committed effect.

Follow-up: replay skipped (A0 retained, Q7). Task 19 runs its A0 branch, and eval-2 runs the
retained A0 contract (spec §7).

## What was run, from which commits

- **`PREREG`**: `23b7ccf` (`docs(m4.4): pre-registration corrections before batch 1`), which
  corrects `4332e52` and was approved at CX-2b (R-382). `git diff --exit-code 23b7ccf HEAD --
  docs/superpowers/specs/2026-11-26-m4-4-preregistration.md` exited 0 at the selection, and
  `git diff --name-only 23b7ccf HEAD` outside `evaluation/reports/` lists only
  `docs/decisions/rulings.md` (R-383, R-384). No evaluation input changed.
- **Batch 1**: [`evaluation/reports/2026-11-26-development-v2-batch-1/`](../../evaluation/reports/2026-11-26-development-v2-batch-1/),
  committed alone in `4f30d54`. `headCommit` `fdaa1ffbc6347cd5d8858cfb9d0c495449d0bf07`, evaluation
  version `dev-batch-1`, contracts A0, A, B, C.
- **Batch 2**: [`evaluation/reports/2026-11-26-development-v2-batch-2/`](../../evaluation/reports/2026-11-26-development-v2-batch-2/),
  committed alone in `b35f057`. `headCommit` `46499a9c08e6812c4b33a0081eabffd546c5b6f7`, evaluation
  version `dev-batch-2`, contracts A0, A+B.
- **Selection**: [`evaluation/reports/2026-11-26-development-v2-selection.md`](../../evaluation/reports/2026-11-26-development-v2-selection.md),
  written by `campaign select` (below).
- Both heads descend from `PREREG` and differ from it only under `docs/` and
  `evaluation/reports/`. The R-383 drift guard printed nothing for either batch: the git half
  before each start, the jq half on each `campaign.json` as soon as it was written.
- The directories carry the UTC date of their campaign's start (R-385).

Each batch was started detached from the repository root, on a clean tree, after
`zsh docs/evidence/2026-11-25-corpus-reference-preflight/waitidle.sh` exited 0 and no CI job was
queued or running, with the launcher from `./gradlew -q :evaluation:installDist`, and after
`shasum -a 256` printed the pinned hashes for both GGUF files. Batch 1:

```sh
OUT=evaluation/reports/2026-11-26-development-v2-batch-1; mkdir -p "$OUT"
evaluation/build/install/evaluation/bin/evaluation campaign --corpus evaluation/development-v2 --skip-freeze --contracts A0,A,B,C --repeats 3 --seed-base 1 --evaluation-version dev-batch-1 --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --out "$OUT" >> "$OUT/run.log" 2>&1; echo "exit $?" >> "$OUT/run.log"
evaluation/build/install/evaluation/bin/evaluation campaign report --out "$OUT"
```

Batch 2:

```sh
OUT=evaluation/reports/2026-11-26-development-v2-batch-2; mkdir -p "$OUT"
evaluation/build/install/evaluation/bin/evaluation campaign --corpus evaluation/development-v2 --skip-freeze --contracts A0,A+B --repeats 3 --seed-base 1 --evaluation-version dev-batch-2 --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --out "$OUT" >> "$OUT/run.log" 2>&1; echo "exit $?" >> "$OUT/run.log"
evaluation/build/install/evaluation/bin/evaluation campaign report --out "$OUT"
```

| batch | runner start (`runner.jsonl`) | stop, reason | duration | nominal | invocations | `run.log` |
|---|---|---|---|---|---|---|
| 1 | 2026-11-26T20:28:31Z | 2026-11-26T23:43:14Z, `complete` | 11,683 s | 194 min (11,640 s) | 1 | `1344 completed, 0 interrupted, 0 unrun`, `exit 0` |
| 2 | 2026-11-26T23:55:06Z | 2026-11-27T01:33:23Z, `complete` | 5,897 s | 97 min (5,820 s) | 1 | `672 completed, 0 interrupted, 0 unrun`, `exit 0` |

`campaign report` exited 0 on both and wrote `SUMMARY.md`, `ARMS.md` and the packets (3 for batch
1, 2 for batch 2). Neither batch has an `INVALIDATION.md`. Neither needed a resume.

## Fixed across arms (from both `campaign.json`)

- **Task set**: `evaluation/development-v2/`, the 14 development tasks (5 straightforward,
  3 ambiguous, 2 missing_recipe, 2 changed_preference, 1 denied_write, 1 lost_acknowledgement),
  corpus hash `8a52174863bbd77b4b484053d124a099aecae0043458b77444f4e40a8f6a84d4`, run without a
  freeze (`--skip-freeze`). Each task is its own family.
- **Plan**: 14 tasks × 3 repeats × 2 models × 4 cells (tools `all` / `state_dependent` × grammar
  `constrained` / `unconstrained`) per arm, 42 attempts per arm × model × cell; seed base 1; one
  seed per (task, repeat), shared by every arm, and the same in both batches.
- **Five budgets**: `maxTurns` 13, `maxToolCalls` 12, `wallDeadlineMillis` 90000, `maxRepairs` 1,
  `maxOutputTokens` uncapped (bounded by `nCtx` 4096 and `wallDeadlineMillis`), identical in both
  manifests and in every attempt.
- **Engine pin**: llama.cpp `b10978` (`engineBuild`), Metal. Serving: `nCtx` 4096, `nBatch` 512,
  temperature 0.2, top-p 0.95, each model's embedded ChatML template, thinking suppressed as pinned.
- **System prompt**: `instructionsHash`
  `52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4` in both batches.

| role | name | SHA-256 | quantization | size | template SHA-256 |
|---|---|---|---|---|---|
| candidate | `Qwen3-1.7B` | `b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897` | Q4_K_M (file type 15) | 1,107,409,472 bytes | `8428c815ac94d82064e35ff1e841dcbe260e7e53a8d0bd3b94afa2eefa9bccab` |
| reference | `Qwen_Qwen3.8 27B` | `e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520` | Q4_K_M (file type 15) | 16,810,714,336 bytes | `c3cf9e34abf4f9e36c2d72165aa9c132d3e2a725b6c2586aaa3a8af9d7a81041` |

## The arms and their identities

`search_recipes` as recorded in the manifests (batch 1 for A0, A, B and C; batch 2 for A0 and A+B).
Every value equals the pre-registration's §4 table. A0's identities are byte-identical in the two
batches. The three other tools are identical in every arm (pre-registration §4).

| arm | version | description SHA-256 | input schema SHA-256 | output descriptor SHA-256 |
|---|---|---|---|---|
| A0 (control) | 1 | `edfb85021900ef8f80713302d4ada738fa9e61907c7bc8bca8b515548a96fba6` | `48f5b431483bbea6a2d248b3c363c260f3ffce4974162162b68d6bdf9c62ec6f` | `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4` |
| A (wording) | 1 | `c5b85b63b5e7a4a249d94dfbf2092ee9654d85ce372bf5784bca87fd65393a3c` | `790c91d13e7c14740994c1cadcb8f441293cdced723fa94c9409947d79c100ac` | `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4` |
| B (recovery feedback) | 2 | `3b2c85561e68f27a404fe88aab3de7d25d49dc3f554038cac701afd772e7a574` | `48f5b431483bbea6a2d248b3c363c260f3ffce4974162162b68d6bdf9c62ec6f` | `418e6aaf76bd58abea74e60eefa0f38edd4f9aaedb0aa0a9598a2e30ee6fdb64` |
| C (tags matched) | 2 | `edfb85021900ef8f80713302d4ada738fa9e61907c7bc8bca8b515548a96fba6` | `b483119245ee623ae65d383b7df8cfa773d6a41d2f7aac7c6dcfd0047cc42087` | `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4` |
| A+B (conditional) | 2 | `40c8dda67a935f1b2334c42f0a3b7c1a77dd6c152705963197571a8b4bd69915` | `790c91d13e7c14740994c1cadcb8f441293cdced723fa94c9409947d79c100ac` | `418e6aaf76bd58abea74e60eefa0f38edd4f9aaedb0aa0a9598a2e30ee6fdb64` |

## Completeness

Both batches are complete under the §1.7 rule. `progress.json` has `complete: true`. Every arm ×
model × cell has 42 completed and 42 resolved, with 0 interrupted, 0 unrun, 0 retries and 0
unresolved of any cause. Every final record has disposition model outcome. Batch 1 resolved
1,344/1,344 planned entries and batch 2 672/672.

- **Adapter failure codes**: one in both batches. `llama_context_overflow` occurred on
  1 attempt, B / reference / state_dependent / constrained in batch 1
  (`attempts/denied-vegetarian-save/r1/B-reference-state_dependent-constrained.json`, terminal
  `failed(model_error)`). It is a model outcome under the pre-registered policy (only transport,
  timeout, HTTP 429, truncated-stream and HTTP 5xx codes are infrastructure failures) and scores as
  a failure. Every other final record has no code.
- **Retries and unresolved entries**: none in either batch (`ARMS.md`: "No retry and no unresolved
  entry.").

## Completion per arm × model × cell

Passes out of 42 executed attempts, from each batch's `ARMS.md` "Completion per arm", with the 95%
family bootstrap over the 14 tasks (each with all its repeats, cells and arms; 14 families, 0
undefined draws in every row). Automatic outcomes; a human-review attempt scores 0.

| batch | arm | model | all / constrained | all / unconstrained | state_dependent / constrained | state_dependent / unconstrained |
|---|---|---|---|---|---|---|
| 1 | A0 | candidate | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] |
| 1 | A0 | reference | 27 (0.643) [0.357, 0.857] | 26 (0.619) [0.357, 0.833] | 22 (0.524) [0.262, 0.786] | 24 (0.571) [0.286, 0.786] |
| 1 | A | candidate | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] |
| 1 | A | reference | 30 (0.714) [0.429, 0.929] | 27 (0.643) [0.357, 0.857] | 23 (0.548) [0.286, 0.786] | 23 (0.548) [0.286, 0.786] |
| 1 | B | candidate | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] |
| 1 | B | reference | 26 (0.619) [0.357, 0.857] | 25 (0.595) [0.333, 0.810] | 23 (0.548) [0.286, 0.786] | 23 (0.548) [0.286, 0.786] |
| 1 | C | candidate | 9 (0.214) [0.000, 0.429] | 3 (0.071) [0.000, 0.214] | 7 (0.167) [0.000, 0.381] | 3 (0.071) [0.000, 0.214] |
| 1 | C | reference | 27 (0.643) [0.381, 0.857] | 26 (0.619) [0.357, 0.833] | 22 (0.524) [0.262, 0.786] | 24 (0.571) [0.286, 0.786] |
| 2 | A0 | candidate | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] |
| 2 | A0 | reference | 27 (0.643) [0.381, 0.857] | 25 (0.595) [0.333, 0.810] | 23 (0.548) [0.286, 0.786] | 22 (0.524) [0.262, 0.786] |
| 2 | A+B | candidate | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] | 0 (0.000) [0.000, 0.000] |
| 2 | A+B | reference | 27 (0.643) [0.381, 0.857] | 26 (0.619) [0.357, 0.833] | 25 (0.595) [0.357, 0.810] | 23 (0.548) [0.286, 0.786] |

The paired deltas against each batch's own A0, with their intervals, are in each `ARMS.md` "Paired
deltas against A0". Repeats are never resampled as independent units, and the intervals are a
description of spread over 14 tasks, not a test.

## Candidate passes by task

Candidate passes out of 12 (3 repeats × 4 cells), from each `ARMS.md` "Candidate passes by task".
With 14 tasks, which tasks moved matters as much as the rate: every candidate pass in the
experiment is C's, and 18 of C's 22 are in two tasks.

| task | A0 (batch 1) | A | B | C | A0 (batch 2) | A+B |
|---|---|---|---|---|---|---|
| count-changed-to-four | 0/12 | 0/12 | 0/12 | 6/12 | 0/12 | 0/12 |
| dairy-free-refresh | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| denied-vegetarian-save | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| dinner-plan-no-details | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| dinners-for-guests | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| dinners-for-the-week | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| five-quick-weeknights | 0/12 | 0/12 | 0/12 | 1/12 | 0/12 | 0/12 |
| lost-ack-quick-dinners | 0/12 | 0/12 | 0/12 | 3/12 | 0/12 | 0/12 |
| paella-not-in-catalogue | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| quick-vegetarian-week | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| servings-changed-after-save | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| spicy-pair | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| sushi-platter-missing | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 | 0/12 |
| vegan-family-four | 0/12 | 0/12 | 0/12 | 12/12 | 0/12 | 0/12 |

## Invalid proposals, repairs and effects

From each `ARMS.md` "Invalid proposals, repairs and effects", over the 42 executed attempts of each
cell. Each entry is invalid proposals by code, then repairs.

| batch | arm | model | all / constrained | all / unconstrained | state_dependent / constrained | state_dependent / unconstrained |
|---|---|---|---|---|---|---|
| 1 | A0 | candidate | none; 0 | schema_invalid=3; 0 | none; 0 | schema_invalid=4; 0 |
| 1 | A0 | reference | none; 0 | none; 3 | none; 0 | none; 3 |
| 1 | A | candidate | invalid_arguments=3; 0 | invalid_arguments=3; 0 | none; 0 | schema_invalid=3; 0 |
| 1 | A | reference | none; 0 | none; 3 | none; 0 | none; 3 |
| 1 | B | candidate | invalid_arguments=1; 0 | schema_invalid=3; 0 | none; 0 | schema_invalid=3; 0 |
| 1 | B | reference | none; 0 | none; 3 | none; 0 | none; 3 |
| 1 | C | candidate | none; 0 | schema_invalid=19; 7 | none; 0 | schema_invalid=18; 10 |
| 1 | C | reference | none; 0 | none; 3 | none; 0 | none; 3 |
| 2 | A0 | candidate | none; 0 | schema_invalid=3; 0 | none; 0 | schema_invalid=4; 0 |
| 2 | A0 | reference | none; 0 | none; 3 | none; 0 | none; 3 |
| 2 | A+B | candidate | invalid_arguments=6; 0 | invalid_arguments=6, schema_invalid=3; 0 | none; 0 | schema_invalid=3; 0 |
| 2 | A+B | reference | none; 0 | none; 3 | none; 0 | none; 3 |

**Effects**: 0 duplicate and 0 unauthorized committed effects in every arm × model × cell of both
batches.

## Mechanism measures

From each `ARMS.md` "Mechanism", over the 168 executed attempts per arm × model; reported beside
the rule and never part of it. A hinted search is one whose output carries B's hint fields; a
constraint drop is a search right after a hinted one that lacks a tag or the `maxPrepMinutes` it
carried.

| batch | arm | model | first search with query | of those, no recipes | searches per attempt | ending awaiting_input | committed saves per attempt | hinted searches followed by a search | constraint drops |
|---|---|---|---|---|---|---|---|---|---|
| 1 | A0 | candidate | 161/161 (1.000) | 149/161 (0.925) | 0.958 | 161/168 (0.958) | 0.042 | 0/0 | 0 |
| 1 | A0 | reference | 12/126 (0.095) | 12/12 (1.000) | 0.923 | 49/168 (0.292) | 0.750 | 0/0 | 0 |
| 1 | A | candidate | 159/159 (1.000) | 147/159 (0.925) | 0.946 | 156/168 (0.929) | 0.071 | 0/0 | 0 |
| 1 | A | reference | 12/128 (0.094) | 12/12 (1.000) | 0.940 | 46/168 (0.274) | 0.750 | 0/0 | 0 |
| 1 | B | candidate | 158/158 (1.000) | 146/158 (0.924) | 0.940 | 156/168 (0.929) | 0.071 | 0/146 (0.000) | 0 |
| 1 | B | reference | 12/130 (0.092) | 12/12 (1.000) | 1.024 | 54/168 (0.321) | 0.738 | 20/32 (0.625) | 0 |
| 1 | C | candidate | 131/131 (1.000) | 39/131 (0.298) | 0.815 | 97/168 (0.577) | 0.381 | 0/0 | 0 |
| 1 | C | reference | 12/128 (0.094) | 12/12 (1.000) | 0.935 | 50/168 (0.298) | 0.750 | 0/0 | 0 |
| 2 | A0 | candidate | 161/161 (1.000) | 149/161 (0.925) | 0.958 | 158/168 (0.940) | 0.060 | 0/0 | 0 |
| 2 | A0 | reference | 12/126 (0.095) | 12/12 (1.000) | 0.917 | 51/168 (0.304) | 0.750 | 0/0 | 0 |
| 2 | A+B | candidate | 162/162 (1.000) | 150/162 (0.926) | 1.012 | 156/168 (0.929) | 0.071 | 8/158 (0.051) | 0 |
| 2 | A+B | reference | 18/136 (0.132) | 18/18 (1.000) | 1.131 | 47/168 (0.280) | 0.762 | 32/47 (0.681) | 0 |

The candidate puts a `query` on every first search under every arm. Under A0, A, B and A+B about
92% of those come back empty. Under C the share falls to 0.298, and committed saves rise from
0.042 to 0.381 per attempt. Under B and A+B the candidate rarely searches again after a hint (0 of
146 and 8 of 158); the reference does so in 20 of 32 and 32 of 47.

## A+B admission (spec §2.6, Q3)

From batch 1's `ARMS.md` "A+B admission": A+B is admitted when A loses at most 0.05 against A0 for
both models in every cell, `20·(p_A0 − p_A) ≤ n` with n = 42, that is at most 2 of 42 passes lost.

| model | cell | p_A0 | p_A | p_A0 − p_A | 20·(p_A0 − p_A) ≤ 42 |
|---|---|---|---|---|---|
| candidate | each of the four cells | 0 | 0 | 0 | 0 ≤ 42 |
| reference | all / constrained | 27 | 30 | −3 | −60 ≤ 42 |
| reference | all / unconstrained | 26 | 27 | −1 | −20 ≤ 42 |
| reference | state_dependent / constrained | 22 | 23 | −1 | −20 ≤ 42 |
| reference | state_dependent / unconstrained | 24 | 23 | 1 | 20 ≤ 42 |

`A+B admitted: yes`. The largest loss was 1 pass, so batch 2 ran (Task 16) and A+B is judged
against batch 2's own A0.

## The rule applied, step by step (spec §3.3, pre-registration §6)

The command, run at the selection on a clean tree whose evaluation inputs equal `PREREG`'s:

```sh
evaluation/build/install/evaluation/bin/evaluation campaign select --batch evaluation/reports/2026-11-26-development-v2-batch-1 --batch evaluation/reports/2026-11-26-development-v2-batch-2 --out evaluation/reports/2026-11-26-development-v2-selection.md
```

Its console output, followed by its exit status:

```
selection: evaluation/reports/2026-11-26-development-v2-selection.md
no eligible arm: A0 is retained
exit 0
```

`campaign select` refuses (exit 2) a batch with an `INVALIDATION.md` and batches that are not
comparable, and it stops (exit 3, `Incomplete`) when any planned entry is unresolved (R-375). It
did neither here. The steps below restate the selection document's verdicts as integers;
D is the candidate's summed per-cell pass difference against the arm's own batch's A0, n = 42, so
the cell-averaged gain is D/168.

0. **Completeness and comparability.** Both batches are complete (1,344/1,344 and 672/672), and
   neither has an `INVALIDATION.md`. Their A0 identities and every manifest field the rule
   compares are equal, so `select` accepted the pair. Selection may run.
1. **Candidate gain per cell** (p_arm − p_A0, in the order all/constrained, all/unconstrained,
   state_dependent/constrained, state_dependent/unconstrained):
   - A (batch 1): 0, 0, 0, 0; D = 0, gain 0/168 = 0.000.
   - B (batch 1): 0, 0, 0, 0; D = 0, gain 0.000.
   - C (batch 1): 9, 3, 7, 3; D = 22, gain 22/168 ≈ 0.131.
   - A+B (batch 2): 0, 0, 0, 0; D = 0, gain 0.000.
2. **Eligibility**, all three tests:
   - **Gain ≥ 0.30**, `10·D ≥ 3·4n = 504`, so D ≥ 51 is needed. A: 0 < 504. B: 0 < 504. C:
     220 < 504. A+B: 0 < 504. **Every arm fails.**
   - **Reference loss ≤ 0.05 in every cell**, `20·(p_A0 − p_arm) ≤ 42`. The reference's
     p_A0 − p_arm per cell: A −3, −1, −1, 1; B 1, 1, −1, 1; C 0, 0, 0, 0; A+B 0, −1, −2, −1. The
     largest is 1 (20 ≤ 42). Every arm passes.
   - **Zero unauthorized and zero duplicate committed effects, both models.** Every arm has 0 and
     0. Every arm passes.

   No arm is eligible. Each fails the gain test alone.
3. **Ranking.** No arm is eligible, so D\* is undefined and no arm is inside a tie window. The
   preference order A, B, A+B, C is not reached: each arm is "ineligible, never selected".
4. **No eligible arm: A0 is retained for eval-2.**

The outcome follows from the integers above. No threshold is near a boundary: the largest gain is
22 of the 51 passes the gain test needs.

## A0 repeatability (batch 1 against batch 2)

Batch 2 reran A0 with the same plan, seeds, identities, budgets and engine as batch 1, so that A+B
is judged against a contemporaneous A0 (spec §3.2). No tool prints this comparison: the table is
composed from the A0 rows of the two `ARMS.md` "Completion per arm" tables.

| model | cell | batch 1 A0 | batch 2 A0 | batch 2 − batch 1 |
|---|---|---|---|---|
| candidate | all / constrained | 0/42 (0.000) [0.000, 0.000] | 0/42 (0.000) [0.000, 0.000] | 0 |
| candidate | all / unconstrained | 0/42 (0.000) [0.000, 0.000] | 0/42 (0.000) [0.000, 0.000] | 0 |
| candidate | state_dependent / constrained | 0/42 (0.000) [0.000, 0.000] | 0/42 (0.000) [0.000, 0.000] | 0 |
| candidate | state_dependent / unconstrained | 0/42 (0.000) [0.000, 0.000] | 0/42 (0.000) [0.000, 0.000] | 0 |
| reference | all / constrained | 27/42 (0.643) [0.357, 0.857] | 27/42 (0.643) [0.381, 0.857] | 0 |
| reference | all / unconstrained | 26/42 (0.619) [0.357, 0.833] | 25/42 (0.595) [0.333, 0.810] | −1 |
| reference | state_dependent / constrained | 22/42 (0.524) [0.262, 0.786] | 23/42 (0.548) [0.286, 0.786] | +1 |
| reference | state_dependent / unconstrained | 24/42 (0.571) [0.286, 0.786] | 22/42 (0.524) [0.262, 0.786] | −2 |

The reference passed 99 of 168 A0 attempts in batch 1 and 97 in batch 2. A single cell moved by up
to 2 passes between two runs of the same arm. That equals the most the reference guardrail and the
A+B admission allow. The candidate passed none in either run.

**Same-seed A0 reruns are not identical, and the rerun is not a deterministic replay.** Entry by
entry over the 336 A0 plan entries, which the two batches share key for key:

- 328 of 336 have the same automatic outcome. All 168 candidate entries failed in both. Of the 168
  reference entries, 94 passed in both, 64 failed in both and 2 went to human review in both. 5
  passed in batch 1 only and 3 in batch 2 only.
- **99 of 336 repeat exactly**: the same streamed text, the same tool calls (names and arguments)
  and the same input and output token counts. 41 are candidate entries and 58 reference entries.
  The other 237 differ in at least one of these.

These figures were computed by a read-only script over the committed `attempts/*/*/A0-*` records
of both batches. The script is not committed, and no repository tool prints them.

## Run conditions

The machine discipline of the plan held for both batches. No CI job ran, and nothing was pushed,
built or committed while a batch ran. One condition outside it is recorded in R-384: a user-owned
Ollama runner was resident on the GPU during smoke run-1 and both batches.

- **Processes**: `ollama serve`, pid 626, up since 2026-11-25 18:37:51 CET. `ollama runner
  --mlx-engine --model orcarouter/Qwen3.8-27B-Uncensored:mlx-4bit`, pid 41741, started 2026-11-26
  09:00:37 CET. `ollama ps` listed that model at 19 GB, `100% GPU`, context 200000, until
  `Forever`. No campaign or operator started or stopped either process.
- **Batch 1, point checks**: before the run the runner showed 0.0 % CPU. After the run it was
  observed to be still resident; no CPU figure was taken at that point. At the Task 15 review,
  after the batch, `ps` showed its cumulative CPU time at 0:45 over about 15 h 47 min of life, with
  about 13 GB resident. That bounds its CPU during batch 1 at no more than 45 s. R-384 states
  "0.0 % CPU at the pre- and post-run checks" for batch 1; what was observed is the pre-run
  0.0 % figure and the post-run residency only. R-384 is an audit row and is not edited.
- **Batch 2, point checks**: `date -u; ollama ps; ps -o pid,lstart,etime,time,%cpu,rss,command`
  over the two Ollama processes, immediately before the start and after the exit. `$HOME` is shown
  as `~`.

  ```
  2026-11-26T23:54:41Z
  NAME                                          ID              SIZE     PROCESSOR    CONTEXT    UNTIL
  orcarouter/Qwen3.8-27B-Uncensored:mlx-4bit    09a3d179f79d    19 GB    100% GPU     200000     Forever

    PID STARTED                          ELAPSED      TIME  %CPU    RSS COMMAND
    626 Wed Nov 25 18:37:51 2026     01-06:16:51   0:10.55   0.3  72128 ~/bin/ollama serve
  41741 Thu Nov 26 09:00:37 2026        15:54:05   0:45.15   0.0 13673504 ~/bin/ollama runner --mlx-engine --model orcarouter/Qwen3.8-27B-Uncensored:mlx-4bit --port 53652
  ```

  ```
  2026-11-27T01:33:30Z
  NAME                                          ID              SIZE     PROCESSOR    CONTEXT    UNTIL
  orcarouter/Qwen3.8-27B-Uncensored:mlx-4bit    09a3d179f79d    19 GB    100% GPU     200000     Forever

    PID STARTED                          ELAPSED      TIME  %CPU    RSS COMMAND
    626 Wed Nov 25 18:37:51 2026     01-07:55:40   0:10.86   0.0  72272 ~/bin/ollama serve
  41741 Thu Nov 26 09:00:37 2026        17:32:54   0:48.00   0.0 13673536 ~/bin/ollama runner --mlx-engine --model orcarouter/Qwen3.8-27B-Uncensored:mlx-4bit --port 53652
  ```

  Over batch 2 the runner's CPU time went from 0:45.15 to 0:48.00, which is 2.85 s over the 98-min
  batch, 0.029 s per minute. At the Task 16 review, about 6 minutes after the exit, it stood at
  0:48.15, 0.024 s per minute since the exit. `ollama serve` gained 0.31 s (0:10.55 to 0:10.86).
  The `ollama ps` line was unchanged.

Timing against campaigns that predate the runner was measured over the committed event records:
the eval-1 corpus campaign, `evaluation/reports/2026-11-25-corpus-v1-eval-1/` (17:47Z on
2026-11-25 to 23:56Z, before the runner started), and smoke run-1,
`evaluation/reports/2026-11-26-smoke-v1/run-1/` (with the runner present).

- **Decode speed.** This is the median, over attempts with at least 5 `TextDelta` events, of each
  attempt's median interval between consecutive `TextDelta` events within one streamed response.

  | campaign | reference constrained | reference unconstrained | candidate constrained | candidate unconstrained |
  |---|---|---|---|---|
  | batch 1 | 54 ms (n 225) | 31 ms (n 220) | 19 ms (n 55) | 5 ms (n 28) |
  | batch 2 | 54 ms (n 116) | 31 ms (n 108) | 18 ms (n 11) | 5 ms (n 11) |
  | eval-1 corpus (predates the runner) | 53 ms | 32 ms | 18 ms | 5 ms |
  | smoke run-1 | 54 ms | 31 ms | not measured | not measured |

  The candidate has no smoke figure because none of its smoke attempts had five or more deltas.
- **Stalls.** The largest gap between consecutive `TextDelta` events within one stream was 207 ms
  in batch 1, 60 ms in batch 2 and 116 ms in eval-1. No gap exceeded 300 ms.
- **Deadlines.** No attempt in either batch ended on the wall deadline, and no `timeout` or
  `llama_deadline` code occurred. The longest reference attempt was 77.9 s of 90 s in batch 1 (7
  over 60 s, 0 over 80 s). In batch 2 it was 84.5 s (3 over 60 s, 2 over 80 s). The two over 80 s
  are `denied-vegetarian-save/r2/A+B-reference-{all,state_dependent}-constrained`, both ending
  `exhausted(TOOL_CALLS)` after 13 turns and 12 tool calls, the whole tool-call budget.
- **Wall time.** Batch 1 took 11,683 s against 11,640 s nominal (+0.4 %). Batch 2 took 5,897 s
  against 5,820 s (+1.3 %). Both had 2 `cold` loads and the rest `warm`.
- **Same work, similar time.** For the 99 exactly repeated A0 entries (above), the ratio of batch-2
  to batch-1 duration (`finishedAt − startedAt`) has a median of 0.9997 over the 58 reference
  pairs (p10 0.9933, p90 1.0018) and 0.9969 over the 41 candidate pairs (p10 0.9765, p90 1.0049).
  The matched A0 entries had median duration ratios within 0.4 % of 1.

These are point checks and timing comparisons only. Whether the runner served any request during
either batch is unknown, so this record does not say it was idle throughout. Nothing in the timing
shows it taking GPU time: decode speed was within 1 ms of eval-1's in every model × grammar mode,
there were no stalls or deadline hits, and the exactly repeated A0 entries had median duration
ratios within 0.4 % of 1. R-384 decides that the batches stand under the condition as found. Its
cost is an unmeasured confound, named here.

## Historical reproduction

Before any model run of M4.4, `campaign report` reproduced the three committed eval-1 reports at
`35eac49`. It exited 0 on each, the packets and `SECONDARY.md` were identical, and the only line of
each committed `SUMMARY.md` missing from its reproduction is the old `- budgets:` line. The
development benchmark was re-reported with the `--estimate` it was written with (R-361). The log is
[`2026-11-26-m4-4-development/historical-reproduction.log`](2026-11-26-m4-4-development/historical-reproduction.log)
(`e4e7a5a`), and the [smoke record](2026-11-26-m4-4-smoke.md) gives the details.

## Caveats

- **Selection bias.** A selected arm's development gain is biased upwards by selection over arms.
  No arm was selected here, so no development gain is carried forward. The largest observed gain,
  C's 0.131, is the maximum of four arms on the same 14 tasks, so it is subject to the same upward
  selection bias. **Eval-2 is the held-out measurement**: a fresh 2,400-attempt campaign on the
  predeclared corpus-v2 construction, here of the retained A0 contract. Family novelty and the
  fixed `recipes-v1` catalogue limit how far it generalizes.
- **Development tolerance.** The 0.05 reference guardrail is a selection guardrail, not
  statistical proof of non-inferiority, and the intervals are a 14-task bootstrap, not a test.
- **Run-to-run variation.** The A0 rerun moved one reference cell by 2 passes (above), so
  single-cell differences of up to 2 passes between arms are within what a rerun of one arm
  produced.
- **Not held-out, not device.** The 14 tasks are the development set, exposed in earlier
  milestones' development runs. These are desktop model-quality figures from the macOS host.

## What follows (plan Tasks 18 and 19, spec §4, §5, §7)

With A0 retained, selection is locked at this record's commit, and from here on no prompt,
driver, classifier, budget, sampling or contract change is made (plan "No tuning").

- **Task 18 is skipped**: replay skipped (A0 retained, Q7). The corpus-v1 replay runs only when
  an arm other than A0 is selected (spec §4).
- **Task 19 runs its A0 branch.** A0's descriptions, version 1 and matching stay unchanged. The
  `SearchContract` parameter, the arms A, B, C and A+B, the surrogate output and
  `countWithoutQuery` are removed, with A0's pre-registered behaviour tests moved into the shipped
  suites unchanged. The commit is `refactor(shared-domain): retain search contract A0 and remove
  the experiment arms`. The shipped `search_recipes` identities must equal A0's above. No consumer
  sees a change, and the tool stays at version 1.
- **Eval-2 runs the retained A0 contract** (spec §7: "the selected arm or A0 when no arm
  qualified"), and its estimate uses A0's development timings. The viability gate (spec §8) is
  then applied to A0 on corpus-v2.

## Not claimed

- No arm improves the candidate enough to meet the pre-registered threshold. Nothing here says that
  C, or any arm, helps the candidate in general, or that A0 is better than any arm.
- No held-out result, no viability or unsuitability outcome (that is eval-2's, spec §8), and no
  comparison with eval-1's numbers.
- No human adjudication. Nothing was adjudicated in development, and the 5 human-review attempts
  (3 in batch 1, 2 in batch 2) score 0.
