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

    private val WRITE_SQL_REGEX = Regex(
        "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|CREATE|REPLACE|MERGE|CALL|EXEC|EXECUTE|COPY|ATTACH|DETACH|PRAGMA|VACUUM|ANALYZE|DO|SET|LOAD|GRANT|REVOKE|RENAME|FLUSH|KILL|SHUTDOWN|OPTIMIZE|REPAIR|RESET|OUTFILE|DUMPFILE|REFRESH|REINDEX|CLUSTER|LOCK|COMMENT|DISCARD|DBCC|BACKUP|RESTORE|BULK|USE)\\b",
        RegexOption.IGNORE_CASE
    )

    private val WRITE_REDIS_COMMANDS = setOf(
        "SET", "SETEX", "PSETEX", "SETNX", "MSET", "MSETNX", "APPEND",
        "INCR", "INCRBY", "INCRBYFLOAT", "DECR", "DECRBY",
        "DEL", "UNLINK", "EXPIRE", "PEXPIRE", "EXPIREAT", "PEXPIREAT", "PERSIST",
        "RENAME", "RENAMENX", "COPY", "MOVE", "RESTORE",
        "GETDEL", "GETSET", "GETEX", "HGETDEL",
        "HSET", "HMSET", "HSETNX", "HDEL", "HINCRBY", "HINCRBYFLOAT",
        "LPUSH", "RPUSH", "LPOP", "RPOP", "BLPOP", "BRPOP", "LSET", "LREM", "LTRIM",
        "LINSERT", "LMOVE", "BLMOVE", "RPOPLPUSH", "BRPOPLPUSH", "LMPOP",
        "SADD", "SREM", "SPOP", "SMOVE", "SINTERSTORE", "SUNIONSTORE", "SDIFFSTORE",
        "ZADD", "ZREM", "ZINCRBY", "ZPOPMIN", "ZPOPMAX", "BZPOPMIN", "BZPOPMAX",
        "ZMPOP", "BZMPOP", "ZUNIONSTORE", "ZINTERSTORE", "ZDIFFSTORE", "ZRANGESTORE",
        "ZREMRANGEBYRANK", "ZREMRANGEBYSCORE", "ZREMRANGEBYLEX",
        "XADD", "XDEL", "XTRIM", "XGROUP", "XACK", "XCLAIM", "XAUTOCLAIM",
        "FLUSHDB", "FLUSHALL", "SWAPDB", "CONFIG", "SHUTDOWN",
        "SAVE", "BGSAVE", "BGREWRITEAOF", "SLAVEOF", "REPLICAOF", "MIGRATE",
        "EVAL", "EVALSHA", "SCRIPT", "FUNCTION", "FCALL", "ACL", "CLIENT",
        "MULTI", "EXEC", "DEBUG", "MODULE", "FAILOVER",
        "PUBLISH", "GEOADD", "GEOSEARCHSTORE", "PFADD", "PFMERGE", "SETBIT", "BITOP", "BITFIELD"
    )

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
     * Decodes raw text bytes with BOM detection (UTF-8, UTF-16LE, UTF-16BE) and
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

    /**
     * Parses a PostgreSQL dollar-quote delimiter starting at [start] (e.g. `$$` or `$tag$`).
     * Returns the full delimiter including both `$` signs, or null if [start] is not a valid dollar-quote.
     */
    private fun matchDollarQuoteTag(sql: String, start: Int): String? {
        if (start >= sql.length || sql[start] != '$') return null
        if (start + 1 < sql.length && sql[start + 1] == '$') return "$$"
        var j = start + 1
        if (j < sql.length && (sql[j].isLetter() || sql[j] == '_')) {
            j++
            while (j < sql.length && (sql[j].isLetterOrDigit() || sql[j] == '_')) {
                j++
            }
            if (j < sql.length && sql[j] == '$') {
                return sql.substring(start, j + 1)
            }
        }
        return null
    }

    internal fun isHashCommentStart(sql: String, index: Int, dialect: DatabaseType?): Boolean {
        if (dialect == DatabaseType.MYSQL || dialect == DatabaseType.MARIADB) return true
        if (dialect == DatabaseType.POSTGRESQL || dialect == DatabaseType.MSSQL || dialect == DatabaseType.SQLITE) return false
        val next = if (index + 1 < sql.length) sql[index + 1] else '\u0000'
        if (next == '\u0000' || next == '\n' || next == '\r' || next == ' ' || next == '\t') return true
        return false
    }

    internal fun supportsBackslashEscape(sql: String, openQuoteIdx: Int, dialect: DatabaseType?): Boolean {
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

    fun firstSqlKeyword(sql: String, dialect: DatabaseType? = null): String? {
        val codeOnly = stripCommentsAndLiterals(sql, dialect).trimStart()
        if (codeOnly.isEmpty()) return null
        var end = 0
        while (end < codeOnly.length && (codeOnly[end].isLetterOrDigit() || codeOnly[end] == '_')) {
            end++
        }
        return if (end > 0) codeOnly.substring(0, end).uppercase(Locale.ROOT) else null
    }

    fun splitSqlStatements(sql: String, dialect: DatabaseType? = null): List<String> {
        val cleanSql = sql.removePrefix("\uFEFF")
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var hasCode = false

        var inSingle = false
        var singleUsesBackslash = false
        var inDouble = false
        var inBacktick = false
        var inBracket = false
        var inLineComment = false
        var inBlockComment = false
        var dollarTag: String? = null

        var i = 0
        val len = cleanSql.length
        while (i < len) {
            val ch = cleanSql[i]
            val next = if (i + 1 < len) cleanSql[i + 1] else '\u0000'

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
            if (dollarTag != null) {
                if (cleanSql.startsWith(dollarTag, i)) {
                    cur.append(dollarTag)
                    i += dollarTag.length
                    dollarTag = null
                    continue
                }
                cur.append(ch)
                i++
                continue
            }
            if (inSingle) {
                cur.append(ch)
                if (singleUsesBackslash && ch == '\\' && next != '\u0000') {
                    cur.append(next)
                    i += 2
                    continue
                }
                if (ch == '\'') {
                    if (next == '\'') {
                        cur.append(next)
                        i += 2
                        continue
                    }
                    inSingle = false
                    singleUsesBackslash = false
                }
                i++
                continue
            }
            if (inDouble) {
                cur.append(ch)
                if (ch == '"') {
                    if (next == '"') {
                        cur.append(next)
                        i += 2
                        continue
                    }
                    inDouble = false
                }
                i++
                continue
            }
            if (inBacktick) {
                cur.append(ch)
                if (ch == '`') {
                    if (next == '`') {
                        cur.append(next)
                        i += 2
                        continue
                    }
                    inBacktick = false
                }
                i++
                continue
            }
            if (inBracket) {
                cur.append(ch)
                if (ch == ']') {
                    if (next == ']') {
                        cur.append(next)
                        i += 2
                        continue
                    }
                    inBracket = false
                }
                i++
                continue
            }

            // Outside any string/comment/identifier
            if (ch == '-' && next == '-') {
                inLineComment = true
                cur.append(ch).append(next)
                i += 2
                continue
            }
            if (ch == '#' && isHashCommentStart(cleanSql, i, dialect)) {
                inLineComment = true
                cur.append(ch)
                i++
                continue
            }
            if (ch == '/' && next == '*') {
                inBlockComment = true
                cur.append(ch).append(next)
                i += 2
                continue
            }
            if (ch == '$') {
                val tag = matchDollarQuoteTag(cleanSql, i)
                if (tag != null) {
                    dollarTag = tag
                    hasCode = true
                    cur.append(tag)
                    i += tag.length
                    continue
                }
            }
            if (ch == ';') {
                val stmt = cur.toString().trim()
                if (hasCode && stmt.isNotEmpty()) {
                    out.add(stmt)
                }
                cur.clear()
                hasCode = false
                i++
                continue
            }

            when (ch) {
                '\'' -> {
                    inSingle = true
                    singleUsesBackslash = supportsBackslashEscape(cleanSql, i, dialect)
                    hasCode = true
                    cur.append(ch)
                }
                '"' -> {
                    inDouble = true
                    hasCode = true
                    cur.append(ch)
                }
                '`' -> {
                    inBacktick = true
                    hasCode = true
                    cur.append(ch)
                }
                '[' -> {
                    if (dialect == null || dialect == DatabaseType.MSSQL || dialect == DatabaseType.SQLITE) {
                        inBracket = true
                    }
                    hasCode = true
                    cur.append(ch)
                }
                else -> {
                    if (!ch.isWhitespace()) hasCode = true
                    cur.append(ch)
                }
            }
            i++
        }

        val tail = cur.toString().trim()
        if (hasCode && tail.isNotEmpty()) {
            out.add(tail)
        }
        return out
    }

    /**
     * Strips SQL comments and string/dollar-quoted literals, replacing them with spaces so
     * keyword analysis never matches text inside literals or comments.
     */
    internal fun stripCommentsAndLiterals(sql: String, dialect: DatabaseType? = null): String {
        val sb = StringBuilder(sql.length)
        var inSingle = false
        var singleUsesBackslash = false
        var inDouble = false
        var inBacktick = false
        var inBracket = false
        var inLineComment = false
        var inBlockComment = false
        var dollarTag: String? = null

        var i = 0
        val len = sql.length
        while (i < len) {
            val ch = sql[i]
            val next = if (i + 1 < len) sql[i + 1] else '\u0000'

            if (inLineComment) {
                if (ch == '\n') {
                    inLineComment = false
                    sb.append('\n')
                }
                i++
                continue
            }
            if (inBlockComment) {
                if (ch == '*' && next == '/') {
                    inBlockComment = false
                    sb.append(' ')
                    i += 2
                    continue
                }
                i++
                continue
            }
            if (dollarTag != null) {
                if (sql.startsWith(dollarTag, i)) {
                    i += dollarTag.length
                    dollarTag = null
                    sb.append(' ')
                    continue
                }
                i++
                continue
            }
            if (inSingle) {
                if (singleUsesBackslash && ch == '\\' && next != '\u0000') {
                    i += 2
                    continue
                }
                if (ch == '\'') {
                    if (next == '\'') {
                        i += 2
                        continue
                    }
                    inSingle = false
                    singleUsesBackslash = false
                    sb.append(' ')
                }
                i++
                continue
            }
            if (inDouble) {
                if (ch == '"') {
                    if (next == '"') {
                        i += 2
                        continue
                    }
                    inDouble = false
                    sb.append(' ')
                }
                i++
                continue
            }
            if (inBacktick) {
                if (ch == '`') {
                    if (next == '`') {
                        i += 2
                        continue
                    }
                    inBacktick = false
                    sb.append(' ')
                }
                i++
                continue
            }
            if (inBracket) {
                if (ch == ']') {
                    if (next == ']') {
                        i += 2
                        continue
                    }
                    inBracket = false
                    sb.append(' ')
                }
                i++
                continue
            }

            if (ch == '-' && next == '-') {
                inLineComment = true
                sb.append(' ')
                i += 2
                continue
            }
            if (ch == '#' && isHashCommentStart(sql, i, dialect)) {
                inLineComment = true
                sb.append(' ')
                i++
                continue
            }
            if (ch == '/' && next == '*') {
                inBlockComment = true
                sb.append(' ')
                i += 2
                continue
            }
            if (ch == '$') {
                val tag = matchDollarQuoteTag(sql, i)
                if (tag != null) {
                    dollarTag = tag
                    sb.append(' ')
                    i += tag.length
                    continue
                }
            }
            when (ch) {
                '\'' -> {
                    inSingle = true
                    singleUsesBackslash = supportsBackslashEscape(sql, i, dialect)
                    sb.append(' ')
                }
                '"' -> {
                    inDouble = true
                    sb.append(' ')
                }
                '`' -> {
                    inBacktick = true
                    sb.append(' ')
                }
                '[' -> {
                    if (dialect == null || dialect == DatabaseType.MSSQL || dialect == DatabaseType.SQLITE) {
                        inBracket = true
                        sb.append(' ')
                    } else {
                        sb.append(ch)
                    }
                }
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    fun isWriteSql(sql: String, dialect: DatabaseType? = null): Boolean {
        val codeOnly = stripCommentsAndLiterals(sql, dialect)
        return WRITE_SQL_REGEX.containsMatchIn(codeOnly)
    }

    fun isWriteRedisCommand(cmd: String): Boolean {
        val trimmed = cmd.trim()
        if (trimmed.isEmpty()) return false
        val firstToken = trimmed.split(Regex("\\s+"), limit = 2).firstOrNull()
            ?.trim('"', '\'')
            ?.uppercase(Locale.ROOT)
            .orEmpty()
        return firstToken in WRITE_REDIS_COMMANDS
    }

    fun formatSqlBeautify(sql: String, dialect: DatabaseType? = null): String {
        val raw = sql.trim()
        if (raw.isEmpty()) return ""

        // Tokenize into protected (strings, quoted identifiers, comments) and unprotected (code) segments
        data class Segment(val text: String, val isProtected: Boolean)

        val segments = mutableListOf<Segment>()
        val buf = StringBuilder()

        fun flush(isProtected: Boolean) {
            if (buf.isNotEmpty()) {
                segments.add(Segment(buf.toString(), isProtected))
                buf.clear()
            }
        }

        var i = 0
        val len = raw.length
        while (i < len) {
            val ch = raw[i]
            val next = if (i + 1 < len) raw[i + 1] else '\u0000'

            // Line comment -- or dialect-aware #
            if ((ch == '-' && next == '-') || (ch == '#' && isHashCommentStart(raw, i, dialect))) {
                flush(false)
                val start = i
                while (i < len && raw[i] != '\n') i++
                segments.add(Segment(raw.substring(start, i), true))
                if (i < len && raw[i] == '\n') {
                    segments.add(Segment("\n", true))
                    i++
                }
                continue
            }
            // Block comment /* ... */
            if (ch == '/' && next == '*') {
                flush(false)
                val start = i
                i += 2
                while (i < len) {
                    if (raw[i] == '*' && i + 1 < len && raw[i + 1] == '/') {
                        i += 2
                        break
                    }
                    i++
                }
                segments.add(Segment(raw.substring(start, i), true))
                continue
            }
            // Dollar-quoted literal
            if (ch == '$') {
                val tag = matchDollarQuoteTag(raw, i)
                if (tag != null) {
                    flush(false)
                    val start = i
                    i += tag.length
                    while (i < len && !raw.startsWith(tag, i)) i++
                    if (i < len) i += tag.length
                    segments.add(Segment(raw.substring(start, i), true))
                    continue
                }
            }
            // Single-quoted string
            if (ch == '\'') {
                flush(false)
                val useBackslash = supportsBackslashEscape(raw, i, dialect)
                val start = i
                i++
                while (i < len) {
                    if (useBackslash && raw[i] == '\\' && i + 1 < len) {
                        i += 2
                        continue
                    }
                    if (raw[i] == '\'') {
                        if (i + 1 < len && raw[i + 1] == '\'') {
                            i += 2
                            continue
                        }
                        i++
                        break
                    }
                    i++
                }
                segments.add(Segment(raw.substring(start, i), true))
                continue
            }
            // Double-quoted or backtick identifier
            if (ch == '"' || ch == '`') {
                flush(false)
                val q = ch
                val start = i
                i++
                while (i < len) {
                    if (raw[i] == q) {
                        if (i + 1 < len && raw[i + 1] == q) {
                            i += 2
                            continue
                        }
                        i++
                        break
                    }
                    i++
                }
                segments.add(Segment(raw.substring(start, i), true))
                continue
            }
            // Bracket identifier [a;b]
            if (ch == '[' && (dialect == null || dialect == DatabaseType.MSSQL || dialect == DatabaseType.SQLITE)) {
                flush(false)
                val start = i
                i++
                while (i < len) {
                    if (raw[i] == ']') {
                        if (i + 1 < len && raw[i + 1] == ']') {
                            i += 2
                            continue
                        }
                        i++
                        break
                    }
                    i++
                }
                segments.add(Segment(raw.substring(start, i), true))
                continue
            }

            buf.append(ch)
            i++
        }
        flush(false)

        val breakBefore = listOf(
            "SELECT ", "FROM ", "WHERE ", "INNER JOIN ", "LEFT JOIN ", "RIGHT JOIN ",
            "FULL JOIN ", "JOIN ", "GROUP BY ", "HAVING ", "ORDER BY ", "LIMIT ",
            "OFFSET ", "UNION ", "VALUES ", "SET ", "AND ", "OR "
        )
        val breakRegex = Regex("(?i)\\s+(?=${breakBefore.joinToString("|") { Regex.escape(it) }})")

        // Format directly on segment list so literal strings matching any marker are never altered
        val result = StringBuilder()
        var pendingLineBreak = false
        for (seg in segments) {
            if (seg.isProtected) {
                if (seg.text == "\n") {
                    result.append('\n')
                    pendingLineBreak = true
                } else {
                    if (pendingLineBreak) {
                        pendingLineBreak = false
                    }
                    result.append(seg.text)
                }
            } else {
                var code = seg.text.replace(Regex("[ \\t\\r\\n]+"), " ")
                if (pendingLineBreak) {
                    code = code.trimStart()
                    pendingLineBreak = false
                }
                code = breakRegex.replace(code, "\n")
                result.append(code)
            }
        }

        // Apply indentation to lines starting with AND / OR
        return result.toString().trim().lines().joinToString("\n") { line ->
            val trimmed = line.trim()
            val upper = trimmed.uppercase(Locale.ROOT)
            if (upper.startsWith("AND ") || upper.startsWith("OR ")) "  $trimmed" else trimmed
        }
    }

    private fun detectCsvDelimiter(content: String): Char {
        var inQuotes = false
        var commaCount = 0
        var semiCount = 0
        for (i in content.indices) {
            val ch = content[i]
            when {
                ch == '"' -> inQuotes = !inQuotes
                !inQuotes && (ch == '\n' || ch == '\r') -> break
                !inQuotes && ch == ',' -> commaCount++
                !inQuotes && ch == ';' -> semiCount++
            }
        }
        return if (semiCount > commaCount) ';' else ','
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
                ch == '"' -> {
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
                    c == null -> ""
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
