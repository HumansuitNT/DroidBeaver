package com.droidbeaver.app

import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.ui.buildSelectPreviewSql
import com.droidbeaver.app.ui.findStatementAtCursor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CursorAndSqlTemplatesTest {

    // ---- #17: findStatementAtCursor half-open [start, end) ----

    @Test
    fun findStatementAtCursorSelectsSecondStatementRightAfterSemicolon() {
        val sql = "SELECT 1;SELECT 2;"
        // Indices: 0..8 -> "SELECT 1;" (end=9), 9..17 -> "SELECT 2;" (end=18)
        assertEquals("SELECT 1", findStatementAtCursor(sql, 0))
        assertEquals("SELECT 1", findStatementAtCursor(sql, 8))
        assertEquals("SELECT 2", findStatementAtCursor(sql, 9))
        assertEquals("SELECT 2", findStatementAtCursor(sql, 12))
        assertEquals("SELECT 2", findStatementAtCursor(sql, 17))
        // Cursor at end of text (index == sql.length)
        assertEquals("SELECT 2", findStatementAtCursor(sql, sql.length))
    }

    @Test
    fun findStatementAtCursorHandlesWhitespaceNewlinesAndComments() {
        val sql = """
            -- first query
            SELECT 1;

            /* block ; comment */
            SELECT 'a;b' AS x;
            SELECT 3
        """.trimIndent()

        val firstSemi = sql.indexOf(';')
        val secondSelectIdx = sql.indexOf("SELECT 'a;b'")
        val thirdSelectIdx = sql.indexOf("SELECT 3")

        assertEquals("-- first query\nSELECT 1", findStatementAtCursor(sql, firstSemi))
        assertEquals("/* block ; comment */\nSELECT 'a;b' AS x", findStatementAtCursor(sql, firstSemi + 1))
        assertEquals("/* block ; comment */\nSELECT 'a;b' AS x", findStatementAtCursor(sql, secondSelectIdx))
        assertEquals("SELECT 3", findStatementAtCursor(sql, thirdSelectIdx))
        assertEquals("SELECT 3", findStatementAtCursor(sql, sql.length))
    }

    @Test
    fun findStatementAtCursorHandlesBlankAndTrailingComment() {
        assertNull(findStatementAtCursor("   \n  ", 0))
        val sql = "SELECT 1; -- trailing comment"
        assertEquals("SELECT 1", findStatementAtCursor(sql, sql.length))
    }

    // ---- #19: buildSelectPreviewSql dialect-aware templates ----

    @Test
    fun buildSelectPreviewSqlUsesMssqlTopAndBrackets() {
        assertEquals(
            "SELECT TOP 100 * FROM [dbo].[Order Items];",
            buildSelectPreviewSql(DatabaseType.MSSQL, "dbo", "Order Items", 100)
        )
        assertEquals(
            "SELECT TOP 50 * FROM [a]]b];",
            buildSelectPreviewSql(DatabaseType.MSSQL, null, "a]b", 50)
        )
    }

    @Test
    fun buildSelectPreviewSqlQuotesPostgresSchemaAndSpaces() {
        assertEquals(
            "SELECT * FROM \"public\".\"user profiles\" LIMIT 100;",
            buildSelectPreviewSql(DatabaseType.POSTGRESQL, "public", "user profiles", 100)
        )
        assertEquals(
            "SELECT * FROM \"my \"\"table\"\"\" LIMIT 25;",
            buildSelectPreviewSql(DatabaseType.POSTGRESQL, "", "my \"table\"", 25)
        )
    }

    @Test
    fun buildSelectPreviewSqlUsesBackticksForMysqlAndMariadb() {
        assertEquals(
            "SELECT * FROM `shop_db`.`order items` LIMIT 100;",
            buildSelectPreviewSql(DatabaseType.MYSQL, "shop_db", "order items", 100)
        )
        assertEquals(
            "SELECT * FROM `sales`.`a``b` LIMIT 100;",
            buildSelectPreviewSql(DatabaseType.MARIADB, "sales", "a`b", 100)
        )
    }

    @Test
    fun buildSelectPreviewSqlOmitsSchemaForSqlite() {
        assertEquals(
            "SELECT * FROM \"my notes\" LIMIT 100;",
            buildSelectPreviewSql(DatabaseType.SQLITE, "main", "my notes", 100)
        )
    }
}
