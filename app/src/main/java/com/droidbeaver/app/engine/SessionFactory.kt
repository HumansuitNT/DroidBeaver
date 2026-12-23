package com.droidbeaver.app.engine

import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType

object SessionFactory {
    fun create(config: ConnectionConfig, knownHostStore: KnownHostStore? = null): DatabaseSession = when (config.type) {
        DatabaseType.SQLITE -> SqliteDatabaseSession(config)
        DatabaseType.REDIS -> RedisDatabaseSession(config, knownHostStore)
        DatabaseType.POSTGRESQL, DatabaseType.MYSQL, DatabaseType.MARIADB, DatabaseType.MSSQL ->
            JdbcDatabaseSession(config, knownHostStore)
    }
}
