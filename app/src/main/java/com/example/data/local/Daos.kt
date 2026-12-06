package com.example.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkspaceDocumentDao {
    @Query("SELECT * FROM workspace_documents WHERE isTrashed = 0 ORDER BY lastOpenedAt DESC")
    fun observeAllDocuments(): Flow<List<WorkspaceDocumentEntity>>

    @Query("SELECT * FROM workspace_documents WHERE isTrashed = 1 ORDER BY trashedAt DESC")
    fun observeTrashedDocuments(): Flow<List<WorkspaceDocumentEntity>>

    @Query("SELECT * FROM workspace_documents WHERE isTrashed = 0 ORDER BY lastOpenedAt DESC LIMIT :limit")
    fun observeRecentDocuments(limit: Int = 16): Flow<List<WorkspaceDocumentEntity>>

    @Query("SELECT * FROM workspace_documents WHERE isTrashed = 0 AND isFavorite = 1 ORDER BY modifiedAt DESC")
    fun observeFavoriteDocuments(): Flow<List<WorkspaceDocumentEntity>>

    @Query("SELECT * FROM workspace_documents WHERE isTrashed = 0")
    suspend fun getAllActiveSnapshot(): List<WorkspaceDocumentEntity>

    @Query("SELECT * FROM workspace_documents WHERE isTrashed = 1")
    suspend fun getTrashedSnapshot(): List<WorkspaceDocumentEntity>

    @Query("SELECT * FROM workspace_documents WHERE id = :id")
    suspend fun getById(id: Long): WorkspaceDocumentEntity?

    @Query("SELECT * FROM workspace_documents WHERE filePath = :path LIMIT 1")
    suspend fun getByPath(path: String): WorkspaceDocumentEntity?

    @Query("SELECT * FROM workspace_documents WHERE isTrashed = 0 AND sha256 = :sha256 AND sha256 != '' LIMIT 1")
    suspend fun findBySha256(sha256: String): WorkspaceDocumentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(doc: WorkspaceDocumentEntity): Long

    @Update
    suspend fun update(doc: WorkspaceDocumentEntity)

    @Query("UPDATE workspace_documents SET isFavorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean)

    @Query("UPDATE workspace_documents SET folderId = :folderId WHERE id = :id")
    suspend fun moveToFolder(id: Long, folderId: Long?)

    @Query("UPDATE workspace_documents SET tagsCsv = :tagsCsv, modifiedAt = :modifiedAt WHERE id = :id")
    suspend fun updateTags(id: Long, tagsCsv: String, modifiedAt: Long = System.currentTimeMillis())

    @Query("UPDATE workspace_documents SET isTrashed = 1, trashedAt = :trashedAt WHERE id = :id")
    suspend fun moveToTrash(id: Long, trashedAt: Long = System.currentTimeMillis())

    @Query("UPDATE workspace_documents SET isTrashed = 0, trashedAt = NULL WHERE id = :id")
    suspend fun restoreFromTrash(id: Long)

    @Query("UPDATE workspace_documents SET lastReadPage = :page, lastZoomScale = :zoom, lastOpenedAt = :openedAt WHERE id = :id")
    suspend fun updateReadingPosition(id: Long, page: Int, zoom: Float, openedAt: Long = System.currentTimeMillis())

    @Query("UPDATE workspace_documents SET lastOpenedAt = :openedAt WHERE id = :id")
    suspend fun touchLastOpened(id: Long, openedAt: Long = System.currentTimeMillis())

    @Query("UPDATE workspace_documents SET bookmarkedPagesCsv = :csv WHERE id = :id")
    suspend fun updateBookmarks(id: Long, csv: String)

    @Query("DELETE FROM workspace_documents WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM workspace_documents WHERE isTrashed = 1")
    suspend fun deleteAllTrashed()

    @Query("DELETE FROM workspace_documents")
    suspend fun clearAll()
}

@Dao
interface WorkspaceFolderDao {
    @Query("SELECT * FROM workspace_folders ORDER BY name ASC")
    fun observeFolders(): Flow<List<WorkspaceFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(folder: WorkspaceFolderEntity): Long

    @Query("UPDATE workspace_folders SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM workspace_folders WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface ProcessingHistoryDao {
    @Query("SELECT * FROM processing_history ORDER BY timestamp DESC LIMIT 150")
    fun observeHistory(): Flow<List<ProcessingHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: ProcessingHistoryEntity): Long

    @Query("DELETE FROM processing_history")
    suspend fun clearAll()
}

@Dao
interface BusinessDocumentDao {
    @Query("SELECT * FROM business_documents ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<BusinessDocumentEntity>>

    @Query("SELECT * FROM business_documents WHERE docType = :docType ORDER BY updatedAt DESC")
    fun observeByType(docType: String): Flow<List<BusinessDocumentEntity>>

    @Query("SELECT * FROM business_documents WHERE id = :id")
    suspend fun getById(id: Long): BusinessDocumentEntity?

    @Query("SELECT * FROM business_documents")
    suspend fun getAllSnapshot(): List<BusinessDocumentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(doc: BusinessDocumentEntity): Long

    @Query("DELETE FROM business_documents WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface SavedProfileDao {
    @Query("SELECT * FROM saved_profiles WHERE role = :role ORDER BY name ASC")
    fun observeByRole(role: String): Flow<List<SavedProfileEntity>>

    @Query("SELECT * FROM saved_profiles")
    suspend fun getAllSnapshot(): List<SavedProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: SavedProfileEntity): Long

    @Query("DELETE FROM saved_profiles WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface SavedSignatureDao {
    @Query("SELECT * FROM saved_signatures ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<SavedSignatureEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(sig: SavedSignatureEntity): Long

    @Query("DELETE FROM saved_signatures WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface FavoriteToolDao {
    @Query("SELECT toolId FROM favorite_tools ORDER BY addedAt ASC")
    fun observeFavoriteToolIds(): Flow<List<String>>

    @Query("SELECT toolId FROM favorite_tools")
    suspend fun getFavoriteToolIdsSnapshot(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addFavorite(item: FavoriteToolEntity)

    @Query("DELETE FROM favorite_tools WHERE toolId = :toolId")
    suspend fun removeFavorite(toolId: String)
}

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun observeAllProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :id")
    fun observeProject(id: Long): Flow<ProjectEntity?>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun getById(id: Long): ProjectEntity?

    @Query("SELECT * FROM projects")
    suspend fun getAllSnapshot(): List<ProjectEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(project: ProjectEntity): Long

    @Query("UPDATE projects SET name = :name, description = :description, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateMeta(id: Long, name: String, description: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE projects SET projectType = :projectType, status = :status, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateClassification(id: Long, projectType: String, status: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE projects SET notes = :notes, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateNotes(id: Long, notes: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE projects SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touch(id: Long, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addFileLink(link: ProjectFileCrossRefEntity)

    @Query("DELETE FROM project_files WHERE projectId = :projectId AND documentId = :documentId")
    suspend fun removeFileLink(projectId: Long, documentId: Long)

    @Query("DELETE FROM project_files WHERE projectId = :projectId")
    suspend fun clearProjectLinks(projectId: Long)

    @Query("DELETE FROM project_files WHERE documentId = :documentId")
    suspend fun clearDocumentLinks(documentId: Long)

    @Query(
        """
        SELECT d.* FROM workspace_documents d
        INNER JOIN project_files pf ON d.id = pf.documentId
        WHERE pf.projectId = :projectId AND d.isTrashed = 0
        ORDER BY pf.addedAt DESC
        """
    )
    fun observeProjectFiles(projectId: Long): Flow<List<WorkspaceDocumentEntity>>

    @Query("SELECT * FROM project_files")
    fun observeAllLinks(): Flow<List<ProjectFileCrossRefEntity>>

    // Asset lineage relations
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAssetRelation(relation: ProjectAssetRelationEntity): Long

    @Query("SELECT * FROM project_asset_relations WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeProjectAssetRelations(projectId: Long): Flow<List<ProjectAssetRelationEntity>>

    @Query("SELECT * FROM project_asset_relations WHERE projectId = :projectId ORDER BY createdAt DESC")
    suspend fun getProjectAssetRelationsSnapshot(projectId: Long): List<ProjectAssetRelationEntity>

    @Query("DELETE FROM project_asset_relations WHERE projectId = :projectId")
    suspend fun clearProjectAssetRelations(projectId: Long)

    // Project checklist tasks
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: ProjectTaskEntity): Long

    @Query("SELECT * FROM project_tasks WHERE projectId = :projectId ORDER BY isCompleted ASC, createdAt DESC")
    fun observeProjectTasks(projectId: Long): Flow<List<ProjectTaskEntity>>

    @Query("SELECT * FROM project_tasks WHERE isCompleted = 0 ORDER BY updatedAt DESC, createdAt DESC LIMIT 12")
    fun observePendingTasks(): Flow<List<ProjectTaskEntity>>

    @Query("SELECT * FROM project_tasks WHERE projectId = :projectId ORDER BY isCompleted ASC, createdAt DESC")
    suspend fun getProjectTasksSnapshot(projectId: Long): List<ProjectTaskEntity>

    @Query("UPDATE project_tasks SET isCompleted = :completed, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun setTaskCompleted(taskId: Long, completed: Boolean, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM project_tasks WHERE id = :taskId")
    suspend fun deleteTask(taskId: Long)

    @Query("DELETE FROM project_tasks WHERE projectId = :projectId")
    suspend fun clearProjectTasks(projectId: Long)
}

@Dao
interface WorkflowPresetDao {
    @Query("SELECT * FROM workflow_presets ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<WorkflowPresetEntity>>

    @Query("SELECT * FROM workflow_presets")
    suspend fun getAllSnapshot(): List<WorkflowPresetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(preset: WorkflowPresetEntity): Long

    @Query("DELETE FROM workflow_presets WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface WorkflowRunDao {
    @Query("SELECT * FROM workflow_runs ORDER BY startedAt DESC LIMIT 100")
    fun observeAllRuns(): Flow<List<WorkflowRunHistoryEntity>>

    @Query("SELECT * FROM workflow_runs WHERE projectId = :projectId ORDER BY startedAt DESC")
    fun observeProjectRuns(projectId: Long): Flow<List<WorkflowRunHistoryEntity>>

    @Query("SELECT * FROM workflow_runs WHERE status IN ('FAILED', 'INTERRUPTED', 'PAUSED') ORDER BY startedAt DESC")
    fun observeRecoverableRuns(): Flow<List<WorkflowRunHistoryEntity>>

    @Query("SELECT * FROM workflow_runs WHERE id = :runId")
    suspend fun getById(runId: Long): WorkflowRunHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(run: WorkflowRunHistoryEntity): Long

    @Query("UPDATE workflow_runs SET projectId = NULL WHERE projectId = :projectId")
    suspend fun detachProject(projectId: Long)

    @Query("DELETE FROM workflow_runs WHERE id = :runId")
    suspend fun deleteById(runId: Long)
}

@Dao
interface WorkflowCheckpointDao {
    @Query("SELECT * FROM workflow_checkpoints ORDER BY updatedAt DESC LIMIT 100")
    fun observeAllCheckpoints(): Flow<List<WorkflowCheckpointEntity>>

    @Query("SELECT * FROM workflow_checkpoints WHERE status IN ('RUNNING', 'PAUSED', 'INTERRUPTED', 'FAILED', 'CANCELLED') ORDER BY updatedAt DESC")
    fun observeRecoverableCheckpoints(): Flow<List<WorkflowCheckpointEntity>>

    @Query("SELECT * FROM workflow_checkpoints WHERE projectId = :projectId ORDER BY updatedAt DESC")
    fun observeProjectCheckpoints(projectId: Long): Flow<List<WorkflowCheckpointEntity>>

    @Query("SELECT * FROM workflow_checkpoints WHERE executionId = :executionId LIMIT 1")
    suspend fun getByExecutionId(executionId: String): WorkflowCheckpointEntity?

    @Query("SELECT * FROM workflow_checkpoints ORDER BY updatedAt DESC")
    suspend fun getAllSnapshot(): List<WorkflowCheckpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(checkpoint: WorkflowCheckpointEntity)

    @Query("UPDATE workflow_checkpoints SET status = 'INTERRUPTED', errorReason = COALESCE(errorReason, 'Process terminated before completion.'), updatedAt = :updatedAt WHERE status = 'RUNNING'")
    suspend fun markRunningAsInterrupted(updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE workflow_checkpoints SET projectId = NULL WHERE projectId = :projectId")
    suspend fun detachProject(projectId: Long)

    @Query("DELETE FROM workflow_checkpoints WHERE executionId = :executionId")
    suspend fun deleteByExecutionId(executionId: String)
}


