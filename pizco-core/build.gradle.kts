import java.util.Properties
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
  "Pizco runtime core: sessions, tools, policies and the model-adapter contract."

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

// Generates `PIZCO_VERSION` from `pizcoVersion` (R-127). A Sync registered as a commonMain source
// directory, so every compilation and `sourcesJar` depend on it.
val generatePizcoVersion =
  tasks.register<Sync>("generatePizcoVersion") {
    val pizcoVersion = providers.gradleProperty("pizcoVersion").get()
    inputs.property("version", pizcoVersion)
    from("src/versionTemplate")
    into(layout.buildDirectory.dir("generated/pizcoVersion"))
    expand("version" to pizcoVersion)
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
    commonMain { kotlin.srcDir(generatePizcoVersion) }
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

// Read independently of the generator, so the test proves the generated constant.
tasks
  .withType<Test>()
  .matching { it.name == "jvmTest" }
  .configureEach {
    val gradlePropertiesFile = rootProject.file("gradle.properties")
    inputs.file(gradlePropertiesFile)
    systemProperty(
      "pizco.gradlePropertiesVersion",
      Properties()
        .apply { gradlePropertiesFile.reader().use { load(it) } }
        .getProperty("pizcoVersion"),
    )
  }
