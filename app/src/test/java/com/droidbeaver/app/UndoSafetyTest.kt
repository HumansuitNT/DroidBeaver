package com.droidbeaver.app

import com.droidbeaver.app.model.TableUndoSafety
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoSafetyTest {

    @Test
    fun defaultTableUndoSafetyIsSafeForDeleteAndUpdate() {
        val safety = TableUndoSafety()
        assertTrue(safety.hasPrimaryKey)
        assertFalse(safety.hasCascadeDeleteOrTriggers)
        assertFalse(safety.hasGeneratedOrAutoIncrement)
        assertFalse(safety.hasBlobColumns)
        assertTrue(safety.warnings.isEmpty())
        assertTrue(safety.isSafeForDeleteUndo)
        assertTrue(safety.isSafeForUpdateUndo)
    }

    @Test
    fun missingPrimaryKeyBlocksBothDeleteAndUpdateUndo() {
        val safety = TableUndoSafety(
            hasPrimaryKey = false,
            warnings = listOf("Отсутствует первичный ключ (PRIMARY KEY).")
        )
        assertFalse(safety.isSafeForDeleteUndo)
        assertFalse(safety.isSafeForUpdateUndo)
        assertEquals(1, safety.warnings.size)
    }

    @Test
    fun cascadeOrTriggersBlocksDeleteUndoOnly() {
        val safety = TableUndoSafety(
            hasPrimaryKey = true,
            hasCascadeDeleteOrTriggers = true,
            warnings = listOf("Таблица содержит триггеры — откат (Undo) может быть неполным.")
        )
        assertFalse(safety.isSafeForDeleteUndo)
        assertTrue(safety.isSafeForUpdateUndo)
    }

    @Test
    fun blobColumnsBlockBothDeleteAndUpdateUndo() {
        val safety = TableUndoSafety(
            hasPrimaryKey = true,
            hasBlobColumns = true,
            warnings = listOf("Таблица содержит BLOB/бинарные колонки (не восстанавливаются при Undo).")
        )
        assertFalse(safety.isSafeForDeleteUndo)
        assertFalse(safety.isSafeForUpdateUndo)
    }

    @Test
    fun generatedOrIdentityColumnBlocksReverseInsertDeleteUndo() {
        val safety = TableUndoSafety(
            hasPrimaryKey = true,
            hasGeneratedOrAutoIncrement = true,
            warnings = listOf("Таблица содержит GENERATED / IDENTITY / AUTO_INCREMENT колонки.")
        )
        assertTrue(safety.hasGeneratedOrAutoIncrement)
        assertFalse(safety.isSafeForDeleteUndo)
        assertTrue(safety.isSafeForUpdateUndo)
        assertEquals(1, safety.warnings.size)
    }

    @Test
    fun combinedHazardsBlockUndoAndPreserveAllFlags() {
        val safety = TableUndoSafety(
            hasPrimaryKey = false,
            hasCascadeDeleteOrTriggers = true,
            hasGeneratedOrAutoIncrement = true,
            hasBlobColumns = true,
            warnings = listOf("no pk", "cascade", "generated", "blob")
        )
        assertFalse(safety.hasPrimaryKey)
        assertTrue(safety.hasCascadeDeleteOrTriggers)
        assertTrue(safety.hasGeneratedOrAutoIncrement)
        assertTrue(safety.hasBlobColumns)
        assertFalse(safety.isSafeForDeleteUndo)
        assertFalse(safety.isSafeForUpdateUndo)
        assertEquals(4, safety.warnings.size)
    }
}
