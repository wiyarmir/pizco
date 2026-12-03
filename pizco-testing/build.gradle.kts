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
  "Pizco test support: scripted model responses and runtime test fixtures."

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
    namespace = "es.wiyarmir.pizco.testing"
    compileSdk = 36
    minSdk = 26
    withHostTestBuilder {}
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
  }
  iosArm64()
  iosSimulatorArm64()
  macosArm64()
  // The generated-sequence suite runs 200 cases, which overruns Mocha's 2 s default.
  js(IR) {
    nodejs { testTask { useMocha { timeout = "15s" } } }
    browser { testTask { useKarma { useChromeHeadless() } } }
  }

  sourceSets {
    commonMain.dependencies {
      api(project(":pizco-core"))
      api(libs.kotlinx.coroutines.test)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
      implementation(libs.turbine)
      implementation(libs.kotest.property)
    }
  }
}

tasks.withType<Test>().configureEach {
  System.getProperty("PIZCO_SEQUENCE_SEED")?.let { systemProperty("PIZCO_SEQUENCE_SEED", it) }
}
