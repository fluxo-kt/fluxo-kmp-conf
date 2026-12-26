package fluxo.compat

import java.nio.file.Files
import java.nio.file.Path

/**
 * Gives a fixture its own repository with one commit. Fixtures have none around them, so a case
 * about commits needs this one, and the commits it sees are then its own.
 */
internal fun initGitRepository(projectDir: Path) {
    Files.createDirectories(projectDir)
    git(projectDir, "init", "-q")
    git(projectDir, "commit", "-q", "--allow-empty", "-m", "first")
}

internal fun git(projectDir: Path, vararg args: String): String {
    val config = listOf("user.name=compat", "user.email=compat@invalid", "commit.gpgSign=false")
    val process = ProcessBuilder(listOf("git") + config.flatMap { listOf("-c", it) } + args)
        .directory(projectDir.toFile())
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().readText().trim()
    check(process.waitFor() == 0) { "git ${args.joinToString(" ")}: $output" }
    return output
}
