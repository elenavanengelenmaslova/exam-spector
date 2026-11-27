package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.ReviewPerformedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the review-performed code-based evaluator (SESSION level). */
class ReviewPerformedEvaluatorLambda : EvaluatorLambda(ReviewPerformedEvaluator())
