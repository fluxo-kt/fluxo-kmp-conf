package fluxo.conf.feat

import java.util.Locale

// No Gradle, AGP or dependency-guard types here: unit tests load this file class on a plain
// classpath, where any of those (compileOnly) would fail its static initialiser.

/**
 * Whether a `group:artifact:version` coordinate names a test library, which a release classpath
 * must not ship. Matched per name token (split on non-alphanumerics), never as a substring: a
 * substring rule rejected production libraries (`com.yandex.div:assertion`,
 * `kotlinx-io-bytestring`, `contester-breakpoint`).
 */
internal fun isTestLibrary(coordinate: String): Boolean =
    coordinate.lowercase(Locale.US).split(NAME_TOKEN_SEPARATORS).any { token ->
        token in TEST_TOKENS || TEST_TOKEN_PREFIXES.any { token.startsWith(it) }
    }

private val NAME_TOKEN_SEPARATORS = Regex("[^a-z0-9]+")

private val TEST_TOKENS =
    "assertj assertk kotest robolectric test testing truth turbine".split(' ').toSet()

/** Families named by variant: `junit4`, `junit-jupiter`; `mockito`, `mockk`, `mockwebserver`. */
private val TEST_TOKEN_PREFIXES = arrayOf("junit", "mock")
