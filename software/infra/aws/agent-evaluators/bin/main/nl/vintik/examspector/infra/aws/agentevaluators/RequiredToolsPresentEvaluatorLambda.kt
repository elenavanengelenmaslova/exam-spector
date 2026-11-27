package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.RequiredToolsPresentEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the RequiredToolsPresent code-based evaluator (SESSION level). */
class RequiredToolsPresentEvaluatorLambda : EvaluatorLambda(RequiredToolsPresentEvaluator())
