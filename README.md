# Pizca

Pizca is a small, embeddable Kotlin Multiplatform library for adding AI capabilities to existing applications through a controlled set of domain actions. Android and iOS are the first delivery targets. The same orchestration, tool definitions, and execution policies must also work on JVM backends and the web.

## Modules

- `pizca-core` — the core runtime and public API.
- `pizca-testing` — testing utilities built on top of `pizca-core`.

## Building

```
./gradlew check
```

## Target support

| Target | pizca-core | pizca-testing |
| --- | --- | --- |
| JVM | ✅ | ✅ |
| Android | ✅ | ✅ |
| iOS | ✅ | ✅ |
| JS (Node) | ✅ | ✅ |
| Wasm | deferred | deferred |

## CI

CI runs on `macos-latest` and verifies every target:

- `./gradlew jvmTest`
- `./gradlew testAndroidHostTest`
- `./gradlew iosSimulatorArm64Test`
- `./gradlew jsNodeTest`

## License

Apache-2.0. See [LICENSE](LICENSE).
