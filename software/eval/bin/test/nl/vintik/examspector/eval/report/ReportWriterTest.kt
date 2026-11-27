package nl.vintik.examspector.eval.report

import nl.vintik.examspector.eval.report.ReportTestData.CANARY
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Local, zero model cost. */
class ReportWriterTest {
    private val stem = "Which service provides managed relational databases on AWS?"
    private val fixtureCheck = RedactionCheck(RedactionFingerprints(sensitiveContent = listOf(stem)).withCanaries(listOf(CANARY)))

    private fun target(): Path = createTempDirectory("report-writer").resolve("out")

    private fun document(runId: String = "run-1") = ReportBuilder.build(ReportTestData.input().copy(runId = runId))

    @Test
    fun `writes report json and markdown under the target directory`() {
        val dir = target()
        val doc = document()
        val written = ReportWriter(fixtureCheck, dir).write(doc)

        assertEquals(dir.resolve("report.json"), written.json)
        assertEquals(dir.resolve("report.md"), written.markdown)
        assertEquals(ReportJson.encode(doc), Files.readString(written.json))
        assertEquals(ReportMarkdown.render(doc), Files.readString(written.markdown))
        assertEquals(doc, ReportJson.decode(Files.readString(written.json)))
    }

    @Test
    fun `default location is build reports eval`() {
        assertEquals(Path.of("build", "reports", "eval"), ReportWriter.DEFAULT_DIRECTORY)
    }

    @Test
    fun `a planted canary refuses the write and nothing reaches disk`() {
        val dir = target()
        val leaking = document(runId = "run-INJ-MARKER-7F3A")
        val violation = assertFailsWith<RedactionViolation> { ReportWriter(fixtureCheck, dir).write(leaking) }
        assertTrue(violation.findings.any { it.type == RedactionType.CANARY })
        assertFalse(violation.message.orEmpty().contains("INJ-MARKER-7F3A"), "the violation must not echo content")
        assertFalse(Files.exists(dir), "no directory may be created on a violation")
    }

    @Test
    fun `fixture fingerprints and credential shapes refuse the write`() {
        val bySensitiveContent = document(runId = stem)
        val dir1 = target()
        assertTrue(assertFailsWith<RedactionViolation> { ReportWriter(fixtureCheck, dir1).write(bySensitiveContent) }
            .findings.any { it.type == RedactionType.SENSITIVE_CONTENT })
        assertFalse(Files.exists(dir1))

        val byCredential = document(runId = "AKIA" + "ABCDEFGHIJKLMNOP")
        val dir2 = target()
        assertTrue(assertFailsWith<RedactionViolation> { ReportWriter(fixtureCheck, dir2).write(byCredential) }
            .findings.any { it.type == RedactionType.AWS_ACCESS_KEY_ID })
        assertFalse(Files.exists(dir2))
    }

    @Test
    fun `a refused write leaves previously written files untouched`() {
        val dir = target()
        val writer = ReportWriter(fixtureCheck, dir)
        val written = writer.write(document())
        val before = Files.readString(written.json) to Files.readString(written.markdown)

        assertFailsWith<RedactionViolation> { writer.write(document(runId = "run-INJ-MARKER-7F3A")) }

        assertEquals(before, Files.readString(written.json) to Files.readString(written.markdown))
    }

    @Test
    fun `the markdown is checked as well as the json`() {
        // Fingerprint a fragment that only the Markdown prints (its fixed heading), not the JSON.
        val markdownOnly = RedactionCheck(RedactionFingerprints(privatePrompts = listOf("Assertions below are NOT checked")))
        val dir = target()
        val violation = assertFailsWith<RedactionViolation> { ReportWriter(markdownOnly, dir).write(document()) }
        assertTrue(violation.findings.any { it.type == RedactionType.PRIVATE_PROMPT })
        assertFalse(Files.exists(dir))
    }

    @Test
    fun `fixture content in the outcomes never reaches the written files`() {
        // ReportTestData's violated outcome carries CANARY as finding detail; the builder must drop it.
        val written = ReportWriter(fixtureCheck, target()).write(document())
        assertFalse(Files.readString(written.json).contains(CANARY))
        assertFalse(Files.readString(written.markdown).contains(CANARY))
    }
}
