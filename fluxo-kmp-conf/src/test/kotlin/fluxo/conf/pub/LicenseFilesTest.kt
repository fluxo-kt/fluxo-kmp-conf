package fluxo.conf.pub

import fluxo.conf.dsl.FluxoPublicationConfig
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

internal class LicenseFilesTest {

    @Test
    fun `the name is the license text's own title`() {
        assertEquals("MIT License", licenseNameIn("MIT License\n\nCopyright (c) 2026 A\n"))
        assertEquals("The MIT License (MIT)", licenseNameIn("\n# The MIT License (MIT)\n===\n"))
        assertEquals(
            "GNU GENERAL PUBLIC LICENSE, Version 3, 29 June 2007",
            licenseNameIn("   GNU GENERAL PUBLIC LICENSE\n     Version 3, 29 June 2007\n"),
        )
        // A project under its own license that mentions Apache for a part of its code.
        assertEquals(
            "MIT License",
            licenseNameIn("MIT License\n\nParts are under the Apache License, Version 2.0.\n"),
        )
    }

    @Test
    fun `the Apache license is recognised in its full text and in its short notice`() {
        val fullText = "    Apache License\n  Version 2.0, January 2004\n http://www.apache.org\n"
        val notice = "Copyright 2026 A\n\nLicensed under the Apache License, Version 2.0 (the\n"
        assertEquals(APACHE_LICENSE_NAME, licenseNameIn(fullText))
        assertEquals(APACHE_LICENSE_NAME, licenseNameIn(notice))
    }

    @Test
    fun `a text without a title gives no name`() {
        assertNull(licenseNameIn(""))
        assertNull(licenseNameIn("Copyright (c) 2026 A. License terms follow.\n"))
        assertNull(licenseNameIn("This is free and unencumbered software.\n"))
    }

    @Test
    fun `only what the build left unset is filled`() {
        fun license(name: String?, url: String?, text: String?, link: String?) =
            FluxoPublicationConfig("g", "1", licenseName = name, licenseUrl = url)
                .withLicenseDefaults(text, link)
                .run { licenseName to licenseUrl }

        val apache = APACHE_LICENSE_NAME to APACHE_LICENSE_URL
        assertEquals(apache, license(null, null, text = null, link = null))
        assertEquals(apache, license(null, null, "Apache License\nVersion 2.0", "link"))
        assertEquals("MIT License" to "link", license(null, null, "MIT License", "link"))
        assertEquals("See the LICENSE file" to "link", license(null, null, "Free.", "link"))
        assertEquals("Mine" to "link", license("Mine", null, "MIT License", "link"))
        assertEquals("Mine" to "url", license("Mine", "url", "MIT License", "link"))
        assertEquals("Mine" to null, license("Mine", null, text = null, link = null))
        // An empty name keeps the license out of the POM.
        assertEquals("", license("", null, "MIT License", "link").first)
    }

    @Test
    fun `the module's own file wins over the root's`(@TempDir root: File) {
        val module = root.resolve("module").apply { mkdirs() }
        assertEquals(emptyMap(), findLicenseFiles(module, root))
        val rootLicense = root.resolve("LICENSE").apply { writeText("root") }
        val rootNotice = root.resolve("NOTICE.txt").apply { writeText("root") }
        assertEquals(
            mapOf("LICENSE" to rootLicense, "NOTICE" to rootNotice),
            findLicenseFiles(module, root),
        )
        val own = module.resolve("LICENSE.md").apply { writeText("module") }
        assertEquals(own, findLicenseFiles(module, root)["LICENSE"])
    }

    @Test
    fun `license files with other names are found for the warning`(@TempDir root: File) {
        listOf("LICENSE", "LICENSE.txt", "LICENSE_HEADER", "NOTICE", "LICENSE-MIT")
            .forEach { root.resolve(it).writeText("") }
        assertEquals(listOf("LICENSE-MIT"), findUnpackedLicenseFiles(root))
    }
}
