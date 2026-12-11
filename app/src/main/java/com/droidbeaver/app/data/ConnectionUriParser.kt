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
        require(trimmed.contains("://")) { "URI должен содержать схему, например mysql://user:pass@host:3306/db" }

        val uri = URI(trimmed)
        val scheme = uri.scheme?.lowercase().orEmpty()
        val type = when (scheme) {
            "postgres", "postgresql" -> DatabaseType.POSTGRESQL
            "mysql" -> DatabaseType.MYSQL
            "mariadb" -> DatabaseType.MARIADB
            "mssql", "sqlserver" -> DatabaseType.MSSQL
            "redis", "rediss" -> DatabaseType.REDIS
            else -> error("Неподдерживаемая схема URI: $scheme")
        }

        val host = uri.host?.takeIf { it.isNotBlank() } ?: error("Не найден хост в URI")
        val port = if (uri.port > 0) uri.port else type.defaultPort
        val database = uri.path?.trimStart('/')?.substringBefore('/') ?: ""

        var username = ""
        var password = ""
        val userInfo = uri.rawUserInfo
        if (!userInfo.isNullOrEmpty()) {
            val colonIdx = userInfo.indexOf(':')
            if (colonIdx >= 0) {
                username = decode(userInfo.substring(0, colonIdx))
                password = decode(userInfo.substring(colonIdx + 1))
            } else {
                username = decode(userInfo)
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

    private fun decode(s: String): String = runCatching {
        URLDecoder.decode(s, "UTF-8")
    }.getOrDefault(s)
}
