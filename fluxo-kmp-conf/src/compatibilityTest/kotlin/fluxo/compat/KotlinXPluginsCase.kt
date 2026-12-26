package fluxo.compat

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * `setupKotlinXAtomicfu` and `setupKotlinXSerialization` use the compiler plugins Kotlin ships.
 * Both do nothing visible when they fail: atomicfu then leaves its boxed classes in the jar, so
 * the compiled class is read, and a missing serializer fails the test. JS checks the runtime
 * library fluxo adds, which only linking and running needs.
 *
 * A plain JVM module gets the library through other code than a multiplatform one, and must not
 * pass it on to its consumers: the compiler has replaced every use of it.
 *
 * Another build applies the separate atomicfu plugin too, which must win, so that upgrading
 * fluxo changes nothing there. With Isolated Projects on that plugin fails the build, and fluxo
 * must say what to use instead; once this build passes, the plugin supports them and the warning
 * has to go.
 */
internal fun runKotlinXPluginsCase(row: Map<String, String>, tempDir: Path) {
    val own = buildWithKotlinXPlugins(row, tempDir, "own", listOf("jvmTest", "jsNodeTest"))
    check("atomicfu plugin = Kotlin's own" in own) { own }

    val kept = buildWithKotlinXPlugins(row, tempDir, "external", listOf("jvmTest"), ATOMICFU)
    check("atomicfu plugin = org.jetbrains.kotlinx.atomicfu" in kept) { kept }
    check("setupKotlinXAtomicfu = true does nothing in :" in kept) { kept }
    check("setupKotlinXAtomicfu = true does nothing" !in own) { own }
    buildJvmModule(row, tempDir)
    if (row.kgpMinor() < NEWEST_TESTED_KOTLIN) return
    buildModulesSetUpByRoot(row, tempDir)
    failBcvHiddenFromFluxo(row, tempDir)
    failIsolatedProjects(row, tempDir)
}

/**
 * The root script sets up each module before the module's own `plugins {}` block runs. That block
 * must still work for every plugin whose job fluxo does: `own` declares the ones of Kotlin,
 * `separate` and `bcv` the older ones, which must then do the job alone.
 */
