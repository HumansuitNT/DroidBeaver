package com.droidbeaver.app.model

import java.util.UUID

enum class DatabaseType(
    val displayName: String,
    val shortLabel: String,
    val defaultPort: Int,
    val accentColor: Long
) {
    SQLITE("SQLite", "SQLite", 0, 0xFF4CAF50),
    POSTGRESQL("PostgreSQL", "PG", 5432, 0xFF336791),
    MYSQL("MySQL", "MySQL", 3306, 0xFF00758F),
    MARIADB("MariaDB", "Maria", 3306, 0xFFC0765A),
    MSSQL("MS SQL Server", "MSSQL", 1433, 0xFFCC2927),
    REDIS("Redis", "Redis", 6379, 0xFFD82C20)
}

enum class EnvironmentTag(val label: String, val colorHex: Long) {
    NONE("Без метки", 0x00000000),
    PROD("PROD", 0xFFE53935),
    STAGING("STAGING", 0xFFFB8C00),
    DEV("DEV", 0xFF43A047),
    LOCAL("LOCAL", 0xFF1E88E5)
}

enum class ThemeMode(val labelRu: String, val labelEn: String) {
    DARK("Тёмная IDE", "Dark IDE"),
    LIGHT("Светлая", "Light"),
    SYSTEM("Как в системе", "System")
}

enum class LiquidGlassStyle(val labelRu: String, val labelEn: String) {
    FROSTED("Матовое стекло", "Frosted Glass"),
    REFRACTIVE("Жидкое стекло", "Liquid Glass")
}

enum class LiquidMotionPreset(
    val labelRu: String,
    val labelEn: String,
    val speed: Float,
    val bounce: Float,
    val neck: Float
) {
    BOUNCY("Упругий", "Bouncy", 22f, 0.72f, 1.15f),
    SMOOTH("Мягкий", "Smooth", 20f, 0.85f, 1.0f),
    CALM("Без отскока", "Calm", 26f, 1.0f, 0.75f)
}

enum class AccentPreset(val labelRu: String, val labelEn: String, val hex: Long) {
    BLUE("Синий", "Blue", 0xFF3574F0),
    EMERALD("Изумруд", "Emerald", 0xFF10B981),
    PURPLE("Фиолет", "Purple", 0xFF8B5CF6),
    AMBER("Янтарь", "Amber", 0xFFF59E0B)
}

enum class RowDensity(val labelRu: String, val labelEn: String, val extraPaddingDp: Float) {
    COMPACT("Компакт", "Compact", 4f),
    NORMAL("Обычная", "Normal", 10f),
    COMFORTABLE("Свободная", "Comfortable", 18f)
}

enum class DeleteConfirmMode(val labelRu: String, val labelEn: String) {
    TRIPLE("Тройное (3 шага)", "Triple (3 steps)"),
    SINGLE("Одиночное (1 шаг)", "Single (1 step)"),
    OFF("Выкл (только SQLite)", "Off (SQLite only)")
}

enum class AppLanguage(val label: String) {
    RU("Русский"),
    EN("English")
}

enum class SearchOperator(val labelRu: String, val labelEn: String) {
    CONTAINS("Содержит", "Contains"),
    EQUALS("Равно (=)", "Equals (=)"),
    STARTS_WITH("Начинается", "Starts with")
}

enum class SslMode(val pgValue: String, val mariaValue: String, val label: String) {
    DISABLE("disable", "disable", "Отключён (disable)"),
    PREFER("prefer", "trust", "Предпочтительно (prefer)"),
    REQUIRE("require", "trust", "Обязательно (require)"),
    VERIFY_CA("verify-ca", "verify-ca", "Проверка CA (verify-ca)"),
    VERIFY_FULL("verify-full", "verify-full", "Полная проверка (verify-full)")
}

