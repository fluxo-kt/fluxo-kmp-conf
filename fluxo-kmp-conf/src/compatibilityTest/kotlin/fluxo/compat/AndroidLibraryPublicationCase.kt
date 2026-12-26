package fluxo.compat

import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText

/**
 * Android libraries published by Gradle's own `maven-publish`, without Vanniktech's plugin. Each
 * variant needs its AAR and one sources and one javadoc jar: two with the same classifier fail
 * the publication. A module that asks AGP for a variant itself keeps its own choice (`own` asks
 * for no sources), and one with product flavours has no `release` variant, so the build must
 * say that nothing can be published.
 */
internal fun runAndroidLibraryPublicationCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve(row.getValue("id") + "-publication")
    val repo = projectDir.resolve("m2")
    fun build(tasks: List<String>, expectFailure: List<String> = emptyList()) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-android-library-publication",
        projectDir = projectDir,
        tasks = tasks,
        arguments = listOf("-Dmaven.repo.local=$repo"),
        expectFailure = expectFailure,
    ) { dir -> writeLibraries(row, dir, flavours = expectFailure.isNotEmpty()) }.output

    val modules = listOf("plain", "own", "byroot")
    val output = build(modules.map { "$it:publishToMavenLocal" })
    for (module in modules) {
        for (artifact in listOf("$module-lib", "$module-lib-debug")) {
            val base = repo.resolve("compat/$artifact/1.0")
            val hasSources = artifact != "own-lib"
            for ((suffix, expected) in listOf(
                ".pom" to true,
                ".aar" to true,
                "-javadoc.jar" to true,
                "-sources.jar" to hasSources,
            )) {
                val file = base.resolve("$artifact-1.0$suffix")
                check(file.exists() == expected) { "$file, expected: $expected\n$output" }
            }
            if (hasSources) checkHasSources(base.resolve("$artifact-1.0-sources.jar"))
        }
    }
    build(
        listOf("flavoured:publishToMavenLocal"),
        expectFailure = listOf("':flavoured' has neither, so nothing is published"),
    )
}

private fun checkHasSources(jar: Path) = ZipFile(jar.toFile()).use { zip ->
    val names = zip.entries().asSequence().map { it.name }.toList()
    check(names.any { it.endsWith("AndroidSubject.kt") }) { "No Kotlin source in $jar: $names" }
}

private fun writeLibraries(row: Map<String, String>, dir: Path, flavours: Boolean) {
    val isAgp8 = row.getValue("fixture").startsWith("android-lib-agp8")
    val modules = mutableMapOf(
        "plain" to "",
        "own" to "android { publishing { singleVariant(\"release\") { withJavadocJar() } } }",
        "byroot" to "",
    )
    if (flavours) {
        modules["flavoured"] = "android { flavorDimensions += \"tier\"\n" +
            "productFlavors { create(\"free\") { dimension = \"tier\" } } }"
    }
    dir.resolve("settings.gradle.kts").writeText(
        markerSettingsScript("compat-android-library-publication") + "\n" +
            modules.keys.joinToString("\n") { "include(\":$it\")" } + "\n",
    )
    val kotlinPlugin = if (isAgp8) "org.jetbrains.kotlin.android" else "org.jetbrains.kotlin.jvm"
    dir.resolve("build.gradle.kts").writeText(
        """
        plugins {
            id("com.android.library") version "${row.getValue("agpVersion")}" apply false
            id("$kotlinPlugin") version "${row.getValue("kgpVersion")}" apply false
            // Visible here, it could be any module's choice, so `byroot` is set up after its script.
            id("com.vanniktech.maven.publish") version "0.37.0" apply false
            id("${pluginId()}") version "${pluginVersion()}"
        }

        subprojects {
            group = "compat"
            version = "1.0"
            if (name == "byroot") {
                if ($isAgp8) pluginManager.apply("org.jetbrains.kotlin.android")
                ${setupCall("byroot")}
            }
        }
        """.trimIndent(),
    )
    val kotlin = if (isAgp8) "; id(\"org.jetbrains.kotlin.android\")" else ""
    for ((module, android) in modules) {
        val lib = dir.resolve(module).createDirectories()
        val setup = if (module == "byroot") "" else setupCall(module)
        lib.resolve("build.gradle.kts")
            .writeText("plugins { id(\"com.android.library\")$kotlin }\n$android\n$setup\n")
        writeAndroidLibrarySources(lib)
    }
}

private fun setupCall(module: String) =
    "fkcSetupAndroidLibrary(namespace = \"compat.$module\", config = { " +
        "setupVerification = false; enablePublication = true; setupCoroutines = false; " +
        "enableGradleDoctor = false; projectName = \"$module-lib\" })"
