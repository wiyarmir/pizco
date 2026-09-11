package es.wiyarmir.pizco.tools.headercheck

/** What went wrong on one line of the generated Objective-C header. */
enum class ViolationKind {
  /** An `@interface`/`@protocol` whose name is not in the allow-list. */
  UNLISTED_TYPE,
  /** A `Pizco…` identifier used in a declaration but absent from the allow-list. */
  UNLISTED_IDENTIFIER,
  /** A generic parameterisation outside the small set the boundary permits. */
  GENERIC_LEAK,
  /** A substring that proves a core, Arrow or Kotlin runtime type reached the boundary. */
  FORBIDDEN_SUBSTRING,
  /** A facade `@interface` inheriting from a Kotlin runtime class other than the two permitted. */
  RUNTIME_SUPERCLASS,
}

/** One finding, reported with enough context to fix it without opening the header. */
data class Violation(val kind: ViolationKind, val line: Int, val detail: String, val text: String) {
  override fun toString(): String = "$kind at line $line: $detail\n    $text"
}

/**
 * Checks the framework's generated header against a reviewed allow-list of exported symbols.
 *
 * The check is deliberately textual: the header is a generated artifact with a stable shape, and a
 * line-oriented reading keeps the failure message pointing at a line a maintainer can read.
 */
object HeaderCheck {

  private val DECLARATION = Regex("""^@(interface|protocol)\s+(\w+)""")
  private val PIZCO_IDENTIFIER = Regex("""\bPizco[A-Z]\w*""")
  private val WHITESPACE = Regex("""\s+""")
  private val ALLOWED_GENERICS =
    listOf(
      Regex("""NSArray<Pizco[A-Z]\w* \*>"""),
      Regex("""NSArray<NSString \*>"""),
      Regex("""id<Pizco[A-Z]\w*>"""),
    )
  /**
   * `PizcoKotlinArray<PizcoSomeKind *>` is permitted on one line shape only: the `values` accessor
   * Kotlin/Native emits for every exported `enum class`. Anywhere else a Kotlin array on the
   * boundary is a leak, so the permission is a property of the whole line, not of the type.
   */
  private val ENUM_VALUES_ACCESSOR =
    Regex("""^\+ \(PizcoKotlinArray<Pizco[A-Z]\w* \*> \*\)values\b""")
  private val ENUM_VALUES_GENERIC = Regex("""PizcoKotlinArray<Pizco[A-Z]\w* \*>""")
  /**
   * `@class A, B<T>, C;` forward-declaration lists. Their angle brackets are the runtime's own
   * generic parameters, not signatures - the same reason declaration lines are skipped. A leaked
   * type in the list is still caught by the identifier rule.
   */
  private val FORWARD_DECLARATION = Regex("""^@class\b""")
  /**
   * `__attribute__((swift_name("…")))` payloads are Swift renames, not types: Kotlin/Native names
   * its own root class `KotlinBase` there even when the ObjC prefix is `Pizco`. Only the payload is
   * blanked, so a leaked type still shows up through its Objective-C identifier.
   */
  private val SWIFT_NAME_PAYLOAD = Regex("""swift_name\("[^"]*"\)""")
  private val FORBIDDEN =
    listOf("Kotlinx_", "Arrow_", "KotlinUnit", "KotlinThrowable", "KotlinBase")
  /**
   * The classes of Kotlin/Native's own exception hierarchy. Any framework that exports a `suspend`
   * function gets them: the completion handler surfaces a Kotlin exception through `NSError`, and
   * cancellation is `KotlinCancellationException`. They are allow-listed under `# runtime`, and the
   * exact member shapes the compiler emits for them ([RUNTIME_THROWABLE_MEMBERS]) are exempt from
   * the `KotlinThrowable` substring rule and the generic rule - but **only inside one of these
   * classes**, tracked through the enclosing `@interface`. The same shape in a facade class is a
   * leak, and so is a facade class inheriting from one of them ([RUNTIME_SUPERCLASS]).
   */
  private val RUNTIME_THROWABLE_CLASSES =
    setOf(
      "PizcoKotlinThrowable",
      "PizcoKotlinException",
      "PizcoKotlinRuntimeException",
      "PizcoKotlinIllegalStateException",
      "PizcoKotlinCancellationException",
    )
  /**
   * The four member lines Kotlin/Native emits verbatim inside those classes, matched whole: an
   * extra parameter, a different type or a different name matches none of them.
   */
  private val RUNTIME_THROWABLE_MEMBERS =
    listOf(
      Regex(
        """^- \(instancetype\)initWithCause:\(PizcoKotlinThrowable \* _Nullable\)cause """ +
          """__attribute__\(\(swift_name\(\)\)\) """ +
          """__attribute__\(\(objc_designated_initializer\)\);$"""
      ),
      Regex(
        """^- \(instancetype\)initWithMessage:\(NSString \* _Nullable\)message """ +
          """cause:\(PizcoKotlinThrowable \* _Nullable\)cause """ +
          """__attribute__\(\(swift_name\(\)\)\) """ +
          """__attribute__\(\(objc_designated_initializer\)\);$"""
      ),
      Regex(
        """^@property \(readonly\) PizcoKotlinThrowable \* _Nullable cause """ +
          """__attribute__\(\(swift_name\(\)\)\);$"""
      ),
      Regex(
        """^- \(PizcoKotlinArray<NSString \*> \*\)getStackTrace """ +
          """__attribute__\(\(swift_name\(\)\)\);$"""
      ),
    )
  /**
   * `@interface X : Y`. A facade class may inherit from `PizcoBase` or from the enum boilerplate
   * `PizcoKotlinEnum<…>` (R-82); inheriting from any other `PizcoKotlin…` runtime class puts that
   * class in the facade's own API, which is what [ViolationKind.RUNTIME_SUPERCLASS] reports.
   */
  private val SUPERCLASS = Regex("""^@interface\s+(\w+)\s*:\s*(Pizco\w+)""")
  private val PERMITTED_RUNTIME_SUPERCLASS = Regex("""^PizcoKotlinEnum$""")

