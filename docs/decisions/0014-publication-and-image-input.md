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
are R-449…R-470; the details taken while building publication are R-473…R-477 in
[rulings.md](rulings.md).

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
