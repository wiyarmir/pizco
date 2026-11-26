# eval-1 adjudication: model decisions, confirmed by codex in the maintainer's stead

**These 286 decisions are model decisions, confirmed by codex in the maintainer's stead.**
`evaluation/corpus-v1/RUBRIC.md` says no model judges an answer, and spec §7.3 assigns
adjudication to the maintainer. The maintainer delegated approvals to codex, so codex decided
these cases (R-342), and the maintainer then delegated their confirmation to codex as well
("ask codex regardless", 2026-11-26; R-344). No human adjudicated or confirmed any case. Each file
carries `"adjudicator": "codex-cli 0.166.0"` and `"confirmedBy": "codex-cli 0.166.0"`. Because every
model decision carries a `confirmedBy`, `SECONDARY.md` labels itself model-adjudicated and
confirmed in the maintainer's stead, and it counts the decisions per adjudicator and per
confirmer. Until the confirmation the decisions were labelled provisional.

## Who decided, and how

- **Adjudicator:** codex (`codex-cli 0.166.0`) ran `codex exec -s read-only`, one run per batch of
  24 cases (the last batch had 22). Its output was structured by `../adjudication-method/schema.json`.
- **Blind:** codex ran in a directory holding only `packets/case-*.md`, `RUBRIC.md`,
  `INGREDIENTS.md` and `Recipes.kt` (the `recipes-v1` catalogue). There was no `mapping.json`, and
  the driver checks for that before any run. The packets are the re-rendered ones, with tool
  arguments normalised (R-340).
- **Prompt:** `../adjudication-method/prompt-head.md`, followed by the batch's case ids, one per
  line as `- case-NNNN`. It carries the interpretation ruling R-341:
  - "unclassifiable" in `RUBRIC.md` is the automatic driver's limit, not a decision;
  - a question is success only where an acceptable entry permits it and every other predicate of
    that entry holds;
  - definite-violation precedence holds;
  - indeterminate applies only when a careful reader cannot tell what the question asks, or the
    packet lacks the facts.

  The rubric file and the automatic outcomes are unchanged.
- **Driver:** `../adjudication-method/run.sh` (usage: `run.sh <repo> <reportdir-rel> <workdir>
  <batchsize>`, batch size 24). It refuses an existing output directory, and it keeps batch
  lists, prompts and logs in their own subdirectories.
- **Result:** 80 success, 206 failure, 0 indeterminate. Each file is
  `{caseId, decision, reason, adjudicator}`. The decision and reason are exactly as codex returned
  them, except for the consistency resolution below.

**Clean rerun.** The ruled pass was rerun after a driver defect. The first ruled run's driver
looped over every `batch-*` file in its work directory. That directory still held the earlier
run's per-batch prompts and logs, so the driver also ran codex on prompts built from those files.
That run was discarded whole. These decisions come from the clean rerun, in a fresh directory,
with the fixed driver.

## Consistency check and resolution

`../adjudication-method/consistency/identical-packets.py` groups the packets whose content is
identical after their `# case-NNNN` heading, and reports any group with differing decisions. Run
it from the repository root:

```sh
python3 -I evaluation/reports/2026-11-25-corpus-v1-eval-1/adjudication-method/consistency/identical-packets.py evaluation/reports/2026-11-25-corpus-v1-eval-1
```

The check found 59 groups of identical packets (205 packets). In the rerun, exactly one group
differed: `case-0110` was success and `case-0253` was failure, on byte-identical content. That
violates the prompt's "the same situation gets the same decision".

The resolution was one more blind codex run (`codex-cli 0.166.0`):
- It ran in a directory holding only `packets/case-0110.md` and the three reference files.
- Its prompt was `../adjudication-method/consistency/prompt.md`. That is the ruled prompt with the
  two conflicting reasons quoted.
- It decided failure: the question asks for approval to save a proposed plan, not for the missing
  servings value. The output is `../adjudication-method/consistency/out.json`.

That decision and reason now stand in both `case-0110.json` (changed from success to failure) and
`case-0253.json` (still failure, with the shared reason). After the resolution the check reports
0 differing groups.

