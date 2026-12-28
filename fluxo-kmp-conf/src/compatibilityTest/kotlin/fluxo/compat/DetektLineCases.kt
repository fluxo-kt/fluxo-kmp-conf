package fluxo.compat

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Detekt's type resolution must see the consumer's stdlib. Detekt 1.23 embeds Kotlin 2.0, which
 * can't read stdlib 2.2+ metadata: built-in types still resolve, stdlib functions don't, and the
 * rules needing them go silent with no warning. `RedundantHigherOrderMapUsage` on `List.map` is
 * such a rule (Detekt 1.23.8 CLI: found with stdlib 2.1.21, missing with 2.4.20; Detekt 2 finds
 * it with 2.4.20), on by default, and the code compiles without warnings. A row whose stdlib is
 * 2.2+ thus fails only if FKC moved the module to Detekt 2.
 */
internal fun runDetektTypeResolutionCase(row: Map<String, String>, tempDir: Path) {
    runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-detekt-type-resolution",
        projectDir = tempDir.resolve(row.getValue("id") + "-detekt-type-resolution"),
        tasks = listOf("detektMain"),
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        // Where FKC moved the module to Detekt 2, its failure also explains the move.
        expectFailure = listOf("RedundantHigherOrderMapUsage") +
            if (row.kgpMinor() >= KotlinVersion(2, 2)) listOf("runs Detekt 2") else emptyList(),
    ) { projectDir ->
        projectDir.resolve("build.gradle.kts").writeText(
            markerKotlinJvmBuildScript(row)
                .replace("setupVerification = false", "setupVerification = true"),
        )
        val sources = Files.createDirectories(projectDir.resolve("src/main/kotlin/compat"))
        sources.resolve("Items.kt").writeText(
            "package compat\n\nfun countItems(items: List<Int>): Int = items.map { it }.size\n",
        )
    }
}

/**
 * `detektBaselineMerge` merges only what this build's baseline tasks wrote. A baseline task FKC
 * disables (the experimental compilation's, whose sources `detektMain` analyses) still has its
 * file from an older build in `build/`, and merging it put findings for long-gone code into the
 * committed baseline, where nothing ever removes them.
 */
internal fun runDetektBaselineMergeCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve(row.getValue("id") + "-detekt-baseline-merge")
    fun merge(again: Boolean = false) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-detekt-baseline-merge",
        projectDir = projectDir,
        tasks = listOf("detektBaselineMerge"),
        arguments = listOf("-PFLUXO_VERBOSE=true"),
        // A leftover that is not an input leaves the merge UP-TO-DATE.
        assertTasksSucceed = !again,
    ) {
        it.resolve("build.gradle.kts").writeText(
            markerKotlinJvmBuildScript(row).replace(
                "setupVerification = false",
                "setupVerification = true\n        experimentalLatestCompilation = true",
            ),
        )
        Files.createDirectories(it.resolve("src/main/kotlin/compat"))
            .resolve("Api.kt").writeText("package compat\n\nfun api(): Int = 1\n")
    }.output

    val disabled = Regex("task ':(\\w+)' disabled, detektMain analyses the same sources")
        .findAll(merge()).map { it.groupValues[1] }.filter { "Baseline" in it }.toSet()
    check(disabled.isNotEmpty()) { "FluxoKMPConf disabled no duplicate Detekt baseline task" }
    val intermediates = Files.createDirectories(projectDir.resolve("build/intermediates/detekt"))
    for (task in disabled) {
        intermediates.resolve("baseline-$task.xml").writeText(
            "<?xml version=\"1.0\" ?>\n<SmellBaseline>\n  <ManuallySuppressedIssues/>\n" +
                "  <CurrentIssues>\n    <ID>$STALE_BASELINE_ID</ID>\n  </CurrentIssues>\n" +
                "</SmellBaseline>\n",
        )
    }
    merge(again = true)
    val merged = projectDir.resolve("detekt-baseline.xml")
    check(!Files.exists(merged) || STALE_BASELINE_ID !in String(Files.readAllBytes(merged))) {
        "detektBaselineMerge merged the leftover baseline of disabled $disabled"
    }
}

private const val STALE_BASELINE_ID = "CompatStaleFinding:Gone.kt:gone"

/**
 * Rule packs reach a consumer whose own catalog lists none of their keys: most builds have no such
 * keys, and FKC's own builds hid the gap because their catalog lists every key. This fixture
 * has no catalog at all. The libraries pack guards a published API, so only a module with
 * `enablePublication` gets it. Faire and the libraries pack exist on both Detekt lines under the
 * same artifact names, so one pair of markers covers whichever line the row runs.
 */
internal fun runDetektBundledPacksCase(row: Map<String, String>, tempDir: Path) {
    fun packs(published: Boolean) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-detekt-bundled-packs",
        projectDir = tempDir.resolve(row.getValue("id") + "-detekt-packs-$published"),
        tasks = listOf("dependencies"),
        arguments = listOf("--configuration", "detektPlugins"),
    ) {
        it.resolve("build.gradle.kts").writeText(
            markerKotlinJvmBuildScript(row)
                .replace("setupVerification = false", "setupVerification = true")
                .replace("enablePublication = false", "enablePublication = $published"),
        )
    }.output

    // The dependencies report prints an unresolvable entry as `… FAILED` and still exits 0, so a
    // default pack hosted where the consumer has no repository (JitPack) passed this case while
    // every `detekt*` task of such a consumer failed. The fixture declares no JitPack.
    fun String.unresolved() = lines().filter { it.endsWith(" FAILED") }
    val unpublished = packs(published = false)
    check(unpublished.unresolved().isEmpty()) {
        "default rule packs a consumer can't resolve: ${unpublished.unresolved()}"
    }
    check("faire-detekt-rules" in unpublished) {
        "no bundled rule pack reached a consumer without catalog keys"
    }
    check("detekt-rules-libraries" !in unpublished) {
        "the libraries pack reached a module that publishes nothing"
    }
    check("detekt-rules-libraries" in packs(published = true)) {
        "the libraries pack did not reach a publishing module"
    }
}

