package com.droidbeaver.app

import com.droidbeaver.app.model.TableUndoSafety
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoSafetyTest {

    @Test
    fun defaultTableUndoSafetyIsEnabledWithNoWarnings() {
        val safety = TableUndoSafety()
        assertTrue(safety.isUndoEnabled)
        assertFalse(safety.hasWarnings)
        assertTrue(safety.hasPrimaryKey)
        assertFalse(safety.hasCascadeDeleteOrTriggers)
        assertFalse(safety.hasGeneratedOrAutoIncrement)
        assertFalse(safety.hasBlobColumns)
        assertTrue(safety.warnings.isEmpty())
        assertTrue(safety.isSafeForDeleteUndo)
        assertTrue(safety.isSafeForUpdateUndo)
    }

    @Test
    fun missingPrimaryKeyKeepsUndoEnabledWithInformationalWarning() {
        val safety = TableUndoSafety(
            hasPrimaryKey = false,
            warnings = listOf("Отсутствует первичный ключ (PRIMARY KEY)")
        )
        assertTrue(safety.isUndoEnabled)
        assertTrue(safety.hasWarnings)
        assertFalse(safety.isSafeForDeleteUndo)
        assertFalse(safety.isSafeForUpdateUndo)
        assertEquals(1, safety.warnings.size)
    }

    @Test
    fun cascadeOrTriggersKeepsUndoEnabledAndTracksCaveat() {
        val safety = TableUndoSafety(
            hasPrimaryKey = true,
            hasCascadeDeleteOrTriggers = true,
            warnings = listOf("Таблица содержит триггеры — откат (Undo) может быть неполным")
        )
        assertTrue(safety.isUndoEnabled)
        assertTrue(safety.hasWarnings)
        assertFalse(safety.isSafeForDeleteUndo)
        assertTrue(safety.isSafeForUpdateUndo)
    }

    @Test
    fun blobColumnsKeepUndoEnabledAndTrackCaveat() {
        val safety = TableUndoSafety(
            hasPrimaryKey = true,
            hasBlobColumns = true,
            warnings = listOf("Таблица содержит BLOB/бинарные колонки (не восстанавливаются при Undo)")
        )
        assertTrue(safety.isUndoEnabled)
        assertTrue(safety.hasWarnings)
        assertFalse(safety.isSafeForDeleteUndo)
        assertFalse(safety.isSafeForUpdateUndo)
    }

    @Test
    fun generatedOrIdentityColumnKeepsUndoEnabledAndTracksCaveat() {
        val safety = TableUndoSafety(
            hasPrimaryKey = true,
            hasGeneratedOrAutoIncrement = true,
            warnings = listOf("Таблица содержит GENERATED / IDENTITY / AUTO_INCREMENT колонки")
        )
        assertTrue(safety.isUndoEnabled)
        assertTrue(safety.hasWarnings)
        assertTrue(safety.hasGeneratedOrAutoIncrement)
        assertFalse(safety.isSafeForDeleteUndo)
        assertTrue(safety.isSafeForUpdateUndo)
        assertEquals(1, safety.warnings.size)
    }

    @Test
    fun combinedHazardsKeepUndoEnabledAndPreserveAllFlags() {
        val safety = TableUndoSafety(
            hasPrimaryKey = false,
            hasCascadeDeleteOrTriggers = true,
            hasGeneratedOrAutoIncrement = true,
            hasBlobColumns = true,
            warnings = listOf("no pk", "cascade", "generated", "blob")
        )
        assertTrue(safety.isUndoEnabled)
        assertTrue(safety.hasWarnings)
        assertFalse(safety.hasPrimaryKey)
        assertTrue(safety.hasCascadeDeleteOrTriggers)
        assertTrue(safety.hasGeneratedOrAutoIncrement)
        assertTrue(safety.hasBlobColumns)
        assertFalse(safety.isSafeForDeleteUndo)
        assertFalse(safety.isSafeForUpdateUndo)
        assertEquals(4, safety.warnings.size)
    }
}
