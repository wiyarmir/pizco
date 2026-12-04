import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.test)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

/**
 * The performance instrumentation (P-14): a `com.android.test` module whose target is `:app`'s
 * `benchmark` build, the only variant enabled here.
 *
 * Its tests run in the app's own process and call the app's classes, which resolve from the app
 * under test at run time, not from this APK; `app/proguard-benchmark.pro` keeps exactly those
 * (P-20). `examples/android/perf.sh` runs each case as its own `am instrument` invocation, so each
 * record comes from a fresh process.
 */
val pizcoVersion = project.extra["pizcoVersion"] as String

/** The scenario files both device suites load verbatim; EmbeddedPerf runs the first one. */
val deviceScenarios: File = rootDir.resolve("../../evaluation/device-scenarios").canonicalFile

android {
  namespace = "es.wiyarmir.pizco.example.perf"
  compileSdk = 36
  targetProjectPath = ":app"

  defaultConfig {
    minSdk = 26
    targetSdk = 36
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  buildTypes {
    // The app under test is obfuscated, so AGP requires this APK to be shrunk too: it then applies
    // the app's mapping, so the calls below reach the app's classes under their R8 names.
    create("benchmark") {
      isMinifyEnabled = true
      isDebuggable = false
      signingConfig = signingConfigs.getByName("debug")
      matchingFallbacks += "release"
      testProguardFiles("proguard-perf.pro")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

androidComponents { beforeVariants { it.enable = it.buildType == "benchmark" } }

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

/** Copies the shared scenario files into this APK's assets, as `:app` does for its device suite. */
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
    val copy =
      tasks.register<CopyDeviceScenarios>(
        "copy${variant.name.replaceFirstChar { it.uppercase() }}DeviceScenarios"
      ) {
        source.set(deviceScenarios)
      }
    variant.sources.assets?.addGeneratedSourceDirectory(copy, CopyDeviceScenarios::destination)
  }
}

dependencies {
  // ScriptedModelAdapter only. pizco-testing's test-framework dependencies are left out: nothing
  // here uses them, and every class this APK carries that calls into the app widens the boundary
  // app/proguard-benchmark.pro has to keep.
  implementation("es.wiyarmir.pizco:pizco-testing:$pizcoVersion") {
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-test")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-test")
    exclude(group = "app.cash.turbine")
    exclude(group = "io.kotest")
  }
  // Compile only: the engine, its JNI library included, is the app's, and EmbeddedPerf drives the
  // copy in the app under test.
  compileOnly("es.wiyarmir.pizco:pizco-model-llama:$pizcoVersion")
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.androidx.test.runner)
}
