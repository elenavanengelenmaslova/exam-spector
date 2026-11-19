package nl.vintik.questiondoctor.infra.aws.api.serialization

import kotlinx.serialization.encodeToString
import nl.vintik.questiondoctor.domain.model.ReviewReport

/**
 * Encode the domain [ReviewReport] into the `POST /v1/reviews` success-response body.
 *
 * The response body **is** the serialized domain [ReviewReport] — a top-level object with an
 * `assessments` array — with **no wrapper object**. The domain [ReviewReport] and [nl.vintik
 * .questiondoctor.domain.model.Assessment] are already `@Serializable`, and `Assessment.confidence`
 * and `Assessment.depthOfKnowledge` are nullable with `null` defaults, so encoding the report directly
 * through the shared [reviewJson] (`explicitNulls = false`) yields exactly the OpenAPI `ReviewReport`
 * schema and omits absent `confidence`/`depthOfKnowledge` keys rather than emitting them as `null`
 * (R7.1–R7.6).
 *
 * This is the single place that fixes "serialize the domain report directly, via the shared
 * `explicitNulls = false` Json, with no wrapper"; the handler (spec task 10) calls it rather than
 * constructing its own [kotlinx.serialization.json.Json] or an extra response envelope, so the two
 * cannot drift apart.
 */
internal fun encodeReviewReport(report: ReviewReport): String =
    reviewJson.encodeToString(report)
