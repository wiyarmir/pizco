pluginManagement {
  repositories {
    mavenCentral()
    gradlePluginPortal()
  }
}

// A standalone consumer of the published artifacts: no included build, no mavenLocal(). Pizco comes
// from exactly one repository, chosen here.
//
// -PpizcoRepo=<url> (local evidence mode, build.sh) names a fresh staging repository. build.sh
// serves it over loopback HTTP rather than as a file: repository, because Gradle uses
// file-repository artifacts in place and only a downloaded file lands in the cache the provenance
// check walks (R-473, pre-flight F-5). Plain HTTP is allowed for that loopback URL and no other.
//
// Without it (registry mode, remote.sh) Pizco comes from GitHub Packages, with credentials from
// PIZCO_PACKAGES_USER/PIZCO_PACKAGES_TOKEN, falling back to GITHUB_ACTOR/GITHUB_TOKEN.
val pizcoRepo: String? = providers.gradleProperty("pizcoRepo").orNull

fun env(name: String): String? =
  providers.environmentVariable(name).orNull?.takeIf { it.isNotEmpty() }

dependencyResolutionManagement {
  versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
  repositories {
    // exclusiveContent, not content { includeGroup(...) }: includeGroup only says this repository
    // may serve the group, leaving mavenCentral() free to serve it too. Exclusive content makes the
    // chosen repository the only possible source for Pizco, and Pizco the only thing asked of it.
    exclusiveContent {
      forRepository {
        if (pizcoRepo != null) {
          maven {
            name = "pizcoStaging"
            url = uri(pizcoRepo)
            isAllowInsecureProtocol = pizcoRepo.startsWith("http://127.0.0.1:")
          }
        } else {
          maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/wiyarmir/pizco")
            credentials {
              val pizcoUser = env("PIZCO_PACKAGES_USER")
              val pizcoToken = env("PIZCO_PACKAGES_TOKEN")
              if (pizcoUser != null && pizcoToken != null) {
                username = pizcoUser
                password = pizcoToken
              } else {
                username = env("GITHUB_ACTOR")
                password = env("GITHUB_TOKEN")
              }
            }
          }
        }
      }
      filter { includeGroup("es.wiyarmir.pizco") }
    }
    mavenCentral()
  }
}

rootProject.name = "pizco-jvm-example"
