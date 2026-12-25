package com.droidbeaver.app

import com.droidbeaver.app.data.BackupManager
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.PinSecurityHelper
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.EnvironmentTag
import com.droidbeaver.app.model.SavedScript
import com.droidbeaver.app.model.SslMode
import com.droidbeaver.app.ui.SqlHighlighter
import com.droidbeaver.app.ui.buildAlterAddColumnSql
import com.droidbeaver.app.ui.formatSafeSqlDefault
import com.droidbeaver.app.ui.screens.DraftColumn
import com.droidbeaver.app.ui.screens.buildCreateTableSql
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SecurityHardeningTest {

    // ---- PinSecurityHelper (PBKDF2 + secret redaction) ----

    @Test
    fun pinSecurityHelperHashesWithUniqueSaltAndVerifiesConstantTime() {
        val pin = "482913".toCharArray()
        val hash1 = PinSecurityHelper.hashPin(pin)
        val hash2 = PinSecurityHelper.hashPin(pin)

        assertTrue(PinSecurityHelper.isPinHash(hash1))
        assertTrue(PinSecurityHelper.isPinHash(hash2))
        assertTrue(hash1.startsWith("PBKDF2_V1:"))
        assertEquals(3, hash1.split(':').size)
        assertNotEquals("Each hash must use a fresh random salt", hash1, hash2)

        assertTrue(PinSecurityHelper.verifyPinHash("482913".toCharArray(), hash1))
        assertTrue(PinSecurityHelper.verifyPinHash("482913".toCharArray(), hash2))
        assertFalse(PinSecurityHelper.verifyPinHash("482914".toCharArray(), hash1))
        assertFalse(PinSecurityHelper.verifyPinHash("48291".toCharArray(), hash1))
        assertFalse(PinSecurityHelper.verifyPinHash("".toCharArray(), hash1))
        assertFalse(PinSecurityHelper.verifyPinHash("482913".toCharArray(), "NOT_A_HASH"))
        assertFalse(PinSecurityHelper.verifyPinHash("482913".toCharArray(), "PBKDF2_V1:bad:data"))
    }

    @Test
    fun pinSecurityHelperRedactsCredentialsTokensAndInternalPaths() {
        val raw = "Failed connecting to postgres://admin:Sup3rS3cr3t!@db.prod.local:5432/app " +
            "with password=my_pw token:abc123xyz at /data/user/0/com.droidbeaver.app/files/databases/prod.db"
        val redacted = PinSecurityHelper.redactSecrets(raw)

        assertFalse("Must redact URI password", redacted.contains("Sup3rS3cr3t!"))
        assertFalse("Must redact URI username", redacted.contains("admin:Sup3r"))
        assertTrue("Must preserve redacted URI form", redacted.contains("postgres://***:***@db.prod.local:5432/app"))
        assertFalse("Must redact password= value", redacted.contains("my_pw"))
        assertTrue(redacted.contains("password=***"))
        assertFalse("Must redact token: value", redacted.contains("abc123xyz"))
        assertTrue(redacted.contains("token:***"))
        assertFalse("Must redact internal app path", redacted.contains("/data/user/0/com.droidbeaver.app/files/"))
        assertTrue(redacted.contains("<app-files>"))
    }

    // ---- DataImporter.isValidHost ----

    @Test
    fun isValidHostAcceptsLegitimateHostsAndRejectsJdbcParamInjection() {
        val valid = listOf(
            "localhost",
            "db.example.com",
            "pg-prod_1.internal",
            "127.0.0.1",
            "10.0.2.2",
            "192.168.1.254",
            "::1",
            "[::1]",
            "2001:db8::1"
        )
        valid.forEach { host ->
            assertTrue("Expected valid host: $host", DataImporter.isValidHost(host))
        }

        val malicious = listOf(
            "",
            "   ",
            "db.local?sslmode=disable",
            "db.local?allowLoadLocalInfile=true",
            "host;drop",
            "user@host",
            "host/db",
            "host:5432",
            "host\nnewline",
            "999.1.1.1",
            "-bad.example.com",
            ".leadingdot.com"
        )
        malicious.forEach { host ->
            assertFalse("Expected invalid host: $host", DataImporter.isValidHost(host))
        }
    }

    // ---- DataImporter.isValidSqlColumnType ----

    @Test
    fun isValidSqlColumnTypeAcceptsStandardTypesAndRejectsDdlInjection() {
        val valid = listOf(
            "INTEGER",
            "INT",
            "VARCHAR(255)",
            "NUMERIC(10, 2)",
            "DECIMAL(18,4)",
            "INT UNSIGNED",
            "BIGINT UNSIGNED",
            "TIMESTAMP WITH TIME ZONE",
            "TIMESTAMP WITHOUT TIME ZONE",
            "DOUBLE PRECISION",
            "NVARCHAR(MAX)",
            "TEXT[]",
            "UUID"
        )
        valid.forEach { type ->
            assertTrue("Expected valid SQL type: $type", DataImporter.isValidSqlColumnType(type))
        }

        val malicious = listOf(
            "",
            "INT; DROP TABLE users;--",
            "VARCHAR(255) DEFAULT 'x'",
            "INT /* comment */",
            "INT -- comment",
            "TEXT PRIMARY KEY",
            "INT' OR '1'='1",
            "INT\nDROP TABLE users"
        )
        malicious.forEach { type ->
            assertFalse("Expected invalid SQL type: $type", DataImporter.isValidSqlColumnType(type))
        }
    }

    // ---- DataImporter.isWriteSql & isWriteRedisCommand ----

    @Test
    fun isWriteSqlDetectsExpandedDdlAdminAndDialectBypassVectors() {
        assertTrue(DataImporter.isWriteSql("RENAME TABLE users TO users_old;", DatabaseType.MYSQL))
        assertTrue(DataImporter.isWriteSql("FLUSH PRIVILEGES;", DatabaseType.MYSQL))
        assertTrue(DataImporter.isWriteSql("KILL 5;", DatabaseType.MYSQL))
        assertTrue(DataImporter.isWriteSql("DBCC CHECKDB ('prod');", DatabaseType.MSSQL))
        assertTrue(DataImporter.isWriteSql("REFRESH MATERIALIZED VIEW mv_orders;", DatabaseType.POSTGRESQL))
        assertTrue(
            DataImporter.isWriteSql(
                "SELECT 'a\\'; DELETE FROM users; --'",
                DatabaseType.POSTGRESQL
            )
        )
        assertFalse(DataImporter.isWriteSql("SELECT id, name FROM users WHERE active = 1;", DatabaseType.POSTGRESQL))
    }

    @Test
    fun isWriteRedisCommandCatchesMutatingAndTransactionalCommands() {
        val mutating = listOf(
            "GETDEL session:1",
            "BLPOP queue 0",
            "ZUNIONSTORE out 2 z1 z2",
            "MULTI",
            "EXEC",
            "DEBUG SEGFAULT",
            "FLUSHALL",
            "FLUSHDB",
            "SHUTDOWN NOSAVE",
            "CONFIG SET dir /tmp"
        )
        mutating.forEach { cmd ->
            assertTrue("Expected write Redis command: $cmd", DataImporter.isWriteRedisCommand(cmd))
        }

        val readOnly = listOf("GET user:1", "LRANGE list 0 10", "INFO server", "HGETALL profile:1")
        readOnly.forEach { cmd ->
            assertFalse("Expected read-only Redis command: $cmd", DataImporter.isWriteRedisCommand(cmd))
        }
    }

    // ---- SqlHighlighter.isDestructiveSql ----

    @Test
    fun isDestructiveSqlCatchesExtendedDdlRedisAndIgnoresLiterals() {
        assertTrue(SqlHighlighter.isDestructiveSql("DROP SCHEMA public CASCADE;"))
        assertTrue(SqlHighlighter.isDestructiveSql("DROP INDEX idx_users_email;"))
        assertTrue(SqlHighlighter.isDestructiveSql("DROP TRIGGER trg_audit;"))
        assertTrue(SqlHighlighter.isDestructiveSql("DROP FUNCTION calc_tax;"))
        assertTrue(SqlHighlighter.isDestructiveSql("DROP PROCEDURE sp_cleanup;"))
        assertTrue(SqlHighlighter.isDestructiveSql("ALTER TABLE users DROP COLUMN password_hash;"))
        assertTrue(SqlHighlighter.isDestructiveSql("TRUNCATE users;"))
        assertTrue(SqlHighlighter.isDestructiveSql("FLUSHALL", DatabaseType.REDIS))
        assertTrue(SqlHighlighter.isDestructiveSql("FLUSHDB", DatabaseType.REDIS))
        assertTrue(SqlHighlighter.isDestructiveSql("SHUTDOWN", DatabaseType.REDIS))
        assertTrue(
            SqlHighlighter.isDestructiveSql(
                "SELECT 'a\\'; DELETE FROM users; --'",
                DatabaseType.POSTGRESQL
            )
        )

        assertFalse(SqlHighlighter.isDestructiveSql("SELECT 'DROP TABLE users' AS txt;"))
        assertFalse(SqlHighlighter.isDestructiveSql("SELECT 'ALTER TABLE users DROP COLUMN x';"))
        assertFalse(SqlHighlighter.isDestructiveSql("-- DROP SCHEMA public\nSELECT 1;"))
        assertFalse(SqlHighlighter.isDestructiveSql("ALTER TABLE users ADD COLUMN bio TEXT;"))
    }

    // ---- BackupManager ----

    @Test
    fun backupManagerEnforcesPasswordLengthRoundTripsAndRejectsWrongPassword() {
        val sampleConns = listOf(
            ConnectionConfig(
                id = "c1",
                name = "Prod PG",
                type = DatabaseType.POSTGRESQL,
                host = "pg.example.com",
                port = 5432,
                database = "shop",
                username = "app",
                password = "secret-db-password",
                useSsl = true,
                sslMode = SslMode.VERIFY_FULL,
                readOnly = true,
                envTag = EnvironmentTag.PROD
            ),
            ConnectionConfig(
                id = "c2",
                name = "Traversal SQLite",
                type = DatabaseType.SQLITE,
                filePath = "/etc/passwd"
            )
        )
        val sampleScripts = listOf(
            SavedScript(id = "s1", title = "Top Users", sql = "SELECT * FROM users LIMIT 10;")
        )

        try {
            BackupManager.encryptBackup(sampleConns, sampleScripts, "1234567")
            fail("Expected IllegalArgumentException for password shorter than 8 characters")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("8"))
        }

        val encrypted = BackupManager.encryptBackup(sampleConns, sampleScripts, "Str0ngPass!")
        assertTrue(encrypted.startsWith("DROIDBEAVER_BACKUP_V2:"))

        val decrypted = BackupManager.decryptBackup(encrypted, "Str0ngPass!").getOrThrow()
        val (restoredConns, restoredScripts) = decrypted
        assertEquals(2, restoredConns.size)
        assertEquals("Prod PG", restoredConns[0].name)
        assertEquals(SslMode.VERIFY_FULL, restoredConns[0].sslMode)
        assertEquals("secret-db-password", restoredConns[0].password)
        assertEquals("", restoredConns[1].filePath)
        assertEquals(1, restoredScripts.size)
        assertEquals("Top Users", restoredScripts[0].title)

        val wrongPwResult = BackupManager.decryptBackup(encrypted, "WrongPass123!")
        assertTrue(wrongPwResult.isFailure)
        val errMsg = wrongPwResult.exceptionOrNull()?.message.orEmpty()
        assertTrue(
            "Expected clear wrong-password error, got: $errMsg",
            errMsg.contains("пароль", ignoreCase = true) || errMsg.contains("password", ignoreCase = true)
        )
    }

    // ---- NavigatorTab.buildCreateTableSql & MainViewModel.buildAlterAddColumnSql ----

    @Test
    fun buildCreateTableSqlRejectsInjectedColumnType() {
        val injectedCols = listOf(
            DraftColumn("id", "INTEGER", isPk = true, notNull = true),
            DraftColumn("evil", "INT; DROP TABLE users;--", isPk = false, notNull = false)
        )
        try {
            buildCreateTableSql(DatabaseType.POSTGRESQL, "public", "items", injectedCols)
            fail("Expected IllegalArgumentException for injected column type")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("evil"))
        }
    }

    @Test
    fun buildAlterAddColumnSqlValidatesTypeAndSafelyQuotesDefaults() {
        assertNull(formatSafeSqlDefault("   ", DatabaseType.POSTGRESQL))
        assertEquals("NULL", formatSafeSqlDefault("null", DatabaseType.POSTGRESQL))
        assertEquals("CURRENT_TIMESTAMP", formatSafeSqlDefault("current_timestamp", DatabaseType.POSTGRESQL))
        assertEquals("42", formatSafeSqlDefault("42", DatabaseType.POSTGRESQL))
        assertEquals("'active'", formatSafeSqlDefault("active", DatabaseType.POSTGRESQL))
        assertEquals("'O''Brien'", formatSafeSqlDefault("O'Brien", DatabaseType.POSTGRESQL))

        val validSql = buildAlterAddColumnSql(
            dbType = DatabaseType.POSTGRESQL,
            schema = "public",
            tableName = "users",
            columnName = "status",
            dataType = "VARCHAR(32)",
            notNull = true,
            defaultValue = "active"
        )
        assertEquals(
            """ALTER TABLE "public"."users" ADD COLUMN "status" VARCHAR(32) NOT NULL DEFAULT 'active';""",
            validSql
        )

        try {
            buildAlterAddColumnSql(
                dbType = DatabaseType.POSTGRESQL,
                schema = "public",
                tableName = "users",
                columnName = "x",
                dataType = "INT; DROP TABLE users;--",
                notNull = false,
                defaultValue = ""
            )
            fail("Expected IllegalArgumentException for injected ALTER TABLE dataType")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            buildAlterAddColumnSql(
                dbType = DatabaseType.POSTGRESQL,
                schema = "public",
                tableName = "users",
                columnName = "x",
                dataType = "INT",
                notNull = false,
                defaultValue = "0; DROP TABLE users;--"
            )
            fail("Expected IllegalArgumentException for injected ALTER TABLE defaultValue")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun serverDefaultExprAndCommentSanitizationBlockInjectionVectors() {
        assertTrue(DataImporter.isSafeServerDefaultExpr("CURRENT_TIMESTAMP", DatabaseType.POSTGRESQL))
        assertTrue(DataImporter.isSafeServerDefaultExpr("nextval('users_id_seq'::regclass)", DatabaseType.POSTGRESQL))
        assertTrue(DataImporter.isSafeServerDefaultExpr("'active;pending'", DatabaseType.POSTGRESQL))
        assertTrue(DataImporter.isSafeServerDefaultExpr("0", DatabaseType.MYSQL))

        assertFalse(DataImporter.isSafeServerDefaultExpr("0; DROP TABLE users;", DatabaseType.POSTGRESQL))
        assertFalse(DataImporter.isSafeServerDefaultExpr("'ok'); DROP TABLE users; --", DatabaseType.POSTGRESQL))
        assertFalse(DataImporter.isSafeServerDefaultExpr("0\nDROP TABLE users;", DatabaseType.MYSQL))
        assertFalse(DataImporter.isSafeServerDefaultExpr("0 /* comment */", DatabaseType.POSTGRESQL))
        assertFalse(DataImporter.isSafeServerDefaultExpr("0 -- comment", DatabaseType.MSSQL))
        assertFalse(DataImporter.isSafeServerDefaultExpr("", DatabaseType.POSTGRESQL))

        val sanitized = DataImporter.sanitizeSqlComment("INT\nDROP TABLE users;\r\u0000")
        assertFalse(sanitized.contains('\n'))
        assertFalse(sanitized.contains('\r'))
        assertFalse(sanitized.contains('\u0000'))
    }
}
