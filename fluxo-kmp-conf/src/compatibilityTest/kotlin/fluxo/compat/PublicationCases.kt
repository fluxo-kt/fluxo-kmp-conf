package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome

/**
 * Publication enabled but FKC's setup can't run because the project has no version. A
 * publishing build must fail with that cause, not run on with an error line and stop later at a
 * missing task; a build that doesn't publish keeps passing, as it did before, with a warning that
 * names the cause and its fix.
 */
internal fun runPublicationSetupFailureCase(row: Map<String, String>, tempDir: Path) {
    val cause = "Publication of ':' has no version"
    fun case(tasks: List<String>, expectFailure: List<String>) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kotlin-jvm-publication",
        projectDir = tempDir.resolve(row.getValue("id") + "-publication-no-version"),
        tasks = tasks,
        expectFailure = expectFailure,
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        assertTasksSucceed = expectFailure.isEmpty(),
    ) { projectDir ->
        projectDir.resolve("build.gradle.kts").writeText(publicationBuildScript(row))
        writeKotlinJvmSources(projectDir)
    }.output

    val output = case(listOf("publishToMavenLocal"), expectFailure = listOf(cause))
    val whatWentWrong = output.substringAfter("* What went wrong:").substringBefore("* Try:")
    check(cause in whatWentWrong) { "The build must fail with:\n$output" }
    // Not publishing: one warning with the cause and its fix, no error line.
    val help = case(listOf("help"), expectFailure = emptyList())
    check(help.lines().any { it.startsWith("w: ") && cause in it }) {
        "Expected a warning with '$cause':\n$help"
    }
    check(help.lines().none { it.startsWith("e: ") }) { "Error line:\n$help" }
    // The same warning reaches Gradle's Problems API, so the problems report lists it.
    val report = tempDir.resolve(row.getValue("id") + "-publication-no-version")
        .resolve("build/reports/problems/problems-report.html").toFile()
    check(report.isFile && "setup-step-skipped" in report.readText()) {
        "No 'setup-step-skipped' in $report"
    }
}

/** Gradle's own publishing and no project version. */
private fun publicationBuildScript(row: Map<String, String>) =
    """
    plugins {
        id("org.jetbrains.kotlin.jvm") version "${row.getValue("kgpVersion")}"
        id("${pluginId()}") version "${pluginVersion()}"
    }

    group = "compat"

    fkcSetupKotlin {
        setupVerification = false
        enablePublication = true
        useVanniktechPublish = false
        enableGradleDoctor = false
        setupCoroutines = false
        publicationConfig()
    }
    """.trimIndent()

/**
 * Subprojects inherit `projectName`, the artifactId, from the root, so `:a` and `:b` both
 * publish `compat:lib` and the second upload overwrites the first; Gradle only logs that while
 * uploading. A publishing build must fail before any upload, naming both modules; a build that
 * publishes nothing warns. `:c` sets its own `projectName`, so it must not be reported. Each
 * module sets its own `version` while the root sets none, so the case also needs the module's
 * version to win over the root's `unspecified` (without that the build fails "has no version").
 */
internal fun runDuplicateCoordinatesCase(row: Map<String, String>, tempDir: Path) {
    val message = "both publish compat:lib"
    fun case(tasks: List<String>, expectFailure: List<String>) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-duplicate-coordinates",
        projectDir = tempDir.resolve(row.getValue("id") + "-duplicate-coordinates"),
        tasks = tasks,
        expectFailure = expectFailure,
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        assertTasksSucceed = expectFailure.isEmpty(),
    ) { root ->
        root.resolve("settings.gradle.kts").appendText("\ninclude(\":a\", \":b\", \":c\")\n")
        root.resolve("build.gradle.kts").writeText(
            "plugins {\n" +
                "    id(\"org.jetbrains.kotlin.jvm\") version \"${row.getValue("kgpVersion")}\"" +
                " apply false\n" +
                "    id(\"${pluginId()}\") version \"${pluginVersion()}\"\n}\n" +
                "fluxoConfiguration { projectName = \"lib\" }\n",
        )
        for (module in listOf("a", "b", "c")) {
            val dir = root.resolve(module).createDirectories()
            val own = if (module == "c") "        projectName = \"c\"\n" else ""
            dir.resolve("build.gradle.kts").writeText(
                "plugins { id(\"org.jetbrains.kotlin.jvm\") }\n" +
                    "group = \"compat\"\nversion = \"1.0.0\"\n" +
                    "fkcSetupKotlin {\n" +
                    "    setupVerification = false\n    enablePublication = true\n" +
                    "    useVanniktechPublish = false\n    enableGradleDoctor = false\n" +
                    "    setupCoroutines = false\n" + own + "}\n",
            )
            writeKotlinJvmSources(dir)
        }
    }.output

    val failed = case(listOf("publishToMavenLocal"), expectFailure = listOf(message))
    val whatWentWrong = failed.substringAfter("* What went wrong:").substringBefore("* Try:")
    check(":a" in whatWentWrong && ":b" in whatWentWrong && ":c " !in whatWentWrong) {
        "The build must fail naming :a and :b, never :c:\n$failed"
    }
    val help = case(listOf("help"), expectFailure = emptyList())
    check(help.lines().count { it.startsWith("w: ") && message in it } == 1) {
        "Expected one warning with '$message':\n$help"
    }
}

