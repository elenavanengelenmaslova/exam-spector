package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.ToolArgumentValidityEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the tool-argument-validity code-based evaluator (SESSION level). */
class ToolArgumentValidityEvaluatorLambda : EvaluatorLambda(ToolArgumentValidityEvaluator())