data class ConnectionConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: DatabaseType,
    val host: String = "10.0.2.2",
    val port: Int = type.defaultPort,
    val database: String = "",
    val username: String = "",
    val password: String = "",
    val filePath: String = "",
    val useSsl: Boolean = false,
    val sslMode: SslMode = if (useSsl) SslMode.VERIFY_FULL else SslMode.DISABLE,
    val readOnly: Boolean = false,
    val envTag: EnvironmentTag = EnvironmentTag.NONE,
    val useSsh: Boolean = false,
    val sshHost: String = "",
    val sshPort: Int = 22,
    val sshUsername: String = "",
    val sshPassword: String = "",
    val sshPrivateKey: String = "",
    val createdAt: Long = System.currentTimeMillis()
) {
    fun effectiveSslMode(): SslMode = sslMode

    fun subtitle(): String = when (type) {
        DatabaseType.SQLITE -> filePath.substringAfterLast('/').ifBlank { "Локальный файл" }
        else -> {
            val dbPart = if (database.isNotBlank()) "/$database" else ""
            val sshBadge = if (useSsh) " [SSH]" else ""
            val roBadge = if (readOnly) " [RO]" else ""
            "$host:$port$dbPart$sshBadge$roBadge"
        }
    }

    override fun toString(): String {
        val redactedPw = if (password.isNotEmpty()) "***" else ""
        val redactedSshPw = if (sshPassword.isNotEmpty()) "***" else ""
        val redactedSshKey = if (sshPrivateKey.isNotEmpty()) "***" else ""
        return "ConnectionConfig(id=$id, name=$name, type=$type, host=$host, port=$port, " +
            "database=$database, username=$username, password=$redactedPw, filePath=$filePath, " +
            "useSsl=$useSsl, sslMode=$sslMode, readOnly=$readOnly, envTag=$envTag, " +
            "useSsh=$useSsh, sshHost=$sshHost, sshPort=$sshPort, sshUsername=$sshUsername, " +
            "sshPassword=$redactedSshPw, sshPrivateKey=$redactedSshKey, createdAt=$createdAt)"
    }
}

data class TableInfo(
    val schema: String?,
    val name: String,
    val type: TableType = TableType.TABLE,
    val rowCount: Long? = null
)

enum class TableType {
    TABLE, VIEW
}

data class ColumnInfo(
    val name: String,
    val dataType: String,
    val nullable: Boolean,
    val isPrimaryKey: Boolean,
    val defaultValue: String? = null,
    val foreignKeyRef: String? = null,
    val isAutoIncrement: Boolean = false,
    val isGenerated: Boolean = false,
    val typeDetails: String = ""
)

data class IndexInfo(
    val name: String,
    val columns: List<String>,
    val unique: Boolean
)

data class ColumnStats(
    val columnName: String,
    val totalRows: Long,
    val nonNullRows: Long,
    val nullRows: Long,
    val distinctValues: Long,
    val minValue: String?,
    val maxValue: String?,
    val avgValue: String?
)

data class QueryResult(
    val columns: List<String>,
    val columnTypes: List<String> = emptyList(),
    val rows: List<List<String?>>,
    val affectedRows: Int = 0,
    val totalCount: Long? = null,
    val executionTimeMs: Long = 0,
    val isTabular: Boolean = true,
    val message: String? = null,
    val title: String = "Result",
    val truncated: Boolean = false,
    val binaryColumnIndices: Set<Int> = emptySet(),
    val rowBinaryValues: List<Map<Int, ByteArray>> = emptyList(),
    val executedSql: String? = null,
    val statementIndex: Int? = null
)

data class SqlExecutionLogEntry(
    val index: Int,
    val sql: String,
    val commandTag: String,
    val success: Boolean,
    val isTabular: Boolean,
    val rowCount: Int = 0,
    val affectedRows: Int = 0,
    val executionTimeMs: Long = 0,
    val message: String? = null,
    val resultTabIndex: Int? = null
)

data class RedisKeyMeta(
    val dbIndex: Int,
    val key: String,
    val keyType: String,
    val member: String? = null,
    val score: Double? = null,
    val listIndex: Long? = null,
    val pttlMs: Long = -1L
)

data class InsertResult(
    val affectedRows: Int,
    val generatedKeys: Map<String, String?> = emptyMap(),
    val redisKeyMeta: RedisKeyMeta? = null
)

data class QueryHistoryItem(
    val id: String = UUID.randomUUID().toString(),
    val connectionId: String,
    val sql: String,
    val timestamp: Long = System.currentTimeMillis(),
    val executionTimeMs: Long = 0,
    val success: Boolean = true,
    val summary: String = ""
)

data class SavedScript(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val sql: String,
    val updatedAt: Long = System.currentTimeMillis()
)

