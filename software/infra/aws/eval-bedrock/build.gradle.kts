plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}
// Distinct group: avoids a project-name collision in dependency substitution (see eval-aws, agent-tools).
group = "nl.vintik.examspector.infra.aws.evalbedrock"
// Bedrock Converse adapters for the remote evals (Feature 3, task 12.3): ReviewModelPortFactory,
// RevalidationModelPortFactory (software/eval prompt evals) and JudgePortFactory (judge calibration),
// discovered through META-INF/services. The only place that calls the Bedrock Runtime for evaluation.
// Test-time only: wired into software:eval as testRuntimeOnly, never packaged into a Lambda, never on
// the production request path. Real calls happen only from @RemoteEval tests behind the env gates.
dependencies {
    implementation(project(":software:eval"))
    implementation(project(":software:agent:domain"))
    implementation(project(":software:application"))
    implementation(project(":software:domain"))
    // Production prompt rendering (PromptBuilderService) and the production schema check (ReviewOutputChecker).
    implementation(project(":software:infra:aws:review"))
    // ReviewTuning: the same server-owned inference settings and size caps production uses.
    implementation(project(":software:infra:aws:core"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")
    // Converse API; version from the root constraint (same release train as the other AWS clients).
    implementation("aws.sdk.kotlin:bedrockruntime")
    // Logback (test-only) so the content-free-logging test can capture log output with a ListAppender.
    testImplementation("ch.qos.logback:logback-classic")
}
configurations.named("testRuntimeClasspath") {
    // SLF4J binds exactly one backend; evict slf4j-simple in favour of Logback on the test classpath.
    exclude(group = "org.slf4j", module = "slf4j-simple")
}
