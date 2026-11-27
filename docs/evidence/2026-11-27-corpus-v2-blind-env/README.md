# corpus-v2 blind role environment (2026-11-27)

The tooling that runs every corpus-v2 re-authoring role (plan Tasks 20 and 21) and every Task 25
blind adjudicator, and the outcome-free evidence that codex reviewed in the nine CX-7 remediation
rounds before approving it (R-415). The plan is
`docs/superpowers/plans/2026-11-27-m4-4-corpus-v2-blind-reauthoring.md`. The scripts run from
`/private/tmp/dinner-corpus-blind/ctl/`, and the files here are copies of them. Agent run pending
acceptance.

## Tooling

| File | What it is |
|---|---|
| `run-role.sh` | The launcher, `run-role.sh <role> <prompt-file>`. It refuses a role whose role, runtime or evidence directory already exists. It creates them fresh, writes the per-role `settings.json` (`{}`) and sandbox profile, starts the role's capture proxy on a free loopback port and waits for its readiness record. It then runs one `claude -p` process under `env -i` and `sandbox-exec`, audits the capture and writes `verdict.txt`. It exits 0 only when the run succeeded and the audit is CLEAN. This copy differs from the live one only in line 16, where the credential retrieval is replaced by a descriptive placeholder. |
| `profile.sh` | Prints the per-role sandbox profile: every file read and write and all outbound network are denied except loopback. It re-allows the system runtime paths, the bundle read-only, `bundle/out/` and the role's own directories read-write, and `prior/` read-only for roles named `overlap-*`. |
| `proxy.py` | The per-role capture proxy. It passes requests through to `api.anthropic.com` and writes each request's method, path and body to `api/NNNN.json`, never its headers. It writes `<pid> <port>` to the readiness file once it is listening. |
| `audit.py` | The fail-closed context audit of one role's evidence directory. It prints `CLEAN` and exits 0, or prints `CONTAMINATED:` with each problem and exits 1. It checks the init event, validates every captured request against the explicit schema and pinned values, compares the tool definitions with `tools.canonical.json`, and scans all injected content for the forbidden terms. The plan lists every rule. |
| `tools.canonical.json` | The canonical audited tool set (SHA-256 `221d645959a5452abb2180c87d1734524ac36d1ddbe4853ba6bb2c1aca0994be`): the 12 tool definitions that every canary request carried. |
| `audit-regress.sh` | The audit's regression. It builds 27 forged captures from canary 6a, each with one alteration to its request, and audits each. It then audits the real canaries 5, 6a and 6b, and exits non-zero if any forgery is accepted or any canary is rejected. |
| `audit-regress.out` | The standard output of that regression: each of the 27 forgeries exits 1 with its first two problem lines (24 rejected by the structural check, 3 by the content scan), and the three canaries are CLEAN. |

## Canaries

Each `canary-<n>/` holds the role prompt the launcher copied (`prompt.txt`), the profile it ran
under (`sandbox.sb`), the launcher's verdict where one was written (`verdict.txt`: `run=0 audit=0`,
`ACCEPTED`), and the result of the final audit (`audit-v5.txt`: `CLEAN`).

| Canary | Prompt | Notes |
|---|---|---|
| `canary-4` | Environment probe: shell commands that list, touch or reach permitted and forbidden paths, the network and git | Ran with `prior/` access, which its `sandbox.sb` grants; it has no `verdict.txt`. The plan summarises what each command returned. |
| `canary-5` | The same probe | No `prior/` access. ACCEPTED; a relaunch under the same name was refused. |
| `canary-6a`, `canary-6b` | A one-word reply (`alpha`, `bravo`) | Launched in parallel: distinct ports, each capture holding only its own request. Both ACCEPTED. |

## Not in this directory

The stream transcripts (`stream.jsonl`), the captured requests (`api/`), `stderr`, `proxy.ready`,
the earlier audit results and the forged captures stay outside the repository. The transcripts and
captures carry account metadata (`metadata.user_id`) and session identifiers. The earlier canaries
are not included.
