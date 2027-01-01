package com.droidbeaver.app.engine

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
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
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableSizeInfo
import com.droidbeaver.app.model.TableType
import com.droidbeaver.app.model.TableUndoSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class SqliteDatabaseSession(
    override val config: ConnectionConfig
) : DatabaseSession {

    private var db: SQLiteDatabase? = null
    @Volatile
    private var activeCancellationSignal: CancellationSignal? = null
    @Volatile
    private var activeOperationId: String? = null
    private var sqlMaxRows: Int = 1000

    override fun applyRuntimeSettings(connectTimeoutSec: Int, queryTimeoutSec: Int, maxRows: Int) {
        this.sqlMaxRows = maxRows.coerceIn(100, 10000)
    }

    private fun quote(identifier: String): String = "\"${identifier.replace("\"", "\"\"")}\""

    private fun requireDb(): SQLiteDatabase {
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

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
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
        runCatching {
            requireDb()
            Unit
        }
    }

    override fun disconnect() {
        try {
            db?.close()
        } catch (_: Exception) {
        }
        db = null
    }

    override fun isConnected(): Boolean = db?.isOpen == true

    override suspend fun getSchemas(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching { listOf("main") }
    }

    override suspend fun getTables(schema: String?): Result<List<TableInfo>> = withContext(Dispatchers.IO) {
        runCatching {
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
                    val count = runCatching {
                        database.rawQuery("SELECT COUNT(*) FROM ${quote(name)}", null).use { c2 ->
                            if (c2.moveToFirst()) c2.getLong(0) else null
                        }
                    }.getOrNull()
                    tables.add(TableInfo(schema = "main", name = name, type = type, rowCount = count))
                }
            }
            tables
        }
    }

    override suspend fun getTableColumns(schema: String?, table: String): Result<List<ColumnInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val database = requireDb()
                val fkMap = mutableMapOf<String, String>()
                runCatching {
                    database.rawQuery("PRAGMA foreign_key_list(${quote(table)})", null).use { fk ->
                        val fromIdx = fk.getColumnIndex("from")
                        val tableIdx = fk.getColumnIndex("table")
                        val toIdx = fk.getColumnIndex("to")
                        while (fk.moveToNext()) {
                            if (fromIdx >= 0 && tableIdx >= 0 && toIdx >= 0) {
                                fkMap[fk.getString(fromIdx)] = "${fk.getString(tableIdx)}(${fk.getString(toIdx)})"
                            }
                        }
                    }
                }

                val generatedCols = mutableSetOf<String>()
                runCatching {
                    database.rawQuery("PRAGMA table_xinfo(${quote(table)})", null).use { c ->
                        val nameIdx = c.getColumnIndex("name")
                        val hiddenIdx = c.getColumnIndex("hidden")
                        if (nameIdx >= 0 && hiddenIdx >= 0) {
                            while (c.moveToNext()) {
                                val hidden = c.getInt(hiddenIdx)
                                if (hidden == 2 || hidden == 3) {
                                    generatedCols.add(c.getString(nameIdx))
                                }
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
                            val isAutoInc = pk && hasTableAutoInc && type.uppercase(Locale.ROOT).contains("INT")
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
                            val isAutoInc = pk && hasTableAutoInc && type.uppercase(Locale.ROOT).contains("INT")
                            cols.add(
                                ColumnInfo(
                                    name = name,
                                    dataType = type,
                                    nullable = !notNull,
                                    isPrimaryKey = pk,
                                    defaultValue = defaultVal,
                                    foreignKeyRef = fkMap[name],
                                    isAutoIncrement = isAutoInc,
                                    isGenerated = name in generatedCols
                                )
                            )
                        }
                    }
                }
                cols
            }
        }

    override suspend fun getTableIndexes(schema: String?, table: String): Result<List<IndexInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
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

    override suspend fun getTableDdl(schema: String?, table: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val database = requireDb()
                val ddlParts = mutableListOf<String>()
                database.rawQuery(
                    "SELECT sql FROM sqlite_master WHERE name = ? AND sql IS NOT NULL",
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

    override suspend fun getTableUndoSafety(schema: String?, table: String): Result<TableUndoSafety> =
        withContext(Dispatchers.IO) {
            runCatching {
                val database = requireDb()
                val warnings = mutableListOf<String>()

                // 1. Primary key & BLOB columns & generated columns
                var hasPk = false
                var hasBlob = false
                var hasGeneratedOrAutoInc = false
                database.rawQuery("PRAGMA table_info(${quote(table)})", null).use { c ->
                    while (c.moveToNext()) {
                        val type = c.getString(2).orEmpty().uppercase(Locale.ROOT)
                        if (c.getInt(5) > 0) hasPk = true
                        if (type.contains("BLOB") || type.contains("BINARY") || type.contains("BYTEA")) {
                            hasBlob = true
                        }
                    }
                }
                runCatching {
                    database.rawQuery("PRAGMA table_xinfo(${quote(table)})", null).use { c ->
                        val hiddenIdx = c.getColumnIndex("hidden")
                        if (hiddenIdx >= 0) {
                            while (c.moveToNext()) {
                                val hidden = c.getInt(hiddenIdx)
                                if (hidden == 2 || hidden == 3) {
                                    hasGeneratedOrAutoInc = true
                                }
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

                // 2. Triggers on this table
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

                // 3. Incoming ON DELETE CASCADE foreign keys referencing this table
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
                whereParts.add("($trimmedFilter)")
            }

            val trimmedSearch = searchQuery?.trim().orEmpty()
            val useKotlinUnicodeFilter = trimmedSearch.isNotEmpty() &&
                searchColumns.isNotEmpty() &&
                trimmedSearch.any { it.code > 127 }

            if (trimmedSearch.isNotEmpty() && searchColumns.isNotEmpty() && !useKotlinUnicodeFilter) {
                val orExpr = searchColumns.joinToString(" OR ") { col ->
                    when (searchOperator) {
                        SearchOperator.CONTAINS -> {
                            bindArgs.add("%$trimmedSearch%")
                            "CAST(${quote(col)} AS TEXT) LIKE ?"
                        }
                        SearchOperator.EQUALS -> {
                            bindArgs.add(trimmedSearch)
                            "CAST(${quote(col)} AS TEXT) = ?"
                        }
                        SearchOperator.STARTS_WITH -> {
                            bindArgs.add("$trimmedSearch%")
                            "CAST(${quote(col)} AS TEXT) LIKE ?"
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
                            if (totalMatches >= offset && pageRows.size < limit) {
                                val row = ArrayList<String?>(cols.size)
                                var binMap: MutableMap<Int, ByteArray>? = null
                                for (i in cols.indices) {
                                    val type = cursor.getType(i)
                                    if (type == Cursor.FIELD_TYPE_BLOB) {
                                        binaryCols.add(i)
                                    }
                                    if (colTypes[i].isEmpty() && type != Cursor.FIELD_TYPE_NULL) {
                                        colTypes[i] = when (type) {
                                            Cursor.FIELD_TYPE_INTEGER -> "INTEGER"
                                            Cursor.FIELD_TYPE_FLOAT -> "REAL"
                                            Cursor.FIELD_TYPE_STRING -> "TEXT"
                                            Cursor.FIELD_TYPE_BLOB -> "BLOB"
                                            else -> ""
                                        }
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
                    return@runCatching QueryResult(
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
            sb.append(" LIMIT ").append(limit).append(" OFFSET ").append(offset)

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
                            colTypes[i] = when (type) {
                                Cursor.FIELD_TYPE_INTEGER -> "INTEGER"
                                Cursor.FIELD_TYPE_FLOAT -> "REAL"
                                Cursor.FIELD_TYPE_STRING -> "TEXT"
                                Cursor.FIELD_TYPE_BLOB -> "BLOB"
                                else -> ""
                            }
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

    override suspend fun executeQuery(
        sql: String,
        operationId: String?,
        maxRows: Int
    ): Result<QueryResult> = withContext(Dispatchers.IO) {
        runCatching {
            val database = requireDb()
            val trimmed = sql.trim()
            if (trimmed.isEmpty()) {
                return@runCatching QueryResult(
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
            val firstKw = DataImporter.firstSqlKeyword(trimmed, DatabaseType.SQLITE).orEmpty()
            val codeOnly = DataImporter.stripCommentsAndLiterals(trimmed, DatabaseType.SQLITE)
            val hasReturning = Regex("\\bRETURNING\\b", RegexOption.IGNORE_CASE).containsMatchIn(codeOnly)
            val returnsRows = firstKw in setOf("SELECT", "PRAGMA", "WITH", "EXPLAIN", "VALUES") || hasReturning
            val effectiveMaxRows = if (maxRows > 0) maxRows else sqlMaxRows

            if (returnsRows) {
                val signal = CancellationSignal()
                activeOperationId = operationId
                activeCancellationSignal = signal
                try {
                    database.rawQuery(trimmed, null, signal).use { cursor ->
                        val cols = cursor.columnNames.toList()
                        if (cols.isEmpty()) {
                            return@runCatching QueryResult(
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
                                    colTypes[i] = when (type) {
                                        Cursor.FIELD_TYPE_INTEGER -> "INTEGER"
                                        Cursor.FIELD_TYPE_FLOAT -> "REAL"
                                        Cursor.FIELD_TYPE_STRING -> "TEXT"
                                        Cursor.FIELD_TYPE_BLOB -> "BLOB"
                                        else -> ""
                                    }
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
                    if (activeCancellationSignal === signal) {
                        activeCancellationSignal = null
                        activeOperationId = null
                    }
                }
            } else {
                val stmt = database.compileStatement(trimmed)
                val affected = try {
                    if (firstKw == "INSERT") {
                        val rowId = stmt.executeInsert()
                        if (rowId == -1L) 0 else 1
                    } else if (firstKw == "UPDATE" || firstKw == "DELETE") {
                        stmt.executeUpdateDelete()
                    } else {
                        stmt.execute()
                        0
                    }
                } finally {
                    stmt.close()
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

    override suspend fun explainQuery(sql: String): Result<QueryResult> {
        return executeQuery("EXPLAIN QUERY PLAN ${sql.trim().trimEnd(';')}")
    }

    override fun cancelCurrentQuery(operationId: String?) {
        if (operationId == null || operationId == activeOperationId) {
            runCatching { activeCancellationSignal?.cancel() }
        }
    }

    override suspend fun getColumnStats(schema: String?, table: String, column: String): Result<ColumnStats> =
        withContext(Dispatchers.IO) {
            runCatching {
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
                        val minV = if (c.isNull(3)) null else c.getString(3)
                        val maxV = if (c.isNull(4)) null else c.getString(4)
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

    override suspend fun getServerMonitorData(): Result<ServerMonitorData> = withContext(Dispatchers.IO) {
        runCatching {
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
    ): Result<Int> = updateRow(schema, table, pkValues, mapOf(column to newValue))

    private fun isBlobPlaceholder(value: String?): Boolean =
        value != null && value.startsWith("<BLOB ") && value.endsWith(" bytes>")

    override suspend fun updateRow(
        schema: String?,
        table: String,
        primaryKeys: Map<String, String?>,
        updates: Map<String, String?>
    ): Result<Int> = updateRow(
        schema = schema,
        table = table,
        primaryKeys = primaryKeys,
        updates = updates,
        expectedValues = null,
        binaryUpdates = emptyMap()
    )

    override suspend fun updateRow(
        schema: String?,
        table: String,
        primaryKeys: Map<String, String?>,
        updates: Map<String, String?>,
        expectedValues: Map<String, String?>?,
        binaryUpdates: Map<String, ByteArray?>
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            if (updates.isEmpty() && binaryUpdates.isEmpty()) return@runCatching 0
            val database = requireDb()
            require(primaryKeys.isNotEmpty()) { "Невозможно обновить строку без первичного ключа" }
            if (primaryKeys.values.any { isBlobPlaceholder(it) }) {
                error("Невозможно обновить строку: первичный ключ содержит бинарное значение без исходных байт")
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
                    whereParts.add("${quote(col)} = ?")
                    bindValues.add(expectedVal)
                    bindIsBinary.add(false)
                }
            }
            val sql = "UPDATE ${quote(table)} SET ${setParts.joinToString(", ")} WHERE ${whereParts.joinToString(" AND ")}"
            database.beginTransaction()
            try {
                val stmt = database.compileStatement(sql)
                val affected = try {
                    bindValues.forEachIndexed { idx, value ->
                        when {
                            bindIsBinary[idx] -> {
                                val bytes = value as? ByteArray
                                if (bytes == null) stmt.bindNull(idx + 1) else stmt.bindBlob(idx + 1, bytes)
                            }
                            value == null -> stmt.bindNull(idx + 1)
                            else -> stmt.bindString(idx + 1, value as String)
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

    override suspend fun insertRow(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<Int> = insertRowReturningKeys(schema, table, values).map { it.affectedRows }

    override suspend fun insertRowReturningKeys(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<InsertResult> = insertRowReturningKeys(schema, table, values, emptyMap())

    override suspend fun insertRowReturningKeys(
        schema: String?,
        table: String,
        values: Map<String, String?>,
        binaryValues: Map<String, ByteArray>
    ): Result<InsertResult> = withContext(Dispatchers.IO) {
        runCatching {
            val database = requireDb()
            val pkCols = mutableListOf<String>()
            val allColNames = mutableSetOf<String>()
            var singlePkIsInteger = false
            runCatching {
                database.rawQuery("PRAGMA table_info(${quote(table)})", null).use { c ->
                    var pkCount = 0
                    var pkType = ""
                    while (c.moveToNext()) {
                        val name = c.getString(1)
                        val type = c.getString(2).orEmpty().trim().uppercase(Locale.ROOT)
                        allColNames.add(name.lowercase(Locale.ROOT))
                        if (c.getInt(5) > 0) {
                            pkCols.add(name)
                            pkCount++
                            pkType = type
                        }
                    }
                    singlePkIsInteger = (pkCount == 1 && pkType == "INTEGER")
                }
            }
            val isWithoutRowId = runCatching {
                database.rawQuery(
                    "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?",
                    arrayOf(table)
                ).use { c ->
                    c.moveToFirst() && c.getString(0).orEmpty().uppercase(Locale.ROOT).contains("WITHOUT ROWID")
                }
            }.getOrDefault(false)
            val hasShadowedRowId = "rowid" in allColNames

            val allCols = (values.keys + binaryValues.keys).distinct()
            val baseSql = if (allCols.isEmpty()) {
                "INSERT INTO ${quote(table)} DEFAULT VALUES"
            } else {
                val colList = allCols.joinToString(", ") { quote(it) }
                val placeholders = allCols.joinToString(", ") { "?" }
                "INSERT INTO ${quote(table)} ($colList) VALUES ($placeholders)"
            }

            // Prefer INSERT ... RETURNING <pkCols> when supported (SQLite 3.35+ / Android API 35+)
            if (pkCols.isNotEmpty() && binaryValues.isEmpty()) {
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
                    return@runCatching database.rawQuery(
                        returningSql,
                        if (nonNullArgs.isEmpty()) null else nonNullArgs.toTypedArray()
                    ).use { c ->
                        val returned = linkedMapOf<String, String?>()
                        if (c.moveToFirst()) {
                            pkCols.forEachIndexed { idx, pkName ->
                                returned[pkName] = if (c.isNull(idx)) null else c.getString(idx)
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
                    // Fall through to legacy compileStatement path for older SQLite without RETURNING
                }
            }

            // Fallback for older SQLite without RETURNING or with binary bindings
            val stmt = database.compileStatement(baseSql)
            val rowId = try {
                allCols.forEachIndexed { idx, col ->
                    when {
                        col in binaryValues -> {
                            val bytes = binaryValues[col]
                            if (bytes == null) stmt.bindNull(idx + 1) else stmt.bindBlob(idx + 1, bytes)
                        }
                        values[col] == null -> stmt.bindNull(idx + 1)
                        else -> stmt.bindString(idx + 1, values[col])
                    }
                }
                stmt.executeInsert()
            } finally {
                stmt.close()
            }

            if (rowId == -1L) {
                return@runCatching InsertResult(affectedRows = 0, generatedKeys = emptyMap())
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
                                generatedKeys[pkName] = if (c.isNull(idx)) null else c.getString(idx)
                            }
                        }
                    }
                }
            }
            // Note: if rowid is shadowed or table is WITHOUT ROWID and RETURNING wasn't available,
            // return emptyMap() rather than risking a wrong row lookup (#9).
            InsertResult(affectedRows = 1, generatedKeys = generatedKeys)
        }
    }

    override suspend fun deleteRow(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>
    ): Result<Int> = deleteRow(schema, table, pkValues, expectedValues = null)

    override suspend fun deleteRow(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        expectedValues: Map<String, String?>?
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val database = requireDb()
            require(pkValues.isNotEmpty()) { "Невозможно удалить строку без первичного ключа" }
            if (pkValues.values.any { isBlobPlaceholder(it) }) {
                error("Невозможно удалить строку: первичный ключ содержит бинарное значение без исходных байт")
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
                    whereParts.add("${quote(col)} = ?")
                    args.add(expectedVal)
                }
            }
            val sql = "DELETE FROM ${quote(table)} WHERE ${whereParts.joinToString(" AND ")}"
            database.beginTransaction()
            try {
                val stmt = database.compileStatement(sql)
                val affected = try {
                    args.forEachIndexed { idx, value -> stmt.bindString(idx + 1, value) }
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

    companion object {
        private const val MAX_BINARY_CELL_BYTES = 256 * 1024
    }
}
