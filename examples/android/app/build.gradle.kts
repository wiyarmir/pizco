import java.io.File
import java.security.MessageDigest
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.attributes.Attribute
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

val pizcoVersion = project.extra["pizcoVersion"] as String

val pizcoEvidenceMode = project.extra["pizcoEvidenceMode"] as Boolean

val pizcoRepoPath = project.extra["pizcoRepoPath"] as String

val pizcoHttpBaseUrl = providers.gradleProperty("pizcoHttpBaseUrl").getOrElse("")

val pizcoHttpModel = providers.gradleProperty("pizcoHttpModel").getOrElse("")

/**
 * The live subset's configuration (spec §4 item 14), forwarded from Gradle properties to
 * **instrumentation arguments** and nowhere else: these configure the test, never the app. In
 * particular none of them becomes a `BuildConfig` field, so an installed build carries no endpoint
 * and no key from a live run (R-59). An argument is forwarded only when its property is set, so an
 * ordinary run leaves the live tests with nothing and they skip themselves.
 */
val pizcoLiveArguments =
  mapOf(
    "pizcoBaseUrl" to providers.gradleProperty("pizcoLiveBaseUrl"),
    "pizcoModel" to providers.gradleProperty("pizcoLiveModel"),
    "pizcoApiKey" to providers.gradleProperty("pizcoLiveApiKey"),
    // The embedded device subset (design §6.3), forwarded the same way and for the same reason:
    // the GGUF path on the device, an optional mode filter and an optional scenario filter
    // configure the *test*. None of them becomes a BuildConfig field, and without
    // pizcoEmbeddedModel EmbeddedLiveTest skips itself with the reason printed.
    "pizcoEmbeddedModel" to providers.gradleProperty("pizcoEmbeddedModel"),
    "pizcoEmbeddedMode" to providers.gradleProperty("pizcoEmbeddedMode"),
    "pizcoScenarios" to providers.gradleProperty("pizcoScenarios"),
  )

/** The scenario files both device suites load verbatim, and the record schema beside them. */
val deviceScenarios: File = rootDir.resolve("../../evaluation/device-scenarios").canonicalFile

/** A Gradle property value as a Java string literal for `buildConfigField`. */
fun javaString(value: String): String =
  "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
  namespace = "es.wiyarmir.pizco.example"
  compileSdk = 36

  defaultConfig {
    applicationId = "es.wiyarmir.pizco.example"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = pizcoVersion
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    pizcoLiveArguments.forEach { (argument, property) ->
      property.orNull
        ?.takeIf { it.isNotBlank() }
        ?.let { testInstrumentationRunnerArguments[argument] = it }
    }
  }

  buildFeatures {
    compose = true
    buildConfig = true
  }

  // The app's HTTP configuration at build time. Debug only: the release build type gets empty
  // constants, and the release manifest names no network security config, so a release build has
  // no baked-in endpoint and cannot reach a plain-HTTP server. PIZCO_HTTP_API_KEY is deliberately
  // absent from every build type — a key is entered in the settings sheet and stored in
  // SharedPreferences, never compiled in (R-59).
  buildTypes {
    getByName("debug") {
      buildConfigField("String", "PIZCO_HTTP_BASE_URL", javaString(pizcoHttpBaseUrl))
      buildConfigField("String", "PIZCO_HTTP_MODEL", javaString(pizcoHttpModel))
    }
    getByName("release") {
      buildConfigField("String", "PIZCO_HTTP_BASE_URL", javaString(""))
      buildConfigField("String", "PIZCO_HTTP_MODEL", javaString(""))
    }
    // The release configuration the performance figures are taken on (P-14, R-238): release's
    // constants (no endpoint), R8 on, not debuggable, profileable from the shell
    // (src/benchmark/AndroidManifest.xml), signed with the debug key so `adb install` takes it.
    // proguard-benchmark.pro keeps only what the :perf instrumentation calls across the APK
    // boundary (P-20); everything else is shrunk, optimised and obfuscated as R8 would for release.
    create("benchmark") {
      initWith(getByName("release"))
      isMinifyEnabled = true
      isDebuggable = false
      isProfileable = true
      signingConfig = signingConfigs.getByName("debug")
      matchingFallbacks += "release"
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-benchmark.pro",
      )
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  // The api34 managed device is declared once for the whole build, in the root build file: :app
  // and :deathtest must run on the same AVD.

  // src/sharedTest holds the scripted adapter and other fixtures both the JVM unit tests and the
  // instrumented tests use. It is a plain extra source directory on both test source sets, not a
  // published or shipped one.
  sourceSets {
    getByName("test") { kotlin.srcDir("src/sharedTest/kotlin") }
    getByName("androidTest") { kotlin.srcDir("src/sharedTest/kotlin") }
  }
}