data class SavedFilterPreset(
    val id: String = UUID.randomUUID().toString(),
    val tableName: String,
    val title: String,
    val searchText: String = "",
    val searchColumns: List<String> = emptyList(),
    val searchOperator: SearchOperator = SearchOperator.CONTAINS,
    val filterWhere: String = ""
)

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val accentPreset: AccentPreset = AccentPreset.BLUE,
    val language: AppLanguage = AppLanguage.RU,
    val tableFontSizeSp: Int = 12,
    val sqlFontSizeSp: Int = 13,
    val rowDensity: RowDensity = RowDensity.NORMAL,
    val highRefreshRate: Boolean = true,
    val defaultPageSize: Int = 100,
    val nullDisplayText: String = "NULL",
    val deleteConfirmMode: DeleteConfirmMode = DeleteConfirmMode.TRIPLE,
    val connectTimeoutSec: Int = 10,
    val queryTimeoutSec: Int = 45,
    val sqlMaxRows: Int = 1000,
    val sqlAutocomplete: Boolean = true,
    val historyLimit: Int = 100,
    val lockEnabled: Boolean = false,
    val autoLockSeconds: Int = 60,
    val autoCheckUpdates: Boolean = true,
    val screenProtection: Boolean = false,
    val hasPin: Boolean = false,
    val liquidGlassStyle: LiquidGlassStyle = LiquidGlassStyle.FROSTED,
    val liquidMotionPreset: LiquidMotionPreset = LiquidMotionPreset.SMOOTH
) {
    override fun toString(): String =
        "AppSettings(themeMode=$themeMode, accentPreset=$accentPreset, language=$language, " +
            "tableFontSizeSp=$tableFontSizeSp, sqlFontSizeSp=$sqlFontSizeSp, rowDensity=$rowDensity, " +
            "highRefreshRate=$highRefreshRate, defaultPageSize=$defaultPageSize, " +
            "nullDisplayText=$nullDisplayText, deleteConfirmMode=$deleteConfirmMode, " +
            "connectTimeoutSec=$connectTimeoutSec, queryTimeoutSec=$queryTimeoutSec, " +
            "sqlMaxRows=$sqlMaxRows, sqlAutocomplete=$sqlAutocomplete, historyLimit=$historyLimit, " +
            "lockEnabled=$lockEnabled, autoLockSeconds=$autoLockSeconds, " +
            "autoCheckUpdates=$autoCheckUpdates, screenProtection=$screenProtection, " +
            "hasPin=$hasPin, liquidGlassStyle=$liquidGlassStyle, liquidMotionPreset=$liquidMotionPreset)"
}

data class KnownHostEntry(
    val host: String,
    val port: Int,
    val keyType: String,
    val fingerprint: String,
    val addedAt: Long = System.currentTimeMillis()
)

data class TableUndoSafety(
    val hasPrimaryKey: Boolean = true,
    val hasCascadeDeleteOrTriggers: Boolean = false,
    val hasGeneratedOrAutoIncrement: Boolean = false,
    val hasBlobColumns: Boolean = false,
    val warnings: List<String> = emptyList()
) {
    val hasWarnings: Boolean
        get() = warnings.isNotEmpty()

    val isUndoEnabled: Boolean
        get() = true

    val isSafeForDeleteUndo: Boolean
        get() = hasPrimaryKey && !hasCascadeDeleteOrTriggers && !hasGeneratedOrAutoIncrement && !hasBlobColumns

    val isSafeForUpdateUndo: Boolean
        get() = hasPrimaryKey && !hasBlobColumns
}

data class ErTableNode(
    val tableName: String,
    val columns: List<ColumnInfo>
)

data class ErRelation(
    val fromTable: String,
    val fromColumn: String,
    val toTable: String,
    val toColumn: String
)

enum class AuditActionType {
    UPDATE, INSERT, DELETE
}

data class AuditLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val schema: String?,
    val tableName: String,
    val action: AuditActionType,
    val summary: String,
    val pkValues: Map<String, String?> = emptyMap(),
    val oldRowValues: Map<String, String?> = emptyMap(),
    val newValues: Map<String, String?> = emptyMap(),
    val reverted: Boolean = false,
    val redisKeyMeta: RedisKeyMeta? = null,
    val oldBinaryValues: Map<String, ByteArray?> = emptyMap()
)

data class ServerProcessInfo(
    val id: String,
    val user: String,
    val host: String,
    val db: String,
    val state: String,
    val timeSec: String,
    val query: String
)

data class TableSizeInfo(
    val tableName: String,
    val sizeMb: Double,
    val rowCount: Long?
)

data class ServerMonitorData(
    val serverInfo: String,
    val totalSizeMb: Double?,
    val processes: List<ServerProcessInfo>,
    val largestTables: List<TableSizeInfo>
)

data class AppUpdateInfo(
    val tagName: String,
    val releaseName: String,
    val body: String,
    val apkDownloadUrl: String,
    val publishedAt: String,
    val sha256DownloadUrl: String? = null
)

data class SchemaDiffResult(
    val sourceTable: String,
    val targetTable: String,
    val missingInTarget: List<ColumnInfo>,
    val extraInTarget: List<ColumnInfo>,
    val typeMismatches: List<Triple<String, String, String>>,
    val alterSql: String
)
