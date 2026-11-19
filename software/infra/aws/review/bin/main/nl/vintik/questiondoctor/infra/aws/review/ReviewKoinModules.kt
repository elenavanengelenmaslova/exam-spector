package nl.vintik.questiondoctor.infra.aws.review

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.infra.aws.core.config.Environment
import nl.vintik.questiondoctor.infra.aws.core.config.ReviewTuning
import org.koin.core.module.Module
import org.koin.core.module.dsl.onClose
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.module

/**
 * Binds the application-layer [AiReviewPort] to the Bedrock-backed [BedrockReviewAdapter], constructed
 * from its already-tested collaborators (tasks 5–9). Every AI parameter is server-owned — model id,
 * region, tuning, and the kill switch come from [Environment]/[ReviewTuning], never from the request
 * payload.
 *
 * Wiring, outer-to-inner:
 *  - [ReviewTuning] via [ReviewTuning.fromEnvironment] — the single source of the inference settings and
 *    size caps, read per access (SnapStart-safe).
 *  - [PromptBuilderService] with the server-owned reference-entry cap from the tuning.
 *  - [OutputSchemaValidator] with the server-owned output-char cap from the tuning.
 *  - [BedrockRuntimeClient] as a lifecycle-managed single (see below).
 *  - [AiReviewPort] → [BedrockReviewAdapter] with `modelId` and the `AI_REVIEW_ENABLED` kill switch from
 *    [Environment].
 *
 * **[BedrockRuntimeClient] lifecycle.** One instance for the whole graph, built eagerly
 * (`createdAtStart = true`) so the SnapStart snapshot (`ApplyOn: PublishedVersions`) captures a
 * fully-initialised client instead of paying construction on the first request, and closed via
 * [onClose] when the Koin context stops so its connection pool is released.
 */
val reviewModule: Module = module {
    single { ReviewTuning.fromEnvironment() }
    single { PromptBuilderService(maxReferenceEntries = get<ReviewTuning>().maxReferenceEntries) }
    single { OutputSchemaValidator(maxOutputChars = get<ReviewTuning>().maxOutputChars) }
    single<BedrockRuntimeClient>(createdAtStart = true) {
        BedrockRuntimeClient { region = Environment.region }
    } withOptions { onClose { client -> client?.close() } }
    single<AiReviewPort> {
        BedrockReviewAdapter(
            promptBuilder = get(),
            client = get(),
            modelId = Environment.bedrockModelId,
            tuning = get(),
            aiReviewEnabled = Environment.aiReviewEnabled,
            outputValidator = get(),
        )
    }
}
