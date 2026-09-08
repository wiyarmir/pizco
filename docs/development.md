# Development

The repository contains `pizco-core` and `pizco-testing`. Kotlin and dependency versions are
pinned in [the version catalogue](../gradle/libs.versions.toml).

## Testing

The test strategy (layers, required sequence-coverage rows, and CI scope) lives in
[`docs/testing-strategy.md`](testing-strategy.md). `pizco-testing` implements Layer 1
(deterministic runtime scenarios) with a scripted adapter, fake tools/stores/sinks, and a set of
barrier fixtures (`pizco-testing/.../testing/Barriers.kt`) — a single-use suspension point plus
tool, store, and sink wrappers that each pause at one of the strategy's six named ordering points
(a `Barrier`'s `arrive()` completes then suspends until `release()`) so a test can sequence a race
deterministically without sleeps. Barriers control *ordering* only; virtual-time advancement (for
deadline/timeout scenarios) comes from an injected `TestTimeSource`, frozen or advanced explicitly
by the test, not from the barriers themselves.

See `SequenceTest.kt` and `BudgetAndCancellationTest.kt` for examples of driving cancellation,
faults, and deadline timing through these fixtures under `runTest` virtual time.

## CI

CI runs on a `self-hosted` macOS runner and verifies every target with these exact Gradle tasks:

- `./gradlew ktfmtCheck`
- `./gradlew jvmTest`
- `./gradlew testAndroidHostTest`
- `./gradlew iosArm64MainKlibrary iosSimulatorArm64Test`
- `./gradlew jsNodeTest`

## Building

```
./gradlew check
```

Code style is enforced with [ktfmt](https://github.com/facebook/ktfmt) (Google style, 2-space
indent). Run `./gradlew ktfmtFormat` to reformat, or `./gradlew ktfmtCheck` to verify formatting
without changing files (this runs in CI).

