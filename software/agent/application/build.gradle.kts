plugins {
    kotlin("jvm")
}
// Distinct group: this project is also named "application", and an identical group:name coordinate as
// :software:application makes Gradle substitute the dependency with the project itself (circular tasks).
group = "nl.vintik.examspector.agent"

dependencies {
    // Deterministic decision core: pure Kotlin. No AWS SDK, model client or agent framework.
    api(project(":software:agent:domain"))
    api(project(":software:application"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")
    testImplementation("net.jqwik:jqwik")
    // Test only: decodes the real stored report used by the F-028 replay test.
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
}
