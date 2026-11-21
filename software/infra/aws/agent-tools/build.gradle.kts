plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("com.gradleup.shadow") version "9.0.0-beta12"
}

// Distinct group: avoids a project-name collision with other modules in dependency substitution
// (see the same note in software/agent/application/build.gradle.kts).
group = "nl.vintik.examspector.infra.aws.agenttools"

dependencies {
    // Inherited domain (QuestionStructure) and the agent decision core (ToolName, FailureReason).
    implementation(project(":software:domain"))
    implementation(project(":software:agent:application"))
    implementation(project(":software:agent:domain"))
    // Inherited review: the use case, and the core/review Koin wiring that binds AiReviewPort to Bedrock.
    implementation(project(":software:application"))
    implementation(project(":software:infra:aws:core"))
    implementation(project(":software:infra:aws:review"))
    // Inspection_Store adapter: the Tool_Lambdas that read the store are the only consumers besides the orchestrator.
    implementation(project(":software:infra:aws:agent-store"))
    implementation("io.insert-koin:koin-core")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")

    // AWS Lambda Java runtime (version from root constraints).
    implementation("com.amazonaws:aws-lambda-java-core")

    // CRaC API for SnapStart priming; bundled into the shadowJar (the java25 runtime does not provide it).
    implementation("org.crac:crac")
    testImplementation("org.crac:crac")

    testImplementation("net.jqwik:jqwik")
    testImplementation("io.mockk:mockk")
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
    archiveBaseName.set("examspector-agent-tools")
    archiveClassifier.set("")
    archiveVersion.set("")
    mergeServiceFiles()
}

// Regenerates deployment/aws/sam/tool-schemas/<tool>.json from the Kotlin input types' serial descriptors
// (Req 7.7, 7.8). The generated files are committed; a contract test fails when they drift.
tasks.register<JavaExec>("generateToolSchemas") {
    group = "build"
    description = "Writes the Gateway tool definitions to deployment/aws/sam/tool-schemas"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("nl.vintik.examspector.infra.aws.agenttools.schema.ToolSchemaGeneratorKt")
    args(rootProject.layout.projectDirectory.dir("deployment/aws/sam/tool-schemas").asFile.absolutePath)
}
