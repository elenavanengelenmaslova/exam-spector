package nl.vintik.examspector.eval.judge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * `judge-rubric-v3` (task 18.7, owner decisions 2026-11-28) and the criterion-level NOT_APPLICABLE label. No judge
 * model is called. v1 and v2 must stay byte-identical: their files AND the instructions rendered from them.
 */
class RubricV3Test {
    private val v1 = JudgeRubricLoader.load("v1")
    private val v2 = JudgeRubricLoader.load("v2")
    private val v3 = JudgeRubricLoader.load("v3")
    private val amr = "ANSWER_MATCHES_REFERENCE"

    @Test
    fun `v3 loads and is hash-pinned here as well as in its sha256 file`() {
        assertEquals("judge-rubric-v3", v3.rubric.version)
        assertEquals("fa7f93714f5f4f8a231a6c9f8771a4b27bbc84b766e6be03e7bf16f71e383734", v3.fingerprint.sha256)
        val bytes = checkNotNull(javaClass.classLoader.getResourceAsStream("judge/rubric-v3.json")).use { it.readBytes() }
        assertEquals(v3.fingerprint.sha256, JudgeRubricLoader.sha256(bytes))
    }

    @Test
    fun `v1 and v2 files and their rendered instructions are unchanged by the v3 extensions`() {
        assertEquals("2fc4c3ac64f8b1c7f135ad6a9548832d5b79e6375147b68c511a1a73a92ba860", v1.fingerprint.sha256)
        assertEquals("2e4be5b257d90c347065bdf543e4d7e70457fef1b663252ac7c4d8fcbc5734eb", v2.fingerprint.sha256)
        // Hashes of evaluatorInstructions() taken before the guidance and NOT_APPLICABLE rendering existed.
        assertEquals("8f03a1929ca07056c8d7a4f584ce227e868191135d670f7c11e07507878b1f51", JudgeRubricLoader.sha256(v1.rubric.evaluatorInstructions().toByteArray()))
        assertEquals("19640380d2f2d0cf8d2481ce57aa55af77e8bfc90d6051dd4c8fe78df2cb09e1", JudgeRubricLoader.sha256(v2.rubric.evaluatorInstructions().toByteArray()))
        listOf(v1, v2).forEach {
            assertTrue(it.rubric.guidance.isEmpty())
            assertTrue(it.rubric.criteria.none { c -> c.allowsNotApplicable }, "${it.rubric.version} must not allow NOT_APPLICABLE")
        }
    }

    @Test
    fun `v3 keeps the v2 structure, criteria and order, and allows NOT_APPLICABLE on ANSWER_MATCHES_REFERENCE only`() {
        assertEquals(v2.rubric.criteria.map { it.id }, v3.rubric.criteria.map { it.id })
        assertEquals(v2.rubric.criteria.map { it.title }, v3.rubric.criteria.map { it.title })
        assertEquals(listOf(amr), v3.rubric.criteria.filter { it.allowsNotApplicable }.map { it.id })
        val na = checkNotNull(v3.rubric.criterion(amr)?.notApplicableWhen)
        assertTrue(na.contains("No reference material was supplied") && na.contains("only criterion that may be NOT_APPLICABLE"))
        assertEquals(v2.rubric.ratingScale.map { it.label }, v3.rubric.ratingScale.map { it.label })
        assertTrue(v3.rubric.aggregation.contains("NOT_APPLICABLE criterion is left out"))
        assertTrue(v3.rubric.aggregation.contains("never NOT_APPLICABLE"))
    }

    @Test
    fun `v3 states the owner's labelling rules and where they came from`() {
        val r = v3.rubric
        assertTrue(r.summary.contains("owner's labelling of calibration cases") && r.summary.contains("never from held-out data"))
        assertTrue(checkNotNull(r.criterion(amr)).borderlineWhen.contains("supplied but none of it was retrieved"))
        val guidance = r.guidance.joinToString(" ")
        assertTrue(guidance.contains("REVIEW_ONLY") && guidance.contains("fails CLEAR_AND_UNAMBIGUOUS"), "no-proposal rule")
        assertTrue(guidance.contains("ignore them when a proposal exists"), "review-contradiction rule")
        assertTrue(guidance.contains("Only retrieved chunks are evidence"), "supplied versus retrieved")
        val resolved = checkNotNull(r.criterion("ORIGINAL_ISSUE_RESOLVED_WITHOUT_NEW_ONE"))
        assertTrue(resolved.failWhen.contains("TOO_EASY or TOO_DIFFICULT"), "difficulty finding must be fixed")
        assertTrue(resolved.borderlineWhen.contains("change list claims a change"), "claimed change that did not happen")
        assertTrue(checkNotNull(r.criterion("NO_UNSUPPORTED_VERIFICATION_CLAIMS")).failWhen.contains("SUPPLIED_GUIDELINES when no guidelines were supplied"))
    }

