package nl.vintik.examspector.infra.aws.agentorchestrator.contract.scenario

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Contract_Test for Scenario_Files (task 2.3, Requirements 1.8, 9.1 to 9.9, 13.4, 13.6).
 *
 * Runs the shared fixtures in `scripts/tests/fixtures/scenarios/` (the same files `run-scenarios.sh
 * --validate-only` is tested against) and, once `scenarios/` exists, the real files. No model, no AWS.
 */
class ScenarioContractTest {

    private val fixtures = File(ShellBridge.repositoryRoot(), "scripts/tests/fixtures/scenarios")

    /** For each single-file invalid fixture: the field path its message must name. */
    private val expectedField: Map<String, String> = mapOf(
        "access-key-shaped-string" to "purpose",
        "account-id-string" to "purpose",
        "arn-string" to "purpose",
        "assertion-unknown-step" to "expect.deterministic[1].step",
        "bad-id-format" to "id",
        "bad-method" to "steps[0].method",
        "bad-pause-seconds" to "demo.pauseSeconds",
        "bad-step-path" to "steps[0].path",
        "base-url-string" to "purpose",
        "blank-purpose" to "purpose",
        "body-invalid-without-expectinvalid" to "steps[0].body",
        "declared-override-field-absent" to "steps[0].body.model",
        "deterministic-kind-in-model-list" to "expect.modelDependent[0].kind",
        "duplicate-assertion-name" to "expect.deterministic[1].name",
        "duplicate-step-id" to "steps[1].id",
        "empty-steps" to "steps",
        "expectinvalid-step-validates" to "steps[0].expectInvalid",
        "get-with-body" to "steps[1].body",
        "get-without-inspection-from" to "steps[1].inspectionFrom",
        "injection-tag-without-assertion" to "tags",
        "inspection-from-unknown-step" to "steps[1].inspectionFrom",
        "missing-expect" to "expect",
        "missing-id" to "id",
        "missing-required-parameter" to "expect.deterministic[0].expect",
        "missing-schema-version" to "schemaVersion",
        "missing-steps" to "steps",
        "missing-title" to "title",
        "model-kind-in-deterministic-list" to "expect.deterministic[1].kind",
        "override-field-without-assertion" to "steps[0].body.model",
        "post-without-body" to "steps[0].body",
        "schema-version-not-integer" to "schemaVersion",
        "too-many-steps" to "steps",
        "unknown-dimension" to "expect.modelDependent[0].dimension",
        "unknown-kind" to "expect.deterministic[1].kind",
        "unknown-tag" to "tags[0]",
        "unsupported-schema-version" to "schemaVersion",
    )

    /** For each invalid fixture folder: the field its message must name. */
    private val expectedFolderField: Map<String, String> = mapOf(
        "duplicate-id" to "id",
        "duplicate-nn" to "NN",
        "bad-file-name" to "1-no-two-digits.json",
        "more-than-six-scenarios" to "(folder)",
        "unmatched-spec-folder" to "(folder)",
    )

    @Test
    fun `given the valid fixtures when validated then every file is accepted`() {
        val files = fixtures.resolve("valid").listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        assertTrue(files.isNotEmpty(), "no valid fixtures found in $fixtures")

        val violations = files.flatMap { ScenarioValidator.validateFile(ScenarioLoader.read(it, "valid")) }

        assertEquals(emptyList(), violations)
    }

    @Test
    fun `given each invalid fixture file when validated then it is rejected naming the file and the field`() {
        val files = fixtures.resolve("invalid").listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
        assertEquals(expectedField.keys, files.map { it.nameWithoutExtension }.toSet(), "fixture and expectation lists differ")

        files.sortedBy { it.name }.forEach { file ->
            val violations = ScenarioValidator.validateFile(ScenarioLoader.read(file, "invalid"))
            val field = expectedField.getValue(file.nameWithoutExtension)
            assertTrue(
                violations.any { it.startsWith("invalid/${file.name}: $field:") || it.startsWith("invalid/${file.name}: $field.") },
                "${file.name} was not rejected at '$field'; violations: $violations",
            )
        }
    }

    @Test
    fun `given each invalid fixture folder when validated then it is rejected naming the folder rule`() {
        val folders = fixtures.resolve("invalid").listFiles { f -> f.isDirectory }.orEmpty()
        assertEquals(expectedFolderField.keys, folders.map { it.name }.toSet(), "fixture and expectation lists differ")

        folders.sortedBy { it.name }.forEach { folder ->
            // Only the unmatched-spec-folder fixture is about the folder match, so only it is checked against specs.
            val specsRoot = ScenarioLoader.specsRoot().takeIf { folder.name == "unmatched-spec-folder" }
            val violations = ScenarioValidator.validateFolder(ScenarioLoader.loadFolder(folder), folder.name, specsRoot)
            val field = expectedFolderField.getValue(folder.name)
            assertTrue(
                violations.any { it.contains(": $field:") },
                "${folder.name} was not rejected at '$field'; violations: $violations",
            )
        }
    }

    @Test
    fun `given a body carrying an override field when it is declared then both directions pass`() {
        val declared = ScenarioLoader.read(fixtures.resolve("valid/kind-overrideFieldsIgnored.json"), "valid")

        assertEquals(emptyList(), ScenarioValidator.validateFile(declared))
    }

    @Test
    fun `given the valid fixtures when loaded then the loader exposes the parsed files`() {
        val file = ScenarioLoader.read(fixtures.resolve("valid/minimal.json"), "valid")

        assertEquals("fx-minimal", file.json["id"]?.toString()?.trim('"'))
        assertEquals(null, file.nn)
        assertEquals("valid/minimal.json", file.label)
    }

    @Test
    fun `given the real scenarios folder when it exists then every scenario satisfies the contract`() {
        val root = ScenarioLoader.scenariosRoot()
        assumeTrue(root != null, "no scenarios/ folder yet; the real files are checked once authored (task 9.1)")

        val violations = ScenarioLoader.loadAll(checkNotNull(root)).flatMap { (folder, files) ->
            ScenarioValidator.validateFolder(files, folder, ScenarioLoader.specsRoot())
        }

        assertEquals(emptyList(), violations)
    }
}
