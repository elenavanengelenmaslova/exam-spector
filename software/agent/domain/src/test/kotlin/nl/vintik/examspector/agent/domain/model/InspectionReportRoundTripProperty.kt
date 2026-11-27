package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.json.Json
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import kotlin.test.assertEquals

/**
 * Property 21 (domain part): Report and request DTOs round trip.
 *
 * For any valid [InspectionReport], encoding then decoding yields an equal value.
 *
 * **Validates: Requirements 3.6, 10.1, 10.6**
 */
class InspectionReportRoundTripProperty {

    private val json = Json { encodeDefaults = true }

    private fun text(): Arbitrary<String> = Arbitraries.strings().ofMinLength(1).ofMaxLength(20)
    private fun nonBlank(): Arbitrary<String> = text().filter { it.isNotBlank() }

    private fun change(): Arbitrary<QuestionChange> =
        Combinators.combine(text(), text(), text()).`as` { t, w, y -> QuestionChange(t, w, y) }

    private fun finding(): Arbitrary<Finding> =
        Combinators.combine(
            Arbitraries.of(ReviewDimension.entries).injectNull(0.2),
            text(),
            Arbitraries.of(true, false),
            text(),
        ).`as` { d, f, r, why -> Finding(d, f, r, why) }

    private fun securityFinding(): Arbitrary<SecurityFinding> =
        Combinators.combine(Arbitraries.of(SecurityFindingKind.entries), nonBlank())
            .`as` { k, s -> SecurityFinding(k, s) }

    private fun original(): Arbitrary<QuestionUnderReview> {
        val option = Combinators.combine(text(), text(), Arbitraries.of(true, false), text().injectNull(0.3))
            .`as` { id, t, c, e -> QuestionOption(id, t, c, e) }
        return Combinators.combine(
            text(),
            option.list().ofMaxSize(5),
            Arbitraries.of(QuestionFormat.entries),
        ).`as` { stem, options, format -> QuestionUnderReview(stem, options, format) }
    }

    private fun proposed(): Arbitrary<ProposedQuestion> {
        val option = Combinators.combine(nonBlank(), text(), Arbitraries.of(true, false), nonBlank())
            .`as` { id, t, c, e -> ProposedOption(id, t, c, e) }
        return Combinators.combine(
            nonBlank(),
            option.list().ofMinSize(ProposedQuestion.MIN_OPTIONS).ofMaxSize(6),
            Arbitraries.of(QuestionFormat.entries),
        ).`as` { stem, options, format -> ProposedQuestion(stem, options, format) }
    }

    private fun structural(): Arbitrary<StructuralOutcome> {
        val issue = Combinators.combine(Arbitraries.of(StructuralIssueCode.entries), text())
            .`as` { c, m -> StructuralIssue(c, m) }
        val invalid = issue.list().ofMinSize(1).ofMaxSize(3).map<StructuralOutcome> { StructuralOutcome.Invalid(it) }
        return Arbitraries.oneOf(Arbitraries.just<StructuralOutcome>(StructuralOutcome.Valid), invalid)
    }

    private fun revalidation(): Arbitrary<RevalidationResult> =
        Combinators.combine(structural(), Arbitraries.of(true, false))
            .`as` { s, c -> RevalidationResult(s, null, c) }

    private fun proposal(): Arbitrary<RepairProposal> {
        val citation = Combinators.combine(nonBlank(), text()).`as` { id, s -> EvidenceCitation(ChunkId(id), s) }
        return Combinators.combine(
            nonBlank().map { ProposalId(it) },
            proposed(),
            change().list().ofMaxSize(3).map { QuestionDiff(it) },
            citation.list().ofMaxSize(3),
            revalidation().injectNull(0.3),
        ).`as` { id, q, d, c, r -> RepairProposal(id, q, d, c, r) }
    }

    @Provide
    fun reports(): Arbitrary<InspectionReport> {
        val head = Combinators.combine(
            Arbitraries.of(RepairVerdict.entries),
            original(),
            proposal().injectNull(0.3),
            change().list().ofMaxSize(3).map { QuestionDiff(it) },
        ).`as` { v, o, p, d -> arrayOf(v, o, p, d) }
        return Combinators.combine(
            head,
            change().list().ofMaxSize(3),
            finding().list().ofMaxSize(3),
            securityFinding().list().ofMaxSize(3),
            Arbitraries.integers().between(0, 10),
        ).`as` { h, changes, findings, security, attempts ->
            InspectionReport(
                verdict = h[0] as RepairVerdict,
                review = null,
                original = h[1] as QuestionUnderReview,
                proposal = h[2] as RepairProposal?,
                diff = h[3] as QuestionDiff,
                changes = changes,
                unresolvedFindings = findings,
                securityFindings = security,
                attempts = attempts,
            )
        }
    }

    // Feature: 02-investigative-review-and-repair, Property 21: Report and request DTOs round trip
    @Property
    fun `Property 21 - report round trip yields an equal value`(@ForAll("reports") report: InspectionReport) {
        assertEquals(report, json.decodeFromString<InspectionReport>(json.encodeToString(report)))
    }
}