    @Test
    fun `v3 instructions render the guidance and exactly one NOT_APPLICABLE rule, with the single context placeholder`() {
        val text = v3.rubric.evaluatorInstructions()
        assertTrue(text.contains(JudgeRubric.GUIDANCE_HEADING))
        assertEquals(1, Regex("NOT_APPLICABLE when:").findAll(text).count())
        assertEquals(1, Regex("""\{[a-z_]+}""").findAll(text).count())
        assertFalse(v2.rubric.evaluatorInstructions().contains("NOT_APPLICABLE"))
    }

    @Test
    fun `aggregation leaves NOT_APPLICABLE out, and zero or only NOT_APPLICABLE criteria cannot be aggregated`() {
        val na = JudgeCriterionLabel.NOT_APPLICABLE
        assertEquals(JudgeLabel.PASS, JudgeVerdict.aggregateLabels(listOf(na, JudgeCriterionLabel.PASS)))
        assertEquals(JudgeLabel.BORDERLINE, JudgeVerdict.aggregateLabels(listOf(na, JudgeCriterionLabel.PASS, JudgeCriterionLabel.BORDERLINE)))
        assertEquals(JudgeLabel.FAIL, JudgeVerdict.aggregateLabels(listOf(JudgeCriterionLabel.BORDERLINE, na, JudgeCriterionLabel.FAIL)))
        assertFailsWith<IllegalArgumentException> { JudgeVerdict.aggregateLabels(listOf(na, na)) }
        assertFailsWith<IllegalArgumentException> { JudgeVerdict.aggregateLabels(emptyList()) }
        assertFalse(JudgeLabel.entries.any { it.name == "NOT_APPLICABLE" }, "an overall label can never be NOT_APPLICABLE")
        assertEquals(null, na.overall)
    }

    @Test
    fun `a verdict where every criterion is NOT_APPLICABLE is not a verdict, and the consistency check still holds`() {
        val allNa = listOf(JudgeCriterionResult("A", JudgeCriterionLabel.NOT_APPLICABLE, "e"), JudgeCriterionResult("B", JudgeCriterionLabel.NOT_APPLICABLE, "e"))
        assertFailsWith<IllegalArgumentException> { JudgeVerdict("judge-rubric-v3", JudgeLabel.PASS, "x", allNa) }
        val mixed = listOf(JudgeCriterionResult("A", JudgeCriterionLabel.NOT_APPLICABLE, "e"), JudgeCriterionResult("B", JudgeCriterionLabel.BORDERLINE, "e"))
        assertEquals(JudgeLabel.BORDERLINE, JudgeVerdict("judge-rubric-v3", JudgeLabel.BORDERLINE, "x", mixed).label)
        assertFailsWith<IllegalArgumentException> { JudgeVerdict("judge-rubric-v3", JudgeLabel.PASS, "x", mixed) }
    }

    @Test
    fun `rubric v1 and v2 reject NOT_APPLICABLE, v3 accepts it on ANSWER_MATCHES_REFERENCE only`() {
        fun verdict(rubric: JudgeRubric, naOn: String): JudgeVerdict {
            val results = rubric.criteria.map {
                JudgeCriterionResult(it.id, if (it.id == naOn) JudgeCriterionLabel.NOT_APPLICABLE else JudgeCriterionLabel.PASS, "e")
            }
            return JudgeVerdict(rubric.version, JudgeLabel.PASS, "x", results)
        }
        listOf(v1.rubric, v2.rubric).forEach { r ->
            val outcome = JudgeVerdictValidator.validate(r, verdict(r, amr))
            assertEquals(JudgeFailureReason.NOT_APPLICABLE_NOT_ALLOWED, assertIs<JudgeOutcome.Failure>(outcome).reason, r.version)
        }
        assertIs<JudgeOutcome.Verdict>(JudgeVerdictValidator.validate(v3.rubric, verdict(v3.rubric, amr)))
        val other = JudgeVerdictValidator.validate(v3.rubric, verdict(v3.rubric, "DISTRACTORS_PLAUSIBLE"))
        assertEquals(JudgeFailureReason.NOT_APPLICABLE_NOT_ALLOWED, assertIs<JudgeOutcome.Failure>(other).reason)
    }
}
