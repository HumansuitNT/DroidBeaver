package com.droidbeaver.app

import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.ui.buildRenameColumnSql
import com.droidbeaver.app.ui.findStatementAtCursor
import com.droidbeaver.app.ui.normalizeErRefTableName
import com.droidbeaver.app.ui.screens.DraftColumn
import com.droidbeaver.app.ui.screens.buildCreateTableSql
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BugHuntRegressionTest {

    // ---- Bug #6: Dialect-aware backslash escaping, ANALYZE in WRITE_SQL_REGEX, findStatementAtCursor ----

    @Test
    fun standardSqlBackslashQuoteSplitsAndBlocksWriteOnPgSqliteMssql() {
        val injection = "SELECT 'a\\'; DELETE FROM users; --'"
        for (dialect in listOf(DatabaseType.POSTGRESQL, DatabaseType.SQLITE, DatabaseType.MSSQL)) {
            assertTrue(
                "Expected isWriteSql=true for $dialect",
                DataImporter.isWriteSql(injection, dialect = dialect)
            )
            val stmts = DataImporter.splitSqlStatements(injection, dialect = dialect)
            assertEquals("Expected 2 statements for $dialect: $stmts", 2, stmts.size)
            assertEquals("SELECT 'a\\'", stmts[0])
            assertEquals("DELETE FROM users", stmts[1])
        }
    }

    @Test
    fun postgresEscapeStringAndMysqlAllowBackslashEscapes() {
        val pgEscape = "SELECT E'it\\'s; DELETE FROM users'; SELECT 2;"
        assertFalse(DataImporter.isWriteSql(pgEscape, dialect = DatabaseType.POSTGRESQL))
        val pgStmts = DataImporter.splitSqlStatements(pgEscape, dialect = DatabaseType.POSTGRESQL)
        assertEquals(listOf("SELECT E'it\\'s; DELETE FROM users'", "SELECT 2"), pgStmts)

        val mysqlSql = "SELECT 'it\\'s; DELETE FROM users'; SELECT 2;"
        assertFalse(DataImporter.isWriteSql(mysqlSql, dialect = DatabaseType.MYSQL))
        val mysqlStmts = DataImporter.splitSqlStatements(mysqlSql, dialect = DatabaseType.MYSQL)
        assertEquals(listOf("SELECT 'it\\'s; DELETE FROM users'", "SELECT 2"), mysqlStmts)
    }

    @Test
    fun analyzeIsDetectedAsWriteSql() {
        assertTrue(DataImporter.isWriteSql("EXPLAIN ANALYZE SELECT 1", DatabaseType.POSTGRESQL))
        assertTrue(DataImporter.isWriteSql("ANALYZE users;", DatabaseType.SQLITE))
        assertTrue(DataImporter.isWriteSql("explain (analyze, buffers) select * from t", DatabaseType.POSTGRESQL))
        assertFalse(DataImporter.isWriteSql("EXPLAIN SELECT 1", DatabaseType.POSTGRESQL))
    }

    @Test
    fun findStatementAtCursorMatchesDialectForHashBracketsAndBackslash() {
        val pgJson = "SELECT doc #>> '{a}' FROM t; SELECT 2;"
        assertEquals(
            "SELECT doc #>> '{a}' FROM t",
            findStatementAtCursor(pgJson, pgJson.indexOf("#>>"), dialect = DatabaseType.POSTGRESQL)
        )
        assertEquals(
            "SELECT 2",
            findStatementAtCursor(pgJson, pgJson.indexOf("SELECT 2"), dialect = DatabaseType.POSTGRESQL)
        )

        val mssqlBracket = "SELECT [a;b] FROM [t]; SELECT 2;"
        assertEquals(
            "SELECT [a;b] FROM [t]",
            findStatementAtCursor(mssqlBracket, mssqlBracket.indexOf("b]"), dialect = DatabaseType.MSSQL)
        )
        assertEquals(
            "SELECT 2",
            findStatementAtCursor(mssqlBracket, mssqlBracket.indexOf("SELECT 2"), dialect = DatabaseType.MSSQL)
        )

        val mssqlTemp = "SELECT * FROM #tmp; SELECT 2;"
        assertEquals(
            "SELECT * FROM #tmp",
            findStatementAtCursor(mssqlTemp, mssqlTemp.indexOf("#tmp"), dialect = DatabaseType.MSSQL)
        )
        assertEquals(
            "SELECT 2",
            findStatementAtCursor(mssqlTemp, mssqlTemp.indexOf("SELECT 2"), dialect = DatabaseType.MSSQL)
        )

        val pgBackslash = "SELECT 'a\\'; SELECT 2;"
        assertEquals(
            "SELECT 2",
            findStatementAtCursor(pgBackslash, pgBackslash.indexOf("SELECT 2"), dialect = DatabaseType.POSTGRESQL)
        )
    }

    // ---- Bug #11: CSV width validation ----

    @Test
    fun parseCsvWithValidateWidthsRejectsJaggedRows() {
        val jagged = "id,name,city\n1,Alice,Almaty\n2,Bob\n"
        try {
            DataImporter.parseCsv(jagged, validateCsvWidths = true)
            fail("Expected IllegalArgumentException for jagged CSV row")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("3"))
            assertTrue(e.message.orEmpty().contains("2"))
        }
    }

    // ---- Bug #12: CreateTableWizardDialog composite PK & dialect quoting ----

    @Test
    fun buildCreateTableSqlHandlesCompositePkAndMssqlQuoting() {
        val cols = listOf(
            DraftColumn("tenant_id", "INT", isPk = true, notNull = true),
            DraftColumn("item]id", "INT", isPk = true, notNull = false),
            DraftColumn("label", "NVARCHAR(100)", isPk = false, notNull = true)
        )
        val sql = buildCreateTableSql(DatabaseType.MSSQL, "dbo", "order]items", cols)
        val expected = """
            CREATE TABLE [dbo].[order]]items] (
              [tenant_id] INT NOT NULL,
              [item]]id] INT NOT NULL,
              [label] NVARCHAR(100) NOT NULL,
              PRIMARY KEY ([tenant_id], [item]]id])
            );
        """.trimIndent()
        assertEquals(expected, sql)
    }

    @Test
    fun buildCreateTableSqlHandlesSinglePkPerDialect() {
        val sqliteSql = buildCreateTableSql(
            DatabaseType.SQLITE,
            "main",
            "users",
            listOf(
                DraftColumn("id", "INTEGER", isPk = true, notNull = true),
                DraftColumn("name", "TEXT", isPk = false, notNull = true)
            )
        )
        assertTrue(sqliteSql.startsWith("CREATE TABLE \"users\" ("))
        assertTrue(sqliteSql.contains("\"id\" INTEGER PRIMARY KEY AUTOINCREMENT"))

        val mysqlSql = buildCreateTableSql(
            DatabaseType.MYSQL,
            "app`db",
            "t`1",
            listOf(
                DraftColumn("id", "BIGINT", isPk = true, notNull = true),
                DraftColumn("title", "VARCHAR(255)", isPk = false, notNull = false)
            )
        )
        assertTrue(mysqlSql.startsWith("CREATE TABLE `app``db`.`t``1` ("))
        assertTrue(mysqlSql.contains("`id` BIGINT PRIMARY KEY AUTO_INCREMENT"))
    }

    // ---- Bug #13: MSSQL alterRenameColumn schema & quoting ----

    @Test
    fun buildRenameColumnSqlEscapesMssqlSchemaAndQuotes() {
        val sql = buildRenameColumnSql(
            dbType = DatabaseType.MSSQL,
            schema = "sales",
            tableName = "user's]tbl",
            oldName = "old'col",
            newName = "new'col"
        )
        assertEquals(
            "EXEC sp_rename '[sales].[user''s]]tbl].[old''col]', 'new''col', 'COLUMN';",
            sql
        )
    }

    // ---- Bug #15: ER diagram FK refTable normalization ----

    @Test
    fun normalizeErRefTableNameStripsSchemaAndQuotes() {
        assertEquals("Users", normalizeErRefTableName("public.\"Users\"(id)"))
        assertEquals("OrderItems", normalizeErRefTableName("[dbo].[OrderItems](order_id)"))
        assertEquals("items", normalizeErRefTableName("`shop`.`items`(id)"))
        assertEquals("customers", normalizeErRefTableName("customers(id)"))
    }
}
