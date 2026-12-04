# 0014: Publication and image input

- Status: Accepted
- Date: 2026-12-03

## Context

Pizco is a runtime; model choice and model quality belong to the host (R-444). Milestone 5 makes it
adoptable by a real host: pinnable published artifacts, a guide a developer can follow from them,
images in user messages, and measured runtime cost on named devices. The first host, MacroMatch,
asked for published `pizco-core` and `pizco-model-http` on JVM and Android.

[ADR 0009](0009-android-consumer-and-maven-packaging.md) made the modules publishable with
`maven-publish` and proved the Android variants from a local evidence repository;
[ADR 0012](0012-browser-consumer-and-indexeddb-persistence.md) did the same for the JS variants.
Nothing was published to a registry, the `jvm` artifacts had no consumer, and `Pizco.VERSION` was a
hand-maintained constant checked against `pizcoVersion`.

The binding design is `docs/superpowers/specs/2026-12-03-m5-runtime-beta-design.md` (§1 for this
section). Codex decided its open points in the maintainer's stead (R-445…R-447) and approved the
plan `docs/superpowers/plans/2026-12-03-m5-runtime-beta.md` (R-448), whose proposed rulings P-1…P-22
are R-449…R-470; the details taken while building publication are R-473…R-477, and those taken
while building image input R-484…R-495, in [rulings.md](rulings.md).

Before image input, a user message was one string, and nothing in a session could refer to bytes
the host holds. A host with a camera or a photo library had no way to show the model an image.

## Decision

### Publication

#### What is published

Four modules, group `es.wiyarmir.pizco` (`pizcoGroup`), version `pizcoVersion`:

| Module | Targets | Role |
|---|---|---|
| `pizco-core` | `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`, `macosArm64`, `js` | the runtime |
| `pizco-model-http` | `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`, `macosArm64`, `js` | the OpenAI-compatible HTTP adapter |
| `pizco-testing` | `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`, `macosArm64`, `js` | `ScriptedModelAdapter` and test support |
| `shared-domain` | `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`, `js` | **example only**: the dinner-planner reference feature |

Each module publishes a root publication (Gradle module metadata, POM, the common metadata jar, a
sources jar and the Kotlin tooling metadata) and one publication per target: a `.jar` for `jvm`, an
`.aar` for `android`, a `.klib` for `js` and each native target, the native targets with their
`-metadata.jar` (R-474 b). The root module metadata references only variants that are published.
`tools/release/inventory.json` is this table in machine form, and `tools/release/stage-check.py`
checks a staging repository against it: every listed file present, each root `.module` naming
exactly the listed targets, every URL in every `.module` resolving to a published file, every POM
complete, every version directory equal to the release version, and no other module present.

**Never published to GitHub Packages:** `pizco-model-llama` (it carries native code and has no
`pizcoPomDescription`, so it never gets the repository), `pizco-interop-apple` and `evaluation`.
Each module's publish tasks are invoked individually; the root aggregate, which also carries
`pizco-model-llama`, is never used for staging or publication.

`shared-domain` is published so a consumer can run the dinner feature without copying it. Its POM
description and every doc label it an example with no independent API stability promise.

`pizco-model-http` declares `ktor-client-core` as an `api` dependency (R-475 d):
`OpenAiChatAdapter`'s public constructor takes a caller-owned `HttpClient`, so Ktor's client API
is part of Pizco's API. A host adds only the Ktor engine it chooses; Pizco publishes none.

#### Version and POM

`pizcoVersion` in `gradle.properties` is the single source. The root `allprojects` block sets
`group` from `pizcoGroup` and `version` from `pizcoVersion`. `Pizco.VERSION` is generated from
`pizcoVersion` by `:pizco-core:generatePizcoVersion`, a `Sync` registered as a `commonMain` source
directory, and `PizcoVersionGenerationTest` checks the generated value. Archives are reproducible
(no file timestamps, a fixed file order), so a staging run and the registry publication of the same
build carry byte-identical files (P-2).

Every POM carries the artifact id as its name, the module's description (`pizco-core`,
`pizco-model-http` and `pizco-testing` from the README; `shared-domain`'s labels it an example),
the repository URL, the `Apache-2.0` licence and the SCM URL (R-474 c).

#### Registry and immutability

