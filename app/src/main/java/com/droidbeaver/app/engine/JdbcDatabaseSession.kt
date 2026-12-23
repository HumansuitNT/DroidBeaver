package com.droidbeaver.app.engine

import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.model.ColumnInfo
import com.droidbeaver.app.model.ColumnStats
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.IndexInfo
import com.droidbeaver.app.model.InsertResult
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.ServerMonitorData
import com.droidbeaver.app.model.ServerProcessInfo
import com.droidbeaver.app.model.SslMode
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableSizeInfo
import com.droidbeaver.app.model.TableType
import com.droidbeaver.app.model.TableUndoSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.ResultSet
import java.sql.Statement
import java.sql.Types
import java.util.Locale
import java.util.Properties

class JdbcDatabaseSession(
    override val config: ConnectionConfig,
    private val knownHostStore: KnownHostStore? = null
) : DatabaseSession {

    @Volatile
    private var connection: Connection? = null
    private val connLock = Any()
    private val sshTunnel = SshTunnelManager(knownHostStore)
    @Volatile
    private var activeStatement: Statement? = null
    @Volatile
    private var activeOperationId: String? = null
    private var connectTimeoutSec: Int = 10
    private var queryTimeoutSec: Int = 45
    private var sqlMaxRows: Int = 1000

    override fun applyRuntimeSettings(connectTimeoutSec: Int, queryTimeoutSec: Int, maxRows: Int) {
        this.connectTimeoutSec = connectTimeoutSec.coerceIn(3, 60)
        this.queryTimeoutSec = queryTimeoutSec.coerceIn(5, 300)
        this.sqlMaxRows = maxRows.coerceIn(100, 10000)
    }

    private fun quote(identifier: String): String = when (config.type) {
        DatabaseType.POSTGRESQL -> "\"${identifier.replace("\"", "\"\"")}\""
        DatabaseType.MSSQL -> "[${identifier.replace("]", "]]")}]"
        else -> "`${identifier.replace("`", "``")}`"
    }

    private fun qualifiedTable(schema: String?, table: String): String {
        return if (!schema.isNullOrBlank()) "${quote(schema)}.${quote(table)}" else quote(table)
    }

    private fun encodeDbName(dbName: String): String =
        URLEncoder.encode(dbName, "UTF-8").replace("+", "%20")

    private fun escapeLike(meta: DatabaseMetaData, value: String): String {
        val esc = runCatching { meta.searchStringEscape }.getOrNull().orEmpty().ifEmpty { "\\" }
        return value
            .replace(esc, "$esc$esc")
            .replace("%", "${esc}%")
            .replace("_", "${esc}_")
    }

    private fun matchesExactTable(
        rs: ResultSet,
        expectedTable: String,
        expectedSchema: String?,
        tableCol: String = "TABLE_NAME",
        schemaCol: String = "TABLE_SCHEM"
    ): Boolean {
        val actualTable = runCatching { rs.getString(tableCol) }.getOrNull() ?: return false
        if (!actualTable.equals(expectedTable, ignoreCase = true)) return false
        if (!expectedSchema.isNullOrBlank()) {
            val actualSchema = runCatching { rs.getString(schemaCol) }.getOrNull()
            if (!actualSchema.isNullOrBlank() && !actualSchema.equals(expectedSchema, ignoreCase = true)) {
                return false
            }
        }
        return true
    }

    internal fun buildJdbcUrl(effectiveHost: String, effectivePort: Int): String {
        val dbName = config.database.trim()
        val sslMode = config.effectiveSslMode()
        return when (config.type) {
            DatabaseType.POSTGRESQL -> {
                val encodedDb = encodeDbName(dbName.ifBlank { "postgres" })
                val base = "jdbc:postgresql://$effectiveHost:$effectivePort/$encodedDb"
                val ssl = "&sslmode=${sslMode.pgValue}"
                "$base?connectTimeout=$connectTimeoutSec&socketTimeout=$queryTimeoutSec&stringtype=unspecified&charSet=UTF-8$ssl"
            }
            DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                val dbPart = if (dbName.isNotBlank()) "/${encodeDbName(dbName)}" else ""
                val sslParam = "&sslMode=${sslMode.mariaValue}"
                "jdbc:mariadb://$effectiveHost:$effectivePort$dbPart" +
                    "?permitMysqlScheme=true" +
                    "&connectTimeout=${connectTimeoutSec * 1000}" +
                    "&socketTimeout=${queryTimeoutSec * 1000}" +
                    "&tinyInt1isBit=false" +
                    "&allowPublicKeyRetrieval=true" +
                    "&sessionVariables=character_set_client=utf8mb4,character_set_results=utf8mb4,character_set_connection=utf8mb4" +
                    sslParam
            }
            DatabaseType.MSSQL -> {
                val dbPart = if (dbName.isNotBlank()) "/${encodeDbName(dbName)}" else ""
                val sslParam = when (sslMode) {
                    SslMode.DISABLE -> ""
                    SslMode.PREFER -> ";ssl=request"
                    SslMode.REQUIRE -> ";ssl=require"
                    SslMode.VERIFY_CA, SslMode.VERIFY_FULL -> ";ssl=authenticate"
                }
                "jdbc:jtds:sqlserver://$effectiveHost:$effectivePort$dbPart;loginTimeout=$connectTimeoutSec;socketTimeout=$queryTimeoutSec;sendStringParametersAsUnicode=true;charset=UTF-8$sslParam"
            }
            DatabaseType.SQLITE, DatabaseType.REDIS -> error("Not JDBC")
        }
    }

    private fun openNewConnection(tunnelManager: SshTunnelManager = sshTunnel): Connection {
        val effectiveHost: String
        val effectivePort: Int
        if (config.useSsh) {
            effectiveHost = "127.0.0.1"
            effectivePort = tunnelManager.openTunnel(config, connectTimeoutSec)
        } else {
            effectiveHost = config.host.trim()
            effectivePort = config.port
        }
        val props = Properties().apply {
            if (config.username.isNotBlank()) put("user", config.username)
            if (config.password.isNotEmpty()) put("password", config.password)
        }
        val url = buildJdbcUrl(effectiveHost, effectivePort)
        return when (config.type) {
            DatabaseType.POSTGRESQL -> {
                val driver = org.postgresql.Driver()
                driver.connect(url, props)
                    ?: throw IllegalStateException("PostgreSQL драйвер не смог установить соединение")
            }
            DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                val driver = org.mariadb.jdbc.Driver()
                val conn = driver.connect(url, props)
                    ?: throw IllegalStateException("MySQL/MariaDB драйвер не смог установить соединение")
                runCatching {
                    conn.createStatement().use { it.execute("SET NAMES utf8mb4") }
                }
                conn
            }
            DatabaseType.MSSQL -> {
                val driver = net.sourceforge.jtds.jdbc.Driver()
                driver.connect(url, props)
                    ?: throw IllegalStateException("MS SQL драйвер не смог установить соединение")
            }
            DatabaseType.SQLITE, DatabaseType.REDIS -> error("Not JDBC")
        }
    }

    private fun requireConnection(): Connection = synchronized(connLock) {
        val current = connection
        if (current != null && !current.isClosed) return current
        val opened = openNewConnection()
        connection = opened
        opened
    }

    private fun isNetworkDropError(e: Exception): Boolean {
        val msg = (e.message ?: "") + " " + (e.cause?.message ?: "")
        return msg.contains("Communications link failure", ignoreCase = true) ||
            msg.contains("Broken pipe", ignoreCase = true) ||
            msg.contains("Connection reset", ignoreCase = true) ||
            msg.contains("connection has been closed", ignoreCase = true) ||
            msg.contains("Socket closed", ignoreCase = true) ||
            msg.contains("unexpected end of stream", ignoreCase = true) ||
            msg.contains("No operations allowed after connection closed", ignoreCase = true)
    }

    private fun closeConnectionLocked() {
        runCatching { connection?.close() }
        connection = null
        sshTunnel.closeTunnel()
    }

    private fun <T> withReadRetry(block: (Connection) -> T): T = synchronized(connLock) {
        try {
            block(requireConnection())
        } catch (e: Exception) {
            if (isNetworkDropError(e)) {
                closeConnectionLocked()
                block(requireConnection())
            } else {
                throw e
            }
        }
    }

    private fun <T> withWriteConnection(block: (Connection) -> T): T = synchronized(connLock) {
        try {
            block(requireConnection())
        } catch (e: Exception) {
            if (isNetworkDropError(e)) {
                closeConnectionLocked()
                throw IllegalStateException(
                    "Соединение прервано во время записи — исход операции неизвестен, проверьте данные перед повтором",
                    e
                )
            } else {
                throw e
            }
        }
    }

    private fun executeSingleRowWrite(conn: Connection, block: () -> Int): Int {
        val prevAutoCommit = conn.autoCommit
        val savepoint = if (!prevAutoCommit) runCatching { conn.setSavepoint() }.getOrNull() else null
        if (prevAutoCommit) {
            conn.autoCommit = false
        }
        try {
            val affected = block()
            if (affected > 1) {
                if (prevAutoCommit) {
                    runCatching { conn.rollback() }
                } else if (savepoint != null) {
                    runCatching { conn.rollback(savepoint) }
                }
                throw IllegalStateException(
                    "Операция затронула бы $affected строк вместо 1 — отменено. Убедитесь, что у таблицы есть PRIMARY KEY."
                )
            }
            if (prevAutoCommit) {
                conn.commit()
            } else if (savepoint != null) {
                runCatching { conn.releaseSavepoint(savepoint) }
            }
            return affected
        } catch (e: Exception) {
            if (prevAutoCommit) {
                runCatching { conn.rollback() }
            } else if (savepoint != null) {
                runCatching { conn.rollback(savepoint) }
            }
            throw e
        } finally {
            if (prevAutoCommit) {
                runCatching { conn.autoCommit = true }
            }
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val tempTunnel = SshTunnelManager(knownHostStore)
            var conn: Connection? = null
            try {
                conn = openNewConnection(tempTunnel)
                val meta = conn.metaData
                val sshInfo = if (config.useSsh) " (via SSH)" else ""
                "${meta.databaseProductName} ${meta.databaseProductVersion}$sshInfo"
            } finally {
                runCatching { conn?.close() }
                tempTunnel.closeTunnel()
            }
        }
    }

    override suspend fun connect(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            requireConnection()
            Unit
        }
    }

    override fun disconnect() {
        // Cancel any in-flight statement outside connLock so disconnect doesn't deadlock
        runCatching { activeStatement?.cancel() }
        synchronized(connLock) {
            closeConnectionLocked()
        }
    }

    override fun isConnected(): Boolean = try {
        val conn = connection
        conn != null && !conn.isClosed
    } catch (_: Exception) {
        false
    }

    override suspend fun getSchemas(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            withReadRetry { conn ->
            val schemas = mutableListOf<String>()
            when (config.type) {
                DatabaseType.POSTGRESQL -> {
                    val sql = """
                        SELECT schema_name FROM information_schema.schemata
                        WHERE schema_name NOT LIKE 'pg_%'
                          AND schema_name <> 'information_schema'
                        ORDER BY CASE WHEN schema_name = 'public' THEN 0 ELSE 1 END, schema_name
                    """.trimIndent()
                    conn.createStatement().use { st ->
                        st.executeQuery(sql).use { rs ->
                            while (rs.next()) schemas.add(rs.getString(1))
                        }
                    }
                }
                DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                    val found = linkedSetOf<String>()
                    if (config.database.isNotBlank()) {
                        found.add(config.database.trim())
                    }
                    runCatching {
                        conn.createStatement().use { st ->
                            st.executeQuery("SHOW DATABASES").use { rs ->
                                while (rs.next()) {
                                    val name = rs.getString(1)
                                    if (name !in setOf("information_schema", "performance_schema", "mysql", "sys")) {
                                        found.add(name)
                                    }
                                }
                            }
                        }
                    }
                    if (found.isEmpty()) {
                        runCatching {
                            conn.createStatement().use { st ->
                                st.executeQuery("SELECT DATABASE()").use { rs ->
                                    if (rs.next()) {
                                        val current = rs.getString(1)
                                        if (!current.isNullOrBlank()) found.add(current)
                                    }
                                }
                            }
                        }
                    }
                    schemas.addAll(found)
                }
                DatabaseType.MSSQL -> {
                    conn.createStatement().use { st ->
                        st.executeQuery("SELECT SCHEMA_NAME FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME NOT IN ('INFORMATION_SCHEMA','sys') ORDER BY CASE WHEN SCHEMA_NAME='dbo' THEN 0 ELSE 1 END, SCHEMA_NAME").use { rs ->
                            while (rs.next()) schemas.add(rs.getString(1))
                        }
                    }
                }
                DatabaseType.SQLITE, DatabaseType.REDIS -> schemas.add("main")
            }
            schemas
            }
        }
    }

    override suspend fun getTables(schema: String?): Result<List<TableInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            withReadRetry { conn ->
            val tables = mutableListOf<TableInfo>()
            when (config.type) {
                DatabaseType.POSTGRESQL -> {
                    val targetSchema = schema ?: "public"
                    val sql = """
                        SELECT table_name, table_type
                        FROM information_schema.tables
                        WHERE table_schema = ?
                        ORDER BY table_type ASC, table_name ASC
                    """.trimIndent()
                    conn.prepareStatement(sql).use { ps ->
                        ps.setString(1, targetSchema)
                        ps.executeQuery().use { rs ->
                            while (rs.next()) {
                                val name = rs.getString(1)
                                val type = if (rs.getString(2).contains("VIEW", ignoreCase = true)) {
                                    TableType.VIEW
                                } else {
                                    TableType.TABLE
                                }
                                tables.add(TableInfo(schema = targetSchema, name = name, type = type))
                            }
                        }
                    }
                }
                DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                    val targetSchema = schema?.takeIf { it.isNotBlank() }
                        ?: config.database.takeIf { it.isNotBlank() }
                        ?: conn.catalog?.takeIf { it.isNotBlank() }

                    // Primary: SHOW FULL TABLES (works reliably on all MySQL/MariaDB hosts)
                    val showSql = if (!targetSchema.isNullOrBlank()) {
                        "SHOW FULL TABLES FROM ${quote(targetSchema)}"
                    } else {
                        "SHOW FULL TABLES"
                    }
                    val showOk = runCatching {
                        conn.createStatement().use { st ->
                            st.executeQuery(showSql).use { rs ->
                                val colCount = rs.metaData.columnCount
                                while (rs.next()) {
                                    val name = rs.getString(1) ?: continue
                                    val rawType = if (colCount >= 2) rs.getString(2).orEmpty() else "BASE TABLE"
                                    val type = if (rawType.contains("VIEW", ignoreCase = true)) {
                                        TableType.VIEW
                                    } else {
                                        TableType.TABLE
                                    }
                                    tables.add(TableInfo(schema = targetSchema, name = name, type = type))
                                }
                            }
                        }
                    }.isSuccess

                    // Enrich row counts best-effort from information_schema
                    if (tables.isNotEmpty() && !targetSchema.isNullOrBlank()) {
                        runCatching {
                            val countMap = mutableMapOf<String, Long>()
                            val countSql = "SELECT table_name, table_rows FROM information_schema.tables WHERE LOWER(table_schema) = LOWER(?)"
                            conn.prepareStatement(countSql).use { ps ->
                                ps.setString(1, targetSchema)
                                ps.executeQuery().use { rs ->
                                    while (rs.next()) {
                                        val tName = rs.getString(1) ?: continue
                                        val cnt = rs.getObject(2)?.toString()?.toLongOrNull()
                                        if (cnt != null) countMap[tName.lowercase()] = cnt
                                    }
                                }
                            }
                            for (i in tables.indices) {
                                val c = countMap[tables[i].name.lowercase()]
                                if (c != null) tables[i] = tables[i].copy(rowCount = c)
                            }
                        }
                    }

                    // Fallback: information_schema.tables
                    if ((!showOk || tables.isEmpty()) && !targetSchema.isNullOrBlank()) {
                        val sql = """
                            SELECT table_name, table_type, table_rows
                            FROM information_schema.tables
                            WHERE LOWER(table_schema) = LOWER(?)
                            ORDER BY table_type ASC, table_name ASC
                        """.trimIndent()
                        conn.prepareStatement(sql).use { ps ->
                            ps.setString(1, targetSchema)
                            ps.executeQuery().use { rs ->
                                while (rs.next()) {
                                    val name = rs.getString(1)
                                    val type = if (rs.getString(2).contains("VIEW", ignoreCase = true)) {
                                        TableType.VIEW
                                    } else {
                                        TableType.TABLE
                                    }
                                    val rows = rs.getObject(3)?.toString()?.toLongOrNull()
                                    tables.add(TableInfo(schema = targetSchema, name = name, type = type, rowCount = rows))
                                }
                            }
                        }
                    }
                }
                DatabaseType.MSSQL -> {
                    val targetSchema = schema ?: "dbo"
                    val sql = "SELECT TABLE_NAME, TABLE_TYPE FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = ? ORDER BY TABLE_TYPE, TABLE_NAME"
                    conn.prepareStatement(sql).use { ps ->
                        ps.setString(1, targetSchema)
                        ps.executeQuery().use { rs ->
                            while (rs.next()) {
                                val name = rs.getString(1)
                                val type = if (rs.getString(2).contains("VIEW", true)) TableType.VIEW else TableType.TABLE
                                tables.add(TableInfo(schema = targetSchema, name = name, type = type))
                            }
                        }
                    }
                }
                DatabaseType.SQLITE, DatabaseType.REDIS -> Unit
            }
            tables
            }
        }
    }

    override suspend fun getTableColumns(schema: String?, table: String): Result<List<ColumnInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                withReadRetry { conn ->
                val meta = conn.metaData
                val catalog = when (config.type) {
                    DatabaseType.POSTGRESQL -> null
                    DatabaseType.MSSQL -> config.database.ifBlank { conn.catalog }
                    else -> schema ?: conn.catalog
                }
                val schemaPattern = when (config.type) {
                    DatabaseType.POSTGRESQL -> schema ?: "public"
                    DatabaseType.MSSQL -> schema ?: "dbo"
                    else -> null
                }
                val escapedSchema = schemaPattern?.let { escapeLike(meta, it) }
                val escapedTable = escapeLike(meta, table)

                val pkSet = mutableSetOf<String>()
                runCatching {
                    meta.getPrimaryKeys(catalog, schemaPattern, table).use { rs ->
                        while (rs.next()) {
                            if (!matchesExactTable(rs, table, schemaPattern)) continue
                            pkSet.add(rs.getString("COLUMN_NAME"))
                        }
                    }
                }

                val fkMap = mutableMapOf<String, String>()
                runCatching {
                    meta.getImportedKeys(catalog, schemaPattern, table).use { rs ->
                        while (rs.next()) {
                            if (!matchesExactTable(rs, table, schemaPattern, tableCol = "FKTABLE_NAME", schemaCol = "FKTABLE_SCHEM")) continue
                            val fkCol = rs.getString("FKCOLUMN_NAME")
                            val pkTable = rs.getString("PKTABLE_NAME")
                            val pkCol = rs.getString("PKCOLUMN_NAME")
                            if (fkCol != null && pkTable != null && pkCol != null) {
                                fkMap[fkCol] = "$pkTable($pkCol)"
                            }
                        }
                    }
                }

                val cols = mutableListOf<ColumnInfo>()
                meta.getColumns(catalog, escapedSchema, escapedTable, "%").use { rs ->
                    while (rs.next()) {
                        if (!matchesExactTable(rs, table, schemaPattern)) continue
                        val colName = rs.getString("COLUMN_NAME")
                        val typeName = rs.getString("TYPE_NAME") ?: "UNKNOWN"
                        val size = rs.getInt("COLUMN_SIZE")
                        val displayType = if (size > 0 && typeName.uppercase() in setOf("VARCHAR", "CHAR", "CHARACTER VARYING")) {
                            "$typeName($size)"
                        } else {
                            typeName
                        }
                        val nullable = rs.getInt("NULLABLE") != 0
                        val defVal = rs.getString("COLUMN_DEF")
                        val isAutoInc = runCatching { rs.getString("IS_AUTOINCREMENT") }.getOrNull()
                            .equals("YES", ignoreCase = true)
                        val isGen = runCatching { rs.getString("IS_GENERATEDCOLUMN") }.getOrNull()
                            .equals("YES", ignoreCase = true)
                        cols.add(
                            ColumnInfo(
                                name = colName,
                                dataType = displayType,
                                nullable = nullable,
                                isPrimaryKey = colName in pkSet,
                                defaultValue = defVal,
                                foreignKeyRef = fkMap[colName],
                                isAutoIncrement = isAutoInc,
                                isGenerated = isGen
                            )
                        )
                    }
                }
                if (cols.isEmpty() && (config.type == DatabaseType.MYSQL || config.type == DatabaseType.MARIADB)) {
                    runCatching {
                        conn.createStatement().use { st ->
                            st.executeQuery("SHOW FULL COLUMNS FROM ${qualifiedTable(schema, table)}").use { rs ->
                                while (rs.next()) {
                                    val field = rs.getString("Field") ?: continue
                                    val type = rs.getString("Type") ?: "UNKNOWN"
                                    val isNull = rs.getString("Null").equals("YES", ignoreCase = true)
                                    val isPk = rs.getString("Key").equals("PRI", ignoreCase = true)
                                    val defVal = rs.getString("Default")
                                    val extra = runCatching { rs.getString("Extra") }.getOrNull().orEmpty()
                                    val isAutoInc = extra.contains("auto_increment", ignoreCase = true)
                                    val isGen = extra.contains("generated", ignoreCase = true)
                                    cols.add(
                                        ColumnInfo(
                                            name = field,
                                            dataType = type,
                                            nullable = isNull,
                                            isPrimaryKey = isPk,
                                            defaultValue = defVal,
                                            foreignKeyRef = fkMap[field],
                                            isAutoIncrement = isAutoInc,
                                            isGenerated = isGen
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                cols
                }
            }
        }

    override suspend fun getTableIndexes(schema: String?, table: String): Result<List<IndexInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                withReadRetry { conn ->
                    val meta = conn.metaData
                    val catalog = when (config.type) {
                        DatabaseType.POSTGRESQL -> null
                        DatabaseType.MSSQL -> config.database.ifBlank { conn.catalog }
                        else -> schema ?: conn.catalog
                    }
                    val schemaPattern = when (config.type) {
                        DatabaseType.POSTGRESQL -> schema ?: "public"
                        DatabaseType.MSSQL -> schema ?: "dbo"
                        else -> null
                    }

                    val grouped = linkedMapOf<String, Pair<Boolean, MutableList<String>>>()
                    meta.getIndexInfo(catalog, schemaPattern, table, false, true).use { rs ->
                        while (rs.next()) {
                            if (!matchesExactTable(rs, table, schemaPattern)) continue
                            val idxName = rs.getString("INDEX_NAME") ?: continue
                            val colName = rs.getString("COLUMN_NAME") ?: continue
                            val unique = !rs.getBoolean("NON_UNIQUE")
                            val entry = grouped.getOrPut(idxName) { unique to mutableListOf() }
                            entry.second.add(colName)
                        }
                    }
                    grouped.map { (name, pair) -> IndexInfo(name = name, columns = pair.second, unique = pair.first) }
                }
            }
        }

    override suspend fun getTableDdl(schema: String?, table: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                when (config.type) {
                    DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                        withReadRetry { conn ->
                            conn.createStatement().use { st ->
                                st.executeQuery("SHOW CREATE TABLE ${qualifiedTable(schema, table)}").use { rs ->
                                    if (rs.next()) rs.getString(2) + ";" else "-- DDL недоступен"
                                }
                            }
                        }
                    }
                    DatabaseType.POSTGRESQL, DatabaseType.MSSQL -> {
                        val cols = getTableColumns(schema, table).getOrThrow()
                        val lines = cols.map { col ->
                            val nn = if (!col.nullable) " NOT NULL" else ""
                            val def = if (!col.defaultValue.isNullOrBlank()) " DEFAULT ${col.defaultValue}" else ""
                            "    ${quote(col.name)} ${col.dataType}$nn$def"
                        }.toMutableList()
                        val pks = cols.filter { it.isPrimaryKey }.map { quote(it.name) }
                        if (pks.isNotEmpty()) {
                            lines.add("    PRIMARY KEY (${pks.joinToString(", ")})")
                        }
                        "CREATE TABLE ${qualifiedTable(schema, table)} (\n${lines.joinToString(",\n")}\n);"
                    }
                    DatabaseType.SQLITE, DatabaseType.REDIS -> "-- N/A"
                }
            }
        }

    override suspend fun getTableUndoSafety(schema: String?, table: String): Result<TableUndoSafety> =
        withContext(Dispatchers.IO) {
            runCatching {
                withReadRetry { conn ->
                    val meta = conn.metaData
                    val catalog = when (config.type) {
                        DatabaseType.POSTGRESQL -> null
                        DatabaseType.MSSQL -> config.database.ifBlank { conn.catalog }
                        else -> schema ?: conn.catalog
                    }
                    val schemaPattern = when (config.type) {
                        DatabaseType.POSTGRESQL -> schema ?: "public"
                        DatabaseType.MSSQL -> schema ?: "dbo"
                        else -> null
                    }
                    val escapedSchema = schemaPattern?.let { escapeLike(meta, it) }
                    val escapedTable = escapeLike(meta, table)
                    val warnings = mutableListOf<String>()

                    // 1. Primary key presence
                    var hasPk = false
                    runCatching {
                        meta.getPrimaryKeys(catalog, schemaPattern, table).use { rs ->
                            while (rs.next()) {
                                if (matchesExactTable(rs, table, schemaPattern)) {
                                    hasPk = true
                                    break
                                }
                            }
                        }
                    }

                    // 2. ON DELETE CASCADE foreign keys referencing this table
                    var hasCascadeOrTriggers = false
                    runCatching {
                        meta.getExportedKeys(catalog, schemaPattern, table).use { rs ->
                            while (rs.next()) {
                                if (!matchesExactTable(rs, table, schemaPattern, tableCol = "PKTABLE_NAME", schemaCol = "PKTABLE_SCHEM")) continue
                                val deleteRule = rs.getShort("DELETE_RULE").toInt()
                                if (deleteRule == DatabaseMetaData.importedKeyCascade) {
                                    hasCascadeOrTriggers = true
                                    val fkTable = rs.getString("FKTABLE_NAME").orEmpty()
                                    warnings.add("Таблица «$fkTable» ссылается через ON DELETE CASCADE")
                                }
                            }
                        }
                    }

                    // 3. Triggers on this table
                    runCatching {
                        when (config.type) {
                            DatabaseType.POSTGRESQL -> {
                                val sql = "SELECT COUNT(*) FROM information_schema.triggers WHERE event_object_schema = ? AND event_object_table = ?"
                                conn.prepareStatement(sql).use { ps ->
                                    ps.setString(1, schema ?: "public")
                                    ps.setString(2, table)
                                    ps.executeQuery().use { rs ->
                                        if (rs.next() && rs.getInt(1) > 0) {
                                            hasCascadeOrTriggers = true
                                            warnings.add("Таблица содержит триггеры — откат (Undo) может быть неполным")
                                        }
                                    }
                                }
                            }
                            DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                                val targetDb = schema?.takeIf { it.isNotBlank() } ?: config.database.takeIf { it.isNotBlank() } ?: conn.catalog
                                if (!targetDb.isNullOrBlank()) {
                                    val sql = "SELECT COUNT(*) FROM information_schema.triggers WHERE event_object_schema = ? AND event_object_table = ?"
                                    conn.prepareStatement(sql).use { ps ->
                                        ps.setString(1, targetDb)
                                        ps.setString(2, table)
                                        ps.executeQuery().use { rs ->
                                            if (rs.next() && rs.getInt(1) > 0) {
                                                hasCascadeOrTriggers = true
                                                warnings.add("Таблица содержит триггеры — откат (Undo) может быть неполным")
                                            }
                                        }
                                    }
                                }
                            }
                            DatabaseType.MSSQL -> {
                                val sql = "SELECT COUNT(*) FROM sys.triggers t JOIN sys.tables tb ON t.parent_id = tb.object_id JOIN sys.schemas s ON tb.schema_id = s.schema_id WHERE s.name = ? AND tb.name = ?"
                                conn.prepareStatement(sql).use { ps ->
                                    ps.setString(1, schema ?: "dbo")
                                    ps.setString(2, table)
                                    ps.executeQuery().use { rs ->
                                        if (rs.next() && rs.getInt(1) > 0) {
                                            hasCascadeOrTriggers = true
                                            warnings.add("Таблица содержит триггеры — откат (Undo) может быть неполным")
                                        }
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }

                    // 4. GENERATED / IDENTITY / AUTO_INCREMENT and BLOB / BYTEA / BINARY columns
                    var hasGeneratedOrAutoInc = false
                    var hasBlob = false
                    runCatching {
                        meta.getColumns(catalog, escapedSchema, escapedTable, "%").use { rs ->
                            while (rs.next()) {
                                if (!matchesExactTable(rs, table, schemaPattern)) continue
                                val typeName = rs.getString("TYPE_NAME").orEmpty().uppercase(Locale.ROOT)
                                if (typeName.contains("BLOB") ||
                                    typeName.contains("BYTEA") ||
                                    typeName.contains("BINARY") ||
                                    typeName.contains("IMAGE")
                                ) {
                                    hasBlob = true
                                }
                                val isAutoInc = runCatching { rs.getString("IS_AUTOINCREMENT") }.getOrNull()
                                val isGen = runCatching { rs.getString("IS_GENERATEDCOLUMN") }.getOrNull()
                                if (isAutoInc.equals("YES", ignoreCase = true) ||
                                    isGen.equals("YES", ignoreCase = true)
                                ) {
                                    hasGeneratedOrAutoInc = true
                                }
                            }
                        }
                    }

                    if (!hasPk) warnings.add("Отсутствует первичный ключ (PRIMARY KEY)")
                    if (hasBlob) warnings.add("Таблица содержит BLOB/BYTEA/BINARY колонки (не восстанавливаются при Undo)")
                    if (hasGeneratedOrAutoInc) warnings.add("Таблица содержит GENERATED / IDENTITY / AUTO_INCREMENT колонки")

                    TableUndoSafety(
                        hasPrimaryKey = hasPk,
                        hasCascadeDeleteOrTriggers = hasCascadeOrTriggers,
                        hasGeneratedOrAutoIncrement = hasGeneratedOrAutoInc,
                        hasBlobColumns = hasBlob,
                        warnings = warnings.distinct()
                    )
                }
            }
        }

    override suspend fun getTableData(
        schema: String?,
        table: String,
        limit: Int,
        offset: Int,
        orderBy: String?,
        ascending: Boolean,
        filterWhere: String?,
        searchQuery: String?,
        searchColumns: List<String>,
        searchOperator: SearchOperator
    ): Result<QueryResult> = withContext(Dispatchers.IO) {
        runCatching {
            withReadRetry { conn ->
                val qualified = qualifiedTable(schema, table)
                val whereParts = mutableListOf<String>()
                val bindArgs = mutableListOf<String>()

                if (!filterWhere.isNullOrBlank()) {
                    whereParts.add("(${filterWhere.trim()})")
                }

                val trimmedSearch = searchQuery?.trim().orEmpty()
                if (trimmedSearch.isNotEmpty() && searchColumns.isNotEmpty()) {
                    val orExpr = searchColumns.joinToString(" OR ") { col ->
                        when (searchOperator) {
                            SearchOperator.CONTAINS -> {
                                bindArgs.add("%$trimmedSearch%")
                                when (config.type) {
                                    DatabaseType.POSTGRESQL -> "CAST(${quote(col)} AS TEXT) ILIKE ?"
                                    DatabaseType.MSSQL -> "CAST(${quote(col)} AS NVARCHAR(MAX)) LIKE ?"
                                    else -> "LOWER(CAST(${quote(col)} AS CHAR)) LIKE LOWER(?)"
                                }
                            }
                            SearchOperator.EQUALS -> {
                                bindArgs.add(trimmedSearch)
                                when (config.type) {
                                    DatabaseType.POSTGRESQL -> "CAST(${quote(col)} AS TEXT) = ?"
                                    DatabaseType.MSSQL -> "CAST(${quote(col)} AS NVARCHAR(MAX)) = ?"
                                    else -> "CAST(${quote(col)} AS CHAR) = ?"
                                }
                            }
                            SearchOperator.STARTS_WITH -> {
                                bindArgs.add("$trimmedSearch%")
                                when (config.type) {
                                    DatabaseType.POSTGRESQL -> "CAST(${quote(col)} AS TEXT) ILIKE ?"
                                    DatabaseType.MSSQL -> "CAST(${quote(col)} AS NVARCHAR(MAX)) LIKE ?"
                                    else -> "LOWER(CAST(${quote(col)} AS CHAR)) LIKE LOWER(?)"
                                }
                            }
                        }
                    }
                    whereParts.add("($orExpr)")
                }

                val whereSql = if (whereParts.isNotEmpty()) " WHERE ${whereParts.joinToString(" AND ")}" else ""

                val totalCount = if (whereSql.isNotEmpty()) {
                    runCatching {
                        conn.prepareStatement("SELECT COUNT(*) FROM $qualified$whereSql").use { ps ->
                            bindArgs.forEachIndexed { idx, arg -> ps.setString(idx + 1, arg) }
                            ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
                        }
                    }.getOrNull()
                } else null

                val sb = if (config.type == DatabaseType.MSSQL) {
                    val orderClause = if (!orderBy.isNullOrBlank()) {
                        " ORDER BY ${quote(orderBy)} ${if (ascending) "ASC" else "DESC"}"
                    } else {
                        " ORDER BY (SELECT NULL)"
                    }
                    StringBuilder("SELECT * FROM $qualified")
                        .append(whereSql)
                        .append(orderClause)
                        .append(" OFFSET ").append(offset).append(" ROWS FETCH NEXT ").append(limit).append(" ROWS ONLY")
                } else {
                    StringBuilder("SELECT * FROM $qualified").append(whereSql).apply {
                        if (!orderBy.isNullOrBlank()) {
                            append(" ORDER BY ").append(quote(orderBy)).append(if (ascending) " ASC" else " DESC")
                        }
                        append(" LIMIT ").append(limit).append(" OFFSET ").append(offset)
                    }
                }

                val start = System.currentTimeMillis()
                conn.prepareStatement(sb.toString()).use { ps ->
                    ps.maxRows = limit
                    ps.queryTimeout = queryTimeoutSec
                    bindArgs.forEachIndexed { idx, arg -> ps.setString(idx + 1, arg) }
                    ps.executeQuery().use { rs ->
                        val elapsed = System.currentTimeMillis() - start
                        readResultSet(rs, elapsed, maxRowsLimit = null).copy(totalCount = totalCount)
                    }
                }
            }
        }
    }

    override suspend fun executeQuery(
        sql: String,
        operationId: String?,
        maxRows: Int
    ): Result<QueryResult> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = sql.trim()
            if (trimmed.isEmpty()) {
                return@runCatching QueryResult(
                    columns = emptyList(),
                    rows = emptyList(),
                    isTabular = false,
                    message = "Пустой запрос"
                )
            }
            val isWrite = DataImporter.isWriteSql(trimmed)
            if (config.readOnly && isWrite) {
                throw SecurityException("Режим только для чтения (Read-Only): изменение данных (включая EXPLAIN ANALYZE) запрещено.")
            }
            val effectiveMaxRows = if (maxRows > 0) maxRows else sqlMaxRows
            val runner: ((Connection) -> QueryResult) -> QueryResult = if (isWrite) ::withWriteConnection else ::withReadRetry
            runner { conn ->
                val start = System.currentTimeMillis()
                conn.createStatement().use { st ->
                    activeOperationId = operationId
                    activeStatement = st
                    try {
                        st.maxRows = effectiveMaxRows + 1
                        st.queryTimeout = queryTimeoutSec
                        val hasResultSet = st.execute(trimmed)
                        val elapsed = System.currentTimeMillis() - start
                        if (hasResultSet) {
                            st.resultSet.use { rs ->
                                readResultSet(rs, elapsed, maxRowsLimit = effectiveMaxRows)
                            }
                        } else {
                            val count = st.updateCount.coerceAtLeast(0)
                            QueryResult(
                                columns = emptyList(),
                                rows = emptyList(),
                                affectedRows = count,
                                executionTimeMs = elapsed,
                                isTabular = false,
                                message = if (count > 0) "Успешно. Затронуто строк: $count" else "Команда выполнена успешно"
                            )
                        }
                    } finally {
                        if (activeStatement === st) {
                            activeStatement = null
                            activeOperationId = null
                        }
                    }
                }
            }
        }
    }

    private fun readResultSet(rs: ResultSet, elapsedMs: Long, maxRowsLimit: Int? = null): QueryResult {
        val meta = rs.metaData
        val colCount = meta.columnCount
        val cols = (1..colCount).map { idx ->
            runCatching { meta.getColumnLabel(idx).ifBlank { meta.getColumnName(idx) } }.getOrDefault("col_$idx")
        }
        val colTypes = (1..colCount).map { idx ->
            runCatching { meta.getColumnTypeName(idx) ?: "" }.getOrDefault("")
        }
        val binaryCols = mutableSetOf<Int>()
        for (idx in 1..colCount) {
            val sqlType = runCatching { meta.getColumnType(idx) }.getOrDefault(Types.OTHER)
            val typeName = colTypes[idx - 1].uppercase(Locale.ROOT)
            if (sqlType == Types.BLOB ||
                sqlType == Types.BINARY ||
                sqlType == Types.VARBINARY ||
                sqlType == Types.LONGVARBINARY ||
                typeName.contains("BLOB") ||
                typeName.contains("BINARY") ||
                typeName.contains("BYTEA") ||
                typeName.contains("IMAGE")
            ) {
                binaryCols.add(idx - 1)
            }
        }

        val rows = mutableListOf<List<String?>>()
        var truncated = false
        while (rs.next()) {
            if (maxRowsLimit != null && rows.size >= maxRowsLimit) {
                truncated = true
                break
            }
            val row = ArrayList<String?>(colCount)
            for (i in 1..colCount) {
                val value = runCatching {
                    val obj = rs.getObject(i)
                    when {
                        obj == null -> null
                        obj is ByteArray -> {
                            binaryCols.add(i - 1)
                            "<BLOB ${obj.size} bytes>"
                        }
                        obj is java.sql.Blob -> {
                            binaryCols.add(i - 1)
                            "<BLOB ${obj.length()} bytes>"
                        }
                        else -> obj.toString()
                    }
                }.getOrElse {
                    runCatching { rs.getString(i) }.getOrNull()
                }
                row.add(value)
            }
            rows.add(row)
        }
        return QueryResult(
            columns = cols,
            columnTypes = colTypes,
            rows = rows,
            affectedRows = rows.size,
            executionTimeMs = elapsedMs,
            isTabular = true,
            message = if (truncated) "Показаны первые ${rows.size} строк (усечено)" else "Найдено строк: ${rows.size}",
            truncated = truncated,
            binaryColumnIndices = binaryCols.toSet()
        )
    }

    override suspend fun explainQuery(sql: String): Result<QueryResult> {
        return executeQuery("EXPLAIN ${sql.trim().trimEnd(';')}")
    }

    override fun cancelCurrentQuery(operationId: String?) {
        if (operationId == null || operationId == activeOperationId) {
            runCatching { activeStatement?.cancel() }
        }
    }

    override suspend fun getColumnStats(schema: String?, table: String, column: String): Result<ColumnStats> =
        withContext(Dispatchers.IO) {
            runCatching {
                withReadRetry { conn ->
                    val qCol = quote(column)
                    val qTbl = qualifiedTable(schema, table)
                    val baseSql = "SELECT COUNT(*), COUNT($qCol), COUNT(DISTINCT $qCol), MIN($qCol), MAX($qCol) FROM $qTbl"
                    var total = 0L
                    var nonNull = 0L
                    var distinct = 0L
                    var minV: String? = null
                    var maxV: String? = null
                    conn.createStatement().use { st ->
                        st.executeQuery(baseSql).use { rs ->
                            if (rs.next()) {
                                total = rs.getLong(1)
                                nonNull = rs.getLong(2)
                                distinct = rs.getLong(3)
                                minV = rs.getObject(4)?.toString()
                                maxV = rs.getObject(5)?.toString()
                            }
                        }
                    }
                    val avgV = runCatching {
                        conn.createStatement().use { st ->
                            st.executeQuery("SELECT AVG($qCol) FROM $qTbl").use { rs ->
                                if (rs.next()) rs.getObject(1)?.toString() else null
                            }
                        }
                    }.getOrNull()
                    ColumnStats(
                        columnName = column,
                        totalRows = total,
                        nonNullRows = nonNull,
                        nullRows = (total - nonNull).coerceAtLeast(0),
                        distinctValues = distinct,
                        minValue = minV,
                        maxValue = maxV,
                        avgValue = avgV
                    )
                }
            }
        }

    override suspend fun getServerMonitorData(): Result<ServerMonitorData> = withContext(Dispatchers.IO) {
        runCatching {
            withReadRetry { conn ->
                val meta = conn.metaData
                val serverInfo = "${meta.databaseProductName} ${meta.databaseProductVersion}"
                val processes = mutableListOf<ServerProcessInfo>()
                val largestTables = mutableListOf<TableSizeInfo>()
                var totalSizeMb: Double? = null

                when (config.type) {
                    DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                        runCatching {
                            conn.createStatement().use { st ->
                                st.executeQuery("SHOW FULL PROCESSLIST").use { rs ->
                                    while (rs.next()) {
                                        processes.add(
                                            ServerProcessInfo(
                                                id = rs.getObject("Id")?.toString().orEmpty(),
                                                user = rs.getObject("User")?.toString().orEmpty(),
                                                host = rs.getObject("Host")?.toString().orEmpty(),
                                                db = rs.getObject("db")?.toString().orEmpty(),
                                                state = rs.getObject("Command")?.toString().orEmpty(),
                                                timeSec = rs.getObject("Time")?.toString().orEmpty(),
                                                query = rs.getObject("Info")?.toString().orEmpty()
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        runCatching {
                            val sizeSql = """
                                SELECT table_schema, table_name,
                                       ROUND((data_length + index_length) / 1048576, 2) AS size_mb,
                                       table_rows
                                FROM information_schema.tables
                                WHERE table_schema NOT IN ('information_schema','mysql','performance_schema','sys')
                                ORDER BY (data_length + index_length) DESC
                                LIMIT 25
                            """.trimIndent()
                            var sum = 0.0
                            conn.createStatement().use { st ->
                                st.executeQuery(sizeSql).use { rs ->
                                    while (rs.next()) {
                                        val sz = rs.getDouble(3)
                                        sum += sz
                                        largestTables.add(
                                            TableSizeInfo(
                                                tableName = "${rs.getString(1)}.${rs.getString(2)}",
                                                sizeMb = sz,
                                                rowCount = rs.getObject(4)?.toString()?.toLongOrNull()
                                            )
                                        )
                                    }
                                }
                            }
                            totalSizeMb = sum
                        }
                    }
                    DatabaseType.POSTGRESQL -> {
                        runCatching {
                            val procSql = "SELECT pid, usename, COALESCE(client_addr::text,'local'), datname, COALESCE(state,''), COALESCE(EXTRACT(EPOCH FROM (now()-query_start))::int,0), COALESCE(query,'') FROM pg_stat_activity ORDER BY query_start DESC LIMIT 50"
                            conn.createStatement().use { st ->
                                st.executeQuery(procSql).use { rs ->
                                    while (rs.next()) {
                                        processes.add(
                                            ServerProcessInfo(
                                                id = rs.getString(1).orEmpty(),
                                                user = rs.getString(2).orEmpty(),
                                                host = rs.getString(3).orEmpty(),
                                                db = rs.getString(4).orEmpty(),
                                                state = rs.getString(5).orEmpty(),
                                                timeSec = rs.getString(6).orEmpty(),
                                                query = rs.getString(7).orEmpty()
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        runCatching {
                            conn.createStatement().use { st ->
                                st.executeQuery("SELECT pg_database_size(current_database()) / 1048576.0").use { rs ->
                                    if (rs.next()) totalSizeMb = rs.getDouble(1)
                                }
                            }
                            val tblSql = """
                                SELECT schemaname || '.' || relname,
                                       ROUND(pg_total_relation_size(relid) / 1048576.0, 2),
                                       n_live_tup
                                FROM pg_stat_user_tables
                                ORDER BY pg_total_relation_size(relid) DESC
                                LIMIT 25
                            """.trimIndent()
                            conn.createStatement().use { st ->
                                st.executeQuery(tblSql).use { rs ->
                                    while (rs.next()) {
                                        largestTables.add(
                                            TableSizeInfo(rs.getString(1), rs.getDouble(2), rs.getLong(3))
                                        )
                                    }
                                }
                            }
                        }
                    }
                    DatabaseType.MSSQL -> {
                        runCatching {
                            val procSql = "SELECT session_id, login_name, COALESCE(host_name,''), DB_NAME(database_id), status, total_elapsed_time/1000, '' FROM sys.dm_exec_sessions WHERE is_user_process = 1"
                            conn.createStatement().use { st ->
                                st.executeQuery(procSql).use { rs ->
                                    while (rs.next()) {
                                        processes.add(
                                            ServerProcessInfo(
                                                id = rs.getString(1).orEmpty(),
                                                user = rs.getString(2).orEmpty(),
                                                host = rs.getString(3).orEmpty(),
                                                db = rs.getString(4).orEmpty(),
                                                state = rs.getString(5).orEmpty(),
                                                timeSec = rs.getString(6).orEmpty(),
                                                query = rs.getString(7).orEmpty()
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                    else -> Unit
                }
                ServerMonitorData(serverInfo, totalSizeMb, processes, largestTables)
            }
        }
    }

    override suspend fun killProcess(processId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val numericId = processId.trim().toLongOrNull() ?: error("Некорректный ID процесса: $processId")
            withWriteConnection { conn ->
                val sql = when (config.type) {
                    DatabaseType.MYSQL, DatabaseType.MARIADB -> "KILL $numericId"
                    DatabaseType.POSTGRESQL -> "SELECT pg_terminate_backend($numericId)"
                    DatabaseType.MSSQL -> "KILL $numericId"
                    else -> error("Не поддерживается")
                }
                conn.createStatement().use { st -> st.execute(sql) }
            }
            Unit
        }
    }

    override suspend fun updateCell(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        column: String,
        newValue: String?
    ): Result<Int> = updateRow(schema, table, pkValues, mapOf(column to newValue))

    override suspend fun updateRow(
        schema: String?,
        table: String,
        primaryKeys: Map<String, String?>,
        updates: Map<String, String?>
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            if (updates.isEmpty()) return@runCatching 0
            withWriteConnection { conn ->
                val usableKeys = primaryKeys.filterValues { it == null || !it.startsWith("<BLOB ") }
                require(usableKeys.isNotEmpty()) { "Невозможно обновить строку без первичного ключа" }

                val setParts = mutableListOf<String>()
                val whereParts = mutableListOf<String>()
                val args = mutableListOf<String?>()

                updates.forEach { (col, v) ->
                    setParts.add("${quote(col)} = ?")
                    args.add(v)
                }
                usableKeys.forEach { (k, v) ->
                    if (v == null) {
                        whereParts.add("${quote(k)} IS NULL")
                    } else {
                        whereParts.add("${quote(k)} = ?")
                        args.add(v)
                    }
                }

                val sql = "UPDATE ${qualifiedTable(schema, table)} SET ${setParts.joinToString(", ")} WHERE ${whereParts.joinToString(" AND ")}"
                executeSingleRowWrite(conn) {
                    conn.prepareStatement(sql).use { ps ->
                        args.forEachIndexed { idx, value ->
                            if (value == null) {
                                runCatching { ps.setNull(idx + 1, Types.NULL) }
                                    .onFailure { ps.setNull(idx + 1, Types.VARCHAR) }
                            } else {
                                ps.setString(idx + 1, value)
                            }
                        }
                        ps.executeUpdate()
                    }
                }
            }
        }
    }

    override suspend fun insertRow(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<Int> = insertRowReturningKeys(schema, table, values).map { it.affectedRows }

    override suspend fun insertRowReturningKeys(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<InsertResult> = withContext(Dispatchers.IO) {
        runCatching {
            withWriteConnection { conn ->
                val cols = values.keys.toList()
                val sql = if (cols.isEmpty()) {
                    if (config.type == DatabaseType.MYSQL || config.type == DatabaseType.MARIADB) {
                        "INSERT INTO ${qualifiedTable(schema, table)} () VALUES ()"
                    } else {
                        "INSERT INTO ${qualifiedTable(schema, table)} DEFAULT VALUES"
                    }
                } else {
                    val colList = cols.joinToString(", ") { quote(it) }
                    val placeholders = cols.joinToString(", ") { "?" }
                    "INSERT INTO ${qualifiedTable(schema, table)} ($colList) VALUES ($placeholders)"
                }

                val pkCols = mutableListOf<String>()
                runCatching {
                    val meta = conn.metaData
                    val catalog = when (config.type) {
                        DatabaseType.POSTGRESQL -> null
                        DatabaseType.MSSQL -> config.database.ifBlank { conn.catalog }
                        else -> schema ?: conn.catalog
                    }
                    val schemaPattern = when (config.type) {
                        DatabaseType.POSTGRESQL -> schema ?: "public"
                        DatabaseType.MSSQL -> schema ?: "dbo"
                        else -> null
                    }
                    meta.getPrimaryKeys(catalog, schemaPattern, table).use { rs ->
                        while (rs.next()) {
                            if (!matchesExactTable(rs, table, schemaPattern)) continue
                            rs.getString("COLUMN_NAME")?.let { pkCols.add(it) }
                        }
                    }
                }

                val ps = if (pkCols.isNotEmpty()) {
                    runCatching { conn.prepareStatement(sql, pkCols.toTypedArray()) }
                        .getOrElse { conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS) }
                } else {
                    conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)
                }

                ps.use { stmt ->
                    cols.forEachIndexed { idx, col ->
                        val v = values[col]
                        if (v == null) {
                            runCatching { stmt.setNull(idx + 1, Types.NULL) }
                                .onFailure { stmt.setNull(idx + 1, Types.VARCHAR) }
                        } else {
                            stmt.setString(idx + 1, v)
                        }
                    }
                    val affected = stmt.executeUpdate()
                    val generated = linkedMapOf<String, String?>()
                    runCatching {
                        stmt.generatedKeys?.use { rs ->
                            val rsMeta = rs.metaData
                            val colCount = rsMeta.columnCount
                            if (rs.next()) {
                                for (i in 1..colCount) {
                                    val label = runCatching {
                                        rsMeta.getColumnLabel(i).ifBlank { rsMeta.getColumnName(i) }
                                    }.getOrDefault("key_$i")
                                    generated[label] = rs.getObject(i)?.toString()
                                }
                                if (pkCols.size == 1 && pkCols[0] !in generated && generated.size == 1) {
                                    generated[pkCols[0]] = generated.values.first()
                                }
                            }
                        }
                    }
                    InsertResult(affectedRows = affected, generatedKeys = generated)
                }
            }
        }
    }

    override suspend fun deleteRow(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            withWriteConnection { conn ->
                val usableKeys = pkValues.filterValues { it == null || !it.startsWith("<BLOB ") }
                require(usableKeys.isNotEmpty()) { "Невозможно удалить строку без первичного ключа" }
                val whereParts = mutableListOf<String>()
                val args = mutableListOf<String>()
                usableKeys.forEach { (k, v) ->
                    if (v == null) {
                        whereParts.add("${quote(k)} IS NULL")
                    } else {
                        whereParts.add("${quote(k)} = ?")
                        args.add(v)
                    }
                }
                val sql = "DELETE FROM ${qualifiedTable(schema, table)} WHERE ${whereParts.joinToString(" AND ")}"
                executeSingleRowWrite(conn) {
                    conn.prepareStatement(sql).use { ps ->
                        args.forEachIndexed { idx, value -> ps.setString(idx + 1, value) }
                        ps.executeUpdate()
                    }
                }
            }
        }
    }
}
