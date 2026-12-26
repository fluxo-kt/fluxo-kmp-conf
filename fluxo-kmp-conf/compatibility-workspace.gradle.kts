import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory

tasks.named<Test>("compatibilityTest") {
    // Every fixture builds in its own row-keyed directory, so classes, methods and
    // rows all run concurrently. Each running fixture is a Gradle daemon of up to
    // 3 GB (`compatRunner`'s heap + Metaspace) plus its Kotlin daemon, so the pool
    // is capped by memory (5 GB each) as well as CPUs: a 16 GB CI runner gets 3,
    // never swapping. `max-pool-size` makes the cap hard; JUnit's default lets
    // blocked threads be replaced, beyond `parallelism`.
    val os = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
    val parallelism = minOf(
        Runtime.getRuntime().availableProcessors(),
        (os.totalMemorySize / (5L shl 30)).toInt(),
    ).coerceAtLeast(1)
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty(
        "junit.jupiter.execution.parallel.config.fixed.parallelism",
        parallelism,
    )
    systemProperty(
        "junit.jupiter.execution.parallel.config.fixed.max-pool-size",
        parallelism,
    )
    // Under `.gradle/` so it survives `clean`; see `compatGradleUserHome`.
    val testKitHome = rootDir.resolve(".gradle/compat-testkit")
    systemProperty("fluxo.compat.gradle.home", testKitHome.absolutePath)
    // Gradle's own cleanup bounds the caches and distributions of this home
    // (versions unused for 30 days go), but deletes daemon logs only under
    // `daemon/`: TestKit daemons log to `test-kit-daemon/` and leave worker
    // classpath files in `.tmp/`, which grow with every run. No fixture
    // daemon outlives the test JVM, so a day's files are enough for debugging.
    // Only those two kinds: `.tmp/.cache` is the Kotlin compiler's klib
    // expansion cache, which a partial delete would corrupt.
    // Each plugin rebuild makes new artifact-transform keys in this home, so with
    // Gradle's default retention (7 days for created resources) it grew by tens
    // of GB in days. Fixtures need only what the current plugin build uses.
    // Downloads (default 30 days) shrink to a week: a matrix bump strands the
    // previous toolchain's artifacts, and a re-download costs one run.
    doFirst {
        testKitHome.resolve("init.d").apply { mkdirs() }
            .resolve("cache-retention.gradle").writeText(
                """
                beforeSettings { settings ->
                    settings.caches {
                        createdResources.removeUnusedEntriesAfterDays = 1
                        downloadedResources.removeUnusedEntriesAfterDays = 7
                    }
                }
                """.trimIndent(),
            )
        // KGP unpacks its JS/Wasm tools (Node.js and others) into the shared
        // Gradle home, and Gradle hashes a task's outputs before it runs, so two
        // concurrent fixtures installing the same tool read files the other is
        // replacing. Each fixture gets its own folder; the downloads stay in
        // Gradle's locked shared cache. Matched by KGP's `EnvSpec` base class
        // (Kotlin 2.1+), so a new tool is covered without listing it.
        testKitHome.resolve("init.d/kotlin-tools-per-fixture.gradle").writeText(
            """
            class KotlinTools {
                // Statically compiled: AGP's types are invisible to an init script,
                // so anything that resolves them fails ("VariantBuilder not
                // present"): `extensionsSchema` (declared types), and any dynamic
                // Groovy call on an AGP object (its metaclass). `asMap` is internal.
                @groovy.transform.CompileStatic
                static Map<String, Object> envSpecs(Project p) {
                    def all = ((org.gradle.api.internal.plugins.ExtensionContainerInternal) p.extensions).asMap
                    all.findAll { String name, Object ext ->
                        for (Class c = ext?.getClass(); c != null; c = c.getSuperclass()) {
                            if (c.name == 'org.jetbrains.kotlin.gradle.targets.js.EnvSpec') return true
                        }
                        false
                    }
                }
                static void keepInFixture(Project p) {
                    def dir = p.isolated.rootProject.projectDirectory.dir('.gradle/kotlin-tools')
                    envSpecs(p).each { name, spec -> spec.installationDirectory.set(dir.dir(name)) }
                }
            }
            // Each project handles itself, as Isolated Projects require. On every plugin,
            // because a module's Kotlin plugin adds tool plugins to the evaluated root.
            gradle.lifecycle.beforeProject { p ->
                p.plugins.all { KotlinTools.keepInFixture(p) }
            }
            """.trimIndent(),
        )
    }
    doFirst {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        val logs = testKitHome.resolve("test-kit-daemon").listFiles().orEmpty()
            .flatMap { it.listFiles().orEmpty().asList() }
            .filter { it.name.startsWith("daemon-") && it.name.endsWith(".log") }
        val workerClasspaths = testKitHome.resolve(".tmp").listFiles().orEmpty()
            .filter { it.name.startsWith("gradle-worker-classpath") }
        (logs + workerClasspaths)
            .filter { it.isFile && it.lastModified() < cutoff }
            .forEach { it.delete() }
    }
    // Fixture projects run to hundreds of MB per run. A failed run keeps its own
    // for debugging; a green run, and the next run's start, delete them. They are
    // deleted here, not by JUnit: TestKit daemons hold files in them until the test
    // JVM exits, which fails deletion on Windows. They live outside this module:
    // its Android Lint analysis read fixture sources under `build/` while the
    // suite was rewriting them, and failed `check` on a vanished file.
    val projects = rootDir.resolve(".gradle/compat-projects")
    systemProperty("fluxo.compat.projects.dir", projects.absolutePath)
    doFirst { projects.deleteRecursively() }
    doLast { projects.deleteRecursively() }
}
