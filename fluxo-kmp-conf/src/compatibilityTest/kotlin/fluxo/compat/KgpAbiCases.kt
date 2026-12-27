package fluxo.compat

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readBytes
import kotlin.io.path.relativeTo
import kotlin.io.path.writeText

/** Every Kotlin line with its own ABI validation, each in its own DSL shape. */
internal val KGP_ABI_LINES = listOf("2.2.21", "2.3.21")

/**
 * Kotlin 2.2+ validates ABI with its own engine, no BCV declared. Its dumps must equal BCV's
 * byte for byte (consumers' committed BCV dumps keep passing), BCV's `apiDump`/`apiCheck`
 * names keep working, and `check` runs the Kotlin check. A build that applies BCV keeps BCV.
 */
internal fun runKgpAbiCase(row: Map<String, String>, tempDir: Path, kgp: String, jvm: Boolean) {
    val kgpRow = row + ("kgpVersion" to kgp)
    val kind = if (jvm) "jvm" else "kmp"
    val projectDir = tempDir.resolve(row.getValue("id") + "-kgp-abi-$kind-$kgp")
    val sourceDir = if (jvm) "src/main/kotlin" else "src/commonMain/kotlin"
    fun run(
        tasks: List<String>,
        bcv: Boolean,
        extraSource: String = "",
        expectFailure: List<String> = emptyList(),
        dryRun: Boolean = false,
    ) = runConsumerCase(
        kgpRow,
        tempDir,
        rootProjectName = "compat-$kind-abi",
        projectDir = projectDir,
        tasks = tasks,
        // Kotlin otherwise unpacks its 800 MB native toolchain into the Gradle home once per
        // build-script classpath, four times a run, though `~/.konan` holds the same one.
        arguments = listOf("-PFLUXO_EXPLAIN=true", "-Pkotlin.native.toolchain.enabled=false"),
        expectFailure = expectFailure,
        assertTasksSucceed = !dryRun,
    ) {
        it.resolve("build.gradle.kts").writeText(kgpAbiBuildScript(kgpRow, bcv, jvm))
        it.resolve(sourceDir).createDirectories().resolve("A.kt")
            .writeText("package compat\n\nclass Api {\n    fun f(): Int = 1\n}\n$extraSource")
    }

    if (jvm) {
        // Engine parity with BCV is proven by the KMP variant; here only the adapter must work.
        val output = run(listOf("apiDump"), bcv = false).output
        check("ABI validation engine = Kotlin Gradle plugin" in output) { output }
        check(projectDir.resolve("api").readTree().size == 1) { "no JVM dump:\n$output" }
        return
    }
    val bcvOutput = run(listOf("apiDump"), bcv = true).output
    check("ABI validation engine = BCV" in bcvOutput) { bcvOutput }
    val bcvDumps = projectDir.resolve("api").readTree()
    check(bcvDumps.keys.any { it.endsWith(".klib.api") }) {
        "BCV wrote no klib dump: ${bcvDumps.keys}\n$bcvOutput"
    }
    projectDir.resolve("api").toFile().deleteRecursively()

    val kgpOutput = run(listOf("apiDump"), bcv = false).output
    check("ABI validation engine = Kotlin Gradle plugin" in kgpOutput) { kgpOutput }
    val kgpDumps = projectDir.resolve("api").readTree()
    check(kgpDumps.keys == bcvDumps.keys && kgpDumps.all { (k, v) -> v == bcvDumps[k] }) {
        "Kotlin $kgp's dumps differ from BCV's, so committed BCV dumps would fail:\n" +
            kgpDumps.keys.union(bcvDumps.keys).joinToString("\n") { k ->
                "$k: kgp=${kgpDumps[k]}\nbcv=${bcvDumps[k]}"
            }
    }
    val plan = run(listOf("check", "--dry-run"), bcv = false, dryRun = true).output
    check(listOf(":checkKotlinAbi ", ":checkLegacyAbi ").any { it in plan }) {
        "check doesn't run Kotlin $kgp's ABI check"
    }
    run(
        listOf("apiCheck"),
        bcv = false,
        extraSource = "\nfun compatAdded(): Int = 1\n",
        expectFailure = listOf("compatAdded"),
    )
}

