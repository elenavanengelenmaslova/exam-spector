package nl.vintik.examspector.infra.aws.agentorchestrator.contract.scenario

import java.io.File
import java.util.concurrent.TimeUnit

/** Captured outcome of one shell invocation. */
internal data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String, val timedOut: Boolean)

/**
 * Runs shell scripts from tests (task 1.3, Requirement 9.1): `bash -c` through [ProcessBuilder] with a
 * timeout and captured stdout, stderr and exit code. Makes no network or AWS calls of its own.
 */
internal object ShellBridge {

    private const val MARKER_PATH = "scripts/tests/run-tests.sh"
    private const val DEFAULT_TIMEOUT_SECONDS = 120L

    /** Walks up from the working directory to the repository root (the directory holding the shell suite). */
    fun repositoryRoot(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            if (File(dir, MARKER_PATH).isFile) return dir
            dir = dir.parentFile
        }
        error("could not locate $MARKER_PATH walking up from ${File(".").absolutePath}")
    }

    /** The subset of [tools] that cannot be run on this machine. Empty means all are available. */
    fun missing(vararg tools: String = REQUIRED_TOOLS): List<String> =
        tools.filterNot { available(it) }

    /** True when [tool] resolves on the PATH and is executable. */
    fun available(tool: String): Boolean =
        runCatching { run("command -v ${quote(tool)}", timeoutSeconds = 10).exitCode == 0 }
            .getOrDefault(false)

    fun run(
        command: String,
        workingDir: File = repositoryRoot(),
        timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS,
    ): ShellResult {
        val stdoutFile = File.createTempFile("shell-bridge-out", ".txt")
        val stderrFile = File.createTempFile("shell-bridge-err", ".txt")
        try {
            val process = ProcessBuilder("bash", "-c", command)
                .directory(workingDir)
                .redirectOutput(stdoutFile)
                .redirectError(stderrFile)
                .start()
            process.outputStream.close()
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly().waitFor()
            }
            return ShellResult(
                exitCode = if (finished) process.exitValue() else -1,
                stdout = stdoutFile.readText(),
                stderr = stderrFile.readText(),
                timedOut = !finished,
            )
        } finally {
            stdoutFile.delete()
            stderrFile.delete()
        }
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    val REQUIRED_TOOLS: Array<String> = arrayOf("bash", "jq", "python3")
}
