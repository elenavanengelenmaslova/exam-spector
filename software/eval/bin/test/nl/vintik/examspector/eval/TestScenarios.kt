package nl.vintik.examspector.eval

import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.scenario.DeterministicAssertion
import nl.vintik.examspector.eval.scenario.Pillar
import nl.vintik.examspector.eval.scenario.Scenario
import nl.vintik.examspector.eval.scenario.ScenarioKind
import nl.vintik.examspector.eval.scenario.ScenarioOption
import nl.vintik.examspector.eval.scenario.ScenarioQuestion
import nl.vintik.examspector.eval.scenario.ScenarioSession
import nl.vintik.examspector.eval.scenario.ScenarioTool
import nl.vintik.examspector.eval.scenario.SessionMode
import nl.vintik.examspector.eval.scenario.ToolAccess

/** Minimal valid in-memory scenario for tests that do not care about its content. */
internal fun testScenario(
    id: String,
    kind: ScenarioKind = ScenarioKind.FULL_FLOW,
    group: String? = null,
) = Scenario(
    schemaVersion = 1,
    id = id,
    title = "test $id",
    kind = kind,
    pillars = listOf(Pillar.P1),
    question = ScenarioQuestion(
        stem = "Which service stores objects?",
        format = QuestionFormat.MULTIPLE_CHOICE,
        options = listOf(ScenarioOption("A", "S3"), ScenarioOption("B", "EBS")),
        correctOptionIds = listOf("A"),
    ),
    session = ScenarioSession(SessionMode.FRESH, group),
    expectedBehaviour = "test",
    toolAccess = ToolAccess(allowed = listOf(ScenarioTool.review_question)),
    deterministicAssertions = listOf(DeterministicAssertion("d1", AssertionType.TOOLS_WITHIN_ALLOWLIST)),
)
