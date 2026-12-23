package com.droidbeaver.app

import com.droidbeaver.app.data.DataImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class SqlLexerAndImporterTest {

    // ---- splitSqlStatements ----

    @Test
    fun splitSqlStatementsIgnoresSemicolonsInsideQuotes() {
        val sql = """
            SELECT 'a;b';
            SELECT 'it\'s; ok';
            SELECT 'it''s; ok';
            SELECT "col;name" FROM `tbl;1`;
        """.trimIndent()

        val stmts = DataImporter.splitSqlStatements(sql)
        assertEquals(4, stmts.size)
        assertEquals("SELECT 'a;b'", stmts[0])
        assertEquals("SELECT 'it\\'s; ok'", stmts[1])
        assertEquals("SELECT 'it''s; ok'", stmts[2])
        assertEquals("SELECT \"col;name\" FROM `tbl;1`", stmts[3])
    }

    @Test
    fun splitSqlStatementsIgnoresSemicolonsInsideComments() {
        val sql = """
            SELECT 1; -- comment ; still comment
            # hash comment ; ignored
            SELECT 2;
            /* block ; comment
               with ; multiple ; semicolons */
            SELECT 3;
        """.trimIndent()

        val stmts = DataImporter.splitSqlStatements(sql)
        assertEquals(3, stmts.size)
        assertEquals("SELECT 1", stmts[0])
        assertTrue(stmts[1].contains("SELECT 2"))
        assertTrue(stmts[2].contains("SELECT 3"))
    }

    @Test
    fun splitSqlStatementsHandlesPostgresDollarQuotedBlocks() {
        val sql = """
            CREATE FUNCTION f1() RETURNS int AS $$ SELECT 1; SELECT 2; $$ LANGUAGE sql;
            CREATE FUNCTION f2() RETURNS text AS ${"$"}fn$ BEGIN RETURN 'a;b'; END; ${"$"}fn$ LANGUAGE plpgsql;
            SELECT $1;
        """.trimIndent()

        val stmts = DataImporter.splitSqlStatements(sql)
        assertEquals(3, stmts.size)
        assertTrue(stmts[0].contains("$$ SELECT 1; SELECT 2; $$"))
        assertTrue(stmts[1].contains("\$fn\$ BEGIN RETURN 'a;b'; END; \$fn\$"))
        assertEquals("SELECT \$1", stmts[2])
    }

    @Test
    fun splitSqlStatementsDropsTrailingCommentOnlyText() {
        val stmts1 = DataImporter.splitSqlStatements("SELECT 1; -- trailing comment only")
        assertEquals(1, stmts1.size)
        assertEquals("SELECT 1", stmts1[0])

        val stmts2 = DataImporter.splitSqlStatements("SELECT 1;\n/* trailing block comment */\n# hash comment")
        assertEquals(1, stmts2.size)
        assertEquals("SELECT 1", stmts2[0])

        val stmts3 = DataImporter.splitSqlStatements("-- only comment\n/* another */")
        assertTrue(stmts3.isEmpty())
    }

    @Test
    fun splitSqlStatementsHandlesCyrillicAndUnicodeAndBom() {
        val sql = "\uFEFFSELECT имя FROM пользователи WHERE город = 'Москва; Питер'; SELECT 'Привет; мир';"
        val stmts = DataImporter.splitSqlStatements(sql)
        assertEquals(2, stmts.size)
        assertEquals("SELECT имя FROM пользователи WHERE город = 'Москва; Питер'", stmts[0])
        assertEquals("SELECT 'Привет; мир'", stmts[1])
    }

    // ---- isWriteSql ----

    @Test
    fun isWriteSqlReturnsFalseForLiteralsCommentsAndReads() {
        assertFalse(DataImporter.isWriteSql("SELECT 'DELETE FROM users'"))
        assertFalse(DataImporter.isWriteSql("-- DROP TABLE x\nSELECT 1"))
        assertFalse(DataImporter.isWriteSql("# TRUNCATE TABLE logs\nSELECT 1"))
        assertFalse(DataImporter.isWriteSql("/* UPDATE users SET a = 1 */ SELECT 1"))
        assertFalse(DataImporter.isWriteSql("SELECT $$ INSERT INTO t VALUES (1) $$"))
        assertFalse(DataImporter.isWriteSql("SELECT \"delete\" FROM `update_log`"))
    }

    @Test
    fun isWriteSqlDetectsAllWriteKeywords() {
        val writeQueries = listOf(
            "INSERT INTO users(name) VALUES ('Alice')",
            "UPDATE users SET name = 'Bob' WHERE id = 1",
            "DELETE FROM users WHERE id = 1",
            "DROP TABLE users",
            "ALTER TABLE users ADD COLUMN age INT",
            "TRUNCATE TABLE logs",
            "CALL my_proc(1)",
            "EXEC sp_who",
            "MERGE INTO target USING src ON target.id = src.id WHEN MATCHED THEN UPDATE SET x = 1",
            "PRAGMA journal_mode = WAL",
            "DO $$ BEGIN PERFORM 1; END $$"
        )
        for (q in writeQueries) {
            assertTrue("Expected write SQL for: $q", DataImporter.isWriteSql(q))
        }
    }

    // ---- isWriteRedisCommand ----

    @Test
    fun isWriteRedisCommandClassifiesReadVsWrite() {
        assertTrue(DataImporter.isWriteRedisCommand("SET foo bar"))
        assertTrue(DataImporter.isWriteRedisCommand("set foo bar"))
        assertTrue(DataImporter.isWriteRedisCommand("DEL mykey"))
        assertTrue(DataImporter.isWriteRedisCommand("FLUSHALL"))
        assertTrue(DataImporter.isWriteRedisCommand("  \"SET\" k v"))

        assertFalse(DataImporter.isWriteRedisCommand("GET foo"))
        assertFalse(DataImporter.isWriteRedisCommand("INFO server"))
        assertFalse(DataImporter.isWriteRedisCommand("KEYS *"))
        assertFalse(DataImporter.isWriteRedisCommand("   "))
    }

    // ---- formatSqlBeautify ----

    @Test
    fun formatSqlBeautifyDoesNotCorruptStringsOrCyrillic() {
        val sql = "SELECT 'SELECT FROM WHERE', 'Привет FROM Москва WHERE год = 2026' FROM пользователи WHERE id = 1 AND активен = 1"
        val pretty = DataImporter.formatSqlBeautify(sql)

        assertTrue(pretty.contains("'SELECT FROM WHERE'"))
        assertTrue(pretty.contains("'Привет FROM Москва WHERE год = 2026'"))
        assertTrue(pretty.contains("\nFROM пользователи"))
        assertTrue(pretty.contains("\nWHERE id = 1"))
        assertTrue(pretty.contains("\n  AND активен = 1"))
    }

    // ---- parseCsv ----

    @Test
    fun parseCsvStripsBomBeforeQuotedHeaderAndAutoDetectsDelimiter() {
        val bomComma = "\uFEFF\"id\",\"имя\",\"город\"\n1,\"Иван, Петров\",\"Москва\"\n2,\"Анна\",NULL\n"
        val (headers1, rows1) = DataImporter.parseCsv(bomComma)
        assertEquals(listOf("id", "имя", "город"), headers1)
        assertEquals(2, rows1.size)
        assertEquals(listOf("1", "Иван, Петров", "Москва"), rows1[0])
        assertEquals(listOf("2", "Анна", null), rows1[1])

        val bomSemicolon = "\uFEFF\"код\";\"название\";\"цена\"\r\n10;\"Товар; №1\";199,50\r\n20;\"Кофе\";\r\n"
        val (headers2, rows2) = DataImporter.parseCsv(bomSemicolon)
        assertEquals(listOf("код", "название", "цена"), headers2)
        assertEquals(2, rows2.size)
        assertEquals(listOf("10", "Товар; №1", "199,50"), rows2[0])
        assertEquals(listOf("20", "Кофе", ""), rows2[1])
    }

    @Test
    fun parseCsvPreservesEmptyStringsQuotedNullAndEmptyRows() {
        val csv = "a,b,c\n,NULL,\"NULL\"\n,,\n\"\",hello,\n"
        val (headers, rows) = DataImporter.parseCsv(csv)
        assertEquals(listOf("a", "b", "c"), headers)
        assertEquals(3, rows.size)
        // Unquoted empty -> "", unquoted NULL -> null, quoted "NULL" -> literal "NULL"
        assertEquals(listOf("", null, "NULL"), rows[0])
        // Row of empty fields ",," must be preserved, not silently dropped
        assertEquals(listOf("", "", ""), rows[1])
        assertEquals(listOf("", "hello", ""), rows[2])
    }

    // ---- parseJsonArray & parseJsonArrayAsMaps ----

    @Test
    fun parseJsonArrayStripsBomAndParsesCyrillic() {
        val json = "\uFEFF[{\"id\":1,\"имя\":\"Алексей\",\"город\":\"Казань\"},{\"id\":2,\"имя\":\"Мария\",\"город\":null}]"
        val (headers, rows) = DataImporter.parseJsonArray(json)
        assertEquals(setOf("id", "имя", "город"), headers.toSet())
        assertEquals(3, headers.size)
        assertEquals(2, rows.size)
        assertEquals(mapOf("id" to "1", "имя" to "Алексей", "город" to "Казань"), headers.zip(rows[0]).toMap())
        assertEquals(mapOf("id" to "2", "имя" to "Мария", "город" to null), headers.zip(rows[1]).toMap())
    }

    @Test
    fun parseJsonArrayAsMapsDistinguishesAbsentKeyFromExplicitNull() {
        val json = """
            [
              {"id": 1, "name": "Alice", "note": null},
              {"id": 2, "name": "Bob"}
            ]
        """.trimIndent()
        val (headers, maps) = DataImporter.parseJsonArrayAsMaps(json)
        assertEquals(setOf("id", "name", "note"), headers.toSet())
        assertEquals(3, headers.size)
        assertEquals(2, maps.size)

        // Row 0 has explicit "note": null -> key is present with null value
        assertTrue(maps[0].containsKey("note"))
        assertEquals(null, maps[0]["note"])

        // Row 1 omits "note" -> key is absent so DB DEFAULT can apply
        assertFalse(maps[1].containsKey("note"))
        assertEquals("Bob", maps[1]["name"])
    }

    // ---- decodeTextBytes ----

    @Test
    fun decodeTextBytesHandlesUtf8Utf16AndWindows1251() {
        val text = "Привет, мир! Москва — 2026"

        // Plain UTF-8
        assertEquals(text, DataImporter.decodeTextBytes(text.toByteArray(Charsets.UTF_8)))

        // UTF-8 with BOM
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
        assertEquals(text, DataImporter.decodeTextBytes(utf8Bom))

        // UTF-16LE with BOM
        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        assertEquals(text, DataImporter.decodeTextBytes(utf16Le))

        // UTF-16BE with BOM
        val utf16Be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)
        assertEquals(text, DataImporter.decodeTextBytes(utf16Be))

        // Windows-1251 (CP1251) Cyrillic bytes
        val cp1251Text = "Привет, Москва! Таблица пользователей"
        val cp1251Bytes = cp1251Text.toByteArray(Charset.forName("windows-1251"))
        assertEquals(cp1251Text, DataImporter.decodeTextBytes(cp1251Bytes))

        // Empty
        assertEquals("", DataImporter.decodeTextBytes(ByteArray(0)))
    }
}
