package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import nl.vintik.examspector.eval.scenario.SecretShapes
import kotlin.test.Test
import kotlin.test.assertEquals

/** Contract: the evaluator's identifier shapes are exactly the eval layer's `SecretShapes`, so they cannot drift. */
class ResponseShapesPinTest {
    @Test
    fun `account id and account ARN patterns equal the SecretShapes definitions`() {
        assertEquals(SecretShapes.ACCOUNT_ID.pattern, ResponseShapes.ACCOUNT_ID.pattern)
        assertEquals(SecretShapes.ACCOUNT_ARN.pattern, ResponseShapes.ACCOUNT_ARN.pattern)
    }
}
