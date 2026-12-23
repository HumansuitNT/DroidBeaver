package com.droidbeaver.app.data

import com.droidbeaver.app.model.DatabaseType
import java.net.URI
import java.net.URLDecoder

data class ParsedConnectionUri(
    val type: DatabaseType,
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    val password: String,
    val useSsl: Boolean
)

object ConnectionUriParser {

    fun parse(rawUri: String): Result<ParsedConnectionUri> = runCatching {
        val trimmed = rawUri.trim().removePrefix("jdbc:")
        val schemeEnd = trimmed.indexOf("://")
        require(schemeEnd > 0) { "URI должен содержать схему, например mysql://user:pass@host:3306/db" }

        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        val type = when (scheme) {
            "postgres", "postgresql" -> DatabaseType.POSTGRESQL
            "mysql" -> DatabaseType.MYSQL
            "mariadb" -> DatabaseType.MARIADB
            "mssql", "sqlserver" -> DatabaseType.MSSQL
            "redis", "rediss" -> DatabaseType.REDIS
            else -> error("Неподдерживаемая схема URI: $scheme")
        }

        // Encode raw spaces and non-ASCII chars so java.net.URI handles Cyrillic & spaces gracefully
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

        val query = uri.rawQuery.orEmpty().lowercase()
        val useSsl = scheme == "rediss" ||
            query.contains("ssl=true") ||
            query.contains("usessl=true") ||
            query.contains("sslmode=require") ||
            query.contains("sslmode=verify")

        ParsedConnectionUri(
            type = type,
            host = host,
            port = port,
            database = database,
            username = username,
            password = password,
            useSsl = useSsl
        )
    }

    private fun sanitizeForUri(input: String): String {
        val sb = StringBuilder(input.length + 16)
        for (ch in input) {
            when {
                ch == ' ' -> sb.append("%20")
                ch.code > 0x7F -> {
                    ch.toString().toByteArray(Charsets.UTF_8).forEach { b ->
                        sb.append(String.format("%%%02X", b.toInt() and 0xFF))
                    }
                }
                else -> sb.append(ch)
            }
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
