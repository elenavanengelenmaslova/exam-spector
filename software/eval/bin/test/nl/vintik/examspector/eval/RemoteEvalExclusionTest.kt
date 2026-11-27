package nl.vintik.examspector.eval

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Proves tagged remote evals are excluded from the normal `test` task (and so from `testLocal`).
 *
 * [RemoteEvalCanary] fails if it is ever executed. The `test` task must therefore never run it. If
 * the exclusion in the root build is removed, `./gradlew test` goes red here. The guard below also
 * pins the tag name so the annotation and the Gradle exclusion cannot drift apart.
 */
class RemoteEvalExclusionTest {

    @Test
    fun `tag name matches the one the root build excludes`() {
        assertEquals("remote-eval", RemoteEval.TAG)
    }
}

@RemoteEval
class RemoteEvalCanary {

    @Test
    fun `must never run in the normal test task`() {
        fail("A @RemoteEval test ran in the normal test task: the remote-eval tag exclusion is broken.")
    }
}
