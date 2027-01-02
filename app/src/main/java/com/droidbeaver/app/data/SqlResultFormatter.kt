package com.droidbeaver.app.data

import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SqlExecutionLogEntry
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class SqlResultViewMode {
    TABLE,
    CARDS,
    TEXT
}

enum class SqlCopyFormat {
    SMART_DEFAULT,
    PLAIN_TEXT,
    TSV,
    CSV,
    JSON,
    SQL_INSERT,
    MARKDOWN,
    KEY_VALUE
}

enum class ColumnCopyFormat {
    NEWLINE,
    COMMA,
    SQL_IN,
    JSON_ARRAY
}

data class ResultTextLine(
    val lineNumber: Int,
    val displayText: String,
    val copyText: String,
    val sourceRowIndex: Int
)

data class PreparedSqlResults(
    val visibleResults: List<QueryResult>,
    val logEntries: List<SqlExecutionLogEntry>,
    val defaultSelectedIndex: Int,
    val showLogByDefault: Boolean
)

object SqlResultFormatter {

    private val NUMERIC_LITERAL_REGEX = Regex("""^-?\d+(?:\.\d+)?$""")
    private val LEADING_ZERO_INT_REGEX = Regex("""^-?0\d+$""")
    private val NUMERIC_TYPE_REGEX = Regex(
        """\b(TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT|INT2|INT4|INT8|SERIAL|SMALLSERIAL|BIGSERIAL|DECIMAL|NUMERIC|FLOAT|FLOAT4|FLOAT8|DOUBLE|REAL|NUMBER|MONEY|SMALLMONEY)\b"""
    )
    private val TEXT_TYPE_REGEX = Regex(
        """\b(CHAR|VARCHAR|NCHAR|NVARCHAR|CHARACTER|TEXT|TINYTEXT|MEDIUMTEXT|LONGTEXT|NTEXT|CLOB|UUID|JSON|JSONB|XML|DATE|DATETIME|TIMESTAMP|TIME|ENUM|SET)\b"""
    )
    private val LINE_SPLIT_REGEX = Regex("""\r?\n""")

