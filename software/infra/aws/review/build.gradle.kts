plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

dependencies {
    // Depends on core (which transitively provides domain and application).
    implementation(project(":software:infra:aws:core"))
    implementation(project(":software:application"))
    implementation(project(":software:domain"))

    // Koin for dependency injection (version from root BOM).
    implementation("io.insert-koin:koin-core")

    // Serialization for prompt payloads and structured AI output.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")

    // AWS SDK for Kotlin — Bedrock Runtime (the only cloud dependency in Stage 1).
    // Version pinned in the root `constraints {}` block (aws.sdk.kotlin:bedrockruntime).
    implementation("aws.sdk.kotlin:bedrockruntime")

    // Property-based testing (jqwik) and mocking (MockK); versions from root constraints.
    // The Bedrock client is faked and MockK stands in for the AiReviewPort — Bedrock is
    // never called from unit/property tests (Req 9.6).
    testImplementation("net.jqwik:jqwik")
    testImplementation("io.mockk:mockk")
}
