# eval-1 adjudication: provisional model decisions

**These 286 decisions are PROVISIONAL model decisions, pending the maintainer's confirmation.**
`evaluation/corpus-v1/RUBRIC.md` says no model judges an answer, and spec §7.3 assigns
adjudication to the maintainer. The maintainer delegated approvals to codex, so codex decided
these cases, and the maintainer has not yet confirmed them (R-342). Each file carries
`"adjudicator": "codex-cli 0.166.0"`. While any file carries an `adjudicator`, `SECONDARY.md`
labels itself provisional and model-adjudicated, and it counts the decisions per adjudicator.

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

## Confirming or overriding a decision

The maintainer has two ways to act on a case:
- **Confirm:** remove the `adjudicator` field from its file. A decision without an `adjudicator`
  is the maintainer's.
- **Override:** change its `decision` (`success`, `failure` or `indeterminate`) and `reason`, and
  remove the `adjudicator` field.

Then rerun the report from the repository root:

```sh
./gradlew :evaluation:installDist -q
evaluation/build/install/evaluation/bin/evaluation campaign report --out evaluation/reports/2026-11-25-corpus-v1-eval-1
```

The report rewrites `SECONDARY.md`, and rewrites `SUMMARY.md` and `packets/` byte-identically.
When no file carries an `adjudicator`, `SECONDARY.md` drops the provisional label. The report
refuses a file whose name differs from its `caseId`, or whose decision is not one of the three.
