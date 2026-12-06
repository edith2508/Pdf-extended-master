package com.example.ui.screens

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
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

@Composable
fun PresentationStudioScreen(
    initialDocId: Long,
    initialMode: String,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenReader: (File) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val semantic = LocalStudioSemanticColors.current
    val windowClass = LocalStudioWindowClass.current
    val sessionJson = remember { Json { ignoreUnknownKeys = true; encodeDefaults = true } }

    var selectedDoc by remember(initialDocId, workspaceDocs) {
        mutableStateOf(if (initialDocId > 0L) workspaceDocs.firstOrNull { it.id == initialDocId } else null)
    }
    LaunchedEffect(initialDocId) {
        if (initialDocId > 0L && selectedDoc == null) {
            selectedDoc = container.workspaceRepo.getDocumentById(initialDocId)
        } else if (initialDocId <= 0L && selectedDoc == null) {
            container.sessionManager.state.value.activeDocument
                ?.takeIf { StudioMediaCategory.fromId(it.mediaCategory) == StudioMediaCategory.PRESENTATION && File(it.filePath).exists() }
                ?.let { selectedDoc = it }
        }
    }

    var deck by remember { mutableStateOf(PresentationDeck()) }
    val history = remember { UndoRedoHistory(deck) }
    var undoDepth by remember { mutableIntStateOf(0) }
    var redoDepth by remember { mutableIntStateOf(0) }
    var selectedElementIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var snapToGrid by remember { mutableStateOf(true) }
    var activeGuideX by remember { mutableStateOf<Float?>(null) }
    var activeGuideY by remember { mutableStateOf<Float?>(null) }
    var inspectorOpen by remember(windowClass) { mutableStateOf(windowClass != StudioWindowWidthClass.COMPACT) }
    var showPresentMode by remember { mutableStateOf(false) }
    var presentSlideIdx by remember { mutableIntStateOf(0) }
    var showTemplatesDialog by remember { mutableStateOf(false) }
    var showVersionHistoryDialog by remember { mutableStateOf(false) }
    var showSlideImageSourceDialog by remember { mutableStateOf(false) }
    var snapshotCompareReport by remember { mutableStateOf<UniversalComparisonReport?>(null) }

    var sessionId by remember { mutableStateOf<String?>(null) }
    var hasUnsavedChanges by remember { mutableStateOf(false) }
    var snapshots by remember { mutableStateOf<List<EditingVersionSnapshot>>(emptyList()) }
    var recoverySession by remember { mutableStateOf<EditingSessionRecord?>(null) }
    var recoveryCandidates by remember { mutableStateOf<List<com.example.engine.RecoverableSessionCandidate>>(emptyList()) }
    var showRecoveryChooserDialog by remember { mutableStateOf(false) }

    var busy by remember { mutableStateOf(false) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }
    var lastSavedFile by remember { mutableStateOf<File?>(null) }
    var lastSavedSummary by remember { mutableStateOf("") }

    val activeSlide = deck.activeSlide
    val primaryElementId = selectedElementIds.firstOrNull()
    val primaryElement = activeSlide.elements.firstOrNull { it.id == primaryElementId }

    fun expandGroupSelection(slide: SlideModel, elemId: String): Set<String> {
        val target = slide.elements.firstOrNull { it.id == elemId } ?: return setOf(elemId)
        val gid = target.groupId ?: return setOf(elemId)
        return slide.elements.filter { it.groupId == gid }.map { it.id }.toSet()
    }

    fun commitDeck(next: PresentationDeck) {
        history.commit(next)
        deck = next
        undoDepth = history.undoDepth
        redoDepth = history.redoDepth
        hasUnsavedChanges = true
        scope.launch {
            val payload = sessionJson.encodeToString(next)
            val saved = container.editingSessionStore.saveWorkingDraft(
                sessionId = sessionId,
                studioKind = EditingStudioKind.PRESENTATION,
                fileCategory = ExpandedFileCategory.PRESENTATION,
                title = next.title,
                formatExtension = next.formatExtension,
                sourceDocumentId = selectedDoc?.id,
                sourceFilePath = selectedDoc?.filePath,
                workingPayloadJson = payload,
                hasUnsavedChanges = true
            )
            sessionId = saved.sessionId
            snapshots = container.editingSessionStore.maybeAddAutoCheckpoint(
                sessionId = saved.sessionId,
                summary = "Auto · Slide ${next.activeSlideIndex + 1}",
                payloadJson = payload
            )?.versionSnapshots ?: saved.versionSnapshots
        }
    }

    fun updateActiveSlide(transform: (SlideModel) -> SlideModel) {
        val idx = deck.activeSlideIndex.coerceIn(0, deck.slides.lastIndex)
        val nextSlides = deck.slides.toMutableList()
        nextSlides[idx] = transform(nextSlides[idx])
        commitDeck(deck.copy(slides = nextSlides))
    }

    fun updateSelectedElement(transform: (SlideElement) -> SlideElement) {
        val id = primaryElementId ?: return
        updateActiveSlide { slide ->
            slide.copy(elements = slide.elements.map { if (it.id == id) transform(it) else it })
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val temp = container.workspaceRepo.copyUriToTemp(uri, "png")
                    val dir = File(context.filesDir, "slide_media").apply { mkdirs() }
                    val stored = File(dir, "slide_img_${System.currentTimeMillis()}.${temp.extension.ifBlank { "png" }}")
                    temp.copyTo(stored, overwrite = true)
                    temp.delete()
                    val newElem = SlideElement.Image(localFilePath = stored.absolutePath)
                    updateActiveSlide { it.copy(elements = it.elements + newElem) }
                    selectedElementIds = setOf(newElem.id)
                }.onFailure {
                    Toast.makeText(context, it.message ?: "Failed to add image", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val replaceImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null && primaryElement is SlideElement.Image) {
            scope.launch {
                runCatching {
                    val temp = container.workspaceRepo.copyUriToTemp(uri, "png")
                    val dir = File(context.filesDir, "slide_media").apply { mkdirs() }
                    val stored = File(dir, "slide_img_${System.currentTimeMillis()}.${temp.extension.ifBlank { "png" }}")
                    temp.copyTo(stored, overwrite = true)
                    temp.delete()
                    updateSelectedElement { (it as SlideElement.Image).copy(localFilePath = stored.absolutePath) }
                }.onFailure {
                    Toast.makeText(context, it.message ?: "Failed to replace image", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (initialDocId <= 0L) {
            val candidates = container.editingSessionStore.listRecoverableCandidates(EditingStudioKind.PRESENTATION)
            recoveryCandidates = candidates
            val rec = container.editingSessionStore.findRecoverableSession(EditingStudioKind.PRESENTATION)
            if (rec != null && rec.hasUnsavedChanges) recoverySession = rec
            if (candidates.size > 1 && candidates.any { it.hasUnsavedChanges }) {
                showRecoveryChooserDialog = true
            }
        }
    }

    LaunchedEffect(selectedDoc?.filePath) {
        val doc = selectedDoc ?: return@LaunchedEffect
        container.sessionManager.setActiveDocument(doc)
        val f = File(doc.filePath)
        if (!f.exists()) return@LaunchedEffect
        busy = true
        container.presentationEngine.loadPresentation(f)
            .onSuccess { loaded ->
                deck = loaded
                history.reset(loaded)
                undoDepth = 0
                redoDepth = 0
                selectedElementIds = loaded.activeSlide.elements.firstOrNull()?.id?.let { setOf(it) } ?: emptySet()
                hasUnsavedChanges = false
                val saved = container.editingSessionStore.saveWorkingDraft(
                    sessionId = null,
                    studioKind = EditingStudioKind.PRESENTATION,
                    fileCategory = ExpandedFileCategory.PRESENTATION,
                    title = loaded.title,
                    formatExtension = loaded.formatExtension,
                    sourceDocumentId = doc.id,
                    sourceFilePath = doc.filePath,
                    workingPayloadJson = sessionJson.encodeToString(loaded),
                    hasUnsavedChanges = false
                )
                sessionId = saved.sessionId
                snapshots = saved.versionSnapshots
            }
            .onFailure { Toast.makeText(context, it.message ?: "Unable to open presentation", Toast.LENGTH_LONG).show() }
        busy = false
    }

    // Render active slide bitmap cleanly on background thread
    var activeSlideBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(activeSlide, deck.aspectRatio, deck.showSlideNumbers, deck.masterFooterText, deck.activeSlideIndex, deck.slides.size) {
        activeSlideBitmap = withContext(Dispatchers.IO) {
            container.presentationEngine.renderSlideBitmap(
                slide = activeSlide,
                aspectRatio = deck.aspectRatio,
                widthPx = 1120,
                slideNumber = if (deck.showSlideNumbers) deck.activeSlideIndex + 1 else null,
                totalSlides = if (deck.showSlideNumbers) deck.slides.size else null,
                masterFooterText = deck.masterFooterText
            )
        }
    }

    fun stageExport(format: String) {
        busy = true
        scope.launch {
            runCatching {
                val base = deck.title.ifBlank { "Untitled_Presentation" }
                when (format) {
                    "pptx" -> {
                        val staged = container.sessionManager.createStagedFile(base, "pptx")
                        container.presentationEngine.exportToPptx(deck, staged).getOrThrow()
                        val validation = container.outputValidator.validateOutput(staged, selectedDoc?.let { File(it.filePath) })
                        StagedOutputResult(
                            toolId = "SLIDE_TO_PPTX",
                            toolTitle = "Export PowerPoint (.pptx)",
                            summary = "Exported editable PPTX (${deck.contentSummary()})",
                            stagedFiles = listOf(staged),
                            primaryFile = staged,
                            originalFile = selectedDoc?.let { File(it.filePath) },
                            sourceDocId = selectedDoc?.id,
                            suggestedBaseName = base,
                            extension = "pptx",
                            mimeType = StudioMediaCategory.mimeForExtension("pptx"),
                            destinationKind = OutputDestinationKind.DOCUMENTS,
                            validation = validation
                        )
                    }
                    "pdf" -> {
                        val staged = container.sessionManager.createStagedFile(base, "pdf")
                        container.presentationEngine.exportToPdf(deck, staged).getOrThrow()
                        val validation = container.outputValidator.validateOutput(staged, selectedDoc?.let { File(it.filePath) })
                        StagedOutputResult(
                            toolId = "SLIDE_TO_PDF",
                            toolTitle = "Export Slide Deck PDF",
                            summary = "Exported ${deck.slides.size}-page presentation PDF",
                            stagedFiles = listOf(staged),
                            primaryFile = staged,
                            originalFile = selectedDoc?.let { File(it.filePath) },
                            sourceDocId = selectedDoc?.id,
                            suggestedBaseName = base,
                            extension = "pdf",
                            mimeType = "application/pdf",
                            destinationKind = OutputDestinationKind.DOCUMENTS,
                            validation = validation
                        )
                    }
                    else -> {
                        val tempDir = File(container.workspaceRepo.tempDir, "slides_${System.currentTimeMillis()}").apply { mkdirs() }
                        val pngs = container.presentationEngine.exportSlidesToPngs(deck, tempDir, base).getOrThrow()
                        val validation = container.outputValidator.validateMultiFileOutputs(pngs)
                        StagedOutputResult(
                            toolId = "SLIDE_TO_PNG",
                            toolTitle = "Export Slide Images (PNG)",
                            summary = "Rendered ${pngs.size} high-resolution PNG slide images",
                            stagedFiles = pngs,
                            primaryFile = pngs.first(),
                            originalFile = selectedDoc?.let { File(it.filePath) },
                            sourceDocId = selectedDoc?.id,
                            suggestedBaseName = base,
                            extension = "png",
                            mimeType = "image/png",
                            destinationKind = OutputDestinationKind.MEDIA,
                            validation = validation
                        )
                    }
                }
            }.onSuccess { pendingReview = it }
                .onFailure { Toast.makeText(context, it.message ?: "Export failed", Toast.LENGTH_LONG).show() }
            busy = false
        }
    }

    val inspectorHeader = when {
        selectedElementIds.size > 1 -> "Inspector · ${selectedElementIds.size} Objects"
        primaryElement is SlideElement.TextBox -> "Inspector · Text Box"
        primaryElement is SlideElement.Shape -> "Inspector · Shape"
        primaryElement is SlideElement.Image -> "Inspector · Image"
        else -> "Inspector · Slide ${deck.activeSlideIndex + 1}"
    }

    val presentationTarget = InspectorTargetDescriptor(
        objectKindLabel = when {
            selectedElementIds.size > 1 -> "Multi-Selection"
            primaryElement is SlideElement.TextBox -> "Text Box"
            primaryElement is SlideElement.Shape -> "Shape"
            primaryElement is SlideElement.Image -> "Image"
            else -> "Slide Canvas"
        },
        title = inspectorHeader.removePrefix("Inspector · "),
        subtitle = "Slide ${deck.activeSlideIndex + 1} of ${deck.slides.size} · ${deck.aspectRatio.label}",
        icon = when {
            primaryElement is SlideElement.TextBox -> Icons.Outlined.Title
            primaryElement is SlideElement.Shape -> Icons.Outlined.Interests
            primaryElement is SlideElement.Image -> Icons.Outlined.Image
            else -> Icons.Outlined.Slideshow
        }
    )

    AdaptiveStudioWorkspace(
        title = "Presentation Studio",
        subtitle = "${deck.title} · Slide ${deck.activeSlideIndex + 1}/${deck.slides.size} · ${deck.aspectRatio.label}",
        onBack = onBack,
        inspectorTitle = inspectorHeader,
        inspectorTarget = presentationTarget,
        hasInspector = true,
        inspectorOpen = inspectorOpen,
        onToggleInspector = { inspectorOpen = it },
        inspectorCanUndo = undoDepth > 0,
        inspectorCanRedo = redoDepth > 0,
        onInspectorUndo = {
            history.undo()?.let { prev ->
                deck = prev
                undoDepth = history.undoDepth
                redoDepth = history.redoDepth
            }
        },
        onInspectorRedo = {
            history.redo()?.let { next ->
                deck = next
                undoDepth = history.undoDepth
                redoDepth = history.redoDepth
            }
        },
        topBarActions = {
            IconButton(
                onClick = { showTemplatesDialog = true },
                modifier = Modifier.testTag("slide_templates_btn")
            ) { Icon(Icons.Outlined.DashboardCustomize, "Templates") }
            IconButton(
                onClick = { showVersionHistoryDialog = true },
                modifier = Modifier.testTag("slide_history_btn")
            ) { Icon(Icons.Outlined.History, "Version history") }
            IconButton(
                onClick = {
                    presentSlideIdx = deck.activeSlideIndex
                    showPresentMode = true
                }
            ) { Icon(Icons.Outlined.PlayArrow, "Preview presentation") }
            IconButton(
                enabled = undoDepth > 0,
                onClick = {
                    history.undo()?.let { prev ->
                        deck = prev
                        undoDepth = history.undoDepth
                        redoDepth = history.redoDepth
                    }
                }
            ) { Icon(Icons.AutoMirrored.Outlined.Undo, "Undo") }
            IconButton(
                enabled = redoDepth > 0,
                onClick = {
                    history.redo()?.let { next ->
                        deck = next
                        undoDepth = history.undoDepth
                        redoDepth = history.redoDepth
                    }
                }
            ) { Icon(Icons.AutoMirrored.Outlined.Redo, "Redo") }
        },
        inspectorContent = {
            PresentationObjectInspectorContent(
                deck = deck,
                selectedElementIds = selectedElementIds,
                snapToGrid = snapToGrid,
                busy = busy,
                onToggleSnapToGrid = { snapToGrid = it },
                onCommitDeck = { commitDeck(it) },
                onUpdateActiveSlide = { updateActiveSlide(it) },
                onUpdateSelectedElement = { updateSelectedElement(it) },
                onDeleteSelected = {
                    val toRemove = selectedElementIds
                    updateActiveSlide { s -> s.copy(elements = s.elements.filterNot { it.id in toRemove }) }
                    selectedElementIds = emptySet()
                },
                onDuplicateSelected = {
                    val pid = primaryElementId ?: return@PresentationObjectInspectorContent
                    val (updatedSlide, copy) = container.presentationEngine.duplicateElement(activeSlide, pid)
                    updateActiveSlide { updatedSlide }
                    if (copy != null) selectedElementIds = setOf(copy.id)
                },
                onAlignSelected = { mode ->
                    updateActiveSlide { s -> container.presentationEngine.alignElements(s, selectedElementIds, mode) }
                },
                onDistributeSelected = { horizontal ->
                    updateActiveSlide { s -> container.presentationEngine.distributeElements(s, selectedElementIds, horizontal) }
                },
                onBringToFront = {
                    primaryElementId?.let { id -> updateActiveSlide { container.presentationEngine.bringToFront(it, id) } }
                },
                onBringForward = {
                    primaryElementId?.let { id -> updateActiveSlide { container.presentationEngine.bringForward(it, id) } }
                },
                onSendBackward = {
                    primaryElementId?.let { id -> updateActiveSlide { container.presentationEngine.sendBackward(it, id) } }
                },
                onSendToBack = {
                    primaryElementId?.let { id -> updateActiveSlide { container.presentationEngine.sendToBack(it, id) } }
                },
                onGroupSelected = {
                    updateActiveSlide { container.presentationEngine.groupElements(it, selectedElementIds) }
                    Toast.makeText(context, "Grouped ${selectedElementIds.size} elements.", Toast.LENGTH_SHORT).show()
                },
                onUngroupSelected = {
                    updateActiveSlide { container.presentationEngine.ungroupElements(it, selectedElementIds) }
                    Toast.makeText(context, "Ungrouped selection.", Toast.LENGTH_SHORT).show()
                },
                onReplaceImage = {
                    replaceImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onApplyTheme = { preset ->
                    commitDeck(container.presentationEngine.applyThemeToDeck(deck, preset))
                    Toast.makeText(context, "Applied '${preset.name}' theme to deck.", Toast.LENGTH_SHORT).show()
                },
                onApplySlideLayout = { layout ->
                    updateActiveSlide { container.presentationEngine.applySlideLayout(it, layout) }
                    selectedElementIds = emptySet()
                    Toast.makeText(context, "Applied '${layout.label}' layout.", Toast.LENGTH_SHORT).show()
                },
                onOpenTemplates = { showTemplatesDialog = true },
                onOpenHistory = { showVersionHistoryDialog = true },
                onStageExport = { stageExport(it) }
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 940.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            recoverySession?.let { rec ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = semantic.infoContainer,
                    border = BorderStroke(1.dp, semantic.info.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Recover Unsaved Presentation", style = MaterialTheme.typography.titleSmall)
                            Text(rec.title, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (recoveryCandidates.size > 1) {
                                TextButton(onClick = { showRecoveryChooserDialog = true }) {
                                    Text("All (${recoveryCandidates.size})")
                                }
                            }
                            TextButton(onClick = { recoverySession = null }) { Text("Dismiss") }
                            Button(onClick = {
                                runCatching { sessionJson.decodeFromString<PresentationDeck>(rec.workingPayloadJson) }
                                    .onSuccess { restored ->
                                        deck = restored
                                        history.reset(restored)
                                        sessionId = rec.sessionId
                                        snapshots = rec.versionSnapshots
                                        hasUnsavedChanges = true
                                        recoverySession = null
                                    }
                            }) { Text("Restore") }
                        }
                    }
                }
            }

            CompactFileAttachmentBar(
                label = "Source Presentation (.pptx — or build a new slide deck)",
                selectedDoc = selectedDoc,
                allowedCategories = setOf(StudioMediaCategory.PRESENTATION),
                workspaceDocs = workspaceDocs,
                workspaceRepo = container.workspaceRepo,
                onSelected = { selectedDoc = it },
                allowClear = selectedDoc != null,
                onClear = {
                    selectedDoc = null
                    deck = PresentationDeck()
                    history.reset(deck)
                    selectedElementIds = emptySet()
                }
            )

            if (deck.unsupportedElements.isNotEmpty() || deck.preservedPackageEntryCount > 0) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (deck.unsupportedElements.isNotEmpty()) semantic.warningContainer else semantic.infoContainer
                ) {
                    Text(
                        text = buildString {
                            if (deck.preservedPackageEntryCount > 0) {
                                append("PPTX package preservation active (${deck.preservedPackageEntryCount} theme/layout entries kept). ")
                            }
                            if (deck.unsupportedElements.isNotEmpty()) {
                                append("Preserved non-editable PPTX features: ${deck.unsupportedElements.joinToString(", ")}")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Element Insert & Multi-Select Toolbar
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    AssistChip(
                        onClick = {
                            val darkSlide = activeSlide.backgroundColorArgb == 0xFF0F172AL || activeSlide.backgroundColorArgb == 0xFF111827L || activeSlide.backgroundColorArgb == 0xFF1F2937L
                            val tb = SlideElement.TextBox(
                                x = 0.14f, y = 0.35f, width = 0.64f, height = 0.18f,
                                text = "New Text Block",
                                textColorArgb = if (darkSlide) 0xFFFFFFFFL else 0xFF0F172AL
                            )
                            updateActiveSlide { it.copy(elements = it.elements + tb) }
                            selectedElementIds = setOf(tb.id)
                        },
                        label = { Text("+ Text") },
                        leadingIcon = { Icon(Icons.Outlined.TextFields, null, Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("slide_add_text_btn")
                    )
                }
                item {
                    AssistChip(
                        onClick = {
                            val sh = SlideElement.Shape(
                                x = 0.30f, y = 0.38f, width = 0.30f, height = 0.20f,
                                kind = SlideShapeKind.ROUNDED_RECT,
                                labelText = "Highlight"
                            )
                            updateActiveSlide { it.copy(elements = it.elements + sh) }
                            selectedElementIds = setOf(sh.id)
                        },
                        label = { Text("+ Shape") },
                        leadingIcon = { Icon(Icons.Outlined.Category, null, Modifier.size(16.dp)) }
                    )
                }
                item {
                    AssistChip(
                        onClick = { showSlideImageSourceDialog = true },
                        label = { Text("+ Image") },
                        leadingIcon = { Icon(Icons.Outlined.Image, null, Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("slide_add_image_btn")
                    )
                }
                item {
                    FilterChip(
                        selected = multiSelectMode,
                        onClick = {
                            multiSelectMode = !multiSelectMode
                            if (!multiSelectMode && selectedElementIds.size > 1) {
                                selectedElementIds = setOf(selectedElementIds.first())
                            }
                        },
                        label = { Text(if (multiSelectMode) "Multi (${selectedElementIds.size})" else "Multi-Select") },
                        leadingIcon = { Icon(Icons.Outlined.SelectAll, null, Modifier.size(16.dp)) }
                    )
                }
                item {
                    FilterChip(
                        selected = snapToGrid,
                        onClick = { snapToGrid = !snapToGrid },
                        label = { Text("Guides") },
                        leadingIcon = { Icon(Icons.Outlined.GridOn, null, Modifier.size(16.dp)) }
                    )
                }
                item {
                    AssistChip(
                        onClick = { inspectorOpen = true },
                        label = { Text("Inspector") },
                        leadingIcon = { Icon(Icons.Outlined.Tune, null, Modifier.size(16.dp)) }
                    )
                }
            }

            if (busy) StudioProcessingBanner("Rendering or exporting presentation…")

            // Interactive Proportional Slide Canvas with Live Alignment Guides
            var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(deck.aspectRatio.ratio)
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .onSizeChanged { canvasSize = it }
            ) {
                val bmp = activeSlideBitmap
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Slide ${deck.activeSlideIndex + 1} canvas",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Live Alignment Guides when dragging near slide center
                if (activeGuideX != null || activeGuideY != null) {
                    androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                        activeGuideX?.let { gx ->
                            drawLine(
                                color = Color(0xFFF97316),
                                start = androidx.compose.ui.geometry.Offset(size.width * gx, 0f),
                                end = androidx.compose.ui.geometry.Offset(size.width * gx, size.height),
                                strokeWidth = 2.5f
                            )
                        }
                        activeGuideY?.let { gy ->
                            drawLine(
                                color = Color(0xFFF97316),
                                start = androidx.compose.ui.geometry.Offset(0f, size.height * gy),
                                end = androidx.compose.ui.geometry.Offset(size.width, size.height * gy),
                                strokeWidth = 2.5f
                            )
                        }
                    }
                }

                // Interactive selection + drag overlay boxes for each element
                if (canvasSize.width > 10 && canvasSize.height > 10) {
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    activeSlide.elements.forEach { elem ->
                        val isSelected = elem.id in selectedElementIds
                        val isGrouped = elem.groupId != null
                        val xDp = with(density) { (elem.x * canvasSize.width).toDp() }
                        val yDp = with(density) { (elem.y * canvasSize.height).toDp() }
                        val wDp = with(density) { (elem.width * canvasSize.width).toDp() }
                        val hDp = with(density) { (elem.height * canvasSize.height).toDp() }

                        Box(
                            modifier = Modifier
                                .offset(x = xDp, y = yDp)
                                .size(width = wDp, height = hDp)
                                .border(
                                    width = if (isSelected) 2.dp else 0.dp,
                                    color = when {
                                        isSelected && isGrouped -> Color(0xFFF97316)
                                        isSelected -> MaterialTheme.colorScheme.primary
                                        else -> Color.Transparent
                                    },
                                    shape = RoundedCornerShape(4.dp)
                                )
                                .clickable {
                                    val expanded = expandGroupSelection(activeSlide, elem.id)
                                    selectedElementIds = if (multiSelectMode) {
                                        if (elem.id in selectedElementIds) selectedElementIds - expanded else selectedElementIds + expanded
                                    } else {
                                        expanded
                                    }
                                }
                                .pointerInput(elem.id, canvasSize, snapToGrid) {
                                    detectDragGestures(
                                        onDragStart = {
                                            if (elem.id !in selectedElementIds) {
                                                selectedElementIds = expandGroupSelection(activeSlide, elem.id)
                                            }
                                        },
                                        onDragEnd = {
                                            activeGuideX = null
                                            activeGuideY = null
                                        },
                                        onDragCancel = {
                                            activeGuideX = null
                                            activeGuideY = null
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            val dx = dragAmount.x / canvasSize.width.coerceAtLeast(1)
                                            val dy = dragAmount.y / canvasSize.height.coerceAtLeast(1)
                                            val movingIds = if (elem.id in selectedElementIds) selectedElementIds else expandGroupSelection(activeSlide, elem.id)
                                            updateActiveSlide { slide ->
                                                slide.copy(
                                                    elements = slide.elements.map { cur ->
                                                        if (cur.id !in movingIds) cur
                                                        else {
                                                            var nx = (cur.x + dx).coerceIn(0f, (1f - cur.width).coerceAtLeast(0f))
                                                            var ny = (cur.y + dy).coerceIn(0f, (1f - cur.height).coerceAtLeast(0f))
                                                            if (snapToGrid && cur.id == elem.id) {
                                                                val cx = nx + cur.width / 2f
                                                                val cy = ny + cur.height / 2f
                                                                if (kotlin.math.abs(cx - 0.5f) < 0.02f) {
                                                                    nx = (0.5f - cur.width / 2f).coerceIn(0f, 1f - cur.width)
                                                                    activeGuideX = 0.5f
                                                                } else {
                                                                    activeGuideX = null
                                                                }
                                                                if (kotlin.math.abs(cy - 0.5f) < 0.02f) {
                                                                    ny = (0.5f - cur.height / 2f).coerceIn(0f, 1f - cur.height)
                                                                    activeGuideY = 0.5f
                                                                } else {
                                                                    activeGuideY = null
                                                                }
                                                            }
                                                            cur.withPosition(nx, ny)
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    )
                                }
                        )
                    }
                }
            }

            // Slide Thumbnail Navigator + Slide Management
            StudioTonalPanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        buildString {
                            append("Slides (${deck.slides.size})")
                            if (activeSlide.sectionTitle.isNotBlank()) append(" · ${activeSlide.sectionTitle}")
                            if (activeSlide.transition != SlideTransitionKind.NONE) append(" · ${activeSlide.transition.label}")
                        },
                        style = MaterialTheme.typography.titleSmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(
                            enabled = deck.activeSlideIndex > 0,
                            onClick = {
                                val i = deck.activeSlideIndex
                                val list = deck.slides.toMutableList()
                                val item = list.removeAt(i)
                                list.add(i - 1, item)
                                commitDeck(deck.copy(slides = list, activeSlideIndex = i - 1))
                            },
                            modifier = Modifier.size(34.dp)
                        ) { Icon(Icons.Outlined.ChevronLeft, "Move slide left", Modifier.size(18.dp)) }
                        IconButton(
                            enabled = deck.activeSlideIndex < deck.slides.lastIndex,
                            onClick = {
                                val i = deck.activeSlideIndex
                                val list = deck.slides.toMutableList()
                                val item = list.removeAt(i)
                                list.add(i + 1, item)
                                commitDeck(deck.copy(slides = list, activeSlideIndex = i + 1))
                            },
                            modifier = Modifier.size(34.dp)
                        ) { Icon(Icons.Outlined.ChevronRight, "Move slide right", Modifier.size(18.dp)) }
                        IconButton(
                            onClick = {
                                val copy = activeSlide.copy(id = "sl_${java.util.UUID.randomUUID().toString().take(8)}")
                                val at = deck.activeSlideIndex + 1
                                val list = deck.slides.toMutableList().apply { add(at, copy) }
                                commitDeck(deck.copy(slides = list, activeSlideIndex = at))
                            },
                            modifier = Modifier.size(34.dp)
                        ) { Icon(Icons.Outlined.ContentCopy, "Duplicate slide", Modifier.size(18.dp)) }
                        IconButton(
                            enabled = deck.slides.size > 1,
                            onClick = {
                                val i = deck.activeSlideIndex
                                val list = deck.slides.toMutableList().apply { removeAt(i) }
                                commitDeck(deck.copy(slides = list, activeSlideIndex = (i - 1).coerceAtLeast(0)))
                                selectedElementIds = emptySet()
                            },
                            modifier = Modifier.size(34.dp)
                        ) { Icon(Icons.Outlined.DeleteOutline, "Delete slide", Modifier.size(18.dp)) }
                    }
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(deck.slides) { idx, slide ->
                        val selected = idx == deck.activeSlideIndex
                        val darkThumb = slide.backgroundColorArgb == 0xFF0F172AL || slide.backgroundColorArgb == 0xFF1E3A8AL ||
                            slide.backgroundColorArgb == 0xFF064E3BL || slide.backgroundColorArgb == 0xFF111827L || slide.backgroundColorArgb == 0xFF1F2937L || slide.backgroundColorArgb == 0xFF431407L
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(slide.backgroundColorArgb),
                            border = BorderStroke(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .width(116.dp)
                                .height(68.dp)
                                .clickable {
                                    deck = deck.copy(activeSlideIndex = idx)
                                    selectedElementIds = slide.elements.firstOrNull()?.id?.let { setOf(it) } ?: emptySet()
                                }
                        ) {
                            Column(
                                modifier = Modifier.padding(6.dp),
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    if (slide.sectionTitle.isNotBlank()) "${idx + 1} · ${slide.sectionTitle.take(10)}" else "${idx + 1}",
                                    style = MonoLabelStyle,
                                    color = if (darkThumb) Color.White else Color(0xFF0F172A)
                                )
                                Text(
                                    slide.titleSummary(),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (darkThumb) Color.White else Color(0xFF0F172A)
                                )
                            }
                        }
                    }
                    item {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .width(92.dp)
                                .height(68.dp)
                                .clickable {
                                    val newSlide = SlideModel.fromPreset(SlideLayoutPreset.TITLE_BODY, deck.slides.size + 1)
                                    val list = deck.slides + newSlide
                                    commitDeck(deck.copy(slides = list, activeSlideIndex = list.lastIndex))
                                    selectedElementIds = newSlide.elements.firstOrNull()?.id?.let { setOf(it) } ?: emptySet()
                                }
                                .testTag("slide_add_new_btn")
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Outlined.Add, "Add slide")
                                Text("Add Slide", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                // Layout preset quick-switcher for new slide
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(SlideLayoutPreset.entries) { _, preset ->
                        AssistChip(
                            onClick = {
                                val next = SlideModel.fromPreset(preset, deck.slides.size + 1)
                                val list = deck.slides + next
                                commitDeck(deck.copy(slides = list, activeSlideIndex = list.lastIndex))
                                selectedElementIds = next.elements.firstOrNull()?.id?.let { setOf(it) } ?: emptySet()
                            },
                            label = { Text("+ ${preset.label}") }
                        )
                    }
                }
            }

            // Speaker Notes
            OutlinedTextField(
                value = activeSlide.speakerNotes,
                onValueChange = { notes -> updateActiveSlide { it.copy(speakerNotes = notes) } },
                label = { Text("Speaker Notes (Slide ${deck.activeSlideIndex + 1})") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            // Primary Export Bar
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !busy,
                    onClick = { stageExport("pptx") },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Slideshow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Export PPTX")
                }
                FilledTonalButton(
                    enabled = !busy,
                    onClick = { stageExport("pdf") },
                    modifier = Modifier.weight(0.75f)
                ) { Text("PDF") }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { stageExport("png") },
                    modifier = Modifier.weight(0.75f)
                ) { Text("PNGs") }
            }

            lastSavedFile?.let { file ->
                ToolResultActionCard(
                    title = "Presentation Exported",
                    summary = lastSavedSummary,
                    outputFile = file,
                    workspaceRepo = container.workspaceRepo,
                    onOpenInReader = if (file.extension.equals("pdf", true)) onOpenReader else null
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (showTemplatesDialog) {
        UniversalTemplateLibraryDialog(
            category = TemplateCategory.PRESENTATION,
            templateStore = container.templateStore,
            currentPayloadJson = sessionJson.encodeToString(deck),
            currentDefaultName = deck.title,
            onApplyTemplate = { tpl ->
                val decoded = container.templateStore.decodePresentationTemplate(tpl)
                if (decoded != null) {
                    selectedDoc = null
                    commitDeck(decoded)
                    selectedElementIds = decoded.activeSlide.elements.firstOrNull()?.id?.let { setOf(it) } ?: emptySet()
                    Toast.makeText(context, "Applied template '${tpl.name}'", Toast.LENGTH_SHORT).show()
                }
                showTemplatesDialog = false
            },
            onDismiss = { showTemplatesDialog = false }
        )
    }

    if (showVersionHistoryDialog) {
        UniversalVersionHistoryDialog(
            snapshots = snapshots,
            onCreateNamedSnapshot = { label ->
                scope.launch {
                    val payload = sessionJson.encodeToString(deck)
                    val sid = sessionId ?: container.editingSessionStore.saveWorkingDraft(
                        sessionId = null,
                        studioKind = EditingStudioKind.PRESENTATION,
                        fileCategory = ExpandedFileCategory.PRESENTATION,
                        title = deck.title,
                        formatExtension = deck.formatExtension,
                        sourceDocumentId = selectedDoc?.id,
                        sourceFilePath = selectedDoc?.filePath,
                        workingPayloadJson = payload,
                        hasUnsavedChanges = hasUnsavedChanges
                    ).sessionId.also { sessionId = it }
                    val updated = container.editingSessionStore.addVersionSnapshot(
                        sessionId = sid,
                        label = label,
                        summary = deck.contentSummary(),
                        payloadJson = payload
                    )
                    if (updated != null) snapshots = updated.versionSnapshots
                }
            },
            onRestoreSnapshot = { snap ->
                runCatching { sessionJson.decodeFromString<PresentationDeck>(snap.payloadJson) }
                    .onSuccess { restored ->
                        commitDeck(restored)
                        showVersionHistoryDialog = false
                        Toast.makeText(context, "Restored '${snap.label}'", Toast.LENGTH_SHORT).show()
                    }
            },
            onCompareSnapshot = { snap ->
                runCatching { sessionJson.decodeFromString<PresentationDeck>(snap.payloadJson) }
                    .onSuccess { oldDeck ->
                        snapshotCompareReport = container.comparisonEngine.comparePresentations(
                            deckA = oldDeck,
                            deckB = deck,
                            nameA = snap.label,
                            nameB = "Current (${deck.title})"
                        )
                    }
            },
            onRenameSnapshot = { snapId, newName ->
                scope.launch {
                    sessionId?.let { sid ->
                        container.editingSessionStore.renameVersionSnapshot(sid, snapId, newName)
                            ?.let { snapshots = it.versionSnapshots }
                    }
                }
            },
            onDeleteSnapshot = { snapId ->
                scope.launch {
                    sessionId?.let { sid ->
                        container.editingSessionStore.deleteVersionSnapshot(sid, snapId)
                            ?.let { snapshots = it.versionSnapshots }
                    }
                }
            },
            onDismiss = { showVersionHistoryDialog = false }
        )
    }

    snapshotCompareReport?.let { rep ->
        AlertDialog(
            onDismissRequest = { snapshotCompareReport = null },
            title = { Text("Snapshot Comparison") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "${rep.totalDifferences} difference(s) · +${rep.addedCount} / -${rep.removedCount} / ~${rep.modifiedCount}",
                        style = MaterialTheme.typography.titleSmall
                    )
                    rep.items.filter { it.kind != DiffKind.UNCHANGED }.take(40).forEach { item ->
                        Text("• ${item.location}: ${item.summary}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = { snapshotCompareReport = null }) { Text("Close") }
            }
        )
    }

    // Full-screen Presentation Preview Mode
    if (showPresentMode) {
        val slide = deck.slides.getOrElse(presentSlideIdx.coerceIn(0, deck.slides.lastIndex)) { activeSlide }
        var presentBmp by remember(presentSlideIdx, deck) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(presentSlideIdx, deck) {
            presentBmp = withContext(Dispatchers.IO) {
                container.presentationEngine.renderSlideBitmap(
                    slide = slide,
                    aspectRatio = deck.aspectRatio,
                    widthPx = 1280,
                    slideNumber = if (deck.showSlideNumbers) presentSlideIdx + 1 else null,
                    totalSlides = if (deck.showSlideNumbers) deck.slides.size else null,
                    masterFooterText = deck.masterFooterText
                )
            }
        }
        Dialog(
            onDismissRequest = { showPresentMode = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0B0E14)) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${deck.title} · Slide ${presentSlideIdx + 1} / ${deck.slides.size}",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White
                        )
                        IconButton(onClick = { showPresentMode = false }) {
                            Icon(Icons.Outlined.Close, "Exit presentation", tint = Color.White)
                        }
                    }
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        val b = presentBmp
                        if (b != null && !b.isRecycled) {
                            Image(
                                bitmap = b.asImageBitmap(),
                                contentDescription = "Slide ${presentSlideIdx + 1}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            )
                        } else {
                            CircularProgressIndicator(color = Color.White)
                        }
                    }
                    if (slide.speakerNotes.isNotBlank()) {
                        Text(
                            "Notes: ${slide.speakerNotes}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        FilledTonalButton(
                            enabled = presentSlideIdx > 0,
                            onClick = { presentSlideIdx-- }
                        ) { Text("Previous") }
                        Button(
                            enabled = presentSlideIdx < deck.slides.lastIndex,
                            onClick = { presentSlideIdx++ }
                        ) { Text("Next Slide") }
                    }
                }
            }
        }
    }

    if (showRecoveryChooserDialog && recoveryCandidates.isNotEmpty()) {
        SessionRecoveryDialog(
            candidates = recoveryCandidates,
            onRecover = { candidate ->
                runCatching { sessionJson.decodeFromString<PresentationDeck>(candidate.payloadJson) }
                    .onSuccess { restored ->
                        deck = restored
                        history.reset(restored)
                        undoDepth = 0
                        redoDepth = 0
                        sessionId = candidate.sessionId
                        hasUnsavedChanges = true
                        recoverySession = null
                        showRecoveryChooserDialog = false
                        scope.launch {
                            container.editingSessionStore.getSessionById(candidate.sessionId)
                                ?.let { snapshots = it.versionSnapshots }
                        }
                        Toast.makeText(context, "Resumed ${candidate.title}.", Toast.LENGTH_SHORT).show()
                    }
                    .onFailure {
                        Toast.makeText(context, "Could not decode saved presentation state.", Toast.LENGTH_LONG).show()
                    }
            },
            onDiscardSession = { sid ->
                scope.launch {
                    container.editingSessionStore.deleteSession(sid)
                    val refreshed = container.editingSessionStore.listRecoverableCandidates(EditingStudioKind.PRESENTATION)
                    recoveryCandidates = refreshed
                    if (recoverySession?.sessionId == sid) recoverySession = null
                    if (refreshed.isEmpty()) showRecoveryChooserDialog = false
                }
            },
            onDismiss = { showRecoveryChooserDialog = false }
        )
    }

    if (showSlideImageSourceDialog) {
        val sessionState by container.sessionManager.state.collectAsStateWithLifecycle()
        val allProjectLinks by container.workspaceRepo.allProjectLinks.collectAsStateWithLifecycle(initialValue = emptyList())
        val activeProjectDocIds = remember(allProjectLinks, sessionState.activeProjectId) {
            val pid = sessionState.activeProjectId ?: return@remember emptySet()
            allProjectLinks.filter { it.projectId == pid }.map { it.documentId }.toSet()
        }
        val libraryImages = remember(workspaceDocs, activeProjectDocIds) {
            workspaceDocs
                .filter { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.IMAGE && File(it.filePath).exists() }
                .sortedByDescending { it.id in activeProjectDocIds }
        }
        AlertDialog(
            onDismissRequest = { showSlideImageSourceDialog = false },
            title = { Text("Insert Image on Slide") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            showSlideImageSourceDialog = false
                            imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Pick from Device Gallery")
                    }
                    HorizontalDivider()
                    Text(
                        if (libraryImages.isEmpty()) "No images in Forge Studio Library yet."
                        else "From Forge Studio Library (${libraryImages.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    libraryImages.take(12).forEach { imgDoc ->
                        val inProject = imgDoc.id in activeProjectDocIds
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                1.dp,
                                if (inProject) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showSlideImageSourceDialog = false
                                    runCatching {
                                        val src = File(imgDoc.filePath)
                                        val mediaDir = File(context.filesDir, "slide_media").apply { mkdirs() }
                                        val stored = File(mediaDir, "slide_img_${System.currentTimeMillis()}.${src.extension.ifBlank { "png" }}")
                                        src.copyTo(stored, overwrite = true)
                                        val imgEl = SlideElement.Image(
                                            x = 0.18f,
                                            y = 0.24f,
                                            width = 0.50f,
                                            height = 0.45f,
                                            localFilePath = stored.absolutePath
                                        )
                                        updateActiveSlide { it.copy(elements = it.elements + imgEl) }
                                        selectedElementIds = setOf(imgEl.id)
                                    }.onFailure {
                                        Toast.makeText(context, it.message ?: "Unable to insert image", Toast.LENGTH_SHORT).show()
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                com.example.ui.components.MediaFileThumbnail(doc = imgDoc, width = 40.dp, height = 40.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(imgDoc.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (inProject) "Active Project Asset" else "Workspace Image",
                                        style = MonoLabelStyle,
                                        color = if (inProject) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(Icons.Outlined.AddCircleOutline, contentDescription = "Insert", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSlideImageSourceDialog = false }) { Text("Close") }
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
                hasUnsavedChanges = false
                scope.launch {
                    sessionId?.let { sid ->
                        container.editingSessionStore.recordExportOutput(sid, file.absolutePath, isFinalCommit = true)
                    }
                }
                pendingReview = null
                if (file.extension.equals("pdf", true)) onOpenReader(file)
            }
        )
    }
}
