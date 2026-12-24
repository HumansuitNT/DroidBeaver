package com.droidbeaver.app.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.ui.theme.DarkIdePalette
import com.droidbeaver.app.ui.theme.IdePalette
import java.util.Locale
import java.util.regex.Pattern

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

    // Group 1: -- line comment
    // Group 2: /* block comment */
    // Group 3: PostgreSQL $tag$...$tag$ dollar-quoted block (backreference \3)
    // Group 4: 'single-quoted string'
    // Group 5: "double-quoted", `backtick`, or [bracket] identifier
    // Group 6: numeric literal
    // Group 7: Unicode identifier / keyword / function
    private val TOKEN_REGEX = Pattern.compile(
        """(--[^\n]*)|(/\*[\s\S]*?\*/)|(\$(?:[\p{L}_][\p{L}\p{N}_]*)?\$)[\s\S]*?\3|('(?:''|[^'])*')|("(?:""|[^"])*"|`(?:``|[^`])*`|\[(?:\]\]|[^\]])*\])|(\b\d+(?:\.\d+)?\b)|([\p{L}_][\p{L}\p{N}_]*)"""
    ).toRegex()

    private val TRAILING_TOKEN_REGEX = Pattern.compile(
        """([\p{L}\p{N}_]+)$"""
    ).toRegex()

    private val DESTRUCTIVE_SQL_REGEX = Regex(
        """\b(DELETE\s+FROM|DROP\s+(?:TABLE|DATABASE|VIEW|SCHEMA|INDEX|TRIGGER|FUNCTION|PROCEDURE)|TRUNCATE|ALTER\s+TABLE\s+[^;]*\bDROP\b|FLUSHALL|FLUSHDB|SHUTDOWN)\b""",
        RegexOption.IGNORE_CASE
    )

    fun highlight(sql: String, palette: IdePalette = DarkIdePalette): AnnotatedString = buildAnnotatedString {
        append(sql)
        TOKEN_REGEX.findAll(sql).forEach { match ->
            val range = match.range
            val style = when {
                match.groups[1] != null || match.groups[2] != null -> SpanStyle(
                    color = palette.sqlComment,
                    fontStyle = FontStyle.Italic
                )
                match.groups[3] != null || match.groups[4] != null -> SpanStyle(color = palette.sqlString)
                match.groups[5] != null -> SpanStyle(color = palette.onSurface)
                match.groups[6] != null -> SpanStyle(color = palette.sqlNumber)
                match.groups[7] != null -> {
                    val word = match.value.uppercase(Locale.ROOT)
                    when {
                        word in KEYWORDS -> SpanStyle(
                            color = palette.sqlKeyword,
                            fontWeight = FontWeight.SemiBold
                        )
                        word in FUNCTIONS -> SpanStyle(color = palette.sqlFunction)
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

    fun visualTransformation(palette: IdePalette): VisualTransformation = VisualTransformation { text ->
        TransformedText(highlight(text.text, palette), OffsetMapping.Identity)
    }

    val visualTransformation: VisualTransformation = visualTransformation(DarkIdePalette)

    fun isDestructiveSql(sql: String, dialect: DatabaseType? = null): Boolean {
        val codeOnly = DataImporter.stripCommentsAndLiterals(sql, dialect = dialect)
        return DESTRUCTIVE_SQL_REGEX.containsMatchIn(codeOnly)
    }

    fun extractTrailingToken(textBeforeCursor: String): String {
        return TRAILING_TOKEN_REGEX.find(textBeforeCursor)?.value.orEmpty()
    }

    fun suggestCompletions(
        textBeforeCursor: String,
        tableNames: List<String>,
        columnNames: List<String>
    ): List<String> {
        val token = extractTrailingToken(textBeforeCursor)
        if (token.isEmpty()) return emptyList()
        val upper = token.uppercase(Locale.ROOT)
        val matches = linkedSetOf<String>()

        tableNames.filter { it.uppercase(Locale.ROOT).startsWith(upper) && !it.equals(token, ignoreCase = true) }
            .take(5).forEach { matches.add(it) }
        columnNames.filter { it.uppercase(Locale.ROOT).startsWith(upper) && !it.equals(token, ignoreCase = true) }
            .take(5).forEach { matches.add(it) }
        KEYWORDS.filter { it.startsWith(upper) && it != upper }
            .take(5).forEach { matches.add(it) }
        FUNCTIONS.filter { it.startsWith(upper) && it != upper }
            .take(3).forEach { matches.add("$it(") }

        return matches.take(8).toList()
    }
}
