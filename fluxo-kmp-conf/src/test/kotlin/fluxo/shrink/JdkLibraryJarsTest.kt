package fluxo.shrink

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

internal class JdkLibraryJarsTest {

    @TempDir
    lateinit var tmp: File

    /** The running JDK's image without its jmods: the JEP 493 layout, whatever JDK runs the test. */
    private fun homeWithoutJmods(): File {
        val real = File(System.getProperty("java.home"))
        val home = tmp.resolve("jdk").apply { mkdirs() }
        Files.createSymbolicLink(home.resolve("lib").toPath(), real.resolve("lib").toPath())
        Files.createSymbolicLink(home.resolve("release").toPath(), real.resolve("release").toPath())
        return home
    }

    @Test
    fun `exports the runtime image when the JDK has no jmods`() {
        val jars = jdkLibraryJars(homeWithoutJmods(), tmp.resolve("cache")).toList()

        assertEquals(1, jars.size)
        ZipFile(jars.single()).use { zip ->
            assertTrue(zip.getEntry("java/lang/Object.class") != null, "java.base is missing")
            assertTrue(zip.getEntry("java/sql/Connection.class") != null, "java.sql is missing")
            assertTrue(zip.getEntry("module-info.class") == null, "module-info.class leaked")
        }
    }

    @Test
    fun `reuses the exported jar for the same JDK image`() {
        val home = homeWithoutJmods()
        val cache = tmp.resolve("cache")
        val first = jdkLibraryJars(home, cache).single()
        first.setLastModified(MARKER_TIME)

        val second = jdkLibraryJars(home, cache).single()

        assertEquals(first, second)
        assertEquals(MARKER_TIME, second.lastModified(), "the jar was written again")
        assertEquals(listOf(first.name), cache.list()!!.toList(), "a partial file was left behind")
    }

    @Test
    fun `returns the jmods when the JDK has them`() {
        val home = tmp.resolve("jdk").apply { resolve("jmods").mkdirs() }
        val jmod = home.resolve("jmods/java.base.jmod").apply { writeText("") }
        home.resolve("jmods/notes.txt").writeText("")

        assertEquals(listOf(jmod), jdkLibraryJars(home, tmp.resolve("cache")).toList())
    }

    @Test
    fun `returns nothing for a folder that is no JDK`() {
        assertEquals(emptyList(), jdkLibraryJars(tmp, tmp.resolve("cache")).toList())
    }

    private companion object {
        const val MARKER_TIME = 1_000_000_000_000L
    }
}
