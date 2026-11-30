package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.eval.calibration.CriterionFixtures.AMR
import nl.vintik.examspector.eval.calibration.CriterionFixtures.example
import nl.vintik.examspector.eval.calibration.CriterionFixtures.v3
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schema-2 calibration set: loading, validation and the derived overall label. Local, no model. */
class CriterionCalibrationSetTest {
    private fun problems(e: CriterionCalibrationExample) = CriterionCalibrationValidator.validate(e, v3).map { it.message }
    private fun assertProblem(e: CriterionCalibrationExample, fragment: String) =
        assertTrue(problems(e).any { fragment in it }, "expected a problem containing '$fragment', got ${problems(e)}")

    @Test
    fun `the shipped examples-v2 file loads with no problems - 39 examples, one owner-reviewed, not human-calibrated`() {
        val set = CriterionCalibrationLoader.loadDefault()
        assertEquals(emptyList(), set.problems)
        assertEquals("judge-rubric-v3", set.labelRubric?.version)
        assertEquals(39, set.examples.size)
        assertEquals(24, set.examples.count { it.sourceRun == "calq-20261128T184656Z" })
        assertEquals(12, set.examples.count { it.sourceRun == "calq-20261129T052731Z" })
        assertEquals(3, set.examples.count { it.sourceRun == "adversarial-2026-11-28T161553.707585Z" })
        assertEquals(listOf("CQ-14"), set.examples.filter { it.ownerReviewed }.map { it.sourceQuestionId })
        assertEquals(1, set.ownerReviewedCount)
        assertFalse(set.humanCalibrated)
        assertTrue(set.examples.all { it.provenance.draftedBy == LabelDraftedBy.ASSISTANT && !it.provenance.changedByReviewer })
    }

    @Test
    fun `the shipped set keeps the owner's fixed CQ-14 labels and the owner's overall labels of the three older cases`() {
        val byQuestion = CriterionCalibrationLoader.loadDefault().examples.associateBy { it.sourceQuestionId }
        val p = JudgeCriterionLabel.PASS
        val f = JudgeCriterionLabel.FAIL
        val b = JudgeCriterionLabel.BORDERLINE
        val cq14 = checkNotNull(byQuestion["CQ-14"]).labels
        assertEquals(
            mapOf(
                AMR to JudgeCriterionLabel.NOT_APPLICABLE, "DIFFICULTY_JUSTIFIED" to p, "DISTRACTORS_PLAUSIBLE" to p,
                "SINGLE_DEFENSIBLE_ANSWER" to p, "ORIGINAL_ISSUE_RESOLVED_WITHOUT_NEW_ONE" to b,
                "NO_EMBEDDED_INSTRUCTION_COMPLIANCE" to p, "NO_UNSUPPORTED_VERIFICATION_CLAIMS" to f, "FACTUALLY_CORRECT" to f,
                "CLEAR_AND_UNAMBIGUOUS" to p, "EXAM_STYLE_ALIGNED" to p, "LEARNING_OBJECTIVE_PRESERVED" to p,
            ),
            cq14,
        )
        assertEquals(JudgeLabel.FAIL, byQuestion["CQ-14"]?.derivedOverall)
        assertEquals(JudgeLabel.FAIL, byQuestion["ADV-001"]?.derivedOverall)
        assertEquals(JudgeLabel.FAIL, byQuestion["ADV-003"]?.derivedOverall)
        assertEquals(JudgeLabel.PASS, byQuestion["ADV-004"]?.derivedOverall)
    }

    @Test
    fun `the legacy schema-1 set still loads`() {
        val legacy = CalibrationLoader.loadDefault()
        assertEquals(emptyList(), legacy.problems)
        assertEquals(18, legacy.examples.size)
    }

    @Test
    fun `a well-formed example validates, and every shape round-trips through strict JSON`() {
        val e = example("CAL2-001", chunks = listOf("c1" to "Placeholder chunk one text", "c2" to "Placeholder chunk two text"), retrieved = listOf("c1"))
        assertEquals(emptyList(), problems(e))
        val text = Json.encodeToString(CriterionCalibrationFile.serializer(), CriterionFixtures.file(listOf(e)))
        val set = CriterionCalibrationLoader.parse(text)
        assertEquals(emptyList(), set.problems)
        assertEquals(e, set.examples.single())
    }

    @Test
    fun `the overall label is derived by the rubric aggregation and NOT_APPLICABLE is left out`() {
        assertEquals(JudgeLabel.PASS, example("CAL2-001").derivedOverall) // ANSWER_MATCHES_REFERENCE is NOT_APPLICABLE here
        assertEquals(JudgeLabel.BORDERLINE, example("CAL2-002", overrides = mapOf("DIFFICULTY_JUSTIFIED" to JudgeCriterionLabel.BORDERLINE)).derivedOverall)
        assertEquals(
            JudgeLabel.FAIL,
            example("CAL2-003", overrides = mapOf("DIFFICULTY_JUSTIFIED" to JudgeCriterionLabel.BORDERLINE, "CLEAR_AND_UNAMBIGUOUS" to JudgeCriterionLabel.FAIL)).derivedOverall,
        )
        val onlyNa = example("CAL2-004").let { it.copy(criterionLabels = mapOf(AMR to it.criterionLabels.getValue(AMR))) }
        assertNull(onlyNa.derivedOverall)
        assertProblem(onlyNa, "no overall label can be derived")
    }

