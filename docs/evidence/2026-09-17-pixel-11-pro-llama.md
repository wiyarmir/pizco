# Pixel 11 Pro maintainer run — blocked before embedded generation

Date: 2026-09-17. Tested revision: `2cb8803bd2125ca6d454cc138e3ff7ca979cbd64`, clean isolated checkout. Physical Pixel 11 Pro, Android 17 / API 37, arm64-v8a; debug application and instrumented tests. This is partial device evidence, not milestone acceptance or model-quality evidence. R-150 remains provisional pending the iPhone spike.

## Procedure and results

Executed from the repository root:

```sh
ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk examples/android/device.sh 67171FDKX004HJ
```

The first invocation encountered a locked phone: both death cases failed before reaching their intended kill/recovery assertions. After unlocking, the entire script was rerun. USB stay-awake was temporarily enabled and restored to its original disabled value after testing.

- The application installed. The model was pushed, copied into app-private storage and verified on-device: `Qwen3-1.7B-Q4_K_M.gguf`, SHA-256 `b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`.
- All 89 JVM unit tests passed.
- Both process-death cases passed: **am kill and relaunch on Pixel 11 Pro**, at gates A and B. See [death-tests.xml](2026-09-17-pixel-11-pro/death-tests.xml).
- The application instrumentation report contains 29 cases: 19 passed, five Compose UI cases failed with `NoSuchMethodException: android.hardware.input.InputManager.getInstance`, and five assumptions were unmet (the embedded case and four unconfigured HTTP cases). Assumption violations are encoded as failures in this runner's XML; they are skips, never passes. See [consumer-tests.xml](2026-09-17-pixel-11-pro/consumer-tests.xml).
- The embedded case received the correct model path but found no file. After Gradle completed, the script's pull failed with `run-as: unknown package: es.wiyarmir.pizco.example`. The connected-test lifecycle does not preserve the installed app/private model through these invocations; the script's install/push/pull strategy needs correction.

## Direct embedded diagnostic

To separate device-script lifecycle failures from inference, the built app and instrumentation APKs were reinstalled with `adb install -r`, the same GGUF was copied back and its on-device checksum verified again. Then this command ran:

```sh
/Users/wiyarmir/Library/Android/sdk/platform-tools/adb -s 67171FDKX004HJ shell am instrument -w -r -e class es.wiyarmir.pizco.example.instrumented.EmbeddedLiveTest -e pizcoEmbeddedModel /data/user/0/es.wiyarmir.pizco.example/files/models/Qwen3-1.7B-Q4_K_M.gguf es.wiyarmir.pizco.example.test/androidx.test.runner.AndroidJUnitRunner
```

One test ran and failed before generation. [Raw instrumentation output](2026-09-17-pixel-11-pro/embedded-instrumentation.txt) reports:

```text
pl_engine_open returned -5476376651236724528
```

That value is `0xb400007366cab0d0`. JNI returns an engine pointer on success, but `LlamaEngine.open` checks `handle > 0`; valid tagged pointers can be negative as signed Java/Kotlin longs. `LlamaAdapter` also rejects generation handles with `handle <= 0`. Both boundaries need an error/status representation that preserves the complete pointer and does not use its sign to distinguish failure. Do not strip pointer tags. Android's [tagged-pointer documentation](https://source.android.com/docs/security/test/tagged-pointers) describes the top-byte tags.

No DeviceAttempt JSON was produced. No generation, cancellation-contract, memory-performance or model-quality result is claimed. The Android maintainer acceptance remains open until the native binding, script lifecycle and UI-test compatibility issues are corrected and the full run is repeated.
