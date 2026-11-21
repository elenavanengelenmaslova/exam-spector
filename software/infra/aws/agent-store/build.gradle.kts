plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}
// Distinct group: avoids a project-name collision with other modules in dependency substitution.
group = "nl.vintik.examspector.infra.aws.agentstore"

dependencies {
    // Ports (ReferenceChunkPort, ...) and, transitively via api, the agent and inherited domain types.
    implementation(project(":software:agent:application"))
    implementation(project(":software:agent:domain"))
    implementation(project(":software:domain"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
    // The Inspection_Store client. Only Agent_Modules (agent-store and its consumers) may declare it;
    // the inherited api module must stay datastore-free (Req 6.7).
    api("aws.sdk.kotlin:dynamodb")

    testImplementation("io.mockk:mockk")
    testImplementation("net.jqwik:jqwik")
}
