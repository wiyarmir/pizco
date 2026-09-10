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
  ":examples:shared-domain",
  ":evaluation",
  ":spikes:swift-probe:kotlin",
)
