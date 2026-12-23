package com.droidbeaver.app

import com.droidbeaver.app.data.ConnectionUriParser
import com.droidbeaver.app.data.DataExporter
import com.droidbeaver.app.data.ExportFormat
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SslMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UriAndExporterTest {

    // ---- ConnectionUriParser ----

    @Test
    fun connectionUriPreservesLiteralPlusInPassword() {
        val parsed = ConnectionUriParser
            .parse("postgresql://admin:a+b+c%2Bd@db.example.com:5432/appdb")
            .getOrThrow()

        assertEquals(DatabaseType.POSTGRESQL, parsed.type)
        assertEquals("admin", parsed.username)
        assertEquals("a+b+c+d", parsed.password)
        assertEquals("db.example.com", parsed.host)
        assertEquals(5432, parsed.port)
        assertEquals("appdb", parsed.database)
    }

    @Test
    fun connectionUriHandlesCyrillicAndSpacesInDatabaseAndCredentials() {
        val parsed = ConnectionUriParser
            .parse("mysql://админ юзер:пароль+с пробелом@10.0.0.5:3306/моя база")
            .getOrThrow()

        assertEquals(DatabaseType.MYSQL, parsed.type)
        assertEquals("админ юзер", parsed.username)
        assertEquals("пароль+с пробелом", parsed.password)
        assertEquals("10.0.0.5", parsed.host)
        assertEquals(3306, parsed.port)
        assertEquals("моя база", parsed.database)
    }

    @Test
    fun connectionUriPreservesEmojiSurrogatePairsInCredentialsAndDb() {
        val parsed = ConnectionUriParser
            .parse("postgresql://user🦊:pass🔑🚀+ok@db.example.com:5432/shop🛒")
            .getOrThrow()

        assertEquals("user🦊", parsed.username)
        assertEquals("pass🔑🚀+ok", parsed.password)
        assertEquals("shop🛒", parsed.database)
        assertFalse("Emoji must not be corrupted to ??", parsed.password.contains("??"))
    }

    @Test
    fun connectionUriPreservesTlsSslMode() {
        val full = ConnectionUriParser
            .parse("postgresql://u:p@db.example.com:5432/prod?sslmode=verify-full")
            .getOrThrow()
        assertTrue(full.useSsl)
        assertEquals(SslMode.VERIFY_FULL, full.sslMode)

        val ca = ConnectionUriParser
            .parse("postgresql://u:p@db.example.com:5432/prod?sslmode=verify-ca")
            .getOrThrow()
        assertTrue(ca.useSsl)
        assertEquals(SslMode.VERIFY_CA, ca.sslMode)

        val req = ConnectionUriParser
            .parse("postgresql://u:p@db.example.com:5432/prod?sslmode=require")
            .getOrThrow()
        assertTrue(req.useSsl)
        assertEquals(SslMode.REQUIRE, req.sslMode)

        val disabled = ConnectionUriParser
            .parse("postgresql://u:p@db.example.com:5432/dev?sslmode=disable")
            .getOrThrow()
        assertFalse(disabled.useSsl)
        assertEquals(SslMode.DISABLE, disabled.sslMode)
    }

    @Test
    fun connectionUriHandlesJdbcPrefixAndDefaultPorts() {
        val mssql = ConnectionUriParser.parse("jdbc:mssql://sa:P%40ss+1@sql.local/ShopDB").getOrThrow()
        assertEquals(DatabaseType.MSSQL, mssql.type)
        assertEquals(1433, mssql.port)
        assertEquals("P@ss+1", mssql.password)
        assertEquals("ShopDB", mssql.database)

        val maria = ConnectionUriParser.parse("mariadb://root:pw@maria.local/test?useSSL=true").getOrThrow()
        assertEquals(DatabaseType.MARIADB, maria.type)
        assertEquals(3306, maria.port)
        assertTrue(maria.useSsl)
    }

    // ---- DataExporter.toCsv ----

    @Test
    fun dataExporterToCsvIncludesBomEscapesCrAndPreservesCyrillic() {
        val result = QueryResult(
            columns = listOf("id", "имя", "комментарий"),
            rows = listOf(
                listOf("1", "Иван", "строка1\rстрока2"),
                listOf("2", "Мария, \"ООО\"", "обычный текст"),
                listOf("3", "Олег", null)
            )
        )

        val csv = DataExporter.formatResult(result, "пользователи", ExportFormat.CSV)
        assertTrue("CSV must start with UTF-8 BOM", csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("id,имя,комментарий\n"))
        assertTrue("CR must be quoted", csv.contains("1,Иван,\"строка1\rстрока2\"\n"))
        assertTrue("Quotes and commas must be escaped", csv.contains("2,\"Мария, \"\"ООО\"\"\",обычный текст\n"))
        assertTrue(csv.contains("3,Олег,NULL\n"))
    }

    // ---- DataExporter.formatSingleRowAsInsert & formatResult ----

    @Test
    fun formatSingleRowAsInsertUsesDialectSpecificQuoting() {
        val cols = listOf("id", "имя", "note")
        val row = listOf("1", "O'Brien\\test", null)

        val mysql = DataExporter.formatSingleRowAsInsert("users", cols, row, DatabaseType.MYSQL)
        assertEquals(
            "INSERT INTO `users` (`id`, `имя`, `note`) VALUES ('1', 'O''Brien\\\\test', NULL);",
            mysql
        )

        val mariadb = DataExporter.formatSingleRowAsInsert("users", cols, row, DatabaseType.MARIADB)
        assertEquals(
            "INSERT INTO `users` (`id`, `имя`, `note`) VALUES ('1', 'O''Brien\\\\test', NULL);",
            mariadb
        )

        val pg = DataExporter.formatSingleRowAsInsert("users", cols, row, DatabaseType.POSTGRESQL)
        assertEquals(
            "INSERT INTO \"users\" (\"id\", \"имя\", \"note\") VALUES ('1', 'O''Brien\\test', NULL);",
            pg
        )

        val sqlite = DataExporter.formatSingleRowAsInsert("users", cols, row, DatabaseType.SQLITE)
        assertEquals(
            "INSERT INTO \"users\" (\"id\", \"имя\", \"note\") VALUES ('1', 'O''Brien\\test', NULL);",
            sqlite
        )

        val mssql = DataExporter.formatSingleRowAsInsert("users", cols, row, DatabaseType.MSSQL)
        assertEquals(
            "INSERT INTO [users] ([id], [имя], [note]) VALUES ('1', 'O''Brien\\test', NULL);",
            mssql
        )
    }

    @Test
    fun formatSingleRowAsInsertEscapesQuotesInsideIdentifiers() {
        val mssql = DataExporter.formatSingleRowAsInsert("a]b", listOf("c]d"), listOf("x"), DatabaseType.MSSQL)
        assertEquals("INSERT INTO [a]]b] ([c]]d]) VALUES ('x');", mssql)

        val pg = DataExporter.formatSingleRowAsInsert("a\"b", listOf("c\"d"), listOf("x"), DatabaseType.POSTGRESQL)
        assertEquals("INSERT INTO \"a\"\"b\" (\"c\"\"d\") VALUES ('x');", pg)

        val mysql = DataExporter.formatSingleRowAsInsert("a`b", listOf("c`d"), listOf("x"), DatabaseType.MYSQL)
        assertEquals("INSERT INTO `a``b` (`c``d`) VALUES ('x');", mysql)
    }

    @Test
    fun formatResultSqlUsesRealTableNameWithoutSelectedSuffixAndSkipsBlobs() {
        val result = QueryResult(
            columns = listOf("id", "name", "avatar"),
            rows = listOf(listOf("1", "Alice", "<BLOB 120 bytes>")),
            binaryColumnIndices = setOf(2)
        )
        val sql = DataExporter.formatResult(result, "users", ExportFormat.SQL, DatabaseType.POSTGRESQL)
        assertTrue(sql.startsWith("INSERT INTO \"users\" (\"id\", \"name\") VALUES ('1', 'Alice');"))
        assertFalse("SQL INSERT must not contain _selected suffix", sql.contains("users_selected"))
        assertFalse("SQL INSERT must not emit BLOB placeholder literal", sql.contains("'<BLOB 120 bytes>'"))
        assertTrue(sql.contains("skipped BLOB columns: avatar"))
    }
}
