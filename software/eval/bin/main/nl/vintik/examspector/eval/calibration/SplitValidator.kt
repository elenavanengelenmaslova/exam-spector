package nl.vintik.examspector.eval.calibration

/** Deterministic rules for `split.json` against the loaded set. Local and free. */
object SplitValidator {
    fun validate(examples: List<CalibrationExample>, file: SplitFile): List<SplitProblem> {
        val problems = mutableListOf<SplitProblem>()
        val ids = examples.map { it.id }.toSet()
        (ids - file.assignments.keys).sorted().forEach { problems += SplitProblem(it, "example has no split assignment") }
        (file.assignments.keys - ids).sorted().forEach { problems += SplitProblem(it, "assignment refers to an unknown example") }
        if (file.idFingerprint != SplitPlanner.fingerprint(ids)) {
            problems += SplitProblem("set", "id fingerprint does not match examples.json: the set changed, regenerate and review the split")
        }
        val byId = examples.associateBy { it.id }
        SplitName.entries.forEach { split ->
            val members = file.assignments.filterValues { it == split }.keys.mapNotNull { byId[it] }
            val missing = CalibrationLabel.entries.toSet() - members.map { it.label }.toSet()
            if (missing.isNotEmpty()) problems += SplitProblem(split.name, "split lacks labels: $missing")
        }
        val expected = SplitPlanner.plan(examples, file.seed, file.heldOutFraction)
        if (expected != file.assignments.toSortedMap()) {
            val moved = expected.filter { (id, s) -> file.assignments[id] != s }.keys.sorted()
            problems += SplitProblem("set", "stored assignments differ from the documented seed's plan; moved: $moved")
        }
        return problems
    }
}
