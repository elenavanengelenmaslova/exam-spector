plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("com.gradleup.shadow") version "9.0.0-beta12"
}
// Distinct group: avoids a project-name collision with other modules in dependency substitution
// (see the same note in software/infra/aws/agent-tools/build.gradle.kts).
group = "nl.vintik.examspector.infra.aws.agentorchestrator"

dependencies {
    // Inherited domain and the inherited request DTOs/validator/mapper (question part of an inspection request).
    implementation(project(":software:domain"))
    implementation(project(":software:infra:aws:api"))
    // Agent domain and ports (InspectionId, RepairStorePort, ReferenceChunkPort, ...).
    implementation(project(":software:agent:domain"))
    implementation(project(":software:agent:application"))
    // Inspection_Store adapter; this module and the Tool_Lambdas are its only consumers.
    implementation(project(":software:infra:aws:agent-store"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
    // Lambda client for the asynchronous (InvocationType=Event) runner invocation.
    implementation("aws.sdk.kotlin:lambda")
    // InvokeHarness (streamed) for the runner's AgentPort adapter.
    implementation("aws.sdk.kotlin:bedrockagentcore")
    // ApplyGuardrail for the runner's input/output screening (BedrockGuardrailScreening).
    implementation("aws.sdk.kotlin:bedrockruntime")
    // Inherited KillSwitchGate (AI_REVIEW_ENABLED), checked before any harness call.
    implementation(project(":software:infra:aws:core"))
    // AWS Lambda Java runtime (versions from root constraints).
    implementation("com.amazonaws:aws-lambda-java-core")
    implementation("com.amazonaws:aws-lambda-java-events")
    // CRaC API for SnapStart priming (task 9.5); bundled because the java25 runtime does not provide it.
    implementation("org.crac:crac")
    testImplementation("org.crac:crac")
    testImplementation("net.jqwik:jqwik")
    testImplementation("io.mockk:mockk")
    // Test scope only (F-003 wire-contract test): real tool outputs go through the reducer. Main code must not depend on it.
    testImplementation(project(":software:infra:aws:agent-tools"))
    // SnakeYAML (test-only) to parse deployment/aws/sam/template.yaml in the priming wiring test.
    testImplementation("org.yaml:snakeyaml")
    // Logback (test-only) so the content-free-logging test can capture log output with a ListAppender.
    testImplementation("ch.qos.logback:logback-classic")
}

configurations.named("testRuntimeClasspath") {
    // SLF4J binds exactly one backend; evict slf4j-simple in favour of Logback on the test classpath.
    exclude(group = "org.slf4j", module = "slf4j-simple")
}

tasks.shadowJar {
    archiveBaseName.set("examspector-agent-orchestrator")
    archiveClassifier.set("")
    archiveVersion.set("")
    mergeServiceFiles()
}
