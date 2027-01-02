package com.droidbeaver.app.data

import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.SslMode
import java.io.ByteArrayOutputStream
import java.util.Locale

data class ParsedConnectionUri(
    val type: DatabaseType,
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    val password: String,
    val useSsl: Boolean,
    val sslMode: SslMode = if (useSsl) SslMode.VERIFY_FULL else SslMode.DISABLE
)

object ConnectionUriParser {

    fun parse(rawUri: String): Result<ParsedConnectionUri> = runCatching {
        val trimmed = rawUri.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("jdbc:sqlserver://") || lower.startsWith("jdbc:jtds:sqlserver://")) {
            return@runCatching parseJdbcSqlServerUri(trimmed)
        }

        val withoutJdbc = if (lower.startsWith("jdbc:")) trimmed.substring(5) else trimmed
        val schemeEnd = withoutJdbc.indexOf("://")
        require(schemeEnd > 0) { "URI должен содержать схему, например mysql://user:pass@host:3306/db" }

        val scheme = withoutJdbc.substring(0, schemeEnd).lowercase(Locale.ROOT)
        val type = when (scheme) {
            "postgres", "postgresql" -> DatabaseType.POSTGRESQL
            "mysql" -> DatabaseType.MYSQL
            "mariadb" -> DatabaseType.MARIADB
            "mssql", "sqlserver" -> DatabaseType.MSSQL
            "redis", "rediss" -> DatabaseType.REDIS
            else -> error("Неподдерживаемая схема URI: $scheme")
        }

        val rest = withoutJdbc.substring(schemeEnd + 3)
        val authEnd = findAuthorityEnd(rest)
        val authority = rest.substring(0, authEnd)
        val afterAuth = rest.substring(authEnd)

        val queryIdx = afterAuth.indexOf('?')
        val rawPath = if (queryIdx >= 0) afterAuth.substring(0, queryIdx) else afterAuth
        val rawQuery = if (queryIdx >= 0) afterAuth.substring(queryIdx + 1) else ""

        val (username, password, hostPort) = splitAuthority(authority)
        val (host, parsedPort) = parseHostAndPort(hostPort, type.defaultPort)
        val database = percentDecodeSafe(rawPath.trimStart('/').substringBefore('/'))

        val queryParams = parseQueryParams(rawQuery)
        val sslMode = resolveSslMode(queryParams, scheme)
        val useSsl = sslMode != SslMode.DISABLE

