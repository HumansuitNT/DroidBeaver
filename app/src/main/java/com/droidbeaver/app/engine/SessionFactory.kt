package com.droidbeaver.app.engine

import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType

object SessionFactory {
    fun create(config: ConnectionConfig): DatabaseSession = when (config.type) {
        DatabaseType.SQLITE -> SqliteDatabaseSession(config)
        DatabaseType.POSTGRESQL, DatabaseType.MYSQL, DatabaseType.MARIADB -> JdbcDatabaseSession(config)
    }
}