private fun buildModulesSetUpByRoot(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve("${row.getValue("id")}-kotlinx-plugins-root")
    val output = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kotlinx-root",
        projectDir = projectDir,
        tasks = listOf("own:jvmTest", "separate:jvmTest", "bcv:apiDump", "bcv:apiCheck"),
        arguments = listOf("-PFLUXO_EXPLAIN=true"),
    ) { dir ->
        dir.resolve("settings.gradle.kts").writeText(
            markerSettingsScript("compat-kotlinx-root") +
                "\ninclude(\":own\", \":separate\", \":bcv\")\n",
        )
        dir.resolve("gradle.properties")
            .writeText("kotlinx.atomicfu.enableJvmIrTransformation=true\n")
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") version "${row["kgpVersion"]}" apply false
                $BCV_PLUGIN apply false
                id("${pluginId()}") version "${pluginVersion()}"
            }

            subprojects {
                fkcSetupMultiplatform(
                    config = {
                        setupVerification = false
                        enableApiValidation = name == "bcv"
                        setupCoroutines = false
                        setupKotlinXAtomicfu = true
                        setupKotlinXSerialization = true
                    },
                    kmp = { jvm() },
                    kotlin = {
                        sourceSets.commonMain.dependencies {
                            implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.8.1")
                        }
                        sourceSets.commonTest.dependencies { implementation(kotlin("test")) }
                    },
                )
            }
            """.trimIndent(),
        )
        val kotlin = row["kgpVersion"]
        val own = "kotlin(\"plugin.serialization\") version \"$kotlin\"; " +
            "kotlin(\"plugin.atomicfu\") version \"$kotlin\""
        val declared = mapOf("own" to own, "separate" to ATOMICFU, "bcv" to BCV_PLUGIN)
        for ((module, plugins) in declared) {
            val lib = Files.createDirectories(dir.resolve(module))
            lib.resolve("build.gradle.kts").writeText("plugins { $plugins }\n")
            writeCounter(lib, main = "commonMain", test = "commonTest")
        }
    }.output
    checkModulesSetUpByRoot(projectDir, output)
}

private fun checkModulesSetUpByRoot(projectDir: Path, output: String) {
    for (module in listOf("own", "separate")) {
        checkCounterTransformed(projectDir.resolve("$module/build/classes/kotlin/jvm/main"), output)
    }
    check("[:own] atomicfu plugin = Kotlin's own" in output) { output }
    check("[:separate] atomicfu plugin = org.jetbrains.kotlinx.atomicfu" in output) { output }
    check("setupKotlinXAtomicfu = true does nothing in :separate," in output) { output }
    check("[:bcv] ABI validation engine = BCV" in output) { output }
    check("class compat/Counter" in projectDir.resolve("bcv/api/bcv.api").readText()) { output }
}

/** fluxo can't use a BCV only the module has on its classpath, and must say where to add it. */
private fun failBcvHiddenFromFluxo(row: Map<String, String>, tempDir: Path) {
    runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-bcv-hidden",
        projectDir = tempDir.resolve("${row.getValue("id")}-kotlinx-plugins-bcv-hidden"),
        tasks = listOf("help"),
        expectFailure = listOf(
            "fluxo can't set up the API checks of ':lib'",
            "to the `plugins {}` block of the root build script",
        ),
    ) { dir ->
        dir.resolve("settings.gradle.kts")
            .writeText(markerSettingsScript("compat-bcv-hidden") + "\ninclude(\":lib\")\n")
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") version "${row["kgpVersion"]}" apply false
                id("${pluginId()}") version "${pluginVersion()}"
            }
            """.trimIndent(),
        )
        Files.createDirectories(dir.resolve("lib")).resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                $BCV_PLUGIN
            }

            fkcSetupMultiplatform(
                config = { setupVerification = false; enableApiValidation = true },
                kmp = { jvm() },
            )
            """.trimIndent(),
        )
    }
}

private fun buildJvmModule(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve("${row.getValue("id")}-kotlinx-plugins-jvm")
    val output = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kotlinx-plugins-jvm",
        projectDir = projectDir,
        tasks = listOf("test", "printRuntime"),
    ) { dir ->
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.jvm") version "${row.getValue("kgpVersion")}"
                id("${pluginId()}") version "${pluginVersion()}"
            }

            fkcSetupKotlin(
                config = {
                    setupVerification = false
                    setupCoroutines = false
                    setupKotlinXAtomicfu = true
                    setupKotlinXSerialization = true
                },
            )

            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.8.1")
                testImplementation(kotlin("test"))
            }

            tasks.register("printRuntime") {
                val runtime = configurations.runtimeClasspath.map { it.incoming.files }
                doLast { println("runtime=" + runtime.get().map { it.name }) }
            }
            """.trimIndent(),
        )
        writeCounter(dir, main = "main", test = "test")
    }.output
    checkCounterTransformed(projectDir.resolve("build/classes/kotlin/main"), output)
    val runtime = output.lineSequence().single { "runtime=" in it }
    check("serialization-core" in runtime && "atomicfu" !in runtime) { runtime }
}

private fun failIsolatedProjects(row: Map<String, String>, tempDir: Path) {
    runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kotlinx-isolated",
        projectDir = tempDir.resolve("${row.getValue("id")}-kotlinx-plugins-isolated"),
        tasks = listOf("help"),
        arguments = listOf("--isolated-projects"),
        expectFailure = listOf(
            "Plugin 'org.jetbrains.kotlinx.atomicfu': Project ':lib' cannot access",
            "this build fails in :lib. Remove that plugin there and set setupKotlinXAtomicfu",
        ),
    ) { dir ->
        dir.resolve("settings.gradle.kts")
            .writeText(markerSettingsScript("compat-kotlinx-isolated") + "\ninclude(\":lib\")\n")
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") version "${row["kgpVersion"]}" apply false
                id("org.jetbrains.kotlinx.atomicfu") version "0.33.0" apply false
                id("${pluginId()}") version "${pluginVersion()}"
            }
            """.trimIndent(),
        )
        Files.createDirectories(dir.resolve("lib")).resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                id("org.jetbrains.kotlinx.atomicfu")
            }

            fkcSetupMultiplatform(config = { setupVerification = false }, kmp = { jvm() })
            """.trimIndent(),
        )
    }
}

