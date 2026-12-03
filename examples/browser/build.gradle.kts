import java.io.File
import java.security.MessageDigest
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult

plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

val pizcoVersion = project.extra["pizcoVersion"] as String
val pizcoEvidenceMode = project.extra["pizcoEvidenceMode"] as Boolean
val pizcoRepoPath = project.extra["pizcoRepoPath"] as String

// The consumer test compares the resolved artifact with `pizcoVersion`; the expectation is
// generated from the property so no literal is kept here.
val generateExpectedVersion =
  tasks.register<Sync>("generateExpectedVersion") {
    inputs.property("version", pizcoVersion)
    from("src/versionTemplate")
    into(layout.buildDirectory.dir("generated/expectedVersion"))
    expand("version" to pizcoVersion)
  }

kotlin {
  js(IR) {
    browser {
      commonWebpackConfig { outputFileName = "pizco-browser-example.js" }
      testTask { useKarma { useChromeHeadless() } }
    }
    binaries.executable()
  }
  sourceSets {
    jsMain.dependencies {
      implementation("es.wiyarmir.pizco:pizco-core:$pizcoVersion")
      implementation("es.wiyarmir.pizco:pizco-model-http:$pizcoVersion")
      implementation("es.wiyarmir.pizco:pizco-testing:$pizcoVersion")
      implementation("es.wiyarmir.pizco:shared-domain:$pizcoVersion")
      implementation(libs.ktor.client.js)
      implementation(libs.kotlinx.coroutines.core)
      implementation(libs.kotlinx.serialization.json)
      implementation(kotlin("dom-api-compat"))
    }
    jsTest { kotlin.srcDir(generateExpectedVersion) }
    jsTest.dependencies {
      implementation(kotlin("test"))
      implementation(libs.kotlinx.coroutines.test)
    }
  }
}

// ---------------------------------------------------------------------------
// verifyPizcoResolution
// ---------------------------------------------------------------------------

val pizcoGroup = "es.wiyarmir.pizco"

val verifiedClasspaths =
  listOf(
    "jsCompileClasspath",
    "jsRuntimeClasspath",
    "jsTestCompileClasspath",
    "jsTestRuntimeClasspath",
  )

/**
 * Every Pizco component seen on one classpath, encoded as a line so the task's inputs stay
 * serializable for the configuration cache. `MODULE` lines carry the resolved artifact file;
 * `PROJECT` lines mark a component that an included build substituted, which is a failure.
 */
fun componentLines(configurationName: String): Provider<List<String>> {
  // A local copy: a lambda that reads the script-level val captures the script object, which the
  // configuration cache cannot serialize.
  val group = pizcoGroup
  val substitutions =
    configurations.named(configurationName).flatMap { configuration ->
      configuration.incoming.resolutionResult.rootComponent.map { root ->
        val seen = mutableSetOf<ResolvedComponentResult>()
        val out = mutableListOf<String>()
        fun walk(component: ResolvedComponentResult) {
          if (!seen.add(component)) return
          val id = component.id
          if (id is ProjectComponentIdentifier && component.moduleVersion?.group == group) {
            out += "PROJECT|$configurationName|${component.moduleVersion}|${id.displayName}"
          }
          component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach {
            walk(it.selected)
          }
        }
        walk(root)
        out.sorted()
      }
    }
  // An artifact view, not incoming.artifacts: it is restricted to Pizco's module components and
  // asks for artifactType "klib", which yields the published Kotlin/JS library untouched, the file
  // the checksum below is compared against. The component filter also keeps this view empty
  // (rather than failing) when an included build substitutes projects. A Pizco module that reached
  // a JS classpath as anything other than a klib would carry no "klib" artifact at all, and the
  // presence check below is what would catch it.
  val artifactType = Attribute.of("artifactType", String::class.java)
  val modules =
    configurations.named(configurationName).flatMap { configuration ->
      configuration.incoming
        .artifactView {
          componentFilter { it is ModuleComponentIdentifier && it.group == group }
          attributes { attribute(artifactType, "klib") }
        }
        .artifacts
        .resolvedArtifacts
        .map { artifacts ->
          artifacts
            .mapNotNull { artifact ->
              val id = artifact.id.componentIdentifier
              if (id is ModuleComponentIdentifier && id.group == group) {
                "MODULE|$configurationName|${id.group}:${id.module}:${id.version}|" +
                  "${artifact.file.name}|${artifact.file.absolutePath}"
              } else null
            }
            .sorted()
        }
    }
  return substitutions.zip(modules) { a, b -> a + b }
}

abstract class VerifyPizcoResolution : DefaultTask() {
  @get:Input abstract val componentLines: ListProperty<String>

  @get:Input abstract val evidenceMode: Property<Boolean>

  @get:Input abstract val evidenceRepo: Property<String>

  @get:Input abstract val expectedVersion: Property<String>

  @get:Input abstract val requiredModules: SetProperty<String>

  /** Classpaths on which every required Pizco module must appear as a resolved artifact. */
  @get:Input abstract val presenceRequiredClasspaths: ListProperty<String>

