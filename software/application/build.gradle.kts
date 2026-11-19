plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

dependencies {
    // Application depends on domain (inward dependency direction).
    api(project(":software:domain"))

    // Serialization for application-layer DTOs.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")

    // Coroutines — ports that call Bedrock are suspend functions.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")

    // jqwik property-based testing (version pinned in the root constraints block). Registers on the
    // JUnit Platform so the shared `useJUnitPlatform()` discovers `@Property` tests; no Bedrock here.
    testImplementation("net.jqwik:jqwik")
}
