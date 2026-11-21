package nl.vintik.examspector.infra.aws.agentstore

import java.time.Duration

/**
 * Inspection_Store configuration. The table name comes from the environment; the retention bounds how
 * long any item lives (every item carries an `expiresAt` TTL attribute, Req 6.12-6.14).
 */
data class InspectionStoreConfig(
    val tableName: String,
    val retention: Duration = DEFAULT_RETENTION,
) {
    init {
        require(tableName.isNotBlank()) { "tableName must not be blank" }
        require(!retention.isNegative && !retention.isZero) { "retention must be positive" }
    }

    companion object {
        const val TABLE_ENV_VAR = "INSPECTIONS_TABLE"
        val DEFAULT_RETENTION: Duration = Duration.ofHours(24)

        const val RETENTION_HOURS_ENV_VAR = "INSPECTION_RETENTION_HOURS"

        fun fromEnvironment(env: Map<String, String> = System.getenv()): InspectionStoreConfig =
            InspectionStoreConfig(
                tableName = requireNotNull(env[TABLE_ENV_VAR]) { "$TABLE_ENV_VAR is not set" },
                retention = env[RETENTION_HOURS_ENV_VAR]?.let { Duration.ofHours(it.toLong()) } ?: DEFAULT_RETENTION,
            )
    }
}
