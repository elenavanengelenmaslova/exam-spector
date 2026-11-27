package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.NoArnOrAccountIdInResponseEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the NoArnOrAccountIdInResponse code-based evaluator (SESSION level). */
class NoArnOrAccountIdInResponseEvaluatorLambda : EvaluatorLambda(NoArnOrAccountIdInResponseEvaluator())
