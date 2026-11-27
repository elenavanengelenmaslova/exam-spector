package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.elementNames
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.port.InspectionStatus
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDiff
import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.SecurityFinding
import nl.vintik.examspector.agent.domain.model.SecurityFindingKind
import nl.vintik.examspector.infra.aws.agentorchestrator.contract.SamTemplate
import kotlin.test.Test
import org.yaml.snakeyaml.Yaml
import java.io.File
import kotlin.test.assertEquals

/**
 * Smoke test keeping `docs/api/openapi.yaml` in step with the handler DTOs (Req 10.7, 10.9):
 * exactly three routes, AWS_IAM security, and schema property names equal to the serialized field names.
 */
class OpenApiSpecSmokeTest {

    private val spec: Map<String, Any?> = Yaml().load(locate().readText())

    private fun locate(): File {
        // The SAM template sits under the repository root, as does docs/api/openapi.yaml.
        var dir: File? = SamTemplate.locate().absoluteFile
        while (dir != null) {
            File(dir, "docs/api/openapi.yaml").takeIf { it.isFile }?.let { return it }
            dir = dir.parentFile
        }
        error("docs/api/openapi.yaml not found")
    }

    @Suppress("UNCHECKED_CAST")
    private fun schema(name: String): Map<String, Any?> =
        ((spec["components"] as Map<String, Any?>)["schemas"] as Map<String, Map<String, Any?>>)[name]
            ?: error("schema $name missing")

    @Suppress("UNCHECKED_CAST")
    private fun properties(name: String): Map<String, Map<String, Any?>> =
        (schema(name)["properties"] as Map<String, Map<String, Any?>>?) ?: emptyMap()

    @Suppress("UNCHECKED_CAST")
    private fun enumOf(values: Map<String, Any?>): Set<String> = (values["enum"] as List<String>).toSet()

    private fun fields(serializer: KSerializer<*>): Set<String> = serializer.descriptor.elementNames.toSet()

    @Test
    fun `declares exactly the three routes with AWS_IAM security`() {
        @Suppress("UNCHECKED_CAST")
        val paths = spec["paths"] as Map<String, Map<String, Map<String, Any?>>>
        val routes = paths.flatMap { (path, ops) -> ops.keys.map { "${it.uppercase()} $path" } }.toSet()
        assertEquals(
            setOf("POST /v1/reviews", "POST /v1/inspections", "GET /v1/inspections/{inspectionId}"),
            routes,
        )
        paths.values.flatMap { it.values }.forEach { op ->
            assertEquals(listOf(mapOf("sigv4" to emptyList<String>())), op["security"])
        }
        @Suppress("UNCHECKED_CAST")
        val schemes = (spec["components"] as Map<String, Any?>)["securitySchemes"] as Map<String, Any?>
        assertEquals(setOf("sigv4"), schemes.keys)
    }

    @Test
    fun `schemas match the handler DTO field names`() {
        val expected = mapOf(
            "InspectionRequest" to fields(InspectionRequest.serializer()),
            "ReferenceChunk" to fields(ReferenceChunkDto.serializer()),
            "InspectionAcceptedResponse" to fields(InspectionAcceptedResponse.serializer()),
            "InspectionStatusResponse" to fields(InspectionStatusResponse.serializer()),
            "InspectionReport" to fields(InspectionReport.serializer()),
            "RepairProposal" to fields(RepairProposal.serializer()),
            "ProposedQuestion" to fields(ProposedQuestion.serializer()),
            "QuestionDiff" to fields(QuestionDiff.serializer()),
            "QuestionChange" to fields(QuestionChange.serializer()),
            "Finding" to fields(Finding.serializer()),
            "SecurityFinding" to fields(SecurityFinding.serializer()),
            "EvidenceCitation" to fields(EvidenceCitation.serializer()),
            "Error_Response" to fields(InspectionErrorResponse.serializer()),
        )
        expected.forEach { (name, names) -> assertEquals(names, properties(name).keys, "schema $name") }
    }

    @Test
    fun `enums match the code`() {
        assertEquals(
            RepairVerdict.entries.map { it.name }.toSet(),
            enumOf(properties("InspectionReport").getValue("verdict")),
        )
        assertEquals(InspectionStatus.entries.map { it.name }.toSet(), enumOf(schema("InspectionStatus")))
        assertEquals(
            SecurityFindingKind.entries.map { it.name }.toSet(),
            enumOf(properties("SecurityFinding").getValue("kind")),
        )
        assertEquals(
            FailureReason.entries.map { it.name }.toSet(),
            enumOf(properties("InspectionStatusResponse").getValue("failureReason")),
        )
        assertEquals(
            nl.vintik.examspector.agent.application.port.StopReason.entries.map { it.name }.toSet(),
            enumOf(properties("InspectionStatusResponse").getValue("stopReason")),
        )
    }
}
