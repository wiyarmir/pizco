# Live Ollama image smoke (M5 Task 14)

Label: **transport compatibility, not model quality.** This record shows that an image given to a
`Session` reaches a real OpenAI-compatible server as an `image_url` part and that the server
answers it. It grades nothing about the answer (R-444, P-17).

- Run: 2026-12-04, on the maintainer's macOS host (the self-hosted CI runner, idle per
  `waitidle.sh`), working tree over `46dff1a`. The test, `SMOKE_PNG`, the script and this fixture
  were committed together in the commit that adds this page.
- Server: Ollama, `ollama --version` → `ollama version is 0.32.14`.
- Model: `qwen3.8:27b-mlx`, digest `5642e97495e1a088883805981563dcdc4a040c2f53388b7a41d1f24d3622cf7e`
  (`/api/tags`; format `safetensors`, quantization `nvfp4`).
- Image: `FixtureScripts.SMOKE_PNG`, a generated 64×64 solid red PNG, 186 bytes, SHA-256
  `afbd7916156be53aeb121062884525e956bd0eccbaa3c4ac3dade3b805fbcb87` (R-489). It is not a photo.

## Prerequisite (P-21)

```
curl -fsS http://localhost:11434/api/tags | python3 -c 'import json,sys; print([m["name"] for m in json.load(sys.stdin)["models"]])'
```

The output listed `qwen3.8:27b-mlx`. Nothing was pulled.

## Command

`localhost` is replaced by `127.0.0.1` here, as preflight ruling F-26 requires: the recorded base
URL is the one the registered script uses.

```
SCRATCH=/private/tmp/claude-501/-Volumes-sourcecode-pizca/b201f1f6-7c6a-4175-9018-a5b7d978d08d/scratchpad && zsh docs/evidence/2026-11-25-corpus-reference-preflight/waitidle.sh && PIZCO_HTTP_BASE_URL=http://127.0.0.1:11434/v1 PIZCO_HTTP_MODEL=qwen3.8:27b-mlx PIZCO_HTTP_IMAGE_INPUT=1 PIZCO_HTTP_RECORD_DIR="$SCRATCH/rec" ./gradlew :pizco-model-http:jvmTest --tests '*LiveSmokeTest.imageRoundTripAgainstALiveServer' --rerun
```

## Outcome

- `BUILD SUCCESSFUL`. The JUnit report shows `tests="1" skipped="0" failures="0" errors="0"`.
- `LiveSmokeTest.imageRoundTripAgainstALiveServer` asserted these points:
  - the run ended `Completed` or `AwaitingInput`, not `Failed`;
  - one interaction was recorded, with HTTP status 200 and one `image_url` part;
  - the recorded masked request body equals `maskImageData(RequestEncoder.body(...))` for the
    script's request (F-26).
- The streamed answer was `Red` with `finish_reason` `stop`. This is reported, not asserted.
- The recording `live-20261204-182428.json` is committed as
  `pizco-model-http/fixtures/ollama-image-round-trip.json`. Its wire capture is unchanged; R-490
  lists the three edits made to it. The recorder's original output had SHA-256
  `6e17b51d0c273b45bafeda583ec586f3d56da09fe9258db92fa648290eeeea72`. A structural diff against it
  differs only in `name`, `server.kind` (`other` → `ollama`) and the added
  `interactions[0].expected`. The capture is complete and not truncated. Its `image_url` is
  `data:image/png;sha256=afbd7916…cb87;bytes=186`. `grep -c ';base64,'` on the fixture prints `0`.
- `FixtureScripts.ollamaImageRoundTrip()` is registered in `byName` and expects `STOP`.
  `./gradlew :pizco-model-http:jvmTest --tests '*FixtureReplayTest*'` passes.
  - The fixture replays under all four chunkings.
  - A one-off run with the fixture's expectation flipped to `LENGTH` failed on
    `ollama-image-round-trip.json [Recorded] #0`. This shows the replay suite executes the case.
    The file was then restored byte for byte.