The registry is GitHub Packages at `https://maven.pkg.github.com/wiyarmir/pizco`. GitHub Packages
requires authentication for every Maven download, public packages included, so reading it needs a
GitHub token with `read:packages` (outside CI, a classic personal access token) whatever the
repository's visibility; while the packages are private it also needs read access to the
repository (R-447 B1, R-483). CI reads it with `GITHUB_TOKEN`. A registry anyone can read without a
token, Maven Central, stays deferred.

Publishing authenticates through `credentials(PasswordCredentials::class)` on the `GitHubPackages`
repository, that is the Gradle properties `GitHubPackagesUsername`/`GitHubPackagesPassword`,
resolved only when a publish to that repository runs (R-474 d). Consumers read with
`PIZCO_PACKAGES_USER`/`PIZCO_PACKAGES_TOKEN`, taken as a pair, falling back to the pair
`GITHUB_ACTOR`/`GITHUB_TOKEN` (R-475 b). No credentialed Gradle run reads or writes a configuration
cache entry, because the CI runner is persistent: the Publish step runs with
`--no-configuration-cache` (R-477 c), `examples/jvm` does not enable the cache (R-475 c), and
`examples/android` refuses remote mode when the cache is requested (R-476 a).

**Never overwrite.** Published versions are immutable: nothing deletes, overwrites or re-publishes a
version. Release tags are annotated, pushed once and never moved. Any failed release run consumes
its version, whether or not anything was uploaded, because its tag cannot be moved; the retry is
the next patch with the same scope and a new tag (P-3).

#### The release job

The `release` job in `.github/workflows/ci.yml` runs only for tags `v*` and declares
`needs: build`. A tag push runs `build` on the tagged commit, so a successful `needs: build` in the
same workflow is the tagged-commit build gate; the job never reads the checks API (P-1). It is the
only job with `packages: write`; workflow-level permissions are `contents: read`. Its steps, in
order:

1. **Version assertions.** The tag minus `v` equals `pizcoVersion`, and `PizcoVersionGenerationTest`
   runs with `--rerun`, so a cached result cannot stand in for it (R-477 b).
2. **Stage.** The four modules' publications go to a fresh local staging directory under
   `$RUNNER_TEMP`, created so that a leftover directory fails the step; `stage-check.py` checks it
   against the inventory.
3. **Manifest.** `tools/release/manifest.py` writes the release manifest from the staging
   repository.
4. **Publish.** The same four modules' publications go to GitHub Packages, authenticated only
   through this step's Gradle properties.
5. **Verify registry.** `tools/release/verify-registry.sh` downloads every manifest path from the
   registry and compares size and SHA-256. It follows GitHub Packages' redirect to blob storage,
   retries a 404 only (six attempts, for post-publish visibility) and fails at once on any other
   HTTP failure or any mismatch (R-477 a).
6. **JVM consumer (remote)** and 7. **Android consumer (remote)** run against the just-published
   version and the manifest (below).
8. **Upload manifest**, always, as the workflow artifact `release-manifest-<tag>`.

A release is **complete** only when every step passes. The job's first run is at the `v0.1.x`
checkpoint; its release record under `docs/evidence/` cites that run.

#### The manifest

`release-manifest.json` holds the group, version, tag, commit and, sorted by path, every immutable
publication payload in staging with its SHA-256 and size: module metadata, POMs, binary artifacts,
sources jars and any other published file. It excludes exactly two classes: Maven's mutable,
registry-generated `maven-metadata.xml` (and its sidecars), and the derivative checksum sidecars
`*.md5`, `*.sha1`, `*.sha256`, `*.sha512` (P-2). Each release's manifest is committed in its
release record, `docs/evidence/<date>-release-v<x>/release-manifest.json`, which is how a
developer obtains it (P-6).

#### Consumers

Both remote consumers resolve Pizco from GitHub Packages alone: `exclusiveContent` makes that
repository the only source for `es.wiyarmir.pizco` and that group the only thing asked of it, while
ordinary dependencies keep their usual repositories. No included build, no `mavenLocal()`, no local
evidence repository. Each runs with a fresh, empty Gradle user home and without a Gradle daemon, so
every Pizco file it uses is downloaded during the run and nothing writes into the home after it is
removed. Each then runs `tools/release/verify-provenance.py` over that home: every downloaded Pizco
file — the original `.module`, `.pom`, `.jar`, `.aar` or `.klib`, before any Android transform —
must match the manifest at its exact path and SHA-256, every version must equal the release
version, and every required module must be present (P-4). Gradle caches a file under its module
metadata's `files[].name`, which need not be the repository file name `files[].url` (an Android AAR
is cached as `pizco-core.aar` and published as `pizco-core-android-<version>.aar`), so a cached file
that the same coordinates' `.module` lists by name is checked at that entry's `url`, and only a
cached `.module` whose own bytes match the manifest is read for that mapping (R-479).

