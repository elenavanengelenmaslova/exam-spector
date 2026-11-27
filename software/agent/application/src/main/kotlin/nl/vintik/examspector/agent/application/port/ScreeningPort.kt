package nl.vintik.examspector.agent.application.port

/** Server-owned screening mode (Req 18.14). Never read from a request or from the agent. */
enum class ScreeningMode {
    OFF,
    DETECT,
    ENFORCE;

    companion object {
        const val ENV = "SCREENING_MODE"

        /**
         * Parses the setting. Absent or unrecognised falls back to [DETECT], never to [OFF]: a typo must not
         * silently disable screening.
         */
        fun parse(value: String?): ScreeningMode =
            entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) } ?: DETECT

        fun fromEnvironment(env: Map<String, String> = System.getenv()): ScreeningMode = parse(env[ENV])
    }
}

/** One text to screen, with the label that names its source. The label is never derived from content. */
data class ScreenItem(val label: String, val text: String)

enum class ScreenSignalKind {
    /** Input flagged by the prompt-attack filter. */
    PROMPT_ATTACK,

    /** Output flagged by the Guardrail's sensitive-information filters. */
    SENSITIVE_INFORMATION,

    /** Output flagged by the Kotlin secret-shape detector (ARN, account id, key, foreign id). */
    SECRET_SHAPE,

    /** The Guardrail call failed; screening did not happen for that item (Req 18.6). */
    SCREENING_UNAVAILABLE,
}

/** Content-free screening result: what kind of signal and which source label, nothing else (Req 18.3, 18.5). */
data class ScreenSignal(val kind: ScreenSignalKind, val source: String)

/**
 * Screens inspection content (Req 18.2, 18.4). Implementations never throw: a failed check is reported as a
 * [ScreenSignalKind.SCREENING_UNAVAILABLE] signal so the run continues (Req 18.6). A signal never changes a verdict.
 */
interface ScreeningPort {
    /** Prompt-attack screening of each input item before the harness is invoked. */
    suspend fun screenInputs(items: List<ScreenItem>): List<ScreenSignal>

    /** Sensitive-information and secret-shape screening of each agent free-text field. */
    suspend fun screenOutputs(fields: List<ScreenItem>): List<ScreenSignal>
}
