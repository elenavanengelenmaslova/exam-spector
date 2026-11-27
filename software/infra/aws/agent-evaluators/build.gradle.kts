plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("com.gradleup.shadow") version "9.0.0-beta12"
}

// Distinct group: avoids a project-name collision in dependency substitution (see agent-tools).
group = "nl.vintik.examspector.infra.aws.agentevaluators"

// Code-based evaluators for AgentCore Evaluations (Feature 3, task 4). Each evaluator is deterministic
// Kotlin that runs as a Lambda inside the AWS evaluation service. Only the `lambda` package touches AWS
// types; span parsing, the evaluator interface and the evaluators themselves are pure (architecture test).
dependencies {
    // ToolName: the single source of truth for the four allowed tools.
    implementation(project(":software:agent:application"))
    implementation(project(":software:agent:domain"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
    // AWS Lambda Java runtime (version from root constraints). Used only by the `lambda` package.
    implementation("com.amazonaws:aws-lambda-java-core")
    // CRaC API for SnapStart priming; bundled into the shadowJar (the java25 runtime does not provide it).
    implementation("org.crac:crac")
    testImplementation("org.crac:crac")
    // SecretShapes, to pin the response-shape patterns equal to the eval layer's (this module cannot depend on it at runtime).
    testImplementation(project(":software:eval"))
    testImplementation("net.jqwik:jqwik")
    testImplementation("io.mockk:mockk")
}

tasks.shadowJar {
    archiveBaseName.set("examspector-agent-evaluators")
    archiveClassifier.set("")
    archiveVersion.set("")
    mergeServiceFiles()
}