        ParsedConnectionUri(
            type = type,
            host = host,
            port = parsedPort,
            database = database,
            username = username,
            password = password,
            useSsl = useSsl,
            sslMode = sslMode
        )
    }

    private fun parseJdbcSqlServerUri(trimmed: String): ParsedConnectionUri {
        val schemeEnd = trimmed.indexOf("://")
        val remainder = trimmed.substring(schemeEnd + 3)
        val segments = splitSemicolonBraceAware(remainder)
        val firstSegment = segments.firstOrNull().orEmpty()

        val slashIdx = firstSegment.indexOf('/')
        val authority = if (slashIdx >= 0) firstSegment.substring(0, slashIdx) else firstSegment
        val pathDb = if (slashIdx >= 0) percentDecodeSafe(firstSegment.substring(slashIdx + 1).substringBefore('/')) else ""

        val (authUser, authPass, hostPort) = splitAuthority(authority)
        val (host, port) = parseHostAndPort(hostPort, DatabaseType.MSSQL.defaultPort)

        val props = linkedMapOf<String, String>()
        for (idx in 1 until segments.size) {
            val pair = segments[idx]
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            if (eqIdx > 0) {
                val key = pair.substring(0, eqIdx).trim().lowercase(Locale.ROOT)
                var value = pair.substring(eqIdx + 1)
                if (value.length >= 2 && value.startsWith('{') && value.endsWith('}')) {
                    value = value.substring(1, value.length - 1).replace("}}", "}")
                }
                props[key] = value
            }
        }

        val database = props["databasename"]?.takeIf { it.isNotBlank() }
            ?: props["database"]?.takeIf { it.isNotBlank() }
            ?: pathDb
        val username = props["user"]?.takeIf { it.isNotEmpty() }
            ?: props["username"]?.takeIf { it.isNotEmpty() }
            ?: authUser
        val password = props["password"] ?: authPass

        val sslMode = resolveSslMode(props, "mssql")
        return ParsedConnectionUri(
            type = DatabaseType.MSSQL,
            host = host,
            port = port,
            database = database,
            username = username,
            password = password,
            useSsl = sslMode != SslMode.DISABLE,
            sslMode = sslMode
        )
    }

    private fun splitSemicolonBraceAware(input: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inBraces = false
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                ch == '{' && !inBraces -> {
                    inBraces = true
                    cur.append(ch)
                }
                ch == '}' && inBraces -> {
                    if (i + 1 < input.length && input[i + 1] == '}') {
                        cur.append("}}")
                        i++
                    } else {
                        inBraces = false
                        cur.append(ch)
                    }
                }
                ch == ';' && !inBraces -> {
                    out.add(cur.toString())
                    cur.clear()
                }
                else -> cur.append(ch)
            }
            i++
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    private fun findAuthorityEnd(rest: String): Int {
        val slashIdx = rest.indexOf('/')
        val queryIdx = rest.indexOf('?')
        return when {
            slashIdx >= 0 && queryIdx >= 0 -> minOf(slashIdx, queryIdx)
            slashIdx >= 0 -> slashIdx
            queryIdx >= 0 -> queryIdx
            else -> rest.length
        }
    }

    private fun splitAuthority(authority: String): Triple<String, String, String> {
        // Split on the LAST '@' so raw passwords containing '@' parse cleanly
        val atIdx = authority.lastIndexOf('@')
        if (atIdx < 0) return Triple("", "", authority)
        val userInfo = authority.substring(0, atIdx)
        val hostPort = authority.substring(atIdx + 1)
        val colonIdx = userInfo.indexOf(':')
        val username: String
        val password: String
        if (colonIdx >= 0) {
            username = percentDecodeSafe(userInfo.substring(0, colonIdx))
            password = percentDecodeSafe(userInfo.substring(colonIdx + 1))
        } else {
            username = percentDecodeSafe(userInfo)
            password = ""
        }
        return Triple(username, password, hostPort)
    }

    private fun parseHostAndPort(rawHostPort: String, defaultPort: Int): Pair<String, Int> {
        val hostPort = rawHostPort.trim()
        require(hostPort.isNotEmpty()) { "Не найден хост в URI" }
        val host: String
        val port: Int
        if (hostPort.startsWith("[")) {
            val closeBracket = hostPort.indexOf(']')
            require(closeBracket > 1) { "Некорректный IPv6-адрес в URI: $hostPort" }
            host = hostPort.substring(1, closeBracket).trim()
            val tail = hostPort.substring(closeBracket + 1)
            port = if (tail.isEmpty()) {
                defaultPort
            } else {
                require(tail.startsWith(":")) { "Некорректный порт в URI: $hostPort" }
                val portStr = tail.substring(1)
                if (portStr.isEmpty()) {
                    defaultPort
                } else {
                    val p = portStr.toIntOrNull()
                    require(p != null && p in 1..65535) { "Некорректный порт в URI: $portStr" }
                    p
                }
            }
        } else {
            val colonCount = hostPort.count { it == ':' }
            when {
                colonCount == 0 -> {
                    host = percentDecodeSafe(hostPort).trim()
                    port = defaultPort
                }
                colonCount == 1 -> {
                    val colonIdx = hostPort.indexOf(':')
                    host = percentDecodeSafe(hostPort.substring(0, colonIdx)).trim()
                    val portStr = hostPort.substring(colonIdx + 1)
                    port = if (portStr.isEmpty()) {
                        defaultPort
                    } else {
                        val p = portStr.toIntOrNull()
                        require(p != null && p in 1..65535) { "Некорректный порт в URI: $portStr" }
                        p
                    }
                }
                else -> {
                    // Unbracketed IPv6 literal
                    host = hostPort
                    port = defaultPort
                }
            }
        }
        require(host.isNotBlank()) { "Не найден хост в URI" }
        require(DataImporter.isValidHost(host)) { "Некорректный хост в URI: $host" }
        return host to port
    }

    private fun resolveSslMode(queryParams: Map<String, String>, scheme: String): SslMode {
        val rawSslMode = queryParams["sslmode"] ?: queryParams["ssl-mode"] ?: queryParams["ssl_mode"]
        when (rawSslMode?.lowercase(Locale.ROOT)) {
            "verify-full", "verify_full", "verify-identity", "verify_identity" -> return SslMode.VERIFY_FULL
            "verify-ca", "verify_ca" -> return SslMode.VERIFY_CA
            "require", "required", "trust" -> return SslMode.REQUIRE
            "prefer", "preferred", "allow" -> return SslMode.PREFER
            "disable", "disabled", "false", "off", "0" -> return SslMode.DISABLE
        }

        val jtdsSsl = queryParams["ssl"]?.lowercase(Locale.ROOT)
        when (jtdsSsl) {
            "authenticate" -> return SslMode.VERIFY_FULL
            "require" -> return SslMode.REQUIRE
            "request" -> return SslMode.PREFER
            "off", "false", "0" -> if (queryParams["usessl"] == null && queryParams["encrypt"] == null && scheme != "rediss") {
                return SslMode.DISABLE
            }
        }

        val encryptVal = queryParams["encrypt"]?.lowercase(Locale.ROOT)
        val trustCert = queryParams["trustservercertificate"]?.lowercase(Locale.ROOT) in setOf("true", "1")
        if (encryptVal in setOf("true", "1", "strict")) {
            return if (trustCert && encryptVal != "strict") SslMode.REQUIRE else SslMode.VERIFY_FULL
        }

        val sslFlag = jtdsSsl in setOf("true", "1") ||
            queryParams["usessl"]?.lowercase(Locale.ROOT) in setOf("true", "1") ||
            scheme == "rediss"
        return if (sslFlag) SslMode.VERIFY_FULL else SslMode.DISABLE
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val out = linkedMapOf<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val eqIdx = pair.indexOf('=')
            if (eqIdx > 0) {
                val k = percentDecodeSafe(pair.substring(0, eqIdx)).trim().lowercase(Locale.ROOT)
                val v = percentDecodeSafe(pair.substring(eqIdx + 1)).trim()
                out[k] = v
            }
        }
        return out
    }

    /**
     * Percent-decodes valid UTF-8 `%XX` sequences while preserving literal `+`, invalid `%`,
     * raw `#`, Cyrillic, spaces, and emoji surrogate pairs.
     */
    private fun percentDecodeSafe(input: String): String {
        if (!input.contains('%')) return input
        val out = StringBuilder(input.length)
        val byteBuf = ByteArrayOutputStream()
        var i = 0

        fun flushBytes() {
            if (byteBuf.size() > 0) {
                out.append(byteBuf.toByteArray().toString(Charsets.UTF_8))
                byteBuf.reset()
            }
        }

        while (i < input.length) {
            val ch = input[i]
            if (ch == '%' && i + 2 < input.length) {
                val hi = hexValue(input[i + 1])
                val lo = hexValue(input[i + 2])
                if (hi >= 0 && lo >= 0) {
                    byteBuf.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            flushBytes()
            out.append(ch)
            i++
        }
        flushBytes()
        return out.toString()
    }

    private fun hexValue(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }
}
