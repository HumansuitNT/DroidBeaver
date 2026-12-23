package com.droidbeaver.app.data

import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.SslMode
import java.net.URI
import java.net.URLDecoder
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
        val trimmed = rawUri.trim().removePrefix("jdbc:")
        val schemeEnd = trimmed.indexOf("://")
        require(schemeEnd > 0) { "URI должен содержать схему, например mysql://user:pass@host:3306/db" }

        val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.ROOT)
        val type = when (scheme) {
            "postgres", "postgresql" -> DatabaseType.POSTGRESQL
            "mysql" -> DatabaseType.MYSQL
            "mariadb" -> DatabaseType.MARIADB
            "mssql", "sqlserver" -> DatabaseType.MSSQL
            "redis", "rediss" -> DatabaseType.REDIS
            else -> error("Неподдерживаемая схема URI: $scheme")
        }

        // Encode raw spaces and non-ASCII Unicode code points so java.net.URI handles Cyrillic, spaces, and emoji
        val sanitized = sanitizeForUri(trimmed)
        val uri = URI(sanitized)

        val host = uri.host?.takeIf { it.isNotBlank() } ?: error("Не найден хост в URI")
        val port = if (uri.port > 0) uri.port else type.defaultPort
        val database = percentDecode(uri.rawPath?.trimStart('/')?.substringBefore('/') ?: "")

        var username = ""
        var password = ""
        val userInfo = uri.rawUserInfo
        if (!userInfo.isNullOrEmpty()) {
            val colonIdx = userInfo.indexOf(':')
            if (colonIdx >= 0) {
                username = percentDecode(userInfo.substring(0, colonIdx))
                password = percentDecode(userInfo.substring(colonIdx + 1))
            } else {
                username = percentDecode(userInfo)
            }
        }

        val queryParams = parseQueryParams(uri.rawQuery.orEmpty())
        val rawSslMode = queryParams["sslmode"] ?: queryParams["ssl-mode"] ?: queryParams["ssl_mode"]
        val sslMode = when (rawSslMode?.lowercase(Locale.ROOT)) {
            "verify-full", "verify_full", "verify-identity", "verify_identity" -> SslMode.VERIFY_FULL
            "verify-ca", "verify_ca" -> SslMode.VERIFY_CA
            "require", "required", "trust" -> SslMode.REQUIRE
            "prefer", "preferred" -> SslMode.PREFER
            "disable", "disabled", "false", "off" -> SslMode.DISABLE
            else -> {
                val sslFlag = queryParams["ssl"]?.equals("true", ignoreCase = true) == true ||
                    queryParams["usessl"]?.equals("true", ignoreCase = true) == true ||
                    scheme == "rediss"
                if (sslFlag) SslMode.VERIFY_FULL else SslMode.DISABLE
            }
        }
        val useSsl = sslMode != SslMode.DISABLE

        ParsedConnectionUri(
            type = type,
            host = host,
            port = port,
            database = database,
            username = username,
            password = password,
            useSsl = useSsl,
            sslMode = sslMode
        )
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val out = linkedMapOf<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val eqIdx = pair.indexOf('=')
            if (eqIdx > 0) {
                val k = percentDecode(pair.substring(0, eqIdx)).trim().lowercase(Locale.ROOT)
                val v = percentDecode(pair.substring(eqIdx + 1)).trim()
                out[k] = v
            }
        }
        return out
    }

    private fun sanitizeForUri(input: String): String {
        val sb = StringBuilder(input.length + 16)
        var i = 0
        while (i < input.length) {
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            when {
                cp == ' '.code -> sb.append("%20")
                cp > 0x7F -> {
                    val bytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
                    bytes.forEach { b ->
                        sb.append(String.format(Locale.ROOT, "%%%02X", b.toInt() and 0xFF))
                    }
                }
                else -> sb.appendCodePoint(cp)
            }
            i += charCount
        }
        return sb.toString()
    }

    /**
     * Percent-decodes UTF-8 sequences without converting '+' into spaces (safe for passwords).
     */
    private fun percentDecode(s: String): String = runCatching {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(s)
}
