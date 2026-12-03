import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
  alias(libs.plugins.kotlin.multiplatform)
  // The facade owns the `@Serializable` DTOs the host adapters exchange as JSON text
  // (`HostModelRequest`); core's `ModelRequest` is not serializable.
  alias(libs.plugins.kotlin.serialization)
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
      binaryOption("bundleShortVersionString", providers.gradleProperty("pizcoVersion").get())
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
      // The shared llama.cpp action protocol, exported through `LlamaBridge` as two deliberate
      // header additions (design §3.3). Common code only: no native engine is in this framework.
      implementation(project(":pizco-model-llama"))
      implementation(libs.ktor.client.darwin)
    }
    appleTest.dependencies {
      implementation(kotlin("test"))
      // Test-only: `ScriptedModelAdapter` drives a real core `Session` through the facade's tool
      // adapter. It also brings `kotlinx-coroutines-test` (its own `api` dependency), which the
      // cancellation tests need. Nothing here reaches `appleMain` or the framework.
      implementation(project(":pizco-testing"))
    }
  }
}

// A resolvable configuration rather than a reach into the other project's source sets: the tool is
// consumed as a published runtime classpath, so the two modules stay decoupled.
val headerCheckTool =
  configurations.create("headerCheckTool") {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
      attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
      attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
      attribute(
        LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
        objects.named(LibraryElements::class.java, LibraryElements.JAR),
      )
    }
  }

dependencies { headerCheckTool(project(":tools:apple-header-check")) }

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

    inputs.file(header).withPropertyName("header").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
      .file(allowList)
      .withPropertyName("allowList")
      .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(report)

    classpath = headerCheckTool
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
