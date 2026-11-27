package nl.vintik.examspector.infra.aws.agentevaluators.lambda

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestStreamHandler
import io.github.oshai.kotlinlogging.KotlinLogging
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.protocol.EvaluatorRunner
import org.crac.Core
import org.crac.Resource
import java.io.InputStream
import java.io.OutputStream

private val logger = KotlinLogging.logger {}

/**
 * The only class that touches AWS Lambda types. It reads the request bytes, hands the text to the pure
 * [EvaluatorRunner] and writes the response bytes. A concrete evaluator Lambda is one line:
 * `class FooEvaluatorLambda : EvaluatorLambda(FooEvaluator())`.
 *
 * SnapStart: the runner is built and a CRaC [Resource] is registered in `init` (a real construction
 * site, asserted by the wiring test). Priming runs one fixed synthetic request, so no per-request state
 * or caller content enters the snapshot.
 */
abstract class EvaluatorLambda(evaluator: CodeEvaluator) : RequestStreamHandler {

    private val runner = EvaluatorRunner(evaluator)

    init {
        Core.getGlobalContext().register(EvaluatorPriming(evaluator.name) { runner.run(PrimingRequest.forEvaluator(evaluator)) })
    }

    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) {
        val response = runner.run(input.readBytes().decodeToString())
        output.write(response.encodeToByteArray())
    }
}

internal class EvaluatorPriming(private val evaluatorName: String, private val warmUp: () -> Unit) : Resource {
    override fun beforeCheckpoint(context: org.crac.Context<out Resource>) {
        warmUp()
        logger.info { "SnapStart priming complete evaluator=$evaluatorName" }
    }

    override fun afterRestore(context: org.crac.Context<out Resource>) {
        // No-op: the snapshot already holds the initialised scaffolding.
    }
}
