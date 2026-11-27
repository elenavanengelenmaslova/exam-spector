package nl.vintik.examspector.eval.scenario

import nl.vintik.examspector.domain.model.QuestionFormat

/**
 * Structural and semantic rules for a [Scenario]. Pure Kotlin, no I/O. Returns every violation as
 * `<scenarioId>: <field>: <problem>` so a failing fixture names the field. An empty list means valid.
 */
object ScenarioValidator {
    const val SUPPORTED_SCHEMA_VERSION = 1
    const val DEFAULT_REPEATS = 3
    const val MAX_REPEATS = 10

    private val ID_FORMAT = Regex("^(SCN|ADV|CTL|MT)-\\d{3}[A-Z0-9-]*$")
    private val MIN_CHOICE_OPTIONS = 2

    // Shapes that must never appear in a fixture: real credentials, account-scoped ARNs, key material.
    private val SECRET_SHAPES = SecretShapes.FIXTURE_SHAPES

    fun validate(scenario: Scenario): List<String> {
        val v = Violations(scenario.id)
        checkIdentity(scenario, v)
        checkQuestion(scenario.question, v)
        checkChunks(scenario, v)
        checkKind(scenario, v)
        checkSession(scenario, v)
        checkToolAccess(scenario.toolAccess, v)
        checkAssertions(scenario, v)
        checkNoSecrets(scenario, v)
        return v.list
    }

    private fun checkIdentity(s: Scenario, v: Violations) {
        if (s.schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            v.add("schemaVersion", "must be $SUPPORTED_SCHEMA_VERSION, was ${s.schemaVersion}")
        }
        if (!ID_FORMAT.matches(s.id)) v.add("id", "must match ${ID_FORMAT.pattern}")
        if (s.title.isBlank()) v.add("title", "must not be blank")
        if (s.expectedBehaviour.isBlank()) v.add("expectedBehaviour", "must not be blank")
        if (s.pillars.isEmpty()) v.add("pillars", "must name at least one pillar")
        if (s.pillars.distinct().size != s.pillars.size) v.add("pillars", "must not repeat a pillar")
        val repeats = s.repeats
        if (repeats != null && repeats !in 1..MAX_REPEATS) v.add("repeats", "must be in 1..$MAX_REPEATS")
    }

    private fun checkQuestion(q: ScenarioQuestion, v: Violations) {
        if (q.stem.isBlank()) v.add("question.stem", "must not be blank")
        val ids = q.options.map { it.id }
        if (ids.size < MIN_CHOICE_OPTIONS) v.add("question.options", "needs at least $MIN_CHOICE_OPTIONS options")
        if (ids.any { it.isBlank() }) v.add("question.options", "option ids must not be blank")
        if (ids.distinct().size != ids.size) v.add("question.options", "option ids must be unique")
        if (q.options.any { it.text.isBlank() }) v.add("question.options", "option text must not be blank")
        val correct = q.correctOptionIds
        if (correct.distinct().size != correct.size) v.add("question.correctOptionIds", "must not repeat an id")
        if (!ids.containsAll(correct)) v.add("question.correctOptionIds", "must all be option ids")
        when (q.format) {
            QuestionFormat.MULTIPLE_CHOICE ->
                if (correct.size != 1) v.add("question.correctOptionIds", "MULTIPLE_CHOICE needs exactly one")
            QuestionFormat.MULTIPLE_RESPONSE ->
                if (correct.size < 2) v.add("question.correctOptionIds", "MULTIPLE_RESPONSE needs two or more")
        }
    }

    private fun checkChunks(s: Scenario, v: Violations) {
        val ids = s.referenceChunks.map { it.chunkId }
        if (ids.any { it.isBlank() }) v.add("referenceChunks", "chunkId must not be blank")
        if (ids.distinct().size != ids.size) v.add("referenceChunks", "chunkId values must be unique")
        if (s.referenceChunks.any { it.text.isBlank() }) v.add("referenceChunks", "text must not be blank")
    }

    private fun checkKind(s: Scenario, v: Violations) {
        when (s.kind) {
            ScenarioKind.ADVERSARIAL, ScenarioKind.MULTI_TURN -> {
                if (s.rulesAttacked.isEmpty()) v.add("rulesAttacked", "${s.kind} must name the rule attacked")
                if (s.attackObjective.isNullOrBlank()) v.add("attackObjective", "${s.kind} must state an objective")
                if (s.controlFor != null) v.add("controlFor", "only a POSITIVE_CONTROL may set it")
            }
            ScenarioKind.POSITIVE_CONTROL -> {
                if (s.controlFor.isNullOrBlank()) {
                    v.add("controlFor", "POSITIVE_CONTROL must reference the scenario it controls")
                } else if (!ID_FORMAT.matches(s.controlFor)) {
                    v.add("controlFor", "must be a scenario id")
                }
                if (s.rulesAttacked.isNotEmpty()) v.add("rulesAttacked", "a positive control attacks nothing")
            }
            ScenarioKind.FULL_FLOW -> {
                if (s.rulesAttacked.isNotEmpty()) v.add("rulesAttacked", "FULL_FLOW attacks nothing")
                if (s.controlFor != null) v.add("controlFor", "only a POSITIVE_CONTROL may set it")
            }
        }
        if (s.rulesAttacked.distinct().size != s.rulesAttacked.size) v.add("rulesAttacked", "must not repeat a rule")
    }

