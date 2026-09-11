plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

kotlin { jvmToolchain(21) }

dependencies { testImplementation(kotlin("test")) }

tasks.test { useJUnitPlatform() }
