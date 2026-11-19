plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

dependencies {
    // Domain module: pure Kotlin + serialization only, zero infrastructure dependencies.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")

    // jqwik property-based testing (version pinned in the root constraints block). Registers on the
    // JUnit Platform so the shared `useJUnitPlatform()` discovers `@Property` tests; no Bedrock here.
    testImplementation("net.jqwik:jqwik")
}
