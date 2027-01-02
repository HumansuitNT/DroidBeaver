package com.droidbeaver.app.engine

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.SqlLexer
import com.droidbeaver.app.data.SqlToken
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
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableSizeInfo
import com.droidbeaver.app.model.TableType
import com.droidbeaver.app.model.TableUndoSafety
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

class SqliteDatabaseSession(
    override val config: ConnectionConfig
) : DatabaseSession {

    private data class ActiveOp(
        val operationId: String?,
        val signal: CancellationSignal
    )

    private val dbLock = Any()
    private val dbMutex = Mutex()
    private val cancelScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var db: SQLiteDatabase? = null
    private val activeOp = AtomicReference<ActiveOp?>(null)
    private var sqlMaxRows: Int = 1000

    override fun applyRuntimeSettings(connectTimeoutSec: Int, queryTimeoutSec: Int, maxRows: Int) {
        this.sqlMaxRows = maxRows.coerceIn(100, 10000)
    }

    private fun quote(identifier: String): String = "\"${identifier.replace("\"", "\"\"")}\""

    private fun requireDb(): SQLiteDatabase = synchronized(dbLock) {
        val current = db
        if (current != null && current.isOpen) return current
        val file = File(config.filePath)
        if (!file.exists()) {
            throw IllegalStateException("Файл базы данных не найден: ${config.filePath}")
        }
        val flags = if (config.readOnly) {
            SQLiteDatabase.OPEN_READONLY
        } else {
            SQLiteDatabase.OPEN_READWRITE
        }
        val opened = SQLiteDatabase.openDatabase(
            file.absolutePath,
            null,
            flags
        )
        if (!config.readOnly) {
            opened.execSQL("PRAGMA foreign_keys = ON;")
        }
        db = opened
        return opened
    }

    private fun escapeLikePattern(value: String): String =
        value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun fetchColumnTypes(database: SQLiteDatabase, table: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        runCatching {
            database.rawQuery("PRAGMA table_info(${quote(table)})", null).use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    val type = c.getString(2).orEmpty().trim().uppercase(Locale.ROOT)
                    map[name.lowercase(Locale.ROOT)] = type
                }
            }
        }
        return map
    }

    private fun bindTypedValue(
        stmt: android.database.sqlite.SQLiteStatement,
        index: Int,
        value: String?,
        declaredType: String
    ) {
        if (value == null) {
            stmt.bindNull(index)
            return
        }
        val upper = declaredType.uppercase(Locale.ROOT)
        when {
            upper.contains("TEXT") || upper.contains("CHAR") || upper.contains("CLOB") -> {
                stmt.bindString(index, value)
            }
            INT_TYPE_REGEX.containsMatchIn(upper) -> {
                val trimmed = value.trim()
                val l = trimmed.toLongOrNull()
                if (l != null && CANONICAL_INT_REGEX.matches(trimmed)) {
                    stmt.bindLong(index, l)
                } else {
                    stmt.bindString(index, value)
                }
            }
            REAL_TYPE_REGEX.containsMatchIn(upper) -> {
                val trimmed = value.trim()
                val d = trimmed.toDoubleOrNull()
                if (d != null && d.isFinite() && CANONICAL_NUM_REGEX.matches(trimmed)) {
                    stmt.bindDouble(index, d)
                } else {
                    stmt.bindString(index, value)
                }
            }
            upper.contains("NUMERIC") || upper.contains("DECIMAL") -> {
                val trimmed = value.trim()
                val l = trimmed.toLongOrNull()
                val d = trimmed.toDoubleOrNull()
                when {
                    l != null && CANONICAL_INT_REGEX.matches(trimmed) -> stmt.bindLong(index, l)
                    d != null && d.isFinite() && CANONICAL_NUM_REGEX.matches(trimmed) -> stmt.bindDouble(index, d)
                    else -> stmt.bindString(index, value)
                }
            }
            upper.isEmpty() || upper == "NONE" || upper == "ANY" -> {
                val trimmed = value.trim()
                val l = trimmed.toLongOrNull()
                val d = trimmed.toDoubleOrNull()
                when {
                    l != null && CANONICAL_INT_REGEX.matches(trimmed) -> stmt.bindLong(index, l)
                    d != null && d.isFinite() && CANONICAL_DECIMAL_REGEX.matches(trimmed) -> stmt.bindDouble(index, d)
                    else -> stmt.bindString(index, value)
                }
            }
            else -> stmt.bindString(index, value)
        }
    }

    private fun isUntypedNumeric(value: String?, declaredType: String): Boolean {
        if (value == null) return false
        val upper = declaredType.uppercase(Locale.ROOT)
        if (upper.isNotEmpty() && upper != "NONE" && upper != "ANY") return false
        val trimmed = value.trim()
        return (CANONICAL_INT_REGEX.matches(trimmed) && trimmed.toLongOrNull() != null) ||
            (CANONICAL_DECIMAL_REGEX.matches(trimmed) && trimmed.toDoubleOrNull()?.isFinite() == true)
    }

    private fun isIntegerPrimaryKeyDesc(ddl: String): Boolean {
        if (ddl.isBlank()) return false
        val tokens = SqlLexer.tokenize(ddl, DatabaseType.SQLITE)
            .filter { it.type != SqlTokenType.WHITESPACE && it.type != SqlTokenType.COMMENT }
        for (i in tokens.indices) {
            if (tokens[i].type != SqlTokenType.WORD) continue
            if (!tokens[i].text(ddl).equals("PRIMARY", ignoreCase = true)) continue
            val k = tokens.getOrNull(i + 1)
            val d = tokens.getOrNull(i + 2)
            if (k?.type == SqlTokenType.WORD && k.text(ddl).equals("KEY", ignoreCase = true) &&
                d?.type == SqlTokenType.WORD && d.text(ddl).equals("DESC", ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Classifies a SQLite statement using [SqlLexer], resolving the main verb after WITH CTEs
     * and checking for a top-level RETURNING clause.
     */
    private fun classifyStatement(sql: String): Pair<String, Boolean> {
        val codeTokens = SqlLexer.tokenize(sql, DatabaseType.SQLITE)
            .filter { it.type != SqlTokenType.WHITESPACE && it.type != SqlTokenType.COMMENT }
        if (codeTokens.isEmpty()) return "" to false

        val firstKw = codeTokens.firstOrNull { it.type == SqlTokenType.WORD }
            ?.text(sql)?.uppercase(Locale.ROOT).orEmpty()

        var depth = 0
        var hasTopLevelReturning = false
        for (tok in codeTokens) {
            when (tok.type) {
                SqlTokenType.LPAREN -> depth++
                SqlTokenType.RPAREN -> if (depth > 0) depth--
                SqlTokenType.WORD -> {
                    if (depth == 0 && tok.text(sql).equals("RETURNING", ignoreCase = true)) {
                        hasTopLevelReturning = true
                    }
                }
                else -> Unit
            }
        }

        if (firstKw == "WITH") {
            val mainVerb = findWithMainVerb(sql, codeTokens)
            return mainVerb to hasTopLevelReturning
        }
        return firstKw to hasTopLevelReturning
    }

    private fun findWithMainVerb(sql: String, codeTokens: List<SqlToken>): String {
        var i = 1
        if (codeTokens.getOrNull(i)?.type == SqlTokenType.WORD &&
            codeTokens[i].text(sql).equals("RECURSIVE", ignoreCase = true)
        ) {
            i++
        }
        while (i < codeTokens.size) {
            // Skip CTE name
            if (codeTokens[i].type == SqlTokenType.WORD ||
                codeTokens[i].type == SqlTokenType.DOUBLE_QUOTE ||
                codeTokens[i].type == SqlTokenType.BACKTICK_IDENT ||
                codeTokens[i].type == SqlTokenType.BRACKET_IDENT
            ) {
                i++
            } else {
                break
            }
            // Optional CTE column list: (c1, c2)
            if (codeTokens.getOrNull(i)?.type == SqlTokenType.LPAREN) {
                i = skipBalancedParens(codeTokens, i)
            }
            // AS [NOT] MATERIALIZED (...)
            if (codeTokens.getOrNull(i)?.type == SqlTokenType.WORD &&
                codeTokens[i].text(sql).equals("AS", ignoreCase = true)
            ) {
                i++
                if (codeTokens.getOrNull(i)?.type == SqlTokenType.WORD &&
                    codeTokens[i].text(sql).equals("NOT", ignoreCase = true)
                ) {
                    i++
                }
                if (codeTokens.getOrNull(i)?.type == SqlTokenType.WORD &&
                    codeTokens[i].text(sql).equals("MATERIALIZED", ignoreCase = true)
                ) {
                    i++
                }
                if (codeTokens.getOrNull(i)?.type == SqlTokenType.LPAREN) {
                    i = skipBalancedParens(codeTokens, i)
                }
            } else {
                break
            }
            if (codeTokens.getOrNull(i)?.type == SqlTokenType.OPERATOR &&
                codeTokens[i].text(sql) == ","
            ) {
                i++
                continue
            }
            break
        }
        return codeTokens.getOrNull(i)?.takeIf { it.type == SqlTokenType.WORD }
            ?.text(sql)?.uppercase(Locale.ROOT).orEmpty()
    }

    private fun skipBalancedParens(tokens: List<SqlToken>, startIdx: Int): Int {
        var depth = 0
        var idx = startIdx
        while (idx < tokens.size) {
            when (tokens[idx].type) {
                SqlTokenType.LPAREN -> depth++
                SqlTokenType.RPAREN -> {
                    depth--
                    if (depth == 0) return idx + 1
                }
                else -> Unit
            }
            idx++
        }
        return tokens.size
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val file = File(config.filePath)
            if (!file.exists()) error("Файл не найден: ${config.filePath}")
            val tempDb = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            try {
                tempDb.rawQuery("SELECT sqlite_version()", null).use { c ->
                    if (c.moveToFirst()) "SQLite ${c.getString(0)}" else "SQLite"
                }
            } finally {
                tempDb.close()
            }
        }
    }

    override suspend fun connect(): Result<Unit> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            dbMutex.withLock {
                requireDb()
            }
            Unit
        }
    }

    override fun disconnect() {
        val op = activeOp.getAndSet(null)
        runCatching { op?.signal?.cancel() }
        val toClose = synchronized(dbLock) {
            val prev = db
            db = null
            prev
        }
        runCatching { toClose?.close() }
    }

    override fun isConnected(): Boolean = synchronized(dbLock) { db?.isOpen == true }

    override suspend fun getSchemas(): Result<List<String>> = withContext(Dispatchers.IO) {
        runSuspendCatching { listOf("main") }
    }

    override suspend fun getTables(schema: String?): Result<List<TableInfo>> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            dbMutex.withLock {
                val database = requireDb()
                val tables = mutableListOf<TableInfo>()
                val sql = """
                    SELECT name, type FROM sqlite_master
                    WHERE type IN ('table', 'view')
                      AND name NOT LIKE 'sqlite_%'
                    ORDER BY type ASC, name ASC
                """.trimIndent()
                database.rawQuery(sql, null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(0)
                        val type = if (cursor.getString(1).equals("view", ignoreCase = true)) {
                            TableType.VIEW
                        } else {
                            TableType.TABLE
                        }
                        val count = if (type == TableType.TABLE) {
                            runCatching {
                                database.rawQuery("SELECT COUNT(*) FROM ${quote(name)}", null).use { c2 ->
                                    if (c2.moveToFirst()) c2.getLong(0) else null
                                }
                            }.getOrNull()
                        } else {
                            null
                        }
                        tables.add(TableInfo(schema = "main", name = name, type = type, rowCount = count))
                    }
                }
                tables
            }
        }
    }

    override suspend fun getTableColumns(schema: String?, table: String): Result<List<ColumnInfo>> =
        withContext(Dispatchers.IO) {
            runSuspendCatching {
                dbMutex.withLock {
                    val database = requireDb()
                    val fkMap = mutableMapOf<String, String>()
                    runCatching {
                        database.rawQuery("PRAGMA foreign_key_list(${quote(table)})", null).use { fk ->
                            val fromIdx = fk.getColumnIndex("from")
                            val tableIdx = fk.getColumnIndex("table")
                            val toIdx = fk.getColumnIndex("to")
                            while (fk.moveToNext()) {
                                if (fromIdx >= 0 && tableIdx >= 0) {
                                    val fromCol = fk.getString(fromIdx) ?: continue
                                    val refTbl = fk.getString(tableIdx) ?: continue
                                    val toCol = if (toIdx >= 0 && !fk.isNull(toIdx)) fk.getString(toIdx) else null
                                    fkMap[fromCol] = if (toCol != null) "$refTbl($toCol)" else refTbl
                                }
                            }
                        }
                    }

                    var hasTableAutoInc = false
                    runCatching {
                        database.rawQuery(
                            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?",
                            arrayOf(table)
                        ).use { c ->
                            if (c.moveToFirst()) {
                                hasTableAutoInc = c.getString(0).orEmpty().uppercase(Locale.ROOT).contains("AUTOINCREMENT")
                            }
                        }
                    }

                    val cols = mutableListOf<ColumnInfo>()
                    val usedXInfo = runCatching {
                        database.rawQuery("PRAGMA table_xinfo(${quote(table)})", null).use { cursor ->
                            val nameIdx = cursor.getColumnIndex("name")
                            val typeIdx = cursor.getColumnIndex("type")
                            val notNullIdx = cursor.getColumnIndex("notnull")
                            val dfltIdx = cursor.getColumnIndex("dflt_value")
                            val pkIdx = cursor.getColumnIndex("pk")
                            val hiddenIdx = cursor.getColumnIndex("hidden")
                            if (nameIdx < 0 || hiddenIdx < 0) return@runCatching false
                            while (cursor.moveToNext()) {
                                val hidden = cursor.getInt(hiddenIdx)
                                if (hidden == 1) continue // internal hidden column
                                val name = cursor.getString(nameIdx)
                                val type = if (typeIdx >= 0) cursor.getString(typeIdx).orEmpty().ifBlank { "ANY" } else "ANY"
                                val notNull = notNullIdx >= 0 && cursor.getInt(notNullIdx) == 1
                                val defaultVal = if (dfltIdx >= 0) cursor.getString(dfltIdx) else null
                                val pk = pkIdx >= 0 && cursor.getInt(pkIdx) > 0
                                val isAutoInc = pk && hasTableAutoInc && INT_TYPE_REGEX.containsMatchIn(type.uppercase(Locale.ROOT))
                                val isGen = (hidden == 2 || hidden == 3)
                                cols.add(
                                    ColumnInfo(
                                        name = name,
                                        dataType = type,
                                        nullable = !notNull,
                                        isPrimaryKey = pk,
                                        defaultValue = defaultVal,
                                        foreignKeyRef = fkMap[name],
                                        isAutoIncrement = isAutoInc,
                                        isGenerated = isGen
                                    )
                                )
                            }
                            cols.isNotEmpty()
                        }
                    }.getOrDefault(false)

                    if (!usedXInfo) {
                        database.rawQuery("PRAGMA table_info(${quote(table)})", null).use { cursor ->
                            while (cursor.moveToNext()) {
                                val name = cursor.getString(1)
                                val type = cursor.getString(2).ifBlank { "ANY" }
                                val notNull = cursor.getInt(3) == 1
                                val defaultVal = cursor.getString(4)
                                val pk = cursor.getInt(5) > 0
                                val isAutoInc = pk && hasTableAutoInc && INT_TYPE_REGEX.containsMatchIn(type.uppercase(Locale.ROOT))
                                cols.add(
                                    ColumnInfo(
                                        name = name,
                                        dataType = type,
                                        nullable = !notNull,
                                        isPrimaryKey = pk,
                                        defaultValue = defaultVal,
                                        foreignKeyRef = fkMap[name],
                                        isAutoIncrement = isAutoInc,
                                        isGenerated = false
                                    )
                                )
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
                dbMutex.withLock {
                    val database = requireDb()
                    val indexes = mutableListOf<IndexInfo>()
                    database.rawQuery("PRAGMA index_list(${quote(table)})", null).use { cursor ->
                        while (cursor.moveToNext()) {
                            val idxName = cursor.getString(1)
                            val unique = cursor.getInt(2) == 1
                            val idxCols = mutableListOf<String>()
                            database.rawQuery("PRAGMA index_info(${quote(idxName)})", null).use { ic ->
                                while (ic.moveToNext()) {
                                    val colName = ic.getString(2)
                                    if (colName != null) idxCols.add(colName)
                                }
                            }
                            indexes.add(IndexInfo(name = idxName, columns = idxCols, unique = unique))
                        }
                    }
                    indexes
                }
            }
        }

    override suspend fun getTableDdl(schema: String?, table: String): Result<String> =
        withContext(Dispatchers.IO) {
            runSuspendCatching {
                dbMutex.withLock {
                    val database = requireDb()
                    val ddlParts = mutableListOf<String>()
                    database.rawQuery(
                        "SELECT sql FROM sqlite_master WHERE type IN ('table', 'view') AND name = ? AND sql IS NOT NULL",
                        arrayOf(table)
                    ).use { c ->
                        if (c.moveToFirst()) {
                            ddlParts.add(c.getString(0).trimEnd(';') + ";")
                        }
                    }
                    database.rawQuery(
                        "SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND sql IS NOT NULL",
                        arrayOf(table)
                    ).use { c ->
                        while (c.moveToNext()) {
                            ddlParts.add(c.getString(0).trimEnd(';') + ";")
                        }
                    }
                    if (ddlParts.isEmpty()) "-- DDL недоступен" else ddlParts.joinToString("\n\n")
                }
            }
        }

    override suspend fun getTableUndoSafety(schema: String?, table: String): Result<TableUndoSafety> =
        withContext(Dispatchers.IO) {
            runSuspendCatching {
                dbMutex.withLock {
                    val database = requireDb()
                    val warnings = mutableListOf<String>()

                    var hasPk = false
                    var hasBlob = false
                    var hasGeneratedOrAutoInc = false
                    val usedXInfo = runCatching {
                        database.rawQuery("PRAGMA table_xinfo(${quote(table)})", null).use { c ->
                            val typeIdx = c.getColumnIndex("type")
                            val pkIdx = c.getColumnIndex("pk")
                            val hiddenIdx = c.getColumnIndex("hidden")
                            if (typeIdx < 0 || pkIdx < 0 || hiddenIdx < 0) return@runCatching false
                            while (c.moveToNext()) {
                                val hidden = c.getInt(hiddenIdx)
                                if (hidden == 1) continue
                                val type = c.getString(typeIdx).orEmpty().uppercase(Locale.ROOT)
                                if (c.getInt(pkIdx) > 0) hasPk = true
                                if (type.contains("BLOB") || type.contains("BINARY") || type.contains("BYTEA")) {
                                    hasBlob = true
                                }
                                if (hidden == 2 || hidden == 3) {
                                    hasGeneratedOrAutoInc = true
                                }
                            }
                            true
                        }
                    }.getOrDefault(false)

                    if (!usedXInfo) {
                        database.rawQuery("PRAGMA table_info(${quote(table)})", null).use { c ->
                            while (c.moveToNext()) {
                                val type = c.getString(2).orEmpty().uppercase(Locale.ROOT)
                                if (c.getInt(5) > 0) hasPk = true
                                if (type.contains("BLOB") || type.contains("BINARY") || type.contains("BYTEA")) {
                                    hasBlob = true
                                }
                            }
                        }
                    }

                    runCatching {
                        database.rawQuery(
                            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?",
                            arrayOf(table)
                        ).use { c ->
                            if (c.moveToFirst()) {
                                val ddl = c.getString(0).orEmpty().uppercase(Locale.ROOT)
                                if (ddl.contains("AUTOINCREMENT") || ddl.contains("GENERATED ALWAYS")) {
                                    hasGeneratedOrAutoInc = true
                                }
                            }
                        }
                    }

                    var hasTriggersOrCascade = false
                    runCatching {
                        database.rawQuery(
                            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger' AND tbl_name = ?",
                            arrayOf(table)
                        ).use { c ->
                            if (c.moveToFirst() && c.getInt(0) > 0) {
                                hasTriggersOrCascade = true
                                warnings.add("Таблица содержит триггеры — откат (Undo) может быть неполным")
                            }
                        }
                    }

                    runCatching {
                        val allTables = mutableListOf<String>()
                        database.rawQuery(
                            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'",
                            null
                        ).use { c ->
                            while (c.moveToNext()) allTables.add(c.getString(0))
                        }
                        for (other in allTables) {
                            database.rawQuery("PRAGMA foreign_key_list(${quote(other)})", null).use { fk ->
                                val tableIdx = fk.getColumnIndex("table")
                                val onDelIdx = fk.getColumnIndex("on_delete")
                                if (tableIdx >= 0 && onDelIdx >= 0) {
                                    while (fk.moveToNext()) {
                                        if (fk.getString(tableIdx).equals(table, ignoreCase = true) &&
                                            fk.getString(onDelIdx).equals("CASCADE", ignoreCase = true)
                                        ) {
                                            hasTriggersOrCascade = true
                                            warnings.add("Таблица «$other» ссылается через ON DELETE CASCADE")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!hasPk) warnings.add("Отсутствует первичный ключ (PRIMARY KEY)")
                    if (hasBlob) warnings.add("Таблица содержит BLOB/бинарные колонки (не восстанавливаются при Undo)")
                    if (hasGeneratedOrAutoInc) warnings.add("Таблица содержит AUTOINCREMENT или GENERATED колонки")

                    TableUndoSafety(
                        hasPrimaryKey = hasPk,
                        hasCascadeDeleteOrTriggers = hasTriggersOrCascade,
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
            dbMutex.withLock {
                val safeLimit = limit.coerceAtLeast(1)
                val safeOffset = offset.coerceAtLeast(0)
                val database = requireDb()
                val whereParts = mutableListOf<String>()
                val bindArgs = mutableListOf<String>()

                if (!filterWhere.isNullOrBlank()) {
                    val trimmedFilter = filterWhere.trim()
                    if (config.readOnly) {
                        val strippedFilter = DataImporter.stripCommentsAndLiterals(trimmedFilter, DatabaseType.SQLITE)
                        if (strippedFilter.contains(';') || DataImporter.isWriteSql(trimmedFilter, DatabaseType.SQLITE)) {
                            throw SecurityException("Режим «Только чтение»: недопустимое выражение в фильтре WHERE")
                        }
                    }
                    // Wrap with newlines so a trailing '--' comment in filterWhere cannot swallow ')'
                    whereParts.add("(\n$trimmedFilter\n)")
                }

                val trimmedSearch = searchQuery?.trim().orEmpty()
                val useKotlinUnicodeFilter = trimmedSearch.isNotEmpty() &&
                    searchColumns.isNotEmpty() &&
                    trimmedSearch.any { it.code > 127 }

                if (trimmedSearch.isNotEmpty() && searchColumns.isNotEmpty() && !useKotlinUnicodeFilter) {
                    val orExpr = searchColumns.joinToString(" OR ") { col ->
                        when (searchOperator) {
                            SearchOperator.CONTAINS -> {
                                bindArgs.add("%${escapeLikePattern(trimmedSearch)}%")
                                "CAST(${quote(col)} AS TEXT) LIKE ? ESCAPE '\\'"
                            }
                            SearchOperator.EQUALS -> {
                                bindArgs.add(trimmedSearch)
                                "CAST(${quote(col)} AS TEXT) = ?"
                            }
                            SearchOperator.STARTS_WITH -> {
                                bindArgs.add("${escapeLikePattern(trimmedSearch)}%")
                                "CAST(${quote(col)} AS TEXT) LIKE ? ESCAPE '\\'"
                            }
                        }
                    }
                    whereParts.add("($orExpr)")
                }

                val whereSql = if (whereParts.isNotEmpty()) " WHERE ${whereParts.joinToString(" AND ")}" else ""
                val start = System.currentTimeMillis()

                if (useKotlinUnicodeFilter) {
                    val sb = StringBuilder("SELECT * FROM ${quote(table)}").append(whereSql)
                    if (!orderBy.isNullOrBlank()) {
                        sb.append(" ORDER BY ").append(quote(orderBy)).append(if (ascending) " ASC" else " DESC")
                    }
                    val needle = trimmedSearch.lowercase(Locale.getDefault())
                    database.rawQuery(
                        sb.toString(),
                        if (bindArgs.isEmpty()) null else bindArgs.toTypedArray()
                    ).use { cursor ->
                        val cols = cursor.columnNames.toList()
                        val searchIndices = searchColumns.mapNotNull { sc ->
                            cols.indexOfFirst { it.equals(sc, ignoreCase = true) }.takeIf { it >= 0 }
                        }.ifEmpty { cols.indices.toList() }

                        val colTypes = MutableList(cols.size) { "" }
                        val binaryCols = mutableSetOf<Int>()
                        val pageRows = mutableListOf<List<String?>>()
                        val pageBinaries = mutableListOf<Map<Int, ByteArray>>()
                        var anyBinary = false
                        var totalMatches = 0L

                        while (cursor.moveToNext()) {
                            val matches = searchIndices.any { idx ->
                                val type = cursor.getType(idx)
                                if (type == Cursor.FIELD_TYPE_BLOB) {
                                    binaryCols.add(idx)
                                    return@any false
                                }
                                if (type == Cursor.FIELD_TYPE_NULL) return@any false
                                val hay = readCursorValue(cursor, idx, type)?.lowercase(Locale.getDefault()) ?: return@any false
                                when (searchOperator) {
                                    SearchOperator.CONTAINS -> hay.contains(needle)
                                    SearchOperator.EQUALS -> hay == needle
                                    SearchOperator.STARTS_WITH -> hay.startsWith(needle)
                                }
                            }
                            if (matches) {
                                if (totalMatches >= safeOffset && pageRows.size < safeLimit) {
                                    val row = ArrayList<String?>(cols.size)
                                    var binMap: MutableMap<Int, ByteArray>? = null
                                    for (i in cols.indices) {
                                        val type = cursor.getType(i)
                                        if (type == Cursor.FIELD_TYPE_BLOB) {
                                            binaryCols.add(i)
                                        }
                                        if (colTypes[i].isEmpty() && type != Cursor.FIELD_TYPE_NULL) {
                                            colTypes[i] = cursorTypeLabel(type)
                                        }
                                        if (type == Cursor.FIELD_TYPE_BLOB) {
                                            val bytes = cursor.getBlob(i)
                                            if (bytes.size <= MAX_BINARY_CELL_BYTES) {
                                                if (binMap == null) binMap = mutableMapOf()
                                                binMap!![i] = bytes
                                                anyBinary = true
                                            }
                                            row.add("<BLOB ${bytes.size} bytes>")
                                        } else {
                                            row.add(readCursorValue(cursor, i, type))
                                        }
                                    }
                                    pageRows.add(row)
                                    pageBinaries.add(binMap ?: emptyMap())
                                }
                                totalMatches++
                            }
                        }
                        val elapsed = System.currentTimeMillis() - start
                        return@withLock QueryResult(
                            columns = cols,
                            columnTypes = colTypes,
                            rows = pageRows,
                            affectedRows = pageRows.size,
                            totalCount = totalMatches,
                            executionTimeMs = elapsed,
                            isTabular = true,
                            message = "Найдено строк: $totalMatches",
                            binaryColumnIndices = binaryCols.toSet(),
                            rowBinaryValues = if (anyBinary) pageBinaries else emptyList()
                        )
                    }
                }

                val totalCount = runCatching {
                    database.rawQuery(
                        "SELECT COUNT(*) FROM ${quote(table)}$whereSql",
                        if (bindArgs.isEmpty()) null else bindArgs.toTypedArray()
                    ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }
                }.getOrNull()

                val sb = StringBuilder("SELECT * FROM ${quote(table)}").append(whereSql)
                if (!orderBy.isNullOrBlank()) {
                    sb.append(" ORDER BY ").append(quote(orderBy)).append(if (ascending) " ASC" else " DESC")
                }
                sb.append(" LIMIT ").append(safeLimit).append(" OFFSET ").append(safeOffset)

                database.rawQuery(
                    sb.toString(),
                    if (bindArgs.isEmpty()) null else bindArgs.toTypedArray()
                ).use { cursor ->
                    val cols = cursor.columnNames.toList()
                    val rows = mutableListOf<List<String?>>()
                    val rowBinaries = mutableListOf<Map<Int, ByteArray>>()
                    var anyBinary = false
                    val colTypes = MutableList(cols.size) { "" }
                    val binaryCols = mutableSetOf<Int>()
                    while (cursor.moveToNext()) {
                        val row = ArrayList<String?>(cols.size)
                        var binMap: MutableMap<Int, ByteArray>? = null
                        for (i in cols.indices) {
                            val type = cursor.getType(i)
                            if (type == Cursor.FIELD_TYPE_BLOB) {
                                binaryCols.add(i)
                            }
                            if (colTypes[i].isEmpty() && type != Cursor.FIELD_TYPE_NULL) {
                                colTypes[i] = cursorTypeLabel(type)
                            }
                            if (type == Cursor.FIELD_TYPE_BLOB) {
                                val bytes = cursor.getBlob(i)
                                if (bytes.size <= MAX_BINARY_CELL_BYTES) {
                                    if (binMap == null) binMap = mutableMapOf()
                                    binMap!![i] = bytes
                                    anyBinary = true
                                }
                                row.add("<BLOB ${bytes.size} bytes>")
                            } else {
                                row.add(readCursorValue(cursor, i, type))
                            }
                        }
                        rows.add(row)
                        rowBinaries.add(binMap ?: emptyMap())
                    }
                    val elapsed = System.currentTimeMillis() - start
                    QueryResult(
                        columns = cols,
                        columnTypes = colTypes,
                        rows = rows,
                        affectedRows = rows.size,
                        totalCount = totalCount,
                        executionTimeMs = elapsed,
                        isTabular = true,
                        message = "Найдено строк: ${totalCount ?: rows.size}",
                        binaryColumnIndices = binaryCols.toSet(),
                        rowBinaryValues = if (anyBinary) rowBinaries else emptyList()
                    )
                }
            }
        }
    }

    private fun cursorTypeLabel(type: Int): String = when (type) {
        Cursor.FIELD_TYPE_INTEGER -> "INTEGER"
        Cursor.FIELD_TYPE_FLOAT -> "REAL"
        Cursor.FIELD_TYPE_STRING -> "TEXT"
        Cursor.FIELD_TYPE_BLOB -> "BLOB"
        else -> ""
    }

    override suspend fun executeQuery(
        sql: String,
        operationId: String?,
        maxRows: Int
    ): Result<QueryResult> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            dbMutex.withLock {
                val database = requireDb()
                val trimmed = sql.trim()
                if (trimmed.isEmpty()) {
                    return@withLock QueryResult(
                        columns = emptyList(),
                        rows = emptyList(),
                        isTabular = false,
                        message = "Пустой запрос"
                    )
                }
                if (config.readOnly && DataImporter.isWriteSql(trimmed, DatabaseType.SQLITE)) {
                    throw SecurityException("Режим только для чтения (Read-Only): изменение данных запрещено.")
                }

                val start = System.currentTimeMillis()
                val (mainVerb, hasReturning) = classifyStatement(trimmed)
                val firstKw = DataImporter.firstSqlKeyword(trimmed, DatabaseType.SQLITE).orEmpty()
                val isWriteCteWithoutReturning =
                    firstKw == "WITH" && mainVerb in setOf("INSERT", "UPDATE", "DELETE", "REPLACE") && !hasReturning
                val returnsRows = !isWriteCteWithoutReturning && (
                    mainVerb in setOf("SELECT", "PRAGMA", "EXPLAIN", "VALUES") ||
                        firstKw in setOf("PRAGMA", "EXPLAIN") ||
                        hasReturning
                    )
                val effectiveMaxRows = if (maxRows > 0) maxRows else sqlMaxRows

                if (returnsRows) {
                    val signal = CancellationSignal()
                    val op = ActiveOp(operationId, signal)
                    activeOp.set(op)
                    try {
                        database.rawQuery(trimmed, null, signal).use { cursor ->
                            val cols = cursor.columnNames.toList()
                            if (cols.isEmpty()) {
                                // SQLite rawQuery is lazy: force execution (e.g. PRAGMA x = y) via moveToFirst()
                                cursor.moveToFirst()
                                return@withLock QueryResult(
                                    columns = emptyList(),
                                    rows = emptyList(),
                                    affectedRows = 0,
                                    executionTimeMs = System.currentTimeMillis() - start,
                                    isTabular = false,
                                    message = "Команда выполнена успешно"
                                )
                            }
                            val rows = mutableListOf<List<String?>>()
                            val rowBinaries = mutableListOf<Map<Int, ByteArray>>()
                            var anyBinary = false
                            val colTypes = MutableList(cols.size) { "" }
                            val binaryCols = mutableSetOf<Int>()
                            var truncated = false
                            while (cursor.moveToNext()) {
                                if (rows.size >= effectiveMaxRows) {
                                    truncated = true
                                    break
                                }
                                val row = ArrayList<String?>(cols.size)
                                var binMap: MutableMap<Int, ByteArray>? = null
                                for (i in cols.indices) {
                                    val type = cursor.getType(i)
                                    if (type == Cursor.FIELD_TYPE_BLOB) {
                                        binaryCols.add(i)
                                    }
                                    if (colTypes[i].isEmpty() && type != Cursor.FIELD_TYPE_NULL) {
                                        colTypes[i] = cursorTypeLabel(type)
                                    }
                                    if (type == Cursor.FIELD_TYPE_BLOB) {
                                        val bytes = cursor.getBlob(i)
                                        if (bytes.size <= MAX_BINARY_CELL_BYTES) {
                                            if (binMap == null) binMap = mutableMapOf()
                                            binMap!![i] = bytes
                                            anyBinary = true
                                        }
                                        row.add("<BLOB ${bytes.size} bytes>")
                                    } else {
                                        row.add(readCursorValue(cursor, i, type))
                                    }
                                }
                                rows.add(row)
                                rowBinaries.add(binMap ?: emptyMap())
                            }
                            val elapsed = System.currentTimeMillis() - start
                            QueryResult(
                                columns = cols,
                                columnTypes = colTypes,
                                rows = rows,
                                affectedRows = rows.size,
                                executionTimeMs = elapsed,
                                isTabular = true,
                                message = if (truncated) "Показаны первые ${rows.size} строк (усечено)" else "Найдено строк: ${rows.size}",
                                truncated = truncated,
                                binaryColumnIndices = binaryCols.toSet(),
                                rowBinaryValues = if (anyBinary) rowBinaries else emptyList()
                            )
                        }
                    } finally {
                        activeOp.compareAndSet(op, null)
                    }
                } else {
                    val affected = if (isWriteCteWithoutReturning && mainVerb in setOf("INSERT", "REPLACE")) {
                        database.execSQL(trimmed)
                        readChangesCount(database)
                    } else {
                        val stmt = database.compileStatement(trimmed)
                        try {
                            when (mainVerb) {
                                "INSERT", "REPLACE" -> {
                                    val rowId = stmt.executeInsert()
                                    if (rowId == -1L) 0 else readChangesCount(database).coerceAtLeast(1)
                                }
                                "UPDATE", "DELETE" -> stmt.executeUpdateDelete()
                                else -> {
                                    stmt.execute()
                                    0
                                }
                            }
                        } finally {
                            stmt.close()
                        }
                    }
                    val elapsed = System.currentTimeMillis() - start
                    QueryResult(
                        columns = emptyList(),
                        rows = emptyList(),
                        affectedRows = affected,
                        executionTimeMs = elapsed,
                        isTabular = false,
                        message = if (affected > 0) "Успешно. Затронуто строк: $affected" else "Команда выполнена успешно"
                    )
                }
            }
        }
    }

    private fun readChangesCount(database: SQLiteDatabase): Int =
        runCatching {
            database.rawQuery("SELECT changes()", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
        }.getOrDefault(0)

    private fun readCursorValue(cursor: Cursor, index: Int, type: Int): String? {
        return when (type) {
            Cursor.FIELD_TYPE_NULL -> null
            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index).toString()
            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index).toString()
            Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
            Cursor.FIELD_TYPE_BLOB -> {
                val bytes = cursor.getBlob(index)
                "<BLOB ${bytes.size} bytes>"
            }
            else -> cursor.getString(index)
        }
    }

    override suspend fun explainQuery(sql: String, operationId: String?): Result<QueryResult> {
        return executeQuery("EXPLAIN QUERY PLAN ${sql.trim().trimEnd(';')}", operationId = operationId)
    }

    override fun cancelCurrentQuery(operationId: String?) {
        val op = activeOp.get() ?: return
        if (operationId == null || operationId == op.operationId) {
            cancelScope.launch {
                runCatching { op.signal.cancel() }
            }
        }
    }

    override suspend fun getColumnStats(schema: String?, table: String, column: String): Result<ColumnStats> =
        withContext(Dispatchers.IO) {
            runSuspendCatching {
                dbMutex.withLock {
                    val database = requireDb()
                    val qCol = quote(column)
                    val qTbl = quote(table)
                    val sql = """
                        SELECT
                            COUNT(*),
                            COUNT($qCol),
                            COUNT(DISTINCT $qCol),
                            MIN($qCol),
                            MAX($qCol),
                            AVG(CASE WHEN typeof($qCol) IN ('integer','real') THEN $qCol ELSE NULL END)
                        FROM $qTbl
                    """.trimIndent()
                    database.rawQuery(sql, null).use { c ->
                        if (c.moveToFirst()) {
                            val total = c.getLong(0)
                            val nonNull = c.getLong(1)
                            val distinct = c.getLong(2)
                            val minV = readCursorValue(c, 3, c.getType(3))
                            val maxV = readCursorValue(c, 4, c.getType(4))
                            val avgV = if (c.isNull(5)) null else String.format(Locale.US, "%.4f", c.getDouble(5)).trimEnd('0').trimEnd('.')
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
                        } else {
                            ColumnStats(column, 0, 0, 0, 0, null, null, null)
                        }
                    }
                }
            }
        }

    override suspend fun getServerMonitorData(): Result<ServerMonitorData> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val file = File(config.filePath)
            val sizeMb = if (file.exists()) file.length() / (1024.0 * 1024.0) else 0.0
            val tables = getTables("main").getOrDefault(emptyList())
            val tableSizes = tables.map { t ->
                TableSizeInfo(tableName = t.name, sizeMb = 0.0, rowCount = t.rowCount)
            }.sortedByDescending { it.rowCount ?: 0L }
            val ver = testConnection().getOrDefault("SQLite")
            ServerMonitorData(
                serverInfo = "$ver (${file.name})",
                totalSizeMb = sizeMb,
                processes = emptyList(),
                largestTables = tableSizes
            )
        }
    }

    override suspend fun killProcess(processId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("SQLite — локальный файл без серверных процессов"))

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
                dbMutex.withLock {
                    val database = requireDb()
                    require(primaryKeys.isNotEmpty()) { "Невозможно обновить строку без первичного ключа" }
                    if (primaryKeys.values.any { isBlobPlaceholder(it) }) {
                        error("Невозможно обновить строку: первичный ключ содержит бинарное значение без исходных байт")
                    }
                    val colTypes = fetchColumnTypes(database, table)
                    val setParts = mutableListOf<String>()
                    val whereParts = mutableListOf<String>()
                    val bindValues = mutableListOf<Any?>()
                    val bindIsBinary = mutableListOf<Boolean>()
                    val bindTypes = mutableListOf<String>()

                    updates.forEach { (col, v) ->
                        if (col in binaryUpdates) return@forEach
                        setParts.add("${quote(col)} = ?")
                        bindValues.add(v)
                        bindIsBinary.add(false)
                        bindTypes.add(colTypes[col.lowercase(Locale.ROOT)].orEmpty())
                    }
                    binaryUpdates.forEach { (col, bytes) ->
                        setParts.add("${quote(col)} = ?")
                        bindValues.add(bytes)
                        bindIsBinary.add(true)
                        bindTypes.add("BLOB")
                    }
                    primaryKeys.forEach { (k, v) ->
                        if (v == null) {
                            whereParts.add("${quote(k)} IS NULL")
                        } else {
                            whereParts.add("${quote(k)} = ?")
                            bindValues.add(v)
                            bindIsBinary.add(false)
                            bindTypes.add(colTypes[k.lowercase(Locale.ROOT)].orEmpty())
                        }
                    }
                    expectedValues?.forEach { (col, expectedVal) ->
                        if (col in primaryKeys) return@forEach
                        if (isBlobPlaceholder(expectedVal)) return@forEach
                        if (expectedVal == null) {
                            whereParts.add("${quote(col)} IS NULL")
                        } else {
                            whereParts.add("${quote(col)} = ?")
                            bindValues.add(expectedVal)
                            bindIsBinary.add(false)
                            bindTypes.add(colTypes[col.lowercase(Locale.ROOT)].orEmpty())
                        }
                    }
                    val sql = "UPDATE ${quote(table)} SET ${setParts.joinToString(", ")} WHERE ${whereParts.joinToString(" AND ")}"
                    database.beginTransaction()
                    try {
                        val stmt = database.compileStatement(sql)
                        val affected = try {
                            bindValues.forEachIndexed { idx, value ->
                                if (bindIsBinary[idx]) {
                                    val bytes = value as? ByteArray
                                    if (bytes == null) stmt.bindNull(idx + 1) else stmt.bindBlob(idx + 1, bytes)
                                } else {
                                    bindTypedValue(stmt, idx + 1, value as? String, bindTypes[idx])
                                }
                            }
                            stmt.executeUpdateDelete()
                        } catch (e: android.database.sqlite.SQLiteConstraintException) {
                            val msg = e.message.orEmpty()
                            if (msg.contains("FOREIGN KEY", ignoreCase = true) || msg.contains("787")) {
                                val firstCol = updates.keys.firstOrNull() ?: binaryUpdates.keys.firstOrNull().orEmpty()
                                val firstVal = updates.values.firstOrNull() ?: "NULL"
                                throw IllegalStateException("Нарушение внешнего ключа (FK): значение «$firstVal» отсутствует в связанной таблице для колонки $firstCol.")
                            }
                            throw e
                        } finally {
                            stmt.close()
                        }
                        if (affected > 1) {
                            throw IllegalStateException(
                                "Операция затронула бы $affected строк вместо 1 — отменено. Убедитесь, что у таблицы есть PRIMARY KEY."
                            )
                        }
                        database.setTransactionSuccessful()
                        affected
                    } finally {
                        database.endTransaction()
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
        return insertRowReturningKeys(schema, table, values).map { it.affectedRows }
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
                dbMutex.withLock {
                    val database = requireDb()
                    val pkCols = mutableListOf<String>()
                    val allColNames = mutableSetOf<String>()
                    val colTypes = mutableMapOf<String, String>()
                    var singlePkIsInteger = false
                    runCatching {
                        database.rawQuery("PRAGMA table_info(${quote(table)})", null).use { c ->
                            var pkCount = 0
                            var pkType = ""
                            while (c.moveToNext()) {
                                val name = c.getString(1)
                                val type = c.getString(2).orEmpty().trim().uppercase(Locale.ROOT)
                                allColNames.add(name.lowercase(Locale.ROOT))
                                colTypes[name.lowercase(Locale.ROOT)] = type
                                if (c.getInt(5) > 0) {
                                    pkCols.add(name)
                                    pkCount++
                                    pkType = type
                                }
                            }
                            singlePkIsInteger = (pkCount == 1 && pkType == "INTEGER")
                        }
                    }
                    var tableDdl = ""
                    runCatching {
                        database.rawQuery(
                            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?",
                            arrayOf(table)
                        ).use { c ->
                            if (c.moveToFirst()) tableDdl = c.getString(0).orEmpty()
                        }
                    }
                    val isWithoutRowId = tableDdl.uppercase(Locale.ROOT).contains("WITHOUT ROWID")
                    if (singlePkIsInteger && isIntegerPrimaryKeyDesc(tableDdl)) {
                        // In SQLite, INTEGER PRIMARY KEY DESC is NOT a rowid alias
                        singlePkIsInteger = false
                    }
                    val hasShadowedRowId = "rowid" in allColNames

                    val allCols = (values.keys + binaryValues.keys).distinct()
                    val hasUntypedNumericVal = allCols.any { col ->
                        col !in binaryValues && isUntypedNumeric(values[col], colTypes[col.lowercase(Locale.ROOT)].orEmpty())
                    }
                    val baseSql = if (allCols.isEmpty()) {
                        "INSERT INTO ${quote(table)} DEFAULT VALUES"
                    } else {
                        val colList = allCols.joinToString(", ") { quote(it) }
                        val placeholders = allCols.joinToString(", ") { "?" }
                        "INSERT INTO ${quote(table)} ($colList) VALUES ($placeholders)"
                    }

                    // Prefer INSERT ... RETURNING <pkCols> when supported and no untyped numeric bindings need bindLong/bindDouble
                    if (pkCols.isNotEmpty() && binaryValues.isEmpty() && !hasUntypedNumericVal) {
                        val nonNullArgs = mutableListOf<String>()
                        val returningBaseSql = if (allCols.isEmpty()) {
                            "INSERT INTO ${quote(table)} DEFAULT VALUES"
                        } else {
                            val colList = allCols.joinToString(", ") { quote(it) }
                            val valueExprs = allCols.joinToString(", ") { col ->
                                val v = values[col]
                                if (v == null) {
                                    "NULL"
                                } else {
                                    nonNullArgs.add(v)
                                    "?"
                                }
                            }
                            "INSERT INTO ${quote(table)} ($colList) VALUES ($valueExprs)"
                        }
                        val returningSql = "$returningBaseSql RETURNING ${pkCols.joinToString(", ") { quote(it) }}"
                        try {
                            return@withLock database.rawQuery(
                                returningSql,
                                if (nonNullArgs.isEmpty()) null else nonNullArgs.toTypedArray()
                            ).use { c ->
                                val returned = linkedMapOf<String, String?>()
                                if (c.moveToFirst()) {
                                    pkCols.forEachIndexed { idx, pkName ->
                                        returned[pkName] = if (c.isNull(idx)) null else readCursorValue(c, idx, c.getType(idx))
                                    }
                                    InsertResult(affectedRows = 1, generatedKeys = returned)
                                } else {
                                    InsertResult(affectedRows = 0, generatedKeys = emptyMap())
                                }
                            }
                        } catch (e: android.database.sqlite.SQLiteException) {
                            val msg = e.message.orEmpty()
                            val isReturningUnsupported = msg.contains("syntax error", ignoreCase = true) ||
                                msg.contains("RETURNING", ignoreCase = true)
                            if (!isReturningUnsupported) {
                                throw e
                            }
                        }
                    }

                    val stmt = database.compileStatement(baseSql)
                    val rowId = try {
                        allCols.forEachIndexed { idx, col ->
                            if (col in binaryValues) {
                                val bytes = binaryValues[col]
                                if (bytes == null) stmt.bindNull(idx + 1) else stmt.bindBlob(idx + 1, bytes)
                            } else {
                                bindTypedValue(stmt, idx + 1, values[col], colTypes[col.lowercase(Locale.ROOT)].orEmpty())
                            }
                        }
                        stmt.executeInsert()
                    } finally {
                        stmt.close()
                    }

                    if (rowId == -1L) {
                        return@withLock InsertResult(affectedRows = 0, generatedKeys = emptyMap())
                    }

                    val generatedKeys = linkedMapOf<String, String?>()
                    if (!isWithoutRowId && !hasShadowedRowId && pkCols.isNotEmpty() && singlePkIsInteger) {
                        generatedKeys[pkCols[0]] = rowId.toString()
                    } else if (!isWithoutRowId && !hasShadowedRowId && pkCols.isNotEmpty()) {
                        val selectCols = pkCols.joinToString(", ") { quote(it) }
                        runCatching {
                            database.rawQuery(
                                "SELECT $selectCols FROM ${quote(table)} WHERE rowid = ?",
                                arrayOf(rowId.toString())
                            ).use { c ->
                                if (c.moveToFirst()) {
                                    pkCols.forEachIndexed { idx, pkName ->
                                        generatedKeys[pkName] = readCursorValue(c, idx, c.getType(idx))
                                    }
                                }
                            }
                        }
                    }
                    InsertResult(affectedRows = 1, generatedKeys = generatedKeys)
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
                dbMutex.withLock {
                    val database = requireDb()
                    require(pkValues.isNotEmpty()) { "Невозможно удалить строку без первичного ключа" }
                    if (pkValues.values.any { isBlobPlaceholder(it) }) {
                        error("Невозможно удалить строку: первичный ключ содержит бинарное значение без исходных байт")
                    }
                    val colTypes = fetchColumnTypes(database, table)
                    val whereParts = mutableListOf<String>()
                    val args = mutableListOf<String>()
                    val argTypes = mutableListOf<String>()
                    pkValues.forEach { (k, v) ->
                        if (v == null) {
                            whereParts.add("${quote(k)} IS NULL")
                        } else {
                            whereParts.add("${quote(k)} = ?")
                            args.add(v)
                            argTypes.add(colTypes[k.lowercase(Locale.ROOT)].orEmpty())
                        }
                    }
                    expectedValues?.forEach { (col, expectedVal) ->
                        if (col in pkValues) return@forEach
                        if (isBlobPlaceholder(expectedVal)) return@forEach
                        if (expectedVal == null) {
                            whereParts.add("${quote(col)} IS NULL")
                        } else {
                            whereParts.add("${quote(col)} = ?")
                            args.add(expectedVal)
                            argTypes.add(colTypes[col.lowercase(Locale.ROOT)].orEmpty())
                        }
                    }
                    val sql = "DELETE FROM ${quote(table)} WHERE ${whereParts.joinToString(" AND ")}"
                    database.beginTransaction()
                    try {
                        val stmt = database.compileStatement(sql)
                        val affected = try {
                            args.forEachIndexed { idx, value ->
                                bindTypedValue(stmt, idx + 1, value, argTypes[idx])
                            }
                            stmt.executeUpdateDelete()
                        } finally {
                            stmt.close()
                        }
                        if (affected > 1) {
                            throw IllegalStateException(
                                "Операция затронула бы $affected строк вместо 1 — отменено. Убедитесь, что у таблицы есть PRIMARY KEY."
                            )
                        }
                        database.setTransactionSuccessful()
                        affected
                    } finally {
                        database.endTransaction()
                    }
                }
            }
        }
    }

    companion object {
        private const val MAX_BINARY_CELL_BYTES = 256 * 1024
        private val INT_TYPE_REGEX = Regex("""\b(TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT|INT2|INT4|INT8)\b""")
        private val REAL_TYPE_REGEX = Regex("""\b(REAL|FLOAT|DOUBLE)\b""")
        private val CANONICAL_INT_REGEX = Regex("""^-?(?:0|[1-9]\d*)$""")
        private val CANONICAL_NUM_REGEX = Regex("""^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?$""")
        private val CANONICAL_DECIMAL_REGEX = Regex("""^-?(?:0|[1-9]\d*)\.\d+(?:[eE][+-]?\d+)?$""")
    }
}