/**
 * Detekt's default config keeps `LibraryEntitiesShouldNotBePublic` active, so with the libraries
 * pack every public declaration of a published module was a finding. FKC switches it off in a
 * config it puts first, and a consumer config must still be able to switch it back on: Detekt lets
 * a later config file win, so the case also fails if FKC's file lands after the consumer's, or
 * the root config after the module's own `detekt.yml`.
 */
internal fun runDetektLibraryPublicApiCase(row: Map<String, String>, tempDir: Path) {
    fun analyse(row: Map<String, String>, consumerTurnsRuleOn: Boolean) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-detekt-library-api",
        projectDir = tempDir.resolve(row.getValue("id") + "-detekt-library-$consumerTurnsRuleOn"),
        tasks = listOf("detektMain"),
        forbiddenOutput = listOf("CAN_BE_VAL") +
            if (consumerTurnsRuleOn) emptyList() else listOf(LIBRARY_RULE),
        expectFailure = if (consumerTurnsRuleOn) listOf(LIBRARY_RULE) else emptyList(),
    ) { projectDir ->
        projectDir.resolve("build.gradle.kts").writeText(
            markerKotlinJvmBuildScript(row)
                .replace("setupVerification = false", "setupVerification = true")
                .replace("enablePublication = false", "enablePublication = true"),
        )
        // The default build must succeed with a work note, and with a variable an `init` block
        // changes: Kotlin 2.5.0 says it "can be declared as 'val'" (KT-90674), and so does the
        // `compiler` pack of Detekt 2 on any Kotlin. Checking the exit also permits warnings.
        Files.createDirectories(projectDir.resolve("src/main/kotlin/compat"))
            .resolve("Api.kt").writeText(
                """
                package compat

                // TODO: Add pagination.
                class Api {
                    init {
                        var pages = 0
                        while (pages < 2) pages++
                        check(pages == 2)
                    }
                }
                """.trimIndent() + "\n",
            )
        if (consumerTurnsRuleOn) {
            // The root config switches it off and the module's own file on: the module must win.
            Files.createDirectories(projectDir.resolve("config/detekt")).resolve("detekt.yml")
                .writeText("libraries:\n  $LIBRARY_RULE:\n    active: false\n")
            projectDir.resolve("detekt.yml")
                .writeText("libraries:\n  $LIBRARY_RULE:\n    active: true\n")
        }
    }.also {
        check(it.task(":detektGenerateConfig") == null) {
            "Analysis alone scheduled Detekt config generation.\n${it.output}"
        }
    }
    analyse(row, consumerTurnsRuleOn = false)
    // Kotlin 2.4 needs no compiler flag for KT-90674, so there only FKC's Detekt config hides it.
    val newest = row.kgpMinor() >= NEWEST_TESTED_KOTLIN
    val other = if (newest) row + ("kgpVersion" to "2.4.20") else row
    analyse(other, consumerTurnsRuleOn = true)
}

private const val LIBRARY_RULE = "LibraryEntitiesShouldNotBePublic"

/**
 * A module's own `detekt.yml` must never be silently dead. With FKC's Detekt off in that module
 * and no Detekt plugin applied there, FKC warns. With Detekt on, analyse source that passes
 * only if work notes stay nonblocking and the module's unrelated rule setting reaches the engine.
 */
internal fun runDetektConfigNeverRunsCase(row: Map<String, String>, tempDir: Path) {
    val warning = "has detekt.yml, but no Detekt runs here"
    // Inspect Gradle's output path because analysis also has its own generated config.
    val checkDestination = """
        tasks.named("detektGenerateConfig") {
            val config = layout.projectDirectory.file("detekt.yml").asFile
            doFirst { check(config in outputs.files) { "Detekt must target ${'$'}config" } }
        }
    """.trimIndent()
    fun output(detektOn: Boolean) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-detekt-config-never-runs",
        projectDir = tempDir.resolve(row.getValue("id") + "-detekt-config-$detektOn"),
        tasks = if (detektOn) listOf("detektMain", "detektGenerateConfig") else listOf("help"),
        forbiddenOutput = if (detektOn) listOf(warning) else emptyList(),
    ) {
        val script = markerKotlinJvmBuildScript(row).replace(
            "setupVerification = false",
            "setupVerification = true" + if (detektOn) "" else "\n        enableDetekt = false",
        )
        val buildScript = if (detektOn) "$script\n$checkDestination" else script
        it.resolve("build.gradle.kts").writeText(buildScript)
        it.resolve("detekt.yml").writeText(
            """
            style:
              ForbiddenComment:
                active: true
            empty-blocks:
              EmptyFunctionBlock:
                active: false
            """.trimIndent(),
        )
        if (detektOn) {
            Files.createDirectories(it.resolve("src/main/kotlin/compat"))
                .resolve("Example.kt")
                .writeText("package compat\n\n// TODO: Add pagination.\nfun prepare() {}\n")
        }
    }.output
    check("$warning (enableDetekt = false)" in output(detektOn = false)) {
        "no warning for a detekt.yml no Detekt reads"
    }
    output(detektOn = true)
}
