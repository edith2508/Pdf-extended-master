package com.example.data.local

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.example.domain.model.PdfToolId
import com.example.domain.model.StudioMediaCategory
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

@Serializable
data class WorkspaceBackupPayload(
    val version: Int = 2,
    val exportedAt: Long = System.currentTimeMillis(),
    val settings: AppSettings,
    val favoriteToolIds: List<String>,
    val profiles: List<SavedProfileEntity>,
    val businessDocumentsJson: List<BusinessDocBackupItem>,
    val projects: List<ProjectEntity> = emptyList(),
    val workflowPresets: List<WorkflowPresetEntity> = emptyList()
)

@Serializable
data class BusinessDocBackupItem(
    val docType: String,
    val documentNumber: String,
    val customerName: String,
    val totalFormatted: String,
    val jsonPayload: String
)

data class StorageUsageInfo(
    val documentsBytes: Long,
    val exportsBytes: Long,
    val scansBytes: Long,
    val mediaBytes: Long,
    val archivesBytes: Long,
    val tempCacheBytes: Long,
    val documentFileCount: Int
) {
    val totalBytes: Long get() = documentsBytes + exportsBytes + scansBytes + mediaBytes + archivesBytes + tempCacheBytes
}

data class DuplicateFileGroup(
    val sha256: String,
    val sizeBytes: Long,
    val files: List<WorkspaceDocumentEntity>
)

enum class ProjectAssetHealthStatus(val label: String) {
    HEALTHY("Healthy"),
    MODIFIED_ON_DISK("Modified"),
    MISSING_FILE("Missing"),
    EMPTY_FILE("Empty")
}

data class ProjectAssetHealthEntry(
    val document: WorkspaceDocumentEntity,
    val status: ProjectAssetHealthStatus,
    val detail: String
)

