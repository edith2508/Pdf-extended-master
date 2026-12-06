package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        WorkspaceDocumentEntity::class,
        WorkspaceFolderEntity::class,
        ProcessingHistoryEntity::class,
        BusinessDocumentEntity::class,
        SavedProfileEntity::class,
        SavedSignatureEntity::class,
        FavoriteToolEntity::class,
        ProjectEntity::class,
        ProjectFileCrossRefEntity::class,
        ProjectAssetRelationEntity::class,
        ProjectTaskEntity::class,
        WorkflowPresetEntity::class,
        WorkflowRunHistoryEntity::class,
        WorkflowCheckpointEntity::class
    ],
    version = 5,
    exportSchema = true
)
abstract class PdfMasterDatabase : RoomDatabase() {
    abstract fun documentDao(): WorkspaceDocumentDao
    abstract fun folderDao(): WorkspaceFolderDao
    abstract fun historyDao(): ProcessingHistoryDao
    abstract fun businessDocDao(): BusinessDocumentDao
    abstract fun profileDao(): SavedProfileDao
    abstract fun signatureDao(): SavedSignatureDao
    abstract fun favoriteToolDao(): FavoriteToolDao
    abstract fun projectDao(): ProjectDao
    abstract fun workflowPresetDao(): WorkflowPresetDao
    abstract fun workflowRunDao(): WorkflowRunDao
    abstract fun workflowCheckpointDao(): WorkflowCheckpointDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE workspace_documents ADD COLUMN mediaCategory TEXT NOT NULL DEFAULT 'PDF'")
                db.execSQL("ALTER TABLE workspace_documents ADD COLUMN tagsCsv TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE workspace_documents ADD COLUMN sha256 TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE workspace_documents ADD COLUMN isTrashed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE workspace_documents ADD COLUMN trashedAt INTEGER")
                db.execSQL("ALTER TABLE workspace_documents ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE workspace_documents ADD COLUMN widthPx INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE workspace_documents ADD COLUMN heightPx INTEGER NOT NULL DEFAULT 0")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS projects (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        description TEXT NOT NULL,
                        notes TEXT NOT NULL,
                        colorHex TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS project_files (
                        projectId INTEGER NOT NULL,
                        documentId INTEGER NOT NULL,
                        addedAt INTEGER NOT NULL,
                        PRIMARY KEY(projectId, documentId)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workflow_presets (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        description TEXT NOT NULL,
                        inputCategory TEXT NOT NULL,
                        stepsJson TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE projects ADD COLUMN projectType TEXT NOT NULL DEFAULT 'GENERAL'")
                db.execSQL("ALTER TABLE projects ADD COLUMN status TEXT NOT NULL DEFAULT 'ACTIVE'")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS project_asset_relations (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        projectId INTEGER NOT NULL,
                        sourceDocumentId INTEGER NOT NULL,
                        targetDocumentId INTEGER NOT NULL,
                        relationType TEXT NOT NULL,
                        toolId TEXT NOT NULL,
                        summary TEXT NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS project_tasks (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        projectId INTEGER NOT NULL,
                        title TEXT NOT NULL,
                        isCompleted INTEGER NOT NULL,
                        linkedDocumentId INTEGER,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workflow_runs (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        presetId INTEGER,
                        presetName TEXT NOT NULL,
                        projectId INTEGER,
                        inputFilePath TEXT NOT NULL,
                        lastValidFilePath TEXT,
                        finalOutputPath TEXT,
                        stepsJson TEXT NOT NULL,
                        completedStepCount INTEGER NOT NULL,
                        totalStepCount INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        summary TEXT NOT NULL,
                        errorMessage TEXT,
                        startedAt INTEGER NOT NULL,
                        completedAt INTEGER
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workflow_checkpoints (
                        executionId TEXT NOT NULL,
                        presetId INTEGER,
                        presetName TEXT NOT NULL,
                        projectId INTEGER,
                        definitionVersionHash TEXT NOT NULL,
                        immutableStepsJson TEXT NOT NULL,
                        inputCategory TEXT NOT NULL,
                        originalInputPath TEXT NOT NULL,
                        originalInputName TEXT NOT NULL,
                        originalInputSha256 TEXT NOT NULL,
                        currentCategory TEXT NOT NULL,
                        lastValidFilePath TEXT NOT NULL,
                        lastValidFileSha256 TEXT NOT NULL,
                        nextStepIndex INTEGER NOT NULL,
                        totalStepCount INTEGER NOT NULL,
                        completedStepIndexesCsv TEXT NOT NULL,
                        stepLogsJson TEXT NOT NULL,
                        completedSummariesJson TEXT NOT NULL,
                        validationSummary TEXT NOT NULL,
                        errorPolicy TEXT NOT NULL,
                        status TEXT NOT NULL,
                        errorReason TEXT,
                        retryCount INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        PRIMARY KEY(executionId)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_project_asset_relations_projectId ON project_asset_relations (projectId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_project_tasks_projectId ON project_tasks (projectId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workflow_runs_projectId ON workflow_runs (projectId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workflow_checkpoints_status ON workflow_checkpoints (status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workflow_checkpoints_projectId ON workflow_checkpoints (projectId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workflow_checkpoints_updatedAt ON workflow_checkpoints (updatedAt)")
            }
        }

        @Volatile
        private var INSTANCE: PdfMasterDatabase? = null

        fun getInstance(context: Context): PdfMasterDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PdfMasterDatabase::class.java,
                    "pdf_master_local.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

