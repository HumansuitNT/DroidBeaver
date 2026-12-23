package com.droidbeaver.app.engine

import com.droidbeaver.app.model.ColumnInfo
import com.droidbeaver.app.model.ColumnStats
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.IndexInfo
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.ServerMonitorData
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableUndoSafety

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

    suspend fun executeQuery(sql: String): Result<QueryResult>
    suspend fun explainQuery(sql: String): Result<QueryResult>
    fun cancelCurrentQuery()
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

    suspend fun insertRow(
        schema: String?,
        table: String,
        values: Map<String, String?>
    ): Result<Int>

    suspend fun deleteRow(
        schema: String?,
        table: String,
        pkValues: Map<String, String?>
    ): Result<Int>
}
