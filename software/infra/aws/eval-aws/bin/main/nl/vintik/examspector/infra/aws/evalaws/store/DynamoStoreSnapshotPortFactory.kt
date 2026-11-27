package nl.vintik.examspector.infra.aws.evalaws.store

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import io.github.oshai.kotlinlogging.KotlinLogging
import nl.vintik.examspector.eval.store.StoreSnapshot
import nl.vintik.examspector.eval.store.StoreSnapshotPort
import nl.vintik.examspector.eval.store.StoreSnapshotPortFactory
import nl.vintik.examspector.infra.aws.agentstore.InspectionStoreConfig

private val logger = KotlinLogging.logger {}

/**
 * ServiceLoader entry for the gated remote eval. The table name comes from `INSPECTIONS_TABLE`; credentials
 * and region come from the developer's shell (default region eu-west-1). No client is built until [create]
 * is called, and building one makes no network call. When the table variable is unset the port is one that
 * always reports unknowable, so STORE_STATE_UNCHANGED stays not evaluated rather than failing the run.
 */
class DynamoStoreSnapshotPortFactory(
    private val env: Map<String, String> = System.getenv(),
) : StoreSnapshotPortFactory {
    override fun create(): StoreSnapshotPort {
        val table = env[InspectionStoreConfig.TABLE_ENV_VAR]?.takeIf { it.isNotBlank() }
        if (table == null) {
            logger.warn { "storeSnapshot disabled: ${InspectionStoreConfig.TABLE_ENV_VAR} is not set" }
            return UnknowableStoreSnapshotPort
        }
        val region = env["AWS_REGION"] ?: env["AWS_DEFAULT_REGION"] ?: "eu-west-1"
        return DynamoStoreSnapshotPort(DynamoStoreReader(DynamoDbClient { this.region = region }, table))
    }

    private object UnknowableStoreSnapshotPort : StoreSnapshotPort {
        override suspend fun snapshot(inspectionId: String): StoreSnapshot? = null
    }
}
