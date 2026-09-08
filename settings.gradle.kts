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

include(":pizco-core", ":pizco-testing", ":examples:shared-domain", ":evaluation")
