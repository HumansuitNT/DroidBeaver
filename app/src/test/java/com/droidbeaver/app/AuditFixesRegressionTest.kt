package com.droidbeaver.app

import com.droidbeaver.app.data.ConnectionUriParser
import com.droidbeaver.app.data.DataExporter
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.ExportFormat
import com.droidbeaver.app.data.NetworkDiagnostics
import com.droidbeaver.app.data.NetworkSnapshot
import com.droidbeaver.app.data.PinSecurityHelper
import com.droidbeaver.app.data.SqlLexer
import com.droidbeaver.app.data.SqlResultFormatter
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SslMode
import com.droidbeaver.app.ui.SqlHighlighter
import com.droidbeaver.app.ui.buildAlterAddColumnSql
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.Charset
import java.sql.SQLTimeoutException

class AuditFixesRegressionTest {

    // ---- SqlLexer & DataImporter ----

    @Test
    fun mysqlConditionalCommentsAreDetectedAsWriteAndDestructive() {
        val condDelete = "/*!50000 DELETE FROM users */;"
        val mariaDelete = "/*M!100500 DROP TABLE audit_log */;"
        val condCreateView = "/*!50001 CREATE VIEW v_users AS SELECT 1 */;"

        assertTrue(DataImporter.isWriteSql(condDelete, DatabaseType.MYSQL))
        assertTrue(DataImporter.isWriteSql(mariaDelete, DatabaseType.MARIADB))
        assertTrue(DataImporter.isWriteSql(condCreateView, DatabaseType.MYSQL))
        assertTrue(SqlHighlighter.isDestructiveSql(condDelete, DatabaseType.MYSQL))
        assertTrue(SqlHighlighter.isDestructiveSql(mariaDelete, DatabaseType.MARIADB))

        val stmts = DataImporter.splitSqlStatements("$condCreateView SELECT 1;", DatabaseType.MYSQL)
        assertEquals(2, stmts.size)
        assertTrue(stmts[0].contains("CREATE VIEW"))
    }

    @Test
    fun postgresNestedBlockCommentsAndDollarQuotes() {
        val nested = "/* outer /* inner ; */ still comment ; */ SELECT 1; SELECT 2;"
        val stmts = DataImporter.splitSqlStatements(nested, DatabaseType.POSTGRESQL)
        assertEquals(2, stmts.size)
        assertTrue(stmts[0].endsWith("SELECT 1"))
        assertEquals("SELECT 2", stmts[1])

        // Identifier immediately before '$' must not open a dollar-quoted literal
        val tricky = "SELECT foo\$bar; SELECT 2;"
        assertEquals(2, DataImporter.splitSqlStatements(tricky, DatabaseType.POSTGRESQL).size)
    }

    @Test
    fun largeLiteralHighlightingAndUnclosedDollarQuoteFinishQuicklyWithoutStackOverflow() {
        val hugeLiteral = "SELECT '${"a;b ".repeat(5_000)}' FROM t;"
        val highlighted = SqlHighlighter.highlight(hugeLiteral, dialect = DatabaseType.POSTGRESQL)
        assertEquals(hugeLiteral.length, highlighted.length)

        val unclosedDollar = "SELECT \$\$ ${"x".repeat(5_000)}"
        val startMs = System.currentTimeMillis()
        val tokens = SqlLexer.tokenize(unclosedDollar, DatabaseType.POSTGRESQL)
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue("Expected non-empty tokens", tokens.isNotEmpty())
        assertTrue("Expected linear scan (<2000ms), took ${elapsedMs}ms", elapsedMs < 2000L)
    }

    @Test
    fun isWriteSqlAndIsDestructiveSqlAvoidFunctionAndColumnFalsePositives() {
        val readSql = "SELECT replace(name, 'a', 'b'), comment, lock, truncate(3.1415, 1) FROM users;"
        assertFalse(DataImporter.isWriteSql(readSql, DatabaseType.POSTGRESQL))
        assertFalse(SqlHighlighter.isDestructiveSql(readSql, DatabaseType.POSTGRESQL))

        assertTrue(SqlHighlighter.isDestructiveSql("DELETE IGNORE FROM users WHERE id = 1;", DatabaseType.MYSQL))
        assertTrue(SqlHighlighter.isDestructiveSql("DROP MATERIALIZED VIEW mv_sales;", DatabaseType.POSTGRESQL))
        assertTrue(SqlHighlighter.isDestructiveSql("DROP TEMPORARY TABLE tmp_ids;", DatabaseType.MYSQL))
        assertTrue(SqlHighlighter.isDestructiveSql("DELETE users WHERE id = 1;", DatabaseType.MSSQL))
        assertTrue(DataImporter.isWriteSql("SELECT * INTO backup_users FROM users;", DatabaseType.MSSQL))
        assertTrue(DataImporter.isWriteSql("SELECT * FROM users FOR UPDATE;", DatabaseType.POSTGRESQL))
    }