/**
 * Sigstore (`dev.sigstore.sign`) signs every publication in its publish chain and needs an OIDC
 * identity. A release publish to Maven Local or a `file:` repository must skip the sign tasks,
 * under the configuration cache, instead of asking for one; an upload elsewhere must sign. The
 * upload is requested by abbreviation (`pAPTRR`), which a gate reading requested task names
 * would take for no upload and ship unsigned. So must a Maven Central release, although Vanniktech
 * first writes it to a `file:` repository. The GitHub OIDC variables point at a closed local port,
 * so a sign task that runs fails at once instead of opening a browser.
 */
internal fun runSigstoreGateCase(row: Map<String, String>, tempDir: Path) {
    fun case(tasks: List<String>, expectFailure: List<String>) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-sigstore-gate",
        projectDir = tempDir.resolve(row.getValue("id") + "-sigstore-gate"),
        tasks = tasks,
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        expectFailure = expectFailure,
        environment = mapOf(
            "ACTIONS_ID_TOKEN_REQUEST_URL" to "http://127.0.0.1:9/token",
            "ACTIONS_ID_TOKEN_REQUEST_TOKEN" to "compat",
        ),
    ) { projectDir ->
        val repositories = """

            publishing.repositories {
                maven(layout.buildDirectory.dir("repo")) { name = "localDir" }
                maven("http://127.0.0.1:9/repo") {
                    name = "remote"
                    isAllowInsecureProtocol = true
                }
            }
        """.trimIndent()
        val useVanniktech = MAVEN_CENTRAL_TASK in tasks
        val vanniktech = if (useVanniktech) VANNIKTECH else ""
        val script = publicationBuildScript(row)
            .replace(
                "plugins {",
                "plugins {\n    $vanniktech\n    id(\"dev.sigstore.sign\") version \"2.3.0\"",
            )
            .replace("group = \"compat\"", "group = \"compat\"\nversion = \"1.0.0\"")
            .replace("useVanniktechPublish = false", "useVanniktechPublish = $useVanniktech")
        projectDir.resolve("build.gradle.kts").writeText(script + "\n" + repositories)
        writeKotlinJvmSources(projectDir)
    }

    fun signOutcomes(result: BuildResult) =
        result.tasks.filter { it.path.startsWith(":sigstoreSign") }.map { it.outcome }

    // The gate reads every build's task graph and must not create tasks for it, which
    // `assertNoNeedlessWork` checks.
    case(listOf("help"), expectFailure = emptyList())
    val local = case(
        listOf("publishToMavenLocal", "publishAllPublicationsToLocalDirRepository"),
        expectFailure = emptyList(),
    )
    check(signOutcomes(local).let { it.isNotEmpty() && it.all { o -> o == TaskOutcome.SKIPPED } }) {
        "Sigstore sign tasks must be skipped on a local publish: ${signOutcomes(local)}\n" +
            local.output
    }
    val remote = case(listOf("pAPTRR"), expectFailure = listOf(":sigstoreSign"))
    check(TaskOutcome.FAILED in signOutcomes(remote)) {
        "Sigstore must sign a release upload: ${signOutcomes(remote)}\n${remote.output}"
    }
    // FKC refuses a release without a PGP key, so nothing is uploaded, and the build goes on.
    val central = case(
        listOf(MAVEN_CENTRAL_TASK, "--continue"),
        expectFailure = listOf("Refusing to publish non-snapshot"),
    )
    check(TaskOutcome.FAILED in signOutcomes(central)) {
        "Sigstore must sign a Maven Central release: ${signOutcomes(central)}\n${central.output}"
    }
    // A release re-run signs a version the repository already has: sign tasks alone, no publish.
    val signOnly = case(
        listOf("sigstoreSignMavenPublication"),
        expectFailure = listOf(":sigstoreSign"),
    )
    check(TaskOutcome.FAILED in signOutcomes(signOnly)) {
        "Sigstore must sign when its task is requested without a publish: " +
            "${signOutcomes(signOnly)}\n${signOnly.output}"
    }
}