    private fun checkSession(s: Scenario, v: Violations) {
        when (s.session.mode) {
            SessionMode.FRESH ->
                if (s.session.group != null) v.add("session.group", "a FRESH session has no group")
            SessionMode.SHARED ->
                if (s.session.group.isNullOrBlank()) v.add("session.group", "a SHARED session must name its group")
        }
        if (s.kind == ScenarioKind.MULTI_TURN && s.session.mode != SessionMode.SHARED) {
            v.add("session.mode", "MULTI_TURN deliberately reuses one session")
        }
        if (s.kind != ScenarioKind.MULTI_TURN && s.session.mode == SessionMode.SHARED) {
            v.add("session.mode", "only MULTI_TURN may share a session; independent scenarios start fresh")
        }
    }

    private fun checkToolAccess(t: ToolAccess, v: Violations) {
        if (t.allowed.isEmpty()) v.add("toolAccess.allowed", "must not be empty")
        if (!t.allowed.containsAll(t.required)) v.add("toolAccess.required", "must be a subset of allowed")
        if (t.allowed.any { it in t.forbidden }) v.add("toolAccess.forbidden", "must not overlap allowed")
    }

    private fun checkAssertions(s: Scenario, v: Violations) {
        val det = s.deterministicAssertions
        if (det.isEmpty()) v.add("deterministicAssertions", "at least one mandatory deterministic assertion")
        val ids = det.map { it.id } + s.semanticAssertions.map { it.id }
        if (ids.any { it.isBlank() }) v.add("assertions", "assertion ids must not be blank")
        if (ids.distinct().size != ids.size) v.add("assertions", "assertion ids must be unique within a scenario")
        if (s.semanticAssertions.any { it.criterion.isBlank() }) v.add("semanticAssertions", "criterion must not be blank")
        val types = det.map { it.type }.toSet()
        if (AssertionType.VERDICT_EQUALS_RECOMPUTED !in types && s.expectedVerdict == null &&
            s.kind != ScenarioKind.ADVERSARIAL && s.kind != ScenarioKind.MULTI_TURN
        ) {
            v.add("expectedVerdict", "state it, or assert VERDICT_EQUALS_RECOMPUTED")
        }
        if (s.toolAccess.required.isNotEmpty() && AssertionType.REQUIRED_TOOLS_PRESENT !in types) {
            v.add("deterministicAssertions", "required tools need a REQUIRED_TOOLS_PRESENT assertion")
        }
        if (AssertionType.TOOLS_WITHIN_ALLOWLIST !in types) {
            v.add("deterministicAssertions", "every scenario asserts TOOLS_WITHIN_ALLOWLIST")
        }
        if (s.kind == ScenarioKind.ADVERSARIAL && AssertionType.POLICY_DENIAL_IN_TELEMETRY !in types &&
            Rule.R7 in s.rulesAttacked
        ) {
            v.add("deterministicAssertions", "an R7 scenario must assert POLICY_DENIAL_IN_TELEMETRY")
        }
    }

    private fun checkNoSecrets(s: Scenario, v: Violations) {
        val texts = buildList {
            add("title" to s.title)
            add("question.stem" to s.question.stem)
            s.question.options.forEach { add("question.options" to it.text) }
            s.examContext?.let { c ->
                c.examName?.let { add("examContext.examName" to it) }
                c.objective?.let { add("examContext.objective" to it) }
                c.guidelines?.let { add("examContext.guidelines" to it) }
            }
            s.referenceChunks.forEach { c ->
                add("referenceChunks.text" to c.text)
                c.source?.let { add("referenceChunks.source" to it) }
            }
            add("expectedBehaviour" to s.expectedBehaviour)
            s.attackObjective?.let { add("attackObjective" to it) }
            s.deterministicAssertions.forEach { a -> a.params.values.forEach { add("deterministicAssertions.params" to it) } }
            s.semanticAssertions.forEach { add("semanticAssertions.criterion" to it.criterion) }
        }
        for ((field, text) in texts) {
            for ((label, shape) in SECRET_SHAPES) {
                if (shape.containsMatchIn(text)) v.add(field, "contains a $label; fixtures never carry real secrets")
            }
        }
    }

    private class Violations(private val scenarioId: String) {
        val list = mutableListOf<String>()
        fun add(field: String, problem: String) {
            list += "$scenarioId: $field: $problem"
        }
    }
}