- **`examples/jvm`** is a standalone Gradle build: a plain JVM application and tests that run the
  dinner feature from `shared-domain` through `ScriptedModelAdapter` and through replay of a
  committed OpenAI-compatible fixture over `pizco-model-http`. It asserts domain effects: the saved
  plan, the ledger, invocation counts, and one write under a replayed save. `examples/jvm/remote.sh`
  is its registry mode and `examples/jvm/build.sh` its local evidence mode; both share one consumer
  run, `examples/jvm/consume.sh` (R-475 a). The run requires the DinnerDemo output
  `saved plan-1, ledger 1`, at least one passed and no failed test, and provenance for the `jvm`
  and root publications of all four modules.
- **`examples/android/remote`** is an application module in the existing standalone Android build,
  not a flavour of `:app` (P-5). It depends on `pizco-core`, `pizco-model-http` and `shared-domain`,
  with `pizco-testing` on its test classpaths only, and never on `pizco-model-llama`; it uses
  Ktor's OkHttp engine. `examples/android/remote.sh` runs its unit tests and its instrumented tests
  on the api34 managed device, requires both scripted dinner cases to have executed, and checks
  provenance for the `android` and root publications of all four modules (R-476). `:app` keeps its
  embedded configuration.

On every push, `build` already runs the publication path without the registry: the release-tools
self-test, the "Publication check" (staging plus `stage-check.py`), `examples/jvm/build.sh` against
a staging repository served on loopback HTTP (a `file:` repository is used in place and never
reaches the cache the provenance check walks; R-473), and `examples/android/build.sh`, which also
runs `:remote`'s suites and then the same provenance check as `remote.sh` over a `:remote` run with
a fresh Gradle user home against its staging repository served the same way (R-479). CI verifies the registry with `GITHUB_TOKEN` only; authentication with a
personal access token is verified only if a maintainer supplies one, and the release record says
so when it was not (R-447 B1).

#### The executed guide

`docs/getting-started.md`'s "From published artifacts" path is committed only after its exact flow
has run against an immutable release (P-6): the release record commit adds the manifest; a
`workflow_dispatch` run of the `guide` job, with the version and the manifest's repository path as
inputs, runs the guide's commands verbatim on that commit, reading packages with `GITHUB_TOKEN`
(`packages: read`, never write); the guide commit cites that run. The `guide` job passes its inputs
through step environment variables, never by interpolation into the script, and rejects a manifest
path that is absolute or leaves the checkout (R-477 d). The `v0.1.x` tag therefore holds §1.1–1.4
and the guide follows it in the checkpoint's closing commit (R-471); image input starts only after
that commit. The `guide` job's first run is at the `v0.1.x` checkpoint.

#### Deferred

Maven Central; signing; public XCFramework and SwiftPM distribution; guaranteed published
Kotlin/iOS consumption (the native variants are published and inventory-checked, not consumed from
the registry); browser publication acceptance (the browser consumer still reads the JS variants
from a local evidence repository, ADR 0012); publishing `pizco-model-llama`. JVM and Android
publication is not completion of the product brief's whole distribution promise.

### Image input

Spec §2 is the binding design. A user message can hold images. The transcript stores a
reference to each image, and the host keeps the bytes. Core reads the bytes from the host, within
fixed limits, when the message is sent and again each time it builds a model request.

#### Parts

`Message.User(content: List<UserPart>)` holds ordered parts: `UserPart.Text(text)` and
`UserPart.Image(ref)`. The list is never empty. `Message.User(text)` stays: it builds one text
part. `User.text` joins the text parts with `"\n"` and skips images. It is a convenience and is
never serialized. The serialized form is
`{"type":"user","content":[{"type":"text","text":…},{"type":"image","ref":{…}}]}`.

`Session.send(parts)` sits beside `send(text)`, which sends one text part. An empty `parts` list is
a caller error: it throws `IllegalArgumentException` before any check (R-485).

#### References and the bounded reader

`ImageRef(id, mediaType, byteCount, sha256)` is what the transcript stores. `byteCount` is the size
of the compressed file. `sha256` is its lowercase hex SHA-256. The constructor refuses a blank id,
a size that is not positive and a digest that is not 64 lowercase hex characters. Bytes never enter
`SessionState`.