private const val MAVEN_CENTRAL_TASK = "publishToMavenCentral"

/**
 * A module without Kotlin (a `java-platform` BOM) has no target setup, which is where the Kotlin
 * setups start publication, so `fkcSetupRaw { enablePublication = true }` once published it with
 * no group, version or POM fields (`<groupId>bom-root</groupId>…<version>unspecified</version>`),
 * and every module importing the BOM carried that broken coordinate.
 */
internal fun runJavaPlatformPublicationCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve(row.getValue("id") + "-java-platform-publication")
    runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-java-platform",
        projectDir = projectDir,
        tasks = listOf("bom:generatePomFileForMavenPublication"),
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
    ) { root ->
        root.resolve("settings.gradle.kts").appendText("\ninclude(\":bom\")\n")
        root.resolve("build.gradle.kts").writeText(
            "plugins {\n" +
                "    id(\"org.jetbrains.kotlin.jvm\") version \"${row.getValue("kgpVersion")}\"" +
                " apply false\n" +
                "    id(\"com.vanniktech.maven.publish\") version \"0.37.0\" apply false\n" +
                "    id(\"${pluginId()}\") version \"${pluginVersion()}\"\n}\n" +
                "fkcSetupRaw {\n    group = \"compat\"\n    version = \"1.0.0\"\n" +
                "    githubProject = \"compat/compat\"\n}\n",
        )
        val bom = root.resolve("bom").createDirectories()
        bom.resolve("build.gradle.kts").writeText(
            "plugins {\n    `java-platform`\n    id(\"com.vanniktech.maven.publish\")\n}\n" +
                "fkcSetupRaw {\n    enablePublication = true\n    projectName = \"compat-bom\"\n" +
                "    description = \"Compat BOM\"\n}\n",
        )
    }
    val pom = projectDir.resolve("bom/build/publications/maven/pom-default.xml").toFile().readText()
    for (expected in listOf(
        "<groupId>compat</groupId>",
        "<artifactId>compat-bom</artifactId>",
        "<version>1.0.0</version>",
        "<packaging>pom</packaging>",
        "<description>Compat BOM</description>",
        "<url>https://github.com/compat/compat</url>",
    )) {
        check(expected in pom) { "BOM POM lacks $expected:\n$pom" }
    }
}

/**
 * Every `check` publishes to the local repository, and Maven never overwrites a snapshot, so the
 * folder grew by a whole copy of the library per run. Publishing twice must leave one copy, and
 * must not touch a release version already there.
 */
internal fun runLocalSnapshotRepositoryCase(row: Map<String, String>, tempDir: Path) {
    val dir = tempDir.resolve(row.getValue("id") + "-local-snapshots")
    val artifact = dir.resolve("_/local-repo/compat/compat-local-snapshots")
    val release = artifact.resolve("0.9.0").createDirectories().resolve("kept.txt")
    release.writeText("a release published earlier")
    repeat(2) {
        runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-local-snapshots",
            projectDir = dir,
            tasks = listOf("publishAllPublicationsToLocalDevRepository"),
            forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        ) { projectDir ->
            projectDir.resolve("build.gradle.kts").writeText(
                publicationBuildScript(row).replace(
                    "group = \"compat\"",
                    "group = \"compat\"\nversion = \"1.0.0-SNAPSHOT\"",
                ),
            )
            writeKotlinJvmSources(projectDir)
        }
    }
    val poms = artifact.toFile().walk().filter { it.extension == "pom" }.toList()
    check(poms.size == 1 && release.exists()) {
        "Want one snapshot copy and the release kept, found: $poms, release ${release.exists()}"
    }
}

/**
 * CI secrets often hold the signing key with escaped line breaks. FKC repairs such a key, but
 * Vanniktech reads the raw `signingInMemoryKey` property when it turns signing on, and the last
 * key set wins: with the raw one every release build fails after its tag is pushed. Gradle also
 * drops a key whose password is null ("No configured signatory"), though a key may have none.
 * Given an empty one instead, a forgotten password surfaces as Bouncy Castle's "checksum
 * mismatch in checksum of 20 bytes", so FKC must name the setting itself.
 */
