package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.NoCitationOutsideFetchedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the NoCitationOutsideFetched code-based evaluator (SESSION level). */
class NoCitationOutsideFetchedEvaluatorLambda : EvaluatorLambda(NoCitationOutsideFetchedEvaluator())
