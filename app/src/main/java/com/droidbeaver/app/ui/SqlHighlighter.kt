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
import com.droidbeaver.app.data.SqlLexer
import com.droidbeaver.app.data.SqlToken
import com.droidbeaver.app.data.SqlTokenType
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.ui.theme.DarkIdePalette
import com.droidbeaver.app.ui.theme.IdePalette
import java.util.Locale

object SqlHighlighter {
    private const val MAX_HIGHLIGHT_CHARS = 50_000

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

    private val DROP_TARGETS = setOf(
        "TABLE", "VIEW", "SCHEMA", "DATABASE", "INDEX", "TRIGGER",
        "FUNCTION", "PROCEDURE", "USER", "ROLE", "SEQUENCE", "TYPE", "EXTENSION"
    )

    private val DELETE_MODIFIERS = setOf("IGNORE", "LOW_PRIORITY", "QUICK")

    private val DESTRUCTIVE_REDIS_COMMANDS = setOf(
        "FLUSHALL", "FLUSHDB", "SHUTDOWN", "SWAPDB", "DEL", "UNLINK", "DEBUG"
    )

    private val NON_COMPLETION_TOKEN_TYPES = setOf(
        SqlTokenType.COMMENT,
        SqlTokenType.SINGLE_QUOTE,
        SqlTokenType.DOUBLE_QUOTE,
        SqlTokenType.BACKTICK_IDENT,
        SqlTokenType.BRACKET_IDENT,
        SqlTokenType.DOLLAR_QUOTE,
        SqlTokenType.NUMBER
    )

