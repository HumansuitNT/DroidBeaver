package com.droidbeaver.app.data

import com.droidbeaver.app.model.DatabaseType
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SmartCellPreview(
    val badge: String?,
    val formattedText: String?,
    val subtitleHint: String?
)

object DataImporter {

    private val WRITE_LEADING_KEYWORDS = setOf(
        "INSERT", "UPDATE", "DELETE", "REPLACE", "MERGE", "UPSERT",
        "CREATE", "ALTER", "DROP", "TRUNCATE", "RENAME",
        "GRANT", "REVOKE",
        "CALL", "EXEC", "EXECUTE", "DO", "SET", "USE",
        "LOCK", "UNLOCK",
        "BEGIN", "START", "COMMIT", "ROLLBACK", "SAVEPOINT", "RELEASE",
        "VACUUM", "REINDEX", "ANALYZE",
        "ATTACH", "DETACH", "COPY", "LOAD", "IMPORT", "BULK",
        "FLUSH", "KILL", "RESET", "PURGE", "REPAIR", "OPTIMIZE",
        "CHECKPOINT", "CLUSTER", "COMMENT", "SECURITY",
        "DISCARD", "DEALLOCATE", "PREPARE", "LISTEN", "UNLISTEN", "NOTIFY",
        "DBCC", "SHUTDOWN", "RECONFIGURE", "BACKUP", "RESTORE", "REFRESH",
        "HANDLER", "INSTALL", "UNINSTALL", "STOP", "CHANGE"
    )

    private val CTE_WRITE_KEYWORDS = setOf(
        "INSERT", "UPDATE", "DELETE", "MERGE", "UPSERT",
        "CREATE", "ALTER", "DROP", "TRUNCATE"
    )

    private val READ_ONLY_REDIS_COMMANDS = setOf(
        "GET", "MGET", "STRLEN", "GETRANGE", "SUBSTR", "GETBIT", "BITCOUNT", "BITPOS",
        "HGET", "HMGET", "HGETALL", "HKEYS", "HVALS", "HLEN", "HEXISTS", "HSTRLEN", "HRANDFIELD",
        "LRANGE", "LLEN", "LINDEX", "LPOS",
        "SMEMBERS", "SCARD", "SISMEMBER", "SMISMEMBER", "SRANDMEMBER", "SINTER", "SUNION", "SDIFF", "SINTERCARD",
        "ZRANGE", "ZREVRANGE", "ZRANGEBYSCORE", "ZREVRANGEBYSCORE", "ZRANGEBYLEX", "ZREVRANGEBYLEX",
        "ZCARD", "ZCOUNT", "ZLEXCOUNT", "ZSCORE", "ZMSCORE", "ZRANK", "ZREVRANK", "ZRANDMEMBER",
        "EXISTS", "TYPE", "TTL", "PTTL", "EXPIRETIME", "PEXPIRETIME",
        "KEYS", "SCAN", "HSCAN", "SSCAN", "ZSCAN",
        "DBSIZE", "INFO", "PING", "ECHO", "TIME", "LASTSAVE", "RANDOMKEY", "DUMP", "OBJECT",
        "LATENCY", "COMMAND", "ROLE",
        "XLEN", "XRANGE", "XREVRANGE", "XINFO", "XPENDING",
        "PFCOUNT",
        "GEOPOS", "GEODIST", "GEOHASH", "GEOSEARCH",
        "SORT_RO",
        "JSON.GET", "JSON.TYPE", "JSON.STRLEN", "JSON.OBJKEYS", "JSON.OBJLEN", "JSON.ARRLEN",
        "SELECT"
    )

    private val READ_ONLY_MEMORY_SUBCOMMANDS = setOf("USAGE", "STATS", "DOCTOR")
    private val READ_ONLY_SLOWLOG_SUBCOMMANDS = setOf("GET", "LEN")
    private val READ_ONLY_CLIENT_SUBCOMMANDS = setOf("LIST", "INFO", "ID", "GETNAME")
    private val READ_ONLY_ACL_SUBCOMMANDS = setOf("LIST", "WHOAMI", "USERS", "GETUSER", "LOG")
    private val READ_ONLY_CLUSTER_SUBCOMMANDS = setOf("INFO", "NODES", "SLOTS", "SHARDS", "KEYSLOT")

