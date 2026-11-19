package nl.vintik.questiondoctor.infra.aws.api.handler

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import nl.vintik.questiondoctor.infra.aws.core.config.Environment
import nl.vintik.questiondoctor.infra.aws.core.coreModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * Property test for [ReviewHandler] — design Property 11: a disabled kill switch triggers zero review
 * invocations.
 *
 * For any `AI_REVIEW_ENABLED` value that disables review (any non-`"true"`, non-absent, non-empty
 * value), handling any request body returns HTTP 503 and the [AiReviewPort] is invoked zero times.
 * This is the control-flow guarantee behind Requirement 8.2: a disabled service makes zero Bedrock
 * calls because the handler short-circuits at the kill-switch step, before parse/validate/map/invoke.
 *
 * **No Bedrock involvement.** The handler resolves its [ReviewQuestionUseCase] through Koin. This test
 * starts Koin with [coreModule] (which binds `ReviewQuestionUseCase(aiReview = get())`) plus a module
 * that binds the [AiReviewPort] to a MockK mock — the real `reviewModule`/`BedrockReviewAdapter` is
 * never loaded, so no AWS SDK or Bedrock client is constructed. `verify`-ing zero interactions on the
 * mock proves the port (and therefore Bedrock) was never touched.
 *
 * **Environment seam.** As in `KillSwitchGateProperties`, the kill switch is driven through
 * `mockkObject(Environment)` stubbing `rawAiReviewEnabled`, not real process env vars — deterministic
 * and thread-safe per iteration. Mock and Koin are installed and torn down inside each iteration so no
 * global state leaks between runs.
 *
 * Runs on every build with no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 8.2
 */
class KillSwitchZeroInvocationProperties {

    @Property(tries = 200)
    fun `a disabled kill switch returns 503 and invokes the review port zero times`(
        @ForAll("disablingValues") disablingValue: String,
        @ForAll("requestBodies") body: String?,
    ) {
        val aiReviewPort = mockk<AiReviewPort>()

        // Resolve the use case from the mocked port only — the Bedrock adapter module is never loaded.
        startKoin {
            modules(
                coreModule,
                module { single<AiReviewPort> { aiReviewPort } },
            )
        }
        mockkObject(Environment)
        try {
            every { Environment.rawAiReviewEnabled } returns disablingValue

            val handler = ReviewHandler()
            val response = handler.handleRequest(jsonRequest(body), mockk<Context>(relaxed = true))

            assertEquals(
                HTTP_SERVICE_UNAVAILABLE,
                response.statusCode,
                "AI_REVIEW_ENABLED=<$disablingValue> disables review, so any request must get 503",
            )
            // The core guarantee: the kill switch short-circuits before the use case runs, so the port
            // — and therefore Bedrock — is never called (R8.2).
            coVerify(exactly = 0) { aiReviewPort.assess(any(), any()) }
        } finally {
            unmockkObject(Environment)
            if (GlobalContext.getOrNull() != null) {
                stopKoin()
            }
        }
    }

    /** An API Gateway event carrying a JSON content type (so the media-type check passes) and [body]. */
    private fun jsonRequest(body: String?): APIGatewayProxyRequestEvent =
        APIGatewayProxyRequestEvent()
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(body)

    /**
     * Values that must disable AI review: any non-empty string other than the literal `"true"`
     * (mirrors the disabling half of `KillSwitchGateProperties`).
     */
    @Provide
    fun disablingValues(): Arbitrary<String> =
        Arbitraries.strings().ofMinLength(1).ofMaxLength(50).filter { it != "true" }

    /**
     * Arbitrary request bodies — valid-looking JSON, malformed JSON, empty, and absent — to show the
     * 503 short-circuit happens for *any* request, before the body is ever parsed or validated.
     */
    @Provide
    fun requestBodies(): Arbitrary<String?> =
        Arbitraries.of(
            null,
            "",
            "{}",
            "not json at all",
            """{"stem":"x","options":[],"format":"SINGLE_ANSWER"}""",
            """{"format":"BOGUS"}""",
        )

    private companion object {
        const val HTTP_SERVICE_UNAVAILABLE = 503
    }
}