The host gives the session an `ImageSource` (`SessionConfig.imageSource`). Its
`open(id): ImageReader?` returns null when the host no longer has the image. The reader is a pull
interface, and core decides every size (P-11):

- core allocates one buffer of `byteCount + 1` bytes. It does so only after the declared size has
  passed the per-image limit;
- each `read(buffer, offset, maxBytes)` asks for at most 65 536 bytes and never past the buffer.
  The reader returns 1 to `maxBytes` bytes, or -1 at the end. Any other count breaks the
  contract;
- core stops after `byteCount + 1` bytes. An image longer than declared is detected without reading
  the rest of it;
- core calls `close()` exactly once, in `finally` under `NonCancellable`. This also happens after a
  failure or a cancellation. If `close()` throws after a good read, the result is
  `IMAGE_UNAVAILABLE`. If the read had already failed, that failure stands (R-484).

Core then checks the length and the SHA-256. The SHA-256 is an incremental pure-Kotlin
implementation in `pizco-core`, so it needs no new dependency (P-10). On success the bytes are
copied to their exact length (R-487). They travel only in the transient
`ModelRequest.images: Map<ImageRef, ByteArray>`, which is never persisted or logged.

Cancellation is never turned into a failure: it propagates from `open`, `read` and `close`. So do
fatal throwables under Arrow's non-fatal semantics (R-25).

