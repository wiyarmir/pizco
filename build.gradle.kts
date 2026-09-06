plugins {
  alias(libs.plugins.kotlin.multiplatform) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.android.kmp.library) apply false
  alias(libs.plugins.ktfmt)
}

allprojects {
  group = "es.wiyarmir.pizca"
  version = "0.1.0-SNAPSHOT"
}

ktfmt { googleStyle() }
