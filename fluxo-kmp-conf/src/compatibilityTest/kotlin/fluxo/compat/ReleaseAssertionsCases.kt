package fluxo.compat

import java.nio.file.Files
import java.nio.file.Path

/**
 * A release build keeps Kotlin's null checks in a library and strips them in an application.
 * The checks (`Intrinsics.checkNotNullParameter` and friends) are the runtime half of a library's
 * nullability contract: a Java caller's `null` fails at the API boundary, naming the parameter.
 * Stripping them (`-Xno-param-assertions` and its siblings) pays off only for obfuscated app
 * code. The case reads the compiled class, so it fails whether the flags are added to a library
 * or dropped from an app, by fluxo or by a change in how the compiler applies them.
 */
internal fun runReleaseAssertionsCase(row: Map<String, String>, tempDir: Path) {
    fun compiledApi(name: String, vararg setup: String): String {
        val (projectDir, _) = runKotlinJvmVariant(
            row,
            tempDir,
            name,
            *setup,
            source = "package compat\n\nfun nameLength(name: String): Int = name.length\n",
            arguments = listOf("-PRELEASE=true"),
        )
        val classFile = projectDir.resolve("build/classes/kotlin/main/compat/ExtraKt.class")
        check(Files.exists(classFile)) { "no compiled class at $classFile" }
        // ISO-8859-1 maps every byte to one char, so constant-pool names are searchable as text.
        return String(Files.readAllBytes(classFile), Charsets.ISO_8859_1)
    }
    check(NULL_CHECK in compiledApi("release-library")) {
        "a release library build stripped Kotlin's null checks from its public API"
    }
    check(NULL_CHECK !in compiledApi("release-app", "isApplication = true")) {
        "a release application build kept Kotlin's null checks"
    }
}

private const val NULL_CHECK = "checkNotNullParameter"
