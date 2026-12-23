package com.droidbeaver.app

import com.droidbeaver.app.data.DataExporter
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.ExportFormat
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.ui.findStatementAtCursor
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Offline regression cases for build.15. Reproduce before patching.
 * When the lexer gains a dialect parameter, pass the dialect named in each test.
 */
class Build15RegressionTest {
    private fun csvRoundTrip(columns: List<String>, rows: List<List<String?>>) {
        val source = QueryResult(columns = columns, rows = rows)
        val csv = DataExporter.formatResult(source, "sample", ExportFormat.CSV)
        val (names, values) = DataImporter.parseCsv(csv)
        assertEquals(columns, names)
        assertEquals(rows, values)
    }

    @Test fun csvDistinguishesSqlNullAndText() {
        csvRoundTrip(listOf("id", "v"), listOf(
            listOf("1", null), listOf("2", ""), listOf("3", "NULL"), listOf("4", "null")
        ))
    }

    @Test fun csvSingleColumnKeepsBlankRows() {
        csvRoundTrip(listOf("v"), listOf(listOf(""), listOf("  "), listOf("ok")))
    }

    @Test fun jsonDuplicateLabelsPreserveBothValuesOrRaiseExplicitError() {
        val data = QueryResult(columns = listOf("id", "id"), rows = listOf(listOf("1", "2")))
        val text = try {
            DataExporter.formatResult(data, "joined", ExportFormat.JSON)
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("id", ignoreCase = true))
            return
        }
        val row = JSONArray(text).getJSONObject(0)
        val values = row.keys().asSequence().map { row.getString(it) }.toList()
        assertEquals(listOf("1", "2"), values.sorted())
    }

    @Test fun redisCommentHasNoExecutableCommand() {
        val text = "INCR counter\n# note"
        assertNull(findStatementAtCursor(text, text.indexOf("note"), isRedis = true))
    }

    @Test fun redisCrLfDoesNotMoveCursorToNextLine() {
        val text = "GET a\r\nGET b\r\nGET c"
        assertEquals("GET b", findStatementAtCursor(text, text.indexOf("b") + 1, isRedis = true))
    }

    @Test fun sqlServerBracketIdentifierKeepsSemicolon() {
        val text = "SELECT [a;b] FROM [t]; SELECT 2;"
        assertEquals(listOf("SELECT [a;b] FROM [t]", "SELECT 2"), DataImporter.splitSqlStatements(text))
    }

    @Test fun sqlServerTemporaryTableIsNotAComment() {
        val text = "SELECT * FROM #tmp; SELECT 2;"
        assertEquals(listOf("SELECT * FROM #tmp", "SELECT 2"), DataImporter.splitSqlStatements(text))
    }

    @Test fun postgresJsonOperatorKeepsStatementBoundary() {
        val text = "SELECT doc #>> '{a}' FROM t; SELECT 2;"
        assertEquals(listOf("SELECT doc #>> '{a}' FROM t", "SELECT 2"), DataImporter.splitSqlStatements(text))
    }

    @Test fun formatterPreservesTextThatLooksLikeAnInternalMarker() {
        val text = "SELECT '__DBVR_LIT_1__', 'ok' FROM t"
        val formatted = DataImporter.formatSqlBeautify(text)
        assertTrue(formatted, formatted.contains("'__DBVR_LIT_1__'"))
    }
}
