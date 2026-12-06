package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.ImageExportProfile
import com.example.data.local.ToolProfileKeys
import com.example.data.local.ToolProfilesSnapshot
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.*
import com.example.ui.components.*
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.StudioWindowWidthClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.roundToInt

private enum class ImageStudioTab(val id: String, val label: String) {
    LAYERS("LAYERS", "Layers"),
    SELECT("SELECT", "Select & Mask"),
    ADJUST("ADJUST", "Adjust"),
    TRANSFORM("TRANSFORM", "Transform"),
    BACKGROUND("BACKGROUND", "Background"),
    MARKUP("MARKUP", "Markup"),
    OPTIMIZE("OPTIMIZE", "Export"),
    BATCH("BATCH", "Batch"),
    EXIF("EXIF", "EXIF Privacy")
}

@Composable
fun ImageStudioScreen(
    initialDocId: Long,
    initialMode: String,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val semantic = LocalStudioSemanticColors.current
    val windowClass = LocalStudioWindowClass.current
    val json = remember { Json { ignoreUnknownKeys = true; encodeDefaults = true } }
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())

    val workspaceImages = remember(workspaceDocs) {
        workspaceDocs.filter { StudioMediaCategory.fromId(it.mediaCategory) == StudioMediaCategory.IMAGE }
    }

    var selectedDoc by remember(initialDocId, workspaceDocs) {
        mutableStateOf(if (initialDocId > 0L) workspaceDocs.firstOrNull { it.id == initialDocId } else null)
    }
    LaunchedEffect(initialDocId) {
        if (initialDocId > 0L && selectedDoc == null) {
            selectedDoc = container.workspaceRepo.getDocumentById(initialDocId)
        } else if (initialDocId <= 0L && selectedDoc == null) {
            container.sessionManager.state.value.activeDocument
                ?.takeIf { StudioMediaCategory.fromId(it.mediaCategory) == StudioMediaCategory.IMAGE && File(it.filePath).exists() }
                ?.let { selectedDoc = it }
        }
    }

    var activeTab by remember(initialMode) {
        mutableStateOf(ImageStudioTab.entries.firstOrNull { it.id.equals(initialMode, true) } ?: ImageStudioTab.ADJUST)
    }
    var inspectorOpen by remember(windowClass) { mutableStateOf(windowClass != StudioWindowWidthClass.COMPACT) }

    // Genuine layered project model + Undo/Redo + Persistent session
    var project by remember(selectedDoc?.id) { mutableStateOf<ImageProjectModel?>(null) }
    var undoStack by remember(selectedDoc?.id) { mutableStateOf<List<ImageProjectModel>>(emptyList()) }
    var redoStack by remember(selectedDoc?.id) { mutableStateOf<List<ImageProjectModel>>(emptyList()) }
    var activeSessionId by remember(selectedDoc?.id) { mutableStateOf<String?>(null) }
    var showHistoryDialog by remember { mutableStateOf(false) }

    // Zoom & pan canvas state
    var canvasZoom by remember(selectedDoc?.id) { mutableFloatStateOf(1f) }
    var canvasPan by remember(selectedDoc?.id) { mutableStateOf(Offset.Zero) }
    var maskPreviewLayerId by remember(selectedDoc?.id) { mutableStateOf<String?>(null) }

    // Interactive tools state
    var selectionShapeKind by remember { mutableStateOf(SelectionShapeKind.RECTANGLE) }
    var activeSelectionDragStart by remember { mutableStateOf<NormalizedPoint?>(null) }
    var activeFreehandPts by remember { mutableStateOf<List<NormalizedPoint>>(emptyList()) }
    var activeRetouchKind by remember { mutableStateOf(RetouchKind.BLEMISH_HEAL) }
    var retouchRadius by remember { mutableFloatStateOf(0.045f) }
    var drawColorArgb by remember { mutableIntStateOf(AndroidColor.rgb(224, 90, 43)) }
    var activeDrawPts by remember { mutableStateOf<List<NormalizedPoint>>(emptyList()) }

    var renderedPreview by remember { mutableStateOf<Bitmap?>(null) }
    var exportFormat by remember { mutableStateOf(ImageExportFormat.JPEG) }
    var exportQuality by remember { mutableFloatStateOf(86f) }
    var useTargetKb by remember { mutableStateOf(false) }
    var targetKbText by remember { mutableStateOf("250") }
    var resizeWidthText by remember { mutableStateOf("") }
    var preserveTransparency by remember { mutableStateOf(true) }
    var preserveExif by remember { mutableStateOf(false) }
    var rememberProfile by remember { mutableStateOf(true) }
    var hydratedProfile by remember { mutableStateOf(false) }

    // Batch image state
    var batchSelectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var batchFormat by remember { mutableStateOf(ImageExportFormat.JPEG) }
    var batchQuality by remember { mutableFloatStateOf(84f) }
    var batchMaxWidthText by remember { mutableStateOf("1920") }
    var batchStripExif by remember { mutableStateOf(true) }
    var batchBusy by remember { mutableStateOf(false) }
    var batchCancelled by remember { mutableStateOf(false) }
    var batchProgressLabel by remember { mutableStateOf("Processing…") }
    var batchReport by remember { mutableStateOf<BatchImageReport?>(null) }

    var exifReport by remember(selectedDoc?.id) { mutableStateOf<ExifMetadataReport?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }
    var lastSavedFile by remember { mutableStateOf<File?>(null) }
    var lastSavedSummary by remember { mutableStateOf("") }

    fun commitProject(next: ImageProjectModel) {
        val current = project
        if (current != null && next != current) {
            undoStack = (undoStack + current).takeLast(25)
            redoStack = emptyList()
            project = next
            val doc = selectedDoc
            scope.launch {
                val payload = runCatching { json.encodeToString(next) }.getOrNull() ?: return@launch
                val saved = container.editingSessionStore.saveWorkingDraft(
                    sessionId = activeSessionId,
                    studioKind = EditingStudioKind.IMAGE,
                    fileCategory = ExpandedFileCategory.IMAGE,
                    title = next.title,
                    formatExtension = exportFormat.ext,
                    sourceDocumentId = doc?.id,
                    sourceFilePath = doc?.filePath,
                    workingPayloadJson = payload,
                    hasUnsavedChanges = true
                )
                activeSessionId = saved.sessionId
                container.editingSessionStore.maybeAddAutoCheckpoint(
                    sessionId = saved.sessionId,
                    summary = "${next.layers.size} layer(s)",
                    payloadJson = payload
                )
            }
        } else {
            project = next
        }
    }

    LaunchedEffect(profiles.imageExport) {
        if (!hydratedProfile && ToolProfileKeys.IMAGE_EXPORT in profiles.savedKeys) {
            val p = profiles.imageExport
            exportFormat = ImageExportFormat.entries.find { it.name == p.format } ?: ImageExportFormat.JPEG
            exportQuality = p.quality.toFloat()
            if (p.targetMaxKb.isNotBlank()) {
                useTargetKb = true
                targetKbText = p.targetMaxKb
            }
            resizeWidthText = p.resizeMaxWidth
            hydratedProfile = true
        }
    }

    LaunchedEffect(selectedDoc?.filePath) {
        val doc = selectedDoc ?: return@LaunchedEffect
        container.sessionManager.setActiveDocument(doc)
        val file = File(doc.filePath)
        exifReport = container.imageEngine.readExifSummary(file).getOrNull()
        lastSavedFile = null

        val recovered = container.editingSessionStore.findRecoverableSession(EditingStudioKind.IMAGE, doc.filePath)
        val restored = recovered?.let {
            runCatching { json.decodeFromString<ImageProjectModel>(it.workingPayloadJson) }.getOrNull()
        }
        if (restored != null) {
            activeSessionId = recovered.sessionId
            project = restored
        } else {
            activeSessionId = null
            project = ImageProjectModel.fromBaseImage(doc.filePath, doc.name.substringBeforeLast('.'))
        }
    }

    LaunchedEffect(project, maskPreviewLayerId) {
        val current = project ?: run { renderedPreview = null; return@LaunchedEffect }
        renderedPreview = withContext(Dispatchers.Default) {
            container.imageLayerCompositor.renderComposite(
                project = current,
                maxDimension = 1080,
                showMaskOverlayForLayerId = maskPreviewLayerId
            ).getOrNull()
        }
    }

    fun stageLayeredExport() {
        val doc = selectedDoc ?: return
        val current = project ?: return
        if (busy) return
        val srcFile = File(doc.filePath)
        val srcDims = container.mediaResourceManager.readImageDimensions(srcFile)
        val estPixels = if (srcDims != null) srcDims.first.toLong() * srcDims.second.toLong() else 0L
        val admission = container.mediaResourceManager.evaluateOperationAdmission(
            estimate = OperationWorkloadEstimate(
                estimatedOutputBytes = (srcFile.length() * 2L).coerceAtLeast(1024L * 1024L),
                imagePixels = estPixels,
                priority = OperationPriority.INTERACTIVE
            ),
            targetDir = container.workspaceRepo.exportsDir
        )
        if (admission.outcome == OperationAdmissionOutcome.REJECTED_RESOURCE) {
            Toast.makeText(context, admission.reason, Toast.LENGTH_LONG).show()
            return
        }
        val requestedMaxWidth = resizeWidthText.toIntOrNull() ?: 0
        val effectiveMaxWidth = if (admission.outcome == OperationAdmissionOutcome.THROTTLED_DEGRADE) {
            Toast.makeText(context, admission.reason, Toast.LENGTH_SHORT).show()
            if (requestedMaxWidth in 1..admission.recommendedMaxImageDim) requestedMaxWidth else admission.recommendedMaxImageDim
        } else {
            requestedMaxWidth
        }
        val opId = "image_export_${doc.id}"
        if (!container.mediaResourceManager.beginOperation(opId, "Image Studio", "Export ${current.title}", StudioWorkflowPhase.EXPORTING, priority = OperationPriority.INTERACTIVE)) return
        busy = true
        scope.launch {
            runCatching {
                if (rememberProfile) {
                    container.toolProfileStore.update(ToolProfileKeys.IMAGE_EXPORT) { snap ->
                        snap.copy(
                            imageExport = ImageExportProfile(
                                format = exportFormat.name,
                                quality = exportQuality.roundToInt(),
                                targetMaxKb = if (useTargetKb) targetKbText else "",
                                resizeMaxWidth = resizeWidthText,
                                watermarkText = current.watermarkText,
                                watermarkOpacity = current.watermarkOpacity
                            )
                        )
                    }
                }
                val src = File(doc.filePath)
                val finalFmt = if (current.removeBackground && current.bgReplacementColorArgb == null && preserveTransparency) {
                    ImageExportFormat.PNG
                } else exportFormat
                val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_edited", finalFmt.ext)
                val rep = container.imageLayerCompositor.exportLayeredProject(
                    project = current,
                    outputFile = staged,
                    options = ImageExportOptions(
                        format = finalFmt,
                        quality = exportQuality.roundToInt(),
                        targetMaxKb = if (useTargetKb) targetKbText.toIntOrNull() else null,
                        maxWidthPx = effectiveMaxWidth,
                        preserveTransparency = preserveTransparency,
                        preserveExifMetadata = preserveExif
                    )
                ).getOrThrow()
                val validation = container.outputValidator.validateOutput(rep.outputFile, src)
                StagedOutputResult(
                    toolId = "IMAGE_STUDIO",
                    toolTitle = "Image Studio (${current.layers.size} layer${if (current.layers.size == 1) "" else "s"})",
                    summary = "${rep.width}×${rep.height}px (${rep.format.ext.uppercase()}, Q${rep.qualityUsed}) · ${PdfValidationAndIo.formatBytes(rep.originalBytes)} → ${PdfValidationAndIo.formatBytes(rep.resultingBytes)}",
                    stagedFiles = listOf(rep.outputFile),
                    primaryFile = rep.outputFile,
                    originalFile = src,
                    sourceDocId = doc.id,
                    suggestedBaseName = "${src.nameWithoutExtension}_edited",
                    extension = rep.format.ext,
                    mimeType = StudioMediaCategory.mimeForExtension(rep.format.ext),
                    destinationKind = OutputDestinationKind.MEDIA,
                    validation = validation
                )
            }.onSuccess { staged ->
                container.mediaResourceManager.finishOperation(opId, StudioWorkflowPhase.AWAITING_APPROVAL, staged.summary)
                pendingReview = staged
            }.onFailure { err ->
                container.mediaResourceManager.finishOperation(opId, StudioWorkflowPhase.FAILED, err.message ?: "Export failed")
                Toast.makeText(context, err.message ?: "Image export failed", Toast.LENGTH_LONG).show()
            }
            busy = false
        }
    }

    val activeLayerName = project?.activeLayer?.name
    val imageInspectorTarget = InspectorTargetDescriptor(
        objectKindLabel = "Image · ${activeTab.label}",
        title = activeLayerName ?: selectedDoc?.name ?: activeTab.label,
        subtitle = "${project?.layers?.size ?: 1} layer(s) · ${project?.aspectPreset?.label ?: "Original"}",
        icon = Icons.Outlined.PhotoFilter
    )

    AdaptiveStudioWorkspace(
        title = "Image Studio",
        subtitle = selectedDoc?.let { "${it.name} · ${project?.layers?.size ?: 1} layer(s)" } ?: "Layered local image workspace",
        onBack = onBack,
        inspectorTitle = activeTab.label,
        inspectorTarget = imageInspectorTarget,
        hasInspector = selectedDoc != null || activeTab == ImageStudioTab.BATCH,
        inspectorOpen = inspectorOpen,
        onToggleInspector = { inspectorOpen = it },
        inspectorCanUndo = undoStack.isNotEmpty(),
        inspectorCanRedo = redoStack.isNotEmpty(),
        onInspectorUndo = {
            val cur = project ?: return@AdaptiveStudioWorkspace
            val prev = undoStack.lastOrNull() ?: return@AdaptiveStudioWorkspace
            redoStack = redoStack + cur
            undoStack = undoStack.dropLast(1)
            project = prev
        },
        onInspectorRedo = {
            val cur = project ?: return@AdaptiveStudioWorkspace
            val next = redoStack.lastOrNull() ?: return@AdaptiveStudioWorkspace
            undoStack = undoStack + cur
            redoStack = redoStack.dropLast(1)
            project = next
        },
        topBarActions = {
            IconButton(
                enabled = undoStack.isNotEmpty(),
                onClick = {
                    val cur = project ?: return@IconButton
                    val prev = undoStack.last()
                    redoStack = redoStack + cur
                    undoStack = undoStack.dropLast(1)
                    project = prev
                }
            ) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
            IconButton(
                enabled = redoStack.isNotEmpty(),
                onClick = {
                    val cur = project ?: return@IconButton
                    val next = redoStack.last()
                    undoStack = undoStack + cur
                    redoStack = redoStack.dropLast(1)
                    project = next
                }
            ) { Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "Redo") }
            if (activeSessionId != null) {
                IconButton(onClick = { showHistoryDialog = true }) {
                    Icon(Icons.Outlined.History, contentDescription = "Version history")
                }
            }
        },
        inspectorContent = {
            val current = project
            when (activeTab) {
                ImageStudioTab.LAYERS -> {
                    if (current != null) {
                        ImageLayerPanel(
                            project = current,
                            compositor = container.imageLayerCompositor,
                            workspaceImages = workspaceImages,
                            maskPreviewLayerId = maskPreviewLayerId,
                            onToggleMaskPreview = { maskPreviewLayerId = it },
                            onUpdateProject = ::commitProject
                        )
                    }
                }

                ImageStudioTab.SELECT -> {
                    if (current != null) {
                        ImageSelectionAndMaskPanel(
                            project = current,
                            compositor = container.imageLayerCompositor,
                            selectedShapeKind = selectionShapeKind,
                            onSelectShapeKind = { selectionShapeKind = it },
                            onUpdateProject = ::commitProject
                        )
                    }
                }

                ImageStudioTab.ADJUST -> {
                    if (current != null) {
                        val target = current.activeLayer
                        if (target != null) {
                            ImageAdjustmentsPanel(
                                adjustments = target.adjustments,
                                layerLabel = target.name,
                                onUpdate = { adj ->
                                    commitProject(container.imageLayerCompositor.updateLayer(current, target.id) {
                                        it.copy(adjustments = adj)
                                    })
                                }
                            )
                        }
                    }
                }

                ImageStudioTab.TRANSFORM -> {
                    if (current != null) {
                        ImageTransformAndRetouchPanel(
                            project = current,
                            activeRetouchKind = activeRetouchKind,
                            retouchRadius = retouchRadius,
                            resizeWidthText = resizeWidthText,
                            onSelectRetouchKind = { activeRetouchKind = it },
                            onChangeRetouchRadius = { retouchRadius = it },
                            onResizeTextChange = { resizeWidthText = it },
                            onUpdateProject = ::commitProject
                        )
                    }
                }

                ImageStudioTab.BACKGROUND -> {
                    if (current != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = semantic.warningContainer,
                            border = BorderStroke(1.dp, semantic.warning.copy(alpha = 0.35f))
                        ) {
                            Text(
                                "Local Edge-Seeded Background Removal: Samples perimeter pixels and removes matching uniform backdrop within tolerance (no cloud AI).",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Enable Background Removal", style = MaterialTheme.typography.titleSmall)
                            Switch(
                                checked = current.removeBackground,
                                onCheckedChange = { commitProject(current.copy(removeBackground = it)) }
                            )
                        }
                        if (current.removeBackground) {
                            ImageLabeledSlider("Color Tolerance", current.bgTolerance.toFloat(), 10f..110f, "${current.bgTolerance}") {
                                commitProject(current.copy(bgTolerance = it.roundToInt()))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = current.bgReplacementColorArgb == null,
                                    onClick = { commitProject(current.copy(bgReplacementColorArgb = null)) },
                                    label = { Text("Transparent PNG") }
                                )
                                FilterChip(
                                    selected = current.bgReplacementColorArgb == AndroidColor.WHITE,
                                    onClick = { commitProject(current.copy(bgReplacementColorArgb = AndroidColor.WHITE)) },
                                    label = { Text("White") }
                                )
                                FilterChip(
                                    selected = current.bgReplacementColorArgb == AndroidColor.rgb(16, 42, 67),
                                    onClick = { commitProject(current.copy(bgReplacementColorArgb = AndroidColor.rgb(16, 42, 67))) },
                                    label = { Text("Navy") }
                                )
                            }
                        }
                    }
                }

                ImageStudioTab.MARKUP -> {
                    if (current != null) {
                        Text("Draw directly on the canvas or configure a corner watermark.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            listOf(
                                AndroidColor.rgb(224, 90, 43),
                                AndroidColor.rgb(14, 124, 123),
                                AndroidColor.rgb(250, 204, 21),
                                AndroidColor.WHITE,
                                AndroidColor.BLACK
                            ).forEach { colorInt ->
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(Color(colorInt))
                                        .border(if (drawColorArgb == colorInt) 3.dp else 1.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                        .clickable { drawColorArgb = colorInt }
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                enabled = current.strokes.isNotEmpty(),
                                onClick = { commitProject(current.copy(strokes = current.strokes.dropLast(1))) }
                            ) { Text("Undo Stroke") }
                        }
                        OutlinedTextField(
                            value = current.watermarkText,
                            onValueChange = { commitProject(current.copy(watermarkText = it)) },
                            label = { Text("Corner Watermark Text") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (current.watermarkText.isNotBlank()) {
                            ImageLabeledSlider("Watermark Opacity", current.watermarkOpacity, 0.15f..1f, "${(current.watermarkOpacity * 100).roundToInt()}%") {
                                commitProject(current.copy(watermarkOpacity = it))
                            }
                        }
                    }
                }

                ImageStudioTab.OPTIMIZE -> {
                    if (ToolProfileKeys.IMAGE_EXPORT in profiles.savedKeys) {
                        ReusableProfileStrip(
                            profileLabel = "${profiles.imageExport.format} Q${profiles.imageExport.quality}",
                            isSavedProfile = true,
                            onOpenInspector = {},
                            onReset = {
                                scope.launch {
                                    container.toolProfileStore.resetProfile(ToolProfileKeys.IMAGE_EXPORT)
                                    exportFormat = ImageExportFormat.JPEG
                                    exportQuality = 86f
                                    useTargetKb = false
                                }
                            }
                        )
                    }
                    Text("Quick Export Presets", style = MaterialTheme.typography.titleSmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            AssistChip(
                                onClick = {
                                    exportFormat = ImageExportFormat.WEBP
                                    exportQuality = 82f
                                    useTargetKb = false
                                    preserveTransparency = true
                                    current?.let { commitProject(it.copy(resizeMaxWidth = 1920)) }
                                    resizeWidthText = "1920"
                                },
                                label = { Text("Web WebP (82%)") },
                                modifier = Modifier.testTag("img_preset_web")
                            )
                        }
                        item {
                            AssistChip(
                                onClick = {
                                    exportFormat = ImageExportFormat.PNG
                                    useTargetKb = false
                                    preserveTransparency = true
                                    current?.let { commitProject(it.copy(resizeMaxWidth = 0)) }
                                    resizeWidthText = ""
                                },
                                label = { Text("Lossless Print PNG") },
                                modifier = Modifier.testTag("img_preset_print")
                            )
                        }
                        item {
                            AssistChip(
                                onClick = {
                                    exportFormat = ImageExportFormat.JPEG
                                    exportQuality = 75f
                                    useTargetKb = false
                                    preserveTransparency = false
                                    current?.let { commitProject(it.copy(resizeMaxWidth = 1600)) }
                                    resizeWidthText = "1600"
                                },
                                label = { Text("Share JPEG (1600px)") },
                                modifier = Modifier.testTag("img_preset_share")
                            )
                        }
                    }

                    Text("Output Format", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImageExportFormat.entries.forEach { fmt ->
                            FilterChip(selected = exportFormat == fmt, onClick = { exportFormat = fmt }, label = { Text(fmt.ext.uppercase()) })
                        }
                    }
                    if (exportFormat != ImageExportFormat.PNG) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Checkbox(checked = useTargetKb, onCheckedChange = { useTargetKb = it })
                            Text("Target maximum file size (KB)", style = MaterialTheme.typography.bodyMedium)
                        }
                        if (useTargetKb) {
                            OutlinedTextField(
                                value = targetKbText,
                                onValueChange = { targetKbText = it.filter(Char::isDigit) },
                                label = { Text("Target Maximum Size (KB)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            ImageLabeledSlider("Compression Quality", exportQuality, 20f..100f, "${exportQuality.roundToInt()}%") {
                                exportQuality = it
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = preserveTransparency, onCheckedChange = { preserveTransparency = it })
                        Text("Preserve transparency (PNG/WebP)", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = preserveExif, onCheckedChange = { preserveExif = it })
                        Text("Preserve basic EXIF camera metadata on JPEG", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rememberProfile, onCheckedChange = { rememberProfile = it })
                        Text("Save export defaults for reuse", style = MaterialTheme.typography.bodySmall)
                    }
                }

                ImageStudioTab.BATCH -> {
                    ImageBatchProcessingPanel(
                        workspaceImages = workspaceImages,
                        selectedIds = batchSelectedIds,
                        onToggleSelect = { id ->
                            batchSelectedIds = if (id in batchSelectedIds) batchSelectedIds - id else batchSelectedIds + id
                        },
                        format = batchFormat,
                        onFormatChange = { batchFormat = it },
                        quality = batchQuality,
                        onQualityChange = { batchQuality = it },
                        maxWidthText = batchMaxWidthText,
                        onMaxWidthChange = { batchMaxWidthText = it },
                        stripExif = batchStripExif,
                        onStripExifChange = { batchStripExif = it },
                        busy = batchBusy,
                        progressLabel = batchProgressLabel,
                        lastReport = batchReport,
                        onCancelBatch = { batchCancelled = true },
                        onRunBatch = {
                            val chosen = workspaceImages.filter { it.id in batchSelectedIds }
                            if (chosen.isEmpty() || batchBusy) return@ImageBatchProcessingPanel
                            batchBusy = true
                            batchCancelled = false
                            batchReport = null
                            scope.launch {
                                val outDir = File(container.workspaceRepo.exportsDir, "ImageBatch").apply { mkdirs() }
                                val activeAdj = project?.activeLayer?.adjustments ?: LayerAdjustmentSpec()
                                val rep = container.imageLayerCompositor.batchProcessImages(
                                    sourceFiles = chosen.map { File(it.filePath) },
                                    outputDir = outDir,
                                    settings = BatchImageSettings(
                                        adjustments = activeAdj,
                                        resizeMaxWidth = batchMaxWidthText.toIntOrNull() ?: 0,
                                        format = batchFormat,
                                        quality = batchQuality.roundToInt(),
                                        stripExif = batchStripExif,
                                        watermarkText = project?.watermarkText.orEmpty()
                                    ),
                                    onProgress = { i, total, name ->
                                        batchProgressLabel = "Processing ${i + 1}/$total: $name"
                                    },
                                    isCancelled = { batchCancelled }
                                )
                                rep.items.filter { it.succeeded && it.validated && it.outputFile != null }.forEach { item ->
                                    container.workspaceRepo.registerFileInWorkspace(item.outputFile!!, sourceTool = "IMAGE_BATCH")
                                }
                                batchReport = rep
                                batchBusy = false
                            }
                        }
                    )
                }

                ImageStudioTab.EXIF -> {
                    val rep = exifReport
                    if (rep == null) {
                        Text("Loading image metadata…", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text(
                            "${rep.width}×${rep.height} px · ${PdfValidationAndIo.formatBytes(rep.sizeBytes)}",
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (rep.entries.isEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Outlined.VerifiedUser, null, tint = semantic.success)
                                Text("No camera or GPS EXIF metadata tags detected.", style = MaterialTheme.typography.bodySmall)
                            }
                        } else {
                            rep.entries.forEach { (k, v) ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(k, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(v, style = MonoLabelStyle)
                                }
                            }
                        }
                        FilledTonalButton(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().testTag("strip_exif_btn"),
                            onClick = {
                                val doc = selectedDoc ?: return@FilledTonalButton
                                busy = true
                                scope.launch {
                                    runCatching {
                                        val src = File(doc.filePath)
                                        val ext = src.extension.lowercase().ifBlank { "jpg" }
                                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_clean", ext)
                                        container.imageEngine.stripExifMetadata(src, staged).getOrThrow()
                                        val validation = container.outputValidator.validateOutput(staged, src)
                                        StagedOutputResult(
                                            toolId = "IMAGE_EXIF",
                                            toolTitle = "EXIF Privacy Scrubber",
                                            summary = "Stripped camera & GPS EXIF metadata into a clean privacy-safe copy",
                                            stagedFiles = listOf(staged),
                                            primaryFile = staged,
                                            originalFile = src,
                                            sourceDocId = doc.id,
                                            suggestedBaseName = "${src.nameWithoutExtension}_clean",
                                            extension = ext,
                                            mimeType = StudioMediaCategory.mimeForExtension(ext),
                                            destinationKind = OutputDestinationKind.MEDIA,
                                            validation = validation
                                        )
                                    }.onSuccess { pendingReview = it }
                                        .onFailure { Toast.makeText(context, it.message ?: "Strip failed", Toast.LENGTH_LONG).show() }
                                    busy = false
                                }
                            }
                        ) {
                            Icon(Icons.Outlined.PrivacyTip, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Strip EXIF & Review Clean Copy")
                        }
                    }
                }
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 960.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CompactFileAttachmentBar(
                label = "Source Image",
                selectedDoc = selectedDoc,
                allowedCategories = setOf(StudioMediaCategory.IMAGE),
                workspaceDocs = workspaceDocs,
                workspaceRepo = container.workspaceRepo,
                onSelected = { doc -> selectedDoc = doc }
            )

            // Studio Mode Bar
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ImageStudioTab.entries) { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = {
                            activeTab = tab
                            inspectorOpen = true
                        },
                        label = { Text(tab.label) },
                        modifier = Modifier.testTag("img_tab_${tab.id.lowercase()}")
                    )
                }
            }

            if (selectedDoc == null) {
                StudioEmptyState(
                    icon = Icons.Outlined.PhotoFilter,
                    title = "Select an image to begin",
                    subtitle = "Edit with genuine layers, masks, selections, tonal levels, perspective correction, retouching, or batch-process multiple photos offline."
                )
            } else {
                val current = project
                val previewBmp = renderedPreview

                // Zoom / Fit / 100% Canvas Toolbar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${(canvasZoom * 100).roundToInt()}% · ${current?.layers?.size ?: 1} layer(s)${if (current?.selection != null) " · Selection" else ""}",
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(
                            onClick = { canvasZoom = 1f; canvasPan = Offset.Zero },
                            label = { Text("Fit") }
                        )
                        AssistChip(
                            onClick = { canvasZoom = 2f; canvasPan = Offset.Zero },
                            label = { Text("200%") }
                        )
                        AssistChip(
                            onClick = { canvasZoom = (canvasZoom + 0.25f).coerceAtMost(4f) },
                            label = { Text("+") }
                        )
                        AssistChip(
                            onClick = {
                                canvasZoom = (canvasZoom - 0.25f).coerceAtLeast(1f)
                                if (canvasZoom <= 1.01f) canvasPan = Offset.Zero
                            },
                            label = { Text("-") }
                        )
                    }
                }

                // Main Interactive Zoom/Pan/Selection/Retouch/Markup Canvas
                if (previewBmp != null && !previewBmp.isRecycled) {
                    val aspect = (previewBmp.width.toFloat() / previewBmp.height.coerceAtLeast(1)).coerceIn(0.6f, 2.0f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 240.dp, max = 440.dp)
                            .aspectRatio(aspect, matchHeightConstraintsFirst = true)
                            .align(Alignment.CenterHorizontally)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                            .then(
                                when (activeTab) {
                                    ImageStudioTab.MARKUP -> Modifier.pointerInput(drawColorArgb, current) {
                                        detectDragGestures(
                                            onDragStart = { p ->
                                                if (size.width > 0 && size.height > 0) {
                                                    activeDrawPts = listOf(NormalizedPoint((p.x / size.width).coerceIn(0f, 1f), (p.y / size.height).coerceIn(0f, 1f)))
                                                }
                                            },
                                            onDrag = { change, _ ->
                                                change.consume()
                                                if (size.width > 0 && size.height > 0) {
                                                    val p = change.position
                                                    activeDrawPts = activeDrawPts + NormalizedPoint((p.x / size.width).coerceIn(0f, 1f), (p.y / size.height).coerceIn(0f, 1f))
                                                }
                                            },
                                            onDragEnd = {
                                                if (activeDrawPts.size >= 2 && current != null) {
                                                    commitProject(current.copy(strokes = current.strokes + SerializableStroke(activeDrawPts, drawColorArgb)))
                                                }
                                                activeDrawPts = emptyList()
                                            }
                                        )
                                    }

                                    ImageStudioTab.SELECT -> Modifier.pointerInput(selectionShapeKind, current) {
                                        detectDragGestures(
                                            onDragStart = { p ->
                                                if (size.width > 0 && size.height > 0) {
                                                    val pt = NormalizedPoint((p.x / size.width).coerceIn(0f, 1f), (p.y / size.height).coerceIn(0f, 1f))
                                                    activeSelectionDragStart = pt
                                                    activeFreehandPts = listOf(pt)
                                                }
                                            },
                                            onDrag = { change, _ ->
                                                change.consume()
                                                if (size.width > 0 && size.height > 0) {
                                                    val pt = NormalizedPoint((change.position.x / size.width).coerceIn(0f, 1f), (change.position.y / size.height).coerceIn(0f, 1f))
                                                    if (selectionShapeKind == SelectionShapeKind.FREEHAND) {
                                                        activeFreehandPts = activeFreehandPts + pt
                                                    } else if (activeSelectionDragStart != null && current != null) {
                                                        val s = activeSelectionDragStart!!
                                                        val rect = NormalizedRect(s.x, s.y, pt.x, pt.y).normalized()
                                                        project = current.copy(selection = ImageSelection(shape = selectionShapeKind, rect = rect))
                                                    }
                                                }
                                            },
                                            onDragEnd = {
                                                if (current != null) {
                                                    if (selectionShapeKind == SelectionShapeKind.FREEHAND && activeFreehandPts.size >= 3) {
                                                        val minX = activeFreehandPts.minOf { it.x }
                                                        val maxX = activeFreehandPts.maxOf { it.x }
                                                        val minY = activeFreehandPts.minOf { it.y }
                                                        val maxY = activeFreehandPts.maxOf { it.y }
                                                        commitProject(
                                                            current.copy(
                                                                selection = ImageSelection(
                                                                    shape = SelectionShapeKind.FREEHAND,
                                                                    rect = NormalizedRect(minX, minY, maxX, maxY).normalized(),
                                                                    freehandPoints = activeFreehandPts
                                                                )
                                                            )
                                                        )
                                                    } else if (project?.selection != null) {
                                                        commitProject(project!!)
                                                    }
                                                }
                                                activeSelectionDragStart = null
                                                activeFreehandPts = emptyList()
                                            }
                                        )
                                    }

                                    ImageStudioTab.TRANSFORM -> Modifier.pointerInput(activeRetouchKind, retouchRadius, current) {
                                        detectTapGestures { pos ->
                                            if (size.width > 0 && size.height > 0 && current != null) {
                                                val spot = RetouchSpot(
                                                    kind = activeRetouchKind,
                                                    xRatio = (pos.x / size.width).coerceIn(0f, 1f),
                                                    yRatio = (pos.y / size.height).coerceIn(0f, 1f),
                                                    radiusRatio = retouchRadius
                                                )
                                                commitProject(current.copy(retouchSpots = current.retouchSpots + spot))
                                            }
                                        }
                                    }

                                    else -> Modifier.pointerInput(Unit) {
                                        detectTransformGestures { _, pan, zoom, _ ->
                                            val newZoom = (canvasZoom * zoom).coerceIn(1f, 4f)
                                            canvasZoom = newZoom
                                            canvasPan = if (newZoom <= 1.02f) Offset.Zero else Offset(
                                                (canvasPan.x + pan.x).coerceIn(-400f, 400f),
                                                (canvasPan.y + pan.y).coerceIn(-400f, 400f)
                                            )
                                        }
                                    }
                                }
                            )
                    ) {
                        Image(
                            bitmap = previewBmp.asImageBitmap(),
                            contentDescription = "Live layered image preview",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer(
                                    scaleX = canvasZoom,
                                    scaleY = canvasZoom,
                                    translationX = canvasPan.x,
                                    translationY = canvasPan.y
                                )
                        )

                        // Selection marching outline overlay
                        val activeSel = current?.selection
                        if (activeSel != null || activeFreehandPts.size >= 2) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                                val stroke = Stroke(width = 3f, pathEffect = dash)
                                if (activeFreehandPts.size >= 2) {
                                    val path = Path().apply {
                                        moveTo(activeFreehandPts.first().x * size.width, activeFreehandPts.first().y * size.height)
                                        activeFreehandPts.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) }
                                    }
                                    drawPath(path, Color.Cyan, style = stroke)
                                } else if (activeSel != null) {
                                    val nr = activeSel.rect.normalized()
                                    val tl = Offset(nr.left * size.width, nr.top * size.height)
                                    val sz = Size(nr.width * size.width, nr.height * size.height)
                                    when (activeSel.shape) {
                                        SelectionShapeKind.RECTANGLE -> drawRect(Color.White, tl, sz, style = stroke)
                                        SelectionShapeKind.ELLIPSE -> drawOval(Color.White, tl, sz, style = stroke)
                                        SelectionShapeKind.FREEHAND -> {
                                            if (activeSel.freehandPoints.size >= 3) {
                                                val p = Path().apply {
                                                    moveTo(activeSel.freehandPoints.first().x * size.width, activeSel.freehandPoints.first().y * size.height)
                                                    activeSel.freehandPoints.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) }
                                                    close()
                                                }
                                                drawPath(p, Color.White, style = stroke)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (activeDrawPts.size >= 2) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                for (i in 1 until activeDrawPts.size) {
                                    val a = activeDrawPts[i - 1]
                                    val b = activeDrawPts[i]
                                    drawLine(
                                        color = Color(drawColorArgb),
                                        start = Offset(a.x * size.width, a.y * size.height),
                                        end = Offset(b.x * size.width, b.y * size.height),
                                        strokeWidth = 6f,
                                        cap = StrokeCap.Round
                                    )
                                }
                            }
                        }
                    }
                }

                // Primary Actions Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { inspectorOpen = true },
                        modifier = Modifier.weight(0.45f)
                    ) {
                        Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Edit ${activeTab.label}")
                    }
                    Button(
                        enabled = !busy,
                        modifier = Modifier.weight(0.55f).testTag("export_image_btn"),
                        onClick = { stageLayeredExport() }
                    ) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Review & Export")
                        }
                    }
                }

                if (busy) StudioProcessingBanner("Compositing full-resolution layered output…")

                lastSavedFile?.let { file ->
                    ToolResultActionCard(
                        title = "Saved Image Copy",
                        summary = lastSavedSummary,
                        outputFile = file,
                        workspaceRepo = container.workspaceRepo
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showHistoryDialog && activeSessionId != null) {
        val sid = activeSessionId!!
        var sessionSnapshots by remember(sid) { mutableStateOf<List<EditingVersionSnapshot>>(emptyList()) }
        LaunchedEffect(sid, showHistoryDialog) {
            sessionSnapshots = container.editingSessionStore.getSessionById(sid)?.versionSnapshots.orEmpty()
        }
        UniversalVersionHistoryDialog(
            snapshots = sessionSnapshots,
            onDismiss = { showHistoryDialog = false },
            onCreateNamedSnapshot = { label ->
                val cur = project ?: return@UniversalVersionHistoryDialog
                scope.launch {
                    val updated = container.editingSessionStore.addVersionSnapshot(
                        sessionId = sid,
                        label = label,
                        summary = "${cur.layers.size} layer(s)",
                        payloadJson = json.encodeToString(cur)
                    )
                    if (updated != null) {
                        sessionSnapshots = updated.versionSnapshots
                    }
                }
            },
            onRestoreSnapshot = { snap ->
                runCatching { json.decodeFromString<ImageProjectModel>(snap.payloadJson) }.onSuccess { restored ->
                    commitProject(restored)
                    showHistoryDialog = false
                    Toast.makeText(context, "Restored image version snapshot.", Toast.LENGTH_SHORT).show()
                }
            }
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
            onOpenPdfReader = { file ->
                lastSavedFile = file
                lastSavedSummary = staged.summary
                pendingReview = null
            }
        )
    }
}
