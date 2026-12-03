import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.android.kmp.library)
  alias(libs.plugins.ktfmt)
  id("maven-publish")
}

ktfmt { googleStyle() }

group = providers.gradleProperty("pizcoGroup").get()

version = providers.gradleProperty("pizcoVersion").get()

extra["pizcoPomDescription"] =
  "Pizco model adapter for OpenAI-compatible chat completions over an injected Ktor client."

publishing {
  repositories {
    maven {
      name = "evidence"
      url =
        uri(
          providers
            .gradleProperty("pizcoEvidenceRepo")
            .orElse(layout.buildDirectory.dir("evidence-repo").map { it.asFile.path })
            .get()
        )
    }
  }
}

kotlin {
  explicitApi()
  jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
  android {
    namespace = "es.wiyarmir.pizco.model.http"
    compileSdk = 36
    minSdk = 26
    withHostTestBuilder {}
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
  }
  iosArm64()
  iosSimulatorArm64()
  macosArm64()
  // The adapter's timing tests sleep on the real clock, which overruns Mocha's 2 s default.
  js(IR) {
    nodejs { testTask { useMocha { timeout = "15s" } } }
    browser { testTask { useKarma { useChromeHeadless() } } }
  }

  sourceSets {
    commonMain.dependencies {
      api(project(":pizco-core"))
      implementation(libs.ktor.client.core)
      implementation(libs.kotlinx.serialization.json)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
      implementation(libs.kotlinx.coroutines.test)
      implementation(libs.ktor.client.mock)
      implementation(project(":pizco-testing"))
    }
    jvmTest.dependencies {
      implementation(libs.ktor.client.cio)
      implementation(libs.ktor.server.core)
      implementation(libs.ktor.server.cio)
    }
  }
}

// The replay suite reads the committed fixtures from the source tree, not from resources: they are
// data a maintainer re-records and reviews as a diff, and the authoring test writes them back here.
tasks.named<Test>("jvmTest") {
  val fixtures = layout.projectDirectory.dir("fixtures")
  // Declared as an input as well as a property: editing a fixture must re-run the replay suite.
  inputs.dir(fixtures).withPropertyName("fixtures").withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("fixtures.dir", fixtures.asFile.path)
}
