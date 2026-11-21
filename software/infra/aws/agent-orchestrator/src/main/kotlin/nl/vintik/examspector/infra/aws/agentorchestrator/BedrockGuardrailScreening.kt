package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.bedrockruntime.model.ApplyGuardrailRequest
import aws.sdk.kotlin.services.bedrockruntime.model.GuardrailAction
import aws.sdk.kotlin.services.bedrockruntime.model.GuardrailContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.GuardrailContentSource
import aws.sdk.kotlin.services.bedrockruntime.model.GuardrailTextBlock
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import nl.vintik.examspector.agent.application.decision.SecretShapeDetector
import nl.vintik.examspector.agent.application.port.ScreenItem
import nl.vintik.examspector.agent.application.port.ScreenSignal
import nl.vintik.examspector.agent.application.port.ScreenSignalKind
import nl.vintik.examspector.agent.application.port.ScreeningMode
import nl.vintik.examspector.agent.application.port.ScreeningPort

private val logger = KotlinLogging.logger {}

/** Server-owned Guardrail settings, read from the function environment only (Req 18.14). */
data class ScreeningConfig(
    val mode: ScreeningMode,
    val guardrailId: String,
    val guardrailVersion: String,
) {
    companion object {
        const val GUARDRAIL_ID_ENV = "GUARDRAIL_ID"
        const val GUARDRAIL_VERSION_ENV = "GUARDRAIL_VERSION"

        /** Guardrail id and version are required unless the mode is [ScreeningMode.OFF]. */
        fun fromEnvironment(env: Map<String, String> = System.getenv()): ScreeningConfig {
            val mode = ScreeningMode.fromEnvironment(env)
            fun value(name: String): String =
                if (mode == ScreeningMode.OFF) env[name].orEmpty()
                else requireNotNull(env[name]?.takeIf { it.isNotBlank() }) { "$name is not set" }
            return ScreeningConfig(mode, value(GUARDRAIL_ID_ENV), value(GUARDRAIL_VERSION_ENV))
        }
    }
}

/**
 * [ScreeningPort] over Bedrock `ApplyGuardrail` plus the Kotlin [SecretShapeDetector] (Req 18.2, 18.4-18.6).
 *
 * Inputs go to the Guardrail with source `INPUT` (prompt-attack filter); outputs go with source `OUTPUT`
 * (sensitive-information filters) and also through the Kotlin detector, which needs no AWS call. In
 * [ScreeningMode.OFF] nothing runs. A failed call yields [ScreenSignalKind.SCREENING_UNAVAILABLE] for that
 * item and never throws. Signals carry the kind and the caller's source label only; item text is never logged,
 * and the Guardrail's assessment detail is not read beyond whether it intervened.
 *
 * One instance per inspection: [ownInspectionId] is the only inspection id the output may mention.
 */
internal class BedrockGuardrailScreening(
    private val client: BedrockRuntimeClient,
    private val config: ScreeningConfig,
    ownInspectionId: String,
) : ScreeningPort {
    private val detector = SecretShapeDetector(ownInspectionId)

    override suspend fun screenInputs(items: List<ScreenItem>): List<ScreenSignal> {
        if (config.mode == ScreeningMode.OFF) return emptyList()
        return items.mapNotNull { item ->
            signalFor(item, GuardrailContentSource.Input, ScreenSignalKind.PROMPT_ATTACK)
        }
    }

    override suspend fun screenOutputs(fields: List<ScreenItem>): List<ScreenSignal> {
        if (config.mode == ScreeningMode.OFF) return emptyList()
        return fields.flatMap { field ->
            listOfNotNull(signalFor(field, GuardrailContentSource.Output, ScreenSignalKind.SENSITIVE_INFORMATION)) +
                listOfNotNull(
                    ScreenSignal(ScreenSignalKind.SECRET_SHAPE, field.label)
                        .takeIf { detector.detect(field.text).isNotEmpty() },
                )
        }
    }

    /** The flagged signal, an unavailable signal when the call fails, or null when the Guardrail passed it. */
    private suspend fun signalFor(
        item: ScreenItem,
        source: GuardrailContentSource,
        flaggedKind: ScreenSignalKind,
    ): ScreenSignal? =
        try {
            val response = client.applyGuardrail(
                ApplyGuardrailRequest {
                    guardrailIdentifier = config.guardrailId
                    guardrailVersion = config.guardrailVersion
                    this.source = source
                    content = listOf(GuardrailContentBlock.Text(GuardrailTextBlock { text = item.text }))
                },
            )
            if (response.action == GuardrailAction.GuardrailIntervened) ScreenSignal(flaggedKind, item.label) else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Class name only: the message could echo request content.
            logger.warn { "Guardrail call failed for source=${item.label} (${e::class.simpleName})" }
            ScreenSignal(ScreenSignalKind.SCREENING_UNAVAILABLE, item.label)
        }
}
