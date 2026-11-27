plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

// Distinct group: avoids a project-name collision in dependency substitution (see agent-tools).
group = "nl.vintik.examspector.infra.aws.evalaws"

// AgentCore Evaluations adapters for the eval layer (Feature 3, task 6), the read-only store snapshot
// adapter (task 13.2), and the deployed-stack adapters of task 14.1: the SigV4 inspection API client and the
// CloudWatch Logs span collector. The only place that touches the AWS SDK for evaluation. Test-time
// only: never packaged into a Lambda and never on the production request path. Real calls happen only from
// @RemoteEval tests behind the env gates.
dependencies {
    implementation(project(":software:eval"))
    // QuestionFormat, part of the fixture Scenario the request mapper translates.
    implementation(project(":software:domain"))
    // Key constants and InspectionId of the production store, so the evaluator reads exactly the keys the
    // store writes. Evaluator-side only: no agent role or Lambda depends on eval-aws.
    implementation(project(":software:infra:aws:agent-store"))
    implementation(project(":software:agent:application"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")
    // Evaluate (data plane); version from the root constraint, same release train as the other AWS clients.
    implementation("aws.sdk.kotlin:bedrockagentcore")
    // Read-only snapshot of the inspection store (Query + GetItem only).
    implementation("aws.sdk.kotlin:dynamodb")
    // Logs Insights read of the aws/spans log group (StartQuery + GetQueryResults only).
    implementation("aws.sdk.kotlin:cloudwatchlogs")
    // SigV4 signer (DefaultAwsSigner) for the API Gateway AWS_IAM calls; version from the root constraint.
    implementation("aws.smithy.kotlin:aws-signing-default")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test")
    // Logback (test-only) so the content-free-logging test can capture log output with a ListAppender.
    testImplementation("ch.qos.logback:logback-classic")
    // Parses docs/api/openapi.yaml so the request mapper is checked against the published InspectionRequest schema.
    testImplementation("org.yaml:snakeyaml")
}

configurations.named("testRuntimeClasspath") {
    // SLF4J binds exactly one backend; evict slf4j-simple in favour of Logback on the test classpath.
    exclude(group = "org.slf4j", module = "slf4j-simple")
}
