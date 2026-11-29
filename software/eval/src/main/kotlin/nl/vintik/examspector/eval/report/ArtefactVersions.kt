package nl.vintik.examspector.eval.report

import java.io.File
import java.security.MessageDigest

/**
 * Short, content-free fingerprints of the artefacts that decide a run's behaviour, so a report can say exactly which
 * prompt and which policy set it measured. A fingerprint is the first 12 hex characters of a SHA-256; it identifies
 * a version and reveals nothing of the text. Reads the repository files the stack is deployed from; null when a file
 * is missing (reported as unavailable, never guessed).
 *
 * A fingerprint is of the repository copy: it equals what is deployed only if the stack was deployed from the same
 * revision. The report's git sha says which revision that was.
 */
object ArtefactVersions {
    private const val LENGTH = 12

    /** `deployment/aws/sam/agent/system-prompt.md`. */
    fun prompt(repoRoot: File): String? =
        File(repoRoot, "deployment/aws/sam/agent/system-prompt.md").takeIf { it.isFile }?.let { "prompt-" + fingerprint(it.readBytes()) }

    /** Every `deployment/aws/sam/policies` Cedar file, in name order, each prefixed by its name. */
    fun policies(repoRoot: File): String? {
        val files = File(repoRoot, "deployment/aws/sam/policies").listFiles { f -> f.isFile && f.name.endsWith(".cedar") }
            ?.sortedBy { it.name }
            ?.takeIf { it.isNotEmpty() } ?: return null
        val bytes = files.flatMap { (it.name + "\n").toByteArray().toList() + it.readBytes().toList() + '\n'.code.toByte() }
        return "policies-${files.size}-" + fingerprint(bytes.toByteArray())
    }

    /** Walks up from [start] to the directory holding `settings.gradle.kts`; null when there is none. */
    fun repoRoot(start: File = File("").absoluteFile): File? =
        generateSequence(start) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").isFile }

    private fun fingerprint(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(LENGTH)
}
