package com.example.engine

import com.example.data.local.ToolProfileStore
import com.example.data.local.WorkspaceDocumentEntity
import com.example.data.local.WorkspaceRepository
import com.example.domain.model.ExpandedFileCategory
import com.example.domain.model.OutputDestinationKind
import com.example.domain.model.StagedOutputResult
import com.example.domain.model.ValidationOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File

data class VersionLineageEntry(
    val outputDocId: Long,
    val outputName: String,
    val parentDocId: Long?,
    val parentName: String?,
    val toolTitle: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class StudioSessionState(
    val activeDocument: WorkspaceDocumentEntity? = null,
    val activeProjectId: Long? = null,
    val activeProjectName: String? = null,
    val multiSelectedDocIds: Set<Long> = emptySet(),
    val recentOutputs: List<WorkspaceDocumentEntity> = emptyList(),
    val lineageByOutputDocId: Map<Long, VersionLineageEntry> = emptyMap(),
    val pendingReview: StagedOutputResult? = null
)

data class CommitResult(
    val savedFiles: List<File>,
    val registeredDocs: List<WorkspaceDocumentEntity>
)

/**
 * Coordinates cross-tool session continuity, active file auto-attachment, staged temporary output
 * lifecycle, transactional non-destructive final approval commits (with full rollback on failure),
 * version lineage tracking, and stale temp cleanup.
 */
class StudioSessionManager(
    private val workspaceRepo: WorkspaceRepository,
    private val toolProfileStore: ToolProfileStore,
    val validator: UniversalOutputValidator,
    private val resourceManager: MediaResourceManager? = null
) {
    private val _state = MutableStateFlow(StudioSessionState())
    val state: StateFlow<StudioSessionState> = _state.asStateFlow()

    val stagedTempDir: File
        get() = File(workspaceRepo.tempDir, "staged").apply { mkdirs() }

    fun createStagedFile(prefix: String, extension: String): File {
        val safePrefix = prefix.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "stage" }
        val cleanExt = extension.trimStart('.').ifBlank { "bin" }
        return File(stagedTempDir, "${safePrefix}_${System.nanoTime()}.$cleanExt")
    }

    fun setActiveDocument(doc: WorkspaceDocumentEntity?) {
        _state.update { it.copy(activeDocument = doc) }
    }

    fun setActiveProject(projectId: Long?, projectName: String? = null) {
        _state.update { it.copy(activeProjectId = projectId, activeProjectName = projectName) }
    }

    fun setMultiSelection(docIds: Set<Long>) {
        _state.update { it.copy(multiSelectedDocIds = docIds) }
    }

    fun presentForReview(staged: StagedOutputResult) {
        _state.update { it.copy(pendingReview = staged) }
    }

    fun dismissReviewAndCleanup(staged: StagedOutputResult? = _state.value.pendingReview) {
        if (staged != null) {
            deleteStagedFiles(staged)
        }
        _state.update { it.copy(pendingReview = null) }
    }

    /**
     * Returns the active document if its category is compatible with the requested tool's inputs.
     */
    fun compatibleActiveDocumentFor(allowedCategories: Set<ExpandedFileCategory>): WorkspaceDocumentEntity? {
        val active = _state.value.activeDocument ?: return null
        val file = File(active.filePath)
        if (!file.exists()) return null
        val cat = ExpandedFileCategory.fromFileName(active.name)
        return if (cat in allowedCategories) active else null
    }

    /**
     * Transactionally commits validated staged temp file(s) to permanent user-controlled workspace storage.
     * - Never overwrites original files.
     * - Independently validates every file in multi-file outputs before committing.
     * - Runs storage space preflight before copying files.
     * - Prevents filename collisions across multi-file outputs.
     * - Rolls back all newly created destination files and Room records if ANY write, DB insert,
     *   or project-link operation fails, leaving staged files intact for recovery.
     */
    suspend fun commitStagedOutput(
        staged: StagedOutputResult,
        customBaseName: String? = null,
        linkToProjectId: Long? = _state.value.activeProjectId,
        preCommitFaultHookForTest: ((Int, File) -> Unit)? = null,
        minRequiredStorageBytesForTest: Long? = null
    ): Result<CommitResult> = withContext(Dispatchers.IO) {
        val createdDestFiles = mutableListOf<File>()
        val registeredDocs = mutableListOf<WorkspaceDocumentEntity>()

        runCatching {
            require(staged.validation.isValid && staged.validation.outcome.allowsStandardCommit) {
                "Cannot finalize output (${staged.validation.outcome.badgeLabel}). Resolve validation issues first."
            }
            require(staged.stagedFiles.isNotEmpty()) {
                "No staged output files to commit."
            }

            // Phase 1: Validate every staged source file exists, is non-empty, and independently passes format validation
            staged.stagedFiles.forEach { tempFile ->
                require(tempFile.exists() && tempFile.isFile && tempFile.length() > 0L) {
                    "Staged output file is missing or empty: ${tempFile.name}"
                }
            }
            if (staged.stagedFiles.size > 1) {
                val batchAudit = validator.validateMultiFileOutputs(staged.stagedFiles, staged.originalFile)
                require(batchAudit.isValid && batchAudit.outcome.allowsStandardCommit) {
                    val failedNames = batchAudit.perFileResults
                        .filterNot { it.outcome.allowsStandardCommit }
                        .joinToString(", ") { "${it.fileName} (${it.outcome.badgeLabel})" }
                    "Multi-file validation blocked commit: $failedNames"
                }
            }

            val naming = toolProfileStore.snapshot().naming
            val rawBase = (customBaseName?.takeIf { it.isNotBlank() } ?: staged.suggestedBaseName)
            val resolvedBase = if (customBaseName.isNullOrBlank()) {
                toolProfileStore.applyNamingConvention(rawBase, naming)
            } else {
                rawBase.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").trim().ifBlank { staged.suggestedBaseName }
            }

            val destDir = when (staged.destinationKind) {
                OutputDestinationKind.DOCUMENTS -> workspaceRepo.documentsDir
                OutputDestinationKind.MEDIA -> workspaceRepo.mediaDir
                OutputDestinationKind.ARCHIVES -> workspaceRepo.archivesDir
                OutputDestinationKind.EXPORTS -> workspaceRepo.exportsDir
            }
            destDir.mkdirs()

            // Storage preflight check before writing any permanent file
            val totalPayloadBytes = staged.stagedFiles.sumOf { it.length() }
            val requiredBytes = minRequiredStorageBytesForTest ?: (totalPayloadBytes + 512L * 1024L)
            if (resourceManager != null) {
                val preflight = resourceManager.checkStoragePreflight(destDir, requiredBytes)
                require(preflight.hasEnoughSpace) {
                    preflight.message
                }
            } else if (minRequiredStorageBytesForTest != null) {
                val usable = destDir.usableSpace
                require(usable >= requiredBytes) {
                    "Insufficient local storage to commit output (need ${PdfValidationAndIo.formatBytes(requiredBytes)}, available ${PdfValidationAndIo.formatBytes(usable)})."
                }
            }

            val origCanonical = staged.originalFile?.takeIf { it.exists() }?.canonicalPath
            val plannedPairs = mutableListOf<Pair<File, File>>()
            val reservedCanonicalPaths = mutableSetOf<String>()

            // Phase 2: Plan non-colliding unique destination files
            staged.stagedFiles.forEachIndexed { idx, tempFile ->
                val ext = tempFile.extension.ifBlank { staged.extension }
                val baseForIndex = if (staged.stagedFiles.size > 1) "${resolvedBase}_${idx + 1}" else resolvedBase
                var candidate = workspaceRepo.uniqueOutputFile(baseForIndex, ext, destDir)
                var suffix = 1
                while (candidate.canonicalPath in reservedCanonicalPaths || candidate.canonicalPath == origCanonical) {
                    candidate = workspaceRepo.uniqueOutputFile("${baseForIndex}_$suffix", ext, destDir)
                    suffix++
                }
                reservedCanonicalPaths += candidate.canonicalPath
                plannedPairs += tempFile to candidate
            }

            // Phase 3: Write every destination file and verify non-zero write
            plannedPairs.forEachIndexed { idx, (tempFile, finalFile) ->
                require(origCanonical == null || finalFile.canonicalPath != origCanonical) {
                    "Refused to overwrite original file."
                }
                preCommitFaultHookForTest?.invoke(idx, finalFile)
                tempFile.copyTo(finalFile, overwrite = false)
                createdDestFiles += finalFile
                require(finalFile.exists() && finalFile.length() == tempFile.length()) {
                    "Incomplete file write detected for ${finalFile.name}"
                }
            }

            // Phase 4: Register workspace documents, project links, and asset lineage without swallowing errors
            createdDestFiles.forEach { finalFile ->
                val doc = workspaceRepo.registerFileInWorkspace(
                    file = finalFile,
                    sourceTool = staged.toolId
                )
                registeredDocs += doc

                if (linkToProjectId != null && linkToProjectId > 0L) {
                    val projectExists = workspaceRepo.getProjectById(linkToProjectId) != null
                    require(projectExists) { "Target project #$linkToProjectId no longer exists." }
                    workspaceRepo.addFileToProject(linkToProjectId, doc.id)
                    if (staged.sourceDocId != null && staged.sourceDocId > 0L && staged.sourceDocId != doc.id) {
                        workspaceRepo.recordAssetRelation(
                            projectId = linkToProjectId,
                            sourceDocumentId = staged.sourceDocId,
                            targetDocumentId = doc.id,
                            relationType = "DERIVED_FROM",
                            toolId = staged.toolId,
                            summary = staged.toolTitle
                        )
                    }
                }
            }

            val primarySaved = createdDestFiles.first()
            val primaryDoc = registeredDocs.firstOrNull()

            workspaceRepo.logProcessing(
                toolId = staged.toolId,
                toolTitle = staged.toolTitle,
                inputName = staged.originalFile?.name ?: resolvedBase,
                outputPath = primarySaved.absolutePath,
                status = "COMPLETED",
                summary = staged.summary
            )

            // Phase 5: Only after full transactional commit succeeds, delete staged temp files & update state
            deleteStagedFiles(staged)

            if (primaryDoc != null) {
                val lineageEntries = registeredDocs.associate { d ->
                    d.id to VersionLineageEntry(
                        outputDocId = d.id,
                        outputName = d.name,
                        parentDocId = staged.sourceDocId,
                        parentName = staged.originalFile?.name,
                        toolTitle = staged.toolTitle
                    )
                }
                _state.update { cur ->
                    val updatedRecent = (listOf(primaryDoc) + cur.recentOutputs.filterNot { it.id == primaryDoc.id }).take(12)
                    cur.copy(
                        activeDocument = primaryDoc,
                        recentOutputs = updatedRecent,
                        lineageByOutputDocId = cur.lineageByOutputDocId + lineageEntries,
                        pendingReview = null
                    )
                }
            } else {
                _state.update { it.copy(pendingReview = null) }
            }

            CommitResult(savedFiles = createdDestFiles.toList(), registeredDocs = registeredDocs.toList())
        }.onFailure {
            // Transactional Rollback: remove any partially written destination files & DB rows
            registeredDocs.forEach { doc ->
                runCatching { workspaceRepo.deleteDocument(doc) }
            }
            createdDestFiles.forEach { f ->
                runCatching {
                    val origPath = staged.originalFile?.takeIf { it.exists() }?.canonicalPath
                    if (f.exists() && f.canonicalPath != origPath) {
                        f.delete()
                    }
                }
            }
        }
    }

    /**
     * Deletes abandoned staged temporary files older than [maxAgeMs] (default 6 hours) or all when [forceAll] is true.
     */
    suspend fun cleanupStaleStagedFiles(maxAgeMs: Long = 6L * 60L * 60L * 1000L, forceAll: Boolean = false): Int =
        withContext(Dispatchers.IO) {
            val dir = stagedTempDir
            val now = System.currentTimeMillis()
            var removed = 0
            dir.listFiles()?.forEach { f ->
                val age = now - f.lastModified()
                if (forceAll || age >= maxAgeMs) {
                    if (f.deleteRecursively()) removed++
                }
            }
            removed
        }

    fun stagedStorageBytes(): Long =
        stagedTempDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun deleteStagedFiles(staged: StagedOutputResult) {
        staged.stagedFiles.forEach { f ->
            runCatching {
                if (f.exists() && f.canonicalPath.startsWith(workspaceRepo.tempDir.canonicalPath)) {
                    f.delete()
                }
            }
        }
    }
}
