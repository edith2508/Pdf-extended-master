package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.ToolProfilesSnapshot
import com.example.data.local.WorkflowPresetEntity
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.StudioWorkflowPhase
import com.example.engine.WorkflowStepLog
import com.example.ui.components.OfflinePrivacyBadge
import com.example.ui.components.UniversalFileInputCard
import com.example.ui.components.UniversalOutputReviewDialog
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private data class WorkflowInputSpec(
    val id: String,
    val label: String,
    val mediaCategory: StudioMediaCategory,
    val mimeTypes: Array<String>
)

private val WorkflowInputSpecs = listOf(
    WorkflowInputSpec("PDF", "PDF", StudioMediaCategory.PDF, arrayOf("application/pdf")),
    WorkflowInputSpec("DOCUMENT", "Docs/DOCX", StudioMediaCategory.DOCUMENT, arrayOf("text/*", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")),
    WorkflowInputSpec("SPREADSHEET", "Sheets/CSV", StudioMediaCategory.SPREADSHEET, arrayOf("text/csv", "text/tab-separated-values", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")),
    WorkflowInputSpec("PRESENTATION", "Slides/PPTX", StudioMediaCategory.PRESENTATION, arrayOf("application/vnd.openxmlformats-officedocument.presentationml.presentation")),
    WorkflowInputSpec("IMAGE", "Image", StudioMediaCategory.IMAGE, arrayOf("image/*")),
    WorkflowInputSpec("VIDEO", "Video", StudioMediaCategory.VIDEO, arrayOf("video/*")),
    WorkflowInputSpec("AUDIO", "Audio", StudioMediaCategory.AUDIO, arrayOf("audio/*"))
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowBuilderScreen(
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenReader: (File) -> Unit,
    onOpenBatchQueue: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val json = remember { Json { ignoreUnknownKeys = true } }
    val savedPresets by container.workspaceRepo.workflowPresets.collectAsStateWithLifecycle(initialValue = emptyList())
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(initialValue = ToolProfilesSnapshot())

    var inputCategory by remember { mutableStateOf("PDF") }
    var steps by remember {
        mutableStateOf(
            listOf(
                WorkflowStepConfig("s1", WorkflowStepType.PDF_SCRUB_METADATA),
                WorkflowStepConfig("s2", WorkflowStepType.PDF_COMPRESS, param1 = "MEDIUM")
            )
        )
    }
    var errorPolicy by remember { mutableStateOf(WorkflowErrorPolicy.STOP_ON_ERROR) }
    var selectedDoc by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }

    // Workflow Profile CRUD state
    var activePresetId by remember { mutableStateOf<Long?>(null) }
    var presetName by remember { mutableStateOf("") }
    var showSaveDialog by remember { mutableStateOf(false) }
    var renamePresetTarget by remember { mutableStateOf<WorkflowPresetEntity?>(null) }
    var renamePresetInput by remember { mutableStateOf("") }

    // Pre-Execution Review & Execution Log state
    var showPreRunReview by remember { mutableStateOf(false) }
    var showMultiFileBatchDialog by remember { mutableStateOf(false) }
    var selectedBatchDocIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var lastStepLogs by remember { mutableStateOf<List<WorkflowStepLog>>(emptyList()) }
    var lastRunError by remember { mutableStateOf<String?>(null) }
    var resumableCheckpoint by remember { mutableStateOf<com.example.engine.WorkflowCheckpoint?>(null) }
    val cancelFlag = remember { AtomicBoolean(false) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }

    val activeSpec = remember(inputCategory) {
        WorkflowInputSpecs.firstOrNull { it.id == inputCategory } ?: WorkflowInputSpecs.first()
    }

    val validation = remember(inputCategory, steps) {
        container.workflowEngine.validatePipeline(inputCategory, steps)
    }

    val nextAvailableSteps = remember(validation.outputCategory) {
        WorkflowStepType.entries.filter {
            it.acceptsCategory == validation.outputCategory ||
                (it.acceptsCategory == "ANY" && validation.outputCategory != "ARCHIVE")
        }
    }

    fun defaultTemplateFor(category: String): List<WorkflowStepConfig> {
        val ts = System.currentTimeMillis()
        return when (category) {
            "IMAGE" -> listOf(
                WorkflowStepConfig("s1_$ts", WorkflowStepType.IMG_STRIP_EXIF),
                WorkflowStepConfig("s2_$ts", WorkflowStepType.IMG_RESIZE, "1600"),
                WorkflowStepConfig("s3_$ts", WorkflowStepType.IMG_TO_PDF),
                WorkflowStepConfig("s4_$ts", WorkflowStepType.PDF_COMPRESS, "MEDIUM")
            )
            "VIDEO" -> listOf(
                WorkflowStepConfig("s1_$ts", WorkflowStepType.VID_EXTRACT_AUDIO),
                WorkflowStepConfig("s2_$ts", WorkflowStepType.AUD_EQ_VOICE)
            )
            "AUDIO" -> listOf(
                WorkflowStepConfig("s1_$ts", WorkflowStepType.AUD_TRIM_SILENCE),
                WorkflowStepConfig("s2_$ts", WorkflowStepType.AUD_FADE, "250", "350"),
                WorkflowStepConfig("s3_$ts", WorkflowStepType.AUD_NORMALIZE)
            )
            "DOCUMENT" -> listOf(
                WorkflowStepConfig("s1_$ts", WorkflowStepType.DOC_TO_PDF),
                WorkflowStepConfig("s2_$ts", WorkflowStepType.PDF_COMPRESS, profiles.pdfCompress.level)
            )
            "SPREADSHEET" -> listOf(
                WorkflowStepConfig("s1_$ts", WorkflowStepType.SHEET_FILTER_DEDUP),
                WorkflowStepConfig("s2_$ts", WorkflowStepType.SHEET_CSV_TO_XLSX),
                WorkflowStepConfig("s3_$ts", WorkflowStepType.SHEET_TO_PDF)
            )
            "PRESENTATION" -> listOf(
                WorkflowStepConfig("s1_$ts", WorkflowStepType.SLIDE_PPTX_TO_PDF),
                WorkflowStepConfig("s2_$ts", WorkflowStepType.PDF_COMPRESS, profiles.pdfCompress.level)
            )
            else -> listOf(
                WorkflowStepConfig("s1_$ts", WorkflowStepType.PDF_SCRUB_METADATA),
                WorkflowStepConfig("s2_$ts", WorkflowStepType.PDF_COMPRESS, profiles.pdfCompress.level)
            )
        }
    }

    fun launchWorkflowExecution(checkpointToResume: com.example.engine.WorkflowCheckpoint? = null) {
        val doc = selectedDoc
        if (checkpointToResume == null && doc == null) return
        val srcFile = File(checkpointToResume?.lastValidFilePath ?: doc!!.filePath)
        val admission = container.mediaResourceManager.evaluateOperationAdmission(
            estimate = com.example.engine.OperationWorkloadEstimate(
                estimatedOutputBytes = (srcFile.length() * 3L).coerceAtLeast(2L * 1024L * 1024L),
                priority = com.example.engine.OperationPriority.INTERACTIVE
            ),
            targetDir = container.workspaceRepo.exportsDir
        )
        if (admission.outcome == com.example.engine.OperationAdmissionOutcome.REJECTED_RESOURCE) {
            Toast.makeText(context, admission.reason, Toast.LENGTH_LONG).show()
            return
        }
        if (!container.mediaResourceManager.beginOperation(
                operationId = "workflow_run",
                studioLabel = "Workflow Automation",
                title = if (checkpointToResume != null) "Resuming Workflow" else "Workflow (${steps.size} steps)",
                phase = StudioWorkflowPhase.PROCESSING,
                priority = com.example.engine.OperationPriority.INTERACTIVE,
                onCancel = { cancelFlag.set(true) }
            )
        ) {
            Toast.makeText(context, "Another workflow is already running.", Toast.LENGTH_SHORT).show()
            return
        }
        cancelFlag.set(false)
        busy = true
        lastRunError = null
        if (checkpointToResume == null) {
            lastStepLogs = emptyList()
            resumableCheckpoint = null
        }
        progressText = if (checkpointToResume != null) "Resuming from step ${checkpointToResume.nextStepIndex + 1}…" else "Starting pipeline…"
        val activeProjectId = container.sessionManager.state.value.activeProjectId
        val startedAt = System.currentTimeMillis()
        scope.launch {
            try {
                val protectPwd = steps.lastOrNull { it.type == WorkflowStepType.PDF_PROTECT }?.param1.orEmpty()
                val runResult = if (checkpointToResume != null) {
                    val resumeFile = File(checkpointToResume.lastValidFilePath)
                    if (!resumeFile.exists() || resumeFile.length() <= 0L) {
                        Result.failure(IllegalStateException("Checkpoint intermediate file no longer exists on disk."))
                    } else {
                        container.workflowEngine.executeDurableWorkflow(
                            workspaceRepo = container.workspaceRepo,
                            inputFile = resumeFile,
                            inputCategory = checkpointToResume.currentCategory,
                            steps = steps,
                            presetName = presetName.ifBlank { "$inputCategory Pipeline (${steps.size} steps)" },
                            presetId = activePresetId,
                            projectId = activeProjectId,
                            tempFileProvider = { prefix, ext -> container.sessionManager.createStagedFile(prefix, ext) },
                            finalOutputProvider = { base, ext -> container.sessionManager.createStagedFile(base, ext) },
                            errorPolicy = errorPolicy,
                            isCancelled = { cancelFlag.get() },
                            onStepProgress = { i, total, label ->
                                progressText = "Step ${i + 1}/$total: $label…"
                                container.mediaResourceManager.updateOperation(
                                    operationId = "workflow_run",
                                    progress = i.toFloat() / total.coerceAtLeast(1),
                                    detail = progressText
                                )
                            },
                            existingExecutionId = checkpointToResume.executionId,
                            startStepIndex = checkpointToResume.nextStepIndex,
                            priorLogs = checkpointToResume.completedLogs.filter { it.succeeded },
                            priorSummaries = checkpointToResume.completedSummaries,
                            originalInputPathOverride = checkpointToResume.originalInputPath,
                            originalInputCategoryOverride = inputCategory
                        )
                    }
                } else {
                    container.workflowEngine.executeDurableWorkflow(
                        workspaceRepo = container.workspaceRepo,
                        inputFile = File(doc!!.filePath),
                        inputCategory = inputCategory,
                        steps = steps,
                        presetName = presetName.ifBlank { "$inputCategory Pipeline (${steps.size} steps)" },
                        presetId = activePresetId,
                        projectId = activeProjectId,
                        tempFileProvider = { prefix, ext -> container.sessionManager.createStagedFile(prefix, ext) },
                        finalOutputProvider = { base, ext -> container.sessionManager.createStagedFile(base, ext) },
                        errorPolicy = errorPolicy,
                        isCancelled = { cancelFlag.get() },
                        onStepProgress = { i, total, label ->
                            progressText = "Step ${i + 1}/$total: $label…"
                            container.mediaResourceManager.updateOperation(
                                operationId = "workflow_run",
                                progress = i.toFloat() / total.coerceAtLeast(1),
                                detail = progressText
                            )
                        }
                    )
                }

                runResult.onSuccess { res ->
                    lastStepLogs = res.stepLogs
                    resumableCheckpoint = null
                    val sourcePath = checkpointToResume?.originalInputPath ?: doc!!.filePath
                    val sourceName = File(sourcePath).name
                    val outExt = res.outputFile.extension.lowercase().ifBlank { "bin" }
                    val report = container.outputValidator.validateOutput(
                        outputFile = res.outputFile,
                        originalFile = File(sourcePath),
                        password = protectPwd
                    )
                    val destKind = when (outExt) {
                        "pdf", "docx", "xlsx", "pptx", "txt", "md", "csv", "tsv" -> OutputDestinationKind.DOCUMENTS
                        "zip" -> OutputDestinationKind.ARCHIVES
                        else -> OutputDestinationKind.MEDIA
                    }
                    container.workspaceRepo.recordWorkflowRun(
                        com.example.data.local.WorkflowRunHistoryEntity(
                            presetId = activePresetId,
                            presetName = presetName.ifBlank { "$inputCategory Pipeline (${steps.size} steps)" },
                            projectId = activeProjectId,
                            inputFilePath = sourcePath,
                            lastValidFilePath = res.outputFile.absolutePath,
                            finalOutputPath = res.outputFile.absolutePath,
                            stepsJson = json.encodeToString(steps.map { if (it.type == WorkflowStepType.PDF_PROTECT) it.copy(param1 = "", param2 = "") else it }),
                            completedStepCount = steps.size,
                            totalStepCount = steps.size,
                            status = "COMPLETED",
                            summary = res.stepSummaries.joinToString(" · "),
                            startedAt = startedAt,
                            completedAt = System.currentTimeMillis()
                        )
                    )
                    pendingReview = StagedOutputResult(
                        toolId = "WORKFLOW",
                        toolTitle = "Workflow (${res.stepsExecuted} steps)",
                        summary = res.stepSummaries.joinToString(" · "),
                        stagedFiles = listOf(res.outputFile),
                        originalFile = File(sourcePath),
                        sourceDocId = doc?.id,
                        suggestedBaseName = "${sourceName.substringBeforeLast('.')}_workflow",
                        extension = outExt,
                        mimeType = StudioMediaCategory.mimeForExtension(outExt),
                        destinationKind = destKind,
                        validation = report,
                        previewPassword = protectPwd
                    )
                }.onFailure { err ->
                    lastRunError = err.message ?: "Workflow failed"
                    val wfEx = err as? com.example.engine.WorkflowExecutionException
                    if (wfEx != null) {
                        resumableCheckpoint = wfEx.checkpoint
                        lastStepLogs = wfEx.checkpoint.completedLogs
                    }
                    Toast.makeText(context, lastRunError, Toast.LENGTH_LONG).show()
                }
            } finally {
                container.mediaResourceManager.finishOperation("workflow_run", StudioWorkflowPhase.COMPLETED)
                busy = false
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Workflow Automation") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("workflows_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(
                        enabled = validation.isValid,
                        onClick = { showSaveDialog = true },
                        modifier = Modifier.testTag("workflow_save_preset_btn")
                    ) { Text(if (activePresetId != null) "Update / Save" else "Save Profile") }
                }
            )
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 940.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Build reusable multi-studio pipelines across PDF, Docs, Sheets, Slides, Image, Video, Audio & ZIP",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    OfflinePrivacyBadge()
                }

                // Built-In Executable Workflow Templates (8 verified pipelines)
                Text("Built-In Workflow Templates (${BuiltInWorkflowTemplates.catalog.size})", style = MaterialTheme.typography.titleSmall)
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("workflow_builtin_templates_row")
                ) {
                    items(BuiltInWorkflowTemplates.catalog, key = { it.id }) { tpl ->
                        AssistChip(
                            onClick = {
                                inputCategory = tpl.inputCategory
                                steps = tpl.steps.mapIndexed { i, s -> s.copy(id = "tpl_${System.currentTimeMillis()}_$i") }
                                activePresetId = null
                                presetName = tpl.name
                                selectedDoc = null
                                resumableCheckpoint = null
                                Toast.makeText(context, "Loaded template \"${tpl.name}\"", Toast.LENGTH_SHORT).show()
                            },
                            leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp)) },
                            label = { Text(tpl.name) },
                            modifier = Modifier.testTag("workflow_template_${tpl.id}")
                        )
                    }
                }

                // Saved Workflow Profiles with Load / Rename / Duplicate / Delete
                if (savedPresets.isNotEmpty()) {
                    Text("Saved Workflow Profiles (${savedPresets.size})", style = MaterialTheme.typography.titleSmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(savedPresets, key = { it.id }) { preset ->
                            var presetMenu by remember { mutableStateOf(false) }
                            Box {
                                InputChip(
                                    selected = activePresetId == preset.id,
                                    onClick = {
                                        activePresetId = preset.id
                                        presetName = preset.name
                                        inputCategory = preset.inputCategory
                                        steps = runCatching { json.decodeFromString<List<WorkflowStepConfig>>(preset.stepsJson) }.getOrDefault(emptyList())
                                        selectedDoc = null
                                        Toast.makeText(context, "Loaded \"${preset.name}\" — select a file to run", Toast.LENGTH_SHORT).show()
                                    },
                                    label = { Text(preset.name) },
                                    trailingIcon = {
                                        IconButton(
                                            modifier = Modifier.size(20.dp),
                                            onClick = { presetMenu = true }
                                        ) { Icon(Icons.Outlined.MoreVert, "Profile actions", Modifier.size(15.dp)) }
                                    }
                                )
                                DropdownMenu(expanded = presetMenu, onDismissRequest = { presetMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Rename Profile") },
                                        leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) },
                                        onClick = {
                                            presetMenu = false
                                            renamePresetTarget = preset
                                            renamePresetInput = preset.name
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Duplicate Profile") },
                                        leadingIcon = { Icon(Icons.Outlined.FileCopy, null) },
                                        onClick = {
                                            presetMenu = false
                                            scope.launch {
                                                container.workspaceRepo.saveWorkflowPreset(
                                                    preset.copy(id = 0, name = "${preset.name} (Copy)")
                                                )
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete Profile") },
                                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null) },
                                        onClick = {
                                            presetMenu = false
                                            if (activePresetId == preset.id) activePresetId = null
                                            scope.launch { container.workspaceRepo.deleteWorkflowPreset(preset.id) }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // 1. Starting Input Category
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("1. Starting Input Type", style = MaterialTheme.typography.titleSmall)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(WorkflowInputSpecs) { spec ->
                                FilterChip(
                                    selected = inputCategory == spec.id,
                                    onClick = {
                                        inputCategory = spec.id
                                        selectedDoc = null
                                        activePresetId = null
                                        steps = defaultTemplateFor(spec.id)
                                    },
                                    label = { Text(spec.label) },
                                    modifier = Modifier.testTag("workflow_input_${spec.id.lowercase()}")
                                )
                            }
                        }
                    }
                }

                // 2. Pipeline Steps Editor
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("2. Sequential Steps (${steps.size})", style = MaterialTheme.typography.titleSmall)
                            Text("$inputCategory → ${validation.outputCategory}", style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                        }

                        steps.forEachIndexed { idx, step ->
                            if (idx > 0) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Outlined.ArrowDownward,
                                        contentDescription = "Flows to next step",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth().testTag("workflow_step_card_$idx")
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("${idx + 1}. ${step.type.label}", style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "${step.type.acceptsCategory} → ${step.type.outputsCategory} · ${step.type.description}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (idx > 0) {
                                            IconButton(onClick = {
                                                val list = steps.toMutableList()
                                                val tmp = list[idx - 1]; list[idx - 1] = list[idx]; list[idx] = tmp
                                                steps = list
                                            }) { Icon(Icons.Outlined.ArrowUpward, "Move up", Modifier.size(18.dp)) }
                                        }
                                        IconButton(onClick = { steps = steps.filterNot { it.id == step.id } }) {
                                            Icon(Icons.Outlined.DeleteOutline, "Remove step", Modifier.size(18.dp))
                                        }
                                    }

                                    // Conditional execution rule (available for format-preserving steps)
                                    if (step.type.acceptsCategory == step.type.outputsCategory) {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            val availableConditions = if (step.type.acceptsCategory == "PDF") {
                                                WorkflowCondition.entries
                                            } else {
                                                WorkflowCondition.entries.filter { it != WorkflowCondition.IF_MULTI_PAGE }
                                            }
                                            items(availableConditions) { cond ->
                                                FilterChip(
                                                    selected = step.condition == cond,
                                                    onClick = {
                                                        steps = steps.map { if (it.id == step.id) it.copy(condition = cond) else it }
                                                    },
                                                    label = { Text(cond.shortLabel, style = MonoLabelStyle) }
                                                )
                                            }
                                        }
                                    }

                                    when (step.type) {
                                        WorkflowStepType.PDF_WATERMARK,
                                        WorkflowStepType.PDF_PROTECT,
                                        WorkflowStepType.IMG_RESIZE,
                                        WorkflowStepType.IMG_CONVERT,
                                        WorkflowStepType.PDF_ROTATE,
                                        WorkflowStepType.VID_ROTATE,
                                        WorkflowStepType.AUD_SPEED -> {
                                            val label = when (step.type) {
                                                WorkflowStepType.PDF_WATERMARK -> "Watermark Text"
                                                WorkflowStepType.PDF_PROTECT -> "Encryption Password (never saved in presets)"
                                                WorkflowStepType.IMG_RESIZE -> "Max Width (px)"
                                                WorkflowStepType.IMG_CONVERT -> "Target Format (PNG, JPEG, or WEBP)"
                                                WorkflowStepType.PDF_ROTATE, WorkflowStepType.VID_ROTATE -> "Rotation Degrees (90, 180, 270)"
                                                WorkflowStepType.AUD_SPEED -> "Speed Factor (0.5 – 2.0)"
                                                else -> "Parameter"
                                            }
                                            OutlinedTextField(
                                                value = step.param1,
                                                onValueChange = { v ->
                                                    steps = steps.map { if (it.id == step.id) it.copy(param1 = v) else it }
                                                },
                                                label = { Text(label) },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                        WorkflowStepType.VID_TRIM, WorkflowStepType.AUD_TRIM -> {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedTextField(
                                                    value = step.param1,
                                                    onValueChange = { v -> steps = steps.map { if (it.id == step.id) it.copy(param1 = v) else it } },
                                                    label = { Text("Start (sec)") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                OutlinedTextField(
                                                    value = step.param2,
                                                    onValueChange = { v -> steps = steps.map { if (it.id == step.id) it.copy(param2 = v) else it } },
                                                    label = { Text("End (sec)") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        }
                                        WorkflowStepType.AUD_FADE -> {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedTextField(
                                                    value = step.param1,
                                                    onValueChange = { v -> steps = steps.map { if (it.id == step.id) it.copy(param1 = v) else it } },
                                                    label = { Text("Fade In (ms)") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                OutlinedTextField(
                                                    value = step.param2,
                                                    onValueChange = { v -> steps = steps.map { if (it.id == step.id) it.copy(param2 = v) else it } },
                                                    label = { Text("Fade Out (ms)") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                            }
                        }

                        if (!validation.isValid && validation.errorMessage != null) {
                            Text(validation.errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }

                        if (nextAvailableSteps.isNotEmpty()) {
                            Text("Add Compatible Next Step:", style = MaterialTheme.typography.labelLarge)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(nextAvailableSteps) { stepType ->
                                    AssistChip(
                                        onClick = {
                                            val defaultP1 = when (stepType) {
                                                WorkflowStepType.IMG_RESIZE -> profiles.imageExport.resizeMaxWidth.ifBlank { "1600" }
                                                WorkflowStepType.IMG_CONVERT -> "WEBP"
                                                WorkflowStepType.PDF_WATERMARK -> profiles.watermark.text.ifBlank { "CONFIDENTIAL" }
                                                WorkflowStepType.PDF_COMPRESS -> profiles.pdfCompress.level
                                                WorkflowStepType.PDF_ROTATE, WorkflowStepType.VID_ROTATE -> "90"
                                                WorkflowStepType.VID_TRIM, WorkflowStepType.AUD_TRIM -> "0"
                                                WorkflowStepType.AUD_FADE -> "250"
                                                WorkflowStepType.AUD_SPEED -> profiles.audioExport.speedFactor.toString()
                                                else -> ""
                                            }
                                            val defaultP2 = when (stepType) {
                                                WorkflowStepType.VID_TRIM, WorkflowStepType.AUD_TRIM -> "5"
                                                WorkflowStepType.AUD_FADE -> "350"
                                                else -> ""
                                            }
                                            steps = steps + WorkflowStepConfig("s_${System.currentTimeMillis()}_${steps.size}", stepType, defaultP1, defaultP2)
                                        },
                                        leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(16.dp)) },
                                        label = { Text(stepType.label) }
                                    )
                                }
                            }
                        }

                        HorizontalDivider()
                        Text("Error Handling Policy", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WorkflowErrorPolicy.entries.forEach { policy ->
                                FilterChip(
                                    selected = errorPolicy == policy,
                                    onClick = { errorPolicy = policy },
                                    label = { Text(policy.label) }
                                )
                            }
                        }
                    }
                }

                // 3. Target Input File
                UniversalFileInputCard(
                    title = "3. Choose Source ${activeSpec.label} File",
                    selectedDoc = selectedDoc,
                    workspaceDocs = workspaceDocs,
                    workspaceRepo = container.workspaceRepo,
                    acceptedCategory = activeSpec.mediaCategory,
                    mimeTypes = activeSpec.mimeTypes,
                    onSelectFile = { selectedDoc = it }
                )

                if (busy) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(enabled = false, onClick = {}, modifier = Modifier.weight(1f)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(progressText)
                        }
                        OutlinedButton(
                            onClick = {
                                cancelFlag.set(true)
                                container.mediaResourceManager.requestCancelOperation("workflow_run")
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) { Text("Cancel") }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            enabled = validation.isValid && selectedDoc != null,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().testTag("run_workflow_btn"),
                            onClick = { showPreRunReview = true }
                        ) {
                            Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Review & Run ${steps.size}-Step Workflow")
                        }
                        FilledTonalButton(
                            enabled = validation.isValid,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().testTag("workflow_run_batch_multi_btn"),
                            onClick = {
                                selectedBatchDocIds = selectedDoc?.let { setOf(it.id) } ?: emptySet()
                                showMultiFileBatchDialog = true
                            }
                        ) {
                            Icon(Icons.Outlined.Layers, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Queue Pipeline on Multiple Files (Batch)")
                        }
                    }
                }

                // Last Run Step-by-Step Execution Log or Failure Banner with Checkpoint Resume
                if (lastRunError != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Execution Stopped: $lastRunError",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            resumableCheckpoint?.let { cp ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { launchWorkflowExecution(checkpointToResume = cp) },
                                        modifier = Modifier.testTag("workflow_resume_checkpoint_btn")
                                    ) {
                                        Icon(Icons.Outlined.Replay, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Resume From Step ${cp.nextStepIndex + 1}")
                                    }
                                    OutlinedButton(onClick = { resumableCheckpoint = null }) {
                                        Text("Dismiss Checkpoint")
                                    }
                                }
                            }
                        }
                    }
                }

                if (lastStepLogs.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Last Execution Log", style = MaterialTheme.typography.titleSmall)
                            lastStepLogs.forEach { log ->
                                Text(
                                    "${if (log.succeeded) "✓" else "✕"} Step ${log.stepIndex + 1} · ${log.stepLabel} (${log.durationMs}ms): ${log.detail}",
                                    style = MonoLabelStyle,
                                    color = if (log.succeeded) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // Pre-Execution Review Dialog
    if (showPreRunReview && selectedDoc != null) {
        AlertDialog(
            onDismissRequest = { showPreRunReview = false },
            title = { Text("Pre-Execution Workflow Review") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Input: ${selectedDoc!!.name}", style = MaterialTheme.typography.titleSmall)
                    Text("Output Category: ${validation.outputCategory} · Policy: ${errorPolicy.label}", style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                    HorizontalDivider()
                    steps.forEachIndexed { idx, s ->
                        val paramSummary = listOf(s.param1, s.param2).filter { it.isNotBlank() }.joinToString(", ")
                        Text(
                            "${idx + 1}. ${s.type.label}${if (paramSummary.isNotBlank()) " ($paramSummary)" else ""}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Text(
                        "Original file will remain untouched. Final output will pass Universal Output Validation before saving.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPreRunReview = false
                        launchWorkflowExecution()
                    },
                    modifier = Modifier.testTag("workflow_confirm_run_btn")
                ) { Text("Execute Now") }
            },
            dismissButton = { TextButton(onClick = { showPreRunReview = false }) { Text("Cancel") } }
        )
    }

    pendingReview?.let { staged ->
        UniversalOutputReviewDialog(
            staged = staged,
            container = container,
            onBackToEdit = {
                container.sessionManager.dismissReviewAndCleanup(staged)
                pendingReview = null
            },
            onCommitted = { files, _ ->
                pendingReview = null
                Toast.makeText(context, "Saved ${files.firstOrNull()?.name ?: "workflow output"}", Toast.LENGTH_SHORT).show()
            },
            onOpenPdfReader = if (staged.extension.equals("pdf", true)) onOpenReader else null
        )
    }

    // Save / Update Workflow Profile Dialog
    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text(if (activePresetId != null) "Save or Update Workflow Profile" else "Save Workflow Profile") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = presetName,
                        onValueChange = { presetName = it },
                        label = { Text("Profile Name (e.g. Clean & Compress PDF)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (steps.any { it.type == WorkflowStepType.PDF_PROTECT }) {
                        Text(
                            "Note: Encryption passwords are stripped before saving profiles and must be entered fresh at runtime.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = presetName.isNotBlank(),
                    onClick = {
                        scope.launch {
                            val sanitizedSteps = steps.map {
                                if (it.type == WorkflowStepType.PDF_PROTECT) it.copy(param1 = "", param2 = "") else it
                            }
                            val savedId = container.workspaceRepo.saveWorkflowPreset(
                                WorkflowPresetEntity(
                                    id = activePresetId ?: 0,
                                    name = presetName.trim(),
                                    inputCategory = inputCategory,
                                    stepsJson = json.encodeToString(sanitizedSteps)
                                )
                            )
                            activePresetId = savedId
                            showSaveDialog = false
                            Toast.makeText(context, "Workflow profile saved locally.", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showSaveDialog = false }) { Text("Cancel") } }
        )
    }

    // Rename Workflow Profile Dialog
    renamePresetTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renamePresetTarget = null },
            title = { Text("Rename Workflow Profile") },
            text = {
                OutlinedTextField(
                    value = renamePresetInput,
                    onValueChange = { renamePresetInput = it },
                    label = { Text("Profile Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renamePresetInput.isNotBlank(),
                    onClick = {
                        scope.launch {
                            container.workspaceRepo.saveWorkflowPreset(target.copy(name = renamePresetInput.trim()))
                            renamePresetTarget = null
                        }
                    }
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renamePresetTarget = null }) { Text("Cancel") } }
        )
    }

    // Multi-File Batch Workflow Queue Dialog (Stage Five unification)
    if (showMultiFileBatchDialog) {
        val compatibleDocs = remember(workspaceDocs, activeSpec) {
            workspaceDocs.filter {
                StudioMediaCategory.fromId(it.mediaCategory) == activeSpec.mediaCategory && File(it.filePath).exists()
            }
        }
        AlertDialog(
            onDismissRequest = { showMultiFileBatchDialog = false },
            title = { Text("Batch Run ${activeSpec.label} Pipeline") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Select compatible files to queue through this ${steps.size}-step durable workflow in Activity Center.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (compatibleDocs.isEmpty()) {
                        Text("No compatible ${activeSpec.label} files in your local library yet.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        compatibleDocs.take(12).forEach { doc ->
                            val checked = doc.id in selectedBatchDocIds
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { c ->
                                        selectedBatchDocIds = if (c) selectedBatchDocIds + doc.id else selectedBatchDocIds - doc.id
                                    }
                                )
                                Text(doc.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = selectedBatchDocIds.isNotEmpty(),
                    onClick = {
                        val chosen = compatibleDocs.filter { it.id in selectedBatchDocIds }
                        container.batchQueueManager.enqueueFiles(
                            files = chosen.map { it.filePath to it.name },
                            operation = com.example.domain.model.BatchOperationType.RUN_WORKFLOW_PRESET,
                            workflowInputCategory = inputCategory,
                            workflowSteps = steps
                        )
                        showMultiFileBatchDialog = false
                        Toast.makeText(context, "Queued ${chosen.size} file(s) in Activity Center.", Toast.LENGTH_SHORT).show()
                        onOpenBatchQueue?.invoke()
                    },
                    modifier = Modifier.testTag("workflow_confirm_batch_queue_btn")
                ) { Text("Queue ${selectedBatchDocIds.size} File(s)") }
            },
            dismissButton = { TextButton(onClick = { showMultiFileBatchDialog = false }) { Text("Cancel") } }
        )
    }
}
