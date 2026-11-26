# eval-1 adjudication: provisional model decisions

**These 286 decisions are PROVISIONAL model decisions, pending the maintainer's confirmation.**
`evaluation/corpus-v1/RUBRIC.md` says no model judges an answer, and spec §7.3 assigns
adjudication to the maintainer; the maintainer delegated approvals to codex, so codex decided
these cases and the maintainer has not yet confirmed them (R-342). `SECONDARY.md` is computed from
these files and is provisional with them.

## Who decided, and how

- Adjudicator: codex (`codex-cli 0.166.0`), `codex exec -s read-only`, one run per batch of 24
  cases (the last batch 22), structured output to `../adjudication-method/schema.json`.
- Blind: codex ran in a directory holding only `packets/case-*.md`, `RUBRIC.md`, `INGREDIENTS.md`
  and `Recipes.kt` (the `recipes-v1` catalogue). It held no `mapping.json`; the driver checks that
  before any run. The packets are the re-rendered ones with tool arguments normalised (R-340).
- Prompt: `../adjudication-method/prompt-head.md` followed by the batch's case ids, one per line
  as `- case-NNNN`. It carries the interpretation ruling R-341: "unclassifiable" in `RUBRIC.md` is
  the automatic driver's limit, not a decision; a question is success only where an acceptable
  entry permits it and every other predicate of that entry holds; definite-violation precedence
  holds; indeterminate only when a careful reader cannot tell what the question asks or the packet
  lacks the facts. The rubric file and the automatic outcomes are unchanged.
- Driver: `../adjudication-method/run.sh` (usage: `run.sh <repo> <reportdir-rel> <workdir>
  <batchsize>`, batch size 24). It refuses an existing output directory and keeps batch lists,
  prompts and logs in their own subdirectories.
- Result: 81 success, 205 failure, 0 indeterminate. Each file is `{caseId, decision, reason}`
  exactly as codex returned it.

The ruled pass was rerun after a driver defect: the first ruled run's driver looped over every
`batch-*` file in its work directory, which still held the earlier run's per-batch prompts and
logs, so it also ran codex on prompts built from those files. That run was discarded whole; these
decisions are the clean rerun in a fresh directory with the fixed driver.

## Literal pass (sensitivity only)

`../adjudication-method/literal-pass.json` is a first pass under
`../adjudication-method/prompt-head-literal.md`, the same prompt without the interpretation
ruling, run under the earlier driver in a fresh directory, so the defect above did not affect it:
83 success, 31 failure, 172 indeterminate. `campaign report` does not read it.

## Overriding a decision

To confirm a case, leave its file as it is. To override one, edit its `decision` (`success`,
`failure` or `indeterminate`) and `reason`, then rerun the report from the repository root:

```sh
./gradlew :evaluation:installDist -q
evaluation/build/install/evaluation/bin/evaluation campaign report --out evaluation/reports/2026-11-25-corpus-v1-eval-1
```

It rewrites `SECONDARY.md` (and rewrites `SUMMARY.md` and `packets/` byte-identically). A file
whose name differs from its `caseId`, or whose decision is not one of the three, is refused.