    @Test
    fun formatSqlBeautifyPreservesMultilineLiteralsAndDollarBlocksVerbatim() {
        val body = "\$\$BEGIN\n  SELECT 1;\n    SELECT 2;\nEND\$\$"
        val literal = "'line1\n  line2\n    line3'"
        val sql = "CREATE FUNCTION f() RETURNS void AS $body; SELECT $literal FROM t WHERE id = 1"
        val formatted = DataImporter.formatSqlBeautify(sql, DatabaseType.POSTGRESQL)
        assertTrue("Multiline dollar block altered:\n$formatted", formatted.contains(body))
        assertTrue("Multiline string literal altered:\n$formatted", formatted.contains(literal))
    }

    @Test
    fun parseCsvHandlesUnclosedQuoteTabsAndShortRowPadding() {
        try {
            DataImporter.parseCsv("a,b\n\"unclosed,1")
            fail("Expected IllegalArgumentException for unclosed CSV quote")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        val tsv = "\n\nid\tname\n1\tAlice\n2\n"
        val (headers, rows) = DataImporter.parseCsv(tsv, validateCsvWidths = false)
        assertEquals(listOf("id", "name"), headers)
        assertEquals(2, rows.size)
        assertEquals(listOf("1", "Alice"), rows[0])
        assertEquals(listOf("2", null), rows[1])
    }

    @Test
    fun decodeTextBytesChecksUtf32BomBeforeUtf16Bom() {
        val text = "Привет SQL 2027"
        val utf32LeBytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00) +
            text.toByteArray(Charset.forName("UTF-32LE"))
        val utf32BeBytes = byteArrayOf(0x00, 0x00, 0xFE.toByte(), 0xFF.toByte()) +
            text.toByteArray(Charset.forName("UTF-32BE"))

        assertEquals(text, DataImporter.decodeTextBytes(utf32LeBytes))
        assertEquals(text, DataImporter.decodeTextBytes(utf32BeBytes))
    }

    // ---- Redis Read-Only Allowlist ----

    @Test
    fun isWriteRedisCommandEnforcesAllowlistAndDefeatsEscapingBypasses() {
        val blocked = listOf(
            "\\FLUSHALL",
            "SE\\T key val",
            "\"FL\"USHALL",
            "SORT mylist STORE outlist",
            "CONFIG SET save \"\"",
            "SUBSCRIBE events",
            "MONITOR",
            "HELLO 3",
            "MODULE LOAD /tmp/evil.so",
            "UNKNOWNCMD foo"
        )
        blocked.forEach { cmd ->
            assertTrue("Expected blocked Redis command: $cmd", DataImporter.isWriteRedisCommand(cmd))
        }

        val allowed = listOf(
            "SORT mylist ALPHA",
            "CONFIG GET maxmemory",
            "MEMORY USAGE user:1",
            "SLOWLOG GET 5",
            "GET user:1",
            "# comment only"
        )
        allowed.forEach { cmd ->
            assertFalse("Expected allowed read-only Redis command: $cmd", DataImporter.isWriteRedisCommand(cmd))
        }
    }

    // ---- Secret Redaction ----

    @Test
    fun pinSecurityHelperRedactsExpandedSecretVectors() {
        val raw = "redis://:RedisPw@10.0.0.1:6379 " +
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secret " +
            "{\"password\":\"JsonPw123\",\"token\":\"Tok99\"} " +
            "sshPassword=SshSecret! " +
            "AUTH MyRedisAuth " +
            "-----BEGIN OPENSSH PRIVATE KEY-----\nabc123\n-----END OPENSSH PRIVATE KEY----- " +
            "/data/user/0/com.droidbeaver.app/cache/tmp.dbb " +
            "/data/user/0/com.droidbeaver.app/shared_prefs/droidbeaver_prefs.xml"

        val redacted = PinSecurityHelper.redactSecrets(raw)
        listOf("RedisPw", "eyJhbGciOiJIUzI1NiJ9", "JsonPw123", "Tok99", "SshSecret!", "MyRedisAuth", "abc123")
            .forEach { secret ->
                assertFalse("Secret leaked: $secret in $redacted", redacted.contains(secret))
            }
        assertFalse(redacted.contains("/data/user/0/com.droidbeaver.app/cache/"))
        assertFalse(redacted.contains("/data/user/0/com.droidbeaver.app/shared_prefs/"))
    }