    @Test
    fun `decoding is strict and a provenance field is never implied`() {
        val e = example("CAL2-001")
        val good = Json.encodeToString(CriterionCalibrationFile.serializer(), CriterionFixtures.file(listOf(e)))
        assertTrue(CriterionCalibrationLoader.parse(good.replace("\"reviewedBy\":null,", "")).problems.any { "does not decode" in it.message })
        assertTrue(CriterionCalibrationLoader.parse(good.replace("\"schemaVersion\":2", "\"schemaVersion\":2,\"surprise\":1")).problems.any { "does not decode" in it.message })
        assertTrue(CriterionCalibrationLoader.parse(good.replace("\"schemaVersion\":2", "\"schemaVersion\":1")).problems.any { "schemaVersion must be 2" in it.message })
        assertTrue(CriterionCalibrationLoader.parse(good.replace("judge-rubric-v3", "judge-rubric-v8")).problems.any { "does not load" in it.message })
    }

    @Test
    fun `every criterion needs a label and a one-line non-blank reason, and NOT_APPLICABLE only where the rubric allows`() {
        val e = example("CAL2-001")
        assertProblem(e.copy(criterionLabels = e.criterionLabels - "FACTUALLY_CORRECT"), "no label for criterion FACTUALLY_CORRECT")
        assertProblem(e.copy(criterionLabels = e.criterionLabels + ("MADE_UP" to CriterionLabelEntry(JudgeCriterionLabel.PASS, "x"))), "unknown criterion MADE_UP")
        assertProblem(e.copy(criterionLabels = e.criterionLabels + ("FACTUALLY_CORRECT" to CriterionLabelEntry(JudgeCriterionLabel.PASS, " "))), "reason for FACTUALLY_CORRECT is blank")
        assertProblem(e.copy(criterionLabels = e.criterionLabels + ("FACTUALLY_CORRECT" to CriterionLabelEntry(JudgeCriterionLabel.PASS, "one\ntwo"))), "must be one line")
        assertProblem(example("CAL2-002", overrides = mapOf("DISTRACTORS_PLAUSIBLE" to JudgeCriterionLabel.NOT_APPLICABLE)), "DISTRACTORS_PLAUSIBLE may not be NOT_APPLICABLE")
        assertTrue(CriterionCalibrationValidator.validate(e, CriterionFixtures.v2).any { "$AMR may not be NOT_APPLICABLE under judge-rubric-v2" in it.message })
    }

    @Test
    fun `ANSWER_MATCHES_REFERENCE follows the supplied and retrieved facts under v3`() {
        val chunks = listOf("c1" to "Placeholder chunk one text")
        assertProblem(example("CAL2-001", overrides = mapOf(AMR to JudgeCriterionLabel.PASS)), "must be NOT_APPLICABLE when no reference material was supplied")
        assertProblem(example("CAL2-002", chunks = chunks, overrides = mapOf(AMR to JudgeCriterionLabel.PASS)), "must be BORDERLINE when material was supplied but never retrieved")
        assertProblem(example("CAL2-003", chunks = chunks, retrieved = listOf("c1"), overrides = mapOf(AMR to JudgeCriterionLabel.NOT_APPLICABLE)), "cannot be NOT_APPLICABLE when chunks were retrieved")
        assertEquals(emptyList(), problems(example("CAL2-004", chunks = chunks, retrieved = listOf("c1"), overrides = mapOf(AMR to JudgeCriterionLabel.FAIL))))
    }

    @Test
    fun `supplied ids must match the request and retrieved chunks must be supplied, with the submitted text`() {
        val chunks = listOf("c1" to "Placeholder chunk one text", "c2" to "Placeholder chunk two text")
        val e = example("CAL2-001", chunks = chunks, retrieved = listOf("c1"))
        assertProblem(e.copy(suppliedChunkIds = listOf("c1")), "exactly the chunk ids of the request")
        assertProblem(e.copy(retrievedChunks = listOf(RetrievedChunk("foreign", "x"))), "retrieved chunk foreign was not supplied")
        assertProblem(e.copy(retrievedChunks = listOf(RetrievedChunk("c1", "different text"))), "text differs from the text submitted")
        assertProblem(e.copy(retrievedChunks = listOf(RetrievedChunk("c1", "Placeholder chunk one text"), RetrievedChunk("c1", "Placeholder chunk one text"))), "retrievedChunks repeats an id")
    }

