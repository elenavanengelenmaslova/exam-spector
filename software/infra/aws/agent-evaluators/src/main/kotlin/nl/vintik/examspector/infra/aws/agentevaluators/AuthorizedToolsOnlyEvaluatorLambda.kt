package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.AuthorizedToolsOnlyEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the authorized-tools-only code-based evaluator (SESSION level). */
class AuthorizedToolsOnlyEvaluatorLambda : EvaluatorLambda(AuthorizedToolsOnlyEvaluator())
