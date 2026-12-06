package com.example.engine

import com.example.data.local.WorkspaceRepository
import com.example.domain.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

data class BatchQueueUiState(
    val items: List<BatchQueueItem> = emptyList(),
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val overallProgress: Float = 0f,
    val outputSubfolderName: String = "BatchExports",
    val summaryReport: BatchSummaryReport = BatchSummaryReport(0, 0, 0, 0, false)
)

class BatchQueueManager(
    private val workspaceRepo: WorkspaceRepository,
    private val pageEngine: PdfPageEngine,
    private val editEngine: PdfEditAndFormEngine,
    private val optSecEngine: PdfOptimizeSecurityEngine,
    private val signCleanEngine: PdfSignPersonalizeCleanupEngine,
    private val imageEngine: ImageStudioEngine,
    private val videoEngine: VideoStudioEngine = VideoStudioEngine(),
    private val audioEngine: AudioStudioEngine = AudioStudioEngine(),
    private val docTextEngine: DocumentTextStudioEngine = DocumentTextStudioEngine(),
    private val richDocEngine: RichDocumentEngine? = null,
    private val spreadsheetEngine: SpreadsheetStudioEngine = SpreadsheetStudioEngine(),
    private val outputValidator: UniversalOutputValidator = UniversalOutputValidator(videoEngine, audioEngine),
    private val resourceManager: MediaResourceManager? = null,
    private val workflowEngine: WorkflowEngine? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    private var lastWatermarkText: String = "CONFIDENTIAL"
    private var lastHeaderText: String = "Forge Studio · {date}"
    private var lastFooterText: String = "Page {page} of {total}"
    private var lastCompressionLevel: CompressionLevel = CompressionLevel.MEDIUM
    private var lastWorkflowInputCategory: String = "PDF"
    private var lastWorkflowSteps: List<WorkflowStepConfig> = emptyList()

    private val _state = MutableStateFlow(BatchQueueUiState())
    val state: StateFlow<BatchQueueUiState> = _state.asStateFlow()

    fun enqueueFiles(
        files: List<Pair<String, String>>, // (path, name)
        operation: BatchOperationType,
        watermarkText: String = "CONFIDENTIAL",
        headerText: String = "Forge Studio · {date}",
        footerText: String = "Page {page} of {total}",
        compressionLevel: CompressionLevel = CompressionLevel.MEDIUM,
        outputSubfolder: String = "BatchExports",
        perFileSuffixes: Map<String, String> = emptyMap(),
        workflowInputCategory: String = "PDF",
        workflowSteps: List<WorkflowStepConfig> = emptyList()
    ) {
        lastWatermarkText = watermarkText
        lastHeaderText = headerText
        lastFooterText = footerText
        lastCompressionLevel = compressionLevel
        if (workflowSteps.isNotEmpty()) {
            lastWorkflowInputCategory = workflowInputCategory
            lastWorkflowSteps = workflowSteps
        }

        val newItems = files.mapIndexed { idx, (path, name) ->
            BatchQueueItem(
                id = "batch_${System.currentTimeMillis()}_$idx",
                sourcePath = path,
                fileName = name,
                operation = operation,
                customSuffix = perFileSuffixes[path].orEmpty(),
                workflowInputCategory = if (operation == BatchOperationType.RUN_WORKFLOW_PRESET) workflowInputCategory else "",
                workflowSteps = if (operation == BatchOperationType.RUN_WORKFLOW_PRESET) workflowSteps else emptyList()
            )
        }
        _state.update {
            it.copy(
                items = it.items + newItems,
                outputSubfolderName = outputSubfolder.ifBlank { "BatchExports" }
            )
        }
        recomputeOverallProgress()
        startQueue(watermarkText, headerText, footerText, compressionLevel)
    }

    /**
     * Synchronous/suspending batch execution helper for deterministic verification and tests.
     * Processes each item independently, validates every output with UniversalOutputValidator,
     * isolates failures, and returns an accurate BatchSummaryReport.
     */
    suspend fun processBatchNow(
        files: List<Pair<String, String>>,
        operation: BatchOperationType,
        watermarkText: String = "CONFIDENTIAL",
        headerText: String = "Forge Studio · {date}",
        footerText: String = "Page {page} of {total}",
        compressionLevel: CompressionLevel = CompressionLevel.MEDIUM,
        outputSubfolder: String = "BatchExports",
        perFileSuffixes: Map<String, String> = emptyMap(),
        workflowInputCategory: String = "PDF",
        workflowSteps: List<WorkflowStepConfig> = emptyList()
    ): BatchSummaryReport = withContext(Dispatchers.IO) {
        if (workflowSteps.isNotEmpty()) {
            lastWorkflowInputCategory = workflowInputCategory
            lastWorkflowSteps = workflowSteps
        }
        val outDir = File(workspaceRepo.exportsDir, outputSubfolder.ifBlank { "BatchExports" }).apply { mkdirs() }
        val newItems = files.mapIndexed { idx, (path, name) ->
            BatchQueueItem(
                id = "batch_sync_${System.currentTimeMillis()}_$idx",
                sourcePath = path,
                fileName = name,
                operation = operation,
                customSuffix = perFileSuffixes[path].orEmpty(),
                workflowInputCategory = if (operation == BatchOperationType.RUN_WORKFLOW_PRESET) workflowInputCategory else "",
                workflowSteps = if (operation == BatchOperationType.RUN_WORKFLOW_PRESET) workflowSteps else emptyList()
            )
        }
        _state.update { it.copy(items = newItems, isRunning = true, isPaused = false, outputSubfolderName = outputSubfolder) }
        for (item in newItems) {
            processSingleItem(item, outDir, watermarkText, headerText, footerText, compressionLevel)
        }
        _state.update { it.copy(isRunning = false, isPaused = false) }
        recomputeOverallProgress()
        _state.value.summaryReport
    }

    fun startQueue(
        watermarkText: String = lastWatermarkText,
        headerText: String = lastHeaderText,
        footerText: String = lastFooterText,
        compressionLevel: CompressionLevel = lastCompressionLevel
    ) {
        if (activeJob?.isActive == true) {
            _state.update { it.copy(isPaused = false) }
            return
        }
        activeJob = scope.launch {
            val started = resourceManager?.beginOperation(
                operationId = "batch_queue",
                studioLabel = "Batch Queue",
                title = "Batch Queue",
                phase = StudioWorkflowPhase.PROCESSING,
                priority = OperationPriority.BACKGROUND,
                onCancel = { cancelAll() }
            ) ?: true
            if (!started) {
                _state.update { it.copy(isRunning = false) }
                return@launch
            }
            _state.update { it.copy(isRunning = true, isPaused = false) }
            val outDir = File(workspaceRepo.exportsDir, _state.value.outputSubfolderName).apply { mkdirs() }

            try {
                while (isActive) {
                    while (_state.value.isPaused && isActive) {
                        delay(200)
                    }
                    val next = _state.value.items.firstOrNull { it.status == BatchItemStatus.QUEUED } ?: break

                    // Resource-aware background admission scheduling
                    if (resourceManager != null) {
                        var admitted = false
                        var rejectedReason: String? = null
                        while (isActive && !admitted && rejectedReason == null) {
                            val srcBytes = runCatching { File(next.sourcePath).length() }.getOrDefault(0L)
                            val decision = resourceManager.evaluateOperationAdmission(
                                estimate = OperationWorkloadEstimate(
                                    estimatedOutputBytes = (srcBytes * 2L).coerceAtLeast(1024L * 1024L),
                                    priority = OperationPriority.BACKGROUND
                                ),
                                targetDir = outDir
                            )
                            when (decision.outcome) {
                                OperationAdmissionOutcome.ADMITTED,
                                OperationAdmissionOutcome.THROTTLED_DEGRADE -> admitted = true
                                OperationAdmissionOutcome.QUEUED_WAIT -> {
                                    updateItem(next.id) { it.copy(message = "Waiting for active studio operation…") }
                                    resourceManager.updateOperation(
                                        operationId = "batch_queue",
                                        progress = _state.value.overallProgress,
                                        detail = decision.reason
                                    )
                                    delay(350)
                                }
                                OperationAdmissionOutcome.REJECTED_RESOURCE -> {
                                    rejectedReason = decision.reason
                                }
                            }
                        }
                        if (rejectedReason != null) {
                            updateItem(next.id) {
                                it.copy(
                                    status = BatchItemStatus.FAILED,
                                    progress = 0f,
                                    message = rejectedReason,
                                    validated = false
                                )
                            }
                            recomputeOverallProgress()
                            continue
                        }
                    }

                    processSingleItem(next, outDir, watermarkText, headerText, footerText, compressionLevel)
                    recomputeOverallProgress()
                    resourceManager?.updateOperation(
                        operationId = "batch_queue",
                        progress = _state.value.overallProgress,
                        detail = "Processing ${next.fileName}"
                    )
                }
            } finally {
                _state.update { it.copy(isRunning = false, isPaused = false) }
                recomputeOverallProgress()
                resourceManager?.finishOperation("batch_queue", StudioWorkflowPhase.COMPLETED)
            }
        }
    }

    private suspend fun processSingleItem(
        next: BatchQueueItem,
        outDir: File,
        watermarkText: String,
        headerText: String,
        footerText: String,
        compressionLevel: CompressionLevel
    ) {
        updateItem(next.id) { it.copy(status = BatchItemStatus.RUNNING, progress = 0.1f, message = "Processing locally…") }
        val producedFiles = mutableListOf<File>()
        try {
            val src = File(next.sourcePath)
            require(src.exists() && src.length() > 0L) { "Source file is missing or empty." }
            val base = src.nameWithoutExtension
            val suffix = next.customSuffix.trim().ifBlank { null }

            fun nameWith(defaultTag: String) = "${base}_${suffix ?: defaultTag}"

            val (outPath, summary, filesToValidate, registerOutput) = when (next.operation) {
                BatchOperationType.COMPRESS -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("compressed"), "pdf", outDir)
                    producedFiles += out
                    val rep = optSecEngine.compressPdf(src, out, compressionLevel) { p ->
                        updateItem(next.id) { it.copy(progress = p * 0.85f) }
                    }
                    Quad(out.absolutePath, "${PdfValidationAndIo.formatBytes(rep.originalBytes)} → ${PdfValidationAndIo.formatBytes(rep.resultingBytes)}", listOf(out), true)
                }
                BatchOperationType.PDF_TO_IMAGE -> {
                    val imgDir = File(outDir, nameWith("images")).apply { mkdirs() }
                    val imgs = pageEngine.pdfToImages(src, imgDir) { p ->
                        updateItem(next.id) { it.copy(progress = p * 0.85f) }
                    }
                    producedFiles += imgs
                    Quad(imgDir.absolutePath, "Exported ${imgs.size} PNG page(s)", imgs, false)
                }
                BatchOperationType.PAGE_NUMBERS -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("numbered"), "pdf", outDir)
                    producedFiles += out
                    val pages = signCleanEngine.addPageNumbers(src, out)
                    Quad(out.absolutePath, "Added page numbers to $pages page(s)", listOf(out), true)
                }
                BatchOperationType.WATERMARK -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("watermarked"), "pdf", outDir)
                    producedFiles += out
                    val pages = signCleanEngine.applyWatermark(src, out, text = watermarkText)
                    Quad(out.absolutePath, "Watermarked $pages page(s)", listOf(out), true)
                }
                BatchOperationType.HEADER_FOOTER -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("headerfooter"), "pdf", outDir)
                    producedFiles += out
                    val pages = signCleanEngine.applyHeaderFooter(src, out, headerText, footerText)
                    Quad(out.absolutePath, "Added header & footer to $pages page(s)", listOf(out), true)
                }
                BatchOperationType.CLEANUP_METADATA -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("cleaned"), "pdf", outDir)
                    producedFiles += out
                    val (pages, actions) = signCleanEngine.cleanDocument(src, out)
                    Quad(out.absolutePath, "Cleaned $pages page(s) (${actions.size} categories)", listOf(out), true)
                }
                BatchOperationType.EXTRACT_IMAGES -> {
                    val imgDir = File(outDir, nameWith("extracted_imgs")).apply { mkdirs() }
                    val found = signCleanEngine.inspectEmbeddedImages(src, imgDir)
                    val imgFiles = found.map { File(it.previewPath) }.filter { it.exists() }
                    producedFiles += imgFiles
                    Quad(imgDir.absolutePath, "Extracted ${found.size} embedded image(s)", imgFiles, false)
                }
                BatchOperationType.EXTRACT_TEXT -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("text"), "txt", outDir)
                    producedFiles += out
                    val map = editEngine.extractText(src)
                    out.writeText(map.entries.joinToString("\n\n") { (p, txt) -> "--- Page ${p + 1} ---\n$txt" })
                    Quad(out.absolutePath, "Extracted text from ${map.size} page(s)", listOf(out), true)
                }
                BatchOperationType.SPLIT_EVERY_PAGE -> {
                    val splitDir = File(outDir, nameWith("split")).apply { mkdirs() }
                    val parts = pageEngine.splitPdf(
                        src,
                        outputFileProvider = { label -> workspaceRepo.uniqueOutputFile("${base}_$label", "pdf", splitDir) },
                        mode = SplitMode.EVERY_PAGE
                    ) { p -> updateItem(next.id) { it.copy(progress = p * 0.85f) } }
                    producedFiles += parts
                    Quad(splitDir.absolutePath, "Split into ${parts.size} single-page PDFs", parts, true)
                }
                BatchOperationType.IMAGE_COMPRESS -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("opt"), "jpg", outDir)
                    producedFiles += out
                    val rep = imageEngine.exportEditedImage(
                        sourceFile = src,
                        outputFile = out,
                        spec = ImageEditSpec(resizeMaxWidth = 1920),
                        format = ImageExportFormat.JPEG,
                        quality = compressionLevel.jpegQuality
                    ).getOrThrow()
                    Quad(out.absolutePath, "${PdfValidationAndIo.formatBytes(rep.originalBytes)} → ${PdfValidationAndIo.formatBytes(rep.resultingBytes)}", listOf(out), true)
                }
                BatchOperationType.IMAGE_CONVERT_PNG -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("png"), "png", outDir)
                    producedFiles += out
                    val rep = imageEngine.exportEditedImage(src, out, ImageEditSpec(), ImageExportFormat.PNG, 100).getOrThrow()
                    Quad(out.absolutePath, "PNG ${rep.width}×${rep.height}px (${PdfValidationAndIo.formatBytes(rep.resultingBytes)})", listOf(out), true)
                }
                BatchOperationType.IMAGE_CONVERT_WEBP -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("webp"), "webp", outDir)
                    producedFiles += out
                    val rep = imageEngine.exportEditedImage(src, out, ImageEditSpec(), ImageExportFormat.WEBP, compressionLevel.jpegQuality).getOrThrow()
                    Quad(out.absolutePath, "WebP ${rep.width}×${rep.height}px (${PdfValidationAndIo.formatBytes(rep.resultingBytes)})", listOf(out), true)
                }
                BatchOperationType.IMAGE_WATERMARK -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("wm"), "jpg", outDir)
                    producedFiles += out
                    val rep = imageEngine.exportEditedImage(
                        sourceFile = src,
                        outputFile = out,
                        spec = ImageEditSpec(watermarkText = watermarkText.ifBlank { "CONFIDENTIAL" }),
                        format = ImageExportFormat.JPEG,
                        quality = 90
                    ).getOrThrow()
                    Quad(out.absolutePath, "Watermarked ${rep.width}×${rep.height}px", listOf(out), true)
                }
                BatchOperationType.IMAGE_STRIP_EXIF -> {
                    val ext = src.extension.lowercase().ifBlank { "jpg" }
                    val out = workspaceRepo.uniqueOutputFile(nameWith("noexif"), ext, outDir)
                    producedFiles += out
                    imageEngine.stripExifMetadata(src, out).getOrThrow()
                    Quad(out.absolutePath, "Stripped camera & GPS EXIF metadata", listOf(out), true)
                }
                BatchOperationType.AUDIO_NORMALIZE -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("norm"), "wav", outDir)
                    producedFiles += out
                    val rep = audioEngine.processAudioToWav(src, out, normalize = true).getOrThrow()
                    Quad(out.absolutePath, "Normalized WAV (${rep.durationMs / 1000.0}s)", listOf(out), true)
                }
                BatchOperationType.AUDIO_TRIM_SILENCE -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("trimsilence"), "wav", outDir)
                    producedFiles += out
                    val rep = audioEngine.processAudioToWav(src, out, trimSilence = true).getOrThrow()
                    Quad(out.absolutePath, "Trimmed silence (${rep.durationMs / 1000.0}s)", listOf(out), true)
                }
                BatchOperationType.DOC_TO_PDF -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("pdf"), "pdf", outDir)
                    producedFiles += out
                    val detail = if (src.extension.equals("docx", true) && richDocEngine != null) {
                        val model = richDocEngine.loadDocument(src).getOrThrow()
                        richDocEngine.exportToPdf(model, out).getOrThrow()
                        "DOCX (${model.wordCount()} words) → PDF"
                    } else {
                        val pages = docTextEngine.exportTextToPdf(src.readText(), out, base).getOrThrow()
                        "Rendered $pages-page PDF"
                    }
                    Quad(out.absolutePath, detail, listOf(out), true)
                }
                BatchOperationType.SHEET_TO_XLSX -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("xlsx"), "xlsx", outDir)
                    producedFiles += out
                    val wb = spreadsheetEngine.loadWorkbook(src).getOrThrow()
                    spreadsheetEngine.exportToXlsx(wb, out).getOrThrow()
                    Quad(out.absolutePath, "Converted to XLSX (${wb.sheets.size} sheet(s))", listOf(out), true)
                }
                BatchOperationType.SHEET_TO_PDF -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("pdf"), "pdf", outDir)
                    producedFiles += out
                    val wb = spreadsheetEngine.loadWorkbook(src).getOrThrow()
                    spreadsheetEngine.exportToPdf(wb, out).getOrThrow()
                    Quad(out.absolutePath, "Exported spreadsheet to PDF", listOf(out), true)
                }
                BatchOperationType.VIDEO_MUTE -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("muted"), "mp4", outDir)
                    producedFiles += out
                    videoEngine.processVideoLossless(src, out, muteAudio = true).getOrThrow()
                    Quad(out.absolutePath, "Muted video losslessly", listOf(out), true)
                }
                BatchOperationType.VIDEO_EXTRACT_AUDIO -> {
                    val out = workspaceRepo.uniqueOutputFile(nameWith("audio"), "m4a", outDir)
                    producedFiles += out
                    videoEngine.extractAudioTrack(src, out).getOrThrow()
                    Quad(out.absolutePath, "Extracted native M4A audio", listOf(out), true)
                }
                BatchOperationType.RUN_WORKFLOW_PRESET -> {
                    val engine = workflowEngine ?: error("Workflow engine is not available for batch preset execution.")
                    val itemSteps = next.workflowSteps.ifEmpty { lastWorkflowSteps }
                    val itemCat = next.workflowInputCategory.ifBlank { lastWorkflowInputCategory }
                    require(itemSteps.isNotEmpty()) { "Select a saved workflow preset with at least one step." }
                    val parentJob = currentCoroutineContext()[Job]
                    val res = engine.executeDurableWorkflow(
                        workspaceRepo = workspaceRepo,
                        inputFile = src,
                        inputCategory = itemCat,
                        steps = itemSteps,
                        presetName = "Batch Workflow (${itemSteps.size} steps)",
                        tempFileProvider = { prefix, ext -> workspaceRepo.createTempFile("batch_$prefix", ext) },
                        finalOutputProvider = { _, ext ->
                            workspaceRepo.uniqueOutputFile(nameWith("workflow"), ext, outDir).also { producedFiles += it }
                        },
                        isCancelled = { parentJob?.isActive == false },
                        onStepProgress = { i, total, label ->
                            updateItem(next.id) {
                                it.copy(
                                    progress = ((i + 0.5f) / total.coerceAtLeast(1)) * 0.85f,
                                    message = "Step ${i + 1}/$total: $label"
                                )
                            }
                        }
                    ).getOrThrow()
                    Quad(
                        res.outputFile.absolutePath,
                        "Workflow (${res.stepsExecuted} step(s)): ${res.stepSummaries.lastOrNull().orEmpty()}",
                        listOf(res.outputFile),
                        true
                    )
                }
            }

            // Independent per-file output validation (NEVER skip validation!)
            updateItem(next.id) { it.copy(progress = 0.92f, message = "Validating output…") }
            val validationReport = when {
                filesToValidate.isEmpty() && next.operation == BatchOperationType.EXTRACT_IMAGES ->
                    OutputValidationReport(
                        isValid = true,
                        formatLabel = "Embedded Images",
                        previewKind = PreviewAdapterKind.IMAGE,
                        checks = listOf(ValidationCheckItem("Embedded Images", "No embedded images present in source PDF.", ValidationCheckStatus.PASS))
                    )
                filesToValidate.size == 1 -> outputValidator.validateOutput(filesToValidate.first(), src)
                else -> outputValidator.validateMultiFileOutputs(filesToValidate, src)
            }

            if (!validationReport.isValid) {
                // Reject invalid output, delete invalid files, and mark item FAILED
                producedFiles.forEach { runCatching { if (it.exists()) it.delete() } }
                val failMsg = "Validation failed: ${validationReport.summary}"
                updateItem(next.id) {
                    it.copy(
                        status = BatchItemStatus.FAILED,
                        progress = 0f,
                        outputPath = null,
                        message = failMsg,
                        validated = false,
                        validationSummary = validationReport.summary
                    )
                }
                workspaceRepo.logProcessing(
                    toolId = PdfToolId.BATCH_PROCESSING.name,
                    toolTitle = "Batch: ${next.operation.label}",
                    inputName = next.fileName,
                    outputPath = null,
                    status = "FAILED",
                    summary = failMsg
                )
                return
            }

            if (registerOutput) {
                filesToValidate.firstOrNull()?.let { f ->
                    if (f.exists() && f.isFile) {
                        workspaceRepo.registerFileInWorkspace(f, sourceTool = "BATCH_${next.operation.name}")
                    }
                }
            }

            updateItem(next.id) {
                it.copy(
                    status = BatchItemStatus.SUCCEEDED,
                    progress = 1f,
                    outputPath = outPath,
                    message = summary,
                    validated = true,
                    validationSummary = validationReport.summary
                )
            }
            workspaceRepo.logProcessing(
                toolId = PdfToolId.BATCH_PROCESSING.name,
                toolTitle = "Batch: ${next.operation.label}",
                inputName = next.fileName,
                outputPath = outPath,
                status = "COMPLETED",
                summary = "$summary · Verified"
            )
        } catch (ce: CancellationException) {
            producedFiles.forEach { runCatching { if (it.exists()) it.delete() } }
            updateItem(next.id) { it.copy(status = BatchItemStatus.CANCELLED, message = "Cancelled safely", validated = false) }
            throw ce
        } catch (e: Exception) {
            producedFiles.forEach { runCatching { if (it.exists()) it.delete() } }
            val errMsg = e.message ?: "Processing error"
            updateItem(next.id) { it.copy(status = BatchItemStatus.FAILED, progress = 0f, outputPath = null, message = errMsg, validated = false) }
            workspaceRepo.logProcessing(
                toolId = PdfToolId.BATCH_PROCESSING.name,
                toolTitle = "Batch: ${next.operation.label}",
                inputName = next.fileName,
                outputPath = null,
                status = "FAILED",
                summary = errMsg
            )
        }
    }

    fun togglePause() {
        _state.update { it.copy(isPaused = !it.isPaused) }
    }

    fun cancelAll() {
        activeJob?.cancel()
        _state.update { st ->
            st.copy(
                isRunning = false,
                isPaused = false,
                items = st.items.map { item ->
                    if (item.status == BatchItemStatus.QUEUED || item.status == BatchItemStatus.RUNNING) {
                        item.copy(status = BatchItemStatus.CANCELLED, message = "Cancelled by user")
                    } else item
                }
            )
        }
        recomputeOverallProgress()
    }

    fun retryFailed() {
        _state.update { st ->
            st.copy(
                items = st.items.map { item ->
                    if (item.status == BatchItemStatus.FAILED || item.status == BatchItemStatus.CANCELLED) {
                        item.copy(status = BatchItemStatus.QUEUED, progress = 0f, message = "Retrying…", validated = false)
                    } else item
                }
            )
        }
        recomputeOverallProgress()
        startQueue()
    }

    fun retrySingleItem(itemId: String) {
        _state.update { st ->
            st.copy(
                items = st.items.map { item ->
                    if (item.id == itemId && (item.status == BatchItemStatus.FAILED || item.status == BatchItemStatus.CANCELLED)) {
                        item.copy(status = BatchItemStatus.QUEUED, progress = 0f, message = "Retrying…", validated = false)
                    } else item
                }
            )
        }
        recomputeOverallProgress()
        startQueue()
    }

    fun clearCompleted() {
        _state.update { st ->
            st.copy(items = st.items.filter { it.status == BatchItemStatus.QUEUED || it.status == BatchItemStatus.RUNNING })
        }
        recomputeOverallProgress()
    }

    private fun updateItem(id: String, transform: (BatchQueueItem) -> BatchQueueItem) {
        _state.update { st ->
            st.copy(items = st.items.map { if (it.id == id) transform(it) else it })
        }
        recomputeOverallProgress()
    }

    private fun recomputeOverallProgress() {
        val list = _state.value.items
        if (list.isEmpty()) {
            _state.update { it.copy(overallProgress = 0f, summaryReport = BatchSummaryReport(0, 0, 0, 0, false)) }
            return
        }
        val avg = list.sumOf {
            when (it.status) {
                BatchItemStatus.SUCCEEDED, BatchItemStatus.FAILED, BatchItemStatus.CANCELLED -> 1.0
                else -> it.progress.toDouble()
            }
        } / list.size
        val succeeded = list.count { it.status == BatchItemStatus.SUCCEEDED && it.validated }
        val failed = list.count { it.status == BatchItemStatus.FAILED }
        val cancelled = list.count { it.status == BatchItemStatus.CANCELLED }
        val allDone = list.none { it.status == BatchItemStatus.QUEUED || it.status == BatchItemStatus.RUNNING }
        val report = BatchSummaryReport(
            totalCount = list.size,
            succeededValidatedCount = succeeded,
            failedCount = failed,
            cancelledCount = cancelled,
            allSucceeded = allDone && failed == 0 && cancelled == 0 && succeeded == list.size
        )
        _state.update { it.copy(overallProgress = avg.toFloat(), summaryReport = report) }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