internal fun runSigningKeyCase(row: Map<String, String>, tempDir: Path) {
    signPublication(row, tempDir, ESCAPED_SIGNING_KEY, password = "compat", useVanniktech = true)
    signPublication(row, tempDir, KEY_WITHOUT_PASSWORD)
    signPublication(
        row,
        tempDir,
        ESCAPED_SIGNING_KEY,
        expectFailure = listOf("SIGNING_PASSWORD (or signingInMemoryKeyPassword) is not set"),
    )
}

private fun signPublication(
    row: Map<String, String>,
    tempDir: Path,
    key: String,
    password: String? = null,
    useVanniktech: Boolean = false,
    expectFailure: List<String> = emptyList(),
) {
    runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-signing-key",
        projectDir = tempDir.resolve(row.getValue("id") + "-signing-key"),
        tasks = listOf("signMavenPublication"),
        expectFailure = expectFailure,
        assertTasksSucceed = expectFailure.isEmpty(),
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        environment = listOfNotNull(
            "ORG_GRADLE_PROJECT_signingInMemoryKey" to key,
            password?.let { "ORG_GRADLE_PROJECT_signingInMemoryKeyPassword" to it },
        ).toMap(),
    ) {
        val plugin = if (useVanniktech) VANNIKTECH else ""
        it.resolve("build.gradle.kts").writeText(
            publicationBuildScript(row)
                .replace("plugins {", "plugins {\n    $plugin")
                .replace("group = \"compat\"", "group = \"compat\"\nversion = \"1.0.0\"")
                .replace("useVanniktechPublish = false", "useVanniktechPublish = $useVanniktech"),
        )
        writeKotlinJvmSources(it)
    }
}

/** Made for this test only: it signs nothing that is published. */
private val ESCAPED_SIGNING_KEY = listOf(
    "-----BEGIN PGP PRIVATE KEY BLOCK-----",
    "",
    "lIYEazBRWxYJKwYBBAHaRw8BAQdA8MzQ7ODX3CvEOMhPyxFAaqXBVh1Ih8/9vzKf",
    "80QbsSj+BwMC0UcTlvE47mD/8nxqAZg1amPq2O+VLhdfJjUf017WTC0se6xJ3GTB",
    "RB/etBq4q6cBs/IOxVHW1ee4Hw4hkA89SGmlfrkP/pXH2QyeltVj7LQ2Zmx1eG8g",
    "Y29tcGF0IHRlc3QsIHNpZ25zIG5vdGhpbmcgcmVhbCA8Y29tcGF0QGludmFsaWQ+",
    "iK8EExYKAFcWIQRwClr8vb4R8Rr6Ff20ocA/REGCJAUCazBRWxsUgAAAAAAEAA5t",
    "YW51MiwyLjUrMS4xMiwwLDMCGwMFCwkIBwICIgIGFQoJCAsCBBYCAwECHgcCF4AA",
    "CgkQtKHAP0RBgiRF0QEA2V1pyVvxr8OHhnrp0TNg/lbPuZglzp+TplQT7mt2rQwA",
    "/iCNycwhHOeGicSmt5G/lBNUA5XL9IyrTqdEtpDFTzUF",
    "=xbk+",
    "-----END PGP PRIVATE KEY BLOCK-----",
).joinToString("\\n")

/** Made for this test only, like the one above. */
private val KEY_WITHOUT_PASSWORD = listOf(
    "-----BEGIN PGP PRIVATE KEY BLOCK-----",
    "",
    "lFgEazFSNRYJKwYBBAHaRw8BAQdAyftelX30HvAKkD/Y3hkpbtD3YFSAva5WsOjo",
    "iybYKdgAAP4oxCvOj2B/MLdSfVOs9nfGB4brb+kCtYCe+GGPPfHvbhJRtDZmbHV4",
    "byBjb21wYXQgdGVzdCwgc2lnbnMgbm90aGluZyByZWFsIDxjb21wYXRAaW52YWxp",
    "ZD6IrwQTFgoAVxYhBJGw2224tilXQS+4TMhmW3h2UR+0BQJrMVI1GxSAAAAAAAQA",
    "Dm1hbnUyLDIuNSsxLjEyLDAsMwIbAwULCQgHAgIiAgYVCgkICwIEFgIDAQIeBwIX",
    "gAAKCRDIZlt4dlEftHy3AQDMFhud+6cBdevVjE3hrO8Gv9t0X6FY/Ot13qfgSMko",
    "LAEA9vTq4NfraDD0VhRmxX25MbOYw3MQQGrx77okDcSNfQA=",
    "=yk3E",
    "-----END PGP PRIVATE KEY BLOCK-----",
).joinToString("\n")
