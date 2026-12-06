package com.example.engine

import com.example.data.local.WorkflowCheckpointEntity
import com.example.data.local.WorkspaceRepository
import com.example.domain.model.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID

data class WorkflowValidationResult(
    val isValid: Boolean,
    val errorMessage: String? = null,
    val outputCategory: String = "PDF"
)

@Serializable
data class WorkflowStepLog(
    val stepIndex: Int,
    val stepLabel: String,
    val succeeded: Boolean,
    val durationMs: Long,
    val detail: String,
    val skipped: Boolean = false
)

/**
 * Serializable checkpoint captured when a workflow fails or is interrupted mid-pipeline,
 * preserving the last valid intermediate file so execution can resume from the failing step.
 */
data class WorkflowCheckpoint(
    val originalInputPath: String,
    val lastValidFilePath: String,
    val currentCategory: String,
    val nextStepIndex: Int,
    val steps: List<WorkflowStepConfig>,
    val completedLogs: List<WorkflowStepLog>,
    val completedSummaries: List<String>,
    val errorReason: String,
    val executionId: String = "wf_${UUID.randomUUID().toString().take(12)}"
)

data class WorkflowCheckpointIntegrityReport(
    val isResumable: Boolean,
    val canRestartFromOriginal: Boolean,
    val definitionValid: Boolean,
    val definitionMatchesCurrentPreset: Boolean,
    val intermediateExists: Boolean,
    val intermediateHashVerified: Boolean,
    val intermediateContentValid: Boolean,
    val nextStepCompatible: Boolean,
    val storageAvailable: Boolean,
    val issues: List<String> = emptyList(),
    val summary: String = ""
)

class WorkflowExecutionException(
    message: String,
    val checkpoint: WorkflowCheckpoint
) : IllegalStateException(message)

data class WorkflowRunResult(
    val outputFile: File,
    val outputCategory: String,
    val stepsExecuted: Int,
    val stepSummaries: List<String>,
    val stepLogs: List<WorkflowStepLog> = emptyList(),
    val skippedStepCount: Int = 0,
    val executionId: String = ""
)

