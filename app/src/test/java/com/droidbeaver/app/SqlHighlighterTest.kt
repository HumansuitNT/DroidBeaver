package com.droidbeaver.app

import com.droidbeaver.app.data.ConnectionUriParser
import com.droidbeaver.app.data.DataExporter
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.ExportFormat
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.ui.SqlHighlighter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SqlHighlighterTest {
    @Test
    fun highlightsKeywordsStringsAndNumbers() {
        val annotated = SqlHighlighter.highlight("SELECT id, 'hello' FROM users WHERE id = 42 -- test")
        assertEquals("SELECT id, 'hello' FROM users WHERE id = 42 -- test", annotated.text)
        assertTrue(annotated.spanStyles.size >= 5)
    }

    @Test
    fun detectsDestructiveSql() {
        assertTrue(SqlHighlighter.isDestructiveSql("DELETE FROM users WHERE id = 1;"))
        assertTrue(SqlHighlighter.isDestructiveSql("drop table orders;"))
        assertTrue(SqlHighlighter.isDestructiveSql("TRUNCATE TABLE logs;"))
        assertFalse(SqlHighlighter.isDestructiveSql("SELECT * FROM users;"))
    }

    @Test
    fun suggestsTablesColumnsAndKeywords() {
        val suggestions = SqlHighlighter.suggestCompletions(
            sql = "SELECT * FROM us",
            tableNames = listOf("users", "user_roles", "orders"),
            columnNames = listOf("username", "id")
        )
        assertTrue("users" in suggestions)
        assertTrue("username" in suggestions)
    }

    @Test
    fun exportsCsvJsonAndSql() {
        val res = QueryResult(
            columns = listOf("id", "name"),
            rows = listOf(listOf("1", "Alice"), listOf("2", null))
        )
        val csv = DataExporter.formatResult(res, "users", ExportFormat.CSV)
        assertTrue(csv.contains("id,name"))
        assertTrue(csv.contains("1,Alice"))

        val sql = DataExporter.formatResult(res, "users", ExportFormat.SQL)
        assertTrue(sql.contains("INSERT INTO `users` (`id`, `name`) VALUES ('1', 'Alice');"))
        assertTrue(sql.contains("VALUES ('2', NULL);"))
    }

    @Test
    fun connectionSubtitleFormatsWithSsh() {
        val pg = ConnectionConfig(
            name = "Prod",
            type = DatabaseType.POSTGRESQL,
            host = "192.168.1.10",
            port = 5432,
            database = "appdb",
            useSsh = true
        )
        assertEquals("192.168.1.10:5432/appdb [SSH]", pg.subtitle())
    }

    @Test
    fun splitsMultiStatementSqlAndDetectsWriteQueries() {
        val stmts = DataImporter.splitSqlStatements("SELECT 'a;b' FROM t1; UPDATE t1 SET x = 1; -- comment\nSELECT 2;")
        assertEquals(3, stmts.size)
        assertTrue(DataImporter.isWriteSql("UPDATE users SET role='admin'"))
        assertFalse(DataImporter.isWriteSql("SELECT * FROM users"))
    }

    @Test
    fun parsesCsvAndFormatsBeautify() {
        val (headers, rows) = DataImporter.parseCsv("id,name\n1,\"Alice, Bob\"\n2,NULL\n")
        assertEquals(listOf("id", "name"), headers)
        assertEquals("Alice, Bob", rows[0][1])
        assertEquals(null, rows[1][1])

        val pretty = DataImporter.formatSqlBeautify("SELECT id, name FROM users WHERE id > 1 ORDER BY id DESC")
        assertTrue(pretty.contains("\nFROM "))
        assertTrue(pretty.contains("\nWHERE "))
    }

    @Test
    fun smartPreviewDetectsTimestampAndHtml() {
        val ts = DataImporter.smartPreview("1733660000")
        assertEquals("TIMESTAMP", ts.badge)
        assertTrue(ts.subtitleHint?.contains("2024") == true)

        val html = DataImporter.smartPreview("<div>Hello<br>World</div>")
        assertEquals("HTML", html.badge)
        assertEquals("Hello\nWorld", html.formattedText)
    }

    @Test
    fun parsesConnectionUris() {
        val pg = ConnectionUriParser.parse("postgresql://admin:s%40cret@db.example.com:5433/prod?sslmode=require").getOrThrow()
        assertEquals(DatabaseType.POSTGRESQL, pg.type)
        assertEquals("admin", pg.username)
        assertEquals("s@cret", pg.password)
        assertEquals("db.example.com", pg.host)
        assertEquals(5433, pg.port)
        assertEquals("prod", pg.database)
        assertTrue(pg.useSsl)

        val redis = ConnectionUriParser.parse("rediss://:myPass@cache.local:6380/2").getOrThrow()
        assertEquals(DatabaseType.REDIS, redis.type)
        assertEquals("myPass", redis.password)
        assertEquals("2", redis.database)
        assertTrue(redis.useSsl)
    }
}
