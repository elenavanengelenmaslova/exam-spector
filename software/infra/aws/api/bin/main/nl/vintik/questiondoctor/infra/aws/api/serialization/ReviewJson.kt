package nl.vintik.questiondoctor.infra.aws.api.serialization

import kotlinx.serialization.json.Json

/**
 * The single [Json] configuration shared by request parsing and response encoding on `POST /v1/reviews`.
 *
 * - `ignoreUnknownKeys = true` — unknown keys in the request body (for example, any caller-supplied
 *   AI parameters such as model id, token limits, or temperature) are dropped on parse. The server
 *   owns all AI parameters, so these are never honoured and, because they are discarded here, never
 *   echoed back (R11.5).
 * - `explicitNulls = false` — optional fields whose value is `null` (for example an `Assessment`'s
 *   absent `confidence` or `depthOfKnowledge`) are omitted from the encoded response rather than
 *   emitted as `null`, so the response matches the OpenAPI `ReviewReport` schema (R7.5).
 *
 * Exposed as a module-level `val` so the handler's parser and encoder reuse one instance rather than
 * each constructing its own and risking the two drifting apart.
 */
val reviewJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}
