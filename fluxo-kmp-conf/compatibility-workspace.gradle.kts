import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

// Gradle serializes tasks only within one build. Another daemon can otherwise
// replace the init scripts and delete live fixtures. The service closes even on
// test failure, when doLast deliberately leaves the failed projects for inspection.
abstract class CompatibilityWorkspace : BuildService<BuildServiceParameters.None>, AutoCloseable {
    @get:javax.inject.Inject
    abstract val files: FileSystemOperations

    private var channel: FileChannel? = null

    fun acquire(home: File) {
        home.mkdirs()
        val lease = FileChannel.open(home.resolve("suite.lock").toPath(), CREATE, WRITE)
        channel = lease
        lease.lock()
    }

    override fun close() {
        channel?.close()
    }

    fun fixtureSlots(workers: Int): Int {
        // Up to two fixture daemons per slot live at once, as idle ones of another Gradle or JDK
        // stay, at about 1 GB each with their share of the Kotlin daemons. With 2 GB per slot the
        // Mac came under memory pressure and the suite took longer. Off the Mac all memory is
        // counted, so first take off the outer build's two daemons (7 GB of heap limits).
        // Check after waiting for the lease.
        val os = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
        val budget = if (os.name == "Mac OS X") macHeadroom() else os.totalMemorySize - (7L shl 30)
        // A quarter of the cores stays free: with a slot per core the suite took longer.
        val slots = os.availableProcessors * 3 / 4
        return minOf(workers, slots, (budget / (3L shl 30)).toInt()).coerceAtLeast(1)
    }

    private fun macHeadroom(): Long {
        // The JVM counts free pages alone on this Mac. Include reclaimable files,
        // but never add inactive pages again or spend the kernel's free target.
        val probe = ProcessBuilder(
            "/usr/sbin/sysctl", "-n", "hw.pagesize", "vm.page_free_count",
            "vm.page_pageable_external_count", "vm.vm_page_free_target",
            "kern.memorystatus_vm_pressure_level",
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val values = probe.inputStream.bufferedReader().use { it.readLines() }.mapNotNull { it.toLongOrNull() }
        if (probe.waitFor() != 0 || values.size != 5) return 0
        val (pageSize, free, files, reserve, pressure) = values
        return if (pressure > 1) 0 else (free + files - reserve) * pageSize
    }
}

// Capturing gradle.startParameter.maxWorkerCount stores the old invocation's
// limit in the configuration cache. Inject the current invocation at execution.
interface CompatibilityInvocation {
    @get:javax.inject.Inject
    val parameters: StartParameter
}

tasks.named<Test>("compatibilityTest") {
    val workspace = gradle.sharedServices.registerIfAbsent(
        "fluxoCompatibilityWorkspace",
        CompatibilityWorkspace::class.java,
    ) {}
    val invocation = objects.newInstance<CompatibilityInvocation>()
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    // Follow the user's Gradle volume, but keep fixture init scripts out of normal builds.
    // Checkout cleanup used to discard the downloads along with generated projects.
    val testKitHome = gradle.gradleUserHomeDir.resolve("fluxo-compat")
    usesService(workspace)
    // Fixture projects run to hundreds of MB per run. A failed run keeps its own
    // for debugging; a green run, and the next run's start, delete them. They are
    // deleted here, not by JUnit: TestKit daemons hold files in them until the test
    // JVM exits, which fails deletion on Windows. They live outside this module:
    // its Android Lint analysis read fixture sources under `build/` while the
    // suite was rewriting them, and failed `check` on a vanished file.
    val projects = testKitHome.resolve("projects")
    systemProperty("fluxo.compat.projects.dir", projects.absolutePath)
    doFirst {
        val suite = workspace.get()
        suite.acquire(testKitHome)
        // A cached task graph cannot predict available RAM. Limit replacement
        // threads too, since every fixture blocks on a separate Gradle build.
        val workers = invocation.parameters.maxWorkerCount
        val slots = suite.fixtureSlots(workers)
        val test = this as Test
        // TestKit starts independent builds. Without a share each one takes the whole host.
        test.systemProperty("fluxo.compat.workersPerBuild", workers / slots)
        // Gradle locks a home's file hashes and access journal across processes. With all slots in
        // one home, most build threads stood in that queue, so four slots share one. NEVER add
        // homes to shorten it further: three slots sharing one run as fast as with one each, and
        // each home writes its own copy of downloads and caches (about 10 GB), again after every
        // toolchain bump; deleting it undoes no SSD wear.
        val homes = List((slots + 3) / 4) { i ->
            if (i == 0) testKitHome else testKitHome.resolve("home-$i")
        }
        val slotHomes = List(slots) { homes[it % homes.size] }
        test.systemProperty("fluxo.compat.slot.homes", slotHomes.joinToString(File.pathSeparator))
        test.systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", slots)
        test.systemProperty("junit.jupiter.execution.parallel.config.fixed.max-pool-size", slots)
        suite.files.delete { delete(projects) }
        // Spotless takes line endings from the nearest `.gitattributes` above a file, and without
        // one from the operating system: on Windows it then rejects every fixture source.
        projects.mkdirs()
        projects.resolve(".gitattributes").writeText("* text=auto eol=lf\n")

        // Gradle's own cleanup bounds the caches and distributions of this home
        // (versions unused for 30 days go), but deletes daemon logs only under
        // `daemon/`: TestKit daemons log to `test-kit-daemon/` and leave worker
        // classpath files in `.tmp/`, which grow with every run. No fixture
        // daemon outlives the test JVM, so a day's files are enough for debugging.
        // Only those two kinds: `.tmp/.cache` is the Kotlin compiler's klib
        // expansion cache, which a partial delete would corrupt.
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        val logs = homes.flatMap { it.resolve("test-kit-daemon").listFiles().orEmpty().asList() }
            .flatMap { it.listFiles().orEmpty().asList() }
            .filter { it.name.startsWith("daemon-") && it.name.endsWith(".log") }
        val workerClasspaths = homes.flatMap { it.resolve(".tmp").listFiles().orEmpty().asList() }
            .filter { it.name.startsWith("gradle-worker-classpath") }
        (logs + workerClasspaths)
            .filter { it.isFile && it.lastModified() < cutoff }
            .forEach { it.delete() }

        // Different checkouts can share this home. Repair stale scripts without
        // invalidating unchanged files on every suite.
        fun installScript(name: String, script: String) = homes.forEach { home ->
            val file = home.resolve("init.d").apply { mkdirs() }.resolve(name)
            if (!file.isFile || file.readText() != script) file.writeText(script)
        }

        // Each plugin rebuild makes new artifact-transform keys in this home, so with
        // Gradle's default retention (7 days for created resources) it grew by tens
        // of GB in days. Fixtures need only what the current plugin build uses.
        // Downloads (default 30 days) shrink to a week: a matrix bump strands the
        // previous toolchain's artifacts, and a re-download costs one run.
        installScript(
            "cache-retention.gradle",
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
        installScript(
            "kotlin-tools-per-fixture.gradle",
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
    doLast { workspace.get().files.delete { delete(projects) } }
}