  /**
   * The evidence repository's Pizco directories. Declared as inputs so that tampering with a
   * published artifact — the very thing the checksums below assert against — re-runs the task
   * instead of being skipped as up to date.
   */
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val evidenceFiles: ConfigurableFileCollection

  @get:OutputFile abstract val report: RegularFileProperty

  @TaskAction
  fun verify() {
    val failures = mutableListOf<String>()
    val lines = componentLines.get()

    if (!evidenceMode.get()) {
      failures +=
        "the build was configured without -PpizcoRepo, so the library build is included and its " +
          "projects substitute the es.wiyarmir.pizco coordinates; evidence requires resolution " +
          "from a published Maven repository"
    }

    lines
      .filter { it.startsWith("PROJECT|") }
      .forEach { line ->
        val parts = line.split('|')
        failures +=
          "${parts[1]}: ${parts[2]} resolved to ${parts[3]} (an included-build substitution)"
      }

    val repoRoot = File(evidenceRepo.get())
    val version = expectedVersion.get()
    val reportText = StringBuilder()
    reportText.appendLine("pizco resolution report")
    reportText.appendLine("evidence repository: ${repoRoot.absolutePath}")
    reportText.appendLine("expected version: $version")
    reportText.appendLine()

    val seenPerClasspath = mutableMapOf<String, MutableSet<String>>()
    lines
      .filter { it.startsWith("MODULE|") }
      .forEach { line ->
        val (_, classpath, coordinates, fileName, path) = line.split('|', limit = 5)
        val (group, module, resolvedVersion) = coordinates.split(':')
        seenPerClasspath.getOrPut(classpath) { mutableSetOf() } += module
        if (resolvedVersion != version) {
          failures += "$classpath: $coordinates is not at the expected version $version"
        }
        // Proof of provenance: the bytes Gradle resolved are byte-identical to a file the evidence
        // repository holds under the coordinate's own layout directory. Gradle caches modules under
        // ~/.gradle/caches/modules-2 and may rename them, so neither the resolved path nor the
        // resolved file name proves anything; the checksum does.
        val resolvedSha = sha256(File(path))
        val coordinateDir =
          repoRoot.resolve(group.replace('.', '/')).resolve(module).resolve(resolvedVersion)
        if (!coordinateDir.isDirectory) {
          failures +=
            "$classpath: $coordinates resolved $fileName, but $coordinateDir does not exist"
          return@forEach
        }
        val match =
          coordinateDir.listFiles().orEmpty().firstOrNull {
            it.isFile && it.length() == File(path).length() && sha256(it) == resolvedSha
          }
        if (match == null) {
          failures +=
            "$classpath: $coordinates resolved $fileName with sha256 $resolvedSha, which no file " +
              "in $coordinateDir matches"
          return@forEach
        }
        reportText.appendLine("$classpath -> $coordinates -> $resolvedSha -> $match")
      }

    presenceRequiredClasspaths.get().forEach { classpath ->
      val seen = seenPerClasspath[classpath] ?: emptySet()
      // A Kotlin Multiplatform root module redirects to its target publication, so pizco-core
      // arrives on a JS classpath as pizco-core-js and nothing else: the suffix is matched exactly
      // so a stray target publication cannot stand in for the JS one.
      val missing =
        requiredModules.get().filterNot { required ->
          seen.any { it == required || it == "$required-js" }
        }
      if (missing.isNotEmpty()) {
        failures += "$classpath: no $pizcoGroup artifact for ${missing.sorted().joinToString(", ")}"
      }
    }

    report.get().asFile.apply {
      parentFile.mkdirs()
      writeText(reportText.toString())
    }

    if (failures.isNotEmpty()) {
      throw GradleException(
        failures.joinToString(
          separator = "\n  - ",
          prefix = "Pizco is not resolved from the evidence repository:\n  - ",
        )
      )
    }
  }

  private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { stream ->
      val buffer = ByteArray(1 shl 16)
      while (true) {
        val read = stream.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  private companion object {
    const val pizcoGroup = "es.wiyarmir.pizco"
  }
}

tasks.register<VerifyPizcoResolution>("verifyPizcoResolution") {
  group = "verification"
  description = "Fails unless every Pizco dependency resolves from the evidence Maven repository."
  componentLines.set(
    verifiedClasspaths
      .map { componentLines(it) }
      .reduce { left, right -> left.zip(right) { a, b -> a + b } }
  )
  evidenceMode.set(pizcoEvidenceMode)
  evidenceRepo.set(pizcoRepoPath)
  expectedVersion.set(pizcoVersion)
  requiredModules.set(setOf("pizco-core", "pizco-model-http", "pizco-testing", "shared-domain"))
  presenceRequiredClasspaths.set(verifiedClasspaths)
  evidenceFiles.from(
    if (pizcoEvidenceMode) fileTree(File(pizcoRepoPath, pizcoGroup.replace('.', '/'))) else files()
  )
  report.set(layout.buildDirectory.file("pizco-resolution.txt"))
}
