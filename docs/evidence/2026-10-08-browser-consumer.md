# Browser consumer — `examples/browser/build.sh` evidence run

Label: **Kotlin/JS browser consumer; Karma / headless Chrome 155.0.8059.40 for the unit suites,
Playwright / bundled Chromium 156.0.8078.4 for the lifecycle and HTTP scenarios.** Operator: agent
run on the maintainer's macOS host (the CI runner), pending maintainer acceptance (R-213).
Revision `f1e390a027803fe6917a3eb70e560a4ef5db3a5d`, working tree clean (`git status --porcelain`
empty, R-307). Design: [ADR 0012](../decisions/0012-browser-consumer-and-indexeddb-persistence.md).

```sh
examples/browser/build.sh
```

Exit 0. The script ran, in order:

1. The build-gate self-test (`tests/build-gate-test.sh`): all five cases behaved (all expected
   passes; a skipped, a missing, a flaky and a failed scenario are each refused).
2. yarn 1.22.22, the Gradle-provisioned copy under `~/.gradle/yarn` (R-303).
3. A fresh evidence repository (`mktemp -d`), into which the library build published every
   publication.
4. In `examples/browser`, against that repository alone: `verifyPizcoResolution`, `jsBrowserTest`,
   `compileProductionExecutableKotlinJs`, `jsBrowserProductionWebpack` and `jsBrowserDistribution`,
   each shown as executed in Gradle's output (none `UP-TO-DATE`, R-275). `BUILD SUCCESSFUL in 1m 3s`.
5. `yarn install --frozen-lockfile`, `yarn playwright install chromium`, then
   `yarn playwright test --project deterministic`, and the report check.

## Resolution

`build/pizco-resolution.txt`, expected version `0.1.0`: **four modules × four classpaths
(`jsCompileClasspath`, `jsRuntimeClasspath`, `jsTestCompileClasspath`, `jsTestRuntimeClasspath`),
16 lines, all SHA-256 matched** against the evidence repository's files, no project substitution.
One line as printed:

```
jsCompileClasspath -> es.wiyarmir.pizco:pizco-core-js:0.1.0 -> b13cfd87cd44d94d9e3dfec6a2745248596187275377eeddd96b7b1d8aeb4d2f -> /var/folders/pw/s5y6mzsx49x84g1s3pbn3p380000gn/T/tmp.N6ohEc11ek/es/wiyarmir/pizco/pizco-core-js/0.1.0/pizco-core-js-0.1.0.klib
```

| Module | Artifact | SHA-256 |
|---|---|---|
| `pizco-core-js` | `pizco-core-js-0.1.0.klib` | `b13cfd87cd44d94d9e3dfec6a2745248596187275377eeddd96b7b1d8aeb4d2f` |
| `pizco-model-http-js` | `pizco-model-http-js-0.1.0.klib` | `16c7911ee0d51ddb04e2f688f2e9ec813433ce8e8429c498fb2239d3a6fb7518` |
| `pizco-testing-js` | `pizco-testing-js-0.1.0.klib` | `75888daa15143c397d9e0b03098ac3b72188441d715cb657c57cbbae9de7ab95` |
| `shared-domain-js` | `shared-domain-js-0.1.0.klib` | `fc35261a86e484475ab9791755945e38df5213178b09613db708dde57aa9177c` |

## Consumer unit suite — Karma / headless Chrome 155.0.8059.40

`unit (Karma): executed 43, skipped 0, failures 0` (floor 43, R-306). `jsBrowserTest` duration
9.609 s, from Gradle's `--profile` report (R-308). The suite covers the IndexedDB bridge, the
session store, the plan repository (including the replay contract), the session owner and the
adapters.

## Lifecycle and HTTP scenarios — Playwright 1.64.0 / bundled Chromium 156.0.8078.4

`9 passed (24.0s)`, one worker, no retries; every scenario's report status `expected`.

| Scenario | Time |
|---|---:|
| CORS allowed: preflight then POST, run completes | 1.8 s |
| CORS denied: preflight rejected, zero POSTs, run fails as model_error | 1.3 s |
| streaming: the first delta is visible before the server releases the rest | 1.5 s |
| two-tab session CAS: one success, one conflict, winner stored | 2.6 s |
| two-tab repository replay: same key commits once | 2.8 s |
| reload recovery: committed-but-unpersisted write is recovered from the ledger once | 2.8 s |
| reload persistence: completed run survives reload | 2.0 s |
| cancellation after the first delta: no ledger entry, slot released | 2.2 s |
| session recreation: the new session starts from the persisted revision | 1.8 s |

**Reload recovery** and **reload persistence** are distinct claims: the first is a WRITE committed
to the domain but not checkpointed, recovered from the ledger once after `page.reload()`; the
second is a completed run whose state survives `page.reload()`.

## Library suites — Karma / headless Chrome

Not part of this `build.sh` run. Each `jsBrowserTest` task was run alone with `--rerun` during
Task 2 of the build (commit `01773cf`), in Chrome Headless 155; wall time includes Gradle start:

| Module | Tests | Failed | Wall time |
|---|---:|---:|---:|
| `pizco-core` | 99 | 0 | 7 s |
| `pizco-testing` | 188 | 0 | 34 s |
| `pizco-model-http` | 95 | 0 | 20 s |
| `examples/shared-domain` | 60 | 0 | 17 s |

## Not claimed

- Tab or process termination (the browser killing the tab, the OS killing the browser).
- IndexedDB eviction under storage pressure, and power-loss durability.
- A live model run: not requested in this record; `live.sh` has not been run against a model.
- Plain JavaScript or TypeScript consumption of Pizco; the consumer is Kotlin/JS.
