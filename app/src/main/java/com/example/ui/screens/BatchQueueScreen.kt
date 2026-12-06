package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.ProcessingHistoryEntity
import com.example.data.local.ToolProfileKeys
import com.example.data.local.ToolProfilesSnapshot
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.BatchItemStatus
import com.example.domain.model.BatchOperationType
import com.example.domain.model.BuiltInWorkflowTemplates
import com.example.domain.model.CompressionLevel
import com.example.domain.model.StudioMediaCategory
import com.example.domain.model.WorkflowStepConfig
import com.example.engine.OperationPriority
import com.example.engine.PdfValidationAndIo
import com.example.engine.StudioWorkflowPhase
import com.example.ui.components.OfflinePrivacyBadge
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.WarningAmber
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BatchQueueScreen(
    workspaceDocs: List<WorkspaceDocumentEntity>,
    preselectedDocIds: List<Long>,
    onConsumePreselected: () -> Unit,
    container: AppContainer,
    onOpenReader: (File) -> Unit,
    onOpenProject: ((Long) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val queueState by container.batchQueueManager.state.collectAsStateWithLifecycle()
    val activeOps by container.mediaResourceManager.activeOperations.collectAsStateWithLifecycle()
    val history by container.workspaceRepo.history.collectAsStateWithLifecycle(initialValue = emptyList())
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())
    val savedWorkflowPresets by container.workspaceRepo.workflowPresets.collectAsStateWithLifecycle(initialValue = emptyList())
    val recoverableWorkflowRuns by container.workspaceRepo.recoverableWorkflowRuns.collectAsStateWithLifecycle(initialValue = emptyList())
    val durableCheckpoints by container.workspaceRepo.recoverableWorkflowCheckpoints.collectAsStateWithLifecycle(initialValue = emptyList())
    val editingSessions by container.editingSessionStore.sessions.collectAsStateWithLifecycle()

    val workflowJson = remember { Json { ignoreUnknownKeys = true; encodeDefaults = true } }
    val recoverableDrafts = remember(editingSessions) {
        editingSessions.filter { it.hasUnsavedChanges }
    }
    val deviceCaps = remember(activeOps.size) {
        container.mediaResourceManager.inspectDeviceCapabilities()
    }

    val dedupedLegacyWorkflowRuns = remember(recoverableWorkflowRuns, durableCheckpoints) {
        val activeKeys = durableCheckpoints.map { "${it.originalInputPath}|${it.presetName}" }.toSet()
        recoverableWorkflowRuns.filterNot { "${it.inputFilePath}|${it.presetName}" in activeKeys }
    }

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Batch Queue, 1 = Activity & Recovery, 2 = History
    var resumingCheckpointId by remember { mutableStateOf<String?>(null) }
    val checkpointCancelFlag = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var expandedLogExecutionId by remember { mutableStateOf<String?>(null) }
    var pendingResumeReview by remember { mutableStateOf<com.example.domain.model.StagedOutputResult?>(null) }
    var checkpointIntegrityMap by remember { mutableStateOf<Map<String, com.example.engine.WorkflowCheckpointIntegrityReport>>(emptyMap()) }

    LaunchedEffect(durableCheckpoints) {
        val verified = mutableMapOf<String, com.example.engine.WorkflowCheckpointIntegrityReport>()
        durableCheckpoints.forEach { ck ->
            verified[ck.executionId] = container.workflowEngine.verifyCheckpointIntegrity(
                entity = ck,
                validator = container.outputValidator,
                resourceManager = container.mediaResourceManager
            )
        }
        checkpointIntegrityMap = verified
    }
    var selectedDocIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var operation by remember { mutableStateOf(BatchOperationType.COMPRESS) }
    var selectedWorkflowName by remember { mutableStateOf(BuiltInWorkflowTemplates.catalog.first().name) }
    var selectedWorkflowCategory by remember {
        mutableStateOf(StudioMediaCategory.fromId(BuiltInWorkflowTemplates.catalog.first().inputCategory))
    }
    var selectedWorkflowSteps by remember { mutableStateOf(BuiltInWorkflowTemplates.catalog.first().steps) }
    var compressionLevel by remember { mutableStateOf(CompressionLevel.MEDIUM) }
    var watermarkText by remember { mutableStateOf("") }
    var headerText by remember { mutableStateOf("") }
    var footerText by remember { mutableStateOf("") }
    var outputSubfolder by remember { mutableStateOf("BatchExports") }
    var perFileSuffixOverrides by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var hydratedProfiles by remember { mutableStateOf(false) }

    var historyQuery by remember { mutableStateOf("") }
    var showClearHistoryDialog by remember { mutableStateOf(false) }

    LaunchedEffect(profiles) {
        if (!hydratedProfiles && profiles.savedKeys.isNotEmpty()) {
            if (ToolProfileKeys.PDF_COMPRESS in profiles.savedKeys) {
                compressionLevel = CompressionLevel.entries.find { it.name == profiles.pdfCompress.level } ?: CompressionLevel.MEDIUM
            }
            if (ToolProfileKeys.WATERMARK in profiles.savedKeys && watermarkText.isBlank()) {
                watermarkText = profiles.watermark.text
            }
            if (ToolProfileKeys.HEADER_FOOTER in profiles.savedKeys) {
                if (headerText.isBlank()) headerText = profiles.headerFooter.headerText
                if (footerText.isBlank()) footerText = profiles.headerFooter.footerText
            }
            hydratedProfiles = true
        }
    }

    LaunchedEffect(preselectedDocIds, workspaceDocs) {
        if (preselectedDocIds.isNotEmpty()) {
            selectedDocIds = selectedDocIds + preselectedDocIds.toSet()
            val preDocs = workspaceDocs.filter { it.id in preselectedDocIds }
            val hasPdf = preDocs.any { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.PDF }
            val hasImage = preDocs.any { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.IMAGE }
            if (!hasPdf && hasImage && operation.compatibleCategory != StudioMediaCategory.IMAGE) {
                operation = BatchOperationType.IMAGE_COMPRESS
            } else if (hasPdf && operation.compatibleCategory != StudioMediaCategory.PDF) {
                operation = BatchOperationType.COMPRESS
            }
            activeTab = 0
            onConsumePreselected()
        }
    }

    val effectiveCategory = remember(operation, selectedWorkflowCategory) {
        if (operation == BatchOperationType.RUN_WORKFLOW_PRESET) selectedWorkflowCategory else operation.compatibleCategory
    }

    val compatibleDocs = remember(workspaceDocs, effectiveCategory) {
        workspaceDocs.filter { doc ->
            val cat = StudioMediaCategory.fromId(doc.mediaCategory).let {
                if (it == StudioMediaCategory.OTHER) StudioMediaCategory.detect(doc.name, doc.mimeType) else it
            }
            cat == effectiveCategory && File(doc.filePath).exists()
        }
    }

    val importMultipleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val added = mutableListOf<Long>()
                uris.forEach { uri ->
                    container.workspaceRepo.importUriToWorkspace(uri, sourceTool = "BATCH_IMPORT")
                        .onSuccess { added.add(it.id) }
                }
                if (added.isNotEmpty()) {
                    selectedDocIds = selectedDocIds + added
                    Toast.makeText(context, "Imported ${added.size} file(s) for batch processing.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 920.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Activity & Batch Center", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "Batch processing, live operations, recovery checkpoints, and history.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OfflinePrivacyBadge()
            }

            val busyOps = remember(activeOps) { activeOps.filter { it.phase.isBusy } }
            if (busyOps.isNotEmpty()) {
                val lead = busyOps.first()
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth().testTag("activity_active_ops_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Active (${busyOps.size}): ${lead.title}",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${lead.studioLabel} · ${lead.priority.label} · ${(lead.progress * 100).toInt()}%",
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (lead.cancellable) {
                            TextButton(onClick = { container.mediaResourceManager.requestCancelOperation(lead.operationId) }) {
                                Text("Cancel", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            val recoveryBadgeCount = recoverableDrafts.size + durableCheckpoints.size + dedupedLegacyWorkflowRuns.size
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    shape = SegmentedButtonDefaults.itemShape(0, 3),
                    modifier = Modifier.testTag("batch_tab_queue")
                ) {
                    Text("Batch (${queueState.items.size})", maxLines = 1)
                }
                SegmentedButton(
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    shape = SegmentedButtonDefaults.itemShape(1, 3),
                    modifier = Modifier.testTag("batch_tab_activity")
                ) {
                    Text("Activity ($recoveryBadgeCount)", maxLines = 1)
                }
                SegmentedButton(
                    selected = activeTab == 2,
                    onClick = { activeTab = 2 },
                    shape = SegmentedButtonDefaults.itemShape(2, 3),
                    modifier = Modifier.testTag("batch_tab_history")
                ) {
                    Text("History (${history.size})", maxLines = 1)
                }
            }

            if (activeTab == 0) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    // 1. Batch Operation Config Card
                    item {
                        ElevatedCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text("1. Choose Batch Operation (${operation.compatibleCategory.label})", style = MaterialTheme.typography.titleMedium)

                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(BatchOperationType.entries) { op ->
                                        FilterChip(
                                            selected = operation == op,
                                            onClick = {
                                                if (operation.compatibleCategory != op.compatibleCategory) {
                                                    selectedDocIds = emptySet()
                                                }
                                                operation = op
                                            },
                                            label = { Text(op.label) }
                                        )
                                    }
                                }

                                Text(operation.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                                when (operation) {
                                    BatchOperationType.COMPRESS,
                                    BatchOperationType.IMAGE_COMPRESS,
                                    BatchOperationType.IMAGE_CONVERT_WEBP -> {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            items(CompressionLevel.entries) { lvl ->
                                                FilterChip(
                                                    selected = compressionLevel == lvl,
                                                    onClick = { compressionLevel = lvl },
                                                    label = { Text(lvl.label) }
                                                )
                                            }
                                        }
                                    }

                                    BatchOperationType.WATERMARK,
                                    BatchOperationType.IMAGE_WATERMARK -> {
                                        OutlinedTextField(
                                            value = watermarkText,
                                            onValueChange = { watermarkText = it },
                                            label = { Text("Watermark Text") },
                                            placeholder = { Text("Enter watermark text…") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    BatchOperationType.HEADER_FOOTER -> {
                                        OutlinedTextField(
                                            value = headerText,
                                            onValueChange = { headerText = it },
                                            label = { Text("Header Template ({page}, {total}, {date})") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        OutlinedTextField(
                                            value = footerText,
                                            onValueChange = { footerText = it },
                                            label = { Text("Footer Template") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    BatchOperationType.RUN_WORKFLOW_PRESET -> {
                                        Text(
                                            "Select Workflow Template or Saved Preset (${selectedWorkflowCategory.label} · ${selectedWorkflowSteps.size} steps)",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            items(BuiltInWorkflowTemplates.catalog, key = { it.id }) { tpl ->
                                                val tplCat = StudioMediaCategory.fromId(tpl.inputCategory)
                                                FilterChip(
                                                    selected = selectedWorkflowName == tpl.name,
                                                    onClick = {
                                                        if (selectedWorkflowCategory != tplCat) selectedDocIds = emptySet()
                                                        selectedWorkflowName = tpl.name
                                                        selectedWorkflowCategory = tplCat
                                                        selectedWorkflowSteps = tpl.steps
                                                    },
                                                    label = { Text(tpl.name) },
                                                    modifier = Modifier.testTag("batch_wf_tpl_${tpl.id}")
                                                )
                                            }
                                            items(savedWorkflowPresets, key = { "saved_${it.id}" }) { preset ->
                                                FilterChip(
                                                    selected = selectedWorkflowName == preset.name,
                                                    onClick = {
                                                        val cat = StudioMediaCategory.fromId(preset.inputCategory)
                                                        val parsed = runCatching {
                                                            workflowJson.decodeFromString<List<WorkflowStepConfig>>(preset.stepsJson)
                                                        }.getOrDefault(emptyList())
                                                        if (parsed.isNotEmpty()) {
                                                            if (selectedWorkflowCategory != cat) selectedDocIds = emptySet()
                                                            selectedWorkflowName = preset.name
                                                            selectedWorkflowCategory = cat
                                                            selectedWorkflowSteps = parsed
                                                        }
                                                    },
                                                    label = { Text("Saved: ${preset.name}") }
                                                )
                                            }
                                        }
                                    }

                                    else -> Unit
                                }

                                OutlinedTextField(
                                    value = outputSubfolder,
                                    onValueChange = { outputSubfolder = it },
                                    label = { Text("Output Subfolder (in local Exports)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    // 2. Compatible File Selection Card (with Per-File Suffix Exceptions)
                    item {
                        ElevatedCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "2. Select ${effectiveCategory.label} (${selectedDocIds.count { id -> compatibleDocs.any { it.id == id } }})",
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (compatibleDocs.isNotEmpty()) {
                                            TextButton(
                                                onClick = {
                                                    val allIds = compatibleDocs.map { it.id }.toSet()
                                                    selectedDocIds = if (selectedDocIds.containsAll(allIds)) emptySet() else allIds
                                                }
                                            ) {
                                                Text(if (compatibleDocs.all { it.id in selectedDocIds }) "Clear" else "Select All")
                                            }
                                        }
                                        OutlinedButton(
                                            onClick = { importMultipleLauncher.launch(arrayOf("*/*")) },
                                            modifier = Modifier.testTag("batch_import_files_btn")
                                        ) {
                                            Icon(Icons.Outlined.UploadFile, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Import")
                                        }
                                    }
                                }

                                if (compatibleDocs.isEmpty()) {
                                    Text(
                                        "No ${effectiveCategory.label} in your workspace yet. Import files or switch operation above.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        compatibleDocs.take(20).forEach { doc ->
                                            val checked = selectedDocIds.contains(doc.id)
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (checked) {
                                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                                } else {
                                                    MaterialTheme.colorScheme.surfaceContainerLow
                                                },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        selectedDocIds = if (checked) selectedDocIds - doc.id else selectedDocIds + doc.id
                                                    }
                                            ) {
                                                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                    ) {
                                                        Checkbox(
                                                            checked = checked,
                                                            onCheckedChange = {
                                                                selectedDocIds = if (it) selectedDocIds + doc.id else selectedDocIds - doc.id
                                                            }
                                                        )
                                                        Column(modifier = Modifier.weight(1f)) {
                                                            Text(doc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                            Text(
                                                                "${doc.mediaCategory} · ${PdfValidationAndIo.formatBytes(doc.sizeBytes)}",
                                                                style = MonoLabelStyle,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                                            )
                                                        }
                                                    }
                                                    if (checked) {
                                                        OutlinedTextField(
                                                            value = perFileSuffixOverrides[doc.id].orEmpty(),
                                                            onValueChange = { s -> perFileSuffixOverrides = perFileSuffixOverrides + (doc.id to s) },
                                                            label = { Text("Optional Per-File Output Suffix Override") },
                                                            singleLine = true,
                                                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                val chosen = compatibleDocs.filter { selectedDocIds.contains(it.id) }
                                Button(
                                    onClick = {
                                        if (chosen.isEmpty()) {
                                            Toast.makeText(context, "Select at least one compatible file first.", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        if ((operation == BatchOperationType.WATERMARK || operation == BatchOperationType.IMAGE_WATERMARK) && watermarkText.isBlank()) {
                                            Toast.makeText(context, "Enter watermark text first.", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        val suffixMap = chosen.associate { it.filePath to perFileSuffixOverrides[it.id].orEmpty() }
                                        container.batchQueueManager.enqueueFiles(
                                            files = chosen.map { it.filePath to it.name },
                                            operation = operation,
                                            watermarkText = watermarkText,
                                            headerText = headerText,
                                            footerText = footerText,
                                            compressionLevel = compressionLevel,
                                            outputSubfolder = outputSubfolder,
                                            perFileSuffixes = suffixMap,
                                            workflowInputCategory = selectedWorkflowCategory.id,
                                            workflowSteps = if (operation == BatchOperationType.RUN_WORKFLOW_PRESET) selectedWorkflowSteps else emptyList()
                                        )
                                        selectedDocIds = emptySet()
                                        perFileSuffixOverrides = emptyMap()
                                    },
                                    enabled = chosen.isNotEmpty(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("batch_start_btn")
                                ) {
                                    Icon(Icons.Outlined.PlayArrow, null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Enqueue & Validate ${chosen.size} File(s)")
                                }
                            }
                        }
                    }

                    // 3. Active Queue Progress & Accurate Summary Report
                    if (queueState.items.isNotEmpty()) {
                        item {
                            val summary = queueState.summaryReport
                            val headerLabel = when {
                                queueState.isRunning && queueState.isPaused -> "Queue Paused"
                                queueState.isRunning -> "Processing & Validating Locally…"
                                summary.allSucceeded -> "All ${summary.succeededValidatedCount} Output(s) Verified"
                                summary.failedCount > 0 -> "Completed with ${summary.failedCount} Failure(s)"
                                else -> "Queue Stopped (${summary.succeededValidatedCount} verified)"
                            }

                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (!queueState.isRunning && summary.failedCount > 0) {
                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (!queueState.isRunning && summary.failedCount > 0) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(headerLabel, style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            text = "${summary.succeededValidatedCount} verified · ${summary.failedCount} failed · ${summary.cancelledCount} cancelled",
                                            style = MonoLabelStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    LinearProgressIndicator(
                                        progress = { queueState.overallProgress.coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(8.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                    )

                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (queueState.isRunning) {
                                            item {
                                                FilledTonalButton(
                                                    onClick = { container.batchQueueManager.togglePause() },
                                                    modifier = Modifier.testTag("batch_pause_resume_btn")
                                                ) {
                                                    Icon(if (queueState.isPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, null, Modifier.size(16.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(if (queueState.isPaused) "Resume" else "Pause")
                                                }
                                            }
                                            item {
                                                OutlinedButton(
                                                    onClick = { container.batchQueueManager.cancelAll() },
                                                    modifier = Modifier.testTag("batch_cancel_btn")
                                                ) {
                                                    Icon(Icons.Outlined.Cancel, null, Modifier.size(16.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Cancel")
                                                }
                                            }
                                        }
                                        if ((summary.failedCount > 0 || summary.cancelledCount > 0) && !queueState.isRunning) {
                                            item {
                                                FilledTonalButton(
                                                    onClick = { container.batchQueueManager.retryFailed() },
                                                    modifier = Modifier.testTag("batch_retry_btn")
                                                ) {
                                                    Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Retry Failed")
                                                }
                                            }
                                        }
                                        item {
                                            TextButton(
                                                onClick = { container.batchQueueManager.clearCompleted() },
                                                modifier = Modifier.testTag("batch_clear_btn")
                                            ) { Text("Clear Finished") }
                                        }
                                    }
                                }
                            }
                        }

                        items(queueState.items, key = { it.id }) { item ->
                            val statusColor = when (item.status) {
                                BatchItemStatus.SUCCEEDED -> VerifiedEmerald
                                BatchItemStatus.FAILED -> MaterialTheme.colorScheme.error
                                BatchItemStatus.CANCELLED -> WarningAmber
                                BatchItemStatus.RUNNING -> MaterialTheme.colorScheme.primary
                                BatchItemStatus.QUEUED -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            ElevatedCard(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(item.operation.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = statusColor.copy(alpha = 0.14f)
                                        ) {
                                            Text(
                                                text = if (item.status == BatchItemStatus.SUCCEEDED && item.validated) "VERIFIED ✓" else item.status.name,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = statusColor,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                        }
                                    }

                                    if (item.status == BatchItemStatus.RUNNING) {
                                        LinearProgressIndicator(
                                            progress = { item.progress.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    if (item.message.isNotBlank()) {
                                        Text(
                                            text = item.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (item.status == BatchItemStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        val outPath = item.outputPath
                                        if (item.status == BatchItemStatus.SUCCEEDED && outPath != null) {
                                            val outFile = File(outPath)
                                            if (outFile.exists() && outFile.isFile && outFile.extension.equals("pdf", ignoreCase = true)) {
                                                FilledTonalButton(onClick = { onOpenReader(outFile) }) {
                                                    Icon(Icons.Outlined.MenuBook, null, Modifier.size(16.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Open Output PDF")
                                                }
                                            }
                                        }
                                        if (item.status == BatchItemStatus.FAILED && !queueState.isRunning) {
                                            OutlinedButton(onClick = { container.batchQueueManager.retrySingleItem(item.id) }) {
                                                Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Retry Item")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (activeTab == 1) {
                // 2.5 Activity, Resource Monitor & Recovery Center
                LazyColumn(
                    modifier = Modifier.fillMaxSize().testTag("activity_recovery_list"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    item {
                        ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Device Processing Budget", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Thermal: ${deviceCaps.thermalStatusLabel} · Free Heap: ${deviceCaps.availableHeapMb} MB · Max Recommended FPS: ${deviceCaps.maxRecommendedVideoFps}",
                                    style = MonoLabelStyle,
                                    color = if (deviceCaps.isThermalThrottled || deviceCaps.isLowMemory) WarningAmber else VerifiedEmerald
                                )
                                Text(
                                    "Interactive renders prioritize responsiveness and defer background tasks while busy.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    item {
                        ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Live & Recent Operations (${activeOps.size})", style = MaterialTheme.typography.titleMedium)
                                if (activeOps.isEmpty()) {
                                    Text("No active or recent foreground tasks.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    activeOps.take(8).forEach { op ->
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(op.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(
                                                        "${op.studioLabel} · ${op.phase.label} · ${op.priority.label}",
                                                        style = MonoLabelStyle,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                if (op.cancellable && op.phase.isBusy) {
                                                    TextButton(onClick = { container.mediaResourceManager.requestCancelOperation(op.operationId) }) {
                                                        Text("Cancel", color = MaterialTheme.colorScheme.error)
                                                    }
                                                } else {
                                                    Text("${(op.progress * 100).toInt()}%", style = MonoLabelStyle)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Recoverable Unsaved Drafts (${recoverableDrafts.size})", style = MaterialTheme.typography.titleMedium)
                                if (recoverableDrafts.isEmpty()) {
                                    Text("All studio editing sessions are cleanly saved.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    recoverableDrafts.forEach { sess ->
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            modifier = Modifier.fillMaxWidth().testTag("recoverable_draft_${sess.sessionId}")
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(sess.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(
                                                        "${sess.studioKind.label} · ${sess.versionSnapshots.size} snapshot(s)",
                                                        style = MonoLabelStyle,
                                                        color = WarningAmber
                                                    )
                                                }
                                                TextButton(
                                                    onClick = {
                                                        scope.launch {
                                                            container.editingSessionStore.deleteSession(sess.sessionId)
                                                            Toast.makeText(context, "Discarded draft ${sess.title}", Toast.LENGTH_SHORT).show()
                                                        }
                                                    }
                                                ) { Text("Discard", color = MaterialTheme.colorScheme.error) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Durable Workflow Checkpoints (${durableCheckpoints.size})", style = MaterialTheme.typography.titleMedium)
                                if (durableCheckpoints.isEmpty() && dedupedLegacyWorkflowRuns.isEmpty()) {
                                    Text(
                                        "No interrupted or failed workflow checkpoints pending.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    durableCheckpoints.forEach { ck ->
                                        val integrity = checkpointIntegrityMap[ck.executionId]
                                        val isResumingThis = resumingCheckpointId == ck.executionId
                                        val logsExpanded = expandedLogExecutionId == ck.executionId
                                        val parsedLogs = remember(ck.stepLogsJson) {
                                            runCatching {
                                                workflowJson.decodeFromString<List<com.example.engine.WorkflowStepLog>>(ck.stepLogsJson)
                                            }.getOrDefault(emptyList())
                                        }
                                        val canResume = integrity?.isResumable == true
                                        val canRestart = integrity?.canRestartFromOriginal == true

                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (canResume) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
                                            else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("durable_checkpoint_${ck.executionId}")
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(ck.presetName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        Text(
                                                            "${ck.status} · Step ${ck.nextStepIndex}/${ck.totalStepCount} · Input: ${ck.originalInputName}",
                                                            style = MonoLabelStyle,
                                                            color = MaterialTheme.colorScheme.primary
                                                        )
                                                    }
                                                    Surface(
                                                        shape = RoundedCornerShape(999.dp),
                                                        color = if (canResume) VerifiedEmerald.copy(alpha = 0.14f) else WarningAmber.copy(alpha = 0.16f)
                                                    ) {
                                                        Text(
                                                            text = if (canResume) "VERIFIED" else "NEEDS ACTION",
                                                            style = MonoLabelStyle,
                                                            color = if (canResume) VerifiedEmerald else WarningAmber,
                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                        )
                                                    }
                                                }

                                                if (!ck.errorReason.isNullOrBlank()) {
                                                    Text(
                                                        text = ck.errorReason,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.error
                                                    )
                                                }
                                                if (integrity != null) {
                                                    Text(
                                                        text = integrity.summary,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = if (integrity.isResumable) VerifiedEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                Text(
                                                    text = "Last valid intermediate: ${File(ck.lastValidFilePath).name}",
                                                    style = MonoLabelStyle,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )

                                                if (isResumingThis) {
                                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                                }

                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    if (isResumingThis) {
                                                        OutlinedButton(
                                                            onClick = {
                                                                checkpointCancelFlag.set(true)
                                                                container.mediaResourceManager.requestCancelOperation("checkpoint_${ck.executionId}")
                                                            },
                                                            modifier = Modifier.testTag("checkpoint_cancel_btn_${ck.executionId}")
                                                        ) {
                                                            Text("Cancel", color = MaterialTheme.colorScheme.error)
                                                        }
                                                    } else {
                                                        if (canResume) {
                                                            Button(
                                                                enabled = resumingCheckpointId == null,
                                                                onClick = {
                                                                    val opId = "checkpoint_${ck.executionId}"
                                                                    val admission = container.mediaResourceManager.evaluateOperationAdmission(
                                                                        estimate = com.example.engine.OperationWorkloadEstimate(
                                                                            estimatedOutputBytes = (File(ck.lastValidFilePath).length() * 3L).coerceAtLeast(2L * 1024L * 1024L),
                                                                            priority = OperationPriority.INTERACTIVE
                                                                        ),
                                                                        targetDir = container.workspaceRepo.exportsDir
                                                                    )
                                                                    if (admission.outcome == com.example.engine.OperationAdmissionOutcome.REJECTED_RESOURCE) {
                                                                        Toast.makeText(context, admission.reason, Toast.LENGTH_LONG).show()
                                                                        return@Button
                                                                    }
                                                                    if (!container.mediaResourceManager.beginOperation(
                                                                            operationId = opId,
                                                                            studioLabel = "Workflow Recovery",
                                                                            title = "Resuming ${ck.presetName}",
                                                                            phase = StudioWorkflowPhase.PROCESSING,
                                                                            priority = OperationPriority.INTERACTIVE,
                                                                            onCancel = { checkpointCancelFlag.set(true) }
                                                                        )
                                                                    ) {
                                                                        Toast.makeText(context, "Operation already running.", Toast.LENGTH_SHORT).show()
                                                                        return@Button
                                                                    }
                                                                    checkpointCancelFlag.set(false)
                                                                    resumingCheckpointId = ck.executionId
                                                                    scope.launch {
                                                                        try {
                                                                            val result = container.workflowEngine.resumeFromDurableCheckpoint(
                                                                                entity = ck,
                                                                                workspaceRepo = container.workspaceRepo,
                                                                                validator = container.outputValidator,
                                                                                resourceManager = container.mediaResourceManager,
                                                                                tempFileProvider = { p, ext -> container.sessionManager.createStagedFile(p, ext) },
                                                                                finalOutputProvider = { b, ext -> container.sessionManager.createStagedFile(b, ext) },
                                                                                isCancelled = { checkpointCancelFlag.get() },
                                                                                onStepProgress = { i, total, label ->
                                                                                    container.mediaResourceManager.updateOperation(
                                                                                        operationId = opId,
                                                                                        progress = i.toFloat() / total.coerceAtLeast(1),
                                                                                        detail = "Step ${i + 1}/$total: $label"
                                                                                    )
                                                                                }
                                                                            )
                                                                            result.onSuccess { runRes ->
                                                                                val outExt = runRes.outputFile.extension.lowercase().ifBlank { "bin" }
                                                                                val report = container.outputValidator.validateOutput(
                                                                                    outputFile = runRes.outputFile,
                                                                                    originalFile = File(ck.originalInputPath).takeIf { it.exists() }
                                                                                )
                                                                                val destKind = when (outExt) {
                                                                                    "pdf", "docx", "xlsx", "pptx", "txt", "md", "csv", "tsv" -> com.example.domain.model.OutputDestinationKind.DOCUMENTS
                                                                                    "zip" -> com.example.domain.model.OutputDestinationKind.ARCHIVES
                                                                                    else -> com.example.domain.model.OutputDestinationKind.MEDIA
                                                                                }
                                                                                pendingResumeReview = com.example.domain.model.StagedOutputResult(
                                                                                    toolId = "WORKFLOW_RESUME",
                                                                                    toolTitle = "Resumed: ${ck.presetName}",
                                                                                    summary = runRes.stepSummaries.joinToString(" · "),
                                                                                    stagedFiles = listOf(runRes.outputFile),
                                                                                    originalFile = File(ck.originalInputPath).takeIf { it.exists() },
                                                                                    suggestedBaseName = "${File(ck.originalInputPath).nameWithoutExtension}_resumed",
                                                                                    extension = outExt,
                                                                                    mimeType = StudioMediaCategory.mimeForExtension(outExt),
                                                                                    destinationKind = destKind,
                                                                                    validation = report
                                                                                )
                                                                                Toast.makeText(context, "Workflow resumed & completed!", Toast.LENGTH_SHORT).show()
                                                                            }.onFailure { err ->
                                                                                Toast.makeText(context, err.message ?: "Resume failed", Toast.LENGTH_LONG).show()
                                                                            }
                                                                        } finally {
                                                                            container.mediaResourceManager.finishOperation(opId, StudioWorkflowPhase.COMPLETED)
                                                                            resumingCheckpointId = null
                                                                        }
                                                                    }
                                                                },
                                                                modifier = Modifier.testTag("checkpoint_resume_btn_${ck.executionId}")
                                                            ) {
                                                                Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp))
                                                                Spacer(Modifier.width(4.dp))
                                                                Text("Resume")
                                                            }
                                                        }
                                                        if (canRestart) {
                                                            FilledTonalButton(
                                                                enabled = resumingCheckpointId == null,
                                                                onClick = {
                                                                    val opId = "checkpoint_${ck.executionId}"
                                                                    val admission = container.mediaResourceManager.evaluateOperationAdmission(
                                                                        estimate = com.example.engine.OperationWorkloadEstimate(
                                                                            estimatedOutputBytes = (File(ck.originalInputPath).length() * 3L).coerceAtLeast(2L * 1024L * 1024L),
                                                                            priority = OperationPriority.INTERACTIVE
                                                                        ),
                                                                        targetDir = container.workspaceRepo.exportsDir
                                                                    )
                                                                    if (admission.outcome == com.example.engine.OperationAdmissionOutcome.REJECTED_RESOURCE) {
                                                                        Toast.makeText(context, admission.reason, Toast.LENGTH_LONG).show()
                                                                        return@FilledTonalButton
                                                                    }
                                                                    if (!container.mediaResourceManager.beginOperation(
                                                                            operationId = opId,
                                                                            studioLabel = "Workflow Recovery",
                                                                            title = "Restarting ${ck.presetName}",
                                                                            phase = StudioWorkflowPhase.PROCESSING,
                                                                            priority = OperationPriority.INTERACTIVE,
                                                                            onCancel = { checkpointCancelFlag.set(true) }
                                                                        )
                                                                    ) {
                                                                        Toast.makeText(context, "Operation already running.", Toast.LENGTH_SHORT).show()
                                                                        return@FilledTonalButton
                                                                    }
                                                                    checkpointCancelFlag.set(false)
                                                                    resumingCheckpointId = ck.executionId
                                                                    scope.launch {
                                                                        try {
                                                                            val steps = runCatching {
                                                                                workflowJson.decodeFromString<List<WorkflowStepConfig>>(ck.immutableStepsJson)
                                                                            }.getOrDefault(emptyList())
                                                                            if (steps.isNotEmpty()) {
                                                                                val result = container.workflowEngine.executeDurableWorkflow(
                                                                                    workspaceRepo = container.workspaceRepo,
                                                                                    inputFile = File(ck.originalInputPath),
                                                                                    inputCategory = ck.inputCategory,
                                                                                    steps = steps,
                                                                                    presetName = ck.presetName,
                                                                                    presetId = ck.presetId,
                                                                                    projectId = ck.projectId,
                                                                                    tempFileProvider = { p, ext -> container.sessionManager.createStagedFile(p, ext) },
                                                                                    finalOutputProvider = { b, ext -> container.sessionManager.createStagedFile(b, ext) },
                                                                                    isCancelled = { checkpointCancelFlag.get() },
                                                                                    onStepProgress = { i, total, label ->
                                                                                        container.mediaResourceManager.updateOperation(
                                                                                            operationId = opId,
                                                                                            progress = i.toFloat() / total.coerceAtLeast(1),
                                                                                            detail = "Step ${i + 1}/$total: $label"
                                                                                        )
                                                                                    },
                                                                                    existingExecutionId = ck.executionId,
                                                                                    retryCount = ck.retryCount + 1
                                                                                )
                                                                                result.onSuccess { runRes ->
                                                                                    val outExt = runRes.outputFile.extension.lowercase().ifBlank { "bin" }
                                                                                    val report = container.outputValidator.validateOutput(runRes.outputFile, File(ck.originalInputPath))
                                                                                    val destKind = when (outExt) {
                                                                                        "pdf", "docx", "xlsx", "pptx", "txt", "md", "csv", "tsv" -> com.example.domain.model.OutputDestinationKind.DOCUMENTS
                                                                                        "zip" -> com.example.domain.model.OutputDestinationKind.ARCHIVES
                                                                                        else -> com.example.domain.model.OutputDestinationKind.MEDIA
                                                                                    }
                                                                                    pendingResumeReview = com.example.domain.model.StagedOutputResult(
                                                                                        toolId = "WORKFLOW_RESTART",
                                                                                        toolTitle = "Restarted: ${ck.presetName}",
                                                                                        summary = runRes.stepSummaries.joinToString(" · "),
                                                                                        stagedFiles = listOf(runRes.outputFile),
                                                                                        originalFile = File(ck.originalInputPath),
                                                                                        suggestedBaseName = "${File(ck.originalInputPath).nameWithoutExtension}_workflow",
                                                                                        extension = outExt,
                                                                                        mimeType = StudioMediaCategory.mimeForExtension(outExt),
                                                                                        destinationKind = destKind,
                                                                                        validation = report
                                                                                    )
                                                                                }.onFailure { err ->
                                                                                    Toast.makeText(context, err.message ?: "Restart failed", Toast.LENGTH_LONG).show()
                                                                                }
                                                                            }
                                                                        } finally {
                                                                            container.mediaResourceManager.finishOperation(opId, StudioWorkflowPhase.COMPLETED)
                                                                            resumingCheckpointId = null
                                                                        }
                                                                    }
                                                                },
                                                                modifier = Modifier.testTag("checkpoint_restart_btn_${ck.executionId}")
                                                            ) {
                                                                Icon(Icons.Outlined.RestartAlt, null, Modifier.size(16.dp))
                                                                Spacer(Modifier.width(4.dp))
                                                                Text("Restart")
                                                            }
                                                        }
                                                    }

                                                    OutlinedButton(
                                                        onClick = {
                                                            expandedLogExecutionId = if (logsExpanded) null else ck.executionId
                                                        },
                                                        modifier = Modifier.testTag("checkpoint_logs_btn_${ck.executionId}")
                                                    ) {
                                                        Text(if (logsExpanded) "Hide Logs" else "Logs (${parsedLogs.size})")
                                                    }
                                                }

                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    if (ck.projectId != null && onOpenProject != null) {
                                                        TextButton(onClick = { onOpenProject(ck.projectId) }) {
                                                            Icon(Icons.Outlined.Workspaces, null, Modifier.size(15.dp))
                                                            Spacer(Modifier.width(4.dp))
                                                            Text("Open Project")
                                                        }
                                                    }
                                                    TextButton(
                                                        onClick = {
                                                            scope.launch {
                                                                container.workspaceRepo.deleteWorkflowCheckpointPreservingOutputs(ck.executionId)
                                                                Toast.makeText(context, "Removed checkpoint history (outputs preserved).", Toast.LENGTH_SHORT).show()
                                                            }
                                                        },
                                                        modifier = Modifier.testTag("checkpoint_remove_btn_${ck.executionId}")
                                                    ) {
                                                        Text("Remove History", color = MaterialTheme.colorScheme.error)
                                                    }
                                                }

                                                if (logsExpanded && parsedLogs.isNotEmpty()) {
                                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                                    parsedLogs.forEach { log ->
                                                        Text(
                                                            text = "Step ${log.stepIndex + 1} (${log.stepLabel}): ${if (log.succeeded) "OK" else "FAIL"} — ${log.detail}",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = if (log.succeeded) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    // Legacy v2.5 run history entries without durable checkpoint records
                                    dedupedLegacyWorkflowRuns.forEach { run ->
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            modifier = Modifier.fillMaxWidth().testTag("workflow_checkpoint_${run.id}")
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text("${run.presetName} · ${run.status}", style = MaterialTheme.typography.titleSmall)
                                                    Text(
                                                        "Step ${run.completedStepCount}/${run.totalStepCount} · ${run.errorMessage.orEmpty().ifBlank { "Interrupted before completion" }}",
                                                        style = MaterialTheme.typography.bodySmall
                                                    )
                                                }
                                                TextButton(
                                                    onClick = {
                                                        scope.launch { container.workspaceRepo.deleteWorkflowRun(run.id) }
                                                    }
                                                ) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Processing History Tab
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = historyQuery,
                        onValueChange = { historyQuery = it },
                        placeholder = { Text("Filter history by tool or filename…") },
                        leadingIcon = { Icon(Icons.Outlined.Search, null) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    if (history.isNotEmpty()) {
                        IconButton(
                            onClick = { showClearHistoryDialog = true },
                            modifier = Modifier.testTag("clear_history_btn")
                        ) {
                            Icon(Icons.Outlined.DeleteSweep, contentDescription = "Clear history")
                        }
                    }
                }

                val filtered = remember(history, historyQuery) {
                    val q = historyQuery.trim().lowercase()
                    if (q.isEmpty()) history
                    else history.filter {
                        it.toolTitle.lowercase().contains(q) ||
                            it.inputFileName.lowercase().contains(q) ||
                            it.summary.lowercase().contains(q)
                    }
                }

                if (filtered.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.History, null, modifier = Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("No processing logs yet", style = MaterialTheme.typography.titleMedium)
                            Text("Completed conversions, edits, and batch runs appear here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        items(filtered, key = { it.id }) { entry ->
                            HistoryItemCard(entry = entry, onOpenReader = onOpenReader)
                        }
                    }
                }
            }
        }
    }

    if (showClearHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            title = { Text("Clear Processing History?") },
            text = { Text("This clears local operation logs only. Your saved workspace files remain untouched.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch { container.workspaceRepo.clearHistory() }
                        showClearHistoryDialog = false
                    }
                ) { Text("Clear Logs") }
            },
            dismissButton = { TextButton(onClick = { showClearHistoryDialog = false }) { Text("Cancel") } }
        )
    }

    pendingResumeReview?.let { staged ->
        com.example.ui.components.UniversalOutputReviewDialog(
            staged = staged,
            container = container,
            onBackToEdit = {
                container.sessionManager.dismissReviewAndCleanup(staged)
                pendingResumeReview = null
            },
            onCommitted = { savedFiles, _ ->
                pendingResumeReview = null
                savedFiles.firstOrNull()?.let { f ->
                    if (f.extension.equals("pdf", ignoreCase = true)) {
                        onOpenReader(f)
                    }
                }
            }
        )
    }
}

@Composable
private fun HistoryItemCard(
    entry: ProcessingHistoryEntity,
    onOpenReader: (File) -> Unit
) {
    val formatter = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    val isSuccess = entry.status.equals("COMPLETED", ignoreCase = true)
    val badgeColor = if (isSuccess) VerifiedEmerald else MaterialTheme.colorScheme.error

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(entry.toolTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(formatter.format(Date(entry.timestamp)), style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Input: ${entry.inputFileName}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(entry.summary, style = MaterialTheme.typography.bodySmall, color = badgeColor)
            val path = entry.outputFilePath
            if (path != null) {
                val outFile = File(path)
                if (outFile.exists() && outFile.isFile && outFile.extension.equals("pdf", ignoreCase = true)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { onOpenReader(outFile) }) {
                            Icon(Icons.Outlined.MenuBook, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open PDF")
                        }
                    }
                }
            }
        }
    }
}
