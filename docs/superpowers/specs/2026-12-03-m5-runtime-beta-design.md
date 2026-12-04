# Milestone 5 — Runtime beta

Status: goal and design decisions taken by codex in the maintainer's stead on 2026-12-03 (R-445…
R-447); the implementation plan follows under `docs/superpowers/plans/`. Roadmap row **5** (new),
product-brief delivery stage 4 ("Portable beta").

## Intent

Pizco is a runtime; model choice and model quality belong to the host (R-444). The beta makes the
runtime adoptable by a real host: pinnable published artifacts, a guide a developer can follow
from them, images in user messages, and measured runtime cost on named devices. The first host is
MacroMatch (the maintainer's own KMP app: Android, iOS compiling, a Ktor JVM server), which asked
for published `pizco-core` and `pizco-model-http` on JVM and Android and for image input against
local Ollama `qwen3.8:27b-mlx`. MacroMatch motivates the work; its adoption schedule is not an
acceptance dependency.

## Goals, in order

1. **Publication and integration** (§1). Tagged 0.x releases of `pizco-core`, `pizco-model-http`,
   `pizco-testing` and the example artifact `shared-domain` on GitHub Packages; remote JVM and
   Android consumers; the brief's Integration gate.
2. **Bounded image input** (§2). Ordered text and image parts in user messages, images by
   reference, capability-checked per adapter/model, session format 2.
3. **Release-configuration runtime performance** (§3). Closes R-238 on the Pixel 11 Pro and the
   iPhone 13 mini.

## Non-goals and deferrals

Maven Central; signing; public XCFramework/SwiftPM distribution; guaranteed published Kotlin/iOS
consumption; browser publication acceptance; publishing `pizco-model-llama`; image output, audio,
video, remote image fetching (URLs), embedded vision; any model-quality campaign or threshold
(R-444). Existing portability checks stay. JVM/Android publication is not completion of the
brief's whole distribution promise and is never described as such.

**Anti-goals.** A release that exists in the registry but whose consumers were never verified
against it; an adapter that silently drops an image; a session that silently loses images or
history on restore; performance figures from debug builds or combined across platforms.

## Process

One branch `m5-runtime-beta`, one PR (AGENTS.md). Work runs publication → image input →
performance.

- **Checkpoints.** The text-only checkpoint `v0.1.x` holds §1.1–1.5 with its tests, CI and docs,
  on today's text-only API, and is tagged before any image-input commit lands; it must be complete
  and remotely verified before image input starts. The image-capable checkpoint is `v0.2.x`. A
  failed or partial publication consumes its version; the retry takes the next patch with the same
  scope. Neither checkpoint closes M5: completion needs the Integration gate and accepted R-238
  evidence.
- **Merge.** M5's PR is merged with a merge commit, not squashed or rebased, so both tagged commits
  stay in `main`'s ancestry. Release tags are never moved (R-447).
- **Devices.** If the devices are not attached when everything else is done, the PR waits and the
  maintainer is asked for a device session. Codex may accept the R-238 records in the maintainer's
  stead after reviewing the actual records from both devices; that acceptance is recorded as its
  own ruling, and agent provenance stays visible (R-447). Decisions taken during the build go to
`docs/decisions/rulings.md`; design goes to a new ADR 0014 (publication and image input) and ADR
0010's evidence section (performance).

---

## 1. Publication and integration

### 1.1 Version

- `pizcoVersion` in `gradle.properties` is the single source. `Pizco.VERSION` is generated from it
  at build time (closes ADR 0009's follow-up; R-127's tests become a generation check).
- The root `group` reads `pizcoGroup`, like the modules (today it is hardcoded).

### 1.2 Release job

- CI gains a `release` job triggered only by tags `v*`, on the self-hosted runner, with
  `permissions: contents: read, packages: write` on that job only. Push and pull-request jobs keep
  no package-write permission.
- Before publishing it asserts: tag minus `v` == `pizcoVersion` == `Pizco.VERSION`; the tagged
  commit's required `build` check passed (the job runs the same suite itself if that cannot be
  read).
- It publishes, for `pizco-core`, `pizco-model-http`, `pizco-testing` and `shared-domain`, the
  complete existing target set (root Gradle module metadata, `jvm`, `android`, `iosArm64`,
  `iosSimulatorArm64`, `macosArm64` where present, `js`), each with a sources jar and a POM (name,
  description, URL, Apache-2.0 licence, SCM). The Gradle module metadata must reference only
  variants that are published.
- It writes a release manifest: every published file's path and SHA-256. The manifest is committed
  in the evidence record for that release.
- Then it runs both remote consumers (§1.4) against the just-published version. A release is
  **complete** only when they pass.
