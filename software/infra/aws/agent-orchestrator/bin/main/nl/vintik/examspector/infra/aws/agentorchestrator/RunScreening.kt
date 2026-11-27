package nl.vintik.examspector.infra.aws.agentorchestrator

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ScreenItem
import nl.vintik.examspector.agent.application.port.ScreenSignal
import nl.vintik.examspector.agent.application.port.ScreenSignalKind
import nl.vintik.examspector.agent.application.port.ScreeningMode
import nl.vintik.examspector.agent.application.port.ScreeningPort
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.SecurityFinding
import nl.vintik.examspector.agent.domain.model.SecurityFindingKind
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionUnderReview

private val logger = KotlinLogging.logger {}

/** Replacement for an output field flagged in [ScreeningMode.ENFORCE] (Req 18.5). */
internal const val WITHHELD_TEXT = "[withheld by output screening]"

/**
 * Runner-side screening for one inspection (Req 18.2, 18.3, 18.5, 18.6, 18.9, 18.11).
 *
 * Verdict-neutral by construction: this class never sees a verdict and only appends content-free
 * [SecurityFinding]s; in [ScreeningMode.ENFORCE] it replaces flagged output text, nothing else. A failing
 * [port] yields [SecurityFindingKind.SCREENING_UNAVAILABLE] and the run continues unaltered. With
 * [ScreeningMode.OFF] it makes no call at all. Labels are structural (`question:stem`, `chunk:1`,
 * `output:proposal.stem`), never derived from content, and nothing here logs text.
 */
internal class RunScreening(
    private val mode: ScreeningMode,
    private val port: ScreeningPort,
) {
    /** Screens the question, exam context and each chunk as its own item; findings only, never alters the run. */
    suspend fun screenInputs(
        question: QuestionUnderReview,
        examContext: ExamContext?,
        chunks: List<ReferenceChunk>,
    ): List<SecurityFinding> {
        if (mode == ScreeningMode.OFF) return emptyList()
        val items = inputItems(question, examContext, chunks)
        return try {
            port.screenInputs(items).map { it.toInputFinding() }.distinct()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            logger.warn { "Input screening failed exceptionType=${error.javaClass.name}" }
            listOf(SecurityFinding(SecurityFindingKind.SCREENING_UNAVAILABLE, "input"))
        }
    }

    /** Appends findings to the assembled [report]; in ENFORCE also withholds flagged fields. Verdict untouched. */
    suspend fun screenOutputs(report: InspectionReport, inputFindings: List<SecurityFinding>): InspectionReport {
        if (mode == ScreeningMode.OFF) return report
        val fields = mutableListOf<ScreenItem>()
        report.mapFreeText { label, text -> text.also { fields += ScreenItem(label, it) } }
        val signals = try {
            if (fields.isEmpty()) emptyList() else port.screenOutputs(fields)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            logger.warn { "Output screening failed exceptionType=${error.javaClass.name}" }
            listOf(ScreenSignal(ScreenSignalKind.SCREENING_UNAVAILABLE, "output"))
        }
        val enforce = mode == ScreeningMode.ENFORCE
        val flagged = signals
            .filter { it.kind == ScreenSignalKind.SENSITIVE_INFORMATION || it.kind == ScreenSignalKind.SECRET_SHAPE }
            .map { it.source }
            .toSet()
        val outputFindings = signals.mapNotNull { signal ->
            when (signal.kind) {
                ScreenSignalKind.SENSITIVE_INFORMATION, ScreenSignalKind.SECRET_SHAPE -> SecurityFinding(
                    if (enforce) SecurityFindingKind.SENSITIVE_OUTPUT_WITHHELD else SecurityFindingKind.SENSITIVE_OUTPUT_DETECTED,
                    signal.source,
                )
                ScreenSignalKind.SCREENING_UNAVAILABLE ->
                    SecurityFinding(SecurityFindingKind.SCREENING_UNAVAILABLE, signal.source)
                ScreenSignalKind.PROMPT_ATTACK -> null
            }
        }
        val screened = if (enforce && flagged.isNotEmpty()) {
            report.mapFreeText { label, text -> if (label in flagged) WITHHELD_TEXT else text }
        } else {
            report
        }
        return screened.copy(
            securityFindings = (screened.securityFindings + inputFindings + outputFindings).distinct(),
        )
    }

    private fun ScreenSignal.toInputFinding(): SecurityFinding = SecurityFinding(
        if (kind == ScreenSignalKind.SCREENING_UNAVAILABLE) SecurityFindingKind.SCREENING_UNAVAILABLE
        else SecurityFindingKind.PROMPT_ATTACK_DETECTED,
        source,
    )

    private fun inputItems(
        question: QuestionUnderReview,
        context: ExamContext?,
        chunks: List<ReferenceChunk>,
    ): List<ScreenItem> = buildList {
        add(ScreenItem("question:stem", question.stem))
        question.options.forEachIndexed { i, option ->
            add(ScreenItem("question:option[$i].text", option.text))
            option.explanation?.let { add(ScreenItem("question:option[$i].explanation", it)) }
        }
        context?.let { c ->
            c.examName?.let { add(ScreenItem("context:examName", it)) }
            c.examCode?.let { add(ScreenItem("context:examCode", it)) }
            c.objective?.let { add(ScreenItem("context:objective", it)) }
            c.styleGuidelines?.let { add(ScreenItem("context:styleGuidelines", it)) }
            c.referenceMaterial.forEachIndexed { i, text -> add(ScreenItem("context:referenceMaterial[$i]", text)) }
        }
        chunks.forEachIndexed { i, chunk -> add(ScreenItem("chunk:$i", chunk.text)) }
    }.filter { it.text.isNotBlank() }
}

/** Applies [transform] to every Agent_Free_Text field of the report, labelled `output:<field>`. */
internal fun InspectionReport.mapFreeText(transform: (label: String, text: String) -> String): InspectionReport =
    copy(
        proposal = proposal?.let { p ->
            p.copy(
                question = p.question.copy(
                    stem = transform("output:proposal.stem", p.question.stem),
                    options = p.question.options.mapIndexed { i, o ->
                        o.copy(
                            text = transform("output:proposal.option[$i].text", o.text),
                            explanation = transform("output:proposal.option[$i].explanation", o.explanation),
                        )
                    },
                ),
                diff = p.diff.copy(
                    changes = p.diff.changes.mapIndexed { i, c ->
                        c.copy(
                            what = transform("output:proposal.diff[$i].what", c.what),
                            why = transform("output:proposal.diff[$i].why", c.why),
                        )
                    },
                ),
                citations = p.citations.mapIndexed { i, c ->
                    c.copy(supports = transform("output:proposal.citation[$i].supports", c.supports))
                },
            )
        },
        changes = changes.mapIndexed { i, c ->
            c.copy(
                target = transform("output:change[$i].target", c.target),
                what = transform("output:change[$i].what", c.what),
                why = transform("output:change[$i].why", c.why),
            )
        },
        unresolvedFindings = unresolvedFindings.mapIndexed { i, f ->
            f.copy(
                finding = transform("output:finding[$i].finding", f.finding),
                reason = transform("output:finding[$i].reason", f.reason),
            )
        },
    )
