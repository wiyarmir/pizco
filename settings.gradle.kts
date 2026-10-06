pluginManagement {
  repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "pizco"

include(
  ":pizco-core",
  ":pizco-testing",
  ":pizco-model-http",
  ":pizco-model-llama",
  ":examples:shared-domain",
  ":evaluation",
  ":pizco-interop-apple",
  ":tools:apple-header-check",
  ":spikes:swift-probe:kotlin",
)
