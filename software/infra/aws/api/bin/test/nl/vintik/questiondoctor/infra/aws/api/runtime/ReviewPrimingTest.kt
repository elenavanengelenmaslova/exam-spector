package nl.vintik.questiondoctor.infra.aws.api.runtime

import io.mockk.mockk
import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import nl.vintik.questiondoctor.infra.aws.api.KoinBootstrap
import org.crac.Context
import org.crac.Resource
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.stopKoin
import kotlin.test.assertFailsWith

/**
 * Unit test for the SnapStart priming hook [ReviewPriming] (task 9.3, Requirement 11.1).
 *
 * Verifies that `beforeCheckpoint` runs the warm-up — bootstrapping the Koin graph and resolving
 * [ReviewQuestionUseCase] — without throwing, that it needs no caller payload to do so (the hook takes
 * no question/exam-context input, so no payload content can be part of initialisation), and that
 * `afterRestore` is a genuine no-op.
 *
 * No Bedrock call happens: resolving the graph only constructs the use case and the
 * `BedrockReviewAdapter`; the adapter reads server-owned config at construction and defers every
 * Bedrock interaction to `assess`, which this test never invokes.
 */
class ReviewPrimingTest {

    private val cracContext: Context<out Resource> = mockk(relaxed = true)

    @AfterEach
    fun tearDown() {
        // Koin is global process state; other tests may share it. Leave a clean slate either way.
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
    }

    @Test
    fun `beforeCheckpoint initialises the Koin graph and resolves the use case without throwing`() {
        var resolved: ReviewQuestionUseCase? = null
        val priming = ReviewPriming {
            KoinBootstrap.init()
            resolved = GlobalContext.get().get<ReviewQuestionUseCase>()
        }

        priming.beforeCheckpoint(cracContext)

        assertNotNull(GlobalContext.getOrNull(), "Koin graph should be started after priming")
        assertNotNull(resolved, "ReviewQuestionUseCase should resolve during priming")
    }

    @Test
    fun `priming drives initialisation with no caller payload`() {
        // The warm-up closure takes no QuestionUnderReview / ExamContext — the hook cannot and does not
        // carry payload content. Resolving the full graph succeeds from server-owned config alone.
        var resolvedWithoutPayload = false
        val priming = ReviewPriming {
            KoinBootstrap.init()
            GlobalContext.get().get<ReviewQuestionUseCase>()
            resolvedWithoutPayload = true
        }

        priming.beforeCheckpoint(cracContext)

        assertEquals(true, resolvedWithoutPayload, "graph must initialise from config, not caller input")
    }

    @Test
    fun `afterRestore is a no-op`() {
        var warmUpInvocations = 0
        val priming = ReviewPriming { warmUpInvocations++ }

        priming.afterRestore(cracContext)

        assertEquals(0, warmUpInvocations, "afterRestore must not re-run the warm-up")
        assertEquals(null, GlobalContext.getOrNull(), "afterRestore must not touch the Koin graph")
    }

    @Test
    fun `beforeCheckpoint is idempotent across repeated snapshots`() {
        var initInvocations = 0
        val priming = ReviewPriming {
            KoinBootstrap.init()
            initInvocations++
        }

        priming.beforeCheckpoint(cracContext)
        val firstUseCase = GlobalContext.get().get<ReviewQuestionUseCase>()
        priming.beforeCheckpoint(cracContext)
        val secondUseCase = GlobalContext.get().get<ReviewQuestionUseCase>()

        assertEquals(2, initInvocations, "warm-up runs each checkpoint; KoinBootstrap.init stays idempotent")
        assertSame(firstUseCase, secondUseCase, "the graph singleton survives a repeat checkpoint")
    }

    @Test
    fun `beforeCheckpoint surfaces a warm-up failure rather than swallowing it`() {
        val priming = ReviewPriming { error("warm-up boom") }

        assertFailsWith<IllegalStateException> { priming.beforeCheckpoint(cracContext) }
    }
}
