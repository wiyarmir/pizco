import com.android.build.api.attributes.BuildTypeAttr
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.Usage
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

/**
 * The black-box process-death test (design §5).
 *
 * It is an **application** module with an application id of its own, not an `androidTest` source
 * set of `:app`, for one reason: `am kill es.wiyarmir.pizco.example` must not kill the test that
 * runs it. Instrumentation in `:app` lives in the target app's own process group and would die with
 * it. The application this module ships is empty — nothing here is ever launched — and only its
 * instrumentation runs, driving the installed example app through UI Automator.
 *
 * It therefore depends on nothing of the app's: it reaches the app through `am start`, resource ids
 * and `run-as`, exactly as an outside observer would. Values it has to agree with the app about
 * (the extras' names, the scripted item, the request id) are duplicated here deliberately — a
 * compile-time dependency on the app's debug source set would let a rename pass unnoticed by the
 * very test that is supposed to see the app from outside.
 */
android {
  namespace = "es.wiyarmir.pizco.deathtest"
  compileSdk = 36

  defaultConfig {
    applicationId = "es.wiyarmir.pizco.deathtest"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = project.extra["pizcoVersion"] as String
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  // The api34 managed device is declared once for the whole build, in the root build file.
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

/**
 * The example app's debug APK, as a file.
 *
 * The app cannot be this module's *target* package: `am instrument` runs an instrumentation inside
 * its target package's process, so a `targetProjectPath` of `:app` would put this test in the very
 * process it kills. It is therefore installed as an extra APK instead, through AGP's
 * `androidTestUtil` configuration, and the APK is asked for by artifact type so that the ambiguity
 * between the app's debug and release runtime variants is resolved here rather than guessed.
 */
val exampleAppApk: Configuration by configurations.creating {
  isCanBeConsumed = false
  isCanBeResolved = true
  attributes {
    attribute(BuildTypeAttr.ATTRIBUTE, objects.named(BuildTypeAttr::class.java, "debug"))
    attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
    attribute(Attribute.of("artifactType", String::class.java), "apk")
  }
}

dependencies {
  // Non-transitive: only the app's own APK is wanted. The app's runtime dependencies are ordinary
  // jars and aars, and asking for them as APKs resolves nothing.
  exampleAppApk(project(":app")) { isTransitive = false }
  // The `apk` artifact of an application project is the *directory* the packaging task writes
  // into, so the APK inside it is what `androidTestUtil` is given. The provider keeps the task
  // dependency on `:app:packageDebug` and keeps the lookup lazy, as the configuration cache needs.
  androidTestUtil(
    files(
      exampleAppApk.elements.map { locations ->
        locations.flatMap { location ->
          location.asFile.walkTopDown().filter { it.extension == "apk" }.toList()
        }
      }
    )
  )

  androidTestImplementation(kotlin("test-junit"))
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.rules)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.uiautomator)
}
