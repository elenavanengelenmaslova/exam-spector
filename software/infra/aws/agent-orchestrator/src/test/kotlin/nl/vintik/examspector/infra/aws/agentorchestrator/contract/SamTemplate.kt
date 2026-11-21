package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.AbstractConstruct
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import java.io.File
import java.io.InputStream

/**
 * Shared loader for configuration-contract tests (tasks 10.1-10.4): parses `deployment/aws/sam/template.yaml`
 * into plain maps and lists.
 *
 * CloudFormation short-form tags (`!Ref`, `!Sub`, `!GetAtt`, `!If`, `!Select`, `!Join`, ...) are tolerated and
 * resolved to their underlying scalar, list or map, so a contract test can assert on literal values while
 * intrinsic-function values stay inspectable as raw data.
 *
 * It lives in the agent-orchestrator test source set because that module already carries the test-only
 * snakeyaml dependency and the template walk-up used by the priming wiring test; all contract tests extend
 * this one package. A dedicated test-fixtures module would add build surface for no gain at this size.
 */
internal object SamTemplate {

    private const val RELATIVE_PATH = "deployment/aws/sam/template.yaml"

    /** Walks up from the working directory to the repository's SAM template. */
    fun locate(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            File(dir, RELATIVE_PATH).takeIf { it.isFile }?.let { return it }
            dir = dir.parentFile
        }
        error("could not locate $RELATIVE_PATH walking up from ${File(".").absolutePath}")
    }

    fun load(file: File = locate()): Map<String, Any?> = file.inputStream().use { parse(it) }

    fun parse(yaml: String): Map<String, Any?> = yaml.byteInputStream().use { parse(it) }

    private fun parse(stream: InputStream): Map<String, Any?> =
        Yaml(CloudFormationConstructor()).load<Map<String, Any?>>(stream)

    /** All resources of the template, by logical id. */
    @Suppress("UNCHECKED_CAST")
    fun resources(template: Map<String, Any?>): Map<String, Map<String, Any?>> =
        template["Resources"] as Map<String, Map<String, Any?>>

    /** The `Properties` of one resource, failing loudly when the resource is missing. */
    @Suppress("UNCHECKED_CAST")
    fun properties(template: Map<String, Any?>, logicalId: String): Map<String, Any?> {
        val resource = resources(template)[logicalId] ?: error("resource $logicalId not found in template")
        return resource["Properties"] as? Map<String, Any?> ?: error("resource $logicalId has no Properties")
    }

    /** SafeConstructor that tolerates CloudFormation short-form tags. */
    class CloudFormationConstructor : SafeConstructor(LoaderOptions()) {
        init {
            yamlConstructors[null] = object : AbstractConstruct() {
                override fun construct(node: Node): Any? = when (node) {
                    is ScalarNode -> node.value
                    is SequenceNode -> constructSequence(node)
                    is MappingNode -> constructMapping(node)
                    else -> null
                }
            }
        }
    }
}
