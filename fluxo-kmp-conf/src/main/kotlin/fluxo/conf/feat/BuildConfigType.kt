package fluxo.conf.feat

import kotlin.reflect.KClass

// No Gradle, AGP or KGP types here: the file class must load in plain unit tests.

/**
 * The value types a `buildConfigField` may hold: the ones every generator fluxo routes to can
 * express (Android's `BuildConfig`, BuildKonfig, gmazzo's buildconfig). A wider set would compile
 * on one module type and fail on another, so the narrowest common one is the contract.
 *
 * Entry names equal BuildKonfig's `FieldSpec.Type` constants, which are looked up by name.
 */
internal enum class BuildConfigType(val javaType: String, val kClass: KClass<*>) {
    STRING("String", String::class),
    BOOLEAN("boolean", Boolean::class),
    INT("int", Int::class),
    LONG("long", Long::class),
}

/**
 * Field type for a declared [type], checked when the field is declared, so a lazy value of a
 * wrong type fails at configuration, naming the field and the types that work.
 */
internal fun buildConfigTypeOf(name: String, type: KClass<*>): BuildConfigType =
    BuildConfigType.entries.firstOrNull { it.kClass == type }
        ?: throw IllegalArgumentException(
            "buildConfigField(\"$name\") declares type ${type.qualifiedName}; use String, " +
                "Boolean, Int or Long (map other values to one of them first).",
        )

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
