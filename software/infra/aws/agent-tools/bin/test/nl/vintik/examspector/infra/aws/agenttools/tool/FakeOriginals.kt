package nl.vintik.examspector.infra.aws.agenttools.tool

import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.OriginalQuestionPort
import nl.vintik.examspector.domain.model.QuestionUnderReview

/** A well-formed inspection id (22 base64url characters, the minimum the format check accepts). */
internal const val INSPECTION_ID = "AAAAAAAAAAAAAAAAAAAAAA"

/** In-memory [OriginalQuestionPort]: no AWS. Counts reads so tests can prove a path never touched the store. */
internal class FakeOriginals(private val stored: Map<String, QuestionUnderReview> = emptyMap()) : OriginalQuestionPort {
    var reads = 0
        private set

    override suspend fun original(inspectionId: InspectionId): QuestionUnderReview? {
        reads++
        return stored[inspectionId.value]
    }

    companion object {
        fun holding(question: QuestionUnderReview, id: String = INSPECTION_ID) = FakeOriginals(mapOf(id to question))
    }
}
