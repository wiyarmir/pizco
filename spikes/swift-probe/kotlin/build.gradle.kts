plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

kotlin {
  // No `explicitApi()`: this is a spike, not a published module. Every declaration here is public
  // by intent (it exists to be seen from Swift), so the strict-mode ceremony would add nothing.
  listOf(macosArm64(), iosSimulatorArm64()).forEach { target ->
    target.binaries.framework("PizcoProbe") {
      isStatic = true
      // Exported so the direct API lands in the generated Objective-C header: a symbol missing
      // from PizcoProbe.h must be a Kotlin/Native export limitation, never a build oversight.
      export(project(":pizco-core"))
      export(project(":pizco-testing"))
      // Transitive API types of the exported modules (`Either` in `Session.open()`, `Flow` in
      // `Session.snapshots`) only reach the header if their own modules are exported too.
      export(libs.arrow.core)
      export(libs.kotlinx.coroutines.core)
    }
  }

  sourceSets {
    commonMain.dependencies {
      api(project(":pizco-core"))
      api(project(":pizco-testing"))
      api(project.dependencies.platform(libs.arrow.stack))
      api(libs.arrow.core)
      api(libs.kotlinx.coroutines.core)
    }
  }
}
