plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

kotlin { jvmToolchain(21) }

dependencies { testImplementation(kotlin("test")) }

// The fixture suite reads the real `:pizco-interop-apple` allow-list: a copy in test resources
// would drift from the boundary the module ships, and `clean.h` is that module's own header.
val exportedSymbols = layout.settingsDirectory.file("pizco-interop-apple/exported-symbols.txt")

tasks.test {
  useJUnitPlatform()
  inputs
    .file(exportedSymbols)
    .withPropertyName("exportedSymbols")
    .withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("exportedSymbols.file", exportedSymbols.asFile.path)
}
