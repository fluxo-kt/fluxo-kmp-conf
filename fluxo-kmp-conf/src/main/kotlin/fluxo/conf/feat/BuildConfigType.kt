package fluxo.conf.feat

// No Gradle, AGP or KGP types here: the file class must load in plain unit tests.

/**
 * The value types a `buildConfigField` may hold: the ones every generator fluxo routes to can
 * express (Android's `BuildConfig`, BuildKonfig, gmazzo's buildconfig). A wider set would compile
 * on one module type and fail on another, so the narrowest common one is the contract.
 */
internal enum class BuildConfigType(val javaType: String) {
    STRING("String"),
    BOOLEAN("boolean"),
    INT("int"),
    LONG("long"),
}

/**
 * Type of a resolved field [value]. Lazy values are typed only once resolved, so this is where a
 * wrong type surfaces; the message names the field and the types that work.
 */
internal fun buildConfigTypeOf(name: String, value: Any): BuildConfigType = when (value) {
    is String -> BuildConfigType.STRING
    is Boolean -> BuildConfigType.BOOLEAN
    is Int -> BuildConfigType.INT
    is Long -> BuildConfigType.LONG
    else -> throw IllegalArgumentException(unsupportedTypeMessage(name, value))
}

private fun unsupportedTypeMessage(name: String, value: Any) =
    "buildConfigField(\"$name\") got a ${value.javaClass.name} value; " +
        "use a String, Boolean, Int or Long (convert others with .toString())."

/** [value] as a Java source literal, the form Android's `BuildConfig` generator pastes verbatim. */
internal fun javaLiteral(value: Any): String = when (value) {
    is String -> javaStringLiteral(value)
    is Long -> "${value}L"
    else -> value.toString()
}

/**
 * Java string literal for [s]. Control characters become octal escapes, never `\uXXXX`: javac
 * expands Unicode escapes before lexing, so `\u000a` would end the literal with a real newline.
 * Escaping the backslash also keeps a literal `\u` in the text from being expanded.
 */
private fun javaStringLiteral(s: String): String = buildString(s.length + 2) {
    append('"')
    for (c in s) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append(octalEscape(c)) else append(c)
        }
    }
    append('"')
}

/** Three digits always: a shorter escape would swallow a following digit (`\1` + `2`). */
private fun octalEscape(c: Char) = "\\" + c.code.toString(radix = 8).padStart(length = 3, '0')
