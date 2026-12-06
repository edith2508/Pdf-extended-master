package com.example.domain.model

import kotlinx.serialization.Serializable

/**
 * Shared contract implemented by all Forge Studio 2.1 native editable document models
 * (RichDocumentModel, SpreadsheetWorkbook, PresentationDeck).
 */
interface EditableDocument {
    val documentId: String
    val title: String
    val sourceFilePath: String?
    val formatExtension: String
    val unsupportedElements: List<String>
    val preservedPackageEntryCount: Int
    fun contentSummary(): String
}

@Serializable
enum class EditingStudioKind(val label: String) {
    DOCUMENT("Document Studio"),
    SPREADSHEET("Spreadsheet Studio"),
    PRESENTATION("Presentation Studio"),
    IMAGE("Image Studio"),
    VIDEO("Video Studio"),
    AUDIO("Audio Studio")
}

@Serializable
data class EditingVersionSnapshot(
    val snapshotId: String,
    val label: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val summary: String = "",
    val payloadJson: String,
    val isAutoCheckpoint: Boolean = false
)

/**
 * Persistent editing session model enabling navigation survival, unsaved-change indicators,
 * version history snapshots, and crash recovery across all multi-format studios.
 */
@Serializable
data class EditingSessionRecord(
    val sessionId: String,
    val studioKind: EditingStudioKind,
    val fileCategory: ExpandedFileCategory,
    val title: String,
    val formatExtension: String,
    val sourceDocumentId: Long? = null,
    val sourceFilePath: String? = null,
    val workingPayloadJson: String,
    val hasUnsavedChanges: Boolean = false,
    val versionSnapshots: List<EditingVersionSnapshot> = emptyList(),
    val intermediateOutputPaths: List<String> = emptyList(),
    val finalOutputPaths: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Shared bounded Undo / Redo history manager for native editing studios.
 */
class UndoRedoHistory<T>(
    initialState: T,
    private val maxDepth: Int = 40
) {
    private val undoStack = ArrayDeque<T>()
    private val redoStack = ArrayDeque<T>()
    var current: T = initialState
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoDepth: Int get() = undoStack.size
    val redoDepth: Int get() = redoStack.size

    fun commit(nextState: T) {
        if (nextState == current) return
        undoStack.addLast(current)
        if (undoStack.size > maxDepth) {
            undoStack.removeFirst()
        }
        current = nextState
        redoStack.clear()
    }

    fun reset(newInitialState: T) {
        undoStack.clear()
        redoStack.clear()
        current = newInitialState
    }

    fun undo(): T? {
        if (undoStack.isEmpty()) return null
        redoStack.addLast(current)
        current = undoStack.removeLast()
        return current
    }

    fun redo(): T? {
        if (redoStack.isEmpty()) return null
        undoStack.addLast(current)
        current = redoStack.removeLast()
        return current
    }
}
