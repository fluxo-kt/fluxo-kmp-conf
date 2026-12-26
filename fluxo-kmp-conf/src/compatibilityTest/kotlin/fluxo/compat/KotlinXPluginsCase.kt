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
 */
internal fun runKotlinXPluginsCase(row: Map<String, String>, tempDir: Path) {
    buildMultiplatformModule(row, tempDir)
    buildJvmModule(row, tempDir)
    if (row.kgpMinor() >= NEWEST_TESTED_KOTLIN) buildModulesSetUpByRoot(row, tempDir)
}

/**
 * The root script sets up each module before the module's own `plugins {}` block runs. That block
 * must still work for every plugin whose job fluxo does: `own` declares the ones of Kotlin,
 * `separate` and `bcv` the older ones, which must then do the job alone. `apiDump` and `apiCheck`
 * run together, on Kotlin's own API checks (`own`) and on BCV.
 */
private fun buildModulesSetUpByRoot(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve("${row.getValue("id")}-kotlinx-plugins-root")
    val output = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kotlinx-root",
        projectDir = projectDir,
        tasks = listOf("own:jvmTest", "separate:jvmTest") +
            listOf("own", "bcv").flatMap { listOf("$it:apiDump", "$it:apiCheck") },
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
                        enableApiValidation = name != "separate"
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
    check("setupKotlinXAtomicfu = true does nothing in :separate," in output) { output }
    check("[:bcv] ABI validation engine = BCV" in output) { output }
    check("class compat/Counter" in projectDir.resolve("bcv/api/bcv.api").readText()) { output }
}

private fun buildJvmModule(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve("${row.getValue("id")}-kotlinx-plugins-jvm")
    val output = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kotlinx-plugins-jvm",
        projectDir = projectDir,
        // One target: BCV then names its tasks without a target, unlike in `bcv` above.
        tasks = listOf("test", "printRuntime", "apiDump", "apiCheck"),
    ) { dir ->
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.jvm") version "${row.getValue("kgpVersion")}"
                $BCV_PLUGIN
                id("${pluginId()}") version "${pluginVersion()}"
            }

            fkcSetupKotlin(
                config = {
                    setupVerification = false
                    enableApiValidation = true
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

private fun buildMultiplatformModule(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve("${row.getValue("id")}-kotlinx-plugins")
    val output = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kotlinx-plugins",
        projectDir = projectDir,
        tasks = listOf("jvmTest", "jsNodeTest"),
    ) { dir ->
        // Running JS tests downloads Node.js from a repository KGP adds to the project.
        val settings = dir.resolve("settings.gradle.kts")
        settings.writeText(settings.readText().replace("FAIL_ON_PROJECT_REPOS", "PREFER_PROJECT"))
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") version "${row.getValue("kgpVersion")}"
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
                kmp = { jvm(); js { target { nodejs() } } },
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