/**
 * BCV in the root sets every module up itself, so fluxo must not apply it to them again: BCV then
 * fails with "Cannot add a configuration with name 'bcv-rt-jvm-cp'". It reads only the root's
 * `apiValidation {}`, so fluxo says when a module's own settings do nothing. TypeScript checks run
 * there too, from fluxo-bcv-js 1.4.0.
 */
internal fun runRootBcvCase(row: Map<String, String>, tempDir: Path) {
    val kgp = row.getValue("kgpVersion")
    val projectDir = tempDir.resolve(row.getValue("id") + "-bcv-root")
    val output = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-bcv-root",
        projectDir = projectDir,
        tasks = listOf("apiDump", "apiCheck").flatMap { listOf("kmp:$it", "lib:$it") },
    ) { dir ->
        // Dumping JS API sets up Node.js, from a repository KGP adds to the project.
        dir.resolve("settings.gradle.kts").writeText(
            markerSettingsScript("compat-bcv-root")
                .replace("FAIL_ON_PROJECT_REPOS", "PREFER_PROJECT") +
                "\ninclude(\":kmp\", \":lib\")\n",
        )
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") version "$kgp" apply false
                id("org.jetbrains.kotlinx.binary-compatibility-validator") version "$BCV"
                id("${pluginId()}") version "${pluginVersion()}"
            }
            """.trimIndent(),
        )
        val flags = "setupVerification = false; setupCoroutines = false; enableApiValidation = true"
        val kmp = dir.resolve("kmp/src/jsMain/kotlin").createDirectories()
        kmp.resolve("Js.kt").writeText("package compat\n\n@JsExport\nclass JsApi\n")
        dir.resolve("kmp/build.gradle.kts").writeText(
            """
            plugins { id("org.jetbrains.kotlin.multiplatform") }

            fkcSetupMultiplatform(
                config = {
                    $flags
                    apiValidation { tsApiChecks = true; ignoredPackages.add("compat.internal") }
                },
                kmp = { jvm(); js() },
            )
            """.trimIndent(),
        )
        dir.resolve("lib/src/main/kotlin").createDirectories().resolve("Lib.kt")
            .writeText("package compat\n\nclass LibApi\n")
        dir.resolve("lib/build.gradle.kts").writeText(
            "plugins { id(\"org.jetbrains.kotlin.jvm\") }\n\nfkcSetupKotlin { $flags }\n",
        )
    }.output
    check("no effect in ':kmp': ignoredPackages." in output) { output }
    val dumps = projectDir.resolve("kmp/api").readTree() + projectDir.resolve("lib/api").readTree()
    check(dumps.any { (file, api) -> file.endsWith(".d.ts") && "JsApi" in api }) {
        "no TypeScript dump naming JsApi: ${dumps.keys}\n$output"
    }
    check("compat/LibApi" in dumps["lib.api"].orEmpty()) { "no JVM dump: ${dumps.keys}\n$output" }
}

private fun Path.readTree(): Map<String, String> = Files.walk(this).use { paths ->
    paths.filter(Files::isRegularFile).toList()
        .associate { it.relativeTo(this).toString() to String(it.readBytes()) }
}

private fun kgpAbiBuildScript(row: Map<String, String>, bcv: Boolean, jvm: Boolean): String {
    val flags = "enablePublication = false; enableGradleDoctor = false; " +
        "setupCoroutines = false; enableApiValidation = true"
    val setup = if (jvm) {
        "fkcSetupKotlin { $flags }"
    } else {
        // A klib target that needs no Node.js: Kotlin 2.2 adds a project repository for it.
        "fkcSetupMultiplatform(config = { $flags }, kmp = { jvm(); linuxX64() })"
    }
    val kotlinId = "org.jetbrains.kotlin." + if (jvm) "jvm" else "multiplatform"
    return """
    plugins {
        id("$kotlinId") version "${row.getValue("kgpVersion")}"
        ${if (bcv) "id(\"org.jetbrains.kotlinx.binary-compatibility-validator\") version \"$BCV\"" else ""}
        id("${pluginId()}") version "${pluginVersion()}"
    }

    $setup
    """.trimIndent()
}

private const val BCV = "0.18.2"
