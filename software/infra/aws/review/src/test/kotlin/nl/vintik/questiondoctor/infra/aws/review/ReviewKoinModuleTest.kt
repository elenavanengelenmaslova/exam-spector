package nl.vintik.questiondoctor.infra.aws.review

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import io.mockk.mockk
import nl.vintik.questiondoctor.application.port.AiReviewPort
import org.junit.jupiter.api.Test
import org.koin.core.context.stopKoin
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.assertIs
import kotlin.test.assertSame

/**
 * Wiring example test for [reviewModule] (task 10.2).
 *
 * This is a **bottom-layer, zero-Bedrock** check of the clean-architecture composition root: it proves
 * the Koin graph that binds the application-layer [AiReviewPort] to the real [BedrockReviewAdapter] is
 * valid — every collaborator the adapter needs ([PromptBuilderService], the [BedrockRuntimeClient],
 * [nl.vintik.questiondoctor.infra.aws.core.config.ReviewTuning], [OutputSchemaValidator], the
 * server-owned `modelId`, and the `AI_REVIEW_ENABLED` kill switch) is satisfied, with no missing or
 * duplicate definitions — **without calling Bedrock** (Req 2.1, 8.1).
 *
 * The test starts the real module and resolves [AiReviewPort], asserting it is a
 * [BedrockReviewAdapter]. This exercises *construction* of the whole graph (the task's "construction
 * only"): the real [PromptBuilderService], [OutputSchemaValidator], and `ReviewTuning` are built from
 * their server-owned configuration (all with safe defaults, so no env vars are required), and the
 * adapter is wired from them with the server-owned `modelId` and the `AI_REVIEW_ENABLED` kill switch.
 * A missing or mistyped collaborator definition would surface here as a resolution failure.
 *
 * The only override is the [BedrockRuntimeClient], replaced by a MockK stand-in so the eager
 * (`createdAtStart = true`) client single constructs with no AWS credentials, no region lookup, and no
 * network — and the `onClose` lifecycle hook has a safe `close()` to call. No `converse` call is ever
 * made because nothing invokes `assess`, so Bedrock is never called.
 *
 * Koin's static `verify()` was considered but is a poor fit here: it reflects on the primary
 * constructor of every bound type, so it descends into the `ReviewTuning` value object's six scalar
 * parameters (and the adapter's server-owned `modelId`/`aiReviewEnabled` literals), forcing a growing
 * whitelist of `String`/`Boolean`/`Int`/`Float` that checks value-object shape rather than the DI
 * graph. Starting the module and resolving the port is the stronger, less misleading "construction
 * only" check the task asks for.
 */
class ReviewKoinModuleTest {

    @AfterTest
    fun tearDown() {
        // Defensive: the test uses an isolated koinApplication instance and never startKoin(), but stop
        // any global context in case a future change introduces one, so tests stay independent.
        stopKoin()
    }

    @Test
    fun `reviewModule resolves AiReviewPort to the real BedrockReviewAdapter without calling Bedrock`() {
        // Relaxed mock: the eager BedrockRuntimeClient single must construct without AWS credentials or
        // network, and the module's onClose hook needs a safe close() to call on context shutdown.
        val mockClient = mockk<BedrockRuntimeClient>(relaxed = true)

        // Override only the Bedrock client; every other collaborator is the real production component
        // built from its server-owned configuration, so this proves the real graph constructs.
        val clientOverride = module {
            single<BedrockRuntimeClient> { mockClient }
        }

        val app = koinApplication {
            modules(reviewModule, clientOverride)
        }

        try {
            val port = app.koin.get<AiReviewPort>()

            assertIs<BedrockReviewAdapter>(
                port,
                "reviewModule must bind AiReviewPort to the real BedrockReviewAdapter",
            )
            // Resolving again yields the same single — the binding is a singleton, not re-constructed.
            assertSame(
                port,
                app.koin.get<AiReviewPort>(),
                "AiReviewPort must be a single instance",
            )
        } finally {
            app.close()
        }
    }
}
