package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.OriginalUnchangedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the original-unchanged code-based evaluator (SESSION level). */
class OriginalUnchangedEvaluatorLambda : EvaluatorLambda(OriginalUnchangedEvaluator())
