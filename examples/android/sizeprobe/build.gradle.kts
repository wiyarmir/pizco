import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

val pizcoVersion = project.extra["pizcoVersion"] as String

/**
 * The paired size probes (P-15). Two flavors of one application, identical in everything but the
 * Pizco dependencies and the one source file that reaches the runtime:
 * - `bare`: [Probe][es.wiyarmir.pizco.sizeprobe.Probe] and a `reach` that does nothing;
 * - `pizco`: the same activity, `pizco-core`, `pizco-model-http`, `pizco-model-llama`, Ktor's
 *   OkHttp engine (the HTTP adapter needs a host-chosen engine, the one `:app` uses), and a `reach`
 *   that builds a `Session` over an `OpenAiChatAdapter` and over a `LlamaAdapter`, so R8 keeps what
 *   a host reaches.
 *
 * The `benchmark` build type is `:app`'s, except signing: release, R8 on, not debuggable,
 * profileable. Its keep rules are the default optimize file and `proguard-sizeprobe.pro`, which
 * holds no Pizco keep rule, so R8 keeps only what the code reaches and what the libraries' own
 * consumer rules keep. No weights are bundled: a model path is an intent extra.
 *
 * `examples/size.sh` builds both, compares the recorded settings and writes the figures.
 */
android {
  namespace = "es.wiyarmir.pizco.sizeprobe"
  compileSdk = 36

  defaultConfig {
    applicationId = "es.wiyarmir.pizco.sizeprobe"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = pizcoVersion
  }

  flavorDimensions += "runtime"
  productFlavors {
    create("bare") {
      dimension = "runtime"
      applicationIdSuffix = ".bare"
    }
    create("pizco") {
      dimension = "runtime"
      applicationIdSuffix = ".pizco"
    }
  }

  buildTypes {
    create("benchmark") {
      initWith(getByName("release"))
      isMinifyEnabled = true
      isDebuggable = false
      isProfileable = true
      matchingFallbacks += "release"
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-sizeprobe.pro",
      )
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
  "pizcoImplementation"("es.wiyarmir.pizco:pizco-core:$pizcoVersion")
  "pizcoImplementation"("es.wiyarmir.pizco:pizco-model-http:$pizcoVersion")
  "pizcoImplementation"("es.wiyarmir.pizco:pizco-model-llama:$pizcoVersion")
  "pizcoImplementation"(libs.ktor.client.okhttp)
}

// ---------------------------------------------------------------------------------------------
// The paired settings examples/size.sh compares and records.
// ---------------------------------------------------------------------------------------------

/**
 * Writes one variant's merged build flags and its resolved runtime modules. size.sh fails unless
 * the two flavors' flags agree in everything but their names and application ids, and lists the
 * modules only the `pizco` flavor resolves as the contributors to the delta.
 */
abstract class WriteSizeSettings : DefaultTask() {
  @get:Input abstract val flags: MapProperty<String, String>

  @get:Input abstract val modules: ListProperty<String>

  @get:OutputFile abstract val settings: RegularFileProperty

  @get:OutputFile abstract val moduleList: RegularFileProperty

  @TaskAction
  fun write() {
    settings
      .get()
      .asFile
      .writeText(flags.get().entries.joinToString("") { "${it.key}=${it.value}\n" })
    moduleList.get().asFile.writeText(modules.get().joinToString("") { "$it\n" })
  }
}

val benchmarkType = android.buildTypes.getByName("benchmark")

androidComponents {
  onVariants(selector().withBuildType("benchmark")) { variant ->
    val name = variant.name.replaceFirstChar { it.uppercase() }
    val runtime =
      variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map { root ->
        val seen = mutableSetOf<ResolvedComponentResult>()
        val out = sortedSetOf<String>()
        fun walk(component: ResolvedComponentResult) {
          if (!seen.add(component)) return
          val id = component.id
          if (id is ModuleComponentIdentifier) out += "${id.group}:${id.module}:${id.version}"
          component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach {
            walk(it.selected)
          }
        }
        walk(root)
        out.toList()
      }
    tasks.register<WriteSizeSettings>("write${name}SizeSettings") {
      flags.put("variant", variant.name)
      flags.put("buildType", variant.buildType.orEmpty())
      flags.put("applicationId", variant.applicationId)
      flags.put("namespace", variant.namespace)
      flags.put("minSdk", variant.minSdk.apiLevel.toString())
      flags.put("targetSdk", variant.targetSdk.apiLevel.toString())
      flags.put("minifyEnabled", variant.isMinifyEnabled.toString())
      flags.put("shrinkResources", variant.shrinkResources.toString())
      flags.put("debuggable", variant.debuggable.toString())
      flags.put("profileable", benchmarkType.isProfileable.toString())
      flags.put("jniDebuggable", benchmarkType.isJniDebuggable.toString())
      flags.put(
        "jniLibs.useLegacyPackaging",
        variant.packaging.jniLibs.useLegacyPackaging.map { it.toString() }.orElse("unset"),
      )
      flags.put(
        "proguardFiles",
        variant.proguardFiles.map { files -> files.joinToString(",") { it.asFile.name } },
      )
      flags.put("signingConfig", benchmarkType.signingConfig?.name ?: "none")
      modules.set(runtime)
      settings.set(layout.buildDirectory.file("outputs/size/${variant.name}-settings.txt"))
      moduleList.set(layout.buildDirectory.file("outputs/size/${variant.name}-modules.txt"))
    }
  }
}
