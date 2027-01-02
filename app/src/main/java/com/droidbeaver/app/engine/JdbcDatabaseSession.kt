package com.droidbeaver.app.engine

import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.NetworkDiagnostics
import com.droidbeaver.app.data.SqlLexer
import com.droidbeaver.app.data.SqlTokenType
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.sql.Blob
import java.sql.Clob
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.ResultSet
import java.sql.SQLXML
import java.sql.Statement
import java.sql.Types
import java.util.Locale
import java.util.Properties
import java.util.concurrent.atomic.AtomicReference

class JdbcDatabaseSession(
    override val config: ConnectionConfig,
    private val knownHostStore: KnownHostStore? = null
) : DatabaseSession {

    companion object {
        private const val MAX_BINARY_CELL_BYTES = 256 * 1024
        private const val MAX_TOTAL_BINARY_BYTES = 4 * 1024 * 1024
        private const val MAX_TEXT_FALLBACK_BYTES = 2 * 1024 * 1024
        private const val MAX_CLOB_CHARS = 2_000_000
        private const val MAX_MORE_RESULTS_ITERATIONS = 64

        private val NUMERIC_TYPE_REGEX = Regex(
            """\b(TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT|INT2|INT4|INT8|SERIAL|SMALLSERIAL|BIGSERIAL|DECIMAL|NUMERIC|FLOAT|FLOAT4|FLOAT8|DOUBLE|REAL|NUMBER|MONEY|SMALLMONEY)\b"""
        )
        private val TX_OR_SESSION_KEYWORDS = setOf(
            "BEGIN", "START", "COMMIT", "ROLLBACK", "SAVEPOINT", "RELEASE", "USE", "SET"
        )
        private val PG_TEXT_CAST_TYPES = setOf("JSON", "JSONB", "XML", "POINT")

        internal fun decodeUtf8IfPrintable(bytes: ByteArray): String? {
            if (bytes.isEmpty()) return ""
            if (bytes.size > MAX_TEXT_FALLBACK_BYTES) return null
            val decoded = runCatching {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            }.getOrNull() ?: return null
            for (ch in decoded) {
                if (ch == '\u0000' || (ch < ' ' && ch != '\t' && ch != '\n' && ch != '\r') || ch == '\u007F') {
                    return null
                }
            }
            return decoded
        }
    }

    private data class ActiveOp(
        val operationId: String?,
        val statement: Statement
    )

    @Volatile
    private var connection: Connection? = null
    @Volatile
    private var closed = false
    @Volatile
    private var inExplicitTransaction = false
    private val connMutex = Mutex()
    private val stateLock = Any()
    private val sshTunnel = SshTunnelManager(knownHostStore)
    private val activeOp = AtomicReference<ActiveOp?>(null)
    private val cancelScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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

    private fun formatHostForUrl(host: String): String {
        val bare = host.trim().removePrefix("[").removeSuffix("]")
        return if (bare.contains(':')) "[$bare]" else bare
    }

    private fun escapeLike(meta: DatabaseMetaData, value: String): String {
        val esc = runCatching { meta.searchStringEscape }.getOrNull().orEmpty().ifEmpty { "\\" }
        return value
            .replace(esc, "$esc$esc")
            .replace("%", "${esc}%")
            .replace("_", "${esc}_")
    }

    private fun escapeSearchLike(value: String): String =
        value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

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

    private fun fetchOrderedPrimaryKeys(conn: Connection, schema: String?, table: String): List<String> {
        val entries = mutableListOf<Pair<Int, String>>()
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
                    val col = rs.getString("COLUMN_NAME") ?: continue
                    val seq = runCatching { rs.getShort("KEY_SEQ").toInt() }.getOrDefault(entries.size + 1)
                    entries.add(seq to col)
                }
            }
        }
        return entries.sortedBy { it.first }.map { it.second }
    }

    private fun fetchColumnTypeMap(conn: Connection, schema: String?, table: String): Map<String, String> {
        val types = mutableMapOf<String, String>()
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
            val escapedSchema = schemaPattern?.let { escapeLike(meta, it) }
            val escapedTable = escapeLike(meta, table)
            meta.getColumns(catalog, escapedSchema, escapedTable, "%").use { rs ->
                while (rs.next()) {
                    if (!matchesExactTable(rs, table, schemaPattern)) continue
                    val name = rs.getString("COLUMN_NAME") ?: continue
                    val typeName = rs.getString("TYPE_NAME").orEmpty().uppercase(Locale.ROOT)
                    types[name.lowercase(Locale.ROOT)] = typeName
                }
            }
        }
        return types
    }

    private fun formatPgColumnType(rawTypeName: String, size: Int, decimalDigits: Int): String {
        val normalizedBase = if (config.type == DatabaseType.POSTGRESQL && rawTypeName.startsWith("_") && rawTypeName.length > 1) {
            "${rawTypeName.substring(1)}[]"
        } else {
            rawTypeName
        }
        val upperType = normalizedBase.uppercase(Locale.ROOT)
        if (normalizedBase.endsWith("[]")) return normalizedBase
        val hasValidSize = size > 0 && size != Int.MAX_VALUE
        return when {
            hasValidSize && upperType in setOf("NUMERIC", "DECIMAL", "NUMBER") -> {
                if (decimalDigits > 0) "$normalizedBase($size,$decimalDigits)" else "$normalizedBase($size)"
            }
            hasValidSize && upperType in setOf(
                "VARCHAR", "CHAR", "CHARACTER VARYING", "CHARACTER",
                "NVARCHAR", "NCHAR", "VARBINARY", "BINARY", "BPCHAR"
            ) -> "$normalizedBase($size)"
            else -> normalizedBase
        }
    }

    private fun containsTxOrSessionCommand(sql: String): Boolean {
        val tokens = SqlLexer.tokenize(sql, config.type)
        var atStmtStart = true
        for (tok in tokens) {
            when (tok.type) {
                SqlTokenType.WHITESPACE, SqlTokenType.COMMENT, SqlTokenType.LPAREN -> Unit
                SqlTokenType.SEMICOLON -> atStmtStart = true
                SqlTokenType.WORD -> {
                    if (atStmtStart && tok.text(sql).uppercase(Locale.ROOT) in TX_OR_SESSION_KEYWORDS) {
                        return true
                    }
                    atStmtStart = false
                }
                else -> atStmtStart = false
            }
        }
        return false
    }

    private fun updateTxStateAfterQuery(sql: String) {
        val tokens = SqlLexer.tokenize(sql, config.type)
        val stmtWords = mutableListOf<String>()
        fun processStatement() {
            val first = stmtWords.firstOrNull() ?: return
            val second = stmtWords.getOrNull(1)
            when {
                first == "BEGIN" -> inExplicitTransaction = true
                first == "START" && second == "TRANSACTION" -> inExplicitTransaction = true
                first == "COMMIT" -> inExplicitTransaction = false
                first == "ROLLBACK" && second != "TO" -> inExplicitTransaction = false
            }
        }
        for (tok in tokens) {
            when (tok.type) {
                SqlTokenType.SEMICOLON -> {
                    processStatement()
                    stmtWords.clear()
                }
                SqlTokenType.WORD -> if (stmtWords.size < 3) {
                    stmtWords.add(tok.text(sql).uppercase(Locale.ROOT))
                }
                else -> Unit
            }
        }
        processStatement()
    }

    internal fun buildJdbcUrl(effectiveHost: String, effectivePort: Int): String {
        val cleanHost = effectiveHost.trim()
        require(DataImporter.isValidHost(cleanHost)) { "Некорректный хост: $cleanHost" }
        val urlHost = formatHostForUrl(cleanHost)
        val dbName = config.database.trim()
        val sslMode = config.effectiveSslMode()
        return when (config.type) {
            DatabaseType.POSTGRESQL -> {
                val encodedDb = encodeDbName(dbName.ifBlank { "postgres" })
                val base = "jdbc:postgresql://$urlHost:$effectivePort/$encodedDb"
                val ssl = "&sslmode=${sslMode.pgValue}"
                "$base?connectTimeout=$connectTimeoutSec&socketTimeout=$queryTimeoutSec&stringtype=unspecified&charSet=UTF-8$ssl"
            }
            DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                val dbPart = if (dbName.isNotBlank()) "/${encodeDbName(dbName)}" else ""
                val sslParam = "&sslMode=${sslMode.mariaValue}"
                val publicKeyParam = if (
                    sslMode == SslMode.DISABLE &&
                    (config.useSsh || NetworkDiagnostics.isLoopbackOrEmulatorHost(config.host))
                ) {
                    "&allowPublicKeyRetrieval=true"
                } else {
                    ""
                }
                "jdbc:mariadb://$urlHost:$effectivePort$dbPart" +
                    "?permitMysqlScheme=true" +
                    "&connectTimeout=${connectTimeoutSec * 1000}" +
                    "&socketTimeout=${queryTimeoutSec * 1000}" +
                    "&tinyInt1isBit=false" +
                    publicKeyParam +
                    "&sessionVariables=character_set_client=utf8mb4,character_set_results=utf8mb4,character_set_connection=utf8mb4" +
                    sslParam
            }
            DatabaseType.MSSQL -> {
                val sslParam = when (sslMode) {
                    SslMode.DISABLE -> ""
                    SslMode.PREFER -> ";ssl=request"
                    SslMode.REQUIRE -> ";ssl=require"
                    SslMode.VERIFY_CA, SslMode.VERIFY_FULL -> ";ssl=authenticate"
                }
                // Pass databaseName via Properties instead of URL path, and omit charset=UTF-8 for jTDS
                "jdbc:jtds:sqlserver://$urlHost:$effectivePort;loginTimeout=$connectTimeoutSec;socketTimeout=$queryTimeoutSec;sendStringParametersAsUnicode=true$sslParam"
            }
            DatabaseType.SQLITE, DatabaseType.REDIS -> error("Not JDBC")
        }
    }

    private fun openNewConnection(tunnelManager: SshTunnelManager = sshTunnel): Connection {
        require(DataImporter.isValidHost(config.host.trim())) { "Некорректный хост: ${config.host.trim()}" }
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
            if (config.type == DatabaseType.MSSQL && config.database.isNotBlank()) {
                put("databaseName", config.database.trim())
            }
        }
        val url = buildJdbcUrl(effectiveHost, effectivePort)
        val conn = try {
            when (config.type) {
                DatabaseType.POSTGRESQL -> {
                    val driver = org.postgresql.Driver()
                    driver.connect(url, props)
                        ?: throw IllegalStateException("PostgreSQL драйвер не смог установить соединение")
                }
                DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                    val driver = org.mariadb.jdbc.Driver()
                    val c = driver.connect(url, props)
                        ?: throw IllegalStateException("MySQL/MariaDB драйвер не смог установить соединение")
                    runCatching {
                        c.createStatement().use { it.execute("SET NAMES utf8mb4") }
                    }
                    c
                }
                DatabaseType.MSSQL -> {
                    val driver = net.sourceforge.jtds.jdbc.Driver()
                    driver.connect(url, props)
                        ?: throw IllegalStateException("MS SQL драйвер не смог установить соединение")
                }
                DatabaseType.SQLITE, DatabaseType.REDIS -> error("Not JDBC")
            }
        } catch (e: Exception) {
            if (config.useSsh) {
                runCatching { tunnelManager.closeTunnel() }
            }
            throw e
        }
        if (config.readOnly) {
            runCatching { conn.isReadOnly = true }
            when (config.type) {
                DatabaseType.POSTGRESQL -> runCatching {
                    conn.createStatement().use { it.execute("SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY") }
                }
                DatabaseType.MYSQL, DatabaseType.MARIADB -> runCatching {
                    conn.createStatement().use { it.execute("SET SESSION TRANSACTION READ ONLY") }
                }
                else -> Unit
            }
        }
        return conn
    }

    private fun requireConnection(): Connection {
        synchronized(stateLock) {
            if (closed) throw IllegalStateException("Соединение закрыто")
            val current = connection
            if (current != null && !runCatching { current.isClosed }.getOrDefault(true)) {
                return current
            }
        }
        // Open TCP/SSH/JDBC outside stateLock so disconnect() never blocks on a slow handshake
        val opened = openNewConnection()
        synchronized(stateLock) {
            if (closed) {
                runCatching { opened.close() }
                if (config.useSsh) runCatching { sshTunnel.closeTunnel() }
                throw IllegalStateException("Соединение закрыто")
            }
            val existing = connection
            if (existing != null && !runCatching { existing.isClosed }.getOrDefault(true)) {
                runCatching { opened.close() }
                return existing
            }
            connection = opened
            inExplicitTransaction = false
            return opened
        }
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
        val connToClose = synchronized(stateLock) {
            val prev = connection
            connection = null
            inExplicitTransaction = false
            prev
        }
        runCatching { connToClose?.close() }
        runCatching { sshTunnel.closeTunnel() }
    }

    private suspend fun <T> withReadRetry(block: (Connection) -> T): T = connMutex.withLock {
        currentCoroutineContext().ensureActive()
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedException("Операция отменена")
        }
        try {
            block(requireConnection())
        } catch (e: Exception) {
            if (!closed && !inExplicitTransaction && isNetworkDropError(e)) {
                currentCoroutineContext().ensureActive()
                closeConnectionLocked()
                block(requireConnection())
            } else {
                throw e
            }
        }
    }

    private suspend fun <T> withWriteConnection(block: (Connection) -> T): T = connMutex.withLock {
        currentCoroutineContext().ensureActive()
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedException("Операция отменена перед записью")
        }
        try {
            val conn = requireConnection()
            currentCoroutineContext().ensureActive()
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException("Операция отменена перед записью")
            }
            block(conn)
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
        if (!prevAutoCommit && savepoint == null) {
            throw IllegalStateException(
                "Невозможно безопасно выполнить одиночную запись внутри активной транзакции: драйвер не поддерживает SAVEPOINT. Выполните COMMIT или ROLLBACK."
            )
        }
        if (prevAutoCommit) {
            conn.autoCommit = false
        }
        try {
            val affected = block()
            if (affected > 1) {
                if (prevAutoCommit) {
                    runCatching { conn.rollback() }
                } else {
                    runCatching { conn.rollback(savepoint) }
                }
                throw IllegalStateException(
                    "Операция затронула бы $affected строк вместо 1 — отменено. Убедитесь, что у таблицы есть PRIMARY KEY."
                )
            }
            if (prevAutoCommit) {
                conn.commit()
            } else {
                runCatching { conn.releaseSavepoint(savepoint) }
            }
            return affected
        } catch (e: Exception) {
            if (prevAutoCommit) {
                runCatching { conn.rollback() }
            } else {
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
        runSuspendCatching {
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
        runSuspendCatching {
            synchronized(stateLock) {
                closed = false
            }
            requireConnection()
            Unit
        }
    }

    override fun disconnect() {
        val op: ActiveOp?
        val connToClose: Connection?
        synchronized(stateLock) {
            closed = true
            inExplicitTransaction = false
            op = activeOp.getAndSet(null)
            connToClose = connection
            connection = null
        }
        if (op != null) {
            cancelScope.launch { runCatching { op.statement.cancel() } }
        }
        runCatching { connToClose?.close() }
        runCatching { sshTunnel.closeTunnel() }
    }

    override fun isConnected(): Boolean = try {
        val conn = connection
        !closed && conn != null && !conn.isClosed
    } catch (_: Exception) {
        false
    }

    override suspend fun getSchemas(): Result<List<String>> = withContext(Dispatchers.IO) {
        runSuspendCatching {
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
        runSuspendCatching {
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
            runSuspendCatching {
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

                    val pkSet = fetchOrderedPrimaryKeys(conn, schema, table).toSet()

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
                            val rawTypeName = rs.getString("TYPE_NAME") ?: "UNKNOWN"
                            val size = rs.getInt("COLUMN_SIZE")
                            val decimalDigits = runCatching { rs.getInt("DECIMAL_DIGITS") }.getOrDefault(0)
                            val displayType = formatPgColumnType(rawTypeName, size, decimalDigits)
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
                                    isGenerated = isGen,
                                    typeDetails = displayType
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
                                                isGenerated = isGen,
                                                typeDetails = type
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
            runSuspendCatching {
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
            runSuspendCatching {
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
                    DatabaseType.POSTGRESQL -> {
                        val targetSchema = schema ?: "public"
                        val viewDdl = withReadRetry { conn ->
                            var isView = false
                            var def: String? = null
                            runCatching {
                                conn.prepareStatement(
                                    "SELECT table_type FROM information_schema.tables WHERE table_schema = ? AND table_name = ?"
                                ).use { ps ->
                                    ps.setString(1, targetSchema)
                                    ps.setString(2, table)
                                    ps.executeQuery().use { rs ->
                                        if (rs.next()) {
                                            isView = rs.getString(1).orEmpty().contains("VIEW", ignoreCase = true)
                                        }
                                    }
                                }
                            }
                            if (isView) {
                                runCatching {
                                    conn.prepareStatement(
                                        "SELECT view_definition FROM information_schema.views WHERE table_schema = ? AND table_name = ?"
                                    ).use { ps ->
                                        ps.setString(1, targetSchema)
                                        ps.setString(2, table)
                                        ps.executeQuery().use { rs ->
                                            if (rs.next()) def = rs.getString(1)
                                        }
                                    }
                                }
                                if (def.isNullOrBlank()) {
                                    runCatching {
                                        conn.prepareStatement("SELECT pg_get_viewdef(to_regclass(?), true)").use { ps ->
                                            ps.setString(1, qualifiedTable(targetSchema, table))
                                            ps.executeQuery().use { rs ->
                                                if (rs.next()) def = rs.getString(1)
                                            }
                                        }
                                    }
                                }
                                if (!def.isNullOrBlank()) {
                                    "CREATE OR REPLACE VIEW ${qualifiedTable(targetSchema, table)} AS\n${def!!.trim().trimEnd(';')};"
                                } else {
                                    "-- DDL представления недоступен"
                                }
                            } else {
                                null
                            }
                        }
                        if (viewDdl != null) return@runSuspendCatching viewDdl

                        val cols = getTableColumns(schema, table).getOrThrow()
                        val orderedPks = withReadRetry { conn -> fetchOrderedPrimaryKeys(conn, schema, table) }
                        val lines = cols.map { col ->
                            val nn = if (!col.nullable) " NOT NULL" else ""
                            val safeType = if (DataImporter.isValidSqlColumnType(col.dataType)) {
                                col.dataType.trim()
                            } else {
                                "/* unsafe type omitted */"
                            }
                            val rawDef = col.defaultValue?.trim().orEmpty()
                            val def = when {
                                rawDef.isEmpty() -> ""
                                DataImporter.isSafeServerDefaultExpr(rawDef, config.type) -> " DEFAULT $rawDef"
                                else -> " /* unsafe DEFAULT omitted */"
                            }
                            "    ${quote(col.name)} $safeType$nn$def"
                        }.toMutableList()
                        val pks = if (orderedPks.isNotEmpty()) {
                            orderedPks.map { quote(it) }
                        } else {
                            cols.filter { it.isPrimaryKey }.map { quote(it.name) }
                        }
                        if (pks.isNotEmpty()) {
                            lines.add("    PRIMARY KEY (${pks.joinToString(", ")})")
                        }
                        "CREATE TABLE ${qualifiedTable(schema, table)} (\n${lines.joinToString(",\n")}\n);"
                    }
                    DatabaseType.MSSQL -> {
                        val cols = getTableColumns(schema, table).getOrThrow()
                        val orderedPks = withReadRetry { conn -> fetchOrderedPrimaryKeys(conn, schema, table) }
                        val lines = cols.map { col ->
                            val nn = if (!col.nullable) " NOT NULL" else ""
                            val safeType = if (DataImporter.isValidSqlColumnType(col.dataType)) {
                                col.dataType.trim()
                            } else {
                                "/* unsafe type omitted */"
                            }
                            val rawDef = col.defaultValue?.trim().orEmpty()
                            val def = when {
                                rawDef.isEmpty() -> ""
                                DataImporter.isSafeServerDefaultExpr(rawDef, config.type) -> " DEFAULT $rawDef"
                                else -> " /* unsafe DEFAULT omitted */"
                            }
                            "    ${quote(col.name)} $safeType$nn$def"
                        }.toMutableList()
                        val pks = if (orderedPks.isNotEmpty()) {
                            orderedPks.map { quote(it) }
                        } else {
                            cols.filter { it.isPrimaryKey }.map { quote(it.name) }
                        }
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
            runSuspendCatching {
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

                    val hasPk = fetchOrderedPrimaryKeys(conn, schema, table).isNotEmpty()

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
        runSuspendCatching {
            withReadRetry { conn ->
                val safeLimit = limit.coerceAtLeast(1)
                val safeOffset = offset.coerceAtLeast(0)
                val qualified = qualifiedTable(schema, table)
                val whereParts = mutableListOf<String>()
                val bindArgs = mutableListOf<String>()

                if (!filterWhere.isNullOrBlank()) {
                    val trimmedFilter = filterWhere.trim()
                    if (config.readOnly) {
                        val strippedFilter = DataImporter.stripCommentsAndLiterals(trimmedFilter, config.type)
                        if (strippedFilter.contains(';') || DataImporter.isWriteSql(trimmedFilter, config.type)) {
                            throw SecurityException("Режим «Только чтение»: недопустимое выражение в фильтре WHERE")
                        }
                    }
                    // Wrap with newlines so a trailing '--' comment in filterWhere cannot swallow ')'
                    whereParts.add("(\n$trimmedFilter\n)")
                }

                val trimmedSearch = searchQuery?.trim().orEmpty()
                if (trimmedSearch.isNotEmpty() && searchColumns.isNotEmpty()) {
                    val orExpr = searchColumns.joinToString(" OR ") { col ->
                        when (searchOperator) {
                            SearchOperator.CONTAINS -> {
                                bindArgs.add("%${escapeSearchLike(trimmedSearch)}%")
                                when (config.type) {
                                    DatabaseType.POSTGRESQL -> "CAST(${quote(col)} AS TEXT) ILIKE ? ESCAPE '\\'"
                                    DatabaseType.MSSQL -> "CAST(${quote(col)} AS NVARCHAR(MAX)) LIKE ? ESCAPE '\\'"
                                    else -> "LOWER(CAST(${quote(col)} AS CHAR)) LIKE LOWER(?) ESCAPE '\\\\'"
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
                                bindArgs.add("${escapeSearchLike(trimmedSearch)}%")
                                when (config.type) {
                                    DatabaseType.POSTGRESQL -> "CAST(${quote(col)} AS TEXT) ILIKE ? ESCAPE '\\'"
                                    DatabaseType.MSSQL -> "CAST(${quote(col)} AS NVARCHAR(MAX)) LIKE ? ESCAPE '\\'"
                                    else -> "LOWER(CAST(${quote(col)} AS CHAR)) LIKE LOWER(?) ESCAPE '\\\\'"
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
                            ps.queryTimeout = queryTimeoutSec
                            bindArgs.forEachIndexed { idx, arg -> ps.setString(idx + 1, arg) }
                            ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
                        }
                    }.getOrNull()
                } else null

                val effectiveOrderBy = if (!orderBy.isNullOrBlank()) {
                    " ORDER BY ${quote(orderBy)} ${if (ascending) "ASC" else "DESC"}"
                } else {
                    val pkCols = fetchOrderedPrimaryKeys(conn, schema, table)
                    when {
                        pkCols.isNotEmpty() -> " ORDER BY ${pkCols.joinToString(", ") { quote(it) }} ASC"
                        config.type == DatabaseType.MSSQL -> " ORDER BY (SELECT NULL)"
                        else -> ""
                    }
                }

                val sb = if (config.type == DatabaseType.MSSQL) {
                    StringBuilder("SELECT * FROM $qualified")
                        .append(whereSql)
                        .append(effectiveOrderBy)
                        .append(" OFFSET ").append(safeOffset).append(" ROWS FETCH NEXT ").append(safeLimit).append(" ROWS ONLY")
                } else {
                    StringBuilder("SELECT * FROM $qualified")
                        .append(whereSql)
                        .append(effectiveOrderBy)
                        .append(" LIMIT ").append(safeLimit).append(" OFFSET ").append(safeOffset)
                }

                val start = System.currentTimeMillis()
                conn.prepareStatement(sb.toString()).use { ps ->
                    ps.maxRows = safeLimit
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
    ): Result<QueryResult> = executeQueryResults(sql, operationId, maxRows).map { list ->
        list.lastOrNull { it.isTabular } ?: list.last()
    }

    override suspend fun executeQueryResults(
        sql: String,
        operationId: String?,
        maxRows: Int
    ): Result<List<QueryResult>> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val trimmed = sql.trim()
            if (trimmed.isEmpty()) {
                return@runSuspendCatching listOf(
                    QueryResult(
                        columns = emptyList(),
                        rows = emptyList(),
                        isTabular = false,
                        message = "Пустой запрос"
                    )
                )
            }
            val isWrite = DataImporter.isWriteSql(trimmed, config.type)
            if (config.readOnly && isWrite) {
                throw SecurityException("Режим только для чтения (Read-Only): изменение данных (включая EXPLAIN ANALYZE) запрещено.")
            }
            val isTxOrSession = containsTxOrSessionCommand(trimmed)
            val forbidRetry = isWrite || inExplicitTransaction || isTxOrSession
            val effectiveMaxRows = if (maxRows > 0) maxRows else sqlMaxRows
            val block: (Connection) -> List<QueryResult> = { conn ->
                val start = System.currentTimeMillis()
                conn.createStatement().use { st ->
                    val op = ActiveOp(operationId, st)
                    activeOp.set(op)
                    try {
                        // Never cap maxRows on write statements
                        if (!isWrite) {
                            st.maxRows = effectiveMaxRows + 1
                        }
                        st.queryTimeout = queryTimeoutSec
                        val results = mutableListOf<QueryResult>()
                        var totalUpdateCount = 0
                        var isResultSet = st.execute(trimmed)
                        var iterations = 0
                        while (iterations < MAX_MORE_RESULTS_ITERATIONS) {
                            iterations++
                            if (isResultSet) {
                                st.resultSet?.use { rs ->
                                    val elapsed = System.currentTimeMillis() - start
                                    results.add(
                                        readResultSet(
                                            rs = rs,
                                            elapsedMs = elapsed,
                                            maxRowsLimit = effectiveMaxRows,
                                            allowUtf8BlobFallback = true
                                        )
                                    )
                                }
                            } else {
                                val uc = st.updateCount
                                if (uc == -1) break
                                totalUpdateCount += uc
                            }
                            // Do NOT swallow SQLException from subsequent statements in a batch
                            isResultSet = st.moreResults
                            if (!isResultSet && st.updateCount == -1) {
                                break
                            }
                        }
                        if (isTxOrSession) {
                            updateTxStateAfterQuery(trimmed)
                        }
                        if (results.isNotEmpty()) {
                            results
                        } else {
                            val count = totalUpdateCount.coerceAtLeast(0)
                            val elapsed = System.currentTimeMillis() - start
                            listOf(
                                QueryResult(
                                    columns = emptyList(),
                                    rows = emptyList(),
                                    affectedRows = count,
                                    executionTimeMs = elapsed,
                                    isTabular = false,
                                    message = if (count > 0) "Успешно. Затронуто строк: $count" else "Команда выполнена успешно"
                                )
                            )
                        }
                    } finally {
                        activeOp.compareAndSet(op, null)
                    }
                }
            }
            if (forbidRetry) withWriteConnection(block) else withReadRetry(block)
        }
    }

    private fun readResultSet(
        rs: ResultSet,
        elapsedMs: Long,
        maxRowsLimit: Int? = null,
        allowUtf8BlobFallback: Boolean = false
    ): QueryResult {
        val meta = rs.metaData
        val colCount = meta.columnCount
        val cols = (1..colCount).map { idx ->
            runCatching { meta.getColumnLabel(idx).ifBlank { meta.getColumnName(idx) } }.getOrDefault("col_$idx")
        }
        val colTypes = (1..colCount).map { idx ->
            runCatching { meta.getColumnTypeName(idx) ?: "" }.getOrDefault("")
        }
        val binaryCols = mutableSetOf<Int>()
        val textLikeCols = BooleanArray(colCount)
        for (idx in 1..colCount) {
            val sqlType = runCatching { meta.getColumnType(idx) }.getOrDefault(Types.OTHER)
            val typeName = colTypes[idx - 1].uppercase(Locale.ROOT)
            if (typeName.contains("TEXT") ||
                typeName.contains("CHAR") ||
                typeName.contains("JSON") ||
                typeName.contains("ENUM") ||
                typeName.contains("SET")
            ) {
                textLikeCols[idx - 1] = true
            }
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

        val hasTrueBinaryInCol = BooleanArray(colCount)
        val decodedTextInCol = BooleanArray(colCount)
        val rows = mutableListOf<List<String?>>()
        val rowBinaries = mutableListOf<Map<Int, ByteArray>>()
        var anyBinary = false
        var totalBinaryBytes = 0L
        var truncated = false
        while (rs.next()) {
            if (maxRowsLimit != null && rows.size >= maxRowsLimit) {
                truncated = true
                break
            }
            val row = ArrayList<String?>(colCount)
            var binMap: MutableMap<Int, ByteArray>? = null
            for (i in 1..colCount) {
                val colIdx = i - 1
                val value = runCatching {
                    val obj = rs.getObject(i)
                    when {
                        obj == null -> null
                        obj is SQLXML -> {
                            try {
                                obj.string
                            } finally {
                                runCatching { obj.free() }
                            }
                        }
                        obj is Clob -> {
                            try {
                                val clobLen = obj.length().coerceIn(0L, MAX_CLOB_CHARS.toLong()).toInt()
                                if (clobLen == 0) "" else obj.getSubString(1L, clobLen)
                            } finally {
                                runCatching { obj.free() }
                            }
                        }
                        obj is ByteArray -> {
                            val canDecodeText = textLikeCols[colIdx] || allowUtf8BlobFallback
                            val decoded = if (canDecodeText) decodeUtf8IfPrintable(obj) else null
                            if (decoded != null) {
                                decodedTextInCol[colIdx] = true
                                decoded
                            } else {
                                binaryCols.add(colIdx)
                                hasTrueBinaryInCol[colIdx] = true
                                if (obj.size <= MAX_BINARY_CELL_BYTES &&
                                    totalBinaryBytes + obj.size <= MAX_TOTAL_BINARY_BYTES
                                ) {
                                    if (binMap == null) binMap = mutableMapOf()
                                    binMap!![colIdx] = obj
                                    totalBinaryBytes += obj.size
                                    anyBinary = true
                                }
                                "<BLOB ${obj.size} bytes>"
                            }
                        }
                        obj is Blob -> {
                            try {
                                val blobLen = obj.length()
                                val canDecodeText = textLikeCols[colIdx] || allowUtf8BlobFallback
                                val loadedBytes = if (canDecodeText && blobLen in 0..MAX_TEXT_FALLBACK_BYTES.toLong()) {
                                    obj.getBytes(1L, blobLen.toInt())
                                } else {
                                    null
                                }
                                val decoded = loadedBytes?.let { decodeUtf8IfPrintable(it) }
                                if (decoded != null) {
                                    decodedTextInCol[colIdx] = true
                                    decoded
                                } else {
                                    binaryCols.add(colIdx)
                                    hasTrueBinaryInCol[colIdx] = true
                                    val bytesForMap = loadedBytes?.takeIf { it.size <= MAX_BINARY_CELL_BYTES }
                                        ?: if (loadedBytes == null && blobLen in 0..MAX_BINARY_CELL_BYTES.toLong()) {
                                            obj.getBytes(1L, blobLen.toInt())
                                        } else {
                                            null
                                        }
                                    if (bytesForMap != null &&
                                        totalBinaryBytes + bytesForMap.size <= MAX_TOTAL_BINARY_BYTES
                                    ) {
                                        if (binMap == null) binMap = mutableMapOf()
                                        binMap!![colIdx] = bytesForMap
                                        totalBinaryBytes += bytesForMap.size
                                        anyBinary = true
                                    }
                                    "<BLOB $blobLen bytes>"
                                }
                            } finally {
                                runCatching { obj.free() }
                            }
                        }
                        else -> obj.toString()
                    }
                }.getOrElse {
                    runCatching { rs.getString(i) }.getOrNull()
                }
                row.add(value)
            }
            rows.add(row)
            rowBinaries.add(binMap ?: emptyMap())
        }
        if (allowUtf8BlobFallback) {
            for (c in 0 until colCount) {
                if (decodedTextInCol[c] && !hasTrueBinaryInCol[c]) {
                    binaryCols.remove(c)
                }
            }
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
            binaryColumnIndices = binaryCols.toSet(),
            rowBinaryValues = if (anyBinary) rowBinaries else emptyList()
        )
    }

    override suspend fun explainQuery(sql: String, operationId: String?): Result<QueryResult> {
        val cleanSql = sql.trim().trimEnd(';')
        if (config.type == DatabaseType.MSSQL) {
            return withContext(Dispatchers.IO) {
                runSuspendCatching {
                    withReadRetry { conn ->
                        val start = System.currentTimeMillis()
                        var showplanTurnedOff = true
                        try {
                            conn.createStatement().use { st ->
                                val op = ActiveOp(operationId, st)
                                activeOp.set(op)
                                st.queryTimeout = queryTimeoutSec
                                st.execute("SET SHOWPLAN_TEXT ON")
                                showplanTurnedOff = false
                                try {
                                    val rows = mutableListOf<List<String?>>()
                                    var isRs = st.execute(cleanSql)
                                    var iter = 0
                                    while (iter < MAX_MORE_RESULTS_ITERATIONS) {
                                        iter++
                                        if (isRs) {
                                            st.resultSet?.use { rs ->
                                                while (rs.next()) {
                                                    rows.add(listOf(rs.getString(1)))
                                                }
                                            }
                                        } else if (st.updateCount == -1) {
                                            break
                                        }
                                        isRs = st.moreResults
                                        if (!isRs && st.updateCount == -1) break
                                    }
                                    QueryResult(
                                        columns = listOf("plan"),
                                        columnTypes = listOf("TEXT"),
                                        rows = rows,
                                        affectedRows = rows.size,
                                        executionTimeMs = System.currentTimeMillis() - start,
                                        isTabular = true,
                                        message = "План выполнения (SHOWPLAN_TEXT)"
                                    )
                                } finally {
                                    activeOp.compareAndSet(op, null)
                                    showplanTurnedOff = runCatching {
                                        st.execute("SET SHOWPLAN_TEXT OFF")
                                        true
                                    }.getOrDefault(false)
                                }
                            }
                        } finally {
                            if (!showplanTurnedOff) {
                                closeConnectionLocked()
                            }
                        }
                    }
                }
            }
        }
        return executeQuery("EXPLAIN $cleanSql", operationId = operationId)
    }

    override fun cancelCurrentQuery(operationId: String?) {
        val op = activeOp.get() ?: return
        if (operationId == null || operationId == op.operationId) {
            cancelScope.launch {
                runCatching { op.statement.cancel() }
            }
        }
    }

    override suspend fun getColumnStats(schema: String?, table: String, column: String): Result<ColumnStats> =
        withContext(Dispatchers.IO) {
            runSuspendCatching {
                withReadRetry { conn ->
                    val qCol = quote(column)
                    val qTbl = qualifiedTable(schema, table)
                    var total = 0L
                    var nonNull = 0L
                    conn.createStatement().use { st ->
                        st.queryTimeout = queryTimeoutSec
                        st.executeQuery("SELECT COUNT(*), COUNT($qCol) FROM $qTbl").use { rs ->
                            if (rs.next()) {
                                total = rs.getLong(1)
                                nonNull = rs.getLong(2)
                            }
                        }
                    }

                    // Isolate COUNT(DISTINCT) so non-comparable types (json/xml/point/image) do not break base stats
                    val distinct = runCatching {
                        conn.createStatement().use { st ->
                            st.queryTimeout = queryTimeoutSec
                            st.executeQuery("SELECT COUNT(DISTINCT $qCol) FROM $qTbl").use { rs ->
                                if (rs.next()) rs.getLong(1) else 0L
                            }
                        }
                    }.getOrDefault(0L)

                    val colTypeUpper = runCatching {
                        conn.createStatement().use { st ->
                            st.executeQuery("SELECT $qCol FROM $qTbl WHERE 1 = 0").use { rs ->
                                rs.metaData.getColumnTypeName(1).orEmpty().uppercase(Locale.ROOT)
                            }
                        }
                    }.getOrDefault("")

                    val skipMinMax = colTypeUpper.contains("BOOL") ||
                        colTypeUpper.contains("BLOB") ||
                        colTypeUpper.contains("BYTEA") ||
                        colTypeUpper.contains("BINARY") ||
                        colTypeUpper.contains("IMAGE") ||
                        colTypeUpper.contains("JSON") ||
                        colTypeUpper.contains("XML") ||
                        colTypeUpper.contains("POINT")
                    val isNumeric = NUMERIC_TYPE_REGEX.containsMatchIn(colTypeUpper)

                    var minV: String? = null
                    var maxV: String? = null
                    if (!skipMinMax) {
                        runCatching {
                            conn.createStatement().use { st ->
                                st.queryTimeout = queryTimeoutSec
                                st.executeQuery("SELECT MIN($qCol), MAX($qCol) FROM $qTbl").use { rs ->
                                    if (rs.next()) {
                                        minV = rs.getObject(1)?.toString()
                                        maxV = rs.getObject(2)?.toString()
                                    }
                                }
                            }
                        }
                    }
                    val avgV = if (isNumeric) {
                        runCatching {
                            conn.createStatement().use { st ->
                                st.queryTimeout = queryTimeoutSec
                                st.executeQuery("SELECT AVG($qCol) FROM $qTbl").use { rs ->
                                    if (rs.next()) rs.getObject(1)?.toString() else null
                                }
                            }
                        }.getOrNull()
                    } else null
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
        runSuspendCatching {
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
                            val totalSql = """
                                SELECT ROUND(COALESCE(SUM(data_length + index_length), 0) / 1048576, 2)
                                FROM information_schema.tables
                                WHERE table_schema NOT IN ('information_schema','mysql','performance_schema','sys')
                            """.trimIndent()
                            conn.createStatement().use { st ->
                                st.executeQuery(totalSql).use { rs ->
                                    if (rs.next()) totalSizeMb = rs.getDouble(1)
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
                            conn.createStatement().use { st ->
                                st.executeQuery(sizeSql).use { rs ->
                                    while (rs.next()) {
                                        largestTables.add(
                                            TableSizeInfo(
                                                tableName = "${rs.getString(1)}.${rs.getString(2)}",
                                                sizeMb = rs.getDouble(3),
                                                rowCount = rs.getObject(4)?.toString()?.toLongOrNull()
                                            )
                                        )
                                    }
                                }
                            }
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

    override suspend fun killProcess(processId: String): Result<Unit> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return withContext(Dispatchers.IO) {
            runSuspendCatching {
                val numericId = processId.trim().toLongOrNull() ?: error("Некорректный ID процесса: $processId")
                withWriteConnection { conn ->
                    when (config.type) {
                        DatabaseType.POSTGRESQL -> {
                            conn.createStatement().use { st ->
                                st.executeQuery("SELECT pg_terminate_backend($numericId)").use { rs ->
                                    if (!rs.next() || !rs.getBoolean(1)) {
                                        error("PostgreSQL не смог завершить процесс PID $numericId")
                                    }
                                }
                            }
                        }
                        DatabaseType.MYSQL, DatabaseType.MARIADB, DatabaseType.MSSQL -> {
                            conn.createStatement().use { st -> st.execute("KILL $numericId") }
                        }
                        else -> error("Не поддерживается")
                    }
                }
                Unit
            }
        }
    }

    override suspend fun updateCell(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        column: String,
        newValue: String?
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return updateRow(schema, table, pkValues, mapOf(column to newValue))
    }

    private fun isBlobPlaceholder(value: String?): Boolean =
        value != null && value.startsWith("<BLOB ") && value.endsWith(" bytes>")

    private fun expectedValueExpr(col: String, colTypeMap: Map<String, String>): String {
        val quoted = quote(col)
        if (config.type == DatabaseType.POSTGRESQL) {
            val colType = colTypeMap[col.lowercase(Locale.ROOT)].orEmpty()
            if (colType in PG_TEXT_CAST_TYPES) {
                return "$quoted::text = ?"
            }
        }
        return "$quoted = ?"
    }

    override suspend fun updateRow(
        schema: String?,
        table: String,
        primaryKeys: Map<String, String?>,
        updates: Map<String, String?>
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return updateRow(
            schema = schema,
            table = table,
            primaryKeys = primaryKeys,
            updates = updates,
            expectedValues = null,
            binaryUpdates = emptyMap()
        )
    }

    override suspend fun updateRow(
        schema: String?,
        table: String,
        primaryKeys: Map<String, String?>,
        updates: Map<String, String?>,
        expectedValues: Map<String, String?>?,
        binaryUpdates: Map<String, ByteArray?>
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return withContext(Dispatchers.IO) {
            runSuspendCatching {
                if (updates.isEmpty() && binaryUpdates.isEmpty()) return@runSuspendCatching 0
                withWriteConnection { conn ->
                    require(primaryKeys.isNotEmpty()) { "Невозможно обновить строку без первичного ключа" }
                    if (primaryKeys.values.any { isBlobPlaceholder(it) }) {
                        error("Невозможно обновить строку: первичный ключ содержит бинарное значение без исходных байт")
                    }

                    val colTypeMap = if (config.type == DatabaseType.POSTGRESQL && !expectedValues.isNullOrEmpty()) {
                        fetchColumnTypeMap(conn, schema, table)
                    } else {
                        emptyMap()
                    }

                    val setParts = mutableListOf<String>()
                    val whereParts = mutableListOf<String>()
                    val bindValues = mutableListOf<Any?>()
                    val bindIsBinary = mutableListOf<Boolean>()

                    updates.forEach { (col, v) ->
                        if (col in binaryUpdates) return@forEach
                        setParts.add("${quote(col)} = ?")
                        bindValues.add(v)
                        bindIsBinary.add(false)
                    }
                    binaryUpdates.forEach { (col, bytes) ->
                        setParts.add("${quote(col)} = ?")
                        bindValues.add(bytes)
                        bindIsBinary.add(true)
                    }
                    primaryKeys.forEach { (k, v) ->
                        if (v == null) {
                            whereParts.add("${quote(k)} IS NULL")
                        } else {
                            whereParts.add("${quote(k)} = ?")
                            bindValues.add(v)
                            bindIsBinary.add(false)
                        }
                    }
                    expectedValues?.forEach { (col, expectedVal) ->
                        if (col in primaryKeys) return@forEach
                        if (isBlobPlaceholder(expectedVal)) return@forEach
                        if (expectedVal == null) {
                            whereParts.add("${quote(col)} IS NULL")
                        } else {
                            whereParts.add(expectedValueExpr(col, colTypeMap))
                            bindValues.add(expectedVal)
                            bindIsBinary.add(false)
                        }
                    }

                    val sql = "UPDATE ${qualifiedTable(schema, table)} SET ${setParts.joinToString(", ")} WHERE ${whereParts.joinToString(" AND ")}"
                    executeSingleRowWrite(conn) {
                        conn.prepareStatement(sql).use { ps ->
                            bindValues.forEachIndexed { idx, value ->
                                when {
                                    bindIsBinary[idx] -> {
                                        val bytes = value as? ByteArray
                                        if (bytes == null) {
                                            val binType = if (config.type == DatabaseType.MSSQL) Types.VARBINARY else Types.BINARY
                                            ps.setNull(idx + 1, binType)
                                        } else {
                                            ps.setBytes(idx + 1, bytes)
                                        }
                                    }
                                    value == null -> {
                                        runCatching { ps.setNull(idx + 1, Types.NULL) }
                                            .onFailure { ps.setNull(idx + 1, Types.VARCHAR) }
                                    }
                                    else -> ps.setString(idx + 1, value as String)
                                }
                            }
                            ps.executeUpdate()
                        }
                    }
                }
            }
        }
    }

    override suspend fun insertRow(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return insertRowReturningKeys(schema, table, values, emptyMap()).map { it.affectedRows }
    }

    override suspend fun insertRowReturningKeys(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<InsertResult> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return insertRowReturningKeys(schema, table, values, emptyMap())
    }

    override suspend fun insertRowReturningKeys(
        schema: String?,
        table: String,
        values: Map<String, String?>,
        binaryValues: Map<String, ByteArray>
    ): Result<InsertResult> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return withContext(Dispatchers.IO) {
            runSuspendCatching {
                withWriteConnection { conn ->
                    val allCols = (values.keys + binaryValues.keys).distinct()
                    val sql = if (allCols.isEmpty()) {
                        if (config.type == DatabaseType.MYSQL || config.type == DatabaseType.MARIADB) {
                            "INSERT INTO ${qualifiedTable(schema, table)} () VALUES ()"
                        } else {
                            "INSERT INTO ${qualifiedTable(schema, table)} DEFAULT VALUES"
                        }
                    } else {
                        val colList = allCols.joinToString(", ") { quote(it) }
                        val placeholders = allCols.joinToString(", ") { "?" }
                        "INSERT INTO ${qualifiedTable(schema, table)} ($colList) VALUES ($placeholders)"
                    }

                    val pkCols = fetchOrderedPrimaryKeys(conn, schema, table)
                    var singlePkIsAutoInc = false
                    if (pkCols.size == 1) {
                        val pkName = pkCols[0]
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
                            val escapedSchema = schemaPattern?.let { escapeLike(meta, it) }
                            val escapedTable = escapeLike(meta, table)
                            meta.getColumns(catalog, escapedSchema, escapedTable, escapeLike(meta, pkName)).use { rs ->
                                while (rs.next()) {
                                    if (!matchesExactTable(rs, table, schemaPattern)) continue
                                    if (rs.getString("COLUMN_NAME").equals(pkName, ignoreCase = true)) {
                                        singlePkIsAutoInc = runCatching { rs.getString("IS_AUTOINCREMENT") }
                                            .getOrNull().equals("YES", ignoreCase = true)
                                        break
                                    }
                                }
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
                        allCols.forEachIndexed { idx, col ->
                            when {
                                col in binaryValues -> stmt.setBytes(idx + 1, binaryValues[col])
                                values[col] == null -> {
                                    runCatching { stmt.setNull(idx + 1, Types.NULL) }
                                        .onFailure { stmt.setNull(idx + 1, Types.VARCHAR) }
                                }
                                else -> stmt.setString(idx + 1, values[col])
                            }
                        }
                        val affected = stmt.executeUpdate()
                        if (affected == 0) {
                            return@withWriteConnection InsertResult(affectedRows = 0, generatedKeys = emptyMap())
                        }
                        val rawGenerated = linkedMapOf<String, String?>()
                        runCatching {
                            stmt.generatedKeys?.use { rs ->
                                val rsMeta = rs.metaData
                                val colCount = rsMeta.columnCount
                                if (rs.next()) {
                                    for (i in 1..colCount) {
                                        val label = runCatching {
                                            rsMeta.getColumnLabel(i).ifBlank { rsMeta.getColumnName(i) }
                                        }.getOrDefault("key_$i")
                                        rawGenerated[label] = rs.getObject(i)?.toString()
                                    }
                                }
                            }
                        }
                        val generated = linkedMapOf<String, String?>()
                        if (pkCols.size == 1) {
                            val pkName = pkCols[0]
                            val directPk = rawGenerated[pkName]
                            if (directPk != null) {
                                generated[pkName] = directPk
                            } else {
                                val fallbackVal = rawGenerated["insert_id"]
                                    ?: rawGenerated["GENERATED_KEY"]
                                    ?: rawGenerated.values.firstOrNull()
                                val pkOmittedOrNull = pkName !in values || values[pkName] == null
                                // Avoid mapping MariaDB's bogus insert_id = 0 onto non-auto-increment PKs
                                if ((singlePkIsAutoInc || pkOmittedOrNull) && fallbackVal != null && fallbackVal != "0") {
                                    generated[pkName] = fallbackVal
                                }
                            }
                        } else if (pkCols.isNotEmpty()) {
                            pkCols.forEach { pkName ->
                                if (pkName in rawGenerated) {
                                    generated[pkName] = rawGenerated[pkName]
                                }
                            }
                        } else {
                            rawGenerated.forEach { (k, v) ->
                                if (!k.equals("insert_id", ignoreCase = true) && v != "0") {
                                    generated[k] = v
                                }
                            }
                        }
                        InsertResult(affectedRows = affected, generatedKeys = generated)
                    }
                }
            }
        }
    }

    override suspend fun deleteRow(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return deleteRow(schema, table, pkValues, expectedValues = null)
    }

    override suspend fun deleteRow(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        expectedValues: Map<String, String?>?
    ): Result<Int> {
        if (config.readOnly) return Result.failure(SecurityException("Режим «Только чтение»"))
        return withContext(Dispatchers.IO) {
            runSuspendCatching {
                withWriteConnection { conn ->
                    require(pkValues.isNotEmpty()) { "Невозможно удалить строку без первичного ключа" }
                    if (pkValues.values.any { isBlobPlaceholder(it) }) {
                        error("Невозможно удалить строку: первичный ключ содержит бинарное значение без исходных байт")
                    }
                    val colTypeMap = if (config.type == DatabaseType.POSTGRESQL && !expectedValues.isNullOrEmpty()) {
                        fetchColumnTypeMap(conn, schema, table)
                    } else {
                        emptyMap()
                    }
                    val whereParts = mutableListOf<String>()
                    val args = mutableListOf<String>()
                    pkValues.forEach { (k, v) ->
                        if (v == null) {
                            whereParts.add("${quote(k)} IS NULL")
                        } else {
                            whereParts.add("${quote(k)} = ?")
                            args.add(v)
                        }
                    }
                    expectedValues?.forEach { (col, expectedVal) ->
                        if (col in pkValues) return@forEach
                        if (isBlobPlaceholder(expectedVal)) return@forEach
                        if (expectedVal == null) {
                            whereParts.add("${quote(col)} IS NULL")
                        } else {
                            whereParts.add(expectedValueExpr(col, colTypeMap))
                            args.add(expectedVal)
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
}
