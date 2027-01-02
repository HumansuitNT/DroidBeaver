package com.droidbeaver.app.data

import com.droidbeaver.app.model.DatabaseType

enum class SqlTokenType {
    WORD,
    NUMBER,
    SINGLE_QUOTE,
    DOUBLE_QUOTE,
    BACKTICK_IDENT,
    BRACKET_IDENT,
    DOLLAR_QUOTE,
    COMMENT,
    SEMICOLON,
    LPAREN,
    RPAREN,
    OPERATOR,
    WHITESPACE
}

data class SqlToken(
    val type: SqlTokenType,
    val start: Int,
    val end: Int
) {
    fun text(source: String): String = source.substring(start, end)
}

/**
 * Single-pass, O(N), zero-recursion dialect-aware SQL lexer.
 */
object SqlLexer {

    fun isHashCommentStart(sql: String, index: Int, dialect: DatabaseType?): Boolean {
        if (dialect == DatabaseType.MYSQL || dialect == DatabaseType.MARIADB) return true
        if (dialect == DatabaseType.POSTGRESQL || dialect == DatabaseType.MSSQL || dialect == DatabaseType.SQLITE) {
            return false
        }
        val prev = if (index > 0) sql[index - 1] else '\u0000'
        val prevOk = prev == '\u0000' || prev.isWhitespace() || prev == '\uFEFF' || prev == ';'
        if (!prevOk) return false
        val next = if (index + 1 < sql.length) sql[index + 1] else '\u0000'
        return next == '\u0000' || next == '\n' || next == '\r' || next == ' ' || next == '\t'
    }

    fun supportsBackslashEscape(sql: String, openQuoteIdx: Int, dialect: DatabaseType?): Boolean {
        if (dialect == null || dialect == DatabaseType.MYSQL || dialect == DatabaseType.MARIADB) return true
        if (dialect == DatabaseType.POSTGRESQL && openQuoteIdx > 0) {
            val prev = sql[openQuoteIdx - 1]
            if (prev == 'E' || prev == 'e') {
                val beforePrev = if (openQuoteIdx >= 2) sql[openQuoteIdx - 2] else '\u0000'
                return !(beforePrev.isLetterOrDigit() || beforePrev == '_' || beforePrev == '$')
            }
        }
        return false
    }

    private fun matchDollarQuoteTag(sql: String, start: Int, dialect: DatabaseType?): String? {
        if (dialect != null && dialect != DatabaseType.POSTGRESQL) return null
        if (start >= sql.length || sql[start] != '$') return null
        if (start > 0) {
            val prev = sql[start - 1]
            if (prev.isLetterOrDigit() || prev == '_' || prev == '$') return null
        }
        if (start + 1 < sql.length && sql[start + 1] == '$') return "$$"
        var j = start + 1
        if (j < sql.length && isAsciiTagStart(sql[j])) {
            j++
            while (j < sql.length && isAsciiTagPart(sql[j])) {
                j++
            }
            if (j < sql.length && sql[j] == '$') {
                return sql.substring(start, j + 1)
            }
        }
        return null
    }