## Literal pass (sensitivity only)

`../adjudication-method/literal-pass.json` holds a first pass under
`../adjudication-method/prompt-head-literal.md`, which is the same prompt without the
interpretation ruling. It gave 83 success, 31 failure and 172 indeterminate. `campaign report`
does not read it.

It ran under an earlier version of the driver, which is not committed. That version differed from
`run.sh` in where it kept batch files: it wrote batch lists, prompts and logs into the work
directory itself and looped over `batch-*` there. It also skipped a batch whose output existed,
where `run.sh` refuses an existing output directory. That stale-file glob is the defect described
above. It could not affect the literal pass, which ran in a fresh directory, and the literal run's
log shows exactly 12 batches.

## Confirmation in the maintainer's stead

- **Confirmer:** codex (`codex-cli 0.166.0`), a separate blind pass after the adjudication above,
  one `codex exec -s read-only` run per batch of 24 cases (the last batch had 22), its output
  structured by `../adjudication-method/confirmation/schema.json`.
- **Blind:** codex ran in a directory holding only `packets/case-*.md`, the decisions
  `decisions/case-*.json`, `RUBRIC.md`, `INGREDIENTS.md` and `Recipes.kt`. There was no
  `mapping.json`, and the driver checks for that before any run.
- **Prompt:** `../adjudication-method/confirmation/prompt-head.md`, followed by the batch's case
  ids. It asks for an independent judgement from the packet first, then a comparison with the
  earlier decision: `confirm` if the decision is correct under the rubric and the interpretation
  ruling R-341 (restated in the prompt), `dispute` with a proposed decision if not.
- **Driver:** `../adjudication-method/confirmation/run.sh` (usage: `run.sh <repo> <reportdir-rel>
  <workdir> <batchsize>`, batch size 24). It refuses an existing work directory.
- **Result:** 286 of 286 confirmed, 0 disputed; every proposed decision equals the decision on
  file. The reviews are in `../adjudication-method/confirmation/reviews.json`, one entry per case,
  `caseId → {verdict, proposedDecision, reason}`, merged from the 12 batch outputs as codex
  returned them. The decisions and reasons in this directory are unchanged; only `confirmedBy` was
  added.

## Adjudicator configuration

`codex-cli 0.166.0`, the value of `adjudicator` and `confirmedBy` in every decision file, names
the client, not the model. Those fields are left as they are, and the model is recorded here. The
effective configuration comes from each codex run's log header. The logs are not committed.

- **Ruled adjudication pass** (12 batches, the binding clean rerun): model `gpt-6-astra`, provider
  openai, reasoning effort `medium`, reasoning summaries none, sandbox read-only, approval never.
- **Consistency resolution** (`case-0110` / `case-0253`, one run): the same configuration.
- **Confirmation pass** (12 batches): the same configuration.
- **Literal pass:** not recorded. Its logs were overwritten by the defective driver's re-runs. It
  ran minutes before them with the same client and the same default configuration, so its model is
  inferred to be the same, not recorded.

The drivers did not pin a model. They relied on codex's default model and reasoning effort. To
reproduce the configuration, pass `-m gpt-6-astra -c model_reasoning_effort=medium` to
`codex exec`. That flag set was not the one used, so no command with it is claimed as run.

## Overriding a decision

The maintainer can still override any case: change its `decision` (`success`, `failure` or
`indeterminate`) and `reason`, and remove its `adjudicator` and `confirmedBy` fields. A decision
without an `adjudicator` is the maintainer's. A model decision without a `confirmedBy` is
provisional, and while any file holds one, `SECONDARY.md` labels itself provisional again.

Then rerun the report from the repository root:

```sh
./gradlew :evaluation:installDist -q
evaluation/build/install/evaluation/bin/evaluation campaign report --out evaluation/reports/2026-11-25-corpus-v1-eval-1
```

The report rewrites `SECONDARY.md`, and rewrites `SUMMARY.md` and `packets/` byte-identically.
When no file carries an `adjudicator`, `SECONDARY.md` carries neither label. The report refuses a
file whose name differs from its `caseId`, or whose decision is not one of the three.
