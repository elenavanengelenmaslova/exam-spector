package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionDiff
import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.domain.model.QuestionFormat

internal fun sampleProposal(citations: List<EvidenceCitation>) = RepairProposal(
    proposalId = ProposalId("p-1"),
    question = ProposedQuestion(
        stem = "Which?",
        options = listOf(
            ProposedOption("a", "A", isCorrect = true, explanation = "why"),
            ProposedOption("b", "B", isCorrect = false, explanation = "why not"),
        ),
        format = QuestionFormat.MULTIPLE_CHOICE,
    ),
    diff = QuestionDiff(emptyList()),
    citations = citations,
)
