import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

val xcf = XCFramework("Pizco")

kotlin {
  explicitApi()
  // Apple only: this module exists to be packaged as an XCFramework. No jvm, android or js target.
  listOf(iosArm64(), iosSimulatorArm64(), macosArm64()).forEach { target ->
    target.binaries.framework("Pizco", listOf(NativeBuildType.RELEASE)) {
      baseName = "Pizco"
      isStatic = true
      xcf.add(this)
      binaryOption("bundleId", "es.wiyarmir.pizco")
      binaryOption("bundleShortVersionString", "0.1.0")
      // Deployment targets iOS 17.0 / macOS 14.0 (spec §1). Kotlin/Native has no DSL for these;
      // the linker reads them from the Konan properties, which this override replaces.
      freeCompilerArgs +=
        listOf(
          "-Xoverride-konan-properties=osVersionMin.ios_arm64=17.0;" +
            "osVersionMin.ios_simulator_arm64=17.0;osVersionMin.macos_arm64=14.0"
        )
    }
  }

  sourceSets {
    appleMain.dependencies {
      // `implementation`, never `api`: nothing but this module may reach the generated header.
      implementation(project(":pizco-core"))
      implementation(project(":pizco-model-http"))
      implementation(libs.ktor.client.darwin)
    }
    appleTest.dependencies { implementation(kotlin("test")) }
  }
}

val headerCheckTool = project(":tools:apple-header-check")

val headerCheck =
  tasks.register<JavaExec>("headerCheck") {
    group = "verification"
    description = "Checks the generated Objective-C header against exported-symbols.txt."

    val framework = kotlin.macosArm64().binaries.getFramework("Pizco", NativeBuildType.RELEASE)
    dependsOn(framework.linkTaskProvider)

    val header =
      framework.linkTaskProvider.map {
        it.destinationDirectory.file("Pizco.framework/Headers/Pizco.h").get().asFile
      }
    val allowList = layout.projectDirectory.file("exported-symbols.txt")
    val report = layout.buildDirectory.file("reports/header-check.txt")

    inputs.file(header).withPropertyName("header")
    inputs
      .file(allowList)
      .withPropertyName("allowList")
      .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(report)

    classpath = headerCheckTool.extensions.getByType<SourceSetContainer>()["main"].runtimeClasspath
    mainClass.set("es.wiyarmir.pizco.tools.headercheck.MainKt")
    argumentProviders.add { listOf(header.get().path, allowList.asFile.path) }

    doFirst {
      val file = report.get().asFile
      file.parentFile.mkdirs()
      val sink = file.outputStream()
      // The findings must land in the report and on the console: the task fails on violations,
      // and a maintainer should read them without opening a file.
      standardOutput =
        object : java.io.OutputStream() {
          override fun write(b: Int) {
            sink.write(b)
            System.out.write(b)
          }

          override fun flush() {
            sink.flush()
            System.out.flush()
          }

          override fun close() {
            sink.close()
          }
        }
    }
  }

tasks.named("check") { dependsOn(headerCheck) }
