# Getting started

This example uses `pizco-core` and `pizco-testing` from this repository. It defines a greeting
tool and runs a session with predefined model responses. The session calls are suspending; run
them from a coroutine owned by your application. For complete imports and an executable version,
see [ReadmeExampleTest](../pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/ReadmeExampleTest.kt).

```kotlin
@Serializable
data class GreetInput(val name: String)

@Serializable
data class GreetOutput(val greeting: String)

class GreetTool : Tool<GreetInput, GreetOutput> {
    override val name = "greet"
    override val version = 1
    override val description = "Greets a person by name."
    override val inputSerializer = GreetInput.serializer()
    override val outputSerializer = GreetOutput.serializer()
    override val inputSchema = Schema.Obj(properties = mapOf("name" to Schema.Str(maxLength = 100)))

    context(_: Raise<ToolFailure>)
    override suspend fun execute(input: GreetInput, context: ToolContext): GreetOutput {
        ensure(input.name.isNotBlank()) { ToolFailure.Failure("empty_name", "name must not be blank") }
        return GreetOutput("Hello, ${input.name}!")
    }
}

val tools = ToolRegistry.build { add(GreetTool()) }

val adapter = ScriptedModelAdapter(
    listOf(
        ScriptedModelAdapter.call("greet", buildJsonObject { put("name", "Ada") }),
        ScriptedModelAdapter.text("Done!"),
    ),
)

val config = SessionConfig(adapter = adapter, tools = tools, instructions = "You can greet people by name.")
val session = Session(SessionId("demo"), config)

val snapshot = session.open().getOrElse { failure -> error("could not open session: $failure") }

when (val result = session.send("Please greet Ada")) {
    is RunResult.Completed -> println(result.text)
    is RunResult.AwaitingInput -> TODO("show ${result.question} to the user")
    is RunResult.AwaitingConfirmation ->
        TODO("ask the user to approve ${result.pending.actionKey}: ${result.pending.prompt}")
    is RunResult.Exhausted -> TODO("hit budget limit ${result.limit}")
    is RunResult.Failed -> TODO("handle ${result.failure}")
    is RunResult.RecoveryRequired ->
        TODO("resolve ${result.action.key} via session.recover(result.action.key, ...)")
    is RunResult.Busy -> TODO("another run is already active")
}
```

`ScriptedModelAdapter` ships in `pizco-testing` and needs no model service or API key.
The example above is exercised by
[`ReadmeExampleTest`](../pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/ReadmeExampleTest.kt).

See [`docs/decisions/0002-core-execution-contract.md`](decisions/0002-core-execution-contract.md)
for the execution contract (one action per turn, the three validation checks, READ/WRITE tool
kinds, idempotency and dedupe, confirmation, cancellation, and reopen normalisation) and
[`docs/schema-subset.md`](schema-subset.md) for the argument schema subset.

## Sending an image

A user message can hold images. To send one, you need three things:

- **an adapter that declares image input.** Its `ModelCapabilities.imageInput` says which media
  types and sizes it accepts. For `OpenAiChatAdapter` you declare it in
  `OpenAiChatConfig.imageInput`, because the endpoint cannot be asked. An adapter that declares
  none refuses images at `send`.
- **an `ImageSource`** in `SessionConfig.imageSource`, from which the session reads the bytes. You
  keep the images; the transcript stores only a reference.
- **an `ImageRef`** for each image: your id for it, its media type, the size of the compressed file
  and its lowercase hex SHA-256.

The example below is
[`ImageDocExampleTest`](../pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/ImageDocExampleTest.kt),
which compiles and runs it on every platform. `MemoryImageSource` serves the bytes from memory, in
reads whose size the session chooses; a real host would read a file or a photo library instead.

```kotlin
class MemoryImageSource(private val images: Map<String, ByteArray>) : ImageSource {
  override suspend fun open(id: String): ImageReader? {
    val bytes = images[id] ?: return null
    var position = 0
    return object : ImageReader {
      override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int {
        if (position == bytes.size) return -1
        val count = minOf(maxBytes, bytes.size - position)
        bytes.copyInto(buffer, offset, position, position + count)
        position += count
        return count
      }

      override suspend fun close() = Unit
    }
  }
}

// The image your host holds, and its reference: the compressed file's size and SHA-256.
val photo = ByteArray(16) { it.toByte() }
val ref =
  ImageRef(
    id = "photo-1",
    mediaType = "image/png",
    byteCount = photo.size.toLong(),
    sha256 = "be45cb2605bf36bebde684841a28f0fd43c69850a3dce5fedba69928ee3a8991",
  )

// The adapter declares the image input its model accepts.
val adapter =
  ScriptedModelAdapter(
    listOf(ScriptedModelAdapter.text("A photo.")),
    capabilities =
      ModelCapabilities(
        structuredActions = true,
        streaming = true,
        imageInput =
          ImageInput(
            mediaTypes = setOf("image/png"),
            maxImagesPerRequest = 1,
            maxBytesPerImage = 5_242_880,
            maxBytesPerRequest = 5_242_880,
          ),
      ),
  )

val config =
  SessionConfig(
    adapter = adapter,
    tools = ToolRegistry.build {},
    instructions = "Describe images.",
    imageSource = MemoryImageSource(mapOf("photo-1" to photo)),
  )
val session = Session(SessionId("images"), config)

val result = session.send(listOf(UserPart.Text("What is in this photo?"), UserPart.Image(ref)))
```

