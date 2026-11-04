# Kotlin/JS browser consumer

A small Kotlin/JS application that consumes the published JS artifacts of `pizco-core`,
`pizco-model-http`, `pizco-testing` and `shared-domain`, persists sessions and domain state in
IndexedDB, and is exercised in Karma headless Chrome (unit tests) and Playwright's bundled
Chromium (lifecycle and HTTP scenarios). The design is
[ADR 0012](../../docs/decisions/0012-browser-consumer-and-indexeddb-persistence.md).

Requirements: Google Chrome installed at `/Applications/Google Chrome.app` (Karma), node on
`PATH`, and yarn. When yarn is not on `PATH`, the scripts use the copy the Kotlin/JS Gradle plugin
provisions under `~/.gradle/yarn` (the highest version present); running any Gradle JS task once
provisions it.

## Evidence run

From the repository root:

```sh
examples/browser/build.sh
```

It runs the build-gate self-test, publishes the four modules into a fresh evidence repository,
then, against that repository alone, runs `verifyPizcoResolution`, the unit tests in headless
Chrome and the production bundle (all forced to execute), installs the e2e package and Playwright's
Chromium, runs the eleven deterministic Playwright scenarios, and prints the evidence record. It
fails if any scenario is missing, skipped, flaky or failed, or if fewer than 47 unit cases ran.

The gate self-test alone, which builds nothing:

```sh
examples/browser/tests/build-gate-test.sh
```

## Live run (opt-in)

`live.sh` builds the consumer exactly as `build.sh` does, then runs the Playwright `live` project
against an OpenAI-compatible server you started yourself; its CORS must allow
`http://localhost:4173`. It reads:

| Variable | Required | Meaning |
|---|---|---|
| `PIZCO_LIVE` | yes, exactly `1` | opts in |
| `PIZCO_LIVE_BASE_URL` | yes | the server's base URL; there is no default |
| `PIZCO_LIVE_MODEL` | yes | the model name |
| `PIZCO_LIVE_API_KEY` | no | the API key |

A missing required variable exits 2 with a message, for example:

```sh
env -u PIZCO_LIVE examples/browser/live.sh
```

The key is typed into the page's password field by the Playwright spec at runtime. It is never a
Gradle or build property, never in a URL, and only the `yarn playwright test` command sees it;
the script fails and deletes the Playwright output if the key appears in it. A run whose live
scenarios skipped fails. No live model run has been recorded yet.

## Development loop

Without `-PpizcoRepo` the build includes the library build (`includeBuild("../..")`), so edits to
the library are picked up directly. From `examples/browser`:

```sh
./gradlew jsBrowserTest
./gradlew jsBrowserDistribution
./gradlew ktfmtCheck
```

`verifyPizcoResolution` fails in this mode by design: it only passes against an evidence
repository. The distribution lands in `build/dist/js/productionExecutable`.