class WorkspaceRepository(
    private val context: Context,
    private val db: PdfMasterDatabase,
    private val settingsStore: SettingsStore
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    val documentsDir: File get() = File(context.filesDir, "documents").apply { mkdirs() }
    val exportsDir: File get() = File(context.filesDir, "exports").apply { mkdirs() }
    val scansDir: File get() = File(context.filesDir, "scans").apply { mkdirs() }
    val mediaDir: File get() = File(context.filesDir, "media").apply { mkdirs() }
    val archivesDir: File get() = File(context.filesDir, "archives").apply { mkdirs() }
    val signaturesDir: File get() = File(context.filesDir, "signatures").apply { mkdirs() }
    val checkpointsDir: File get() = File(context.filesDir, "workflow_checkpoints").apply { mkdirs() }
    val tempDir: File get() = File(context.cacheDir, "temp").apply { mkdirs() }

    val allDocuments: Flow<List<WorkspaceDocumentEntity>> = db.documentDao().observeAllDocuments()
    val trashedDocuments: Flow<List<WorkspaceDocumentEntity>> = db.documentDao().observeTrashedDocuments()
    val recentDocuments: Flow<List<WorkspaceDocumentEntity>> = db.documentDao().observeRecentDocuments()
    val favoriteDocuments: Flow<List<WorkspaceDocumentEntity>> = db.documentDao().observeFavoriteDocuments()
    val folders: Flow<List<WorkspaceFolderEntity>> = db.folderDao().observeFolders()
    val history: Flow<List<ProcessingHistoryEntity>> = db.historyDao().observeHistory()
    val favoriteToolIds: Flow<List<String>> = db.favoriteToolDao().observeFavoriteToolIds()
    val savedSignatures: Flow<List<SavedSignatureEntity>> = db.signatureDao().observeAll()
    val allBusinessDocs: Flow<List<BusinessDocumentEntity>> = db.businessDocDao().observeAll()
    val allProjects: Flow<List<ProjectEntity>> = db.projectDao().observeAllProjects()
    val allProjectLinks: Flow<List<ProjectFileCrossRefEntity>> = db.projectDao().observeAllLinks()
    val pendingProjectTasks: Flow<List<ProjectTaskEntity>> = db.projectDao().observePendingTasks()
    val workflowPresets: Flow<List<WorkflowPresetEntity>> = db.workflowPresetDao().observeAll()
    val workflowRuns: Flow<List<WorkflowRunHistoryEntity>> = db.workflowRunDao().observeAllRuns()
    val recoverableWorkflowRuns: Flow<List<WorkflowRunHistoryEntity>> = db.workflowRunDao().observeRecoverableRuns()
    val workflowCheckpoints: Flow<List<WorkflowCheckpointEntity>> = db.workflowCheckpointDao().observeAllCheckpoints()
    val recoverableWorkflowCheckpoints: Flow<List<WorkflowCheckpointEntity>> = db.workflowCheckpointDao().observeRecoverableCheckpoints()

    fun observeBusinessDocs(docType: String): Flow<List<BusinessDocumentEntity>> =
        db.businessDocDao().observeByType(docType)

    fun observeProfiles(role: String): Flow<List<SavedProfileEntity>> =
        db.profileDao().observeByRole(role)

    fun observeProject(projectId: Long): Flow<ProjectEntity?> =
        db.projectDao().observeProject(projectId)

    fun observeProjectFiles(projectId: Long): Flow<List<WorkspaceDocumentEntity>> =
        db.projectDao().observeProjectFiles(projectId)

    fun observeProjectAssetRelations(projectId: Long): Flow<List<ProjectAssetRelationEntity>> =
        db.projectDao().observeProjectAssetRelations(projectId)

    fun observeProjectTasks(projectId: Long): Flow<List<ProjectTaskEntity>> =
        db.projectDao().observeProjectTasks(projectId)

    fun observeProjectWorkflowRuns(projectId: Long): Flow<List<WorkflowRunHistoryEntity>> =
        db.workflowRunDao().observeProjectRuns(projectId)

    fun observeProjectWorkflowCheckpoints(projectId: Long): Flow<List<WorkflowCheckpointEntity>> =
        db.workflowCheckpointDao().observeProjectCheckpoints(projectId)

    suspend fun getProjectById(projectId: Long): ProjectEntity? =
        db.projectDao().getById(projectId)

    suspend fun ensureDefaultFavoriteTools() {
        val current = db.favoriteToolDao().getFavoriteToolIdsSnapshot()
        if (current.isEmpty()) {
            listOf(
                PdfToolId.READ_PDF,
                PdfToolId.EDIT_PDF,
                PdfToolId.MERGE_PDF,
                PdfToolId.COMPRESS_PDF,
                PdfToolId.SIGN_PDF,
                PdfToolId.INVOICE
            ).forEach {
                db.favoriteToolDao().addFavorite(FavoriteToolEntity(it.name))
            }
        }
    }

    suspend fun toggleFavoriteTool(toolId: PdfToolId) {
        val existing = db.favoriteToolDao().getFavoriteToolIdsSnapshot()
        if (existing.contains(toolId.name)) {
            db.favoriteToolDao().removeFavorite(toolId.name)
        } else {
            db.favoriteToolDao().addFavorite(FavoriteToolEntity(toolId.name))
        }
    }

    fun directoryForCategory(category: StudioMediaCategory): File = when (category) {
        StudioMediaCategory.IMAGE, StudioMediaCategory.VIDEO, StudioMediaCategory.AUDIO -> mediaDir
        StudioMediaCategory.ARCHIVE -> archivesDir
        else -> documentsDir
    }

    fun uniqueOutputFile(baseName: String, extension: String = "pdf", directory: File = documentsDir): File {
        val sanitized = baseName
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .ifBlank { "File_${System.currentTimeMillis()}" }
            .removeSuffix(".$extension")
        var candidate = File(directory, "$sanitized.$extension")
        var index = 1
        while (candidate.exists()) {
            candidate = File(directory, "${sanitized}_$index.$extension")
            index++
        }
        return candidate
    }

    fun createTempFile(prefix: String, ext: String = "pdf"): File =
        File(tempDir, "${prefix}_${System.currentTimeMillis()}_${(1000..9999).random()}.$ext")

    fun computeSha256(file: File): String {
        if (!file.exists() || !file.isFile) return ""
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        FileInputStream(file).use { input ->
            var read = input.read(buffer)
            while (read > 0) {
                digest.update(buffer, 0, read)
                read = input.read(buffer)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun importUriToWorkspace(
        uri: Uri,
        folderId: Long? = null,
        sourceTool: String = "IMPORT",
        avoidDuplicate: Boolean = true,
        projectId: Long? = null
    ): Result<WorkspaceDocumentEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val contentMime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            val resolvedName = resolveDisplayName(uri) ?: run {
                val fallbackExt = when {
                    contentMime?.startsWith("image/") == true -> "jpg"
                    contentMime?.startsWith("video/") == true -> "mp4"
                    contentMime?.startsWith("audio/") == true -> "m4a"
                    contentMime?.startsWith("text/") == true -> "txt"
                    contentMime?.contains("zip") == true -> "zip"
                    else -> "pdf"
                }
                "Imported_${System.currentTimeMillis()}.$fallbackExt"
            }
            val ext = resolvedName.substringAfterLast('.', "").lowercase().ifBlank {
                when {
                    contentMime?.startsWith("image/png") == true -> "png"
                    contentMime?.startsWith("image/webp") == true -> "webp"
                    contentMime?.startsWith("image/") == true -> "jpg"
                    contentMime?.startsWith("video/") == true -> "mp4"
                    contentMime?.startsWith("audio/wav") == true -> "wav"
                    contentMime?.startsWith("audio/") == true -> "m4a"
                    contentMime?.startsWith("text/") == true -> "txt"
                    contentMime?.contains("zip") == true -> "zip"
                    else -> "pdf"
                }
            }
            val baseName = if (resolvedName.contains('.')) resolvedName.substringBeforeLast('.') else resolvedName
            val category = StudioMediaCategory.detect("$baseName.$ext", contentMime)
            val tempCopy = createTempFile("import_check", ext)
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempCopy).use { output -> input.copyTo(output) }
            } ?: error("Unable to open selected file stream.")

            val hash = runCatching { computeSha256(tempCopy) }.getOrDefault("")
            if (avoidDuplicate && hash.isNotBlank()) {
                val existing = db.documentDao().findBySha256(hash)
                if (existing != null && File(existing.filePath).exists()) {
                    tempCopy.delete()
                    db.documentDao().touchLastOpened(existing.id)
                    if (projectId != null) {
                        addFileToProject(projectId, existing.id)
                    }
                    return@runCatching existing.copy(lastOpenedAt = System.currentTimeMillis())
                }
            }

            val destDir = directoryForCategory(category)
            val target = uniqueOutputFile(baseName, ext, destDir)
            if (!tempCopy.renameTo(target)) {
                tempCopy.copyTo(target, overwrite = true)
                tempCopy.delete()
            }

            val registered = registerFileInWorkspace(
                file = target,
                folderId = folderId,
                sourceTool = sourceTool,
                precomputedSha256 = hash
            )
            if (projectId != null) {
                addFileToProject(projectId, registered.id)
            }
            registered
        }
    }

    suspend fun copyUriToTemp(uri: Uri, fallbackExt: String = "bin"): File = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri) ?: "input.$fallbackExt"
        val ext = displayName.substringAfterLast('.', fallbackExt)
        val temp = createTempFile("picked", ext)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(temp).use { output -> input.copyTo(output) }
        } ?: error("Cannot read selected file.")
        temp
    }

    fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return File(uri.path ?: return null).name
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    suspend fun registerFileInWorkspace(
        file: File,
        folderId: Long? = null,
        sourceTool: String = "FORGE_STUDIO",
        precomputedSha256: String? = null
    ): WorkspaceDocumentEntity = withContext(Dispatchers.IO) {
        val category = StudioMediaCategory.detect(file.name)
        var pageCount = 0
        var isEncrypted = false
        var isSigned = false
        var widthPx = 0
        var heightPx = 0
        var durationMs = 0L

        if (file.exists() && file.length() > 0) {
            when (category) {
                StudioMediaCategory.PDF -> {
                    try {
                        PDDocument.load(file).use { doc ->
                            pageCount = doc.numberOfPages
                            isEncrypted = doc.isEncrypted
                            isSigned = doc.signatureDictionaries.isNotEmpty()
                        }
                    } catch (_: InvalidPasswordException) {
                        isEncrypted = true
                    } catch (_: Exception) {
                        // Possibly damaged PDF awaiting Repair tool
                    }
                }
                StudioMediaCategory.IMAGE -> {
                    runCatching {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.absolutePath, opts)
                        widthPx = opts.outWidth.coerceAtLeast(0)
                        heightPx = opts.outHeight.coerceAtLeast(0)
                    }
                }
                StudioMediaCategory.VIDEO, StudioMediaCategory.AUDIO -> {
                    val retriever = MediaMetadataRetriever()
                    runCatching {
                        retriever.setDataSource(file.absolutePath)
                        durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        if (category == StudioMediaCategory.VIDEO) {
                            widthPx = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                            heightPx = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                        }
                    }
                    runCatching { retriever.release() }
                }
                else -> Unit
            }
        }

        val sha = precomputedSha256 ?: runCatching {
            if (file.length() <= 250L * 1024 * 1024) computeSha256(file) else ""
        }.getOrDefault("")

        val existing = db.documentDao().getByPath(file.absolutePath)
        val entity = WorkspaceDocumentEntity(
            id = existing?.id ?: 0,
            name = file.name,
            filePath = file.absolutePath,
            folderId = folderId ?: existing?.folderId,
            mimeType = StudioMediaCategory.mimeForExtension(file.extension),
            sizeBytes = file.length(),
            pageCount = pageCount,
            isFavorite = existing?.isFavorite ?: false,
            isEncrypted = isEncrypted,
            isSigned = isSigned,
            lastOpenedAt = System.currentTimeMillis(),
            createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            modifiedAt = file.lastModified(),
            lastReadPage = existing?.lastReadPage ?: 0,
            lastZoomScale = existing?.lastZoomScale ?: 1f,
            bookmarkedPagesCsv = existing?.bookmarkedPagesCsv ?: "",
            sourceTool = sourceTool,
            mediaCategory = category.id,
            tagsCsv = existing?.tagsCsv ?: "",
            sha256 = sha.ifBlank { existing?.sha256 ?: "" },
            isTrashed = false,
            trashedAt = null,
            durationMs = durationMs,
            widthPx = widthPx,
            heightPx = heightPx
        )
        val id = db.documentDao().upsert(entity)
        entity.copy(id = id)
    }

    suspend fun getDocumentById(id: Long): WorkspaceDocumentEntity? = db.documentDao().getById(id)

    suspend fun touchDocumentOpened(id: Long) = db.documentDao().touchLastOpened(id)

    suspend fun toggleDocumentFavorite(doc: WorkspaceDocumentEntity) {
        db.documentDao().setFavorite(doc.id, !doc.isFavorite)
    }

    suspend fun updateDocumentTags(docId: Long, tags: List<String>) {
        val clean = tags.map { it.trim() }.filter { it.isNotBlank() }.distinct().joinToString(",")
        db.documentDao().updateTags(docId, clean)
    }

    suspend fun updateReadingState(docId: Long, page: Int, zoom: Float) {
        db.documentDao().updateReadingPosition(docId, page, zoom)
    }

    suspend fun toggleBookmark(doc: WorkspaceDocumentEntity, pageIndex: Int): Set<Int> {
        val current = doc.bookmarkedPagesCsv.split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .toMutableSet()
        if (!current.add(pageIndex)) current.remove(pageIndex)
        val csv = current.sorted().joinToString(",")
        db.documentDao().updateBookmarks(doc.id, csv)
        return current
    }

    suspend fun renameDocument(doc: WorkspaceDocumentEntity, newNameRaw: String): Result<WorkspaceDocumentEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val src = File(doc.filePath)
                val ext = src.extension.ifBlank { "pdf" }
                val clean = newNameRaw.trim().removeSuffix(".$ext").replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
                require(clean.isNotBlank()) { "File name cannot be empty." }
                val dst = uniqueOutputFile(clean, ext, src.parentFile ?: documentsDir)
                check(src.renameTo(dst)) { "Failed to rename file on device storage." }
                val updated = doc.copy(name = dst.name, filePath = dst.absolutePath, modifiedAt = System.currentTimeMillis())
                db.documentDao().update(updated)
                updated
            }
        }

    suspend fun batchRenameDocuments(
        docs: List<WorkspaceDocumentEntity>,
        prefix: String,
        startIndex: Int = 1
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPrefix = prefix.trim().replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").ifBlank { "File" }
            var renamed = 0
            docs.forEachIndexed { idx, doc ->
                val newBase = "${cleanPrefix}_${(startIndex + idx).toString().padStart(2, '0')}"
                if (renameDocument(doc, newBase).isSuccess) renamed++
            }
            renamed
        }
    }

    suspend fun duplicateDocument(doc: WorkspaceDocumentEntity): Result<WorkspaceDocumentEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val src = File(doc.filePath)
                val dst = uniqueOutputFile("${src.nameWithoutExtension}_copy", src.extension.ifBlank { "pdf" }, src.parentFile ?: documentsDir)
                src.copyTo(dst, overwrite = false)
                registerFileInWorkspace(dst, folderId = doc.folderId, sourceTool = "COPY")
            }
        }

    suspend fun moveDocumentToFolder(docId: Long, folderId: Long?) {
        db.documentDao().moveToFolder(docId, folderId)
    }

    suspend fun moveDocumentToTrash(doc: WorkspaceDocumentEntity) {
        db.documentDao().moveToTrash(doc.id)
    }

    suspend fun restoreDocumentFromTrash(doc: WorkspaceDocumentEntity) {
        db.documentDao().restoreFromTrash(doc.id)
    }

    suspend fun deleteDocument(doc: WorkspaceDocumentEntity) = withContext(Dispatchers.IO) {
        db.projectDao().clearDocumentLinks(doc.id)
        runCatching { File(doc.filePath).delete() }
        db.documentDao().deleteById(doc.id)
    }

    suspend fun emptyTrash(): Int = withContext(Dispatchers.IO) {
        val trashed = db.documentDao().getTrashedSnapshot()
        trashed.forEach { doc ->
            db.projectDao().clearDocumentLinks(doc.id)
            runCatching { File(doc.filePath).delete() }
        }
        db.documentDao().deleteAllTrashed()
        trashed.size
    }

    suspend fun findDuplicateFiles(): List<DuplicateFileGroup> = withContext(Dispatchers.IO) {
        val active = db.documentDao().getAllActiveSnapshot().filter { File(it.filePath).exists() }
        val enriched = active.map { doc ->
            if (doc.sha256.isNotBlank()) doc
            else {
                val h = runCatching { computeSha256(File(doc.filePath)) }.getOrDefault("")
                if (h.isNotBlank()) {
                    val updated = doc.copy(sha256 = h)
                    db.documentDao().update(updated)
                    updated
                } else doc
            }
        }
        enriched.filter { it.sha256.isNotBlank() }
            .groupBy { it.sha256 }
            .filter { it.value.size > 1 }
            .map { (hash, list) ->
                DuplicateFileGroup(
                    sha256 = hash,
                    sizeBytes = list.first().sizeBytes,
                    files = list.sortedBy { it.createdAt }
                )
            }
            .sortedByDescending { it.sizeBytes * (it.files.size - 1) }
    }

    suspend fun createFolder(name: String): Long =
        db.folderDao().insert(WorkspaceFolderEntity(name = name.trim()))

    suspend fun deleteFolder(id: Long) = db.folderDao().deleteById(id)

    // Projects CRUD & Project Intelligence (v3)
    suspend fun createProject(
        name: String,
        description: String = "",
        colorHex: String = "#E05A2B",
        projectType: String = "GENERAL",
        status: String = "ACTIVE"
    ): Long {
        val now = System.currentTimeMillis()
        return db.projectDao().upsert(
            ProjectEntity(
                name = name.trim().ifBlank { "Untitled Project" },
                description = description.trim(),
                colorHex = colorHex,
                createdAt = now,
                updatedAt = now,
                projectType = projectType,
                status = status
            )
        )
    }

    suspend fun updateProjectMeta(projectId: Long, name: String, description: String) {
        db.projectDao().updateMeta(projectId, name.trim().ifBlank { "Untitled Project" }, description.trim())
    }

    suspend fun updateProjectClassification(projectId: Long, projectType: String, status: String) {
        db.projectDao().updateClassification(projectId, projectType, status)
    }

    suspend fun updateProjectNotes(projectId: Long, notes: String) {
        db.projectDao().updateNotes(projectId, notes)
    }

    suspend fun addFileToProject(projectId: Long, documentId: Long) {
        db.projectDao().addFileLink(ProjectFileCrossRefEntity(projectId = projectId, documentId = documentId))
        db.projectDao().touch(projectId)
    }

    suspend fun removeFileFromProject(projectId: Long, documentId: Long) {
        db.projectDao().removeFileLink(projectId, documentId)
        db.projectDao().touch(projectId)
    }

    suspend fun recordAssetRelation(
        projectId: Long,
        sourceDocumentId: Long,
        targetDocumentId: Long,
        relationType: String = "DERIVED_FROM",
        toolId: String = "",
        summary: String = ""
    ): Long {
        val id = db.projectDao().insertAssetRelation(
            ProjectAssetRelationEntity(
                projectId = projectId,
                sourceDocumentId = sourceDocumentId,
                targetDocumentId = targetDocumentId,
                relationType = relationType,
                toolId = toolId,
                summary = summary
            )
        )
        db.projectDao().touch(projectId)
        return id
    }

    suspend fun getProjectAssetRelations(projectId: Long): List<ProjectAssetRelationEntity> =
        db.projectDao().getProjectAssetRelationsSnapshot(projectId)

    suspend fun addProjectTask(projectId: Long, title: String, linkedDocumentId: Long? = null): Long {
        val clean = title.trim()
        require(clean.isNotBlank()) { "Task title cannot be empty." }
        val now = System.currentTimeMillis()
        val id = db.projectDao().upsertTask(
            ProjectTaskEntity(
                projectId = projectId,
                title = clean,
                isCompleted = false,
                linkedDocumentId = linkedDocumentId,
                createdAt = now,
                updatedAt = now
            )
        )
        db.projectDao().touch(projectId)
        return id
    }

    suspend fun setProjectTaskCompleted(taskId: Long, completed: Boolean) {
        db.projectDao().setTaskCompleted(taskId, completed)
    }

    suspend fun deleteProjectTask(taskId: Long) {
        db.projectDao().deleteTask(taskId)
    }

    suspend fun getProjectTasks(projectId: Long): List<ProjectTaskEntity> =
        db.projectDao().getProjectTasksSnapshot(projectId)

    suspend fun deleteProjectPreservingFiles(projectId: Long) {
        db.projectDao().clearProjectLinks(projectId)
        db.projectDao().clearProjectAssetRelations(projectId)
        db.projectDao().clearProjectTasks(projectId)
        db.workflowRunDao().detachProject(projectId)
        db.workflowCheckpointDao().detachProject(projectId)
        db.projectDao().deleteById(projectId)
        if (settingsStore.snapshot().lastActiveProjectId == projectId) {
            settingsStore.setLastActiveProject(null, null)
        }
    }

    /**
     * Audits every file linked to a project to detect missing, empty, or externally modified assets
     * so stale references are never silently presented as healthy files.
     */
    suspend fun auditProjectAssetHealth(docs: List<WorkspaceDocumentEntity>): List<ProjectAssetHealthEntry> =
        withContext(Dispatchers.IO) {
            docs.map { doc ->
                val file = File(doc.filePath)
                when {
                    !file.exists() -> ProjectAssetHealthEntry(
                        document = doc,
                        status = ProjectAssetHealthStatus.MISSING_FILE,
                        detail = "File moved or deleted from local storage."
                    )
                    file.length() <= 0L -> ProjectAssetHealthEntry(
                        document = doc,
                        status = ProjectAssetHealthStatus.EMPTY_FILE,
                        detail = "File on disk is 0 bytes."
                    )
                    doc.sha256.isNotBlank() && runCatching { computeSha256(file) }.getOrDefault("") != doc.sha256 -> ProjectAssetHealthEntry(
                        document = doc,
                        status = ProjectAssetHealthStatus.MODIFIED_ON_DISK,
                        detail = "Content changed on disk since last registration."
                    )
                    else -> ProjectAssetHealthEntry(
                        document = doc,
                        status = ProjectAssetHealthStatus.HEALTHY,
                        detail = "Verified on disk."
                    )
                }
            }
        }

    /**
     * Relinks a missing or moved workspace document record to a valid local file,
     * refreshing size, SHA-256 fingerprint, and modified timestamp while preserving
     * project memberships and asset lineage IDs.
     */
    suspend fun relinkDocumentFile(docId: Long, replacementFile: File): Result<WorkspaceDocumentEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(replacementFile.exists() && replacementFile.length() > 0L) {
                    "Replacement file does not exist or is empty."
                }
                val existing = db.documentDao().getById(docId)
                    ?: error("Workspace document #$docId not found.")
                val newHash = runCatching { computeSha256(replacementFile) }.getOrDefault("")
                val updated = existing.copy(
                    name = replacementFile.name,
                    filePath = replacementFile.absolutePath,
                    sizeBytes = replacementFile.length(),
                    sha256 = newHash,
                    modifiedAt = System.currentTimeMillis()
                )
                db.documentDao().update(updated)
                updated
            }
        }

    suspend fun findDocumentByPath(filePath: String): WorkspaceDocumentEntity? =
        db.documentDao().getByPath(filePath)

    // Workflow Presets, Run History & Durable Checkpoints (Room v4)
    suspend fun saveWorkflowPreset(preset: WorkflowPresetEntity): Long =
        db.workflowPresetDao().upsert(preset.copy(updatedAt = System.currentTimeMillis()))

    suspend fun deleteWorkflowPreset(id: Long) = db.workflowPresetDao().deleteById(id)

    suspend fun recordWorkflowRun(run: WorkflowRunHistoryEntity): Long =
        db.workflowRunDao().upsert(run)

    suspend fun getWorkflowRunById(runId: Long): WorkflowRunHistoryEntity? =
        db.workflowRunDao().getById(runId)

    suspend fun deleteWorkflowRun(runId: Long) = db.workflowRunDao().deleteById(runId)

    suspend fun upsertWorkflowCheckpoint(checkpoint: WorkflowCheckpointEntity) {
        db.workflowCheckpointDao().upsert(checkpoint.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun getWorkflowCheckpoint(executionId: String): WorkflowCheckpointEntity? =
        db.workflowCheckpointDao().getByExecutionId(executionId)

    suspend fun getAllWorkflowCheckpointsSnapshot(): List<WorkflowCheckpointEntity> =
        db.workflowCheckpointDao().getAllSnapshot()

    suspend fun markInterruptedWorkflowsOnStartup() {
        db.workflowCheckpointDao().markRunningAsInterrupted()
    }

    /**
     * Copies an intermediate file into durable checkpoint storage so process death or cache cleanup
     * cannot delete a resumable workflow's last valid step output.
     */
    suspend fun copyToDurableCheckpointFile(executionId: String, stepIndex: Int, sourceFile: File): File =
        withContext(Dispatchers.IO) {
            val safeId = executionId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val ext = sourceFile.extension.ifBlank { "bin" }
            val dest = File(checkpointsDir, "${safeId}_step${stepIndex}.$ext")
            if (sourceFile.canonicalPath != dest.canonicalPath) {
                sourceFile.copyTo(dest, overwrite = true)
            }
            dest
        }

    /**
     * Removes a workflow checkpoint record and any internal checkpoint files managed inside [checkpointsDir],
     * NEVER deleting original inputs or user-owned workspace outputs.
     */
    suspend fun deleteWorkflowCheckpointPreservingOutputs(executionId: String) = withContext(Dispatchers.IO) {
        val existing = db.workflowCheckpointDao().getByExecutionId(executionId)
        if (existing != null) {
            val ckFile = File(existing.lastValidFilePath)
            runCatching {
                if (ckFile.exists() && ckFile.canonicalPath.startsWith(checkpointsDir.canonicalPath)) {
                    ckFile.delete()
                }
            }
        }
        db.workflowCheckpointDao().deleteByExecutionId(executionId)
    }

    suspend fun logProcessing(
        toolId: String,
        toolTitle: String,
        inputName: String,
        outputPath: String?,
        status: String,
        summary: String
    ) {
        db.historyDao().insert(
            ProcessingHistoryEntity(
                toolId = toolId,
                toolTitle = toolTitle,
                inputFileName = inputName,
                outputFilePath = outputPath,
                status = status,
                summary = summary
            )
        )
    }

    suspend fun clearHistory() = db.historyDao().clearAll()

    suspend fun saveBusinessDoc(entity: BusinessDocumentEntity): Long = db.businessDocDao().upsert(entity)
    suspend fun getBusinessDoc(id: Long): BusinessDocumentEntity? = db.businessDocDao().getById(id)
    suspend fun deleteBusinessDoc(id: Long) = db.businessDocDao().deleteById(id)

    suspend fun saveProfile(profile: SavedProfileEntity): Long = db.profileDao().upsert(profile)
    suspend fun deleteProfile(id: Long) = db.profileDao().deleteById(id)

    suspend fun saveSignature(label: String, imagePath: String): Long =
        db.signatureDao().insert(SavedSignatureEntity(label = label, imagePath = imagePath))

    suspend fun deleteSignature(sig: SavedSignatureEntity) = withContext(Dispatchers.IO) {
        runCatching { File(sig.imagePath).delete() }
        db.signatureDao().deleteById(sig.id)
    }

    suspend fun exportFileToUri(sourceFile: File, destinationUri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            } ?: error("Unable to open export destination.")
            Unit
        }
    }

    fun createShareIntent(file: File, mimeType: String = StudioMediaCategory.mimeForExtension(file.extension)): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun printPdfFile(activityContext: Context, file: File): Result<Unit> = runCatching {
        val printManager = activityContext.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback,
                extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder(file.name)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                    .build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback
            ) {
                try {
                    FileInputStream(file).use { input ->
                        FileOutputStream(destination.fileDescriptor).use { output ->
                            input.copyTo(output)
                        }
                    }
                    if (cancellationSignal?.isCanceled == true) {
                        callback.onWriteCancelled()
                    } else {
                        callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    }
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }
        }
        printManager.print("Forge Studio - ${file.name}", adapter, null)
    }

    suspend fun computeStorageUsage(): StorageUsageInfo = withContext(Dispatchers.IO) {
        fun dirBytes(dir: File): Long =
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

        StorageUsageInfo(
            documentsBytes = dirBytes(documentsDir),
            exportsBytes = dirBytes(exportsDir),
            scansBytes = dirBytes(scansDir),
            mediaBytes = dirBytes(mediaDir),
            archivesBytes = dirBytes(archivesDir),
            tempCacheBytes = dirBytes(tempDir),
            documentFileCount = listOf(documentsDir, mediaDir, archivesDir).sumOf { d ->
                d.listFiles()?.count { it.isFile } ?: 0
            }
        )
    }

    suspend fun clearTempCache(): Long = withContext(Dispatchers.IO) {
        val before = tempDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        tempDir.listFiles()?.forEach { it.deleteRecursively() }
        before
    }

    suspend fun createLocalBackupJson(): String = withContext(Dispatchers.IO) {
        val payload = WorkspaceBackupPayload(
            version = 2,
            settings = settingsStore.snapshot(),
            favoriteToolIds = db.favoriteToolDao().getFavoriteToolIdsSnapshot(),
            profiles = db.profileDao().getAllSnapshot(),
            businessDocumentsJson = db.businessDocDao().getAllSnapshot().map {
                BusinessDocBackupItem(
                    docType = it.docType,
                    documentNumber = it.documentNumber,
                    customerName = it.customerName,
                    totalFormatted = it.totalFormatted,
                    jsonPayload = it.jsonPayload
                )
            },
            projects = db.projectDao().getAllSnapshot(),
            workflowPresets = db.workflowPresetDao().getAllSnapshot()
        )
        json.encodeToString(payload)
    }

    suspend fun restoreFromBackupJson(rawJson: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.decodeFromString<WorkspaceBackupPayload>(rawJson)
            settingsStore.updateSettings { payload.settings }
            payload.favoriteToolIds.forEach { id ->
                db.favoriteToolDao().addFavorite(FavoriteToolEntity(id))
            }
            payload.profiles.forEach { profile ->
                db.profileDao().upsert(profile.copy(id = 0))
            }
            payload.businessDocumentsJson.forEach { bdoc ->
                db.businessDocDao().upsert(
                    BusinessDocumentEntity(
                        docType = bdoc.docType,
                        documentNumber = bdoc.documentNumber,
                        customerName = bdoc.customerName,
                        totalFormatted = bdoc.totalFormatted,
                        jsonPayload = bdoc.jsonPayload
                    )
                )
            }
            payload.projects.forEach { proj ->
                db.projectDao().upsert(proj.copy(id = 0))
            }
            payload.workflowPresets.forEach { wf ->
                db.workflowPresetDao().upsert(wf.copy(id = 0))
            }
            "Restored settings, ${payload.favoriteToolIds.size} favorite tools, ${payload.profiles.size} profiles, ${payload.projects.size} projects, ${payload.workflowPresets.size} workflows, and ${payload.businessDocumentsJson.size} business drafts."
        }
    }
}
