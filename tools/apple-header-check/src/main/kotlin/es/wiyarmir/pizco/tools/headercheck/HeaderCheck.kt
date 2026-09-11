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
   * Kotlin/Native emits its exception hierarchy - `KotlinThrowable` and the four classes under it -
   * into every header that exports a `suspend` function: the completion handler surfaces a Kotlin
   * exception through `NSError`, and cancellation is `KotlinCancellationException`. Like the enum
   * boilerplate (R-82), these are runtime declarations rather than facade signatures, so the exact
   * line shapes the compiler emits for them are exempt from the `KotlinThrowable` substring rule
   * and from the generic rule (`getStackTrace` returns `KotlinArray<NSString *>`). The classes
   * themselves are allow-listed under `# runtime`. A facade signature that mentions a Throwable
   * matches none of these shapes and is still a leak.
   */
  private val RUNTIME_THROWABLE_LINES =
    listOf(
      Regex(
        """^@interface PizcoKotlin(Throwable|Exception|RuntimeException|""" +
          """IllegalStateException|CancellationException) : Pizco\w+$"""
      ),
      Regex("""^- \(instancetype\)initWithCause:\(PizcoKotlinThrowable \* _Nullable\)cause .*"""),
      Regex(
        """^- \(instancetype\)initWithMessage:\(NSString \* _Nullable\)message """ +
          """cause:\(PizcoKotlinThrowable \* _Nullable\)cause .*"""
      ),
      Regex("""^@property \(readonly\) PizcoKotlinThrowable \* _Nullable cause .*"""),
      Regex("""^- \(PizcoKotlinArray<NSString \*> \*\)getStackTrace .*"""),
    )

  /** Parses an allow-list file: one symbol per line, blank lines and `#` comment lines ignored. */
  fun parseAllowList(text: String): Set<String> =
    text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()

  fun run(header: String, allowList: Set<String>): List<Violation> {
    val violations = mutableListOf<Violation>()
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

      val runtimeThrowable = RUNTIME_THROWABLE_LINES.any { it.matches(text) }
      val forwardDeclaration = FORWARD_DECLARATION.containsMatchIn(text)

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
