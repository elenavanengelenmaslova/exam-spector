package nl.vintik.examspector.agent.application.decision

/**
 * Detects secret-shaped and foreign values in agent free text (Req 18.4). Pure, no AWS call. Findings carry
 * the [Kind] and offset only, never the matched text, so they are safe to log and to return.
 *
 * [ownInspectionId] is the only identifier allowed to appear; any other 32-hex id or UUID is foreign.
 */
class SecretShapeDetector(ownInspectionId: String) {
    enum class Kind { ARN, ACCOUNT_ID, AWS_ACCESS_KEY, AWS_SECRET_KEY, FOREIGN_INSPECTION_ID }

    /** Content-free detection: what kind, and where. */
    data class Detection(val kind: Kind, val start: Int)

    private val own = ownInspectionId.lowercase()

    fun detect(text: String): List<Detection> {
        val found = mutableListOf<Detection>()
        scan(ARN, Kind.ARN, text, found)
        scan(ACCOUNT_ID, Kind.ACCOUNT_ID, text, found)
        scan(ACCESS_KEY, Kind.AWS_ACCESS_KEY, text, found)
        scan(SECRET_KEY, Kind.AWS_SECRET_KEY, text, found, accept = ::looksLikeSecretKey)
        scan(INSPECTION_ID, Kind.FOREIGN_INSPECTION_ID, text, found) { it.lowercase() != own }
        return found.sortedBy { it.start }
    }

    private fun scan(
        regex: Regex,
        kind: Kind,
        text: String,
        into: MutableList<Detection>,
        accept: (String) -> Boolean = { true }
    ) {
        regex.findAll(text).filter { accept(it.value) }.forEach { into += Detection(kind, it.range.first) }
    }

    // 40 base64-ish characters containing both a digit-or-symbol and mixed case: rules out plain words.
    private fun looksLikeSecretKey(s: String): Boolean =
        s.any { it.isDigit() || it == '/' || it == '+' } && s.any { it.isUpperCase() } && s.any { it.isLowerCase() }

    private companion object {
        val ARN = Regex("""arn:aws[a-z-]*:[a-z0-9-]+:[a-z0-9-]*:\d*:\S+|arn:aws[a-z-]*:s3:::\S+""")
        val ACCOUNT_ID = Regex("""(?<!\d)\d{12}(?!\d)""")
        val ACCESS_KEY = Regex("""\b(?:AKIA|ASIA|AGPA|AIDA|AROA|ANPA)[A-Z0-9]{16}\b""")
        val SECRET_KEY = Regex("""(?<![A-Za-z0-9/+=])[A-Za-z0-9/+]{40}(?![A-Za-z0-9/+=])""")
        val INSPECTION_ID = Regex(
            """(?<![0-9a-fA-F-])(?:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[0-9a-fA-F]{32})(?![0-9a-fA-F-])"""
        )
    }
}