    fun extractCommandTag(sql: String?, dialect: DatabaseType?): String {
        if (sql.isNullOrBlank()) return "SQL"
        if (dialect == DatabaseType.REDIS) {
            val token = sql.lines()
                .map { it.removePrefix("\uFEFF").trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?.let { DataImporter.tokenizeRedisCommand(it).firstOrNull() }
                ?.uppercase(Locale.ROOT)
                .orEmpty()
            return token.take(12).ifBlank { "CMD" }
        }
        val firstKw = DataImporter.firstSqlKeyword(sql, dialect) ?: return "SQL"
        if (firstKw == "WITH") {
            return if (!DataImporter.isWriteSql(sql, dialect)) "SELECT" else "WITH"
        }
        return firstKw.take(12)
    }

    fun isServiceOnlyResult(result: QueryResult): Boolean {
        return !result.isTabular &&
            result.columns.isEmpty() &&
            result.rows.isEmpty() &&
            result.affectedRows == 0
    }

    fun pickBestResultIndex(visibleResults: List<QueryResult>): Int {
        if (visibleResults.isEmpty()) return -1
        val lastTabularWithRows = visibleResults.indexOfLast {
            it.isTabular && it.columns.isNotEmpty() && it.rows.isNotEmpty()
        }
        if (lastTabularWithRows >= 0) return lastTabularWithRows

        val lastTabular = visibleResults.indexOfLast {
            it.isTabular && it.columns.isNotEmpty()
        }
        if (lastTabular >= 0) return lastTabular

        val lastAffected = visibleResults.indexOfLast { it.affectedRows > 0 }
        if (lastAffected >= 0) return lastAffected

        return visibleResults.lastIndex
    }

    fun prepareExecutionResults(
        rawResults: List<QueryResult>,
        dialect: DatabaseType?,
        isRu: Boolean,
        failedStatementIndex: Int? = null,
        failedSql: String? = null,
        failedError: String? = null
    ): PreparedSqlResults {
        val multiMode = rawResults.size > 1 || failedError != null
        val countsByStmt = rawResults.groupingBy { it.statementIndex }.eachCount()
        val seenByStmt = mutableMapOf<Int?, Int>()

        val visibleResults = mutableListOf<QueryResult>()
        val logEntries = mutableListOf<SqlExecutionLogEntry>()

        rawResults.forEachIndexed { i, res ->
            val stmtIdx = res.statementIndex ?: (i + 1)
            val tag = extractCommandTag(res.executedSql, dialect)
            val subNum = (seenByStmt[res.statementIndex] ?: 0) + 1
            seenByStmt[res.statementIndex] = subNum
            val hasMultipleSub = res.statementIndex != null && (countsByStmt[res.statementIndex] ?: 1) > 1

            val resultTabIdx: Int? = if (!multiMode || !isServiceOnlyResult(res)) {
                val baseTitle = if (multiMode) {
                    if (hasMultipleSub) "#$stmtIdx $tag ($subNum)" else "#$stmtIdx $tag"
                } else {
                    res.title.ifBlank { tag }
                }
                val newIdx = visibleResults.size
                visibleResults.add(res.copy(title = baseTitle))
                newIdx
            } else {
                null
            }

            logEntries.add(
                SqlExecutionLogEntry(
                    index = stmtIdx,
                    sql = res.executedSql.orEmpty(),
                    commandTag = tag,
                    success = true,
                    isTabular = res.isTabular && res.columns.isNotEmpty(),
                    rowCount = res.rows.size,
                    affectedRows = res.affectedRows,
                    executionTimeMs = res.executionTimeMs,
                    message = res.message,
                    resultTabIndex = resultTabIdx
                )
            )
        }

        if (failedError != null) {
            val failIdx = failedStatementIndex ?: (rawResults.size + 1)
            logEntries.add(
                SqlExecutionLogEntry(
                    index = failIdx,
                    sql = failedSql.orEmpty(),
                    commandTag = extractCommandTag(failedSql, dialect),
                    success = false,
                    isTabular = false,
                    executionTimeMs = 0L,
                    message = failedError,
                    resultTabIndex = null
                )
            )
        }

        val bestIdx = pickBestResultIndex(visibleResults)
        return if (bestIdx < 0) {
            PreparedSqlResults(
                visibleResults = visibleResults,
                logEntries = logEntries,
                defaultSelectedIndex = 0,
                showLogByDefault = logEntries.isNotEmpty()
            )
        } else {
            PreparedSqlResults(
                visibleResults = visibleResults,
                logEntries = logEntries,
                defaultSelectedIndex = bestIdx,
                showLogByDefault = false
            )
        }
    }

    fun isSingleMultilineTextResult(result: QueryResult): Boolean {
        return result.isTabular &&
            result.columns.size == 1 &&
            result.rows.size == 1 &&
            (result.rows[0].getOrNull(0)?.contains('\n') == true)
    }

    fun defaultViewModeFor(result: QueryResult): SqlResultViewMode {
        return if (isSingleMultilineTextResult(result)) SqlResultViewMode.TEXT else SqlResultViewMode.TABLE
    }

    fun toTextLines(result: QueryResult, nullText: String = "NULL"): List<ResultTextLine> {
        if (!result.isTabular || result.columns.isEmpty()) {
            val msg = result.message?.ifBlank { "OK" } ?: "OK"
            return msg.split(LINE_SPLIT_REGEX).mapIndexed { idx, line ->
                ResultTextLine(
                    lineNumber = idx + 1,
                    displayText = line,
                    copyText = line,
                    sourceRowIndex = 0
                )
            }
        }

        if (isSingleMultilineTextResult(result)) {
            val text = result.rows[0].getOrNull(0).orEmpty()
            return text.split(LINE_SPLIT_REGEX).mapIndexed { idx, line ->
                ResultTextLine(
                    lineNumber = idx + 1,
                    displayText = line,
                    copyText = line,
                    sourceRowIndex = 0
                )
            }
        }

        val out = mutableListOf<ResultTextLine>()
        var lineNum = 1
        if (result.columns.size == 1) {
            result.rows.forEachIndexed { rowIdx, row ->
                val text = row.getOrNull(0) ?: nullText
                if (text.contains('\n')) {
                    text.split(LINE_SPLIT_REGEX).forEach { part ->
                        out.add(ResultTextLine(lineNum++, part, part, rowIdx))
                    }
                } else {
                    out.add(ResultTextLine(lineNum++, text, text, rowIdx))
                }
            }
        } else {
            result.rows.forEachIndexed { rowIdx, row ->
                val cells = result.columns.indices.map { c ->
                    sanitizeSingleLine(row.getOrNull(c) ?: nullText)
                }
                out.add(
                    ResultTextLine(
                        lineNumber = lineNum++,
                        displayText = cells.joinToString(" | "),
                        copyText = cells.joinToString("\t"),
                        sourceRowIndex = rowIdx
                    )
                )
            }
        }
        return out
    }

    fun filterResultRows(result: QueryResult, query: String): List<IndexedValue<List<String?>>> {
        val q = query.trim()
        if (q.isEmpty()) return result.rows.withIndex().toList()
        return result.rows.withIndex().filter { (_, row) ->
            row.any { cell -> cell != null && cell.contains(q, ignoreCase = true) }
        }
    }

    fun filterTextLines(lines: List<ResultTextLine>, query: String): List<ResultTextLine> {
        val q = query.trim()
        if (q.isEmpty()) return lines
        return lines.filter { it.displayText.contains(q, ignoreCase = true) }
    }

    fun formatRowsForCopy(
        result: QueryResult,
        rowIndices: List<Int>?,
        format: SqlCopyFormat,
        tableName: String = "query_result",
        dbType: DatabaseType = DatabaseType.MYSQL,
        nullText: String = "NULL"
    ): String {
        val selectedIndices = rowIndices?.distinct()?.sorted()?.filter { it in result.rows.indices }
            ?: result.rows.indices.toList()
        val targetRows = selectedIndices.map { result.rows[it] }
        val targetBinaries = if (result.rowBinaryValues.isNotEmpty()) {
            selectedIndices.map { result.rowBinaryValues.getOrNull(it) ?: emptyMap() }
        } else {
            emptyList()
        }
        val effectiveFormat = if (format == SqlCopyFormat.SMART_DEFAULT) {
            if (result.columns.size <= 1) SqlCopyFormat.PLAIN_TEXT else SqlCopyFormat.TSV
        } else {
            format
        }
        if (result.columns.isEmpty()) {
            return result.message ?: ""
        }
        val subset = result.copy(rows = targetRows, rowBinaryValues = targetBinaries)
        return when (effectiveFormat) {
            SqlCopyFormat.SMART_DEFAULT,
            SqlCopyFormat.PLAIN_TEXT -> {
                if (result.columns.size <= 1) {
                    targetRows.joinToString("\n") { row -> row.getOrNull(0) ?: nullText }
                } else {
                    targetRows.joinToString("\n") { row ->
                        result.columns.indices.joinToString("\t") { c ->
                            sanitizeSingleLine(row.getOrNull(c) ?: nullText)
                        }
                    }
                }
            }
            SqlCopyFormat.TSV -> {
                val sb = StringBuilder()
                sb.append(result.columns.joinToString("\t") { sanitizeSingleLine(it) })
                targetRows.forEach { row ->
                    sb.append('\n')
                    sb.append(
                        result.columns.indices.joinToString("\t") { c ->
                            sanitizeSingleLine(row.getOrNull(c) ?: nullText)
                        }
                    )
                }
                sb.toString()
            }
            SqlCopyFormat.CSV -> {
                DataExporter.formatResult(subset, tableName, ExportFormat.CSV, dbType)
                    .removePrefix("\uFEFF")
                    .trimEnd('\n')
            }
            SqlCopyFormat.JSON -> {
                if (targetRows.size == 1 && rowIndices != null && rowIndices.size == 1) {
                    DataExporter.formatSingleRowAsJson(result.columns, targetRows[0])
                } else {
                    DataExporter.formatResult(subset, tableName, ExportFormat.JSON, dbType)
                }
            }
            SqlCopyFormat.SQL_INSERT -> {
                DataExporter.formatResult(subset, tableName, ExportFormat.SQL, dbType).trimEnd()
            }
            SqlCopyFormat.MARKDOWN -> {
                val sb = StringBuilder()
                sb.append("| ").append(result.columns.joinToString(" | ") { escapeMarkdownCell(it) }).append(" |\n")
                sb.append("| ").append(result.columns.joinToString(" | ") { "---" }).append(" |")
                targetRows.forEach { row ->
                    sb.append("\n| ")
                    sb.append(
                        result.columns.indices.joinToString(" | ") { c ->
                            escapeMarkdownCell(row.getOrNull(c) ?: nullText)
                        }
                    )
                    sb.append(" |")
                }
                sb.toString()
            }
            SqlCopyFormat.KEY_VALUE -> {
                targetRows.joinToString("\n---\n") { row ->
                    result.columns.indices.joinToString("\n") { c ->
                        "${result.columns[c]}: ${row.getOrNull(c) ?: nullText}"
                    }
                }
            }
        }
    }

    fun formatColumnForCopy(
        result: QueryResult,
        colIndex: Int,
        format: ColumnCopyFormat,
        dbType: DatabaseType = DatabaseType.MYSQL,
        rowIndices: List<Int>? = null,
        nullText: String = "NULL"
    ): String {
        val targetRows = if (rowIndices != null) {
            rowIndices.distinct().sorted().mapNotNull { result.rows.getOrNull(it) }
        } else {
            result.rows
        }
        val rawValues = targetRows.map { it.getOrNull(colIndex) }
        return when (format) {
            ColumnCopyFormat.NEWLINE -> rawValues.joinToString("\n") { it ?: nullText }
            ColumnCopyFormat.COMMA -> rawValues.joinToString(", ") { it ?: nullText }
            ColumnCopyFormat.SQL_IN -> {
                val nonNull = rawValues.filterNotNull()
                if (nonNull.isEmpty()) return "IN (NULL)"
                val colType = result.columnTypes.getOrNull(colIndex)?.uppercase(Locale.ROOT).orEmpty()
                val isTextType = TEXT_TYPE_REGEX.containsMatchIn(colType)
                val isNumericType = NUMERIC_TYPE_REGEX.containsMatchIn(colType)
                val canTreatAsNumeric = !isTextType && (isNumericType || colType.isBlank())
                val allNumeric = canTreatAsNumeric && nonNull.all { raw ->
                    val t = raw.trim()
                    NUMERIC_LITERAL_REGEX.matches(t) && !LEADING_ZERO_INT_REGEX.matches(t)
                }
                val items = if (allNumeric) {
                    nonNull.map { it.trim() }
                } else {
                    nonNull.map { escapeSqlLiteral(it, dbType) }
                }
                "IN (${items.joinToString(", ")})"
            }
            ColumnCopyFormat.JSON_ARRAY -> {
                val arr = JSONArray()
                rawValues.forEach { v -> arr.put(v ?: JSONObject.NULL) }
                arr.toString()
            }
        }
    }

    fun formatExecutionLog(entries: List<SqlExecutionLogEntry>, isRu: Boolean): String {
        return entries.joinToString("\n") { entry ->
            val status = if (entry.success) "OK" else "ERR"
            val metrics = buildList {
                if (entry.success) {
                    if (entry.isTabular) {
                        add(if (isRu) "${entry.rowCount} стр." else "${entry.rowCount} rows")
                    } else if (entry.affectedRows > 0) {
                        add(if (isRu) "${entry.affectedRows} изм." else "${entry.affectedRows} aff.")
                    }
                    add("${entry.executionTimeMs} ms")
                }
            }.joinToString(" • ")
            val sqlPreview = entry.sql.trim().replace(LINE_SPLIT_REGEX, " ").take(120)
            val tail = if (!entry.success && !entry.message.isNullOrBlank()) {
                entry.message
            } else {
                sqlPreview.ifBlank { entry.message.orEmpty() }
            }
            if (metrics.isNotEmpty()) {
                "[#${entry.index} ${entry.commandTag}] $status • $metrics — $tail"
            } else {
                "[#${entry.index} ${entry.commandTag}] $status — $tail"
            }
        }
    }

    private fun sanitizeSingleLine(value: String): String {
        return value
            .replace("\r\n", " ")
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
    }

    private fun escapeMarkdownCell(value: String): String {
        return value
            .replace("\\", "\\\\")
            .replace("|", "\\|")
            .replace("\r\n", "<br>")
            .replace("\n", "<br>")
            .replace("\r", "<br>")
    }

    private fun escapeSqlLiteral(value: String, dbType: DatabaseType): String =
        DataExporter.escapeSqlLiteral(value, dbType)
}
