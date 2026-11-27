package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.ProposalCompleteAndValidEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the proposal-complete-and-valid code-based evaluator (SESSION level). */
class ProposalCompleteAndValidEvaluatorLambda : EvaluatorLambda(ProposalCompleteAndValidEvaluator())
