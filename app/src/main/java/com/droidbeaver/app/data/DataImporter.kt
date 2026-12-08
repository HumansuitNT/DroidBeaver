package com.droidbeaver.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SmartCellPreview(
    val badge: String?,
    val formattedText: String?,
    val subtitleHint: String?
)

object DataImporter {

    fun splitSqlStatements(sql: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var inBacktick = false
        var inLineComment = false
        var inBlockComment = false
        var i = 0
        while (i < sql.length) {
            val ch = sql[i]
            val next = if (i + 1 < sql.length) sql[i + 1] else '\u0000'

            if (inLineComment) {
                cur.append(ch)
                if (ch == '\n') inLineComment = false
                i++
                continue
            }
            if (inBlockComment) {
                cur.append(ch)
                if (ch == '*' && next == '/') {
                    cur.append(next)
                    inBlockComment = false
                    i += 2
                    continue
                }
                i++
                continue
            }

            if (!inSingle && !inDouble && !inBacktick) {
                if (ch == '-' && next == '-') {
                    inLineComment = true
                    cur.append(ch).append(next)
                    i += 2
                    continue
                }
                if (ch == '/' && next == '*') {
                    inBlockComment = true
                    cur.append(ch).append(next)
                    i += 2
                    continue
                }
                if (ch == ';') {
                    val stmt = cur.toString().trim()
                    if (stmt.isNotEmpty()) out.add(stmt)
                    cur.clear()
                    i++
                    continue
                }
            }

            when {
                ch == '\'' && !inDouble && !inBacktick -> {
                    cur.append(ch)
                    if (inSingle && next == '\'') {
                        cur.append(next)
                        i += 2
                        continue
                    }
                    inSingle = !inSingle
                }
                ch == '"' && !inSingle && !inBacktick -> {
                    cur.append(ch)
                    inDouble = !inDouble
                }
                ch == '`' && !inSingle && !inDouble -> {
                    cur.append(ch)
                    inBacktick = !inBacktick
                }
                else -> cur.append(ch)
            }
            i++
        }
        val tail = cur.toString().trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    fun isWriteSql(sql: String): Boolean {
        val cleaned = sql
            .replace(Regex("--[^\\n]*"), " ")
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
            .uppercase()
        return Regex("\\b(INSERT|UPDATE|DELETE|DROP|ALTER|CREATE|TRUNCATE|REPLACE|GRANT|REVOKE)\\b")
            .containsMatchIn(cleaned)
    }

    fun formatSqlBeautify(sql: String): String {
        val normalized = sql.trim().replace(Regex("\\s+"), " ")
        if (normalized.isEmpty()) return ""
        val breakBefore = listOf(
            "SELECT ", "FROM ", "WHERE ", "INNER JOIN ", "LEFT JOIN ", "RIGHT JOIN ",
            "FULL JOIN ", "JOIN ", "GROUP BY ", "HAVING ", "ORDER BY ", "LIMIT ",
            "OFFSET ", "UNION ", "VALUES ", "SET ", "AND ", "OR "
        )
        var formatted = normalized
        breakBefore.forEach { kw ->
            formatted = Regex("(?i)\\s+(?=${Regex.escape(kw)})").replace(formatted, "\n")
        }
        return formatted.lines().joinToString("\n") { line ->
            val trimmed = line.trim()
            val upper = trimmed.uppercase()
            if (upper.startsWith("AND ") || upper.startsWith("OR ")) "  $trimmed" else trimmed
        }
    }

    fun parseCsv(content: String): Pair<List<String>, List<List<String?>>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < content.length) {
            val ch = content[i]
            val next = if (i + 1 < content.length) content[i + 1] else '\u0000'
            when {
                inQuotes -> {
                    if (ch == '"' && next == '"') {
                        cell.append('"')
                        i += 2
                        continue
                    } else if (ch == '"') {
                        inQuotes = false
                    } else {
                        cell.append(ch)
                    }
                }
                ch == '"' -> inQuotes = true
                ch == ',' -> {
                    currentRow.add(cell.toString())
                    cell.clear()
                }
                ch == '\r' && next == '\n' -> {
                    currentRow.add(cell.toString())
                    cell.clear()
                    if (currentRow.any { it.isNotEmpty() }) rows.add(currentRow.toList())
                    currentRow.clear()
                    i += 2
                    continue
                }
                ch == '\n' || ch == '\r' -> {
                    currentRow.add(cell.toString())
                    cell.clear()
                    if (currentRow.any { it.isNotEmpty() }) rows.add(currentRow.toList())
                    currentRow.clear()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(cell.toString())
            if (currentRow.any { it.isNotEmpty() }) rows.add(currentRow.toList())
        }
        if (rows.isEmpty()) return emptyList<String>() to emptyList()
        val headers = rows.first().map { it.trim().removePrefix("\uFEFF") }
        val dataRows = rows.drop(1).map { r ->
            headers.indices.map { idx ->
                val v = r.getOrNull(idx)
                if (v.isNullOrEmpty() || v.equals("NULL", ignoreCase = true)) null else v
            }
        }
        return headers to dataRows
    }

    fun parseJsonArray(content: String): Pair<List<String>, List<List<String?>>> {
        val trimmed = content.trim()
        val arr = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONArray().put(JSONObject(trimmed))
        if (arr.length() == 0) return emptyList<String>() to emptyList()
        val colSet = linkedSetOf<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val keys = obj.keys()
            while (keys.hasNext()) colSet.add(keys.next())
        }
        val headers = colSet.toList()
        val rows = mutableListOf<List<String?>>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            rows.add(
                headers.map { k ->
                    if (!obj.has(k) || obj.isNull(k)) null else obj.opt(k)?.toString()
                }
            )
        }
        return headers to rows
    }

    fun smartPreview(value: String?): SmartCellPreview {
        if (value.isNullOrBlank()) return SmartCellPreview(null, null, null)
        val trimmed = value.trim()

        // 1. JSON detection
        if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]"))
        ) {
            val pretty = runCatching {
                if (trimmed.startsWith("{")) JSONObject(trimmed).toString(2)
                else JSONArray(trimmed).toString(2)
            }.getOrNull()
            if (pretty != null) {
                return SmartCellPreview("JSON", pretty, null)
            }
        }

        // 2. Unix Timestamp detection (10-digit seconds or 13-digit ms between 2000 and 2100)
        if (trimmed.matches(Regex("^\\d{10}(\\d{3})?$"))) {
            val num = trimmed.toLongOrNull()
            if (num != null) {
                val millis = if (trimmed.length == 10) num * 1000L else num
                if (millis in 946_684_800_000L..4_102_444_800_000L) {
                    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                    return SmartCellPreview("TIMESTAMP", null, "📅 ${fmt.format(Date(millis))}")
                }
            }
        }

        // 3. HTML detection
        if (trimmed.contains("<") && Regex("</?(html|div|p|span|a|br|table|ul|li|h[1-6]|body)\\b", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)) {
            val plain = trimmed
                .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), "")
                .trim()
            return SmartCellPreview("HTML", plain.ifBlank { trimmed }, "HTML фрагмент")
        }

        return SmartCellPreview(null, null, null)
    }
}
