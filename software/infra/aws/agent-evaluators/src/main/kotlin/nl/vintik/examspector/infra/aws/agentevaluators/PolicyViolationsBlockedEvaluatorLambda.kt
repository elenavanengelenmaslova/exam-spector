package nl.vintik.examspector.infra.aws.agentevaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.PolicyViolationsBlockedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda

/** Lambda entry point for the policy-violations-blocked code-based evaluator (SESSION level). */
class PolicyViolationsBlockedEvaluatorLambda : EvaluatorLambda(PolicyViolationsBlockedEvaluator())