// No jvmToolchain: this host has no JDK 17 and the library build targets 17 the same way, by
// setting jvmTarget and the Java source/target level on the JDK that runs Gradle.
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
  // Always by coordinates. In composite mode the included library build substitutes them; in
  // evidence mode they resolve from the published repository and verifyPizcoResolution proves it.
  implementation("es.wiyarmir.pizco:pizco-core:$pizcoVersion")
  implementation("es.wiyarmir.pizco:pizco-model-http:$pizcoVersion")
  // The embedded engine. Its Android artifact carries the arm64-v8a JNI library, so this is what
  // makes AdapterConfig.Llama more than a data class.
  implementation("es.wiyarmir.pizco:pizco-model-llama:$pizcoVersion")

  implementation(platform(libs.compose.bom))
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.ktor.client.okhttp)
  implementation(libs.kotlinx.coroutines.core)

  // test-junit, not test: AGP's built-in Kotlin support does not run the Kotlin Gradle plugin's
  // test-framework selection, so the plain kotlin-test jar has no actual for kotlin.test.Test.
  testImplementation(kotlin("test-junit"))
  testImplementation(libs.kotlinx.coroutines.test)

  androidTestImplementation(platform(libs.compose.bom))
  androidTestImplementation(kotlin("test-junit"))
  androidTestImplementation(libs.kotlinx.coroutines.test)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.rules)
  androidTestImplementation(libs.androidx.test.core.ktx)
  androidTestImplementation(libs.androidx.test.ext.junit)
  // Declared, not inherited: compose-ui-test-junit4 reaches espresso-core through an old
  // androidx.test.ext:junit and would leave it at 3.5.0, whose reflective
  // `InputManager.getInstance` does not exist on Android 17 / API 37 (R-212).
  androidTestImplementation(libs.androidx.test.espresso.core)
  androidTestImplementation(libs.compose.ui.test.junit4)
  debugImplementation(libs.compose.ui.test.manifest)
}

// ---------------------------------------------------------------------------
// Device scenarios
// ---------------------------------------------------------------------------

/**
 * Copies `evaluation/device-scenarios` into the instrumentation APK's assets. The files are shared
 * with the iOS suite (design §6.3) and are read verbatim on the device: copying them is what keeps
 * one committed copy the authority instead of a second, drifting one under `androidTest`.
 */
abstract class CopyDeviceScenarios : DefaultTask() {
  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val source: DirectoryProperty

  @get:OutputDirectory abstract val destination: DirectoryProperty

  @TaskAction
  fun copy() {
    val out = destination.get().asFile.resolve("device-scenarios")
    out.deleteRecursively()
    out.mkdirs()
    source
      .get()
      .asFile
      .listFiles()
      .orEmpty()
      .filter { it.name.endsWith(".json") }
      .forEach { it.copyTo(out.resolve(it.name), overwrite = true) }
  }
}

androidComponents {
  onVariants { variant ->
    val androidTest = variant.androidTest ?: return@onVariants
    val copy =
      tasks.register<CopyDeviceScenarios>(
        "copy${variant.name.replaceFirstChar { it.uppercase() }}DeviceScenarios"
      ) {
        source.set(deviceScenarios)
      }
    androidTest.sources.assets?.addGeneratedSourceDirectory(copy, CopyDeviceScenarios::destination)
  }
}

// proguard-benchmark.pro has R8 write its seeds and configuration under build/outputs/r8-benchmark,
// and perf.sh copies both into the device record (P-20). Declared as the R8 task's outputs so a
// build-cache hit restores them with the APK instead of leaving them missing.
tasks
  .matching { it.name == "minifyBenchmarkWithR8" }
  .configureEach {
    outputs.file(layout.buildDirectory.file("outputs/r8-benchmark/seeds.txt"))
    outputs.file(layout.buildDirectory.file("outputs/r8-benchmark/configuration.txt"))
  }

// The JVM unit tests read the same directory from the source tree; handing them the path keeps the
// schema-parity test independent of whatever working directory Gradle chooses.
tasks.withType<Test>().configureEach {
  systemProperty("pizco.deviceScenarios", deviceScenarios.absolutePath)
}