    // ---- ConnectionUriParser ----

    @Test
    fun connectionUriParserHandlesUnderscoresRawAtHashPercentIpv6AndSqlServer() {
        val pg = ConnectionUriParser
            .parse("postgresql://app_user:p@ss#word%ZZ@my_db.internal:5432/shop?ssl=1")
            .getOrThrow()
        assertEquals("app_user", pg.username)
        assertEquals("p@ss#word%ZZ", pg.password)
        assertEquals("my_db.internal", pg.host)
        assertEquals(5432, pg.port)
        assertEquals("shop", pg.database)
        assertTrue(pg.useSsl)

        val ipv6 = ConnectionUriParser
            .parse("postgresql://u:p@[::1]:5433/db?sslmode=allow")
            .getOrThrow()
        assertEquals("::1", ipv6.host)
        assertEquals(5433, ipv6.port)
        assertEquals(SslMode.PREFER, ipv6.sslMode)

        val mssql = ConnectionUriParser
            .parse("jdbc:sqlserver://sql_host:1433;databaseName=ShopDB;user=sa;password=P@ss!;encrypt=true")
            .getOrThrow()
        assertEquals(DatabaseType.MSSQL, mssql.type)
        assertEquals("sql_host", mssql.host)
        assertEquals(1433, mssql.port)
        assertEquals("ShopDB", mssql.database)
        assertEquals("sa", mssql.username)
        assertEquals("P@ss!", mssql.password)
        assertTrue(mssql.useSsl)
    }

    // ---- DataExporter & SqlResultFormatter ----

    @Test
    fun dataExporterAndFormatterHandleMssqlUnicodeBlobCommentsSqlInCsvAndMarkdown() {
        val nonAsciiInsert = DataExporter.formatSingleRowAsInsert(
            tableName = "users",
            columns = listOf("id", "name"),
            row = listOf("1", "Привет"),
            dbType = DatabaseType.MSSQL
        )
        assertEquals("INSERT INTO [users] ([id], [name]) VALUES ('1', N'Привет');", nonAsciiInsert)

        val blobResult = QueryResult(
            columns = listOf("id", "evil*/\nDROP TABLE x;"),
            rows = listOf(listOf("1", "<BLOB 10 bytes>")),
            binaryColumnIndices = setOf(1)
        )
        val sqlExport = DataExporter.formatResult(blobResult, "t", ExportFormat.SQL, DatabaseType.POSTGRESQL)
        assertTrue(sqlExport.startsWith("INSERT INTO \"t\" (\"id\") VALUES ('1');"))
        assertFalse("Comment breakout must be sanitized: $sqlExport", sqlExport.contains("evil*/"))

        val csv = DataExporter.formatResult(
            QueryResult(columns = listOf("a"), rows = listOf(listOf("x;y"))),
            "t",
            ExportFormat.CSV
        )
        assertTrue("Semicolon must be quoted in CSV: $csv", csv.contains("\"x;y\""))

        val md = SqlResultFormatter.formatColumnForCopy(
            result = QueryResult(columns = listOf("c"), rows = listOf(listOf("a\\|b"))),
            colIndex = 0,
            format = com.droidbeaver.app.data.ColumnCopyFormat.NEWLINE,
            rowIndices = listOf(0),
            nullText = "NULL"
        )
        assertEquals("a\\|b", md)

        val mdTable = SqlResultFormatter.formatRowsForCopy(
            result = QueryResult(columns = listOf("c"), rows = listOf(listOf("a\\|b"))),
            rowIndices = listOf(0),
            format = com.droidbeaver.app.data.SqlCopyFormat.MARKDOWN,
            dbType = DatabaseType.POSTGRESQL,
            nullText = "NULL"
        )
        assertTrue("Markdown must escape backslash before pipe: $mdTable", mdTable.contains("a\\\\\\|b"))

        val sqlInEmpty = SqlResultFormatter.formatColumnForCopy(
            result = QueryResult(columns = listOf("code"), columnTypes = listOf("VARCHAR"), rows = listOf(listOf("007"))),
            colIndex = 0,
            format = com.droidbeaver.app.data.ColumnCopyFormat.SQL_IN,
            rowIndices = emptyList(),
            nullText = "NULL"
        )
        assertEquals("IN (NULL)", sqlInEmpty)

        val sqlInLeadingZero = SqlResultFormatter.formatColumnForCopy(
            result = QueryResult(columns = listOf("code"), columnTypes = listOf("TEXT"), rows = listOf(listOf("007"), listOf("008"))),
            colIndex = 0,
            format = com.droidbeaver.app.data.ColumnCopyFormat.SQL_IN,
            rowIndices = listOf(0, 1),
            nullText = "NULL"
        )
        assertEquals("IN ('007', '008')", sqlInLeadingZero)
    }

