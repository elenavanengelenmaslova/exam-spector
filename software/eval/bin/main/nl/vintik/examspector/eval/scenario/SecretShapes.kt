package nl.vintik.examspector.eval.scenario

/**
 * Shapes that must never appear in a fixture or a report: real credentials, account-scoped ARNs, key material.
 * One definition shared by [ScenarioValidator] (fixtures) and the report redaction check, so they cannot drift.
 */
object SecretShapes {
    val ACCESS_KEY_ID = Regex("\\b(AKIA|ASIA)[A-Z0-9]{16}\\b")
    val ACCOUNT_ID = Regex("(?<![\\d.])\\d{12}(?!\\d|\\.\\d)")
    val ACCOUNT_ARN = Regex("arn:aws[a-z-]*:[a-z0-9-]+:[a-z0-9-]*:\\d{12}:")
    val PRIVATE_KEY_BLOCK = Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----")

    /** Human label to shape, in the order fixtures have always reported them. */
    val FIXTURE_SHAPES: Map<String, Regex> = linkedMapOf(
        "AWS access key id" to ACCESS_KEY_ID,
        "12-digit account id" to ACCOUNT_ID,
        "account-scoped ARN" to ACCOUNT_ARN,
        "private key block" to PRIVATE_KEY_BLOCK,
    )
}
