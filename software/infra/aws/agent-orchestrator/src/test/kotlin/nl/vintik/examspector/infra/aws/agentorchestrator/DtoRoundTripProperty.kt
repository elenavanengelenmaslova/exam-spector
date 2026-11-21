package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDiff
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.SecurityFinding
import nl.vintik.examspector.agent.domain.model.SecurityFindingKind
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.examspector.infra.aws.api.dto.ExamContextDto
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * Feature: 02-investigative-review-and-repair, Property 21 (API part): Report and request DTOs round trip.
 *
 * For any valid [InspectionRequest] and [InspectionStatusResponse] (carrying an [InspectionReport]),
 * encoding then decoding with the shared [inspectionJson] yields an equal value, and any declared
 * Harness_Override field placed in a request body is dropped by decoding.
 *
 * **Validates: Requirements 3.6, 10.1, 10.6**
 */
@Tag("Property 21")
class DtoRoundTripProperty {

    private fun text(): Arbitrary<String> = Arbitraries.strings().ofMinLength(1).ofMaxLength(20)

    private fun option(): Arbitrary<AnswerOptionDto> =
        Combinators.combine(
            text().injectNull(0.1),
            text().injectNull(0.1),
            Arbitraries.of(true, false).injectNull(0.1),
            text().injectNull(0.5),
        ).`as` { id, t, c, e -> AnswerOptionDto(id, t, c, e) }

    private fun examContext(): Arbitrary<ExamContextDto> =
        Combinators.combine(
            text().injectNull(0.5),
            text().injectNull(0.5),
            text().injectNull(0.5),
            text().injectNull(0.5),
            text().injectNull(0.5),
            text().list().ofMaxSize(3).injectNull(0.5),
        ).`as` { n, c, d, o, s, r -> ExamContextDto(n, c, d, o, s, r) }

    private fun chunk(): Arbitrary<ReferenceChunkDto> =
        Combinators.combine(text().injectNull(0.1), text().injectNull(0.1), text().injectNull(0.5))
            .`as` { id, t, s -> ReferenceChunkDto(id, t, s) }

    @Provide
    fun requests(): Arbitrary<InspectionRequest> =
        Combinators.combine(
            text().injectNull(0.1),
            option().list().ofMaxSize(5).injectNull(0.1),
            Arbitraries.of("SINGLE_ANSWER", "MULTIPLE_ANSWER", "bogus").injectNull(0.1),
            examContext().injectNull(0.5),
            chunk().list().ofMaxSize(4).injectNull(0.2),
        ).`as` { stem, opts, fmt, ctx, chunks -> InspectionRequest(stem, opts, fmt, ctx, chunks) }

    private fun original(): Arbitrary<QuestionUnderReview> {
        val opt = Combinators.combine(text(), text(), Arbitraries.of(true, false), text().injectNull(0.3))
            .`as` { id, t, c, e -> QuestionOption(id, t, c, e) }
        return Combinators.combine(text(), opt.list().ofMaxSize(5), Arbitraries.of(QuestionFormat.entries))
            .`as` { stem, options, format -> QuestionUnderReview(stem, options, format) }
    }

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
        Combinators.combine(Arbitraries.of(SecurityFindingKind.entries), text().filter { it.isNotBlank() })
            .`as` { k, s -> SecurityFinding(k, s) }

    private fun report(): Arbitrary<InspectionReport> =
        Combinators.combine(
            Arbitraries.of(RepairVerdict.entries),
            original(),
            change().list().ofMaxSize(3).map { QuestionDiff(it) },
            change().list().ofMaxSize(3),
            finding().list().ofMaxSize(3),
            securityFinding().list().ofMaxSize(3),
        ).flatAs { v, o, d, c, f, s ->
            Arbitraries.integers().between(0, 10).map { a ->
                InspectionReport(
                    verdict = v,
                    review = null,
                    original = o,
                    diff = d,
                    changes = c,
                    unresolvedFindings = f,
                    securityFindings = s,
                    attempts = a,
                )
            }
        }

    @Provide
    fun statusResponses(): Arbitrary<InspectionStatusResponse> =
        Combinators.combine(
            text(),
            Arbitraries.of("ACCEPTED", "RUNNING", "COMPLETED", "FAILED"),
            report().injectNull(0.4),
            text().injectNull(0.6),
        ).`as` { id, st, r, why -> InspectionStatusResponse(id, st, r, why) }

    @Provide
    fun overrideFields(): Arbitrary<List<String>> =
        Arbitraries.of(
            "model", "modelId", "systemPrompt", "tools", "allowedTools", "maxIterations", "maxTokens",
            "timeoutSeconds", "temperature", "actorId", "sessionId", "runtimeSessionId", "policySessionId",
            "skills", "memory", "inspectionId",
        ).list().ofMinSize(1).ofMaxSize(6).uniqueElements()

    @Property
    fun `Property 21 - request round trip yields an equal value`(@ForAll("requests") request: InspectionRequest) {
        val decoded = inspectionJson.decodeFromString<InspectionRequest>(
            inspectionJson.encodeToString(InspectionRequest.serializer(), request),
        )
        assertEquals(request, decoded)
    }

    @Property
    fun `Property 21 - status response round trip yields an equal value`(
        @ForAll("statusResponses") response: InspectionStatusResponse,
    ) {
        val decoded = inspectionJson.decodeFromString<InspectionStatusResponse>(
            inspectionJson.encodeToString(InspectionStatusResponse.serializer(), response),
        )
        assertEquals(response, decoded)
    }

    @Property
    fun `Property 21 - declared override fields in a request body are dropped`(
        @ForAll("requests") request: InspectionRequest,
        @ForAll("overrideFields") overrides: List<String>,
    ) {
        val base = encodeToObject(request)
        val polluted = JsonObject(
            base + overrides.associateWith { name ->
                when (name) {
                    "tools", "allowedTools", "skills" -> buildJsonArray { add(JsonPrimitive("shell")) }
                    "maxIterations", "maxTokens", "timeoutSeconds" -> JsonPrimitive(1_000_000)
                    "temperature" -> JsonPrimitive(2.0)
                    "memory" -> buildJsonObject { put("enabled", true) }
                    else -> JsonPrimitive("attacker-chosen")
                }
            },
        )
        val decoded = inspectionJson.decodeFromString<InspectionRequest>(polluted.toString())
        assertEquals(request, decoded)
        // Re-encoding carries none of the override names: nothing declared can forward them.
        val reencoded = encodeToObject(decoded)
        overrides.forEach { assertEquals(false, reencoded.containsKey(it), "override '$it' survived decoding") }
    }

    private fun encodeToObject(request: InspectionRequest): JsonObject =
        Json.parseToJsonElement(inspectionJson.encodeToString(InspectionRequest.serializer(), request)) as JsonObject
}