- **Policy: never overwrite.** GitHub Packages versions are treated as immutable. A partial or
  failed publication is recovered by bumping the patch version and tagging again, never by
  deleting and republishing.

### 1.3 `shared-domain` as an example artifact

Published at the release version as `es.wiyarmir.pizco:shared-domain`. Its POM description and the
docs label it an example (the dinner-planner reference feature) with no independent API stability
promise.

### 1.4 Remote consumers

Both resolve Pizco only from `https://maven.pkg.github.com/wiyarmir/pizco`:

- `exclusiveContent` applies to Pizco coordinates (`es.wiyarmir.pizco`); ordinary dependencies keep
  their usual repositories. No composite build, no `mavenLocal`, no local evidence repo.
- Credentials from the environment: `PIZCO_PACKAGES_USER` and `PIZCO_PACKAGES_TOKEN` (falling back
  to `GITHUB_ACTOR`/`GITHUB_TOKEN` in CI).
- **The registry is private**, because the repository is (changing that is the maintainer's call).
  A consumer needs read access to the repository and, outside CI, a classic PAT with
  `read:packages`. CI verifies both consumers with `GITHUB_TOKEN`. A run with a maintainer PAT
  happens only if one is supplied, is not an exit blocker, and is recorded as unexecuted when
  absent; nothing claims CI verified PAT authentication.
- Fresh dependency cache per run (an isolated Gradle user home). Provenance: every resolved Pizco
  file (original downloaded JARs/AARs and module metadata, before Android transforms) matches the
  release manifest's SHA-256, and its version equals the release version.

**`examples/jvm`** (new standalone Gradle build): a plain JVM application and tests that run the
dinner feature from `shared-domain` through `ScriptedModelAdapter` and through committed
OpenAI-compatible fixture replay. It needs no Ktor server; `pizco-model-http` brings its own Ktor
client dependencies. Assertions are domain effects: the saved plan, the ledger, invocation counts,
and no duplicate write under a replayed save.

**Android remote variant**: the existing app depends on `pizco-model-llama` unconditionally, which
is not published. Add a dedicated remote-consumer variant/source set to `examples/android` that
excludes that dependency and the embedded implementation, runs the dinner feature with the same
domain assertions, and keeps the managed-device gate. The existing embedded configuration stays
for §3.

### 1.5 Integration gate

`docs/getting-started.md` gains a "From published artifacts" path: repository and credential
setup, coordinates and version, and the dinner feature run from `shared-domain`. A developer
with read access to the repository reproduces it without modifying core, and the guide shows the
executed consumer commands with their credential configuration and no unrun PAT-specific command.
The JVM consumer is the executed form of that guide; every
command the guide shows has been run.

---

## 2. Bounded image input

### 2.1 Message model

- `Message.User(content: List<UserPart>)`, with `UserPart.Text(text)` and `UserPart.Image(ref)`;
  part order is preserved.
- `Message.User(text)` stays source-compatible (a single text part). `User.text` is a convenience
  accessor — text parts joined with `"\n"` — and never the input to multimodal encoding.
- Serialized as `{"type":"user","content":[{"type":"text","text":…},{"type":"image","ref":{…}}]}`.
- `Session.send(parts)` joins `send(text)`.

### 2.2 Images by reference

- The transcript stores `ImageRef(id, mediaType, byteCount, sha256)`. Bytes never enter
  `SessionState`.
- The host supplies bytes through an `ImageSource` given to the session: suspend, cancellable,
  bounded reading — core stops at the allowed size instead of accepting an arbitrary allocation and
  checking afterwards. Core verifies the actual byte count and SHA-256.
- Core resolves only the images in the selected context when it builds each model request; the
  resolved bytes live in the transient `ModelRequest` and are never persisted.
- The host owns image retention and deletion. Restoring a transcript does not restore its images;
  this is documented.

### 2.3 Limits

Core defaults, configurable downward only: media types `image/jpeg`, `image/png`, `image/webp`; at
most 4 images per user message; at most 5 MiB per image; at most 8 images and 20 MiB per request.
Bytes are the compressed file bytes before base64 encoding. Every occurrence of an image counts
toward the request limits. These bound images only; they are not a claim that text input or total
process memory is bounded.

- At `send()`: the new message's references and actual bytes are validated before a run starts. A
  rejection leaves the transcript and run state unchanged and makes zero model calls.
- At every request build (including after restore and between tool rounds): the selected context
  is revalidated, because the source may have changed.

### 2.4 Capability

- `ModelCapabilities.imageInput: ImageInput?` (null = unsupported) with accepted media types and
  per-request limits. Effective limits are the intersection of core configuration and the
  adapter's capability.
- HTTP: declared by the host in `OpenAiChatConfig` (default null), because the protocol cannot know
  whether the configured model has vision. Llama: always null.
- Core checks the selected context before every inference, including after restore and between
  tool rounds. Unsupported images end the run with the new run-level failure `UNSUPPORTED_INPUT`
  before inference and before any further model-driven tool call. It never bypasses recovery
  obligations for previously started writes. Missing bytes, digest mismatch and oversized input are
  distinct typed failures. History is never discarded *by image handling*; the configured
  retention (`SessionConfig.maxTranscriptMessages`, the context selector's tail) is unchanged
  (P-18).

### 2.5 Wire encoding (HTTP)

A user message with images becomes OpenAI `content` parts: `{"type":"text","text":…}` and
`{"type":"image_url","image_url":{"url":"data:<mediaType>;base64,<…>"}}`, in part order. A
text-only user message keeps today's string `content`, so existing fixtures replay unchanged.
Fixture recording masks image payloads to their digest and size (recordings must not commit user
photos). The deterministic fixtures cover the parts encoding; one recorded live interoperability
smoke against local Ollama `qwen3.8:27b-mlx` establishes transport compatibility, not model
quality.

### 2.6 Session format 2

- `SESSION_FORMAT_VERSION = 2`. A missing version means **1, permanently**. Every v2 write contains
  `"formatVersion":2` explicitly, despite `encodeDefaults=false`, so old readers reject it with
  `IncompatibleFormat`.
- Reading: missing or 1 → decode v1 and migrate `User(text)` to `content=[Text]`; 2 → as is; any
  other → `IncompatibleFormat`. Migration preserves revision semantics, active runs, action
  identities and ledgers; loading does not rewrite unconditionally.
- One shared core decoder and encoder used by every store: `InMemorySessionStore`, Android
  `FileSessionStore`, browser `IndexedDbSessionStore`, Apple `Store`.
- Tests: legacy records with the version omitted and with 1 load and migrate; an explicit v2 record
  is rejected by the v1 rule (old-reader simulation).

### 2.7 Bridges

- Apple facade and Swift package: `run(parts:)` with image references and an asynchronous,
  cancellable Swift `ImageSource` bridged to core's. `HostModelRequest` bumps its explicit format to
  2 and carries resolved image data in a defined transient representation; unsupported envelope
  versions or image inputs are rejected explicitly. Text entry points stay. No distribution work.
- Browser and Android examples change only to compile against the new API, apart from §1.4.

### 2.8 Tests

Assert invocation counts and persisted state as well as wire encoding: zero model calls on a
rejected send; `UNSUPPORTED_INPUT` with zero inference calls on a llama-like adapter, including
from restored history; digest mismatch after restore; limits at each boundary; part order on the
wire; v1 → v2 migration.

---

## 3. Release-configuration runtime performance (closes R-238)

### 3.1 Builds

- **Android**: a `benchmark` build type — minified, not debuggable, profileable, signed with the
  debug key — measured from a separate instrumentation APK; records pulled by a new
  `examples/android/perf.sh`.
- **iOS**: a `Perf` scheme with Release optimization; measurement entry points are compiled only
  into that scheme. A new `examples/ios/perf.sh`.

### 3.2 Cases

1. **Runtime-only** with `ScriptedModelAdapter`: harness overhead per turn, per tool call and per
   persistence checkpoint.
2. **Embedded subset**: time to first output, end to end, decode rate, memory, under the evidence
   guide's exact definitions (fresh process, platform-specific memory measures).
3. **Added artifact size**: app size with and without the Pizco modules, identical build settings,
   model weights excluded from the runtime-module delta.

### 3.3 Protocol

Warm-up reported separately and its records retained, then ten measured repeats per case. Thermal
state recorded; cool-down between runs. Cancelled generations are excluded from successful decode
aggregates. Per platform, never combined. R-238 closes only on accepted physical-device evidence
from both named devices. **Maintainer prerequisite:** attaching and unlocking each device.

---

## Exit evidence

1. Two successful checkpoints, `v0.1.x` (text-only) and `v0.2.x` (image-capable): each release job
   green, its release manifest committed, and both remote consumers passed against it.
2. The getting-started "From published artifacts" path executed as written (the JVM consumer).
3. Image input: the §2.8 tests on every target the core suites run on; the Swift package tests; one
   live Ollama smoke record.
4. Release-configuration performance records for the Pixel 11 Pro and the iPhone 13 mini, accepted
   under §3.3 (by the maintainer, or by codex in the maintainer's stead per R-447).
5. ADR 0014, rulings, roadmap row 5 and README updated; every documented command run.

## Left to the builder

Class and file names beyond those fixed above; the generation mechanism for `Pizco.VERSION`; the
transient representation of resolved image bytes in `HostModelRequest`; the measurement entry
points' shape; how the release job reads the required check.
