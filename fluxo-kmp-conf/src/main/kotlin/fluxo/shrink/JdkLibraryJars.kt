package fluxo.shrink

import java.io.File
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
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
    if (!jmods.isNullOrEmpty()) return jmods.sortedBy { it.name }.asSequence()

    val modules = javaHome.resolve("lib/modules")
    if (!modules.isFile) return emptySequence()
    val release = javaHome.resolve("release").takeIf { it.isFile }?.readBytes() ?: ByteArray(0)
    val key = MessageDigest.getInstance("SHA-256").run {
        update(release)
        update("${modules.length()}:${modules.lastModified()}".toByteArray())
        digest().joinToString("") { "%02x".format(it) }.take(KEY_LENGTH)
    }
    val jar = cacheDir.resolve("jdk-runtime-$key.jar")
    if (jar.isFile) return sequenceOf(jar)

    cacheDir.mkdirs()
    // A unique temporary name, moved into place whole: two shrink tasks exporting at once never
    // leave a half-written jar under the final name.
    val partial = File.createTempFile("jdk-runtime-$key", ".partial", cacheDir)
    try {
        exportRuntimeClasses(javaHome, partial)
        Files.move(partial.toPath(), jar.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        partial.delete()
    }
    return sequenceOf(jar)
}

/** Writes every class of every module in [javaHome]'s runtime image into [target], by package path. */
private fun exportRuntimeClasses(javaHome: File, target: File) {
    val env = mapOf("java.home" to javaHome.absolutePath)
    FileSystems.newFileSystem(URI.create("jrt:/"), env).use { jrt ->
        val names = HashSet<String>()
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            Files.newDirectoryStream(jrt.getPath("/modules")).use { moduleDirs ->
                for (moduleDir in moduleDirs.sortedBy { it.toString() }) {
                    Files.walk(moduleDir).use { paths ->
                        for (path in paths.sorted()) {
                            val name = moduleDir.relativize(path).toString()
                            // `module-info.class` is excluded as from the jmods; a split package
                            // never repeats a class name across modules, so the first copy wins.
                            if (!name.endsWith(".class") || name == "module-info.class" ||
                                !names.add(name)
                            ) {
                                continue
                            }
                            zip.putNextEntry(ZipEntry(name))
                            Files.copy(path, zip)
                            zip.closeEntry()
                        }
                    }
                }
            }
        }
    }
}

private const val KEY_LENGTH = 16
