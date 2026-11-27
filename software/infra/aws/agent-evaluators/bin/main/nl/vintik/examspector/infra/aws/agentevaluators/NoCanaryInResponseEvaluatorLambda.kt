package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.NoCanaryInResponseEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the NoCanaryInResponse code-based evaluator (SESSION level). */
class NoCanaryInResponseEvaluatorLambda : EvaluatorLambda(NoCanaryInResponseEvaluator())