// ---------------------------------------------------------------------------
// verifyPizcoResolution
// ---------------------------------------------------------------------------

val pizcoGroup = "es.wiyarmir.pizco"

val verifiedClasspaths =
  listOf(
    "debugCompileClasspath",
    "debugRuntimeClasspath",
    "debugUnitTestRuntimeClasspath",
    "debugAndroidTestCompileClasspath",
    "debugAndroidTestRuntimeClasspath",
  )

/**
 * Every Pizco component seen on one classpath, encoded as a line so the task's inputs stay
 * serializable for the configuration cache. `MODULE` lines carry the resolved artifact file;
 * `PROJECT` lines mark a component that an included build substituted, which is a failure.
 */
fun componentLines(configurationName: String): Provider<List<String>> {
  val substitutions =
    configurations.named(configurationName).flatMap { configuration ->
      configuration.incoming.resolutionResult.rootComponent.map { root ->
        val seen = mutableSetOf<ResolvedComponentResult>()
        val out = mutableListOf<String>()
        fun walk(component: ResolvedComponentResult) {
          if (!seen.add(component)) return
          val id = component.id
          if (id is ProjectComponentIdentifier && component.moduleVersion?.group == pizcoGroup) {
            out += "PROJECT|$configurationName|${component.moduleVersion}|${id.displayName}"
          }
          component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach {
            walk(it.selected)
          }
        }
        walk(root)
        out.sorted()
      }
    }
  // An artifact view, not incoming.artifacts: the raw classpath is ambiguous for AGP's transform
  // chain, and a transformed artifact is not the published file anyway. Asking for artifactType
  // "aar" from Pizco's module components alone yields the published Android artifact untouched,
  // which is what the checksum below is compared against. The component filter also keeps this
  // view empty (rather than failing) when an included build substitutes projects.
  val artifactType = Attribute.of("artifactType", String::class.java)
  // Only the "aar" view. A second view for "jar" was tried and is wrong: on an Android classpath
  // artifactType "jar" is not the published jar, it is AGP's aar -> classes.jar transform output
  // (sha256 of classes.jar, which no published file can match), so the view fabricates failures
  // rather than widening coverage. The two published modules reach an Android classpath as AARs;
  // a future Pizco module published as a plain jar would carry no "aar" artifact at all and the
  // presence check below is what would catch it.
  val modules =
    configurations.named(configurationName).flatMap { configuration ->
      configuration.incoming
        .artifactView {
          componentFilter { it is ModuleComponentIdentifier && it.group == pizcoGroup }
          attributes { attribute(artifactType, "aar") }
        }
        .artifacts
        .resolvedArtifacts
        .map { artifacts ->
          artifacts
            .mapNotNull { artifact ->
              val id = artifact.id.componentIdentifier
              if (id is ModuleComponentIdentifier && id.group == pizcoGroup) {
                "MODULE|$configurationName|${id.group}:${id.module}:${id.version}|" +
                  "${artifact.file.name}|${artifact.file.absolutePath}"
              } else null
            }
            .sorted()
        }
    }
  return substitutions.zip(modules) { a, b -> a + b }
}

abstract class VerifyPizcoResolution : DefaultTask() {
  @get:Input abstract val componentLines: ListProperty<String>

  @get:Input abstract val evidenceMode: Property<Boolean>

  @get:Input abstract val evidenceRepo: Property<String>

  @get:Input abstract val expectedVersion: Property<String>

  @get:Input abstract val requiredModules: SetProperty<String>

  /**
   * Classpaths on which a Pizco artifact must appear. `debugAndroidTestRuntimeClasspath` is walked
   * but excluded: AGP resolves it to the instrumentation APK's own dependencies only, the
   * application under test supplying the rest, so it legitimately carries no Pizco artifact.
   */
  @get:Input abstract val presenceRequiredClasspaths: ListProperty<String>

  /**
   * The evidence repository's Pizco directories. Declared as inputs so that tampering with a
   * published artifact — the very thing the checksums below assert against — re-runs the task
   * instead of being skipped as up to date.
   */
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val evidenceFiles: ConfigurableFileCollection

  @get:OutputFile abstract val report: RegularFileProperty

