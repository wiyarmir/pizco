import java.util.Properties

pluginManagement {
  repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

// One version number for the whole project: read it from the library build's gradle.properties.
val pizcoVersion =
  Properties()
    .apply { file("../../gradle.properties").inputStream().use { load(it) } }
    .getProperty("pizcoVersion") ?: error("pizcoVersion is missing from ../../gradle.properties")

// Evidence mode resolves published artifacts from the repository at -PpizcoRepo; without it the
// consumer iterates against the library build itself via an included build. mavenLocal() is never
// added: evidence must come from the fresh repository alone.
val pizcoRepo: String? = providers.gradleProperty("pizcoRepo").orNull

gradle.beforeProject {
  extra["pizcoVersion"] = pizcoVersion
  extra["pizcoEvidenceMode"] = (pizcoRepo != null)
  extra["pizcoRepoPath"] = pizcoRepo ?: ""
}

dependencyResolutionManagement {
  versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
  if (pizcoRepo != null) {
    repositories {
      // exclusiveContent, not content { includeGroup(...) }: includeGroup only says this repository
      // may serve the group, leaving google() and mavenCentral() free to serve it too. Exclusive
      // content is what makes the evidence repository the only possible source for Pizco.
      exclusiveContent {
        forRepository {
          maven {
            name = "evidence"
            url = uri(pizcoRepo)
          }
        }
        filter { includeGroup("es.wiyarmir.pizco") }
      }
      google()
      mavenCentral()
    }
  } else {
    repositories {
      google()
      mavenCentral()
    }
  }
}

if (pizcoRepo == null) {
  includeBuild("../..")
}

rootProject.name = "pizco-android-example"

include(":app")

// The black-box process-death test (design §5). Its own application id, so `am kill` on the
// example app cannot kill the test that is killing it.
include(":deathtest")
