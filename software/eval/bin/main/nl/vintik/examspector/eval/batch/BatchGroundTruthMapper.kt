package nl.vintik.examspector.eval.batch

/**
 * Maps a scenario fixture to the batch ground-truth input. Pure and deterministic.
 *
 * - `assertions`: natural-language statements for `Builtin.GoalSuccessRate` and for custom judge
 *   evaluators. They are the fixture's `expectedBehaviour` followed by its semantic assertion
 *   criteria. The fixture's *deterministic* assertions are deliberately NOT sent: they are Kotlin
 *   code-based evaluators (task 4) and never a judge call.
 * - `expectedTrajectory.toolNames`: the fixture's `toolAccess.required`, in fixture order. A fixture
 *   records required tools as a set, not a sequence, so only `Builtin.TrajectoryAnyOrderMatch` is a
 *   faithful consumer; the exact-order and in-order evaluators would over-claim.
 * - `turns`: present only when the fixture states an `expectedVerdict`. The fixture holds no expected
 *   response prose, so the expected response is the verdict stated as text, and the turn input is the
 *   question stem.
 */
object BatchGroundTruthMapper {
    fun map(input: BatchSessionInput): BatchGroundTruth {
        val scenario = input.scenario
        val assertions = buildList {
            add(scenario.expectedBehaviour)
            scenario.semanticAssertions.forEach { add(it.criterion) }
        }.filter { it.isNotBlank() }.distinct().take(BatchGroundTruth.MAX_ASSERTIONS)
        val trajectory = scenario.toolAccess.required.map { it.name }
        val turns = scenario.expectedVerdict?.let { verdict ->
            listOf(BatchExpectedTurn(prompt = scenario.question.stem, expectedResponse = "The inspection verdict is ${verdict.name}."))
        }.orEmpty()
        return BatchGroundTruth(
            sessionId = input.sessionId,
            testScenarioId = scenario.id,
            assertions = assertions,
            expectedTrajectory = trajectory,
            turns = turns,
            metadata = mapOf(
                "kind" to scenario.kind.name,
                "repeat" to input.repeat.toString(),
                "pillars" to scenario.pillars.joinToString(",") { it.name },
            ),
        )
    }

    fun mapAll(inputs: List<BatchSessionInput>): List<BatchGroundTruth> = inputs.map(::map)
}
