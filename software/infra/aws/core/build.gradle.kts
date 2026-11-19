plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

dependencies {
    // Depends on domain and application (inward dependency direction).
    api(project(":software:domain"))
    api(project(":software:application"))

    // Koin for dependency injection (version from root BOM).
    implementation("io.insert-koin:koin-core")

    // Koin static configuration verification for the Koin module test.
    testImplementation("io.insert-koin:koin-test")
    testImplementation("io.insert-koin:koin-test-junit5")

    // Property-based testing (jqwik) and mocking (MockK); versions from root constraints.
    testImplementation("net.jqwik:jqwik")
    testImplementation("io.mockk:mockk")

    // Serialization for shared config / JSON.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
}

// ReviewTuningTest drives Environment's real env-var parsing by temporarily mutating the JVM's
// process-environment map via reflection (no portable System.getenv setter exists, and the module
// system otherwise blocks reflective access to java.lang on JVM 25). Opening java.lang to the test
// runtime is scoped to this test task only; production code and other modules are unaffected.
tasks.withType<Test> {
    jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
}