    private fun isAsciiTagStart(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch == '_'

    private fun isAsciiTagPart(ch: Char): Boolean =
        isAsciiTagStart(ch) || ch in '0'..'9'

    fun tokenize(sql: String, dialect: DatabaseType? = null): List<SqlToken> {
        val len = sql.length
        if (len == 0) return emptyList()
        val tokens = ArrayList<SqlToken>((len / 4).coerceAtLeast(8))
        val allowConditionalComments =
            dialect == null || dialect == DatabaseType.MYSQL || dialect == DatabaseType.MARIADB
        val allowNestedBlockComments =
            dialect == DatabaseType.POSTGRESQL || dialect == DatabaseType.MSSQL
        val allowDoubleQuoteBackslash =
            dialect == DatabaseType.MYSQL || dialect == DatabaseType.MARIADB
        val allowBracketIdent =
            dialect == null || dialect == DatabaseType.MSSQL || dialect == DatabaseType.SQLITE
        val bracketAllowsDoubleEscape = dialect != DatabaseType.SQLITE

        var conditionalDepth = 0
        var i = 0
        while (i < len) {
            val ch = sql[i]
            val next = if (i + 1 < len) sql[i + 1] else '\u0000'

            // Whitespace (including leading/embedded UTF-8 BOM so token offsets stay exact)
            if (ch == '\uFEFF' || ch.isWhitespace()) {
                val start = i
                i++
                while (i < len && (sql[i] == '\uFEFF' || sql[i].isWhitespace())) {
                    i++
                }
                tokens.add(SqlToken(SqlTokenType.WHITESPACE, start, i))
                continue
            }

            // Closing delimiter of MySQL/MariaDB conditional comment
            if (conditionalDepth > 0 && ch == '*' && next == '/') {
                tokens.add(SqlToken(SqlTokenType.COMMENT, i, i + 2))
                conditionalDepth--
                i += 2
                continue
            }

            // Line comment: --
            if (ch == '-' && next == '-') {
                val start = i
                i += 2
                while (i < len && sql[i] != '\n' && sql[i] != '\r') {
                    i++
                }
                tokens.add(SqlToken(SqlTokenType.COMMENT, start, i))
                continue
            }

            // Dialect-aware # line comment
            if (ch == '#' && isHashCommentStart(sql, i, dialect)) {
                val start = i
                i++
                while (i < len && sql[i] != '\n' && sql[i] != '\r') {
                    i++
                }
                tokens.add(SqlToken(SqlTokenType.COMMENT, start, i))
                continue
            }

            // Block comments and MySQL/MariaDB conditional comments (/*!digits? ... */ / /*M!digits? ... */)
            if (ch == '/' && next == '*') {
                val start = i
                if (allowConditionalComments) {
                    val c2 = if (i + 2 < len) sql[i + 2] else '\u0000'
                    val c3 = if (i + 3 < len) sql[i + 3] else '\u0000'
                    val headerEnd = when {
                        c2 == '!' -> i + 3
                        c2 == 'M' && c3 == '!' -> i + 4
                        else -> -1
                    }
                    if (headerEnd != -1) {
                        var j = headerEnd
                        while (j < len && sql[j] in '0'..'9') {
                            j++
                        }
                        tokens.add(SqlToken(SqlTokenType.COMMENT, start, j))
                        conditionalDepth++
                        i = j
                        continue
                    }
                }
                i += 2
                if (allowNestedBlockComments) {
                    var depth = 1
                    while (i < len && depth > 0) {
                        val bc = sql[i]
                        val bn = if (i + 1 < len) sql[i + 1] else '\u0000'
                        if (bc == '/' && bn == '*') {
                            depth++
                            i += 2
                        } else if (bc == '*' && bn == '/') {
                            depth--
                            i += 2
                        } else {
                            i++
                        }
                    }
                } else {
                    while (i < len) {
                        if (sql[i] == '*' && i + 1 < len && sql[i + 1] == '/') {
                            i += 2
                            break
                        }
                        i++
                    }
                }
                tokens.add(SqlToken(SqlTokenType.COMMENT, start, i))
                continue
            }

            // PostgreSQL dollar-quoted literal
            if (ch == '$') {
                val tag = matchDollarQuoteTag(sql, i, dialect)
                if (tag != null) {
                    val start = i
                    i += tag.length
                    val closeIdx = sql.indexOf(tag, i)
                    i = if (closeIdx >= 0) closeIdx + tag.length else len
                    tokens.add(SqlToken(SqlTokenType.DOLLAR_QUOTE, start, i))
                    continue
                }
            }

            // Single-quoted string literal
            if (ch == '\'') {
                val start = i
                val useBackslash = supportsBackslashEscape(sql, i, dialect)
                i++
                while (i < len) {
                    val sc = sql[i]
                    if (useBackslash && sc == '\\' && i + 1 < len) {
                        i += 2
                        continue
                    }
                    if (sc == '\'') {
                        if (i + 1 < len && sql[i + 1] == '\'') {
                            i += 2
                            continue
                        }
                        i++
                        break
                    }
                    i++
                }
                tokens.add(SqlToken(SqlTokenType.SINGLE_QUOTE, start, i))
                continue
            }

            // Double-quoted identifier / string
            if (ch == '"') {
                val start = i
                i++
                while (i < len) {
                    val dc = sql[i]
                    if (allowDoubleQuoteBackslash && dc == '\\' && i + 1 < len) {
                        i += 2
                        continue
                    }
                    if (dc == '"') {
                        if (i + 1 < len && sql[i + 1] == '"') {
                            i += 2
                            continue
                        }
                        i++
                        break
                    }
                    i++
                }
                tokens.add(SqlToken(SqlTokenType.DOUBLE_QUOTE, start, i))
                continue
            }

            // Backtick identifier
            if (ch == '`') {
                val start = i
                i++
                while (i < len) {
                    if (sql[i] == '`') {
                        if (i + 1 < len && sql[i + 1] == '`') {
                            i += 2
                            continue
                        }
                        i++
                        break
                    }
                    i++
                }
                tokens.add(SqlToken(SqlTokenType.BACKTICK_IDENT, start, i))
                continue
            }

            // Bracket identifier [col] (MSSQL with ]] escape, SQLite ends at first ])
            if (ch == '[' && allowBracketIdent) {
                val start = i
                i++
                while (i < len) {
                    if (sql[i] == ']') {
                        if (bracketAllowsDoubleEscape && i + 1 < len && sql[i + 1] == ']') {
                            i += 2
                            continue
                        }
                        i++
                        break
                    }
                    i++
                }
                tokens.add(SqlToken(SqlTokenType.BRACKET_IDENT, start, i))
                continue
            }

            // Structural punctuation
            if (ch == ';') {
                tokens.add(SqlToken(SqlTokenType.SEMICOLON, i, i + 1))
                i++
                continue
            }
            if (ch == '(') {
                tokens.add(SqlToken(SqlTokenType.LPAREN, i, i + 1))
                i++
                continue
            }
            if (ch == ')') {
                tokens.add(SqlToken(SqlTokenType.RPAREN, i, i + 1))
                i++
                continue
            }

            // Numeric literal
            if (ch in '0'..'9') {
                val start = i
                if (ch == '0' && (next == 'x' || next == 'X')) {
                    i += 2
                    while (i < len && isHexDigit(sql[i])) i++
                } else {
                    i++
                    while (i < len && sql[i] in '0'..'9') i++
                    if (i + 1 < len && sql[i] == '.' && sql[i + 1] in '0'..'9') {
                        i += 2
                        while (i < len && sql[i] in '0'..'9') i++
                    }
                    if (i < len && (sql[i] == 'e' || sql[i] == 'E')) {
                        val expStart = i
                        i++
                        if (i < len && (sql[i] == '+' || sql[i] == '-')) i++
                        val digitsStart = i
                        while (i < len && sql[i] in '0'..'9') i++
                        if (i == digitsStart) i = expStart
                    }
                }
                tokens.add(SqlToken(SqlTokenType.NUMBER, start, i))
                continue
            }

            // Unicode word / identifier / keyword
            if (ch.isLetter() || ch == '_') {
                val start = i
                i++
                while (i < len && (sql[i].isLetterOrDigit() || sql[i] == '_')) {
                    i++
                }
                tokens.add(SqlToken(SqlTokenType.WORD, start, i))
                continue
            }

            // Operator / other single symbol
            tokens.add(SqlToken(SqlTokenType.OPERATOR, i, i + 1))
            i++
        }

        return tokens
    }

    private fun isHexDigit(ch: Char): Boolean =
        ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

    /**
     * Finds the SQL statement (or Redis line command) at [cursorPos] using half-open [start, end)
     * spans so a cursor right after ';' selects the next statement.
     */
    fun findStatementAtCursor(
        text: String,
        cursorPos: Int,
        dialect: DatabaseType? = null,
        isRedis: Boolean = false
    ): String? {
        val len = text.length
        if (len == 0) return null
        val safeCursor = cursorPos.coerceIn(0, len)

        if (isRedis) {
            var idx = 0
            while (idx <= len) {
                val lineStart = idx
                var lineEnd = idx
                while (lineEnd < len && text[lineEnd] != '\n' && text[lineEnd] != '\r') {
                    lineEnd++
                }
                val nextIdx = when {
                    lineEnd < len && text[lineEnd] == '\r' && lineEnd + 1 < len && text[lineEnd + 1] == '\n' -> lineEnd + 2
                    lineEnd < len -> lineEnd + 1
                    else -> len + 1
                }
                if (safeCursor in lineStart..lineEnd || (nextIdx <= len && safeCursor in lineEnd until nextIdx)) {
                    val trimmed = text.substring(lineStart, lineEnd).removePrefix("\uFEFF").trim()
                    return if (trimmed.isEmpty() || trimmed.startsWith("#")) null else trimmed
                }
                idx = nextIdx
            }
            return null
        }

        val tokens = tokenize(text, dialect)
        val spans = mutableListOf<Triple<Int, Int, String>>()
        var segStart = 0
        var hasCode = false

        for (token in tokens) {
            when (token.type) {
                SqlTokenType.SEMICOLON -> {
                    if (hasCode) {
                        val stmt = text.substring(segStart, token.start).removePrefix("\uFEFF").trim()
                        if (stmt.isNotEmpty()) {
                            spans.add(Triple(segStart, token.end, stmt))
                        }
                    }
                    segStart = token.end
                    hasCode = false
                }
                SqlTokenType.WHITESPACE, SqlTokenType.COMMENT -> Unit
                else -> hasCode = true
            }
        }

        if (hasCode && segStart < len) {
            val tail = text.substring(segStart, len).removePrefix("\uFEFF").trim()
            if (tail.isNotEmpty()) {
                spans.add(Triple(segStart, len, tail))
            }
        }

        if (spans.isEmpty()) return null
        return spans.firstOrNull { (start, end, _) -> safeCursor >= start && safeCursor < end }?.third
            ?: spans.lastOrNull { (start, _, _) -> start <= safeCursor }?.third
            ?: spans.first().third
    }
}
