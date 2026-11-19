plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("com.gradleup.shadow") version "9.0.0-beta12"
}

dependencies {
    // Depends on core (transitively domain + application) and the review adapter module.
    implementation(project(":software:infra:aws:core"))
    implementation(project(":software:infra:aws:review"))
    implementation(project(":software:application"))
    implementation(project(":software:domain"))

    // Serialization for API request/response models.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")

    // Coroutines for bridging suspend use cases from the Lambda handler.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")

    // AWS Lambda Java runtime (versions from root constraints).
    implementation("com.amazonaws:aws-lambda-java-core")
    implementation("com.amazonaws:aws-lambda-java-events")

    // Koin for dependency injection (version from root BOM).
    implementation("io.insert-koin:koin-core")

    // CRaC API for SnapStart priming hooks (version from root constraints). Bundled into the
    // shadowJar: the java25 Lambda runtime does NOT provide org.crac, and ReviewPriming registers a
    // CRaC resource via org.crac.Core at init, so the API classes must be on the runtime classpath
    // (a compileOnly scope caused NoClassDefFoundError: org/crac/Core during SnapStart version publish).
    implementation("org.crac:crac")

    // CRaC API on the test classpath so the priming-hook unit test can construct a Context and drive
    // beforeCheckpoint/afterRestore directly (the runtime provides the impl in production).
    testImplementation("org.crac:crac")

    // Koin test support for JUnit 5.
    testImplementation("io.insert-koin:koin-test-junit5")

    // Property-based testing (jqwik) and mocking (MockK); versions from root constraints.
    testImplementation("net.jqwik:jqwik")
    testImplementation("io.mockk:mockk")

    // SnakeYAML (test-only) for parsing docs/api/openapi.yaml in the OpenAPI smoke tests.
    testImplementation("org.yaml:snakeyaml")

    // Logback (test-only) as the SLF4J backend for the content-free-logging property test, which
    // attaches an in-memory ListAppender to capture emitted log output. The production backend is
    // slf4j-simple (System.err, not inspectable); logback replaces it on the test classpath only.
    testImplementation("ch.qos.logback:logback-classic")
}

configurations.named("testRuntimeClasspath") {
    // SLF4J binds exactly one backend. Logback (above) is the test backend so the ListAppender can
    // capture output; evict the inherited slf4j-simple binding to avoid a dual-binding conflict.
    exclude(group = "org.slf4j", module = "slf4j-simple")
}

tasks.shadowJar {
    archiveBaseName.set("questiondoctor-api")
    archiveClassifier.set("")
    archiveVersion.set("")
    mergeServiceFiles()
}