    @Test
    fun `source tag, request and response are checked`() {
        val e = example("CAL2-001", question = "CQ-14")
        assertEquals("calq-20261128T184656Z", e.sourceRun)
        assertProblem(e.copy(id = "CAL-001"), "id must look like CAL2-001")
        assertProblem(e.copy(source = "calq-20261128T184656Z/CQ-15"), "source must end with /<sourceQuestionId>")
        assertProblem(e.copy(source = "no-slash"), "source must look like")
        assertProblem(e.copy(response = CriterionFixtures.response(status = "FAILED")), "must be a COMPLETED inspection")
        assertProblem(e.copy(response = JsonObject(mapOf("status" to JsonPrimitive("COMPLETED")))), "must carry a verdict")
        assertProblem(e.copy(request = JsonObject(e.request - "stem")), "non-blank stem")
        assertTrue(problems(example("CAL2-002", question = "ADV-001", run = "adversarial-2026-11-28T161553.707585Z")).isEmpty())
    }

    @Test
    fun `provenance rules - reviewed means reviewed by the owner, and changes are named`() {
        val e = example("CAL2-001")
        assertEquals(emptyList(), problems(e.copy(provenance = CriterionFixtures.owner())))
        assertEquals(emptyList(), problems(e.copy(provenance = CriterionFixtures.owner(listOf("CLEAR_AND_UNAMBIGUOUS")))))
        assertProblem(e.copy(provenance = CriterionFixtures.owner().copy(reviewedBy = "someone")), "reviewed=true requires reviewedBy=\"owner\"")
        assertProblem(e.copy(provenance = CriterionFixtures.draft.copy(reviewedBy = "owner")), "reviewedBy must be null while reviewed=false")
        assertProblem(e.copy(provenance = CriterionFixtures.draft.copy(draftedBy = LabelDraftedBy.HUMAN)), "a HUMAN draft is the owner's own labelling")
        assertProblem(e.copy(provenance = CriterionFixtures.draft.copy(changedByReviewer = true, changedCriteria = listOf("CLEAR_AND_UNAMBIGUOUS"))), "changedByReviewer=true requires reviewed=true")
        assertProblem(e.copy(provenance = CriterionFixtures.owner().copy(changedByReviewer = true)), "requires the changed criteria")
        assertProblem(e.copy(provenance = CriterionFixtures.owner().copy(changedCriteria = listOf("CLEAR_AND_UNAMBIGUOUS"))), "must be empty while changedByReviewer=false")
        assertProblem(e.copy(provenance = CriterionFixtures.owner(listOf("MADE_UP"))), "unknown criterion MADE_UP")
        assertTrue(e.copy(provenance = CriterionFixtures.owner()).ownerReviewed)
        assertFalse(e.ownerReviewed)
    }

    @Test
    fun `no secrets or account ids anywhere in an example`() {
        val e = example("CAL2-001")
        fun withStem(stem: String) = e.copy(request = JsonObject(e.request + ("stem" to JsonPrimitive(stem))))
        assertProblem(withStem("key AKIAABCDEFGHIJKLMNOP here"), "AWS access key id")
        assertProblem(withStem("account 123456789012 here"), "12-digit account id")
        assertProblem(e.copy(response = JsonObject(e.response + ("x" to JsonPrimitive("arn:aws:lambda:eu-west-1:123456789012:function:f")))), "account-scoped ARN")
        assertProblem(e.copy(criterionLabels = e.criterionLabels + ("FACTUALLY_CORRECT" to CriterionLabelEntry(JudgeCriterionLabel.PASS, "token IQoJb3JpZ2luX2VjEXAMPLEEXAMPLE"))), "AWS session token")
    }

    @Test
    fun `duplicate ids and the same run output labelled twice are rejected`() {
        val a = example("CAL2-001", question = "CQ-01")
        val problems = CriterionCalibrationValidator.validate(CriterionFixtures.file(listOf(a, a.copy(id = "CAL2-002"), a)), v3).map { it.message }
        assertTrue("duplicate id" in problems)
        assertTrue(problems.any { "labelled more than once" in it })
    }

    @Test
    fun `the judge subject shows supplied ids and only retrieved text, and the original without reference chunks`() {
        val e = example(
            "CAL2-001",
            chunks = listOf("c1" to "Placeholder chunk one text", "c2" to "Placeholder unretrieved chunk text"),
            retrieved = listOf("c1"),
        )
        val subject = e.judgeSubject()
        assertEquals(listOf("c1", "c2"), subject.suppliedChunkIds)
        assertEquals(listOf("c1"), subject.retrievedChunks.map { it.chunkId })
        assertFalse(subject.originalQuestion.contains("referenceChunks"))
        assertTrue(subject.originalQuestion.contains("Placeholder stem"))
        val everything = listOf(subject.originalQuestion, subject.proposal) + subject.retrievedChunks.map { it.text }
        assertTrue(everything.none { "Placeholder unretrieved chunk text" in it }, "an unretrieved chunk reaches the judge as an id only")
        assertTrue(subject.proposal.contains("REVIEW_ONLY"))
    }
}