    private val HOST_LABEL_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9])?$")
    private val IPV6_BODY_REGEX = Regex("^[0-9a-fA-F:.]{2,45}$")
    private val VALID_SQL_COLUMN_TYPE_REGEX = Regex(
        """^[A-Za-z][A-Za-z0-9_]*(?:\s+[A-Za-z][A-Za-z0-9_]*){0,4}(?:\(\s*(?:\d+(?:\s*,\s*\d+)?|MAX)\s*\))?(?:\s+(?:UNSIGNED|SIGNED|ZEROFILL|WITH\s+TIME\s+ZONE|WITHOUT\s+TIME\s+ZONE))?(?:\[\s*\])*$""",
        RegexOption.IGNORE_CASE
    )
    private val FORBIDDEN_SQL_TYPE_TOKENS = setOf(
        "SELECT", "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "CREATE", "TRUNCATE",
        "UNION", "EXEC", "EXECUTE", "GRANT", "REVOKE", "FROM", "WHERE", "INTO",
        "VALUES", "SET", "OR", "AND", "NOT", "NULL", "PRIMARY", "KEY", "FOREIGN",
        "REFERENCES", "CHECK", "DEFAULT", "CONSTRAINT", "TABLE", "DATABASE", "SCHEMA"
    )

    fun isValidHost(host: String): Boolean {
        val trimmed = host.trim()
        if (trimmed.isEmpty() || trimmed.length > 253) return false
        for (ch in trimmed) {
            if (ch <= '\u0020' || ch == '\u007F' || ch.isWhitespace()) return false
            if (ch in "?&;/\\@#'\"`%<>{}|^=,") return false
        }
        // Bracketed IPv6 literal e.g. [::1]
        if (trimmed.startsWith("[") || trimmed.endsWith("]")) {
            if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return false
            val inner = trimmed.substring(1, trimmed.length - 1)
            return inner.count { it == ':' } >= 2 && IPV6_BODY_REGEX.matches(inner)
        }
        // Unbracketed IPv6 literal (must contain at least two colons to reject host:port smuggling)
        if (trimmed.contains(':')) {
            return trimmed.count { it == ':' } >= 2 && IPV6_BODY_REGEX.matches(trimmed)
        }
        // IPv4 literal check
        val labels = trimmed.split('.')
        if (labels.size == 4 && labels.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
            return labels.all { part ->
                part.length <= 3 && (part.toIntOrNull()?.let { it in 0..255 } == true)
            }
        }
        // Hostname / DNS labels
        if (trimmed.startsWith('.') || trimmed.endsWith('.')) return false
        return labels.all { it.isNotEmpty() && HOST_LABEL_REGEX.matches(it) }
    }

    fun isValidSqlColumnType(type: String): Boolean {
        val trimmed = type.trim()
        if (trimmed.isEmpty() || trimmed.length > 80) return false
        if (trimmed.any { it == ';' || it == '\'' || it == '"' || it == '`' || it == '\\' || it == '\n' || it == '\r' || it == '\t' || it == '#' || it == '$' || it == '=' }) {
            return false
        }
        if (trimmed.contains("--") || trimmed.contains("/*") || trimmed.contains("*/")) return false
        if (!VALID_SQL_COLUMN_TYPE_REGEX.matches(trimmed)) return false
        val tokens = trimmed.split(Regex("[^A-Za-z0-9_]+")).filter { it.isNotEmpty() }
        return tokens.none { it.uppercase(Locale.ROOT) in FORBIDDEN_SQL_TYPE_TOKENS }
    }

    /**
     * Checks whether a server-supplied DEFAULT metadata expression is safe to inline into generated DDL.
     */
    fun isSafeServerDefaultExpr(defaultExpr: String, dialect: DatabaseType? = null): Boolean {
        val trimmed = defaultExpr.trim()
        if (trimmed.isEmpty() || trimmed.length > 256) return false
        if (trimmed.any { it == '\n' || it == '\r' || it == '\u0000' }) return false
        if (trimmed.contains("--") || trimmed.contains("/*") || trimmed.contains("*/")) return false
        val codeOnly = stripCommentsAndLiterals(trimmed, dialect)
        if (codeOnly.contains(';')) return false
        if (isWriteSql(trimmed, dialect)) return false
        return true
    }

    /**
     * Strips line breaks and NUL characters so untrusted strings cannot break out of a single-line SQL comment.
     */
    fun sanitizeSqlComment(text: String): String =
        text.replace('\r', ' ').replace('\n', ' ').replace('\u0000', ' ')

    /**
     * Decodes raw text bytes with BOM detection (UTF-8, UTF-32LE/BE, UTF-16LE/BE) and
     * automatic fallback to Windows-1251 (CP1251) when invalid UTF-8 sequences are detected.
     */
    fun decodeTextBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        // UTF-8 BOM: EF BB BF
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        // UTF-32LE BOM: FF FE 00 00 (must check before 2-byte UTF-16LE BOM)
        if (bytes.size >= 4 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xFE.toByte() &&
            bytes[2] == 0x00.toByte() &&
            bytes[3] == 0x00.toByte()
        ) {
            return String(bytes, 4, bytes.size - 4, Charset.forName("UTF-32LE"))
        }
        // UTF-32BE BOM: 00 00 FE FF (must check before 2-byte UTF-16BE BOM)
        if (bytes.size >= 4 &&
            bytes[0] == 0x00.toByte() &&
            bytes[1] == 0x00.toByte() &&
            bytes[2] == 0xFE.toByte() &&
            bytes[3] == 0xFF.toByte()
        ) {
            return String(bytes, 4, bytes.size - 4, Charset.forName("UTF-32BE"))
        }
        // UTF-16LE BOM: FF FE
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        // UTF-16BE BOM: FE FF
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        // Strict UTF-8 validation; fall back to Windows-1251 for legacy Cyrillic exports
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            runCatching { String(bytes, Charset.forName("windows-1251")) }
                .getOrElse { String(bytes, Charsets.UTF_8) }
        }
    }

    internal fun isHashCommentStart(sql: String, index: Int, dialect: DatabaseType?): Boolean =
        SqlLexer.isHashCommentStart(sql, index, dialect)

    internal fun supportsBackslashEscape(sql: String, openQuoteIdx: Int, dialect: DatabaseType?): Boolean =
        SqlLexer.supportsBackslashEscape(sql, openQuoteIdx, dialect)

    fun firstSqlKeyword(sql: String, dialect: DatabaseType? = null): String? {
        val tokens = SqlLexer.tokenize(sql, dialect)
        val firstWord = tokens.firstOrNull { it.type == SqlTokenType.WORD } ?: return null
        return firstWord.text(sql).uppercase(Locale.ROOT)
    }

    fun splitSqlStatements(sql: String, dialect: DatabaseType? = null): List<String> {
        val tokens = SqlLexer.tokenize(sql, dialect)
        if (tokens.isEmpty()) return emptyList()

        val out = mutableListOf<String>()
        var segStart = 0
        var hasCode = false

        for (token in tokens) {
            when (token.type) {
                SqlTokenType.SEMICOLON -> {
                    if (hasCode) {
                        val stmt = sql.substring(segStart, token.start).removePrefix("\uFEFF").trim()
                        if (stmt.isNotEmpty()) out.add(stmt)
                    }
                    segStart = token.end
                    hasCode = false
                }
                SqlTokenType.WHITESPACE, SqlTokenType.COMMENT -> Unit
                else -> hasCode = true
            }
        }

        if (hasCode && segStart < sql.length) {
            val tail = sql.substring(segStart, sql.length).removePrefix("\uFEFF").trim()
            if (tail.isNotEmpty()) out.add(tail)
        }
        return out
    }

    /**
     * Strips SQL comments and string/identifier literals via [SqlLexer], replacing them with
     * spaces so keyword analysis never matches text inside literals or comments.
     */
    internal fun stripCommentsAndLiterals(sql: String, dialect: DatabaseType? = null): String {
        val tokens = SqlLexer.tokenize(sql, dialect)
        if (tokens.isEmpty()) return ""
        val sb = StringBuilder(sql.length)
        for (token in tokens) {
            when (token.type) {
                SqlTokenType.COMMENT,
                SqlTokenType.SINGLE_QUOTE,
                SqlTokenType.DOUBLE_QUOTE,
                SqlTokenType.BACKTICK_IDENT,
                SqlTokenType.BRACKET_IDENT,
                SqlTokenType.DOLLAR_QUOTE -> sb.append(' ')
                else -> sb.append(sql, token.start, token.end)
            }
        }
        return sb.toString()
    }

    private fun hasLockingOrIntoClause(sql: String, codeTokens: List<SqlToken>): Boolean {
        for (i in codeTokens.indices) {
            val tok = codeTokens[i]
            if (tok.type != SqlTokenType.WORD) continue
            val word = tok.text(sql).uppercase(Locale.ROOT)
            if (word == "INTO") return true
            if (word == "FOR") {
                val w1 = codeTokens.getOrNull(i + 1)?.takeIf { it.type == SqlTokenType.WORD }
                    ?.text(sql)?.uppercase(Locale.ROOT)
                val w2 = codeTokens.getOrNull(i + 2)?.takeIf { it.type == SqlTokenType.WORD }
                    ?.text(sql)?.uppercase(Locale.ROOT)
                val w3 = codeTokens.getOrNull(i + 3)?.takeIf { it.type == SqlTokenType.WORD }
                    ?.text(sql)?.uppercase(Locale.ROOT)
                if (w1 == "UPDATE" || w1 == "SHARE") return true
                if (w1 == "NO" && w2 == "KEY" && w3 == "UPDATE") return true
                if (w1 == "KEY" && w2 == "SHARE") return true
            }
            if (word == "LOCK") {
                val w1 = codeTokens.getOrNull(i + 1)?.takeIf { it.type == SqlTokenType.WORD }
                    ?.text(sql)?.uppercase(Locale.ROOT)
                val w2 = codeTokens.getOrNull(i + 2)?.takeIf { it.type == SqlTokenType.WORD }
                    ?.text(sql)?.uppercase(Locale.ROOT)
                val w3 = codeTokens.getOrNull(i + 3)?.takeIf { it.type == SqlTokenType.WORD }
                    ?.text(sql)?.uppercase(Locale.ROOT)
                if (w1 == "IN" && w2 == "SHARE" && w3 == "MODE") return true
            }
        }
        return false
    }

    private fun isWriteStatementTokens(sql: String, codeTokens: List<SqlToken>): Boolean {
        if (codeTokens.isEmpty()) return false
        var firstIdx = 0
        while (firstIdx < codeTokens.size && codeTokens[firstIdx].type == SqlTokenType.LPAREN) {
            firstIdx++
        }
        val firstTok = codeTokens.getOrNull(firstIdx) ?: return false
        if (firstTok.type != SqlTokenType.WORD) return false
        val firstKw = firstTok.text(sql).uppercase(Locale.ROOT)

        if (firstKw in WRITE_LEADING_KEYWORDS) return true

        if (firstKw == "WITH") {
            for (i in (firstIdx + 1) until codeTokens.size) {
                val tok = codeTokens[i]
                if (tok.type != SqlTokenType.WORD) continue
                val word = tok.text(sql).uppercase(Locale.ROOT)
                if (word in CTE_WRITE_KEYWORDS) return true
                if (word == "REPLACE" && codeTokens.getOrNull(i + 1)?.type != SqlTokenType.LPAREN) {
                    return true
                }
            }
            return hasLockingOrIntoClause(sql, codeTokens)
        }

        if (firstKw == "EXPLAIN") {
            return codeTokens.any {
                if (it.type != SqlTokenType.WORD) return@any false
                val w = it.text(sql).uppercase(Locale.ROOT)
                w == "ANALYZE" || w == "ANALYSE"
            }
        }

        if (firstKw == "PRAGMA") {
            return codeTokens.any { it.type == SqlTokenType.OPERATOR && it.text(sql) == "=" }
        }

        if (firstKw == "SELECT") {
            return hasLockingOrIntoClause(sql, codeTokens)
        }

        return false
    }

    fun isWriteSql(sql: String, dialect: DatabaseType? = null): Boolean {
        val tokens = SqlLexer.tokenize(sql, dialect)
        if (tokens.isEmpty()) return false

        val stmtTokens = mutableListOf<SqlToken>()
        for (token in tokens) {
            when (token.type) {
                SqlTokenType.SEMICOLON -> {
                    if (isWriteStatementTokens(sql, stmtTokens)) return true
                    stmtTokens.clear()
                }
                SqlTokenType.WHITESPACE, SqlTokenType.COMMENT -> Unit
                else -> stmtTokens.add(token)
            }
        }
        return isWriteStatementTokens(sql, stmtTokens)
    }

    fun tokenizeRedisCommand(cmd: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuote = false
        var quoteChar = '"'
        var hasToken = false
        var i = 0
        while (i < cmd.length) {
            val ch = cmd[i]
            when {
                inQuote -> {
                    if (ch == '\\' && i + 1 < cmd.length) {
                        val next = cmd[++i]
                        when (next) {
                            'n' -> cur.append('\n')
                            'r' -> cur.append('\r')
                            't' -> cur.append('\t')
                            else -> cur.append(next)
                        }
                    } else if (ch == quoteChar) {
                        inQuote = false
                    } else {
                        cur.append(ch)
                    }
                }
                ch == '\\' && i + 1 < cmd.length -> {
                    hasToken = true
                    cur.append(cmd[++i])
                }
                ch == '"' || ch == '\'' -> {
                    inQuote = true
                    hasToken = true
                    quoteChar = ch
                }
                ch.isWhitespace() -> {
                    if (hasToken) {
                        out.add(cur.toString())
                        cur.clear()
                        hasToken = false
                    }
                }
                else -> {
                    hasToken = true
                    cur.append(ch)
                }
            }
            i++
        }
        if (hasToken) out.add(cur.toString())
        return out
    }

    private fun isReadOnlyRedisTokens(tokens: List<String>): Boolean {
        val cmd = tokens.firstOrNull()?.uppercase(Locale.ROOT) ?: return true
        val sub = tokens.getOrNull(1)?.uppercase(Locale.ROOT)
        return when (cmd) {
            in READ_ONLY_REDIS_COMMANDS -> true
            "MEMORY" -> sub in READ_ONLY_MEMORY_SUBCOMMANDS
            "CONFIG" -> sub == "GET"
            "SLOWLOG" -> sub in READ_ONLY_SLOWLOG_SUBCOMMANDS
            "CLIENT" -> sub in READ_ONLY_CLIENT_SUBCOMMANDS
            "ACL" -> sub in READ_ONLY_ACL_SUBCOMMANDS
            "CLUSTER" -> sub in READ_ONLY_CLUSTER_SUBCOMMANDS
            "SORT" -> tokens.drop(1).none { it.equals("STORE", ignoreCase = true) }
            else -> false // Fail closed on unknown, mutating, pub/sub, HELLO, MONITOR, etc.
        }
    }

    fun isWriteRedisCommand(cmd: String): Boolean {
        val lines = cmd.lines()
        for (rawLine in lines) {
            val trimmed = rawLine.removePrefix("\uFEFF").trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val tokens = tokenizeRedisCommand(trimmed)
            if (tokens.isEmpty()) continue
            if (!isReadOnlyRedisTokens(tokens)) return true
        }
        return false
    }

    fun formatSqlBeautify(sql: String, dialect: DatabaseType? = null): String {
        val raw = sql.trim()
        if (raw.isEmpty()) return ""

        // Build a guaranteed collision-free placeholder prefix not present anywhere in input
        var markerPrefix = "__DBVR_TOK_"
        while (raw.contains(markerPrefix)) {
            markerPrefix += "X_"
        }
        val lineBreakMarker = "${markerPrefix}NL__"

        val tokens = SqlLexer.tokenize(raw, dialect)
        val protectedTexts = mutableListOf<String>()
        val substituted = StringBuilder(raw.length + 32)

        for (token in tokens) {
            val text = token.text(raw)
            when (token.type) {
                SqlTokenType.SINGLE_QUOTE,
                SqlTokenType.DOUBLE_QUOTE,
                SqlTokenType.BACKTICK_IDENT,
                SqlTokenType.BRACKET_IDENT,
                SqlTokenType.DOLLAR_QUOTE -> {
                    val idx = protectedTexts.size
                    protectedTexts.add(text)
                    substituted.append(markerPrefix).append(idx).append("__")
                }
                SqlTokenType.COMMENT -> {
                    val idx = protectedTexts.size
                    protectedTexts.add(text)
                    substituted.append(markerPrefix).append(idx).append("__")
                    if (text.startsWith("--") || text.startsWith("#")) {
                        substituted.append(lineBreakMarker)
                    }
                }
                else -> substituted.append(text)
            }
        }

        val breakBefore = listOf(
            "SELECT ", "FROM ", "WHERE ", "INNER JOIN ", "LEFT JOIN ", "RIGHT JOIN ",
            "FULL JOIN ", "JOIN ", "GROUP BY ", "HAVING ", "ORDER BY ", "LIMIT ",
            "OFFSET ", "UNION ", "VALUES ", "SET ", "AND ", "OR "
        )
        val breakRegex = Regex("(?i)\\s+(?=${breakBefore.joinToString("|") { Regex.escape(it) }})")

        var normalized = substituted.toString().replace(Regex("[ \\t\\r\\n]+"), " ")
        normalized = breakRegex.replace(normalized, "\n")
        normalized = normalized.replace(lineBreakMarker, "\n")

        // Format and indent lines BEFORE restoring literals/dollar-quotes so interior lines are untouched
        val formatted = normalized.trim().lines().joinToString("\n") { line ->
            val trimmed = line.trim()
            val upper = trimmed.uppercase(Locale.ROOT)
            if (upper.startsWith("AND ") || upper.startsWith("OR ")) "  $trimmed" else trimmed
        }

        // Single-pass marker restoration
        val out = StringBuilder(formatted.length + 64)
        var i = 0
        while (i < formatted.length) {
            if (formatted.startsWith(markerPrefix, i)) {
                val numStart = i + markerPrefix.length
                val endMarker = formatted.indexOf("__", numStart)
                if (endMarker > numStart) {
                    val idx = formatted.substring(numStart, endMarker).toIntOrNull()
                    if (idx != null && idx in protectedTexts.indices) {
                        out.append(protectedTexts[idx])
                        i = endMarker + 2
                        continue
                    }
                }
            }
            out.append(formatted[i])
            i++
        }
        return out.toString()
    }

    private fun detectCsvDelimiter(content: String): Char {
        var i = 0
        val len = content.length
        // Skip leading blank lines (spaces / CR / LF only; do not skip tabs in case TSV starts with empty cell)
        while (i < len) {
            var lineEnd = i
            var hasNonSpace = false
            while (lineEnd < len && content[lineEnd] != '\n' && content[lineEnd] != '\r') {
                if (content[lineEnd] != ' ') hasNonSpace = true
                lineEnd++
            }
            if (hasNonSpace) break
            i = if (lineEnd + 1 < len && content[lineEnd] == '\r' && content[lineEnd + 1] == '\n') {
                lineEnd + 2
            } else {
                lineEnd + 1
            }
        }

        var inQuotes = false
        var fieldStart = true
        var commaCount = 0
        var semiCount = 0
        var tabCount = 0
        while (i < len) {
            val ch = content[i]
            val next = if (i + 1 < len) content[i + 1] else '\u0000'
            when {
                inQuotes -> {
                    if (ch == '"' && next == '"') {
                        i += 2
                        continue
                    } else if (ch == '"') {
                        inQuotes = false
                    }
                }
                ch == '"' && fieldStart -> {
                    inQuotes = true
                    fieldStart = false
                }
                ch == '\n' || ch == '\r' -> break
                ch == ',' -> {
                    commaCount++
                    fieldStart = true
                }
                ch == ';' -> {
                    semiCount++
                    fieldStart = true
                }
                ch == '\t' -> {
                    tabCount++
                    fieldStart = true
                }
                else -> fieldStart = false
            }
            i++
        }
        return when {
            tabCount > commaCount && tabCount >= semiCount -> '\t'
            semiCount > commaCount -> ';'
            else -> ','
        }
    }

    private data class CsvCell(val value: String, val quoted: Boolean)

    fun parseCsv(content: String, validateCsvWidths: Boolean = false): Pair<List<String>, List<List<String?>>> {
        val cleanContent = content.removePrefix("\uFEFF")
        val delimiter = detectCsvDelimiter(cleanContent)
        val rows = mutableListOf<List<CsvCell>>()
        val currentRow = mutableListOf<CsvCell>()
        val cell = StringBuilder()
        var inQuotes = false
        var cellQuoted = false
        var i = 0

        fun finishRow() {
            currentRow.add(CsvCell(cell.toString(), cellQuoted))
            cell.clear()
            cellQuoted = false
            // Skip only truly blank lines (single unquoted empty/whitespace cell); keep rows like ",," or "\"\""
            val isBlankLine = currentRow.size == 1 && !currentRow[0].quoted && currentRow[0].value.isBlank()
            if (!isBlankLine) {
                rows.add(currentRow.toList())
            }
            currentRow.clear()
        }

        while (i < cleanContent.length) {
            val ch = cleanContent[i]
            val next = if (i + 1 < cleanContent.length) cleanContent[i + 1] else '\u0000'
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
                ch == '"' && cell.isEmpty() && !cellQuoted -> {
                    inQuotes = true
                    cellQuoted = true
                }
                ch == delimiter -> {
                    currentRow.add(CsvCell(cell.toString(), cellQuoted))
                    cell.clear()
                    cellQuoted = false
                }
                ch == '\r' && next == '\n' -> {
                    finishRow()
                    i += 2
                    continue
                }
                ch == '\n' || ch == '\r' -> {
                    finishRow()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (inQuotes) {
            throw IllegalArgumentException("CSV содержит незакрытую кавычку в конце файла")
        }
        if (cell.isNotEmpty() || cellQuoted || currentRow.isNotEmpty()) {
            finishRow()
        }
        if (rows.isEmpty()) return emptyList<String>() to emptyList()
        val headers = rows.first().map { it.value.trim().removePrefix("\uFEFF") }
        val dataRows = rows.drop(1).mapIndexed { rowIdx, r ->
            if (validateCsvWidths && r.size != headers.size) {
                throw IllegalArgumentException(
                    "CSV строка ${rowIdx + 2}: ожидалось ${headers.size} колонок, получено ${r.size}"
                )
            }
            headers.indices.map { idx ->
                val c = r.getOrNull(idx)
                when {
                    c == null -> null
                    !c.quoted && c.value.equals("NULL", ignoreCase = true) -> null
                    else -> c.value
                }
            }
        }
        return headers to dataRows
    }

    fun parseJsonArray(content: String): Pair<List<String>, List<List<String?>>> {
        val (headers, maps) = parseJsonArrayAsMaps(content)
        val rows = maps.map { rowMap ->
            headers.map { k -> rowMap[k] }
        }
        return headers to rows
    }

    /**
     * Parses a JSON array of objects while distinguishing missing keys (absent from map -> DB DEFAULT)
     * from explicit JSON null values (present in map with null value -> SQL NULL).
     */
    fun parseJsonArrayAsMaps(content: String): Pair<List<String>, List<Map<String, String?>>> {
        val trimmed = content.removePrefix("\uFEFF").trim()
        val arr = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONArray().put(JSONObject(trimmed))
        if (arr.length() == 0) return emptyList<String>() to emptyList()
        val colSet = linkedSetOf<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val keys = obj.keys()
            while (keys.hasNext()) colSet.add(keys.next())
        }
        val headers = colSet.toList()
        val rows = mutableListOf<Map<String, String?>>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rowMap = linkedMapOf<String, String?>()
            headers.forEach { k ->
                if (obj.has(k)) {
                    rowMap[k] = if (obj.isNull(k)) null else obj.opt(k)?.toString()
                }
            }
            rows.add(rowMap)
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