The test then checks that the run completed with `A photo.`, that the model was called once, and
that the request carried the photo's bytes.

Core never decodes an image, so the 16 bytes here stand in for a real PNG file. Before the run
starts, `send` checks each image part against the limits and reads it once to verify its size and
digest. A rejection returns `RunResult.Failed` with an image code and touches neither the
store nor the model. The session reads the images again before every model request. You own
retention: restoring a transcript does not restore its images. See
[Images](runtime-reference.md#images) in the runtime reference.

## From published artifacts

Pizco's runtime modules are published to GitHub Packages for JVM and Android hosts. This path uses
release `0.1.0` and runs the dinner feature from the published artifacts with no Pizco source
build. Its one command, under "Run it", is what the repository's `guide` CI job ran against that
release ([run](https://github.com/wiyarmir/pizco/actions/runs/47157422442)); the build it runs is `examples/jvm`, quoted below.

### What is published

| Coordinates | What it is |
|---|---|
| `es.wiyarmir.pizco:pizco-core:0.1.0` | the runtime |
| `es.wiyarmir.pizco:pizco-model-http:0.1.0` | the OpenAI-compatible HTTP adapter |
| `es.wiyarmir.pizco:pizco-testing:0.1.0` | `ScriptedModelAdapter` and test support |
| `es.wiyarmir.pizco:shared-domain:0.1.0` | **an example**: the dinner-planner reference feature, with no API stability promise |

Each module also publishes iOS, macOS and JS variants; only the JVM and Android variants are
verified from the registry. This is not the whole of Pizco's distribution plan: Maven Central,
signing, XCFramework/SwiftPM distribution and browser consumption from the registry are not part
of it ([ADR 0014](decisions/0014-publication-and-image-input.md)).

This path covers the JVM. The Android remote consumer, `examples/android/remote.sh`, resolves the
same release from the registry and runs on the api34 Gradle managed device (an Android SDK with
that system image); the release job runs it, this guide does not.

### Registry and credentials

The registry is `https://maven.pkg.github.com/wiyarmir/pizco`. GitHub Packages requires
authentication for every Maven download, public packages included, so you need a GitHub token
even when the packages are public; while they are private you also need read access to the
repository.

Gradle reads the credentials from two environment variables:

- `PIZCO_PACKAGES_USER`: your GitHub user name;
- `PIZCO_PACKAGES_TOKEN`: outside CI, a classic personal access token with the `read:packages`
  scope.

Set them however your environment keeps secrets. When the pair is not set, Gradle falls back to
`GITHUB_ACTOR`/`GITHUB_TOKEN`, which a GitHub Actions job with `packages: read` provides. CI
verifies this path with `GITHUB_TOKEN`; authentication with a personal access token has not been
run by CI.

### Your build

The build below is `examples/jvm`, quoted verbatim from its files; it is the build "Run it" builds
and CI executes. A host copies these lines and substitutes:

- `pizcoVersion`: here a required Gradle property (`-PpizcoVersion=0.1.0`, which `remote.sh` passes);
  a host writes the release it pins, `0.1.0`;
- the catalog aliases (`libs.plugins.kotlin.jvm`, `libs.plugins.ktfmt`,
  `libs.kotlinx.coroutines.test`, `libs.ktor.client.mock`, and the `versionCatalogs` line that
  reads this repository's catalog): a host pins their versions from
  [`gradle/libs.versions.toml`](../gradle/libs.versions.toml) at the release tag, or drops the ones
  it does not use (`ktfmt` formats this example; `ktor-client-mock` records its fixture);
- the `pizcoRepo` branch: this example's local staging mode (`build.sh`); a host keeps only the
  `GitHubPackages` repository.

From [`examples/jvm/settings.gradle.kts`](../examples/jvm/settings.gradle.kts):
`exclusiveContent` makes GitHub Packages the only source of `es.wiyarmir.pizco` and asks it for
nothing else; every other dependency comes from `mavenCentral()`.

```kotlin
val pizcoRepo: String? = providers.gradleProperty("pizcoRepo").orNull

fun env(name: String): String? =
  providers.environmentVariable(name).orNull?.takeIf { it.isNotEmpty() }

dependencyResolutionManagement {
  versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
  repositories {
    // exclusiveContent, not content { includeGroup(...) }: includeGroup only says this repository
    // may serve the group, leaving mavenCentral() free to serve it too. Exclusive content makes the
    // chosen repository the only possible source for Pizco, and Pizco the only thing asked of it.
    exclusiveContent {
      forRepository {
        if (pizcoRepo != null) {
          maven {
            name = "pizcoStaging"
            url = uri(pizcoRepo)
            isAllowInsecureProtocol = pizcoRepo.startsWith("http://127.0.0.1:")
          }
        } else {
          maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/wiyarmir/pizco")
            credentials {
              val pizcoUser = env("PIZCO_PACKAGES_USER")
              val pizcoToken = env("PIZCO_PACKAGES_TOKEN")
              if (pizcoUser != null && pizcoToken != null) {
                username = pizcoUser
                password = pizcoToken
              } else {
                username = env("GITHUB_ACTOR")
                password = env("GITHUB_TOKEN")
              }
            }
          }
        }
      }
      filter { includeGroup("es.wiyarmir.pizco") }
    }
    mavenCentral()
  }
}
```

These settings read the credentials, so this build does not enable Gradle's configuration cache
([`examples/jvm/gradle.properties`](../examples/jvm/gradle.properties)): a cache entry would store
them on disk.

[`examples/jvm/build.gradle.kts`](../examples/jvm/build.gradle.kts), whole:

```kotlin
plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ktfmt)
  application
}

ktfmt { googleStyle() }

// The release under test. Required, with no default: a consumer states the version it consumes.
val pizcoVersion: String =
  providers.gradleProperty("pizcoVersion").orNull ?: error("pass -PpizcoVersion=<release version>")

application { mainClass.set("es.wiyarmir.pizco.example.jvm.DinnerDemoKt") }

dependencies {
  implementation("es.wiyarmir.pizco:pizco-core:$pizcoVersion")
  implementation("es.wiyarmir.pizco:pizco-model-http:$pizcoVersion")
  implementation("es.wiyarmir.pizco:shared-domain:$pizcoVersion")
  // On the main classpath: the scripted model is how a host drives a session without a model.
  implementation("es.wiyarmir.pizco:pizco-testing:$pizcoVersion")
  testImplementation(kotlin("test"))
  testImplementation(libs.kotlinx.coroutines.test)
  // DinnerFixtureAuthoring records the fixture through MockEngine.
  testImplementation(libs.ktor.client.mock)
}

tasks.test { useJUnitPlatform() }

// The suite reports before the demo runs when both are requested.
tasks.named("run") { mustRunAfter(tasks.test) }
```

`pizco-model-http` exposes Ktor's client API (`OpenAiChatAdapter` takes your `HttpClient`) and
brings `ktor-client-core` at the version its POM declares (3.5.2 for this release). It brings no
engine: your host adds the Ktor engine it chooses at that version. This example needs none: it
replays a recorded server through `FixtureReplayEngine`.

`DinnerDemo` replays a committed OpenAI-compatible fixture through `OpenAiChatAdapter`; the tests
run the dinner feature through `ScriptedModelAdapter` and the same replay.

### The release manifest

Every release lists each published file with its SHA-256 in a manifest committed in its release
record: `docs/evidence/2026-12-03-release-v0.1.0/release-manifest.json`. A checkout of this repository
at or after that record has it.

### Run it

This is the command CI executes (the `guide` job, with this version and manifest as its inputs). It
builds `examples/jvm`, whose files are quoted above. You need a checkout of this repository, a JDK
17 or later (the `guide` run used Temurin 21.0.12), `bash` and `python3`, with the two credential variables set. From the repository root:

```bash
examples/jvm/remote.sh 0.1.0 docs/evidence/2026-12-03-release-v0.1.0/release-manifest.json
```

It builds `examples/jvm` with a fresh, empty Gradle user home, so every Pizco file is downloaded
from GitHub Packages during the run, and fails unless:

- `ktfmtCheck`, the tests and `DinnerDemo` run, with at least one test passed and none failed;
- `DinnerDemo` prints `saved plan-1, ledger 1`: one plan saved, one ledger entry;
- every downloaded Pizco file matches the manifest at its exact path and SHA-256, its version is
  `0.1.0`, and `pizco-core`, `pizco-model-http`, `pizco-testing` and `shared-domain` (root and
  `jvm` publications) were all resolved. The script prints `provenance: ok`.
