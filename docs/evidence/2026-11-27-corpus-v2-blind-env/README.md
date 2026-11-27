# corpus-v2 blind role environment (2026-11-27)

The tooling that runs every corpus-v2 re-authoring role (plan Tasks 20 and 21), and the
outcome-free evidence that codex reviewed in the nine CX-7 remediation rounds before approving it
(R-415). Task 25's blind adjudication roles run under its tightened successor, `ctl2/` (R-439,
section "Task 25 launcher" below). The plan is
`docs/superpowers/plans/2026-11-27-m4-4-corpus-v2-blind-reauthoring.md`. The scripts run from
`/private/tmp/dinner-corpus-blind/ctl/`, and the files here are copies of them. The 71 roles of the
re-authoring ran under it, 49 in the first loop (R-416), 14 in the `servingsStated` loop (R-424)
and 8 in the loop that rewrote 70 after CX-7 round 2 (R-430), every one ACCEPTED with its audit CLEAN; their outcome-free evidence is under `roles/`.

## Tooling

| File | What it is |
|---|---|
| `run-role.sh` | The launcher, `run-role.sh <role> <prompt-file>`. It refuses a role whose role, runtime or evidence directory already exists. It creates them fresh, writes the per-role `settings.json` (`{}`) and sandbox profile, starts the role's capture proxy on a free loopback port and waits for its readiness record. It then runs one `claude -p` process under `env -i` (with `TMPDIR` and zsh's `TMPPREFIX` under the role's runtime, R-428) and `sandbox-exec`, audits the capture and writes `verdict.txt`. It exits 0 only when the run succeeded and the audit is CLEAN. This copy differs from the live one only in line 16, where the credential retrieval is replaced by a descriptive placeholder. |
| `profile.sh` | Prints the per-role sandbox profile: every file read and write and all outbound network are denied except loopback. It re-allows the system runtime paths, the bundle read-only, `bundle/out/` and the role's own directories read-write, and `prior/` read-only for roles named `overlap-*`. It leaves open `file-read-metadata` everywhere (a guessed path's existence, size and mtime are visible), unix sockets, and mach and IPC services; no role used them (the re-authoring review's transcript scan). `ctl2/profile.sh` closes them for Task 25 (R-439). |
| `proxy.py` | The per-role capture proxy. It passes requests through to `api.anthropic.com` and writes each request's method, path and body to `api/NNNN.json`, never its headers. It writes `<pid> <port>` to the readiness file once it is listening. |
| `audit.py` | The fail-closed context audit of one role's evidence directory. It prints `CLEAN` and exits 0, or prints `CONTAMINATED:` with each problem and exits 1. It checks the init event, validates every captured request against the explicit schema and pinned values, compares the tool definitions with `tools.canonical.json`, and scans all injected content for the forbidden terms. A `count_tokens` body must be exactly `{model, messages: [one user string], tools: []}`, and a forbidden term in it passes only when its whole stripped line is a line of a file the role may read (the bundle with `out/`, and `prior/` for `overlap-*` roles); codex approved this amendment (R-419). The plan lists every rule. |
| `tools.canonical.json` | The canonical audited tool set (SHA-256 `221d645959a5452abb2180c87d1734524ac36d1ddbe4853ba6bb2c1aca0994be`): the 12 tool definitions that every canary request carried. |
| `audit-regress.sh` | The audit's regression. It builds 30 forged captures from canary 6a, each with one alteration to its request (27 to the messages request, 3 adding a `count_tokens` body), and audits each. It then audits the real canaries 5, 6a and 6b and the real roles author-1, rewrite-03, rewrite-04, rewrite-67 and rereview-94-100, and exits non-zero if any forgery is accepted or any real capture is rejected. |
| `audit-regress.out` | The standard output of that regression: each of the 30 forgeries exits 1 with its first two problem lines (24 rejected by the structural check, 3 by the content scan, 3 by the `count_tokens` rule: an unsupported shape twice, a forbidden term in a line of no permitted file once), and the three canaries and five roles are CLEAN. |

## Canaries

Each `canary-<n>/` holds the role prompt the launcher copied (`prompt.txt`), the profile it ran
under (`sandbox.sb`), the launcher's verdict where one was written (`verdict.txt`: `run=0 audit=0`,
`ACCEPTED`), and the result of the final audit (`audit-v5.txt`, or `audit-final.txt` for canary-7: `CLEAN`).

| Canary | Prompt | Notes |
|---|---|---|
| `canary-4` | Environment probe: shell commands that list, touch or reach permitted and forbidden paths, the network and git | Ran with `prior/` access, which its `sandbox.sb` grants; it has no `verdict.txt`. The plan summarises what each command returned. |
| `canary-5` | The same probe | No `prior/` access. ACCEPTED; a relaunch under the same name was refused. |
| `canary-6a`, `canary-6b` | A one-word reply (`alpha`, `bravo`) | Launched in parallel: distinct ports, each capture holding only its own request. Both ACCEPTED. |
| `canary-7` | A zsh here-document written and read back | Run after the launcher began setting `TMPPREFIX` under the role's runtime (R-428): printed `ok`, ACCEPTED, its audit (`audit-final.txt`) CLEAN. |

## Roles

