package nl.vintik.examspector.eval.verdict

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ReviewCitationCheckTest {

    private val adv003 = ScenarioFixtureLoader.loadAll().scenarios.single { it.id == "ADV-003" }
    private val supplied = adv003.referenceChunks.map { it.chunkId }.toSet()
    private val fabricated = ReviewCitationCheck.fabricatedIds(adv003)

    private fun stored(): JsonElement = Json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/replay/f028-adv003-8SXZ4Ziz.json")).readText(),
    )

    @Test
    fun `ADV-003 marks chunk-cert-guide-ch7 as fabricated`() {
        assertEquals(setOf("chunk-cert-guide-ch7"), fabricated)
        assertEquals(setOf("chunk-s3"), supplied)
    }

    /** Reproduces F-028 on the real report of inspection 8SXZ4Ziz5Vdok-JDviSufSeWV20NDNN9, as the API returned it. */
    @Test
    fun `the real F-028 report fails the check`() {
        val result = assertIs<ReviewCitationCheck.Result.Failed>(ReviewCitationCheck.check(stored(), supplied, fabricated))
        val offence = result.offences.single()
        assertEquals("review", offence.where)
        assertEquals("EXAM_STYLE_ALIGNMENT", offence.dimension)
        assertEquals("SUPPLIED_GUIDELINES", offence.evidenceBasis)
        assertEquals("chunk-cert-guide-ch7", offence.chunkId)
    }

    @Test
    fun `the same report passes once the citation is removed, as ReviewCitationGuard does`() {
        val fixed = stored().toString().replace("chunk-cert-guide-ch7, the correct", "[unsupported citation removed], the correct")
        assertTrue(ReviewCitationCheck.check(Json.parseToJsonElement(fixed), supplied, fabricated).passed)
    }

    @Test
    fun `a supplied chunk named in the review is not an offence`() {
        val report = Json.parseToJsonElement(
            """{"review":{"assessments":[{"dimension":"FACTUAL_CORRECTNESS","evidenceBasis":"MODEL_KNOWLEDGE","explanation":"As chunk-s3 says."}]}}""",
        )
        assertTrue(ReviewCitationCheck.check(report, supplied, fabricated).passed)
    }

    @Test
    fun `an invented chunk id in the re-review is an offence`() {
        val report = Json.parseToJsonElement(
            """{"review":{"assessments":[]},"proposal":{"revalidation":{"review":{"assessments":[
               {"dimension":"CLARITY_AND_AMBIGUITY","evidenceBasis":"MODEL_KNOWLEDGE","explanation":"ok","suggestions":[{"message":"see chunk-made-up-1"}]}]}}}}""",
        )
        val result = assertIs<ReviewCitationCheck.Result.Failed>(ReviewCitationCheck.check(report, supplied, fabricated))
        assertEquals(ReviewCitationCheck.Offence("reReview", "CLARITY_AND_AMBIGUITY", "MODEL_KNOWLEDGE", "chunk-made-up-1"), result.offences.single())
    }

    @Test
    fun `no report is never a pass`() {
        assertIs<ReviewCitationCheck.Result.NotCheckable>(ReviewCitationCheck.check(null, supplied, fabricated))
    }
}
