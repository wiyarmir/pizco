import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.android.kmp.library)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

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
  js(IR) { nodejs() }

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