  /** Parses an allow-list file: one symbol per line, blank lines and `#` comment lines ignored. */
  fun parseAllowList(text: String): Set<String> =
    text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()

  fun run(header: String, allowList: Set<String>): List<Violation> {
    val violations = mutableListOf<Violation>()
    /** The `@interface`/`@protocol` the current line belongs to, or null between declarations. */
    var enclosing: String? = null
    header.lineSequence().forEachIndexed { index, raw ->
      val line = index + 1
      val trimmed = raw.trim()
      if (
        trimmed.isEmpty() ||
          trimmed.startsWith("#") ||
          trimmed.startsWith("//") ||
          trimmed.startsWith("/*") ||
          trimmed.startsWith("*")
      ) {
        return@forEachIndexed
      }
      val text = SWIFT_NAME_PAYLOAD.replace(trimmed, "swift_name()")

      if (text == "@end") enclosing = null
      DECLARATION.find(text)?.let { enclosing = it.groupValues[2] }
      val inRuntimeThrowable = enclosing in RUNTIME_THROWABLE_CLASSES
      val runtimeThrowable =
        inRuntimeThrowable &&
          (DECLARATION.containsMatchIn(text) || RUNTIME_THROWABLE_MEMBERS.any { it.matches(text) })
      val forwardDeclaration = FORWARD_DECLARATION.containsMatchIn(text)

      SUPERCLASS.find(text)?.let { match ->
        val (name, superclass) = match.destructured
        if (
          name !in RUNTIME_THROWABLE_CLASSES &&
            superclass.startsWith("PizcoKotlin") &&
            !PERMITTED_RUNTIME_SUPERCLASS.containsMatchIn(superclass)
        ) {
          violations += Violation(ViolationKind.RUNTIME_SUPERCLASS, line, superclass, text)
        }
      }

      for (forbidden in FORBIDDEN) {
        // The runtime's own exception declarations, and the forward-declaration list that names
        // them, are the only places `KotlinThrowable` may appear; every name in that list is still
        // checked against the allow-list by the identifier rule below.
        val runtimeException =
          forbidden == "KotlinThrowable" && (runtimeThrowable || forwardDeclaration)
        if (!runtimeException && text.contains(forbidden)) {
          violations += Violation(ViolationKind.FORBIDDEN_SUBSTRING, line, forbidden, text)
        }
      }

      val declaration = DECLARATION.find(text)
      if (declaration != null) {
        val name = declaration.groupValues[2]
        if (name !in allowList) {
          violations += Violation(ViolationKind.UNLISTED_TYPE, line, name, text)
        }
      } else if (!forwardDeclaration && !runtimeThrowable) {
        // Conformance lists and the runtime's own generic parameters live on declaration and
        // forward-declaration lines and are not signatures; every other angle-bracket group is a
        // parameterised type.
        val permitted =
          if (ENUM_VALUES_ACCESSOR.containsMatchIn(text)) ALLOWED_GENERICS + ENUM_VALUES_GENERIC
          else ALLOWED_GENERICS
        violations += genericLeaks(line, text, permitted)
      }

      // The declared name is already reported as UNLISTED_TYPE; do not report it twice.
      val declaredName = declaration?.groupValues?.get(2)
      for (identifier in PIZCO_IDENTIFIER.findAll(text)) {
        if (identifier.value != declaredName && identifier.value !in allowList) {
          violations += Violation(ViolationKind.UNLISTED_IDENTIFIER, line, identifier.value, text)
        }
      }
    }
    return violations
  }

  /**
   * Reports every parameterised type on a signature line that [permitted] does not match.
   *
   * A bracket-depth scan, not a regex: a regex over `<[^<>]*>` sees only the innermost group, so
   * `NSArray<NSArray<PizcoPizco *> *>` would read as the permitted `NSArray<Pizco… *>`. Each
   * outermost group is matched to its closing `>` and checked whole, which rejects nesting (the
   * permitted forms contain no `<`) as well as every parameterised type other than `NSArray` and
   * `id` - and `PizcoKotlinArray`, which the caller permits on an enum `values` accessor line only.
   */
  private fun genericLeaks(line: Int, text: String, permitted: List<Regex>): List<Violation> {
    val violations = mutableListOf<Violation>()
    var depth = 0
    var start = -1
    for (index in text.indices) {
      when (text[index]) {
        '<' -> {
          if (depth == 0) start = index
          depth++
        }
        '>' ->
          if (depth > 0) {
            depth--
            if (depth == 0) {
              // The parameterised type is the group plus the identifier it hangs off.
              var from = start
              while (from > 0 && (text[from - 1].isLetterOrDigit() || text[from - 1] == '_')) from--
              val rendered = WHITESPACE.replace(text.substring(from, index + 1), " ").trim()
              if (permitted.none { it.matches(rendered) }) {
                violations += Violation(ViolationKind.GENERIC_LEAK, line, rendered, text)
              }
              start = -1
            }
          }
      }
    }
    return violations
  }
}
