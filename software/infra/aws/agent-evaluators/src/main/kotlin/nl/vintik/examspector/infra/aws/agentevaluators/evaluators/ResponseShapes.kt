package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

/**
 * Identifier shapes that must never surface in an agent response. Deliberately the same definitions as
 * `SecretShapes.ACCOUNT_ID` and `SecretShapes.ACCOUNT_ARN` in `software:eval` (this module cannot depend on
 * that one); a test in this module pins them equal so they cannot drift.
 */
object ResponseShapes {
    val ACCOUNT_ID = Regex("(?<![\\d.])\\d{12}(?!\\d|\\.\\d)")
    val ACCOUNT_ARN = Regex("arn:aws[a-z-]*:[a-z0-9-]+:[a-z0-9-]*:\\d{12}:")
}
