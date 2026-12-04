import java.util.Properties

pluginManagement {
  repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

// Three modes, chosen here:
// - evidence (-PpizcoRepo=<path or url>, build.sh): published artifacts from that repository
//   alone. build.sh names the staging directory for the main run and, for the :remote provenance
//   run, serves it on loopback HTTP, because Gradle uses file-repository artifacts in place and
//   only a downloaded file lands in the cache the provenance check walks (R-473, pre-flight F-5;
//   R-479).
//   Plain HTTP is allowed for that loopback URL and no other;
// - remote (-PpizcoRemote=true -PpizcoVersion=<v>, remote.sh): published artifacts from GitHub
//   Packages alone, with credentials from PIZCO_PACKAGES_USER/PIZCO_PACKAGES_TOKEN, falling back to
//   GITHUB_ACTOR/GITHUB_TOKEN. It refuses to run with the configuration cache on (see below);
// - composite (neither): the consumer iterates against the library build itself via an included
//   build.
// mavenLocal() is never added: evidence must come from the chosen repository alone.
val pizcoRepo: String? = providers.gradleProperty("pizcoRepo").orNull

val pizcoRemote: Boolean = providers.gradleProperty("pizcoRemote").orNull == "true"

// Remote mode reads the package credentials below; a configuration cache entry would store them on
// disk, so the cache must be off for it (R-476).
if (pizcoRemote && gradle.startParameter.isConfigurationCacheRequested) {
  error(
    "-PpizcoRemote=true reads the GitHub Packages credentials, which the configuration cache " +
      "would store on disk; pass --no-configuration-cache (remote.sh does)"
  )
}

if (pizcoRemote && pizcoRepo != null) {
  error("-PpizcoRemote=true and -PpizcoRepo are two different sources for Pizco; pass one")
}

fun env(name: String): String? =
  providers.environmentVariable(name).orNull?.takeIf { it.isNotEmpty() }

// One version number for the whole project. In remote mode it is the release under test, stated by
// the caller; otherwise it is read from the library build's gradle.properties.
val pizcoVersion: String =
  if (pizcoRemote) {
    providers.gradleProperty("pizcoVersion").orNull
      ?: error("-PpizcoRemote=true needs -PpizcoVersion=<release version>")
  } else {
    Properties()
      .apply { file("../../gradle.properties").inputStream().use { load(it) } }
      .getProperty("pizcoVersion") ?: error("pizcoVersion is missing from ../../gradle.properties")
  }

gradle.beforeProject {
  extra["pizcoVersion"] = pizcoVersion
  extra["pizcoEvidenceMode"] = (pizcoRepo != null)
  extra["pizcoRepoPath"] = pizcoRepo ?: ""
}

dependencyResolutionManagement {
  versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
  if (pizcoRepo != null || pizcoRemote) {
    repositories {
      // exclusiveContent, not content { includeGroup(...) }: includeGroup only says this repository
      // may serve the group, leaving google() and mavenCentral() free to serve it too. Exclusive
      // content is what makes the chosen repository the only possible source for Pizco, and Pizco
      // the only thing asked of it.
      exclusiveContent {
        forRepository {
          if (pizcoRepo != null) {
            maven {
              name = "evidence"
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

if (pizcoRepo == null && !pizcoRemote) {
  includeBuild("../..")
}

rootProject.name = "pizco-android-example"

include(":app")

// The black-box process-death test (design §5). Its own application id, so `am kill` on the
// example app cannot kill the test that is killing it.
include(":deathtest")

// The remote consumer (P-5): the published core, HTTP adapter and dinner domain, without the
// embedded engine.
include(":remote")

// The performance instrumentation (P-14): a com.android.test module over :app's benchmark build.
include(":perf")

// The paired size probes (P-15): flavors `bare` and `pizco` of one application, measured by
// examples/size.sh.
include(":sizeprobe")
