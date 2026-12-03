import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

/**
 * The remote consumer (P-5): an application that depends only on what GitHub Packages publishes —
 * the core runtime, the HTTP adapter and the dinner domain, with the scripted test support for its
 * tests — and never on `pizco-model-llama`, which is not published. It holds no embedded code.
 */
val pizcoVersion = project.extra["pizcoVersion"] as String

android {
  namespace = "es.wiyarmir.pizco.example.remote"
  compileSdk = 36

  defaultConfig {
    applicationId = "es.wiyarmir.pizco.example.remote"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = pizcoVersion
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  // The api34 managed device is declared once for the whole build, in the root build file.

  // The scripted dinner cases are written once in src/sharedTest and run by both test source sets
  // (R-473, pre-flight F-18b), as :app does.
  sourceSets {
    getByName("test") { kotlin.srcDir("src/sharedTest/kotlin") }
    getByName("androidTest") { kotlin.srcDir("src/sharedTest/kotlin") }
  }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
  implementation("es.wiyarmir.pizco:pizco-core:$pizcoVersion")
  implementation("es.wiyarmir.pizco:pizco-model-http:$pizcoVersion")
  implementation("es.wiyarmir.pizco:shared-domain:$pizcoVersion")
  // pizco-model-http exposes Ktor's client API; the host chooses the engine.
  implementation(libs.ktor.client.okhttp)
  implementation(libs.kotlinx.coroutines.core)

  // test-junit, not test: AGP's built-in Kotlin support does not run the Kotlin Gradle plugin's
  // test-framework selection, so the plain kotlin-test jar has no actual for kotlin.test.Test.
  testImplementation("es.wiyarmir.pizco:pizco-testing:$pizcoVersion")
  testImplementation(kotlin("test-junit"))
  testImplementation(libs.kotlinx.coroutines.test)

  androidTestImplementation("es.wiyarmir.pizco:pizco-testing:$pizcoVersion")
  androidTestImplementation(kotlin("test-junit"))
  androidTestImplementation(libs.kotlinx.coroutines.test)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.ext.junit)
}
