package fluxo.shrink

import java.io.File
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The JDK's runtime classes as files ProGuard can read as `-libraryjars`.
 *
 * Why: ProGuard reads jars and jmods only, never the `jrt:/` runtime image. JDK 24+ builds may
 * ship without `jmods/` (JEP 493; Temurin 25 does), and walking a missing folder silently gave
 * ProGuard no `java.base`, so every call type failed on "can't find referenced class
 * java.lang.Object". Such a JDK still carries its own `jrt:/` filesystem (`lib/jrt-fs.jar`), and
 * the JDK API opens it for another Java home, so its classes are exported into one jar.
 *
 * The export is written once per JDK image into [cacheDir] (keyed by the image's `release` file
 * and `lib/modules` size and time, so an updated JDK in the same folder gets a new jar) and
 * reused by every later shrink, because each re-export writes the whole class library again.
 * Kept free of Gradle and Kotlin Gradle plugin types so it is unit-testable on a plain classpath.
 */
internal fun jdkLibraryJars(javaHome: File, cacheDir: File): Sequence<File> {
    val jmods = javaHome.resolve("jmods").listFiles { file ->
        file.isFile && file.name.endsWith(".jmod", ignoreCase = true)
    }
    return when {
        !jmods.isNullOrEmpty() -> jmods.sortedBy { it.name }.asSequence()
        else -> runtimeImageJar(javaHome, cacheDir)?.let { sequenceOf(it) }.orEmpty()
    }
}

/** The cached export of [javaHome]'s `jrt:/` classes, or null when it has no runtime image. */
private fun runtimeImageJar(javaHome: File, cacheDir: File): File? {
    val modules = javaHome.resolve("lib/modules")
    if (!modules.isFile) return null
    val release = javaHome.resolve("release").takeIf { it.isFile }?.readBytes() ?: ByteArray(0)
    val key = MessageDigest.getInstance("SHA-256").run {
        update(release)
        update("${modules.length()}:${modules.lastModified()}".toByteArray())
        digest().joinToString("") { "%02x".format(Locale.ROOT, it) }.take(KEY_LENGTH)
    }
    val jar = cacheDir.resolve("jdk-runtime-$key.jar")
    if (!jar.isFile) {
        cacheDir.mkdirs()
        // A unique temporary name, moved into place whole: two shrink tasks exporting at once
        // never leave a half-written jar under the final name.
        val partial = File.createTempFile("jdk-runtime-$key", ".partial", cacheDir)
        try {
            exportRuntimeClasses(javaHome, partial)
            Files.move(partial.toPath(), jar.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            partial.delete()
        }
    }
    return jar
}

/** Writes every class of every module in [javaHome]'s runtime image into [target]. */
private fun exportRuntimeClasses(javaHome: File, target: File) {
    val env = mapOf("java.home" to javaHome.absolutePath)
    FileSystems.newFileSystem(URI.create("jrt:/"), env).use { jrt ->
        // Sorted full paths keep module order, then path order, so the jar is reproducible.
        // A split package never repeats a class name across modules, so the first copy wins.
        val classes = Files.walk(jrt.getPath("/modules")).use { it.sorted().toList() }
            .mapNotNull { path -> classEntryName(path)?.let { it to path } }
            .distinctBy { it.first }
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            // The jar is a local cache read once per shrink, never shipped: the fastest level
            // halves the export (a whole JDK image: about 2.7 s against 5.4 s in the unit test).
            zip.setLevel(Deflater.BEST_SPEED)
            for ((name, path) in classes) {
                zip.putNextEntry(ZipEntry(name))
                Files.copy(path, zip)
                zip.closeEntry()
            }
        }
    }
}

/**
 * `/modules/<module>/<package path>/<Name>.class` → `<package path>/<Name>.class`, the jar entry;
 * null for directories, resources and `module-info.class` (excluded, as from the jmods).
 */
private fun classEntryName(path: Path): String? {
    if (path.nameCount < MODULE_CLASS_MIN_NAMES) return null
    val name = path.subpath(2, path.nameCount).toString()
    return name.takeIf { it.endsWith(".class") && it != "module-info.class" }
}

/** `modules`, the module name, and at least the class file itself. */
private const val MODULE_CLASS_MIN_NAMES = 3

private const val KEY_LENGTH = 16
