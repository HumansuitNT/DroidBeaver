package com.droidbeaver.app.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.droidbeaver.app.ui.theme.IdeColors

object SqlHighlighter {
    private val KEYWORDS = setOf(
        "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET",
        "DELETE", "CREATE", "TABLE", "VIEW", "INDEX", "DROP", "ALTER", "ADD",
        "COLUMN", "PRIMARY", "KEY", "FOREIGN", "REFERENCES", "NOT", "NULL",
        "DEFAULT", "UNIQUE", "AUTOINCREMENT", "AUTO_INCREMENT", "JOIN", "INNER",
        "LEFT", "RIGHT", "OUTER", "FULL", "CROSS", "ON", "AS", "AND", "OR", "IN",
        "IS", "LIKE", "ILIKE", "BETWEEN", "EXISTS", "CASE", "WHEN", "THEN", "ELSE",
        "END", "GROUP", "BY", "HAVING", "ORDER", "ASC", "DESC", "LIMIT", "OFFSET",
        "DISTINCT", "UNION", "ALL", "WITH", "PRAGMA", "EXPLAIN", "SHOW", "DATABASES",
        "TABLES", "DESCRIBE", "BEGIN", "COMMIT", "ROLLBACK", "TRANSACTION",
        "INTEGER", "INT", "BIGINT", "SMALLINT", "TEXT", "VARCHAR", "CHAR", "REAL",
        "FLOAT", "DOUBLE", "NUMERIC", "DECIMAL", "BOOLEAN", "BOOL", "DATE",
        "TIMESTAMP", "BLOB", "JSON", "JSONB", "UUID", "SERIAL"
    )

    private val FUNCTIONS = setOf(
        "COUNT", "SUM", "AVG", "MIN", "MAX", "COALESCE", "IFNULL", "NULLIF",
        "LOWER", "UPPER", "LENGTH", "SUBSTR", "SUBSTRING", "TRIM", "REPLACE",
        "NOW", "CURRENT_TIMESTAMP", "CURRENT_DATE", "CAST", "ROUND", "ABS",
        "CONCAT", "GROUP_CONCAT", "STRING_AGG", "JSON_EXTRACT"
    )

    private val TOKEN_REGEX = Regex(
        """(--[^\n]*)|(/\*[\s\S]*?\*/)|('(?:''|[^'])*')|("(?:""|[^"])*")|(\b\d+(?:\.\d+)?\b)|(\b[A-Za-z_][A-Za-z0-9_]*\b)"""
    )

    fun highlight(sql: String): AnnotatedString = buildAnnotatedString {
        append(sql)
        TOKEN_REGEX.findAll(sql).forEach { match ->
            val range = match.range
            val style = when {
                match.groups[1] != null || match.groups[2] != null -> SpanStyle(
                    color = IdeColors.SqlComment,
                    fontStyle = FontStyle.Italic
                )
                match.groups[3] != null -> SpanStyle(color = IdeColors.SqlString)
                match.groups[4] != null -> SpanStyle(color = IdeColors.OnSurfaceStatic)
                match.groups[5] != null -> SpanStyle(color = IdeColors.SqlNumber)
                match.groups[6] != null -> {
                    val word = match.value.uppercase()
                    when {
                        word in KEYWORDS -> SpanStyle(
                            color = IdeColors.SqlKeyword,
                            fontWeight = FontWeight.SemiBold
                        )
                        word in FUNCTIONS -> SpanStyle(color = IdeColors.SqlFunction)
                        else -> null
                    }
                }
                else -> null
            }
            if (style != null) {
                addStyle(style, range.first, range.last + 1)
            }
        }
    }

    val visualTransformation = VisualTransformation { text ->
        TransformedText(highlight(text.text), OffsetMapping.Identity)
    }

    fun isDestructiveSql(sql: String): Boolean {
        val cleaned = sql
            .replace(Regex("--[^\\n]*"), " ")
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
            .uppercase()
        return Regex("\\b(DELETE\\s+FROM|DROP\\s+TABLE|DROP\\s+DATABASE|DROP\\s+VIEW|TRUNCATE\\s+)\\b")
            .containsMatchIn(cleaned)
    }

    fun suggestCompletions(
        sql: String,
        tableNames: List<String>,
        columnNames: List<String>
    ): List<String> {
        val token = Regex("([A-Za-z0-9_]+)$").find(sql)?.value.orEmpty()
        if (token.isEmpty()) return emptyList()
        val upper = token.uppercase()
        val matches = linkedSetOf<String>()

        tableNames.filter { it.uppercase().startsWith(upper) && !it.equals(token, ignoreCase = true) }
            .take(5).forEach { matches.add(it) }
        columnNames.filter { it.uppercase().startsWith(upper) && !it.equals(token, ignoreCase = true) }
            .take(5).forEach { matches.add(it) }
        KEYWORDS.filter { it.startsWith(upper) && it != upper }
            .take(5).forEach { matches.add(it) }
        FUNCTIONS.filter { it.startsWith(upper) && it != upper }
            .take(3).forEach { matches.add("$it(") }

        return matches.take(8).toList()
    }
}
