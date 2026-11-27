plugins {
    kotlin("jvm") version "2.3.20" apply false
    kotlin("plugin.serialization") version "2.3.20" apply false
    id("org.jetbrains.kotlinx.kover") version "0.9.8"
}

allprojects {
    group = "nl.vintik.examspector"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

// Root-level Kover aggregation: 80% aggregate coverage enforced, 90% aspirational
// (see .kiro/steering — testing is a per-stage concern; the gate is wired here from the start).
dependencies {
    kover(project(":software:domain"))
    kover(project(":software:application"))
    kover(project(":software:agent:domain"))
    kover(project(":software:agent:application"))
    kover(project(":software:infra:aws:core"))
    kover(project(":software:infra:aws:api"))
    kover(project(":software:infra:aws:review"))
    kover(project(":software:infra:aws:agent-tools"))
    kover(project(":software:infra:aws:agent-store"))
    kover(project(":software:infra:aws:agent-orchestrator"))
    kover(project(":software:infra:aws:agent-evaluators"))
    kover(project(":software:eval"))
    kover(project(":software:infra:aws:eval-bedrock"))
}

kover {
    reports {
        total {
            filters {
                excludes {
                    classes(
                        // Entry points
                        "*ApplicationKt",
                        // DI wiring — thin Koin modules, covered via integration tests
                        "nl.vintik.examspector.infra.aws.core.KoinModulesKt*",
                        "nl.vintik.examspector.infra.aws.api.ApiKoinModulesKt*",
                    )
                    // kotlinx.serialization generates constructor/companion bytecode we do not test
                    annotatedBy("kotlinx.serialization.Serializable")
                }
            }
            xml { onCheck = true }
            html { onCheck = true }
            log {
                onCheck = true
                format = "Project Coverage: <value>%"
            }
        }
        verify {
            rule {
                // Enforced minimum. 90% is aspirational (see steering testing standards).
                minBound(80)
            }
        }
    }
}

// testLocal: every local, deterministic, zero-cost test (unit, path, property, configuration-contract,
// architecture, wiring) across all modules. It runs each module's `test` task, which excludes the
// `remote-eval` tag, so it makes no Bedrock/AgentCore/AWS call.
tasks.register("testLocal") {
    group = "verification"
    description = "Runs all local deterministic zero-cost tests in every module (no model or AWS calls)."
    dependsOn(subprojects.map { "${it.path}:test" })
    dependsOn("verifyRemoteEvalExcluded")
}

// Guard: every module's normal `test` task must exclude the `remote-eval` tag. Fails the build if the
// exclusion is ever dropped, before any remote test could run. Complements the runtime canary in
// software:eval (RemoteEvalCanary).
tasks.register("verifyRemoteEvalExcluded") {
    group = "verification"
    description = "Fails if any module's `test` task does not exclude the remote-eval JUnit tag."
    doLast {
        val offenders = subprojects.filter { it.tasks.findByName("test") != null }.filterNot { sub ->
            val options = (sub.tasks.getByName("test") as Test).options as org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions
            "remote-eval" in options.excludeTags
        }.map { it.path }
        check(offenders.isEmpty()) { "These modules' test task does not exclude remote-eval: $offenders" }
    }
}


subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "org.jetbrains.kotlinx.kover")

    configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(25))
        }
    }

    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
        compilerOptions {
            freeCompilerArgs.add("-Xjsr305=strict")
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25)
        }
    }

    tasks.withType<Test> {
        useJUnitPlatform {
            // Remote evals (real Bedrock/AgentCore, real cost) are tagged and never run in the
            // normal build. They get dedicated tasks in Feature 3.
            excludeTags("remote-eval")
        }
    }

    dependencies {
        // Koin BOM for consistent Koin versions across modules
        "implementation"(platform("io.insert-koin:koin-bom:4.2.1"))

        // Kotlin standard library
        "implementation"("org.jetbrains.kotlin:kotlin-stdlib")

        // Logging
        "implementation"("io.github.oshai:kotlin-logging-jvm:8.0.02")
        "implementation"("org.slf4j:slf4j-simple:2.0.17")

        constraints {
            "implementation"("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
            "implementation"("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            "implementation"("io.insert-koin:koin-core:4.2.1")
            "implementation"("io.insert-koin:koin-test:4.2.1")
            "implementation"("io.insert-koin:koin-test-junit5:4.2.1")
            "implementation"("com.amazonaws:aws-lambda-java-core:1.4.0")
            "implementation"("com.amazonaws:aws-lambda-java-events:3.16.1")

            // AWS SDK for Kotlin (NOT the Java SDK). Bedrock Runtime hosts the Converse API the
            // review adapter calls; all AWS SDK usage is confined to software:infra:aws:*.
            val awsSdkKotlinVersion = "1.9.38"
            "implementation"("aws.sdk.kotlin:bedrockruntime:$awsSdkKotlinVersion") {
                because("Current stable AWS SDK for Kotlin release; Converse API for the Bedrock review adapter")
            }

            // CRaC API for SnapStart priming hooks. Bundled at runtime — the java25 Lambda runtime
            // does NOT provide org.crac, and ReviewPriming registers a CRaC resource via
            // org.crac.Core at init, so the API must be on the runtimeClasspath and in the shadowJar
            // (a compileOnly scope caused NoClassDefFoundError: org/crac/Core at SnapStart publish).
            "implementation"("aws.sdk.kotlin:dynamodb:$awsSdkKotlinVersion") {
                because("Inspection_Store adapter (software:infra:aws:agent-store); same SDK release train as bedrockruntime")
            }
            "implementation"("aws.sdk.kotlin:lambda:$awsSdkKotlinVersion") {
                because("Async runner invocation (InvocationType=Event) from software:infra:aws:agent-orchestrator; same SDK release train as bedrockruntime")
            }
            "implementation"("aws.sdk.kotlin:bedrockagentcore:$awsSdkKotlinVersion") {
                because("InvokeHarness for the inspection runner (software:infra:aws:agent-orchestrator); same SDK release train as bedrockruntime")
            }
            "implementation"("aws.sdk.kotlin:cloudwatchlogs:$awsSdkKotlinVersion") {
                because("Read-only Logs Insights query of the aws/spans log group for the eval span collector (software:infra:aws:eval-aws); same SDK release train as bedrockruntime")
            }
            "implementation"("aws.smithy.kotlin:aws-signing-default:1.7.15") {
                because("SigV4 signer for the eval inspection API client (software:infra:aws:eval-aws); the version the SDK ${awsSdkKotlinVersion} clients already resolve, so no second signer enters the graph")
            }
            "implementation"("org.crac:crac:1.5.0")
            "testImplementation"("org.crac:crac:1.5.0")

            // Test dependency versions pinned here; modules reference them without a version.
            "testImplementation"("io.mockk:mockk:1.14.9")

            // jqwik property-based testing (JUnit 5 platform engine). The aggregate `jqwik`
            // artifact pulls in jqwik-engine, which registers on the JUnit Platform so
            // `useJUnitPlatform()` discovers `@Property` tests with no extra engine config.
            val jqwikVersion = "1.9.2"
            "testImplementation"("net.jqwik:jqwik:$jqwikVersion")

            // SnakeYAML — test-only. Parses the OpenAPI document (docs/api/openapi.yaml) into a
            // plain map so the OpenAPI lint/content smoke tests can make structural assertions
            // without a heavy OpenAPI-validation toolchain. Never on the production request path.
            "testImplementation"("org.yaml:snakeyaml:2.5")

            // Logback — test-only logging backend used by the content-free-logging property test to
            // attach an in-memory ListAppender and capture emitted log output (the production backend
            // is slf4j-simple, which writes to System.err and cannot be inspected). The 1.5.x line is
            // the SLF4J 2.x-compatible series matching slf4j-api 2.0.17. Never on the request path.
            "testImplementation"("ch.qos.logback:logback-classic:1.5.18")
        }

        // Testing dependencies shared across all modules
        "testImplementation"("org.junit.jupiter:junit-jupiter:6.0.3")
        "testImplementation"("io.mockk:mockk")
        "testImplementation"(kotlin("test"))
        "testImplementation"("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    }
}
