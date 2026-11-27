plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}
// Distinct group: this project is also named "domain", and an identical group:name coordinate as
// :software:domain makes Gradle substitute the dependency with the project itself (circular tasks).
group = "nl.vintik.examspector.agent"

dependencies {
    // Agent domain depends only on the inherited domain, Kotlin stdlib and serialization (Req 4.5).
    // `api` because the repair model exposes inherited types (QuestionFormat, ReviewReport) publicly.
    api(project(":software:domain"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
    // jqwik property-based testing (version pinned in the root constraints block).
    testImplementation("net.jqwik:jqwik")
}
