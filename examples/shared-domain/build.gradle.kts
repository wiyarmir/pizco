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
  "Example only: the dinner-planner reference feature used by Pizco's consumers and evaluation. No independent API stability promise."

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
    namespace = "es.wiyarmir.pizco.examples.dinner"
    compileSdk = 36
    minSdk = 26
    withHostTestBuilder {}
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
  }
  iosArm64()
  iosSimulatorArm64()
  js(IR) {
    nodejs()
    browser { testTask { useKarma { useChromeHeadless() } } }
  }

  sourceSets {
    commonMain.dependencies { api(project(":pizco-core")) }
    commonTest.dependencies {
      implementation(project(":pizco-testing"))
      implementation(kotlin("test"))
      implementation(libs.kotlinx.coroutines.test)
    }
  }
}
