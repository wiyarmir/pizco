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
    namespace = "es.wiyarmir.pizco.core"
    compileSdk = 36
    minSdk = 26
    withHostTestBuilder {}
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
  }
  iosArm64()
  iosSimulatorArm64()
  macosArm64()
  js(IR) {
    nodejs()
    browser { testTask { useKarma { useChromeHeadless() } } }
  }

  sourceSets {
    commonMain.dependencies {
      api(libs.kotlinx.coroutines.core)
      api(libs.kotlinx.serialization.json)
      api(project.dependencies.platform(libs.arrow.stack))
      api(libs.arrow.core)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
      implementation(libs.kotlinx.coroutines.test)
    }
  }
}