  @TaskAction
  fun verify() {
    val failures = mutableListOf<String>()
    val lines = componentLines.get()

    if (!evidenceMode.get()) {
      failures +=
        "the build was configured without -PpizcoRepo, so the library build is included and its " +
          "projects substitute the es.wiyarmir.pizco coordinates; evidence requires resolution " +
          "from a published Maven repository"
    }

    lines
      .filter { it.startsWith("PROJECT|") }
      .forEach { line ->
        val parts = line.split('|')
        failures +=
          "${parts[1]}: ${parts[2]} resolved to ${parts[3]} (an included-build substitution)"
      }

    val repoRoot = File(evidenceRepo.get())
    val version = expectedVersion.get()
    val reportText = StringBuilder()
    reportText.appendLine("pizco resolution report")
    reportText.appendLine("evidence repository: ${repoRoot.absolutePath}")
    reportText.appendLine("expected version: $version")
    reportText.appendLine()

    val seenPerClasspath = mutableMapOf<String, MutableSet<String>>()
    lines
      .filter { it.startsWith("MODULE|") }
      .forEach { line ->
        val (_, classpath, coordinates, fileName, path) = line.split('|', limit = 5)
        val (group, module, resolvedVersion) = coordinates.split(':')
        seenPerClasspath.getOrPut(classpath) { mutableSetOf() } += module
        if (resolvedVersion != version) {
          failures += "$classpath: $coordinates is not at the expected version $version"
        }
        // Proof of provenance: the bytes Gradle resolved are byte-identical to a file the evidence
        // repository holds under the coordinate's own layout directory. Gradle caches modules under
        // ~/.gradle/caches/modules-2 and renames them after the Gradle metadata artifact name
        // (pizco-core.aar, not pizco-core-android-0.1.0.aar), so neither the resolved path nor the
        // resolved file name proves anything; the checksum does.
        val resolvedSha = sha256(File(path))
        val coordinateDir =
          repoRoot.resolve(group.replace('.', '/')).resolve(module).resolve(resolvedVersion)
        if (!coordinateDir.isDirectory) {
          failures +=
            "$classpath: $coordinates resolved $fileName, but $coordinateDir does not exist"
          return@forEach
        }
        val match =
          coordinateDir.listFiles().orEmpty().firstOrNull {
            it.isFile && it.length() == File(path).length() && sha256(it) == resolvedSha
          }
        if (match == null) {
          failures +=
            "$classpath: $coordinates resolved $fileName with sha256 $resolvedSha, which no file " +
              "in $coordinateDir matches"
          return@forEach
        }
        reportText.appendLine("$classpath -> $coordinates -> $resolvedSha -> $match")
      }

    presenceRequiredClasspaths.get().forEach { classpath ->
      val seen = seenPerClasspath[classpath] ?: emptySet()
      // A Kotlin Multiplatform root module redirects to its target publication, so pizco-core
      // arrives on an Android classpath as pizco-core-android and nothing else: the suffix is
      // matched exactly so a stray target publication cannot stand in for the Android one.
      val missing =
        requiredModules.get().filterNot { required ->
          seen.any { it == required || it == "$required-android" }
        }
      if (missing.isNotEmpty()) {
        failures += "$classpath: no $pizcoGroup artifact for ${missing.sorted().joinToString(", ")}"
      }
    }

    report.get().asFile.apply {
      parentFile.mkdirs()
      writeText(reportText.toString())
    }

    if (failures.isNotEmpty()) {
      throw GradleException(
        failures.joinToString(
          separator = "\n  - ",
          prefix = "Pizco is not resolved from the evidence repository:\n  - ",
        )
      )
    }
  }

  private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { stream ->
      val buffer = ByteArray(1 shl 16)
      while (true) {
        val read = stream.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  private companion object {
    const val pizcoGroup = "es.wiyarmir.pizco"
  }
}

tasks.register<VerifyPizcoResolution>("verifyPizcoResolution") {
  group = "verification"
  description = "Fails unless every Pizco dependency resolves from the evidence Maven repository."
  componentLines.set(
    verifiedClasspaths
      .map { componentLines(it) }
      .reduce { left, right -> left.zip(right) { a, b -> a + b } }
  )
  evidenceMode.set(pizcoEvidenceMode)
  evidenceRepo.set(pizcoRepoPath)
  expectedVersion.set(pizcoVersion)
  requiredModules.set(setOf("pizco-core", "pizco-model-http", "pizco-model-llama"))
  presenceRequiredClasspaths.set(verifiedClasspaths - "debugAndroidTestRuntimeClasspath")
  evidenceFiles.from(
    if (pizcoEvidenceMode) fileTree(File(pizcoRepoPath, pizcoGroup.replace('.', '/'))) else files()
  )
  report.set(layout.buildDirectory.file("pizco-resolution.txt"))
}
