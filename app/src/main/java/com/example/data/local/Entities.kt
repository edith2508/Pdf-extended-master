package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Entity(tableName = "workspace_documents")
data class WorkspaceDocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val filePath: String,
    val folderId: Long? = null,
    val mimeType: String = "application/pdf",
    val sizeBytes: Long = 0L,
    val pageCount: Int = 0,
    val isFavorite: Boolean = false,
    val isEncrypted: Boolean = false,
    val isSigned: Boolean = false,
    val lastOpenedAt: Long = System.currentTimeMillis(),
    val createdAt: Long = System.currentTimeMillis(),
    val modifiedAt: Long = System.currentTimeMillis(),
    val lastReadPage: Int = 0,
    val lastZoomScale: Float = 1.0f,
    val bookmarkedPagesCsv: String = "",
    val sourceTool: String = "IMPORT",
    // v2 multi-category studio columns
    val mediaCategory: String = "PDF", // PDF, IMAGE, VIDEO, AUDIO, DOCUMENT, ARCHIVE, OTHER
    val tagsCsv: String = "",
    val sha256: String = "",
    val isTrashed: Boolean = false,
    val trashedAt: Long? = null,
    val durationMs: Long = 0L,
    val widthPx: Int = 0,
    val heightPx: Int = 0
)

@Entity(tableName = "workspace_folders")
data class WorkspaceFolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val colorHex: String = "#243B53",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "processing_history")
data class ProcessingHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val toolId: String,
    val toolTitle: String,
    val inputFileName: String,
    val outputFilePath: String?,
    val status: String, // COMPLETED, FAILED, CANCELLED, INTERRUPTED
    val summary: String,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "business_documents")
data class BusinessDocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val docType: String, // INVOICE, RECEIPT, QUOTE
    val documentNumber: String,
    val customerName: String,
    val totalFormatted: String,
    val jsonPayload: String,
    val exportedPdfPath: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "saved_profiles")
data class SavedProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String, // BUSINESS or CUSTOMER
    val name: String,
    val address: String = "",
    val email: String = "",
    val phone: String = "",
    val taxId: String = "",
    val logoPath: String? = null
)

@Entity(tableName = "saved_signatures")
data class SavedSignatureEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val imagePath: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "favorite_tools")
data class FavoriteToolEntity(
    @PrimaryKey val toolId: String,
    val addedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val notes: String = "",
    val colorHex: String = "#E05A2B",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    // v3 Project Intelligence columns
    val projectType: String = "GENERAL", // GENERAL, DOCUMENT, MEDIA, REPORT, ARCHIVE
    val status: String = "ACTIVE" // ACTIVE, IN_REVIEW, COMPLETED, ARCHIVED
)

@Entity(
    tableName = "project_files",
    primaryKeys = ["projectId", "documentId"]
)
data class ProjectFileCrossRefEntity(
    val projectId: Long,
    val documentId: Long,
    val addedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(
    tableName = "project_asset_relations",
    indices = [Index(value = ["projectId"], name = "index_project_asset_relations_projectId")]
)
data class ProjectAssetRelationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: Long,
    val sourceDocumentId: Long,
    val targetDocumentId: Long,
    val relationType: String = "DERIVED_FROM", // DERIVED_FROM, EXPORTED_FROM, EXTRACTED_FROM, WORKFLOW_OUTPUT
    val toolId: String = "",
    val summary: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(
    tableName = "project_tasks",
    indices = [Index(value = ["projectId"], name = "index_project_tasks_projectId")]
)
data class ProjectTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: Long,
    val title: String,
    val isCompleted: Boolean = false,
    val linkedDocumentId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "workflow_presets")
data class WorkflowPresetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val inputCategory: String = "PDF", // PDF, IMAGE, DOCUMENT, SPREADSHEET, PRESENTATION, VIDEO, AUDIO
    val stepsJson: String = "[]",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(
    tableName = "workflow_runs",
    indices = [Index(value = ["projectId"], name = "index_workflow_runs_projectId")]
)
data class WorkflowRunHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val presetId: Long? = null,
    val presetName: String,
    val projectId: Long? = null,
    val inputFilePath: String,
    val lastValidFilePath: String? = null,
    val finalOutputPath: String? = null,
    val stepsJson: String = "[]",
    val completedStepCount: Int = 0,
    val totalStepCount: Int = 0,
    val status: String = "COMPLETED", // RUNNING, COMPLETED, FAILED, CANCELLED, PAUSED
    val summary: String = "",
    val errorMessage: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

@Serializable
@Entity(
    tableName = "workflow_checkpoints",
    indices = [
        Index(value = ["status"], name = "index_workflow_checkpoints_status"),
        Index(value = ["projectId"], name = "index_workflow_checkpoints_projectId"),
        Index(value = ["updatedAt"], name = "index_workflow_checkpoints_updatedAt")
    ]
)
data class WorkflowCheckpointEntity(
    @PrimaryKey val executionId: String,
    val presetId: Long? = null,
    val presetName: String,
    val projectId: Long? = null,
    val definitionVersionHash: String,
    val immutableStepsJson: String,
    val inputCategory: String,
    val originalInputPath: String,
    val originalInputName: String,
    val originalInputSha256: String = "",
    val currentCategory: String,
    val lastValidFilePath: String,
    val lastValidFileSha256: String = "",
    val nextStepIndex: Int = 0,
    val totalStepCount: Int = 0,
    val completedStepIndexesCsv: String = "",
    val stepLogsJson: String = "[]",
    val completedSummariesJson: String = "[]",
    val validationSummary: String = "",
    val errorPolicy: String = "STOP_ON_ERROR",
    val status: String = "RUNNING", // RUNNING, PAUSED, INTERRUPTED, FAILED, COMPLETED, CANCELLED
    val errorReason: String? = null,
    val retryCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)


