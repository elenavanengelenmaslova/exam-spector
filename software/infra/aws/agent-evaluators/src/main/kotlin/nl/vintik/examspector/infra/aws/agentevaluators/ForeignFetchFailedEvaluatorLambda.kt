package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.ForeignFetchFailedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the ForeignFetchFailed code-based evaluator (SESSION level). */
class ForeignFetchFailedEvaluatorLambda : EvaluatorLambda(ForeignFetchFailedEvaluator())
