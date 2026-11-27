package nl.vintik.examspector.eval.report

import java.nio.file.Files
import java.nio.file.Path

/** The two files a run produced. */
data class WrittenReport(val json: Path, val markdown: Path)

/**
 * THE way to persist an evaluation run (task 10.3).
 *
 * Builds the JSON and the Markdown from one [ReportDocument], runs BOTH through [RedactionCheck.assertRedacted],
 * and only then writes `report.json` and `report.md`. On a violation it throws [RedactionViolation] (types and
 * offsets, never content) and writes nothing: no directory is created and existing files are left untouched, so a
 * leaking report never reaches disk. The figure-labelling rule (measured / estimated / unavailable) is carried by
 * [ReportFigure] and [ReportMarkdown]; this class adds no numbers of its own.
 *
 * Pass a [RedactionCheck] built from the run's fixtures (`withScenarios`, `withRubric`, `withPromptText`,
 * `withCalibration`) so fixture content is fingerprinted too; the default only knows credential shapes and canaries.
 */
class ReportWriter(
    private val redaction: RedactionCheck = ReportRedaction.default,
    private val directory: Path = DEFAULT_DIRECTORY,
) {
    fun write(document: ReportDocument): WrittenReport {
        val json = redaction.assertRedacted(ReportJson.encode(document))
        val markdown = redaction.assertRedacted(ReportMarkdown.render(document))
        Files.createDirectories(directory)
        val jsonPath = directory.resolve(JSON_NAME)
        val markdownPath = directory.resolve(MARKDOWN_NAME)
        Files.writeString(jsonPath, json)
        Files.writeString(markdownPath, markdown)
        return WrittenReport(jsonPath, markdownPath)
    }

    companion object {
        const val JSON_NAME = "report.json"
        const val MARKDOWN_NAME = "report.md"

        /** Relative to the working directory of the eval module. */
        val DEFAULT_DIRECTORY: Path = Path.of("build", "reports", "eval")
    }
}
