# Task 25 adjudicator proposal (plan change for codex's approval)

## Problem
Plan Task 25 Step 1 pins the eval-2 blind adjudicator and the blind confirmation pass to `codex exec` (codex-cli, gpt-6-astra, medium), run in a blind directory holding only the packets, corpus-v2's RUBRIC.md and INGREDIENTS.md, and Recipes.kt. Since then:
- R-415 (approved at remediation round 9, restated in R-431's approval) requires Task 25's blind roles to run under the same isolation as the re-authoring: the launcher, the deny-by-default sandbox, request capture and the fail-closed audit, "not `codex exec -C` alone".
- The local codex installation's state directory (`~/.codex`) holds `memories/`, `memories_1.sqlite`, `history.jsonl`, `sessions/` and `goals_1.sqlite` from the experiment sessions, including every CX review that discussed the arms and the A0 outcome. A `codex exec` with the default CODEX_HOME may load memories, which is the same kind of channel as the gitStatus exposure (R-412).
- Putting codex under R-415 would need a fresh CODEX_HOME with copied ChatGPT tokens and the base URL rerouted (`chatgpt_base_url`) to a capturing proxy forwarding to chatgpt.com. It would also need a new fail-closed validator for codex's Responses-API traffic, and codex's own seatbelt sandbox nested inside sandbox-exec, which would need `--dangerously-bypass-approvals-and-sandbox`. That is new machinery the approval process has not reviewed.

## Proposal
Run the eval-2 adjudicator and the blind confirmation pass as one-shot `claude -p` roles under the already-approved R-415 launcher (`run-role.sh`), with the per-role deny-by-default profile, request capture and the amended fail-closed audit (R-415, R-416 amendment). Every role used must be ACCEPTED and CLEAN.
- **Inputs:** the blind directory is built exactly as plan Step 1 says: the packets, corpus-v2 RUBRIC.md and INGREDIENTS.md, and Recipes.kt, never mapping.json. It sits under the blind root as `adjudicate/blind/` (read-only to roles) with `adjudicate/out/` (writable). A fresh profile variant allows only those two paths, not `bundle/` or `prior/`.
- **Prompts:**
  - The adjudicator gets eval-1's `prompt-head.md` adapted to corpus-v2 (paths), with the case list appended.
  - The confirmation pass gets eval-1's `confirmation/prompt-head.md` adapted the same way, and forms its own judgement from the packet first.
  - Structured output: the role writes one JSON file per batch to `adjudicate/out/`. The driver validates every file against the committed `schema.json` (`jq`/python), and a batch that fails validation is rejected and re-run fresh.
- **Pins:** written to `pins.txt` and to every decision: `adjudicator: "claude-code 2.1.332 claude-opus-5-5"` (the CLI version plus the model the init event and the captured requests report), and the same for `confirmedBy`. The confirmation pass is a separate fresh role per batch that never sees the adjudicator's batch output until after its own judgement, as plan Step 4 says.
- **Drivers:** `run.sh` (adjudication) and `confirmation/run.sh` wrap `run-role.sh`. They keep every §9 fix from plan Step 1:
  - refuse an existing work directory;
  - write the batch list once to `batches.txt` and iterate only over it;
  - no glob;
  - record the pins.

  They are committed with the decisions, and the identical-packet consistency check is unchanged.
- **What changes from plan Step 1:** the adjudicating model and CLI (codex gpt-6-astra medium becomes Claude Code opus), and the transport (sandboxed roles instead of `codex exec`). Comparability with eval-1's codex adjudication is lost and will be stated in the record. R-344's caveat (a confirmer of the same model and configuration) still applies.
- **What does not change:** the blind inputs, the rubric, the schema, the consistency check, the decision files, the SECONDARY.md semantics (R-344), CX-10 as the controller's checkpoint with codex in the maintainer's stead, and the primary automatic outcomes and gate.

## Alternative considered
Keep codex, with a fresh CODEX_HOME holding only copied auth tokens and a minimal config.toml (no memories, `--ephemeral`), run under sandbox-exec with a deny-by-default profile, network to chatgpt.com only, and its Responses traffic captured through a proxy and audited by a new validator. This would keep eval-1 comparability, but it needs new unreviewed machinery and copying ChatGPT credentials into the blind root.

---

# Revision 2 (after codex round 1: approved in principle; findings 2–5 blocking)

## 2. Tightened sandbox (built and canary-tested: `ctl2/`, copies in `blind-env2/`)
`ctl2/profile.sh <role> <port> <read-only paths> <read-write paths>` generates the role's profile. It starts from `(deny default)` and allows only the following.
- **Files, including metadata.** Reads: the system runtime paths (`/System`, `/usr`, `/bin`, `/sbin`, `/Library/Apple`, the dyld cache, timezone, `/private/etc`, `/opt/homebrew`), the claude binary, the listings of `/`, `/etc`, `/tmp`, `/var` and `/opt` (needed to start), and a few devices. Metadata: only the ancestors of the binary and of the role's own paths. Read-write: the role's `roles/<role>` and `rt/<role>`, plus the role's read-write paths. Read-only: the role's read-only paths. Everything else is denied, metadata included.
- **Network.** Outbound only to `localhost:<the role's own proxy port>`, and unix sockets only under the role's `rt/<role>`. No DNS, no other loopback port, no other socket.
- **Mach.** Only opendirectoryd.libinfo, notification_center, logd, diagnosticd, system.logger, launchservicesd, coreservicesd, trustd.agent and SecurityServer, the runtime necessities found by canary. POSIX IPC only the notification-center shared memory.

Canary 9 (ACCEPTED, CLEAN) showed:
- the read-only input readable, and the read-write output writable;
- `ls` of the blind root, `bundle/` and `adjudicate/` → Operation not permitted;
- `stat` on a repository file and on `~/.codex/auth.json` → Operation not permitted (metadata closed);
- a unix-socket connect to `/var/run/syslog` and a TCP connect to `127.0.0.1:22` → PermissionError;
- `https://example.com` → cannot resolve host;
- jq, python3 and zsh here-documents → work.

## 3. Staged blind confirmation
For each batch of cases (the batch list is written once to `batches.txt` and iterated only from there):
- **Stage A, adjudication:** role `adj-<batch>`, read-only `adjudicate/blind/`, read-write `adjudicate/out/adj-<batch>/`. It writes `decisions.json`.
- **Stage B, confirmation:** role `conf-<batch>`, read-only `adjudicate/blind/` only. It cannot read any Stage A output: the paths are not in its profile, and the canary shows sibling directories are unreadable. It writes its own independent `judgements.json` in the same schema to `adjudicate/out/conf-<batch>/`. Stage B is launched only after Stage A of that batch has been accepted and validated. It records its judgement before any comparison.
- **Stage C, comparison:** the driver compares the two mechanically. Where they agree, the decision is confirmed (`confirmedBy` = the Stage B pin).
- **Stage D, disagreement:** each case that disagrees goes, once, to a fresh role `res-<case>`. It gets read-only access to `adjudicate/blind/` plus a staged file holding only that case's two judgements, and records the final decision as a resolved disagreement (R-343).
- **Rejection rules:** a REJECTED or invalid role output is removed, and the role is re-run fresh. A Stage B or D role that ran after a rejected Stage A output of its batch existed is also re-run, and every discard is recorded.

## 4. The audit follows each role's actual inputs
`ctl2/audit.py` takes the permitted-line exception for `count_tokens` bodies (R-419) from the role's recorded inputs (`evidence/<role>/ro.txt` and `rw.txt`, written by the launcher), not from `bundle/` or `prior/`. Everything else is the approved fail-closed audit. Before dispatch, the regression suite (`audit-regress.sh` run against `ctl2/audit.py`) must show that:
- every forged capture is rejected, plus a `count_tokens` body whose lines come from `bundle/` for a role whose inputs are only `adjudicate/blind/`;
- the canaries are CLEAN.

## 5. Reproducibility and output gates
- **Pins:** the CLI version (2.1.332), `--model opus`, which the init event reports as claude-opus-5-5, and `--effort medium`, passed explicitly and recorded in `evidence/<role>/effort.txt`. The audit requires every inference request to carry a top-level `output_config` equal to `{effort: <the pinned value>}` (missing is rejected; a message-level `output_config`, when present, must also equal it; fixtures effort-missing-top-level, effort-missing-everywhere, effort-not-pinned), and the pins are written to `pins.txt` and to every decision (`adjudicator`, `confirmedBy`).
- **Validation:** each output file must parse as JSON and match the committed schema. On top of the schema, the driver checks:
  - the set of case ids equals the batch's case list exactly, with no missing, extra or duplicate ids;
  - every verdict value is allowed;
  - Stage B's file covers the same cases;
  - Stage D answers exactly its one case.

  Only accepted, audited and validated outputs become `adjudication/<caseId>.json`.
- The consistency check (`identical-packets.py`) is unchanged.
