# Desktop held-out corpus — frozen at 71c2f69

The implementation, prompts and model settings were frozen at
`71c2f69767646551a7c28f4bc3e4e94d421da512` before this run (R-234). This follows the September 22
84-attempt development run. Evaluation, domain, core, protocol and native-engine sources, and the
task files, are unchanged from that development run's implementation commit `415d439`.
The later commits fix Apple packaging and record consistency; the model pin is unchanged.

Label: **desktop llama.cpp on macOS, model-quality evidence, not embedded**.
Host: Apple M3 Ultra, 32 cores, 256 GiB RAM, macOS 27.0. Engine b10978, Metal,
Qwen3-1.7B Q4_K_M, SHA-256
`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`.
Context 4096, batch 512, temperature 0.2, top-p 0.95. The generated model metadata retains
`quantization: unavailable`; Q4_K_M here comes from the unchanged pin, not a rewritten report field.

## Executed command

From a clean checkout at the frozen commit:

```sh
PIZCO_COMMIT=$(git rev-parse HEAD) PIZCO_FROZEN_COMMIT=$(git rev-parse HEAD) PIZCO_PARTITION=held-out PIZCO_RUN_LABEL=frozen-71c2f69 ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk evaluation/desktop-llama.sh
```

The freeze gate accepted the exact HEAD. The command exited 0 after **36 attempts**:
six held-out tasks × two modes × three repeats, then three `compare --dimension mode` commands.
Each mode pair shares its seed schedule; mode order alternates per repeat. There was no retry,
prompt change, model change or grading change after observing the results.

[Raw attempts, manifests, summaries, comparisons and command log](../../evaluation/reports/2026-09-30-desktop-llama-frozen-71c2f69/)
are preserved as generated. The old development reports remain unchanged.

## Results

| Mode | Attempts | Passed | Failed | Human review | Valid response envelopes |
|---|---:|---:|---:|---:|---:|
| Constrained | 18 | 0 | 12 | 6 | 36 |
| Unconstrained | 18 | 0 | 12 | 6 | 36 |

All 36 attempts have disposition `MODEL_OUTCOME`; none is an infrastructure failure, harness
defect, unsupported case or budget exhaustion. Human review remains a separate outcome, not a
pass or failure. All attempts ended `awaiting_input`. Every attempt called `search_recipes` once;
33 of those searches returned an empty recipe list. None called `save_plan`.

All 72 envelopes were valid. All three comparisons passed the manifest-compatibility gate,
without `--allow-incompatible`. Ten of the eighteen paired redacted transcripts are identical;
all pairs have the same final outcome. This sample shows no task-success difference between modes;
it does not establish that grammar constraints are generally ineffective.

The generated summaries deliberately keep held-out results in their own section: their ordinary
(non-held-out) tables contain zero attempts. Those zeroes do not mean the run was skipped.
Timings remain exploratory; these reports are not device or release-performance evidence.

## Consequences

The desktop corpus evidence requirement is now complete: the 84 development attempts and these
36 held-out attempts remain separately reported. The task-quality result is poor in both
partitions; valid structured actions did not produce successful plans.

These held-out results are now observed. They remain the first held-out evaluation of the frozen
implementation. Any future prompt, model, settings or implementation change driven by them must
be recorded, and the same tasks must not be called untouched evaluation evidence for that change.
The iPhone embedded matrix remains blocked by the separately recorded memory-pressure failures;
this desktop run does not close it. PR #10 remains a draft.

Validation: all 36 records identify the frozen commit and `heldOut: true`, every mode pair has
matching requested seeds, and six run sets plus three comparison reports exist. Repository
checks `./gradlew ktfmtCheck jvmTest :evaluation:test` passed. No code or task file changed.

Correction (review, 2026-09-30): the sentence "Every attempt called `search_recipes` once; 33 of
those searches returned an empty recipe list" is imprecise. Every attempt proposed `search_recipes`
once, but 33 searches were dispatched. The three unconstrained `beef-wellington-and-duck` attempts
(repeats 1 to 3) proposed `search_recipes` with arguments core rejected as `schema_invalid`
(`ActionRejected`), so those searches never ran. Per-response argument grades were 33 valid and 3
`schema_invalid`, so "valid structured actions" holds for the 72 envelopes, not for every tool
argument set.

Note 2026-10-05: Operator: run by the maintainer (commit author of `afffe4e`). Appended under the R-213 operator rule; nothing above is edited.