**The host owns retention and deletion.** Core never copies an image into its own storage.
Restoring a transcript does not restore its images. If an image the transcript refers to is gone,
every request whose context holds it fails `IMAGE_UNAVAILABLE` ([History and
retention](#history-and-retention)).

#### Limits

`SessionConfig.imageLimits` is an `ImageLimits`. Its defaults are also its ceilings, so a host can
lower any value and narrow the media types, but never raise them. The constructor refuses anything
above a ceiling.

| Limit | Ceiling |
|---|---|
| media types | `image/jpeg`, `image/png`, `image/webp` (exact, case-sensitive) |
| images per user message | 4 |
| bytes per image | 5 242 880 (5 MiB) |
| images per request | 8 |
| bytes per request | 20 971 520 (20 MiB) |

Sizes are compressed file bytes before base64. Every occurrence of an image counts toward the
per-request limits, even when the same reference appears twice. These limits bound images only.
They do not bound text input or the process's total memory.

#### Capability

`ModelCapabilities.imageInput: ImageInput?` says what an adapter accepts: media types,
`maxImagesPerRequest`, `maxBytesPerImage` and `maxBytesPerRequest`, each non-negative. Null means
the adapter takes no images, and that is the default. Core works with the **effective** limits:

- the media types of core and the adapter, intersected;
- for each per-request and per-image limit, the smaller of core's and the adapter's value;
- the per-message count from core alone.

`OpenAiChatAdapter` reports `OpenAiChatConfig.imageInput`, which defaults to null. The host
declares it, because the protocol cannot tell whether the configured model has vision.
`LlamaAdapter` always reports null.

#### When images are checked

**At `send(parts)`** (P-8, R-485). The check runs before any store access, so it happens before the
session is loaded, created or normalised. In order:

1. `UNSUPPORTED_INPUT` if the adapter takes no image.
2. `UNSUPPORTED_INPUT` if a media type is outside the effective set.
3. `IMAGE_LIMIT_EXCEEDED` if any of these fails:
   - the per-message count;
   - the message's image count against the effective per-request count;
   - each declared size against the per-image limit;
   - the sum of the message's declared sizes, every occurrence counted, against the per-request
     bytes.
4. Each image part is read once, in message order, and its length and digest are checked. The first
   failure wins.

The message alone is a lower bound on any request that carries it. So a message over a per-request
limit could never be sent, and it is refused here, before any read.

A rejection returns `RunResult.Failed` under a fresh run id that is never persisted, with zero
usage. It loads nothing, writes nothing, emits no event and makes no model call, even on a session
that was never opened. The bytes read at send are discarded.

Send-time reads have no wall-deadline bound, because no run exists yet. Only the host's
cancellation of `send` bounds them (R-486). This is a recorded follow-up in the
[roadmap](../roadmap.md#milestone-5-follow-ups-recorded-2026-12-03-from-the-m5-build).

**Before every model request** (P-9, R-486). This means the first request and every repair, in
every turn, so it also covers requests between tool rounds and after a restore. Core resolves the
images of the selected context again, and caches nothing. A context without images skips this
step entirely. Otherwise, in order:

1. `UNSUPPORTED_INPUT` if the adapter takes no image. This covers restored history.
2. Every user message that holds an image passes the send-time checks 1 to 3 again, under the
   current limits.
3. Every occurrence in the context counts against the per-request count, and its declared size
   against the per-request bytes (`IMAGE_LIMIT_EXCEEDED`). Nothing has been read yet.
4. Each distinct reference is read once.

Images outside the selected context are neither read nor required.

The whole resolution runs under the run's remaining wall time, like every other suspending host
boundary. An `ImageSource` that has not answered by the deadline ends the run as
`Exhausted(WALL_DEADLINE)` before that inference, and the reader is still closed. Any other failure
ends the run as `RunResult.Failed` before that inference, and the transcript stays as it is.

An image failure never bypasses a recovery obligation. Consider a WRITE left uncertain by a run that
is now `RecoveryRequired`: `recover()` records its resolution first, and only then can the next
request build fail.

#### Failure codes

Four run-level `FailureCodes` (P-9):

- `UNSUPPORTED_INPUT` (`unsupported_input`): the adapter takes no images, or a media type is
  outside the effective set.
- `IMAGE_LIMIT_EXCEEDED` (`image_limit_exceeded`): a declared size or count is beyond an effective
  limit, which is checked before any read. Observed bytes beyond the per-image limit give the same
  code.
- `IMAGE_DIGEST_MISMATCH` (`image_digest_mismatch`): the length or the SHA-256 differs from the
  reference, within the limit.
- `IMAGE_UNAVAILABLE` (`image_unavailable`): any of these:
  - no source is configured;
  - the source no longer has the image;
  - `open`, `read` or `close` fails with a non-cancellation throwable;
  - the reader breaks its contract.

#### Wire encoding

`RequestEncoder` keeps a text-only user message as string `content`, so every text-only body is
unchanged on the wire. A user message with an image becomes an array of OpenAI content parts, in
part order: `{"type":"text","text":…}` and
`{"type":"image_url","image_url":{"url":"data:<mediaType>;base64,<…>"}}`. The base64 is standard,
from `kotlin.io.encoding.Base64`, and each occurrence is encoded where it appears.

Recordings must not commit image bytes. `maskImageData` rewrites every `image_url` object's `data:`
URL to `data:<mediaType>;sha256=<hex>;bytes=<n>`, wherever it sits in the body, and copies every
other value unchanged. It refuses a `data:` URL that is not base64 (R-488). The recorder and
`FixtureAuthoringTest` mask before writing. Replay masks the outgoing request the same way, so the
recorded and replayed bodies compare equal exactly when their images are equal.

One live smoke against Ollama `qwen3.8:27b-mlx` showed that an image reaches a real
OpenAI-compatible server as an `image_url` part and is answered. This is transport compatibility
only, not model quality; see the
[record](../evidence/2026-12-04-ollama-image-smoke.md) (P-17, R-489, R-490). Its masked recording
replays in `FixtureReplayTest`.

#### Session format 2

`SESSION_FORMAT_VERSION` is 2. Every write carries `"formatVersion":2` explicitly, so a build that
reads only format 1 refuses it as `IncompatibleFormat`. A record with no `formatVersion` is format
1, **permanently**: that meaning never changes in a later format.

`SessionStateCodec` is the one decoder and encoder for stored sessions. `InMemorySessionStore`, the
Apple facade's store, the Android example's `FileSessionStore` and the browser's
`IndexedDbSessionStore` all decode through it. It reads each format as follows:

- **Format 1** is migrated structurally (P-7). Each `{"type":"user","text":t}` becomes
  `{"type":"user","content":[{"type":"text","text":t}]}`, with `t` carried over byte for byte and
  every other value untouched. The result then decodes as format 2.
- **Format 2** decodes as is.
- **Any other version** raises `StoreFailure.IncompatibleFormat`. A record that cannot be read at
  all raises `StoreFailure.Io`.

Decoding never writes. A migrated record is rewritten only by the store's next compare-and-set, at
the next revision.

#### Bridges

**Apple facade.** The facade has its own image types:

- `HostUserPart.text`/`.image` build the parts. `SessionHandle.startRun(parts, sink)` refuses empty
  parts, and an image part that `ImageRef` would refuse, as `FAILED(invalid_argument)` before core
  (R-493).
- `HostImageInput` goes on `Adapters.http` and `Adapters.host`. `Adapters.http` reports a negative
  limit as an `AdapterOutcome` error. `Adapters.host` has no error channel, so it reads a negative
  limit as 0, and every image of an accepted media type sent through it then fails
  `image_limit_exceeded` (R-492).
- `ImageSourceHandler` and `ImageReaderHandler` follow the facade's start / completion / cancel
  token shape. Each read asks the host for core's `maxBytes`, which is at most 65 536. A chunk
  longer than requested breaks the contract: nothing is copied and the run fails
  `image_unavailable` (P-13).
- Kotlin-side cancellation cancels the host call through `HostCancelToken`. An opened reader is
  always closed exactly once, even when the open is answered after the run gave up on it (R-494).

`HostModelRequest`, the JSON a Swift-authored adapter receives, always writes `"format":2`. Kotlin
and Swift both accept only an explicit 2 (P-12). Its `images` list carries `id`, `mediaType`,
`byteCount`, `sha256` and base64 `data` for every image the messages reference, in first-occurrence
order. The list is omitted when empty, and Swift reads a missing `images` as empty (R-493).
`LlamaBridge.prepare` answers `{"invalid": …}` for any request with image bytes or an image part.

**Swift.** `PizcoSwift` mirrors the facade:

- the types `UserPart`, `ImageRef` and `ImageInput`;
- `Session.run(parts:)` and `run(parts:sink:)`;
- a trailing `imageInput:` on `ModelAdapter.host` and `ModelAdapter.http`, and
  `Session(…, imageSource:)`.

The reader is the same pull shape: `ImageSource.open(id:) async throws -> (any ImageReader)?`,
`ImageReader.read(maxBytes:) async throws -> Data?` (nil at the end) and `close() async`. A
cancelled run cancels the read's task. `close()` runs only after that read has returned or thrown,
so a reader never sees `close()` overlap its own read (R-494). A read that ignores cancellation
therefore delays `close()`, which is a recorded follow-up.

**Llama.** A `Session` over `LlamaAdapter` returns core's `unsupported_input`, at send or, for
restored history, at request build, before the adapter is reached. The engine refuses image input
on its own as `llama_unsupported_input`, and only a direct `prepare`/`generate` call reaches that
refusal. No generation, prompt render or diagnostics record exists for it (R-491).

The examples gained no image feature. The Android and browser stores now decode through the shared
codec, and the iOS example's diagnostic adapter reads the user message's `content` parts.

#### Deferred

The following are not in this milestone:

- remote images by URL;
- image output;
- audio and video;
- embedded vision.

The build recorded three follow-ups in the
[roadmap](../roadmap.md#milestone-5-follow-ups-recorded-2026-12-03-from-the-m5-build): a bound on
send-time reads, Swift reads that ignore cancellation, and the Kotlin/Native 2.4.10 miscompile
that shapes `resolveContext`.

### History and retention

Image validation and image failures never discard history. They never strip, rewrite or drop an
image part (P-18). The explicit retention that existed before images is unchanged:

- `SessionConfig.maxTranscriptMessages` (default 200) trims the oldest unprotected groups when the
  session is opened and before every persist;
- `TailContextSelector` (default 40 messages) bounds the context selected for each request.

The runtime does not keep all history forever, and no document should say it does.

**Over-limit context** (P-19). A context can hold more image bytes or images than one request
allows, even though every message passed alone at send. Then every request built from that context
fails `IMAGE_LIMIT_EXCEEDED`. A context holding an image the adapter does not take fails
`UNSUPPORTED_INPUT` the same way. The default selector does not silently skip images.

Recovery is the host's choice of context. A `ContextSelector` that keeps message and tool groups
intact, for example a smaller `TailContextSelector`, removes the failure. With the default finite
tail, the failure ends by itself once the offending messages leave the window. The same holds for
an image the host has deleted: it fails `IMAGE_UNAVAILABLE` until it leaves the window.

`ImageHistoryTest` covers both rules:

- `anImageFailureKeepsHistoryUnderTheConfiguredRetention`: under a cap of 6, a run that fails
  `IMAGE_UNAVAILABLE` leaves the same trimming as a run that fails on a text-only message. Every
  image part still in the window is present and unmodified;
- `hostContextSelectionRecoversFromAnOverLimitContext`: a reopened session with
  `TailContextSelector(maxMessages = 2)` completes. The stored transcript still holds every image
  part.
