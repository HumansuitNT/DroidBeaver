package com.droidbeaver.app.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.QueryResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class ExportFormat(val label: String, val ext: String, val mime: String) {
    CSV("CSV", "csv", "text/csv"),
    JSON("JSON", "json", "application/json"),
    SQL("SQL INSERT", "sql", "text/plain")
}

object DataExporter {

    fun formatResult(
        result: QueryResult,
        tableName: String,
        format: ExportFormat,
        dbType: DatabaseType = DatabaseType.MYSQL
    ): String = when (format) {
        ExportFormat.CSV -> toCsv(result)
        ExportFormat.JSON -> toJson(result)
        ExportFormat.SQL -> toSqlInserts(result, tableName, dbType)
    }

    private fun deduplicateColumnLabels(columns: List<String>): List<String> {
        val reserved = columns.toSet()
        val used = mutableSetOf<String>()
        return columns.map { raw ->
            val candidate = if (used.add(raw)) {
                raw
            } else {
                var suffix = 2
                var next = "${raw}_$suffix"
                while (next in used || next in reserved) {
                    suffix++
                    next = "${raw}_$suffix"
                }
                used.add(next)
                next
            }
            candidate
        }
    }

    fun formatSingleRowAsJson(columns: List<String>, row: List<String?>): String {
        val uniqueCols = deduplicateColumnLabels(columns)
        val obj = JSONObject()
        uniqueCols.forEachIndexed { i, col ->
            obj.put(col, row.getOrNull(i) ?: JSONObject.NULL)
        }
        return obj.toString(2)
    }

    private fun isBlobPlaceholder(value: String?): Boolean =
        value != null && value.startsWith("<BLOB ") && value.endsWith(" bytes>")

    fun formatSingleRowAsInsert(
        tableName: String,
        columns: List<String>,
        row: List<String?>,
        dbType: DatabaseType = DatabaseType.MYSQL,
        binaryColumnIndices: Set<Int> = emptySet()
    ): String {
        val includedIndices = mutableListOf<Int>()
        val skippedCols = mutableListOf<String>()
        columns.forEachIndexed { i, col ->
            val v = row.getOrNull(i)
            if (i in binaryColumnIndices || isBlobPlaceholder(v)) {
                skippedCols.add(col)
            } else {
                includedIndices.add(i)
            }
        }
        if (includedIndices.isEmpty()) {
            return "-- Skipped row for ${quoteIdentifier(tableName, dbType)}: only BLOB columns (${skippedCols.joinToString(", ")})"
        }
        val colList = includedIndices.joinToString(", ") { quoteIdentifier(columns[it], dbType) }
        val valList = includedIndices.joinToString(", ") { i ->
            val v = row.getOrNull(i)
            if (v == null) "NULL" else escapeSqlLiteral(v, dbType)
        }
        val comment = if (skippedCols.isNotEmpty()) {
            " /* skipped BLOB columns: ${skippedCols.joinToString(", ")} */"
        } else {
            ""
        }
        return "INSERT INTO ${quoteIdentifier(tableName, dbType)} ($colList) VALUES ($valList);$comment"
    }

    private fun quoteIdentifier(name: String, dbType: DatabaseType): String = when (dbType) {
        DatabaseType.POSTGRESQL, DatabaseType.SQLITE -> "\"${name.replace("\"", "\"\"")}\""
        DatabaseType.MSSQL -> "[${name.replace("]", "]]")}]"
        else -> "`${name.replace("`", "``")}`"
    }

    private fun escapeSqlLiteral(value: String, dbType: DatabaseType): String {
        val escaped = when (dbType) {
            DatabaseType.MYSQL, DatabaseType.MARIADB -> value.replace("\\", "\\\\").replace("'", "''")
            else -> value.replace("'", "''")
        }
        return "'$escaped'"
    }

    private fun toCsv(result: QueryResult): String {
        val sb = StringBuilder("\uFEFF")
        sb.append(result.columns.joinToString(",") { escapeCsv(it) }).append("\n")
        result.rows.forEach { row ->
            sb.append(result.columns.indices.joinToString(",") { i ->
                val v = row.getOrNull(i)
                if (v == null) "NULL" else escapeCsv(v)
            }).append("\n")
        }
        return sb.toString()
    }

    private fun escapeCsv(value: String): String {
        val needsQuotes = value.isEmpty() ||
            value.isBlank() ||
            value.equals("NULL", ignoreCase = true) ||
            value.contains(',') ||
            value.contains('"') ||
            value.contains('\n') ||
            value.contains('\r')
        return if (needsQuotes) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }
    }

    private fun toJson(result: QueryResult): String {
        val uniqueCols = deduplicateColumnLabels(result.columns)
        val arr = JSONArray()
        result.rows.forEach { row ->
            val obj = JSONObject()
            uniqueCols.forEachIndexed { idx, col ->
                obj.put(col, row.getOrNull(idx) ?: JSONObject.NULL)
            }
            arr.put(obj)
        }
        return arr.toString(2)
    }

    private fun toSqlInserts(
        result: QueryResult,
        tableName: String,
        dbType: DatabaseType = DatabaseType.MYSQL
    ): String {
        val safeTable = tableName.ifBlank { "exported_table" }
        val sb = StringBuilder()
        result.rows.forEach { row ->
            sb.append(
                formatSingleRowAsInsert(
                    tableName = safeTable,
                    columns = result.columns,
                    row = row,
                    dbType = dbType,
                    binaryColumnIndices = result.binaryColumnIndices
                )
            ).append("\n")
        }
        return sb.toString()
    }

    fun cleanupStaleCacheFiles(context: Context, maxAgeMs: Long = 15 * 60 * 1000L) {
        val exportDir = File(context.cacheDir, "exports")
        if (!exportDir.exists() || !exportDir.isDirectory) return
        val cutoff = System.currentTimeMillis() - maxAgeMs.coerceAtLeast(0L)
        exportDir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    fun exportToFile(
        context: Context,
        tableName: String,
        content: String,
        format: ExportFormat,
        fileNamePrefix: String = tableName
    ): Result<File> = runCatching {
        val exportDir = File(context.cacheDir, "exports")
        if (!exportDir.exists()) exportDir.mkdirs()
        cleanupStaleCacheFiles(context)
        val safeName = fileNamePrefix.replace(Regex("[^\\p{L}\\p{N}_\\-]"), "_").ifBlank { "export" }
        val file = File(exportDir, "${safeName}_${System.currentTimeMillis()}.${format.ext}")
        file.writeText(content, Charsets.UTF_8)
        file
    }

    fun shareExport(
        context: Context,
        tableName: String,
        content: String,
        format: ExportFormat,
        fileNamePrefix: String = tableName
    ): Result<Unit> =
        runCatching {
            val file = exportToFile(context, tableName, content, format, fileNamePrefix).getOrThrow()
            val safeName = fileNamePrefix.replace(Regex("[^\\p{L}\\p{N}_\\-]"), "_").ifBlank { "export" }

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = format.mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "$safeName.${format.ext}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(
                Intent.createChooser(intent, "Экспорт ${format.label}").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
}