private fun buildWithKotlinXPlugins(
    row: Map<String, String>,
    tempDir: Path,
    name: String,
    tasks: List<String>,
    plugin: String = "",
): String {
    val projectDir = tempDir.resolve("${row.getValue("id")}-kotlinx-plugins-$name")
    val js = if ("jsNodeTest" in tasks) "js { target { nodejs() } }" else ""
    val output = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kotlinx-plugins",
        projectDir = projectDir,
        tasks = tasks,
        arguments = listOf("-PFLUXO_EXPLAIN=true"),
    ) { dir ->
        // Running JS tests downloads Node.js from a repository KGP adds to the project.
        val settings = dir.resolve("settings.gradle.kts")
        settings.writeText(settings.readText().replace("FAIL_ON_PROJECT_REPOS", "PREFER_PROJECT"))
        dir.resolve("gradle.properties")
            .writeText("kotlinx.atomicfu.enableJvmIrTransformation=true\n")
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") version "${row.getValue("kgpVersion")}"
                $plugin
                id("${pluginId()}") version "${pluginVersion()}"
            }

            fkcSetupMultiplatform(
                config = {
                    setupVerification = false
                    enablePublication = false
                    enableGradleDoctor = false
                    setupCoroutines = false
                    setupKotlinXAtomicfu = true
                    setupKotlinXSerialization = true
                },
                kmp = { jvm(); $js },
                kotlin = {
                    sourceSets.commonMain.dependencies {
                        implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.8.1")
                    }
                    sourceSets.commonTest.dependencies { implementation(kotlin("test")) }
                },
            )
            """.trimIndent(),
        )
        writeCounter(dir, main = "commonMain", test = "commonTest")
    }.output
    checkCounterTransformed(projectDir.resolve("build/classes/kotlin/jvm/main"), output)
    return output
}

private fun writeCounter(projectDir: Path, main: String, test: String) {
    Files.createDirectories(projectDir.resolve("src/$main/kotlin"))
        .resolve("Counter.kt").writeText(COUNTER_SOURCE)
    Files.createDirectories(projectDir.resolve("src/$test/kotlin"))
        .resolve("CounterTest.kt").writeText(COUNTER_TEST)
}

internal fun checkCounterTransformed(classesDir: Path, output: String) {
    val compiled = Files.readAllBytes(classesDir.resolve("compat/Counter.class"))
    val counter = String(compiled, Charsets.ISO_8859_1)
    // The library's own class names stay in the Kotlin metadata, so their absence proves nothing.
    check("AtomicIntegerFieldUpdater" in counter) {
        "The atomicfu compiler plugin did not transform $classesDir\n$output"
    }
}

/** An Android module has its own Kotlin compile task, whose output directory AGP chooses. */
internal fun writeAtomicCounter(projectDir: Path) {
    Files.createDirectories(projectDir.resolve("src/main/kotlin/compat")).resolve("Counter.kt")
        .writeText(
            """
            package compat

            import kotlinx.atomicfu.atomic

            class Counter {
                private val count = atomic(0)
                fun next(): Int = count.incrementAndGet()
            }
            """.trimIndent() + "\n",
        )
}

private const val ATOMICFU = "id(\"org.jetbrains.kotlinx.atomicfu\") version \"0.33.0\""

private const val BCV_PLUGIN =
    "id(\"org.jetbrains.kotlinx.binary-compatibility-validator\") version \"0.18.1\""

private val COUNTER_SOURCE =
    """
    package compat

    import kotlinx.atomicfu.atomic
    import kotlinx.serialization.Serializable

    class Counter {
        private val count = atomic(0)
        fun next(): Int = count.incrementAndGet()
    }

    @Serializable
    class Named(val title: String)
    """.trimIndent() + "\n"

private val COUNTER_TEST =
    """
    package compat

    import kotlin.test.Test
    import kotlin.test.assertEquals

    class CounterTest {
        @Test
        fun counts() = assertEquals(1, Counter().next())

        @Test
        fun serializes() = assertEquals(1, Named.serializer().descriptor.elementsCount)
    }
    """.trimIndent() + "\n"