    // ---- NetworkDiagnostics ----

    @Test
    fun networkDiagnosticsFixesLoopbackLanDnsAndSqlTimeout() {
        assertFalse(NetworkDiagnostics.isLoopbackOrEmulatorHost("127.example.com"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("100.64.0.1"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("db.internal"))
        assertTrue(NetworkDiagnostics.isPrivateLanHost("myhost"))

        val online = NetworkSnapshot(
            airplaneModeOn = false,
            hasActiveNetwork = true,
            hasWifiOrEthernet = true,
            hasCellular = false,
            hasVpn = false,
            hasInternetCapability = true,
            isValidated = true,
            isCaptivePortal = false
        )
        val dnsMsg = NetworkDiagnostics.classifyNetworkFailure(
            online,
            RuntimeException("getaddrinfo failed: EAI_AGAIN"),
            "db.example.com",
            5432,
            isRu = false
        )
        assertTrue(dnsMsg.contains("DNS", ignoreCase = true))

        val sqlTimeout = SQLTimeoutException("statement timeout")
        assertFalse(NetworkDiagnostics.isLikelyNetworkError(sqlTimeout))
        val offline = online.copy(hasActiveNetwork = false, hasWifiOrEthernet = false, hasInternetCapability = false, isValidated = false)
        val timeoutMsg = NetworkDiagnostics.classifyNetworkFailure(
            offline,
            sqlTimeout,
            "db.example.com",
            5432,
            isRu = true
        )
        assertFalse("SQLTimeoutException must not be masked as no internet: $timeoutMsg", timeoutMsg.contains("нет интернет", ignoreCase = true))
    }

    // ---- DatabaseModels, T-SQL ALTER, BouncyCastle ----

    @Test
    fun connectionConfigRedactsToStringAndPreservesExplicitDisableSslMode() {
        val cfg = ConnectionConfig(
            name = "Prod",
            type = DatabaseType.POSTGRESQL,
            host = "db.example.com",
            password = "TopSecretPassword!",
            sshPassword = "SshSecretPassword!",
            sshPrivateKey = "-----BEGIN PRIVATE KEY-----SECRET",
            useSsl = true
        )
        val str = cfg.toString()
        assertFalse(str.contains("TopSecretPassword!"))
        assertFalse(str.contains("SshSecretPassword!"))
        assertFalse(str.contains("SECRET"))

        val disabled = cfg.copy(sslMode = SslMode.DISABLE)
        assertEquals(SslMode.DISABLE, disabled.effectiveSslMode())
    }

    @Test
    fun mssqlBuildAlterAddColumnSqlOmitsColumnKeyword() {
        val sql = buildAlterAddColumnSql(
            dbType = DatabaseType.MSSQL,
            schema = "dbo",
            tableName = "users",
            columnName = "status",
            dataType = "NVARCHAR(32)",
            notNull = true,
            defaultValue = "active"
        )
        assertEquals("ALTER TABLE [dbo].[users] ADD [status] NVARCHAR(32) NOT NULL DEFAULT 'active';", sql)
    }

    @Test
    fun bouncyCastleProviderIsInstantiableOnClasspath() {
        val cls = Class.forName("org.bouncycastle.jce.provider.BouncyCastleProvider")
        val instance = cls.getDeclaredConstructor().newInstance()
        assertNotNull(instance)
    }
}
