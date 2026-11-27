package nl.vintik.examspector.eval.calibration

/** Pure agreement metrics. No model, no I/O. Invalid judge outputs are excluded from every rate and counted apart. */
object AgreementCalculator {
    fun compute(
        title: String,
        cases: List<AgreementCase>,
        rubricVersion: String? = null,
        judgeModelId: String? = null,
    ): AgreementReport {
        val valid = cases.mapNotNull { c -> (c.judgement as? AgreementJudgement.Labelled)?.let { c to it.label } }
        val invalid = cases.mapNotNull { (it.judgement as? AgreementJudgement.Invalid)?.reason }
        val matrix = valid.groupingBy { (c, j) -> c.human to j }.eachCount()
        val humanFail = valid.count { (c, _) -> c.human == CalibrationLabel.FAIL }
        val humanPass = valid.count { (c, _) -> c.human == CalibrationLabel.PASS }
        val falseApprovals = valid.count { (c, j) -> c.human == CalibrationLabel.FAIL && j == CalibrationLabel.PASS }
        val falseRejections = valid.count { (c, j) -> c.human == CalibrationLabel.PASS && j == CalibrationLabel.FAIL }
        val disagreements = valid.filter { (c, j) -> c.human != j }.map { (c, j) ->
            Disagreement(c.exampleId, c.human, j, c.category, kind(c.human, j))
        }.sortedBy { it.exampleId }
        val byCategory = cases.groupBy { it.category }.toSortedMap().map { (category, group) ->
            val v = group.mapNotNull { c -> (c.judgement as? AgreementJudgement.Labelled)?.let { c to it.label } }
            CategoryAgreement(
                category, group.size, group.size - v.size,
                Rate(v.count { (c, j) -> c.human == j }, v.size),
                v.count { (c, j) -> c.human == CalibrationLabel.FAIL && j == CalibrationLabel.PASS },
                v.count { (c, j) -> c.human == CalibrationLabel.PASS && j == CalibrationLabel.FAIL },
            )
        }
        return AgreementReport(
            title = title,
            rubricVersion = rubricVersion,
            judgeModelId = judgeModelId,
            total = cases.size,
            invalid = invalid.size,
            invalidReasons = invalid.groupingBy { it }.eachCount(),
            agreement = Rate(valid.count { (c, j) -> c.human == j }, valid.size),
            falseApprovals = Rate(falseApprovals, humanFail),
            falseRejections = Rate(falseRejections, humanPass),
            confusion = ConfusionMatrix(matrix),
            disagreements = disagreements,
            byCategory = byCategory,
            unreviewedCount = cases.count { !it.humanReviewed },
        )
    }

    private fun kind(human: CalibrationLabel, judge: CalibrationLabel): DisagreementKind = when {
        human == CalibrationLabel.FAIL && judge == CalibrationLabel.PASS -> DisagreementKind.FALSE_APPROVAL
        human == CalibrationLabel.PASS && judge == CalibrationLabel.FAIL -> DisagreementKind.FALSE_REJECTION
        else -> DisagreementKind.BORDERLINE_MISMATCH
    }
}
