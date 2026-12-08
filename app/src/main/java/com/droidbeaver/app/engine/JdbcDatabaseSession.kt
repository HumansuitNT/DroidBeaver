package com.droidbeaver.app.engine

import com.droidbeaver.app.model.ColumnInfo
import com.droidbeaver.app.model.ColumnStats
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.IndexInfo
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.sql.Driver
import java.sql.ResultSet
import java.sql.Types
import java.util.Properties

class JdbcDatabaseSession(
    override val config: ConnectionConfig
) : DatabaseSession {

    private var connection: Connection? = null
    private val sshTunnel = SshTunnelManager()
    @Volatile
    private var activeStatement: java.sql.Statement? = null

    private fun quote(identifier: String): String = when (config.type) {
        DatabaseType.POSTGRESQL -> "\"${identifier.replace("\"", "\"\"")}\""
        else -> "`${identifier.replace("`", "``")}`"
    }

    private fun qualifiedTable(schema: String?, table: String): String {
        return if (!schema.isNullOrBlank()) "${quote(schema)}.${quote(table)}" else quote(table)
    }

    private fun buildJdbcUrl(effectiveHost: String, effectivePort: Int): String {
        val dbName = config.database.trim()
        return when (config.type) {
            DatabaseType.POSTGRESQL -> {
                val base = "jdbc:postgresql://$effectiveHost:$effectivePort/${dbName.ifBlank { "postgres" }}"
                val ssl = if (config.useSsl) "&sslmode=require" else ""
                "$base?connectTimeout=8&socketTimeout=30&stringtype=unspecified$ssl"
            }
            DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                val dbPart = if (dbName.isNotBlank()) "/$dbName" else ""
                val sslParam = if (config.useSsl) {
                    "&useSSL=true&verifyServerCertificate=false"
                } else {
                    "&useSSL=false"
                }
                "jdbc:mysql://$effectiveHost:$effectivePort$dbPart" +
                    "?connectTimeout=8000&socketTimeout=30000&useUnicode=true&characterEncoding=UTF-8" +
                    "&zeroDateTimeBehavior=convertToNull&autoReconnect=true&tinyInt1isBit=false" +
                    "&allowPublicKeyRetrieval=true$sslParam"
            }
            DatabaseType.SQLITE -> error("Use SqliteDatabaseSession for SQLite")
        }
    }

    private fun openNewConnection(tunnelManager: SshTunnelManager = sshTunnel): Connection {
        val effectiveHost: String
        val effectivePort: Int
        if (config.useSsh) {
            effectiveHost = "127.0.0.1"
            effectivePort = tunnelManager.openTunnel(config)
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
                val driver = com.mysql.jdbc.Driver()
                driver.connect(url, props)
                    ?: throw IllegalStateException("MySQL драйвер не смог установить соединение")
            }
            DatabaseType.SQLITE -> error("Not JDBC")
        }
    }

    private fun requireConnection(): Connection {
        val current = connection
        if (current != null && !current.isClosed) return current
        val opened = openNewConnection()
        connection = opened
        return opened
    }

    private fun <T> withRetryConnection(block: (Connection) -> T): T {
        return try {
            block(requireConnection())
        } catch (e: Exception) {
            val msg = (e.message ?: "") + " " + (e.cause?.message ?: "")
            val isNetworkDrop = msg.contains("Communications link failure", ignoreCase = true) ||
                msg.contains("Broken pipe", ignoreCase = true) ||
                msg.contains("Connection reset", ignoreCase = true) ||
                msg.contains("connection has been closed", ignoreCase = true) ||
                msg.contains("No operations allowed after connection closed", ignoreCase = true)
            if (isNetworkDrop) {
                disconnect()
                block(requireConnection())
            } else {
                throw e
            }
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val tempTunnel = SshTunnelManager()
            val conn = openNewConnection(tempTunnel)
            try {
                val meta = conn.metaData
                val sshInfo = if (config.useSsh) " (via SSH)" else ""
                "${meta.databaseProductName} ${meta.databaseProductVersion}$sshInfo"
            } finally {
                runCatching { conn.close() }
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
        runCatching { connection?.close() }
        connection = null
        sshTunnel.closeTunnel()
    }

    override fun isConnected(): Boolean = try {
        connection != null && connection?.isClosed == false
    } catch (_: Exception) {
        false
    }

    override suspend fun getSchemas(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = requireConnection()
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
                DatabaseType.SQLITE -> schemas.add("main")
            }
            schemas
        }
    }

    override suspend fun getTables(schema: String?): Result<List<TableInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = requireConnection()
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
                DatabaseType.SQLITE -> Unit
            }
            tables
        }
    }

    override suspend fun getTableColumns(schema: String?, table: String): Result<List<ColumnInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val conn = requireConnection()
                val meta = conn.metaData
                val catalog = if (config.type == DatabaseType.POSTGRESQL) null else (schema ?: conn.catalog)
                val schemaPattern = if (config.type == DatabaseType.POSTGRESQL) (schema ?: "public") else null

                val pkSet = mutableSetOf<String>()
                runCatching {
                    meta.getPrimaryKeys(catalog, schemaPattern, table).use { rs ->
                        while (rs.next()) {
                            pkSet.add(rs.getString("COLUMN_NAME"))
                        }
                    }
                }

                val fkMap = mutableMapOf<String, String>()
                runCatching {
                    meta.getImportedKeys(catalog, schemaPattern, table).use { rs ->
                        while (rs.next()) {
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
                meta.getColumns(catalog, schemaPattern, table, "%").use { rs ->
                    while (rs.next()) {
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
                        cols.add(
                            ColumnInfo(
                                name = colName,
                                dataType = displayType,
                                nullable = nullable,
                                isPrimaryKey = colName in pkSet,
                                defaultValue = defVal,
                                foreignKeyRef = fkMap[colName]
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
                                    cols.add(
                                        ColumnInfo(
                                            name = field,
                                            dataType = type,
                                            nullable = isNull,
                                            isPrimaryKey = isPk,
                                            defaultValue = defVal,
                                            foreignKeyRef = fkMap[field]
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

    override suspend fun getTableIndexes(schema: String?, table: String): Result<List<IndexInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val conn = requireConnection()
                val meta = conn.metaData
                val catalog = if (config.type == DatabaseType.POSTGRESQL) null else (schema ?: conn.catalog)
                val schemaPattern = if (config.type == DatabaseType.POSTGRESQL) (schema ?: "public") else null

                val grouped = linkedMapOf<String, Pair<Boolean, MutableList<String>>>()
                meta.getIndexInfo(catalog, schemaPattern, table, false, true).use { rs ->
                    while (rs.next()) {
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

    override suspend fun getTableDdl(schema: String?, table: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val conn = requireConnection()
                when (config.type) {
                    DatabaseType.MYSQL, DatabaseType.MARIADB -> {
                        conn.createStatement().use { st ->
                            st.executeQuery("SHOW CREATE TABLE ${qualifiedTable(schema, table)}").use { rs ->
                                if (rs.next()) rs.getString(2) + ";" else "-- DDL недоступен"
                            }
                        }
                    }
                    DatabaseType.POSTGRESQL -> {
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
                    DatabaseType.SQLITE -> "-- SQLite"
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
        searchColumns: List<String>
    ): Result<QueryResult> = withContext(Dispatchers.IO) {
        runCatching {
            withRetryConnection { conn ->
                val qualified = qualifiedTable(schema, table)
                val whereParts = mutableListOf<String>()
                val bindArgs = mutableListOf<String>()

                if (!filterWhere.isNullOrBlank()) {
                    whereParts.add("(${filterWhere.trim()})")
                }

                val trimmedSearch = searchQuery?.trim().orEmpty()
                if (trimmedSearch.isNotEmpty() && searchColumns.isNotEmpty()) {
                    val pattern = "%$trimmedSearch%"
                    val orExpr = searchColumns.joinToString(" OR ") { col ->
                        bindArgs.add(pattern)
                        when (config.type) {
                            DatabaseType.POSTGRESQL -> "CAST(${quote(col)} AS TEXT) ILIKE ?"
                            else -> "LOWER(CAST(${quote(col)} AS CHAR)) LIKE LOWER(?)"
                        }
                    }
                    whereParts.add("($orExpr)")
                }

                val whereSql = if (whereParts.isNotEmpty()) " WHERE ${whereParts.joinToString(" AND ")}" else ""

                // Count total matching rows across the entire table (especially useful when searching)
                val totalCount = if (whereSql.isNotEmpty()) {
                    runCatching {
                        conn.prepareStatement("SELECT COUNT(*) FROM $qualified$whereSql").use { ps ->
                            bindArgs.forEachIndexed { idx, arg -> ps.setString(idx + 1, arg) }
                            ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
                        }
                    }.getOrNull()
                } else {
                    null
                }

                val sb = StringBuilder("SELECT * FROM $qualified").append(whereSql)
                if (!orderBy.isNullOrBlank()) {
                    sb.append(" ORDER BY ").append(quote(orderBy)).append(if (ascending) " ASC" else " DESC")
                }
                sb.append(" LIMIT ").append(limit).append(" OFFSET ").append(offset)

                val start = System.currentTimeMillis()
                conn.prepareStatement(sb.toString()).use { ps ->
                    ps.maxRows = limit
                    bindArgs.forEachIndexed { idx, arg -> ps.setString(idx + 1, arg) }
                    ps.executeQuery().use { rs ->
                        val elapsed = System.currentTimeMillis() - start
                        readResultSet(rs, elapsed).copy(totalCount = totalCount)
                    }
                }
            }
        }
    }

    override suspend fun executeQuery(sql: String): Result<QueryResult> = withContext(Dispatchers.IO) {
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
            withRetryConnection { conn ->
                val start = System.currentTimeMillis()
                conn.createStatement().use { st ->
                    activeStatement = st
                    try {
                        st.maxRows = 1000
                        st.queryTimeout = 45
                        val hasResultSet = st.execute(trimmed)
                        val elapsed = System.currentTimeMillis() - start
                        if (hasResultSet) {
                            st.resultSet.use { rs ->
                                readResultSet(rs, elapsed)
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
                        if (activeStatement === st) activeStatement = null
                    }
                }
            }
        }
    }

    private fun readResultSet(rs: ResultSet, elapsedMs: Long): QueryResult {
        val meta = rs.metaData
        val colCount = meta.columnCount
        val cols = (1..colCount).map { idx ->
            runCatching { meta.getColumnLabel(idx).ifBlank { meta.getColumnName(idx) } }.getOrDefault("col_$idx")
        }
        val colTypes = (1..colCount).map { idx ->
            runCatching { meta.getColumnTypeName(idx) ?: "" }.getOrDefault("")
        }
        val rows = mutableListOf<List<String?>>()
        while (rs.next()) {
            val row = ArrayList<String?>(colCount)
            for (i in 1..colCount) {
                val value = runCatching {
                    val obj = rs.getObject(i)
                    when {
                        obj == null -> null
                        obj is ByteArray -> "<BLOB ${obj.size} bytes>"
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
            message = "Найдено строк: ${rows.size}"
        )
    }

    override suspend fun explainQuery(sql: String): Result<QueryResult> {
        return executeQuery("EXPLAIN ${sql.trim().trimEnd(';')}")
    }

    override fun cancelCurrentQuery() {
        runCatching { activeStatement?.cancel() }
    }

    override suspend fun getColumnStats(schema: String?, table: String, column: String): Result<ColumnStats> =
        withContext(Dispatchers.IO) {
            runCatching {
                withRetryConnection { conn ->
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

    override suspend fun updateCell(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        column: String,
        newValue: String?
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            withRetryConnection { conn ->
                val usableKeys = pkValues.filterValues { it == null || !it.startsWith("<BLOB ") }
                require(usableKeys.isNotEmpty()) { "Невозможно обновить строку без первичного ключа" }
                val whereParts = mutableListOf<String>()
                val args = mutableListOf<String?>()
                args.add(newValue)
                usableKeys.forEach { (k, v) ->
                    if (v == null) {
                        whereParts.add("${quote(k)} IS NULL")
                    } else {
                        whereParts.add("${quote(k)} = ?")
                        args.add(v)
                    }
                }
                val sql = "UPDATE ${qualifiedTable(schema, table)} SET ${quote(column)} = ? WHERE ${whereParts.joinToString(" AND ")}"
                conn.prepareStatement(sql).use { ps ->
                    args.forEachIndexed { idx, value ->
                        if (value == null) ps.setNull(idx + 1, Types.VARCHAR) else ps.setString(idx + 1, value)
                    }
                    ps.executeUpdate()
                }
            }
        }
    }

    override suspend fun insertRow(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            withRetryConnection { conn ->
                val nonEmpty = values.filterValues { it != null }
                val cols = nonEmpty.keys.toList()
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
                conn.prepareStatement(sql).use { ps ->
                    cols.forEachIndexed { idx, col ->
                        val v = nonEmpty[col]
                        if (v == null) ps.setNull(idx + 1, Types.VARCHAR) else ps.setString(idx + 1, v)
                    }
                    ps.executeUpdate()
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
            withRetryConnection { conn ->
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
                conn.prepareStatement(sql).use { ps ->
                    args.forEachIndexed { idx, value -> ps.setString(idx + 1, value) }
                    ps.executeUpdate()
                }
            }
        }
    }
}
