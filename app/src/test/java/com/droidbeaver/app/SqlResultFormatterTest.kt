package com.droidbeaver.app

import com.droidbeaver.app.data.ColumnCopyFormat
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.SqlCopyFormat
import com.droidbeaver.app.data.SqlResultFormatter
import com.droidbeaver.app.data.SqlResultViewMode
import com.droidbeaver.app.engine.JdbcDatabaseSession
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SqlExecutionLogEntry
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SqlResultFormatterTest {

    private val userMariaDbScript = """
        USE t1_0xf;
        SET @start_date = '2026-09-21 00:00:00';
        SET @end_date = '2026-09-29 00:00:00';

        -- 1. НАЧИСЛЕНИЕ СФЕР В БАЗУ ДАННЫХ
        UPDATE users u SET u.spheres = u.spheres + 120 WHERE u.id IN (1, 2, 3, 4, 5, 6);

        -- Увеличиваем лимит GROUP_CONCAT
        SET SESSION group_concat_max_len = 100000;

        -- 2. ВЫВОД СТАТИСТИКИ С ПОМЕТКОЙ О ВЫДАЧЕ СФЕР
        WITH moderation_users AS (
          SELECT id, login FROM users
        )
        SELECT GROUP_CONCAT(login ORDER BY id SEPARATOR '\n') AS formatted_output
        FROM moderation_users;
    """.trimIndent()

    private val reportText = listOf(
        "Стата за некоторое время (за 8 дней) (`2026-09-21 00:00:00 UTC` - `2026-09-29 00:00:00 UTC`)",
        "**Всего мутов:** 14",
        "**Admins:**",
        "<@123456> (Админ) - 5 mutes, 2 bans, 1 jails"
    ).joinToString("\n")

    @Test
    fun userSixStatementMariaDbScriptSplitsAndAutoSelectsReport() {
        val stmts = DataImporter.splitSqlStatements(userMariaDbScript, dialect = DatabaseType.MARIADB)
        assertEquals(6, stmts.size)

        val rawResults = listOf(
            QueryResult(emptyList(), rows = emptyList(), affectedRows = 0, executionTimeMs = 15, isTabular = false, message = "Команда выполнена успешно", executedSql = stmts[0], statementIndex = 1),
            QueryResult(emptyList(), rows = emptyList(), affectedRows = 0, executionTimeMs = 8, isTabular = false, message = "Команда выполнена успешно", executedSql = stmts[1], statementIndex = 2),
            QueryResult(emptyList(), rows = emptyList(), affectedRows = 0, executionTimeMs = 7, isTabular = false, message = "Команда выполнена успешно", executedSql = stmts[2], statementIndex = 3),
            QueryResult(emptyList(), rows = emptyList(), affectedRows = 6, executionTimeMs = 110, isTabular = false, message = "Успешно. Затронуто строк: 6", executedSql = stmts[3], statementIndex = 4),
            QueryResult(emptyList(), rows = emptyList(), affectedRows = 0, executionTimeMs = 5, isTabular = false, message = "Команда выполнена успешно", executedSql = stmts[4], statementIndex = 5),
            QueryResult(listOf("formatted_output"), listOf("TEXT"), listOf(listOf(reportText)), affectedRows = 1, executionTimeMs = 95, isTabular = true, message = "Найдено строк: 1", executedSql = stmts[5], statementIndex = 6)
        )

        val prepared = SqlResultFormatter.prepareExecutionResults(rawResults, DatabaseType.MARIADB, isRu = true)
        assertFalse(prepared.showLogByDefault)
        assertEquals(6, prepared.logEntries.size)
        // Only #4 UPDATE (6 aff.) and #6 SELECT (1 row) remain as visible tabs
        assertEquals(2, prepared.visibleResults.size)
        assertEquals("#4 UPDATE", prepared.visibleResults[0].title)
        assertEquals("#6 SELECT", prepared.visibleResults[1].title)
        // Auto-selects #6 SELECT
        assertEquals(1, prepared.defaultSelectedIndex)
        assertNull(prepared.logEntries[0].resultTabIndex)
        assertEquals(0, prepared.logEntries[3].resultTabIndex)
        assertEquals(1, prepared.logEntries[5].resultTabIndex)

        val selected = prepared.visibleResults[prepared.defaultSelectedIndex]
        assertTrue(SqlResultFormatter.isSingleMultilineTextResult(selected))
        assertEquals(SqlResultViewMode.TEXT, SqlResultFormatter.defaultViewModeFor(selected))

        val lines = SqlResultFormatter.toTextLines(selected)
        assertEquals(4, lines.size)
        assertEquals(1, lines[0].lineNumber)
        assertEquals("**Всего мутов:** 14", lines[1].displayText)
        assertEquals("**Admins:**", lines[2].copyText)

        // SMART_DEFAULT copies headerless, unquoted text ready for Discord
        val copied = SqlResultFormatter.formatRowsForCopy(selected, null, SqlCopyFormat.SMART_DEFAULT, dbType = DatabaseType.MARIADB)
        assertEquals(reportText, copied)
    }

    @Test
    fun allRowCopyFormatsWorkOnFullAndSelectedRows() {
        val table = QueryResult(
            columns = listOf("id", "name", "note"),
            rows = listOf(
                listOf("1", "Алексей", "a|b\nc"),
                listOf("2", "Мария", null),
                listOf("3", "Ivan", "ok")
            ),
            isTabular = true
        )
        assertEquals(SqlResultViewMode.TABLE, SqlResultFormatter.defaultViewModeFor(table))

        val smart = SqlResultFormatter.formatRowsForCopy(table, null, SqlCopyFormat.SMART_DEFAULT)
        assertTrue(smart.startsWith("id\tname\tnote\n1\tАлексей\ta|b c"))

        val plain = SqlResultFormatter.formatRowsForCopy(table, listOf(0, 2), SqlCopyFormat.PLAIN_TEXT)
        assertEquals("1\tАлексей\ta|b c\n3\tIvan\tok", plain)

        val tsv = SqlResultFormatter.formatRowsForCopy(table, listOf(1), SqlCopyFormat.TSV)
        assertEquals("id\tname\tnote\n2\tМария\tNULL", tsv)

        val csv = SqlResultFormatter.formatRowsForCopy(table, listOf(1, 2), SqlCopyFormat.CSV)
        assertFalse(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("id,name,note"))
        assertTrue(csv.contains("2,Мария,NULL"))

        val jsonSingle = SqlResultFormatter.formatRowsForCopy(table, listOf(2), SqlCopyFormat.JSON)
        assertTrue(jsonSingle.trimStart().startsWith("{"))
        assertTrue(jsonSingle.contains("\"Ivan\""))

        val jsonMulti = SqlResultFormatter.formatRowsForCopy(table, listOf(0, 2), SqlCopyFormat.JSON)
        assertEquals(2, JSONArray(jsonMulti).length())

        val sqlIns = SqlResultFormatter.formatRowsForCopy(table, listOf(0), SqlCopyFormat.SQL_INSERT, tableName = "users", dbType = DatabaseType.MARIADB)
        assertTrue(sqlIns.startsWith("INSERT INTO `users` (`id`, `name`, `note`) VALUES ('1', 'Алексей',"))

        val md = SqlResultFormatter.formatRowsForCopy(table, listOf(0, 1), SqlCopyFormat.MARKDOWN)
        assertTrue(md.contains("| id | name | note |"))
        assertTrue(md.contains("| --- | --- | --- |"))
        assertTrue(md.contains("| 1 | Алексей | a\\|b<br>c |"))
        assertTrue(md.contains("| 2 | Мария | NULL |"))

        val kv = SqlResultFormatter.formatRowsForCopy(table, listOf(0, 1), SqlCopyFormat.KEY_VALUE)
        assertTrue(kv.contains("id: 1\nname: Алексей"))
        assertTrue(kv.contains("\n---\n"))
        assertTrue(kv.contains("note: NULL"))
    }

    @Test
    fun columnCopyFormatsHandleNumbersEscapingAndNulls() {
        val numeric = QueryResult(
            columns = listOf("id"),
            rows = listOf(listOf("10"), listOf("20"), listOf(null))
        )
        assertEquals("10\n20\nNULL", SqlResultFormatter.formatColumnForCopy(numeric, 0, ColumnCopyFormat.NEWLINE))
        assertEquals("10, 20, NULL", SqlResultFormatter.formatColumnForCopy(numeric, 0, ColumnCopyFormat.COMMA))
        assertEquals("IN (10, 20)", SqlResultFormatter.formatColumnForCopy(numeric, 0, ColumnCopyFormat.SQL_IN))
        assertEquals("[\"10\",\"20\",null]", SqlResultFormatter.formatColumnForCopy(numeric, 0, ColumnCopyFormat.JSON_ARRAY))

        val strings = QueryResult(
            columns = listOf("name"),
            rows = listOf(listOf("O'Reilly"), listOf("a\\b"), listOf("plain"))
        )
        assertEquals(
            "IN ('O''Reilly', 'a\\\\b')",
            SqlResultFormatter.formatColumnForCopy(strings, 0, ColumnCopyFormat.SQL_IN, dbType = DatabaseType.MARIADB, rowIndices = listOf(0, 1))
        )
        assertEquals(
            "IN ('O''Reilly', 'a\\b')",
            SqlResultFormatter.formatColumnForCopy(strings, 0, ColumnCopyFormat.SQL_IN, dbType = DatabaseType.POSTGRESQL, rowIndices = listOf(0, 1))
        )
    }

    @Test
    fun localFilteringMatchesCyrillicAndLatinCaseInsensitively() {
        val res = QueryResult(
            columns = listOf("user", "note"),
            rows = listOf(
                listOf("Алексей", "Moder"),
                listOf("Мария", "Helper"),
                listOf("Ivan", "Админ")
            )
        )
        val rows = SqlResultFormatter.filterResultRows(res, "адм")
        assertEquals(1, rows.size)
        assertEquals(2, rows[0].index)

        val lines = SqlResultFormatter.toTextLines(QueryResult(listOf("txt"), rows = listOf(listOf(reportText))))
        val filteredLines = SqlResultFormatter.filterTextLines(lines, "МУТОВ")
        assertEquals(1, filteredLines.size)
        assertEquals(2, filteredLines[0].lineNumber)
    }

    @Test
    fun executionLogFormattingAndOnlyServiceFallback() {
        val serviceOnly = listOf(
            QueryResult(emptyList(), rows = emptyList(), affectedRows = 0, executionTimeMs = 4, isTabular = false, executedSql = "USE db1", statementIndex = 1),
            QueryResult(emptyList(), rows = emptyList(), affectedRows = 0, executionTimeMs = 2, isTabular = false, executedSql = "SET @x = 1", statementIndex = 2)
        )
        val prepared = SqlResultFormatter.prepareExecutionResults(serviceOnly, DatabaseType.MARIADB, isRu = true)
        assertTrue(prepared.showLogByDefault)
        assertTrue(prepared.visibleResults.isEmpty())
        assertEquals(2, prepared.logEntries.size)

        val logEntries = prepared.logEntries + SqlExecutionLogEntry(
            index = 3,
            sql = "SELECT * FROM missing_tbl",
            commandTag = "SELECT",
            success = false,
            isTabular = false,
            message = "Table doesn't exist"
        )
        val text = SqlResultFormatter.formatExecutionLog(logEntries, isRu = true)
        assertTrue(text.contains("[#1 USE] OK • 4 ms — USE db1"))
        assertTrue(text.contains("[#2 SET] OK • 2 ms — SET @x = 1"))
        assertTrue(text.contains("[#3 SELECT] ERR — Table doesn't exist"))
    }

    @Test
    fun pickBestResultIndexFollowsPriorityOrder() {
        assertEquals(-1, SqlResultFormatter.pickBestResultIndex(emptyList()))

        val nonEmpty = QueryResult(listOf("a"), rows = listOf(listOf("1")), isTabular = true)
        val emptyTab = QueryResult(listOf("a"), rows = emptyList(), isTabular = true)
        val aff = QueryResult(emptyList(), rows = emptyList(), affectedRows = 3, isTabular = false)
        val noop = QueryResult(emptyList(), rows = emptyList(), affectedRows = 0, isTabular = false)

        assertEquals(0, SqlResultFormatter.pickBestResultIndex(listOf(nonEmpty, emptyTab, aff)))
        assertEquals(1, SqlResultFormatter.pickBestResultIndex(listOf(aff, emptyTab, noop)))
        assertEquals(0, SqlResultFormatter.pickBestResultIndex(listOf(aff, noop)))
        assertEquals(1, SqlResultFormatter.pickBestResultIndex(listOf(noop, noop)))
    }

    @Test
    fun extractCommandTagHandlesSqlCtesAndRedis() {
        assertEquals("USE", SqlResultFormatter.extractCommandTag("USE t1_0xf", DatabaseType.MARIADB))
        assertEquals("SET", SqlResultFormatter.extractCommandTag("SET @a = 1", DatabaseType.MARIADB))
        assertEquals("UPDATE", SqlResultFormatter.extractCommandTag("UPDATE users SET a = 1", DatabaseType.MARIADB))
        assertEquals("SELECT", SqlResultFormatter.extractCommandTag("WITH cte AS (SELECT 1) SELECT * FROM cte", DatabaseType.MARIADB))
        assertEquals("WITH", SqlResultFormatter.extractCommandTag("WITH cte AS (SELECT 1) DELETE FROM t", DatabaseType.POSTGRESQL))
        assertEquals("EXPLAIN", SqlResultFormatter.extractCommandTag("EXPLAIN SELECT 1", DatabaseType.SQLITE))
        assertEquals("INFO", SqlResultFormatter.extractCommandTag("info server", DatabaseType.REDIS))
    }

    @Test
    fun decodeUtf8IfPrintableAcceptsTextAndRejectsBinary() {
        val decoded = JdbcDatabaseSession.decodeUtf8IfPrintable(reportText.toByteArray(Charsets.UTF_8))
        assertEquals(reportText, decoded)
        assertEquals("", JdbcDatabaseSession.decodeUtf8IfPrintable(ByteArray(0)))

        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertNull(JdbcDatabaseSession.decodeUtf8IfPrintable(pngHeader))

        val nulBytes = byteArrayOf('a'.code.toByte(), 0x00, 'b'.code.toByte())
        assertNull(JdbcDatabaseSession.decodeUtf8IfPrintable(nulBytes))

        val invalidUtf8 = byteArrayOf(0xC3.toByte(), 0x28)
        assertNull(JdbcDatabaseSession.decodeUtf8IfPrintable(invalidUtf8))
        assertNotNull(JdbcDatabaseSession.decodeUtf8IfPrintable("row1\tval1\r\nrow2".toByteArray(Charsets.UTF_8)))
    }
}
