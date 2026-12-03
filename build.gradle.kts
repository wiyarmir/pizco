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
}

ktfmt { googleStyle() }
