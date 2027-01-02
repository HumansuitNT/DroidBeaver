package com.droidbeaver.app.engine

import com.droidbeaver.app.model.ColumnInfo
import com.droidbeaver.app.model.ColumnStats
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.IndexInfo
import com.droidbeaver.app.model.InsertResult
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.ServerMonitorData
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableUndoSafety

import kotlinx.coroutines.CancellationException

inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}

interface DatabaseSession {
    val config: ConnectionConfig

    fun applyRuntimeSettings(connectTimeoutSec: Int, queryTimeoutSec: Int, maxRows: Int) {}

    suspend fun testConnection(): Result<String>
    suspend fun connect(): Result<Unit>
    fun disconnect()
    fun isConnected(): Boolean

    suspend fun getSchemas(): Result<List<String>>
    suspend fun getTables(schema: String?): Result<List<TableInfo>>
    suspend fun getTableColumns(schema: String?, table: String): Result<List<ColumnInfo>>
    suspend fun getTableIndexes(schema: String?, table: String): Result<List<IndexInfo>>
    suspend fun getTableDdl(schema: String?, table: String): Result<String>
    suspend fun getTableUndoSafety(schema: String?, table: String): Result<TableUndoSafety> =
        Result.success(TableUndoSafety())

    suspend fun getTableData(
        schema: String?,
        table: String,
        limit: Int = 100,
        offset: Int = 0,
        orderBy: String? = null,
        ascending: Boolean = true,
        filterWhere: String? = null,
        searchQuery: String? = null,
        searchColumns: List<String> = emptyList(),
        searchOperator: SearchOperator = SearchOperator.CONTAINS
    ): Result<QueryResult>

    suspend fun executeQuery(
        sql: String,
        operationId: String? = null,
        maxRows: Int = 500
    ): Result<QueryResult>

    suspend fun executeQueryResults(
        sql: String,
        operationId: String? = null,
        maxRows: Int = 500
    ): Result<List<QueryResult>> = executeQuery(sql, operationId, maxRows).map { listOf(it) }

    suspend fun explainQuery(sql: String, operationId: String? = null): Result<QueryResult>
    fun cancelCurrentQuery(operationId: String? = null)
    suspend fun getColumnStats(schema: String?, table: String, column: String): Result<ColumnStats>

    suspend fun getServerMonitorData(): Result<ServerMonitorData>
    suspend fun killProcess(processId: String): Result<Unit>

    suspend fun updateCell(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        column: String,
        newValue: String?
    ): Result<Int>

    val currentDbIndex: Int get() = 0

    suspend fun updateRow(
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

    suspend fun updateRow(
        schema: String?,
        table: String,
        primaryKeys: Map<String, String?>,
        updates: Map<String, String?>,
        expectedValues: Map<String, String?>? = null,
        binaryUpdates: Map<String, ByteArray?> = emptyMap()
    ): Result<Int> = runSuspendCatching {
        if (updates.isEmpty() && binaryUpdates.isEmpty()) return@runSuspendCatching 0
        var lastAffected = 0
        var currentPk = primaryKeys
        for ((col, newVal) in updates) {
            lastAffected = updateCell(schema, table, currentPk, col, newVal).getOrThrow()
            if (col in currentPk) {
                currentPk = currentPk.toMutableMap().apply { put(col, newVal) }
            }
        }
        lastAffected
    }

    suspend fun insertRow(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<Int>

    suspend fun insertRowReturningKeys(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<InsertResult> = insertRowReturningKeys(schema, table, values, emptyMap())

    suspend fun insertRowReturningKeys(
        schema: String?,
        table: String,
        values: Map<String, String?>,
        binaryValues: Map<String, ByteArray> = emptyMap()
    ): Result<InsertResult> = insertRow(schema, table, values).map { affected ->
        InsertResult(affectedRows = affected)
    }

    suspend fun deleteRow(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>
    ): Result<Int>

    suspend fun deleteRow(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>,
        expectedValues: Map<String, String?>?
    ): Result<Int> = deleteRow(schema, table, pkValues)
}
