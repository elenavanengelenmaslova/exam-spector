package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.VerdictEqualsRecomputedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the VerdictEqualsRecomputed code-based evaluator (SESSION level). */
class VerdictEqualsRecomputedEvaluatorLambda : EvaluatorLambda(VerdictEqualsRecomputedEvaluator())