class WorkflowEngine(
    private val pageEngine: PdfPageEngine,
    private val optSecEngine: PdfOptimizeSecurityEngine,
    private val signCleanEngine: PdfSignPersonalizeCleanupEngine,
    private val imageEngine: ImageStudioEngine,
    private val videoEngine: VideoStudioEngine = VideoStudioEngine(),
    private val audioEngine: AudioStudioEngine = AudioStudioEngine(),
    private val docTextEngine: DocumentTextStudioEngine = DocumentTextStudioEngine(),
    private val fileUtilsEngine: FileUtilitiesEngine = FileUtilitiesEngine(),
    private val richDocEngine: RichDocumentEngine? = null,
    private val spreadsheetEngine: SpreadsheetStudioEngine = SpreadsheetStudioEngine(),
    private val presentationEngine: PresentationStudioEngine? = null,
    private val editFormEngine: PdfEditAndFormEngine = PdfEditAndFormEngine(),
    private val audioMultitrackEngine: AudioMultitrackEngine = AudioMultitrackEngine(audioEngine)
) {
    /**
     * Validates that every step accepts the category emitted by the previous step.
     * Supports "ANY" wildcard acceptance (e.g. packaging any final output into ZIP).
     */
    fun validatePipeline(inputCategory: String, steps: List<WorkflowStepConfig>): WorkflowValidationResult {
        if (steps.isEmpty()) {
            return WorkflowValidationResult(false, "Add at least one step to the workflow.", inputCategory)
        }
        var currentCat = inputCategory.uppercase()
        steps.forEachIndexed { idx, step ->
            val accepts = step.type.acceptsCategory
            if (accepts != "ANY" && accepts != currentCat) {
                return WorkflowValidationResult(
                    isValid = false,
                    errorMessage = "Step ${idx + 1} (${step.type.label}) expects $accepts input, but previous step outputs $currentCat.",
                    outputCategory = currentCat
                )
            }
            if (step.condition != WorkflowCondition.ALWAYS && step.type.acceptsCategory != step.type.outputsCategory) {
                return WorkflowValidationResult(
                    isValid = false,
                    errorMessage = "Step ${idx + 1} (${step.type.label}) changes format ($currentCat → ${step.type.outputsCategory}) and cannot be conditionally skipped.",
                    outputCategory = currentCat
                )
            }
            currentCat = step.type.outputsCategory
        }
        return WorkflowValidationResult(true, null, currentCat)
    }

    private fun evaluateCondition(condition: WorkflowCondition, file: File): Pair<Boolean, String> = when (condition) {
        WorkflowCondition.ALWAYS -> true to "Always"
        WorkflowCondition.IF_SIZE_OVER_1MB -> {
            val met = file.length() > 1024L * 1024L
            met to if (met) "Size > 1 MB" else "Skipped (file is ${PdfValidationAndIo.formatBytes(file.length())} ≤ 1 MB)"
        }
        WorkflowCondition.IF_SIZE_OVER_5MB -> {
            val met = file.length() > 5L * 1024L * 1024L
            met to if (met) "Size > 5 MB" else "Skipped (file is ${PdfValidationAndIo.formatBytes(file.length())} ≤ 5 MB)"
        }
        WorkflowCondition.IF_MULTI_PAGE -> {
            val pages = if (file.extension.equals("pdf", true)) {
                runCatching { PDDocument.load(file).use { it.numberOfPages } }.getOrDefault(1)
            } else 1
            val met = pages > 1
            met to if (met) "PDF has $pages pages" else "Skipped (single-page document)"
        }
    }

    private val checkpointJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * Strips sensitive secrets (such as PDF encryption passwords) from workflow step parameters
     * before persisting snapshots to local SQLite/Room storage.
     */
    fun sanitizeStepsForPersistence(steps: List<WorkflowStepConfig>): List<WorkflowStepConfig> =
        steps.map { step ->
            if (step.type == WorkflowStepType.PDF_PROTECT) {
                step.copy(param1 = "", param2 = "")
            } else {
                step
            }
        }

    fun computeWorkflowDefinitionHash(inputCategory: String, steps: List<WorkflowStepConfig>): String {
        val canonical = "${inputCategory.uppercase()}|${checkpointJson.encodeToString(sanitizeStepsForPersistence(steps))}"
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun computeFileSha256(file: File): String {
        if (!file.exists() || !file.isFile) return ""
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrDefault("")
    }

    /**
     * Inspects a persisted [WorkflowCheckpointEntity] before resuming to guarantee:
     * - Immutable workflow snapshot parses cleanly and matches its recorded hash.
     * - Last valid intermediate file exists, has not been modified/corrupted (SHA-256 check),
     *   and passes real format validation.
     * - Next step accepts the intermediate category cleanly.
     * - Local storage is sufficient to continue.
     */
    suspend fun verifyCheckpointIntegrity(
        entity: WorkflowCheckpointEntity,
        validator: UniversalOutputValidator,
        resourceManager: MediaResourceManager? = null,
        currentPresetSteps: List<WorkflowStepConfig>? = null
    ): WorkflowCheckpointIntegrityReport = withContext(Dispatchers.IO) {
        val issues = mutableListOf<String>()
        val parsedSteps = runCatching {
            checkpointJson.decodeFromString<List<WorkflowStepConfig>>(entity.immutableStepsJson)
        }.getOrNull().orEmpty()

        val snapshotHash = if (parsedSteps.isNotEmpty()) {
            computeWorkflowDefinitionHash(entity.inputCategory, parsedSteps)
        } else ""
        val definitionValid = parsedSteps.isNotEmpty() &&
            (entity.definitionVersionHash.isBlank() || entity.definitionVersionHash == snapshotHash)
        if (!definitionValid) {
            issues += "Workflow definition snapshot is corrupted or version hash mismatch detected."
        }

        val matchesCurrentPreset = currentPresetSteps == null ||
            computeWorkflowDefinitionHash(entity.inputCategory, currentPresetSteps) == entity.definitionVersionHash
        if (!matchesCurrentPreset) {
            issues += "Preset definition was edited after this run started; resume uses the original immutable snapshot or you may restart."
        }

        val origFile = File(entity.originalInputPath)
        val canRestart = origFile.exists() && origFile.isFile && origFile.length() > 0L && parsedSteps.isNotEmpty()

        val interFile = File(entity.lastValidFilePath)
        val interExists = interFile.exists() && interFile.isFile && interFile.length() > 0L
        if (!interExists) {
            issues += "Last valid intermediate file is missing: ${interFile.name}"
        }

        val actualHash = if (interExists) computeFileSha256(interFile) else ""
        val hashVerified = interExists && (entity.lastValidFileSha256.isBlank() || entity.lastValidFileSha256 == actualHash)
        if (interExists && !hashVerified) {
            issues += "Intermediate file was modified or corrupted on disk since checkpoint save."
        }

        val contentValid = if (interExists && hashVerified) {
            val report = validator.validateOutput(interFile, origFile.takeIf { it.exists() })
            if (!report.isValid) {
                issues += "Intermediate file failed validation: ${report.summary}"
            }
            report.isValid
        } else false

        val remainingSteps = if (entity.nextStepIndex in parsedSteps.indices) {
            parsedSteps.drop(entity.nextStepIndex)
        } else emptyList()
        val missingRedactedPassword = remainingSteps.any {
            it.type == WorkflowStepType.PDF_PROTECT && it.param1.isBlank()
        }
        if (missingRedactedPassword) {
            issues += "Remaining Password Protect step requires re-entering the PDF password (redacted from disk for security)."
        }
        val nextCompatible = remainingSteps.isNotEmpty() &&
            !missingRedactedPassword &&
            validatePipeline(entity.currentCategory, remainingSteps).isValid
        if (remainingSteps.isEmpty()) {
            issues += "No remaining steps left to execute."
        } else if (!missingRedactedPassword && !nextCompatible) {
            val err = validatePipeline(entity.currentCategory, remainingSteps).errorMessage
            issues += "Next step incompatible with intermediate file: ${err ?: "Category mismatch"}"
        }

        val storageOk = if (resourceManager != null && interExists) {
            val est = (interFile.length() * 2L).coerceAtLeast(1024L * 1024L)
            val pre = resourceManager.checkStoragePreflight(interFile.parentFile ?: interFile, est)
            if (!pre.hasEnoughSpace) issues += pre.message
            pre.hasEnoughSpace
        } else true

        val resumable = definitionValid && interExists && hashVerified && contentValid && nextCompatible && storageOk
        val summary = if (resumable) {
            "Checkpoint verified — ready to resume at step ${entity.nextStepIndex + 1}/${parsedSteps.size}"
        } else {
            issues.firstOrNull() ?: "Checkpoint cannot be resumed safely."
        }

        WorkflowCheckpointIntegrityReport(
            isResumable = resumable,
            canRestartFromOriginal = canRestart,
            definitionValid = definitionValid,
            definitionMatchesCurrentPreset = matchesCurrentPreset,
            intermediateExists = interExists,
            intermediateHashVerified = hashVerified,
            intermediateContentValid = contentValid,
            nextStepCompatible = nextCompatible,
            storageAvailable = storageOk,
            issues = issues,
            summary = summary
        )
    }

    /**
     * Executes a workflow with full durable Room checkpointing after EVERY completed step,
     * preserving an immutable execution snapshot and durable intermediate files across process death.
     */
    suspend fun executeDurableWorkflow(
        workspaceRepo: WorkspaceRepository,
        inputFile: File,
        inputCategory: String,
        steps: List<WorkflowStepConfig>,
        presetName: String,
        presetId: Long? = null,
        projectId: Long? = null,
        tempFileProvider: (prefix: String, ext: String) -> File,
        finalOutputProvider: (baseName: String, ext: String) -> File,
        errorPolicy: WorkflowErrorPolicy = WorkflowErrorPolicy.STOP_ON_ERROR,
        isCancelled: () -> Boolean = { false },
        onStepProgress: (stepIndex: Int, totalSteps: Int, stepLabel: String) -> Unit = { _, _, _ -> },
        existingExecutionId: String? = null,
        startStepIndex: Int = 0,
        priorLogs: List<WorkflowStepLog> = emptyList(),
        priorSummaries: List<String> = emptyList(),
        originalInputPathOverride: String? = null,
        originalInputCategoryOverride: String? = null,
        definitionVersionHashOverride: String? = null,
        retryCount: Int = 0
    ): Result<WorkflowRunResult> = withContext(Dispatchers.IO) {
        val executionId = existingExecutionId ?: "wf_${UUID.randomUUID().toString().take(12)}"
        val now = System.currentTimeMillis()
        val origPath = originalInputPathOverride ?: inputFile.absolutePath
        val origFile = File(origPath)
        val origHash = computeFileSha256(origFile)
        val persistedInputCategory = (originalInputCategoryOverride ?: inputCategory).uppercase()
        val sanitizedSteps = sanitizeStepsForPersistence(steps)
        val stepsJson = checkpointJson.encodeToString(sanitizedSteps)
        val defHash = definitionVersionHashOverride?.takeIf { it.isNotBlank() }
            ?: computeWorkflowDefinitionHash(persistedInputCategory, sanitizedSteps)

        val initialCheckpoint = WorkflowCheckpointEntity(
            executionId = executionId,
            presetId = presetId,
            presetName = presetName,
            projectId = projectId,
            definitionVersionHash = defHash,
            immutableStepsJson = stepsJson,
            inputCategory = persistedInputCategory,
            originalInputPath = origPath,
            originalInputName = origFile.name,
            originalInputSha256 = origHash,
            currentCategory = inputCategory.uppercase(),
            lastValidFilePath = inputFile.absolutePath,
            lastValidFileSha256 = computeFileSha256(inputFile),
            nextStepIndex = startStepIndex,
            totalStepCount = steps.size,
            completedStepIndexesCsv = priorLogs.filter { it.succeeded }.joinToString(",") { it.stepIndex.toString() },
            stepLogsJson = checkpointJson.encodeToString(priorLogs),
            completedSummariesJson = checkpointJson.encodeToString(priorSummaries),
            errorPolicy = errorPolicy.name,
            status = "RUNNING",
            retryCount = retryCount,
            createdAt = now,
            updatedAt = now
        )
        workspaceRepo.upsertWorkflowCheckpoint(initialCheckpoint)

        var latestEntity = initialCheckpoint
        val res = executeWorkflow(
            inputFile = inputFile,
            inputCategory = inputCategory,
            steps = steps,
            tempFileProvider = tempFileProvider,
            finalOutputProvider = finalOutputProvider,
            errorPolicy = errorPolicy,
            isCancelled = isCancelled,
            onStepProgress = onStepProgress,
            startStepIndex = startStepIndex,
            priorLogs = priorLogs,
            priorSummaries = priorSummaries,
            originalInputPathOverride = origPath,
            executionId = executionId,
            onStepCompletedCheckpoint = { nextIdx, currentCat, validFile, logs, summaries ->
                val durableCopy = if (nextIdx < steps.size) {
                    workspaceRepo.copyToDurableCheckpointFile(executionId, nextIdx, validFile)
                } else validFile
                val fileHash = computeFileSha256(durableCopy)
                latestEntity = latestEntity.copy(
                    currentCategory = currentCat,
                    lastValidFilePath = durableCopy.absolutePath,
                    lastValidFileSha256 = fileHash,
                    nextStepIndex = nextIdx,
                    completedStepIndexesCsv = logs.filter { it.succeeded }.joinToString(",") { it.stepIndex.toString() },
                    stepLogsJson = checkpointJson.encodeToString(logs),
                    completedSummariesJson = checkpointJson.encodeToString(summaries),
                    status = if (nextIdx >= steps.size) "COMPLETED" else "RUNNING",
                    errorReason = null,
                    updatedAt = System.currentTimeMillis()
                )
                workspaceRepo.upsertWorkflowCheckpoint(latestEntity)
            }
        )

        res.onSuccess { runRes ->
            latestEntity = latestEntity.copy(
                currentCategory = runRes.outputCategory,
                lastValidFilePath = runRes.outputFile.absolutePath,
                lastValidFileSha256 = computeFileSha256(runRes.outputFile),
                nextStepIndex = steps.size,
                completedStepIndexesCsv = runRes.stepLogs.filter { it.succeeded }.joinToString(",") { it.stepIndex.toString() },
                stepLogsJson = checkpointJson.encodeToString(runRes.stepLogs),
                completedSummariesJson = checkpointJson.encodeToString(runRes.stepSummaries),
                validationSummary = "Completed ${runRes.stepsExecuted} step(s)",
                status = "COMPLETED",
                errorReason = null,
                updatedAt = System.currentTimeMillis()
            )
            workspaceRepo.upsertWorkflowCheckpoint(latestEntity)
        }.onFailure { err ->
            val ck = (err as? WorkflowExecutionException)?.checkpoint
            val durableFile = ck?.let { File(it.lastValidFilePath) }?.takeIf { it.exists() }?.let { f ->
                if (f.canonicalPath != origFile.canonicalPath) {
                    runCatching { workspaceRepo.copyToDurableCheckpointFile(executionId, ck.nextStepIndex, f) }.getOrDefault(f)
                } else f
            }
            val statusStr = if (isCancelled() || err.message?.contains("cancelled", true) == true) "CANCELLED" else "FAILED"
            latestEntity = latestEntity.copy(
                currentCategory = ck?.currentCategory ?: latestEntity.currentCategory,
                lastValidFilePath = durableFile?.absolutePath ?: latestEntity.lastValidFilePath,
                lastValidFileSha256 = durableFile?.let { computeFileSha256(it) } ?: latestEntity.lastValidFileSha256,
                nextStepIndex = ck?.nextStepIndex ?: latestEntity.nextStepIndex,
                completedStepIndexesCsv = (ck?.completedLogs ?: priorLogs).filter { it.succeeded }.joinToString(",") { it.stepIndex.toString() },
                stepLogsJson = checkpointJson.encodeToString(ck?.completedLogs ?: priorLogs),
                completedSummariesJson = checkpointJson.encodeToString(ck?.completedSummaries ?: priorSummaries),
                status = statusStr,
                errorReason = err.message ?: "Workflow execution failed",
                updatedAt = System.currentTimeMillis()
            )
            workspaceRepo.upsertWorkflowCheckpoint(latestEntity)
        }
        res
    }

    /**
     * Resumes a persisted [WorkflowCheckpointEntity] directly from Room storage (survives process death),
     * validating checkpoint integrity first and executing ONLY remaining steps from the immutable snapshot.
     */
    suspend fun resumeFromDurableCheckpoint(
        entity: WorkflowCheckpointEntity,
        workspaceRepo: WorkspaceRepository,
        validator: UniversalOutputValidator,
        resourceManager: MediaResourceManager? = null,
        tempFileProvider: (prefix: String, ext: String) -> File,
        finalOutputProvider: (baseName: String, ext: String) -> File,
        isCancelled: () -> Boolean = { false },
        onStepProgress: (stepIndex: Int, totalSteps: Int, stepLabel: String) -> Unit = { _, _, _ -> }
    ): Result<WorkflowRunResult> {
        val integrity = verifyCheckpointIntegrity(entity, validator, resourceManager)
        if (!integrity.isResumable) {
            return Result.failure(IllegalStateException("Cannot resume checkpoint: ${integrity.summary}"))
        }
        val immutableSteps = checkpointJson.decodeFromString<List<WorkflowStepConfig>>(entity.immutableStepsJson)
        val priorLogs = runCatching {
            checkpointJson.decodeFromString<List<WorkflowStepLog>>(entity.stepLogsJson)
        }.getOrDefault(emptyList()).filter { it.succeeded }
        val priorSummaries = runCatching {
            checkpointJson.decodeFromString<List<String>>(entity.completedSummariesJson)
        }.getOrDefault(emptyList())
        val policy = WorkflowErrorPolicy.entries.firstOrNull { it.name == entity.errorPolicy }
            ?: WorkflowErrorPolicy.STOP_ON_ERROR

        return executeDurableWorkflow(
            workspaceRepo = workspaceRepo,
            inputFile = File(entity.lastValidFilePath),
            inputCategory = entity.currentCategory,
            steps = immutableSteps,
            presetName = entity.presetName,
            presetId = entity.presetId,
            projectId = entity.projectId,
            tempFileProvider = tempFileProvider,
            finalOutputProvider = finalOutputProvider,
            errorPolicy = policy,
            isCancelled = isCancelled,
            onStepProgress = onStepProgress,
            existingExecutionId = entity.executionId,
            startStepIndex = entity.nextStepIndex,
            priorLogs = priorLogs,
            priorSummaries = priorSummaries,
            originalInputPathOverride = entity.originalInputPath,
            originalInputCategoryOverride = entity.inputCategory,
            definitionVersionHashOverride = entity.definitionVersionHash,
            retryCount = entity.retryCount + 1
        )
    }

    /**
     * Executes a sequential multi-step pipeline on a single input file across all studios,
     * with conditional step branching, error policy handling, safe cancellation, checkpointed
     * intermediate preservation on failure, and step logging.
     */
    suspend fun executeWorkflow(
        inputFile: File,
        inputCategory: String,
        steps: List<WorkflowStepConfig>,
        tempFileProvider: (prefix: String, ext: String) -> File,
        finalOutputProvider: (baseName: String, ext: String) -> File,
        errorPolicy: WorkflowErrorPolicy = WorkflowErrorPolicy.STOP_ON_ERROR,
        isCancelled: () -> Boolean = { false },
        onStepProgress: (stepIndex: Int, totalSteps: Int, stepLabel: String) -> Unit = { _, _, _ -> },
        startStepIndex: Int = 0,
        priorLogs: List<WorkflowStepLog> = emptyList(),
        priorSummaries: List<String> = emptyList(),
        originalInputPathOverride: String? = null,
        executionId: String = "wf_${UUID.randomUUID().toString().take(12)}",
        onStepCompletedCheckpoint: (suspend (nextStepIndex: Int, currentCat: String, validFile: File, logs: List<WorkflowStepLog>, summaries: List<String>) -> Unit)? = null
    ): Result<WorkflowRunResult> = withContext(Dispatchers.IO) {
        runCatching {
            val remainingSteps = if (startStepIndex == 0) steps else steps.drop(startStepIndex)
            val validation = validatePipeline(inputCategory, remainingSteps)
            require(validation.isValid) { validation.errorMessage ?: "Invalid workflow configuration." }
            require(inputFile.exists() && inputFile.length() > 0L) { "Input file does not exist or is empty." }

            var currentFile = inputFile
            var currentCat = inputCategory.uppercase()
            val temps = mutableListOf<File>()
            val summaries = priorSummaries.toMutableList()
            val logs = priorLogs.toMutableList()
            var lastWrittenTarget: File? = null
            var skippedCount = priorLogs.count { it.skipped }
            val origPath = originalInputPathOverride ?: inputFile.absolutePath
            var preservedCheckpointFile: File? = null

            try {
                for (offset in remainingSteps.indices) {
                    val idx = startStepIndex + offset
                    val step = remainingSteps[offset]
                    if (isCancelled()) {
                        preservedCheckpointFile = currentFile
                        val reason = "Workflow cancelled by user before step ${idx + 1} (${step.type.label})."
                        throw WorkflowExecutionException(
                            reason,
                            WorkflowCheckpoint(
                                originalInputPath = origPath,
                                lastValidFilePath = currentFile.absolutePath,
                                currentCategory = currentCat,
                                nextStepIndex = idx,
                                steps = steps,
                                completedLogs = logs.toList(),
                                completedSummaries = summaries.toList(),
                                errorReason = reason,
                                executionId = executionId
                            )
                        )
                    }
                    onStepProgress(idx, steps.size, step.type.label)
                    val isLast = idx == steps.lastIndex
                    val outExt = resolveStepOutputExtension(step, currentFile)
                    val targetFile = if (isLast) {
                        finalOutputProvider("${File(origPath).nameWithoutExtension}_workflow", outExt)
                    } else {
                        tempFileProvider("wf_step_${idx}", outExt).also { temps += it }
                    }
                    lastWrittenTarget = targetFile

                    // Evaluate conditional rule before executing step
                    val (conditionMet, conditionReason) = evaluateCondition(step.condition, currentFile)
                    if (!conditionMet) {
                        skippedCount++
                        if (isLast) {
                            currentFile.copyTo(targetFile, overwrite = true)
                            currentFile = targetFile
                        }
                        logs += WorkflowStepLog(idx, step.type.label, true, 0L, conditionReason, skipped = true)
                        summaries += "${idx + 1}. ${step.type.label}: $conditionReason"
                        onStepCompletedCheckpoint?.invoke(idx + 1, currentCat, currentFile, logs.toList(), summaries.toList())
                        continue
                    }

                    val maxAttempts = if (errorPolicy == WorkflowErrorPolicy.RETRY_ONCE) 2 else 1
                    var attempt = 0
                    var stepSummary = ""
                    var lastErr: Throwable? = null
                    val startMs = System.currentTimeMillis()

                    while (attempt < maxAttempts) {
                        attempt++
                        if (isCancelled()) {
                            preservedCheckpointFile = currentFile
                            val reason = "Workflow cancelled by user during step ${idx + 1} (${step.type.label})."
                            throw WorkflowExecutionException(
                                reason,
                                WorkflowCheckpoint(
                                    originalInputPath = origPath,
                                    lastValidFilePath = currentFile.absolutePath,
                                    currentCategory = currentCat,
                                    nextStepIndex = idx,
                                    steps = steps,
                                    completedLogs = logs.toList(),
                                    completedSummaries = summaries.toList(),
                                    errorReason = reason,
                                    executionId = executionId
                                )
                            )
                        }
                        val runRes = runCatching {
                            executeSingleStep(step, currentFile, targetFile, outExt)
                        }
                        if (runRes.isSuccess) {
                            stepSummary = runRes.getOrThrow()
                            lastErr = null
                            break
                        } else {
                            lastErr = runRes.exceptionOrNull()
                            runCatching { if (targetFile.exists()) targetFile.delete() }
                        }
                    }

                    val elapsed = System.currentTimeMillis() - startMs
                    if (lastErr != null) {
                        val reason = "Step ${idx + 1} (${step.type.label}) failed: ${lastErr.message ?: "Unknown error"}"
                        logs += WorkflowStepLog(idx, step.type.label, false, elapsed, reason)
                        preservedCheckpointFile = currentFile
                        throw WorkflowExecutionException(
                            reason,
                            WorkflowCheckpoint(
                                originalInputPath = origPath,
                                lastValidFilePath = currentFile.absolutePath,
                                currentCategory = currentCat,
                                nextStepIndex = idx,
                                steps = steps,
                                completedLogs = logs.toList(),
                                completedSummaries = summaries.toList(),
                                errorReason = reason,
                                executionId = executionId
                            )
                        )
                    }

                    require(targetFile.exists() && targetFile.length() > 0L) {
                        "Step ${idx + 1} (${step.type.label}) produced an empty or missing output."
                    }

                    logs += WorkflowStepLog(idx, step.type.label, true, elapsed, stepSummary)
                    summaries += "${idx + 1}. ${step.type.label}: $stepSummary"
                    currentFile = targetFile
                    currentCat = step.type.outputsCategory
                    onStepCompletedCheckpoint?.invoke(idx + 1, currentCat, currentFile, logs.toList(), summaries.toList())
                }

                WorkflowRunResult(
                    outputFile = currentFile,
                    outputCategory = currentCat,
                    stepsExecuted = steps.size - skippedCount,
                    stepSummaries = summaries,
                    stepLogs = logs,
                    skippedStepCount = skippedCount,
                    executionId = executionId
                )
            } catch (t: Throwable) {
                lastWrittenTarget?.let { f ->
                    if (f.absolutePath != inputFile.absolutePath &&
                        f.absolutePath != preservedCheckpointFile?.absolutePath &&
                        f.exists()
                    ) {
                        runCatching { f.delete() }
                    }
                }
                throw t
            } finally {
                temps.forEach {
                    if (it.absolutePath != currentFile.absolutePath &&
                        it.absolutePath != preservedCheckpointFile?.absolutePath
                    ) {
                        runCatching { it.delete() }
                    }
                }
            }
        }
    }

    /**
     * Resumes a failed or interrupted workflow from its preserved checkpoint without
     * re-executing previously completed steps.
     */
    suspend fun resumeWorkflowFromCheckpoint(
        checkpoint: WorkflowCheckpoint,
        updatedSteps: List<WorkflowStepConfig> = checkpoint.steps,
        tempFileProvider: (prefix: String, ext: String) -> File,
        finalOutputProvider: (baseName: String, ext: String) -> File,
        errorPolicy: WorkflowErrorPolicy = WorkflowErrorPolicy.STOP_ON_ERROR,
        isCancelled: () -> Boolean = { false },
        onStepProgress: (stepIndex: Int, totalSteps: Int, stepLabel: String) -> Unit = { _, _, _ -> }
    ): Result<WorkflowRunResult> {
        val resumeFile = File(checkpoint.lastValidFilePath)
        if (!resumeFile.exists() || resumeFile.length() <= 0L) {
            return Result.failure(IllegalStateException("Checkpoint intermediate file no longer exists on disk."))
        }
        return executeWorkflow(
            inputFile = resumeFile,
            inputCategory = checkpoint.currentCategory,
            steps = updatedSteps,
            tempFileProvider = tempFileProvider,
            finalOutputProvider = finalOutputProvider,
            errorPolicy = errorPolicy,
            isCancelled = isCancelled,
            onStepProgress = onStepProgress,
            startStepIndex = checkpoint.nextStepIndex,
            priorLogs = checkpoint.completedLogs.filter { it.succeeded },
            priorSummaries = checkpoint.completedSummaries,
            originalInputPathOverride = checkpoint.originalInputPath
        )
    }

    private fun resolveStepOutputExtension(step: WorkflowStepConfig, currentFile: File): String = when (step.type) {
        WorkflowStepType.IMG_TO_PDF,
        WorkflowStepType.DOC_TO_PDF,
        WorkflowStepType.SHEET_TO_PDF,
        WorkflowStepType.SLIDE_PPTX_TO_PDF -> "pdf"
        WorkflowStepType.DOC_TO_DOCX,
        WorkflowStepType.IMG_TO_DOCX -> "docx"
        WorkflowStepType.SHEET_CSV_TO_XLSX -> "xlsx"
        WorkflowStepType.SHEET_FILTER_DEDUP -> if (currentFile.extension.equals("xlsx", true)) "xlsx" else "csv"
        WorkflowStepType.SHEET_XLSX_TO_CSV,
        WorkflowStepType.PDF_TO_CSV -> "csv"
        WorkflowStepType.DOC_CLEAN_TEXT -> currentFile.extension.lowercase().ifBlank { "txt" }
        WorkflowStepType.DOC_FORMAT_MD -> "md"
        WorkflowStepType.VID_TRIM, WorkflowStepType.VID_MUTE, WorkflowStepType.VID_ROTATE -> "mp4"
        WorkflowStepType.VID_EXTRACT_AUDIO -> "m4a"
        WorkflowStepType.AUD_TRIM,
        WorkflowStepType.AUD_TRIM_SILENCE,
        WorkflowStepType.AUD_FADE,
        WorkflowStepType.AUD_EQ_VOICE,
        WorkflowStepType.AUD_NORMALIZE,
        WorkflowStepType.AUD_SPEED -> "wav"
        WorkflowStepType.ANY_TO_ZIP -> "zip"
        WorkflowStepType.IMG_COMPRESS, WorkflowStepType.IMG_CONVERT -> when (step.param1.uppercase()) {
            "PNG" -> "png"
            "WEBP" -> "webp"
            else -> "jpg"
        }
        WorkflowStepType.IMG_STRIP_EXIF, WorkflowStepType.IMG_RESIZE, WorkflowStepType.IMG_FILTER ->
            currentFile.extension.lowercase().ifBlank { "jpg" }
        else -> "pdf"
    }

    private suspend fun executeSingleStep(
        step: WorkflowStepConfig,
        currentFile: File,
        targetFile: File,
        outExt: String
    ): String = when (step.type) {
        WorkflowStepType.IMG_STRIP_EXIF -> {
            imageEngine.stripExifMetadata(currentFile, targetFile).getOrThrow()
            "Stripped EXIF metadata"
        }
        WorkflowStepType.IMG_RESIZE -> {
            val maxW = step.param1.toIntOrNull()?.coerceIn(200, 4096) ?: 1600
            val fmt = if (outExt == "png") ImageExportFormat.PNG else ImageExportFormat.JPEG
            val rep = imageEngine.exportEditedImage(
                sourceFile = currentFile,
                outputFile = targetFile,
                spec = ImageEditSpec(resizeMaxWidth = maxW),
                format = fmt,
                quality = 90
            ).getOrThrow()
            "Resized to ${rep.width}×${rep.height}px"
        }
        WorkflowStepType.IMG_FILTER -> {
            val preset = ImageFilterPreset.entries.firstOrNull {
                it.name.equals(step.param1, ignoreCase = true)
            } ?: ImageFilterPreset.CRISP_DOC
            val fmt = if (outExt == "png") ImageExportFormat.PNG else ImageExportFormat.JPEG
            imageEngine.exportEditedImage(
                sourceFile = currentFile,
                outputFile = targetFile,
                spec = ImageEditSpec(filter = preset),
                format = fmt,
                quality = 90
            ).getOrThrow()
            "Applied ${preset.label} filter"
        }
        WorkflowStepType.IMG_COMPRESS, WorkflowStepType.IMG_CONVERT -> {
            val fmt = when (step.param1.uppercase()) {
                "PNG" -> ImageExportFormat.PNG
                "WEBP" -> ImageExportFormat.WEBP
                else -> ImageExportFormat.JPEG
            }
            val q = step.param2.toIntOrNull()?.coerceIn(25, 100) ?: if (step.type == WorkflowStepType.IMG_CONVERT) 92 else 78
            val rep = imageEngine.exportEditedImage(
                sourceFile = currentFile,
                outputFile = targetFile,
                spec = ImageEditSpec(),
                format = fmt,
                quality = q
            ).getOrThrow()
            "${fmt.label}: ${PdfValidationAndIo.formatBytes(rep.originalBytes)} → ${PdfValidationAndIo.formatBytes(rep.resultingBytes)}"
        }
        WorkflowStepType.IMG_TO_PDF -> {
            pageEngine.imagesToPdf(
                images = listOf(ImagePageInput(filePath = currentFile.absolutePath)),
                outputFilesProvider = { targetFile }
            )
            "Converted image to PDF"
        }
        WorkflowStepType.IMG_TO_DOCX -> {
            val title = step.param1.ifBlank { currentFile.nameWithoutExtension }
            val docEngine = richDocEngine
            if (docEngine != null) {
                val model = RichDocumentModel(
                    title = title,
                    blocks = listOf(
                        DocBlock.Paragraph(
                            runs = listOf(DocTextRun(title, bold = true, fontSizePt = 18f)),
                            headingLevel = 1
                        ),
                        DocBlock.Image(
                            localFilePath = currentFile.absolutePath,
                            caption = currentFile.name,
                            mimeType = StudioMediaCategory.mimeForExtension(currentFile.extension)
                        )
                    )
                )
                docEngine.exportToDocx(model, targetFile).getOrThrow()
                "Embedded image into DOCX document"
            } else {
                docTextEngine.exportTextToDocx("Image reference: ${currentFile.name}", targetFile, title).getOrThrow()
                "Packaged DOCX document"
            }
        }
        WorkflowStepType.PDF_REMOVE_BLANKS -> {
            val analysis = pageEngine.analyzeBlankPages(currentFile, sensitivity = 0.015f)
            val blanks = analysis.filter { it.selectedForDeletion }.map { it.pageIndex }.toSet()
            if (blanks.isEmpty() || blanks.size >= analysis.size) {
                currentFile.copyTo(targetFile, overwrite = true)
                "No blank pages removed"
            } else {
                pageEngine.deletePages(currentFile, targetFile, blanks)
                "Removed ${blanks.size} blank page(s)"
            }
        }
        WorkflowStepType.PDF_ROTATE -> {
            val deg = step.param1.toIntOrNull() ?: 90
            val pageCount = PDDocument.load(currentFile).use { it.numberOfPages }
            val rotMap = (0 until pageCount).associateWith { deg }
            pageEngine.rotatePages(currentFile, targetFile, rotMap)
            "Rotated $pageCount page(s) by ${deg}°"
        }
        WorkflowStepType.PDF_WATERMARK -> {
            val wm = step.param1.ifBlank { "CONFIDENTIAL" }
            val p = signCleanEngine.applyWatermark(currentFile, targetFile, text = wm)
            "Watermarked $p page(s) with \"$wm\""
        }
        WorkflowStepType.PDF_PAGE_NUMBERS -> {
            val p = signCleanEngine.addPageNumbers(currentFile, targetFile)
            "Numbered $p page(s)"
        }
        WorkflowStepType.PDF_SCRUB_METADATA -> {
            val (p, actions) = signCleanEngine.cleanDocument(currentFile, targetFile)
            "Scrubbed hidden info across $p page(s) (${actions.size} categories)"
        }
        WorkflowStepType.PDF_COMPRESS -> {
            val level = CompressionLevel.entries.firstOrNull {
                it.name.equals(step.param1, ignoreCase = true)
            } ?: CompressionLevel.MEDIUM
            val rep = optSecEngine.compressPdf(currentFile, targetFile, level)
            "Compressed ${PdfValidationAndIo.formatBytes(rep.originalBytes)} → ${PdfValidationAndIo.formatBytes(rep.resultingBytes)}"
        }
        WorkflowStepType.PDF_PROTECT -> {
            val pwd = step.param1.ifBlank { error("Password is required for the Password Protect step.") }
            optSecEngine.protectPdf(
                sourceFile = currentFile,
                outputFile = targetFile,
                userOpenPassword = pwd,
                ownerPermissionPassword = pwd
            )
            "Encrypted PDF with AES password protection"
        }
        WorkflowStepType.VID_TRIM -> {
            val startSec = step.param1.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
            val endSec = step.param2.toDoubleOrNull()?.coerceAtLeast(startSec + 0.5) ?: (startSec + 10.0)
            videoEngine.processVideoLossless(
                inputFile = currentFile,
                outputFile = targetFile,
                startMs = (startSec * 1000).toLong(),
                endMs = (endSec * 1000).toLong()
            ).getOrThrow()
            "Trimmed video (${"%.1f".format(startSec)}s–${"%.1f".format(endSec)}s)"
        }
        WorkflowStepType.VID_MUTE -> {
            videoEngine.processVideoLossless(currentFile, targetFile, muteAudio = true).getOrThrow()
            "Muted audio track losslessly"
        }
        WorkflowStepType.VID_ROTATE -> {
            val deg = step.param1.toIntOrNull() ?: 90
            videoEngine.processVideoLossless(currentFile, targetFile, extraRotationDegrees = deg).getOrThrow()
            "Rotated video orientation by ${deg}°"
        }
        WorkflowStepType.VID_EXTRACT_AUDIO -> {
            videoEngine.extractAudioTrack(currentFile, targetFile).getOrThrow()
            "Extracted audio track (M4A)"
        }
        WorkflowStepType.AUD_TRIM -> {
            val startSec = step.param1.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
            val endSec = step.param2.toDoubleOrNull()?.coerceAtLeast(startSec + 0.2) ?: (startSec + 5.0)
            val rep = audioEngine.processAudioToWav(
                inputFile = currentFile,
                outputWav = targetFile,
                trimStartMs = (startSec * 1000).toLong(),
                trimEndMs = (endSec * 1000).toLong()
            ).getOrThrow()
            "Trimmed audio to ${rep.durationMs / 1000.0}s"
        }
        WorkflowStepType.AUD_TRIM_SILENCE -> {
            val rep = audioEngine.processAudioToWav(currentFile, targetFile, trimSilence = true).getOrThrow()
            "Trimmed silence (${rep.durationMs / 1000.0}s)"
        }
        WorkflowStepType.AUD_FADE -> {
            val fadeInMs = step.param1.toLongOrNull()?.coerceIn(0L, 5000L) ?: 300L
            val fadeOutMs = step.param2.toLongOrNull()?.coerceIn(0L, 5000L) ?: 400L
            val pcm = audioEngine.decodeToPcm16(currentFile).getOrThrow()
            val faded = audioMultitrackEngine.applyFadesPcm(pcm, fadeInMs, fadeOutMs)
            audioEngine.writeWavPcm(faded, targetFile)
            "Applied ${fadeInMs}ms fade-in & ${fadeOutMs}ms fade-out"
        }
        WorkflowStepType.AUD_EQ_VOICE -> {
            var pcm = audioEngine.decodeToPcm16(currentFile).getOrThrow()
            pcm = audioMultitrackEngine.applyNoiseGatePcm(pcm, 0.025f)
            pcm = audioMultitrackEngine.applyThreeBandEqPcm(pcm, lowDb = -2.5f, midDb = 2.5f, highDb = 3.0f)
            pcm = audioMultitrackEngine.applyCompressorPcm(pcm, thresholdDb = -16f, ratio = 3.2f)
            pcm = audioEngine.normalizePcm(pcm)
            audioEngine.writeWavPcm(pcm, targetFile)
            "Applied Voice Clarity EQ, noise gate & compression"
        }
        WorkflowStepType.AUD_NORMALIZE -> {
            val rep = audioEngine.processAudioToWav(currentFile, targetFile, normalize = true).getOrThrow()
            "Normalized peak volume (${rep.sampleRate} Hz)"
        }
        WorkflowStepType.AUD_SPEED -> {
            val speed = step.param1.toFloatOrNull()?.coerceIn(0.5f, 2.0f) ?: 1.25f
            val rep = audioEngine.processAudioToWav(currentFile, targetFile, speedFactor = speed).getOrThrow()
            "Adjusted speed to ${"%.2f".format(speed)}x (${rep.durationMs / 1000.0}s)"
        }
        WorkflowStepType.DOC_CLEAN_TEXT -> {
            val raw = currentFile.readText()
            val cleaned = docTextEngine.cleanText(raw, removeDuplicateLines = step.param1.equals("dedup", true))
            targetFile.writeText(cleaned)
            "Cleaned text (${docTextEngine.computeStats(cleaned).words} words)"
        }
        WorkflowStepType.DOC_FORMAT_MD -> {
            val raw = currentFile.readText()
            val formatted = docTextEngine.formatMarkdown(raw)
            targetFile.writeText(formatted)
            "Formatted Markdown headings & lists"
        }
        WorkflowStepType.PDF_TO_CSV -> {
            val extracted = editFormEngine.extractText(currentFile)
            val lines = extracted.toSortedMap().values
                .flatMap { it.lines() }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val csvContent = buildString {
                if (lines.isEmpty()) {
                    appendLine("Page,Content")
                    appendLine("1,\"\"")
                } else {
                    lines.forEach { line ->
                        val cols = line.split(Regex("\\s{2,}|\\t")).map { cell ->
                            val clean = cell.trim()
                            if (clean.contains(',') || clean.contains('"')) {
                                "\"${clean.replace("\"", "\"\"")}\""
                            } else clean
                        }
                        appendLine(cols.joinToString(","))
                    }
                }
            }
            targetFile.writeText(csvContent)
            "Extracted ${lines.size} tabular line(s) to CSV"
        }
        WorkflowStepType.DOC_TO_PDF -> {
            if (currentFile.extension.equals("docx", ignoreCase = true) && richDocEngine != null) {
                val model = richDocEngine.loadDocument(currentFile).getOrThrow()
                richDocEngine.exportToPdf(model, targetFile).getOrThrow()
                "Rendered rich DOCX (${model.wordCount()} words) to PDF"
            } else {
                val raw = currentFile.readText()
                val title = step.param1.ifBlank { currentFile.nameWithoutExtension }
                val pages = docTextEngine.exportTextToPdf(raw, targetFile, title).getOrThrow()
                "Rendered $pages-page PDF"
            }
        }
        WorkflowStepType.DOC_TO_DOCX -> {
            val raw = currentFile.readText()
            val title = step.param1.ifBlank { currentFile.nameWithoutExtension }
            docTextEngine.exportTextToDocx(raw, targetFile, title).getOrThrow()
            "Packaged DOCX document"
        }
        WorkflowStepType.SHEET_FILTER_DEDUP -> {
            val wb = spreadsheetEngine.loadWorkbook(currentFile).getOrThrow()
            val active = wb.activeSheet
            val seen = LinkedHashSet<String>()
            val keptRows = mutableListOf<Int>()
            for (r in 0 until active.rowCount) {
                val rowVals = (0 until active.colCount).map { c -> active.cellAt(r, c)?.rawInput.orEmpty().trim() }
                if (rowVals.all { it.isBlank() }) continue
                val sig = rowVals.joinToString("\u001F")
                if (r == 0 || seen.add(sig)) keptRows += r
            }
            val newCells = mutableMapOf<String, CellData>()
            keptRows.forEachIndexed { newR, oldR ->
                for (c in 0 until active.colCount) {
                    active.cellAt(oldR, c)?.let { newCells[active.cellKey(newR, c)] = it }
                }
            }
            val dedupSheet = active.copy(rowCount = keptRows.size.coerceAtLeast(1), cells = newCells)
            val dedupWb = wb.copy(sheets = wb.sheets.mapIndexed { i, s -> if (i == wb.activeSheetIndex) dedupSheet else s })
            if (outExt == "xlsx") {
                spreadsheetEngine.exportToXlsx(dedupWb, targetFile).getOrThrow()
            } else {
                spreadsheetEngine.exportToCsv(dedupWb, targetFile).getOrThrow()
            }
            "Deduplicated rows (${active.rowCount} → ${keptRows.size} unique)"
        }
        WorkflowStepType.SHEET_CSV_TO_XLSX -> {
            val wb = spreadsheetEngine.loadWorkbook(currentFile).getOrThrow()
            spreadsheetEngine.exportToXlsx(wb, targetFile).getOrThrow()
            "Converted spreadsheet to XLSX (${wb.sheets.size} sheet(s))"
        }
        WorkflowStepType.SHEET_XLSX_TO_CSV -> {
            val wb = spreadsheetEngine.loadWorkbook(currentFile).getOrThrow()
            spreadsheetEngine.exportToCsv(wb, targetFile).getOrThrow()
            "Exported active sheet \"${wb.activeSheet.name}\" to CSV"
        }
        WorkflowStepType.SHEET_TO_PDF -> {
            val wb = spreadsheetEngine.loadWorkbook(currentFile).getOrThrow()
            spreadsheetEngine.exportToPdf(wb, targetFile).getOrThrow()
            "Rendered spreadsheet (${wb.sheets.size} sheet(s)) to PDF report"
        }
        WorkflowStepType.SLIDE_PPTX_TO_PDF -> {
            val pEngine = presentationEngine ?: error("Presentation engine is not available in this workflow context.")
            val deck = pEngine.loadPresentation(currentFile).getOrThrow()
            pEngine.exportToPdf(deck, targetFile).getOrThrow()
            "Rendered ${deck.slides.size}-slide presentation to PDF"
        }
        WorkflowStepType.ANY_TO_ZIP -> {
            fileUtilsEngine.createZipArchive(listOf(currentFile), targetFile).getOrThrow()
            "Archived into ${targetFile.name}"
        }
    }
}