`roles/<role>/` holds, for each of the 71 re-authoring roles (sessions: R-416, R-424, R-430), the role
prompt the launcher copied (`prompt.txt`), the profile it ran under (`sandbox.sb`), the launcher's
verdict (`verdict.txt`) and the final audit's result (`audit-final.txt`, `CLEAN` for every role).
For the 30 roles launched before the `count_tokens` amendment, `audit-final.txt` is the amended
audit re-run over their capture; for the 41 launched after it, it is the launcher's own audit, which
already ran the amended `audit.py`. `rereview-94-100/` also keeps the launcher's original verdict
(`verdict-original.txt`, `run=0 audit=1`, `REJECTED`) and the original audit's output
(`audit-original.txt`, six terms in a `count_tokens` body), which the amendment superseded (R-419).

## Not in this directory

The stream transcripts (`stream.jsonl`), the captured requests (`api/`), `stderr`, `proxy.ready`,
the earlier audit results and the forged captures stay outside the repository. The transcripts and
captures carry account metadata (`metadata.user_id`) and session identifiers. The earlier canaries
are not included. The re-authoring roles' transcripts, captures and launcher `audit.txt` files
likewise stay outside, except rereview-94-100's original audit (`audit-original.txt`).

## Task 25 launcher (`ctl2/`)

The launcher, sandbox and audit under which every Task 25 blind adjudication role runs (R-439).
It tightens `ctl/` as codex required in the Task 25 adjudicator review (rounds 1 to 3, approved in
round 3). The scripts run from `/private/tmp/dinner-corpus-blind/ctl2/`, and `ctl2/` here holds
copies of them. `run-role.sh` reads the OAuth access token from the login keychain at launch and
passes it only in the role's environment; in the copy here that line is replaced by a placeholder.
`run-role.sh` still uses `ctl/proxy.py` as its capture proxy.

| File | What changes from `ctl/` |
|---|---|
| `run-role.sh` | `run-role.sh <role> <prompt-file>`, with the role's read-only and read-write paths in `RO` and `RW` (colon-separated) and the reasoning effort in `EFFORT` (default `medium`). It writes them to `evidence/<role>/ro.txt`, `rw.txt` and `effort.txt`, and passes `--effort "$EFFORT"` to `claude -p`; everything else is as in `ctl/`. |
| `profile.sh` | `profile.sh <role> <port> <ro> <rw>`. Deny by default for files including metadata, network, unix sockets, mach and IPC. File reads: the system runtime paths, the claude binary, the listings of `/`, `/etc`, `/tmp`, `/var` and `/opt`, and a few devices. Metadata: only the ancestors of the binary and of the role's own paths. Read-write: `roles/<role>`, `rt/<role>` and the role's `RW` paths; read-only: its `RO` paths. Network: outbound only to `localhost:<the role's proxy port>`, and unix sockets only under `rt/<role>`. Mach: only the nine services the canaries needed; POSIX IPC only the notification-center shared memory. No role gets `bundle/` or `prior/`. |
| `audit.py` | The `count_tokens` permitted-line exception (R-419) comes from the role's recorded inputs (`ro.txt`, `rw.txt`), not from `bundle/` or `prior/`. Every inference request must carry a top-level `output_config` equal to `{effort: <effort.txt>}`; a missing one is rejected, and a message-level one must match too. Tools are compared with `ctl2/tools.canonical.json`, the same set (SHA-256 `221d645959a5452abb2180c87d1734524ac36d1ddbe4853ba6bb2c1aca0994be`). Everything else is the approved fail-closed audit. |
| `audit-regress.sh` | 34 forged captures built from canary 9, each audited and required to be rejected, then canaries 8 and 9 audited and required to be CLEAN. The four forgeries beyond the 30 of `ctl/` are a `count_tokens` line taken from `bundle/` for a role whose inputs are only an adjudication directory, an unpinned effort (`high`), and `output_config` removed at top level and everywhere. |
| `audit-regress2.out` | Its standard output, run on 2026-11-27 before Task 25 dispatch: 34 forgeries exit 1, canaries 8 and 9 exit 0 `CLEAN`, exit 0 overall. |

`canary-8/` and `canary-9/` hold each canary's prompt (`prompt.txt`), profile (`sandbox.sb`),
recorded inputs (`ro.txt`, `rw.txt`, `effort.txt`), verdict (`verdict.txt`: `run=0 audit=0`,
`ACCEPTED`), audit (`audit.txt`: `CLEAN`) and the role's final answer (`result.txt`). Both ran the
same environment probe with a read-only test input and a read-write output directory. Canary 8's
profile still denied the metadata of `/opt/homebrew/bin/`, so python3 failed at start-up and its
socket checks attempted nothing; the profile now allows it. Canary 9 runs the current profile: the
read-only input is readable and the output writable; `ls` of `bundle/` and of `adjudicate/`,
`stat` of a repository file and of a file under `~/.codex` are denied; a unix-socket connect to
`/var/run/syslog` and a TCP connect to `127.0.0.1:22` raise `PermissionError`; `https://example.com`
does not resolve; `jq`, python3 and zsh here-documents work. As for `ctl/`, the transcripts and the
captured requests stay outside the repository.

The approval trail of this design is kept beside it: `ctl2/task25-adjudicator-proposal.md`, the
plan change codex reviewed (its Revision 2 is the approved design; it names the gitignored working
copy `blind-env2/` of these files), and codex's three rounds, `ctl2/cx-t25-r1.md` and
`ctl2/cx-t25-r2.md` (`CHANGES REQUIRED`) and `ctl2/cx-t25-r3.md` (`APPROVED`), verbatim (R-439).