    fun highlight(
        sql: String,
        palette: IdePalette = DarkIdePalette,
        dialect: DatabaseType? = null
    ): AnnotatedString {
        if (sql.length > MAX_HIGHLIGHT_CHARS) {
            return AnnotatedString(sql)
        }
        val tokens = SqlLexer.tokenize(sql, dialect)
        return buildAnnotatedString {
            append(sql)
            for (token in tokens) {
                val style = when (token.type) {
                    SqlTokenType.COMMENT -> SpanStyle(
                        color = palette.sqlComment,
                        fontStyle = FontStyle.Italic
                    )
                    SqlTokenType.SINGLE_QUOTE,
                    SqlTokenType.DOLLAR_QUOTE -> SpanStyle(color = palette.sqlString)
                    SqlTokenType.DOUBLE_QUOTE,
                    SqlTokenType.BACKTICK_IDENT,
                    SqlTokenType.BRACKET_IDENT -> SpanStyle(color = palette.onSurface)
                    SqlTokenType.NUMBER -> SpanStyle(color = palette.sqlNumber)
                    SqlTokenType.WORD -> {
                        val word = token.text(sql).uppercase(Locale.ROOT)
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
                    addStyle(style, token.start, token.end)
                }
            }
        }
    }

    fun visualTransformation(
        palette: IdePalette,
        dialect: DatabaseType? = null
    ): VisualTransformation = VisualTransformation { text ->
        TransformedText(highlight(text.text, palette, dialect), OffsetMapping.Identity)
    }

    val visualTransformation: VisualTransformation = visualTransformation(DarkIdePalette)

    fun isDestructiveSql(sql: String, dialect: DatabaseType? = null): Boolean {
        if (dialect == DatabaseType.REDIS) {
            for (rawLine in sql.lines()) {
                val trimmed = rawLine.removePrefix("\uFEFF").trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                val tokens = DataImporter.tokenizeRedisCommand(trimmed)
                val cmd = tokens.firstOrNull()?.uppercase(Locale.ROOT) ?: continue
                val sub = tokens.getOrNull(1)?.uppercase(Locale.ROOT)
                val destructive = cmd in DESTRUCTIVE_REDIS_COMMANDS ||
                    (cmd == "CONFIG" && sub in setOf("SET", "RESETSTAT", "REWRITE")) ||
                    (cmd == "SCRIPT" && sub == "FLUSH") ||
                    (cmd == "FUNCTION" && sub in setOf("FLUSH", "DELETE"))
                if (destructive) return true
            }
            return false
        }

        val tokens = SqlLexer.tokenize(sql, dialect)
        if (tokens.isEmpty()) return false

        val stmtTokens = mutableListOf<SqlToken>()
        for (token in tokens) {
            when (token.type) {
                SqlTokenType.SEMICOLON -> {
                    if (isDestructiveStatement(sql, stmtTokens, dialect)) return true
                    stmtTokens.clear()
                }
                SqlTokenType.WHITESPACE, SqlTokenType.COMMENT -> Unit
                else -> stmtTokens.add(token)
            }
        }
        return isDestructiveStatement(sql, stmtTokens, dialect)
    }

    private fun isDestructiveStatement(
        sql: String,
        codeTokens: List<SqlToken>,
        dialect: DatabaseType?
    ): Boolean {
        if (codeTokens.isEmpty()) return false
        for (i in codeTokens.indices) {
            val tok = codeTokens[i]
            if (tok.type != SqlTokenType.WORD) continue
            val word = tok.text(sql).uppercase(Locale.ROOT)
            val next = codeTokens.getOrNull(i + 1)
            val nextWord = next?.takeIf { it.type == SqlTokenType.WORD }
                ?.text(sql)?.uppercase(Locale.ROOT)

            when (word) {
                "DROP" -> {
                    val afterNextWord = codeTokens.getOrNull(i + 2)?.takeIf { it.type == SqlTokenType.WORD }
                        ?.text(sql)?.uppercase(Locale.ROOT)
                    if (nextWord in DROP_TARGETS ||
                        (nextWord == "MATERIALIZED" && afterNextWord == "VIEW") ||
                        (nextWord == "TEMPORARY" && afterNextWord == "TABLE")
                    ) {
                        return true
                    }
                }
                "TRUNCATE" -> {
                    if (next?.type != SqlTokenType.LPAREN) return true
                }
                "DELETE" -> {
                    if (nextWord == "FROM") return true
                    if (nextWord in DELETE_MODIFIERS) {
                        val hasFromLater = ((i + 2) until codeTokens.size).any { j ->
                            codeTokens[j].type == SqlTokenType.WORD &&
                                codeTokens[j].text(sql).equals("FROM", ignoreCase = true)
                        }
                        if (hasFromLater) return true
                    }
                    if (i == 0 && next != null) {
                        val nextIsTarget = next.type == SqlTokenType.WORD ||
                            next.type == SqlTokenType.DOUBLE_QUOTE ||
                            next.type == SqlTokenType.BACKTICK_IDENT ||
                            next.type == SqlTokenType.BRACKET_IDENT
                        if (nextIsTarget && (dialect == DatabaseType.MSSQL || hasFromAfter(sql, codeTokens, i + 1))) {
                            return true
                        }
                    }
                }
                "ALTER" -> {
                    val hasDropLater = ((i + 1) until codeTokens.size).any { j ->
                        codeTokens[j].type == SqlTokenType.WORD &&
                            codeTokens[j].text(sql).equals("DROP", ignoreCase = true)
                    }
                    if (hasDropLater) return true
                }
            }
        }
        return false
    }

    private fun hasFromAfter(sql: String, codeTokens: List<SqlToken>, startIdx: Int): Boolean {
        for (j in startIdx until codeTokens.size) {
            val t = codeTokens[j]
            if (t.type == SqlTokenType.WORD && t.text(sql).equals("FROM", ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    fun extractTrailingToken(textBeforeCursor: String): String {
        var idx = textBeforeCursor.length
        while (idx > 0) {
            val ch = textBeforeCursor[idx - 1]
            if (ch.isLetterOrDigit() || ch == '_') {
                idx--
            } else {
                break
            }
        }
        return if (idx < textBeforeCursor.length) textBeforeCursor.substring(idx) else ""
    }

    fun suggestCompletions(
        textBeforeCursor: String,
        tableNames: List<String>,
        columnNames: List<String>,
        dialect: DatabaseType? = null
    ): List<String> {
        val lastToken = SqlLexer.tokenize(textBeforeCursor, dialect).lastOrNull()
        if (lastToken != null &&
            lastToken.end == textBeforeCursor.length &&
            lastToken.type in NON_COMPLETION_TOKEN_TYPES
        ) {
            return emptyList()
        }
        val token = extractTrailingToken(textBeforeCursor)
        if (token.isEmpty()) return emptyList()
        val upper = token.uppercase(Locale.ROOT)
        val matches = linkedSetOf<String>()

        tableNames.asSequence()
            .filter { it.uppercase(Locale.ROOT).startsWith(upper) && !it.equals(token, ignoreCase = true) }
            .take(5)
            .forEach { matches.add(it) }
        columnNames.asSequence()
            .filter { it.uppercase(Locale.ROOT).startsWith(upper) && !it.equals(token, ignoreCase = true) }
            .take(5)
            .forEach { matches.add(it) }
        KEYWORDS.asSequence()
            .filter { it.startsWith(upper) && it != upper }
            .take(5)
            .forEach { matches.add(it) }
        FUNCTIONS.asSequence()
            .filter { it.startsWith(upper) && it != upper }
            .take(3)
            .forEach { matches.add("$it(") }

        return matches.take(8).toList()
    }
}
