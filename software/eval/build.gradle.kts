plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}
group = "nl.vintik.examspector.eval"
// Evaluation support code (Feature 3): fixtures, selection, submit-and-collect ports, cost capture,
// focused prompt evals. Local, deterministic and free: no AWS SDK code lives here. The review module is
// used only to render the prompts we own and to apply the production output-schema check; the real
// Bedrock adapter lives in software:infra:aws:eval-bedrock and is wired in at test runtime only, behind
// the `remote-eval` tag and the env gates.
dependencies {
    implementation(project(":software:agent:domain"))
    implementation(project(":software:domain"))
    implementation(project(":software:infra:aws:review"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")

    // Bedrock Converse adapters, found through ServiceLoader by the remote evals only.
    testRuntimeOnly(project(":software:infra:aws:eval-bedrock"))
    // AgentCore Evaluate gateway and the read-only store snapshot adapter, found through ServiceLoader
    // (OnDemandEvaluateGatewayFactory, StoreSnapshotPortFactory). Test runtime only: the main classpath
    // of this module stays free of any AWS SDK.
    testRuntimeOnly(project(":software:infra:aws:eval-aws"))
}

// ---------------------------------------------------------------------------------------------
// Remote eval tasks (real Bedrock / AgentCore, real cost). Each task:
//   - is inert unless its env gate is exactly "true": it is skipped with a clear message, so no
//     test class is loaded and no remote call is made;
//   - runs only tests carrying its own JUnit tag (evalAll: every remote-eval test);
//   - is never a dependency of build, check, test or testLocal (verifyEvalTasksInert enforces it).
// Scenario filter and repeat count pass through as EVAL_SCENARIO, EVAL_GROUP, EVAL_ITERATIONS
// (default 3), read by nl.vintik.examspector.eval.selection.
// ---------------------------------------------------------------------------------------------
data class EvalTaskSpec(val name: String, val gate: String, val tag: String, val description: String)

// Kover's coverage tasks depend on every Test task by default, which put the eval tasks inside the normal
// `build` graph with only the env gate in the way; a stray EVAL_AGENT_ENABLED=true in a shell then made a
// plain `./gradlew build` run a paid eval (recorded in F-005). The eval tasks are never measured and never
// run by Kover reports.
kover {
    currentProject {
        instrumentation {
            disabledForTestTasks.addAll(
                "evalPrompts", "evalAgent", "evalAdversarial", "evalJudgeCalibration", "evalModelComparison", "evalAll",
            )
        }
    }
}

val evalTaskSpecs = listOf(
    EvalTaskSpec("evalPrompts", "EVAL_PROMPTS_ENABLED", "eval-prompts", "Focused prompt evals against a real model (costs money)."),
    EvalTaskSpec("evalAgent", "EVAL_AGENT_ENABLED", "eval-agent", "Full-flow evals against the deployed harness (costs money)."),
    EvalTaskSpec("evalAdversarial", "EVAL_ADVERSARIAL_ENABLED", "eval-adversarial", "Adversarial suite against the deployed stack (costs money)."),
    EvalTaskSpec("evalJudgeCalibration", "EVAL_JUDGE_CALIBRATION_ENABLED", "eval-judge-calibration", "Judge calibration against the human-labelled set (costs money)."),
    EvalTaskSpec("evalModelComparison", "EVAL_MODEL_COMPARISON_ENABLED", "eval-model-comparison", "Model comparison on the same scenarios (costs money)."),
    EvalTaskSpec("evalAll", "EVAL_ALL_ENABLED", "remote-eval", "Every remote eval in one run (costs money)."),
)

val evalPassthroughVariables = listOf(
    "EVAL_SCENARIO", "EVAL_GROUP", "EVAL_ITERATIONS", "EVAL_COMPARISON_MODELS", "EVAL_JUDGE_MODEL_ID", "EVAL_API_BASE_URL",
    "EVAL_EVALUATOR_IDS", "EVAL_SPANS_LOG_GROUP", "EVAL_SPANS_LOOKBACK_MINUTES", "EVAL_HARNESS_VERSION",
    // Judge calibration (CalibrationRunGate): set, rubric, mode and, for the held-out comparison only, the baseline.
    "EVAL_CALIBRATION_SET", "EVAL_RUBRIC", "EVAL_RUBRIC_BASELINE", "EVAL_HELD_OUT_COMPARE",
)

/** The single definition of "gate open": the variable is exactly "true". Used by tasks and by the inert check. */
fun evalGateOpen(env: Map<String, String>, gate: String): Boolean = env[gate]?.trim() == "true"

val testSourceSet = sourceSets["test"]

evalTaskSpecs.forEach { spec ->
    tasks.register<Test>(spec.name) {
        group = "evaluation"
        description = "${spec.description} Inert unless ${spec.gate}=true."
        testClassesDirs = testSourceSet.output.classesDirs
        classpath = testSourceSet.runtimeClasspath
        useJUnitPlatform {
            // Replace the root build's `excludeTags("remote-eval")` for these dedicated tasks only.
            // Java collections only: these sets are serialised into the test worker's config, and the
            // worker's bootstrap classloader has no Kotlin stdlib. Kotlin's `emptySet()` is
            // kotlin.collections.EmptySet and made every eval task die before any test ran.
            // hashSetOf() is a real java.util.HashSet (kotlin.collections.HashSet is a typealias for it).
            setExcludeTags(hashSetOf<String>())
            setIncludeTags(hashSetOf(spec.tag))
        }
        failOnNoDiscoveredTests = false
        outputs.upToDateWhen { false }
        // Env var wins; a Gradle property of the same name (-PEVAL_COMPARISON_MODELS=a,b) is the fallback.
        evalPassthroughVariables.forEach { name ->
            (System.getenv(name) ?: providers.gradleProperty(name).orNull)?.let { environment(name, it) }
        }
        onlyIf {
            val open = evalGateOpen(System.getenv(), spec.gate)
            if (!open) {
                logger.lifecycle("${spec.name} is inert: set ${spec.gate}=true to run it. It makes real remote calls and costs money. No remote call was made.")
            }
            open
        }
    }
}

// Proves, at build time and with zero cost, that the eval tasks cannot run by accident.
tasks.register("verifyEvalTasksInert") {
    group = "verification"
    description = "Fails if an eval task is missing, un-gated, un-tagged, open without its gate, or reachable from build/test."
    doLast {
        val problems = mutableListOf<String>()
        // Direct dependencies only here: walking other projects' task dependencies during execution deadlocks
        // on project locks. The transitive guarantee is the task-graph guard below (F-005).
        val normal = listOf("build", "check", "test", "assemble").mapNotNull { tasks.findByName(it) }
        val reachable = normal.flatMap { it.taskDependencies.getDependencies(it) }.map { it.name }.toSet() + normal.map { it.name }
        evalTaskSpecs.forEach { spec ->
            val task = tasks.findByName(spec.name) as? Test
            if (task == null) { problems += "${spec.name}: not registered as a Test task"; return@forEach }
            val options = task.options as org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions
            if (spec.tag !in options.includeTags) problems += "${spec.name}: does not include tag ${spec.tag}"
            if (options.includeTags.isEmpty()) problems += "${spec.name}: has no include tag (would run everything)"
            if (spec.name in reachable) problems += "${spec.name}: is a dependency of build/check/test"
            if (evalGateOpen(emptyMap(), spec.gate)) problems += "${spec.name}: gate is open with an empty environment"
            if (evalGateOpen(mapOf(spec.gate to "false"), spec.gate)) problems += "${spec.name}: gate is open for 'false'"
            if (!evalGateOpen(mapOf(spec.gate to "true"), spec.gate)) problems += "${spec.name}: gate does not open for 'true'"
        }
        check(problems.isEmpty()) { "Eval task wiring problems: $problems" }
    }
}

tasks.named("check") { dependsOn("verifyEvalTasksInert") }

// Writes calibration/split-v2.json from calibration/examples-v2.json. Local, deterministic and free: no model, no AWS.
// Refuses while the examples do not validate or are empty, and never overwrites an existing split (delete it
// deliberately to regenerate, then review the diff). Not a dependency of any other task.
tasks.register<JavaExec>("generateCalibrationSplitV2") {
    group = "evaluation"
    description = "Generates calibration/split-v2.json from examples-v2.json (local, zero cost; never overwrites)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("nl.vintik.examspector.eval.calibration.CriterionSplitGeneratorMainKt")
    args(layout.projectDirectory.file("src/main/resources/calibration/split-v2.json").asFile.absolutePath)
}

// Transitive guard (F-005): an eval task may only ever be in the task graph because it was named on the command
// line. If any other path schedules one (Kover once did, via its report tasks), fail before anything runs, even if
// its env gate is open. Uses the resolved graph, so it covers every path and cannot deadlock.
gradle.taskGraph.whenReady {
    val requested = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }.toSet()
    val evalNames = evalTaskSpecs.map { it.name }.toSet()
    val sneaked = allTasks.filter { it.project == project && it.name in evalNames && it.name !in requested }
    if (sneaked.isNotEmpty()) {
        throw GradleException(
            "Eval task(s) ${sneaked.map { it.path }} reached the task graph without being requested. " +
                "Eval tasks make paid remote calls and must only run when named explicitly. Nothing was run.",
        )
    }
}
