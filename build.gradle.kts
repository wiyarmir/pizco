plugins {
  alias(libs.plugins.kotlin.multiplatform) apply false
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.android.kmp.library) apply false
  alias(libs.plugins.ktfmt)
}

allprojects {
  group = providers.gradleProperty("pizcoGroup").get()
  version = providers.gradleProperty("pizcoVersion").get()

  // Reproducible archives (P-2): a staging run and the GitHub Packages publication of the same
  // build carry byte-identical jars, sources jars and AARs.
  tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
  }
}

// POM metadata and the `GitHubPackages` repository for the published modules: exactly the projects
// that set `extra["pizcoPomDescription"]` (pizco-core, pizco-model-http, pizco-testing,
// shared-domain). `pizco-model-llama` sets none and never gets the repository. The module scripts
// set the description after `maven-publish` has applied, so it is read in `afterEvaluate`.
subprojects {
  plugins.withId("maven-publish") {
    afterEvaluate {
      val pomDescription =
        extra.properties["pizcoPomDescription"] as String? ?: return@afterEvaluate
      extensions.configure<PublishingExtension> {
        publications.withType<MavenPublication>().configureEach {
          val publication = this
          pom {
            name.set(provider { publication.artifactId })
            description.set(pomDescription)
            url.set("https://github.com/wiyarmir/pizco")
            licenses {
              license {
                name.set("Apache-2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
              }
            }
            scm {
              url.set("https://github.com/wiyarmir/pizco")
              connection.set("scm:git:https://github.com/wiyarmir/pizco.git")
            }
          }
        }
        repositories {
          maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/wiyarmir/pizco")
            // Absent credentials configure to null: only a publish to this repository needs them.
            credentials {
              username =
                providers
                  .environmentVariable("PIZCO_PACKAGES_USER")
                  .orElse(providers.environmentVariable("GITHUB_ACTOR"))
                  .orNull
              password =
                providers
                  .environmentVariable("PIZCO_PACKAGES_TOKEN")
                  .orElse(providers.environmentVariable("GITHUB_TOKEN"))
                  .orNull
            }
          }
        }
      }
    }
  }
}

ktfmt { googleStyle() }
