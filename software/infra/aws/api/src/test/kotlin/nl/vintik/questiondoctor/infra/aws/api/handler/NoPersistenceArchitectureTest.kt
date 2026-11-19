package nl.vintik.questiondoctor.infra.aws.api.handler

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Architecture / no-persistence example test for the `infra:aws:api` module (design task 12.2).
 *
 * Feature: submit-question-for-review, Requirement 11.1 — the Review_API returns the Review_Report
 * within the same request/response cycle and never writes Payload_Content to any durable store, cache,
 * or external destination. Stage 1 is stateless by design.
 *
 * Two independent, complementary checks pin that down structurally, with no Bedrock call:
 *
 * 1. **No datastore dependency.** The module's `build.gradle.kts` declares no dependency on a datastore
 *    SDK or client (DynamoDB, S3, RDS/JDBC, Neptune, DocumentDB, ElastiCache/Redis, Keyspaces/Cassandra,
 *    Timestream). A module that cannot resolve a persistence client cannot persist. Parsing the declared
 *    dependencies is chosen over a runtime-classpath scan because it is deterministic, self-contained
 *    (no resolved classpath needed), and documents intent at the exact place a reviewer would add a
 *    forbidden dependency — so the test fails the moment one is *declared*, before it is ever used.
 *
 * 2. **No mutable cross-request state on the handler.** A Lambda handler instance is reused across
 *    invocations, so a mutable (`var`) instance field could accumulate one caller's payload and leak it
 *    into the next request. Reflection asserts every declared instance field of [ReviewHandler] is
 *    `final` (Kotlin `val`). The use case and `Json`/serializer scaffolding it holds are immutable
 *    singletons resolved once in the constructor — that is fine; what must never exist is a non-final
 *    field that request handling can reassign or mutate to hold caller data between requests.
 *
 * Validates: Requirements 11.1
 */
class NoPersistenceArchitectureTest {

    @Test
    fun `the api module declares no datastore dependency`() {
        val buildScript = moduleBuildScript()
        val declaredDependencies = buildScript
            .readLines()
            .map { it.substringBefore("//").trim() } // drop line comments so a mention in a comment is ignored
            .filter { it.startsWith("implementation(") || it.startsWith("api(") || it.startsWith("compileOnly(") }

        val offenders = declaredDependencies.filter { line ->
            DATASTORE_DEPENDENCY_MARKERS.any { marker -> line.contains(marker, ignoreCase = true) }
        }

        assertTrue(
            offenders.isEmpty(),
            "infra:aws:api must declare no datastore dependency (Stage 1 is stateless, R11.1), " +
                "but found: $offenders",
        )
    }

    @Test
    fun `the review handler holds no mutable cross-request instance field`() {
        val mutableFields = ReviewHandler::class.java.declaredFields
            .filterNot { Modifier.isStatic(it.modifiers) } // companion/const fields are not per-instance state
            .filterNot { it.isSynthetic } // compiler-generated fields are not author-declared state
            .filterNot { Modifier.isFinal(it.modifiers) } // `val` compiles to a final field

        assertTrue(
            mutableFields.isEmpty(),
            "ReviewHandler must hold no mutable (var) instance field that could accumulate request " +
                "data across invocations (R11.1), but found: ${mutableFields.map { it.name }}",
        )
    }

    private fun moduleBuildScript(): File {
        // Resolve the module build script robustly against the Gradle working directory (module dir or
        // repo root).
        val candidates = listOf(
            File("build.gradle.kts"),
            File("software/infra/aws/api/build.gradle.kts"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("could not locate the infra:aws:api build.gradle.kts from ${File(".").absolutePath}")
    }

    private companion object {
        /**
         * Substrings identifying a datastore SDK/client dependency coordinate. Deliberately broad: any
         * of these appearing in a declared dependency means the stateless module has grown a way to
         * persist caller data.
         */
        val DATASTORE_DEPENDENCY_MARKERS = listOf(
            "dynamodb",
            ":s3:",
            "awssdk:s3",
            "aws-sdk-java:s3",
            "rds",
            "jdbc",
            "neptune",
            "docdb",
            "documentdb",
            "elasticache",
            "redis",
            "lettuce",
            "jedis",
            "keyspaces",
            "cassandra",
            "timestream",
            "r2dbc",
            "hibernate",
            "exposed", // Kotlin SQL framework
        )
    }
}
