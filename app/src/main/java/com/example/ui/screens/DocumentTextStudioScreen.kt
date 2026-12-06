package com.example.ui.screens

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.AppContainer
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.DiffLineKind
import com.example.engine.LocalTextAnalysisReport
import com.example.engine.TextDiffReport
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

private enum class DocStudioTab(val id: String, val label: String) {
    RICH("RICH", "Rich Document"),
    EDITOR("EDITOR", "Markdown / Text"),
    DIFF("DIFF", "Diff Compare"),
    ANALYZE("ANALYZE", "Local Summary")
}

@Composable
fun DocumentTextStudioScreen(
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
                ?.takeIf {
                    StudioMediaCategory.fromId(it.mediaCategory) in setOf(StudioMediaCategory.DOCUMENT, StudioMediaCategory.PDF) &&
                        File(it.filePath).exists()
                }
                ?.let { selectedDoc = it }
        }
    }

    var activeTab by remember(initialMode) {
        mutableStateOf(
            DocStudioTab.entries.firstOrNull { it.id.equals(initialMode, true) }
                ?: DocStudioTab.RICH
        )
    }
    var inspectorOpen by remember(windowClass) { mutableStateOf(windowClass != StudioWindowWidthClass.COMPACT) }

    // Rich Document State + Undo/Redo + Session Persistence
    var richModel by remember { mutableStateOf(RichDocumentModel()) }
    val richHistory = remember { UndoRedoHistory(richModel) }
    var richUndoCount by remember { mutableIntStateOf(0) }
    var richRedoCount by remember { mutableIntStateOf(0) }
    var selectedBlockIndex by remember { mutableIntStateOf(0) }
    var pagePreviewMode by remember { mutableStateOf(false) }
    var renderedPages by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var renderingPages by remember { mutableStateOf(false) }
    var sessionId by remember { mutableStateOf<String?>(null) }
    var hasUnsavedChanges by remember { mutableStateOf(false) }
    var versionSnapshots by remember { mutableStateOf<List<EditingVersionSnapshot>>(emptyList()) }
    var recoveryBannerSession by remember { mutableStateOf<EditingSessionRecord?>(null) }
    var recoveryCandidates by remember { mutableStateOf<List<com.example.engine.RecoverableSessionCandidate>>(emptyList()) }
    var showRecoveryChooserDialog by remember { mutableStateOf(false) }
    var showTemplatesDialog by remember { mutableStateOf(false) }
    var showVersionHistoryDialog by remember { mutableStateOf(false) }
    var snapshotCompareReport by remember { mutableStateOf<UniversalComparisonReport?>(null) }

    // Plain Text / Markdown Mode State (preserved from 2.0)
    var docTitle by remember(selectedDoc?.id) {
        mutableStateOf(selectedDoc?.name?.substringBeforeLast('.') ?: "Untitled_Document")
    }
    var editorText by remember(selectedDoc?.id) { mutableStateOf("") }
    var undoStack by remember(selectedDoc?.id) { mutableStateOf<List<String>>(emptyList()) }
    var redoStack by remember(selectedDoc?.id) { mutableStateOf<List<String>>(emptyList()) }

    fun updateRichModel(next: RichDocumentModel) {
        richHistory.commit(next)
        richModel = next
        richUndoCount = richHistory.undoDepth
        richRedoCount = richHistory.redoDepth
        docTitle = next.title
        editorText = next.toPlainText()
        hasUnsavedChanges = true
        scope.launch {
            val payload = sessionJson.encodeToString(next)
            val saved = container.editingSessionStore.saveWorkingDraft(
                sessionId = sessionId,
                studioKind = EditingStudioKind.DOCUMENT,
                fileCategory = ExpandedFileCategory.WORD_DOC,
                title = next.title,
                formatExtension = next.formatExtension,
                sourceDocumentId = selectedDoc?.id,
                sourceFilePath = selectedDoc?.filePath,
                workingPayloadJson = payload,
                hasUnsavedChanges = true
            )
            sessionId = saved.sessionId
            val checkpointed = container.editingSessionStore.maybeAddAutoCheckpoint(
                sessionId = saved.sessionId,
                summary = next.contentSummary(),
                payloadJson = payload
            )
            versionSnapshots = (checkpointed ?: saved).versionSnapshots
        }
    }

    val replaceImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val tempImg = container.workspaceRepo.copyUriToTemp(uri, "png")
                    val mediaDir = File(context.filesDir, "rich_doc_media").apply { mkdirs() }
                    val stored = File(mediaDir, "replaced_${System.currentTimeMillis()}.${tempImg.extension.ifBlank { "png" }}")
                    tempImg.copyTo(stored, overwrite = true)
                    tempImg.delete()
                    val current = richModel.blocks.getOrNull(selectedBlockIndex) as? DocBlock.Image
                    if (current != null) {
                        val nextBlocks = richModel.blocks.toMutableList().apply {
                            this[selectedBlockIndex] = current.copy(localFilePath = stored.absolutePath)
                        }
                        updateRichModel(richModel.copy(blocks = nextBlocks))
                    }
                }
            }
        }
    }

    fun applyTransform(nextText: String) {
        if (nextText != editorText) {
            undoStack = (undoStack + editorText).takeLast(25)
            redoStack = emptyList()
            editorText = nextText
            richModel = container.richDocEngine.parseMarkdownString(nextText, title = docTitle, sourcePath = selectedDoc?.filePath)
            richHistory.commit(richModel)
            richUndoCount = richHistory.undoDepth
            richRedoCount = richHistory.redoDepth
            hasUnsavedChanges = true
        }
    }

    var diffCompareText by remember { mutableStateOf("") }
    var diffReport by remember { mutableStateOf<TextDiffReport?>(null) }
    var analysisReport by remember { mutableStateOf<LocalTextAnalysisReport?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }
    var lastSavedFile by remember { mutableStateOf<File?>(null) }
    var lastSavedSummary by remember { mutableStateOf("") }

    // Check for crash/navigation recovery session on initial launch when no specific file was passed
    LaunchedEffect(Unit) {
        if (initialDocId <= 0L) {
            val candidates = container.editingSessionStore.listRecoverableCandidates(EditingStudioKind.DOCUMENT)
            recoveryCandidates = candidates
            val rec = container.editingSessionStore.findRecoverableSession(EditingStudioKind.DOCUMENT)
            if (rec != null && rec.hasUnsavedChanges) {
                recoveryBannerSession = rec
            }
            if (candidates.size > 1 && candidates.any { it.hasUnsavedChanges }) {
                showRecoveryChooserDialog = true
            }
        }
    }

    // Load document into both Rich Document model and Markdown/Text mirror
    LaunchedEffect(selectedDoc?.filePath) {
        val doc = selectedDoc ?: return@LaunchedEffect
        container.sessionManager.setActiveDocument(doc)
        val f = File(doc.filePath)
        if (!f.exists()) return@LaunchedEffect
        busy = true
        val loadedRich = withContext(Dispatchers.IO) {
            when {
                f.extension.equals("docx", true) || f.extension.equals("md", true) || f.extension.equals("txt", true) -> {
                    container.richDocEngine.loadDocument(f).getOrNull()
                }
                f.extension.equals("pdf", true) -> {
                    val extracted = runCatching { container.editFormEngine.extractText(f).values.joinToString("\n\n") }.getOrDefault("")
                    container.richDocEngine.parseMarkdownString(extracted, title = doc.name.substringBeforeLast('.'), sourcePath = f.absolutePath)
                }
                else -> {
                    val raw = runCatching { f.readText(Charsets.UTF_8).take(250_000) }.getOrDefault("")
                    container.richDocEngine.parseMarkdownString(raw, title = doc.name.substringBeforeLast('.'), sourcePath = f.absolutePath)
                }
            }
        }
        if (loadedRich != null) {
            richModel = loadedRich
            richHistory.reset(loadedRich)
            richUndoCount = 0
            richRedoCount = 0
            selectedBlockIndex = 0
            docTitle = loadedRich.title
            editorText = loadedRich.toPlainText()
            hasUnsavedChanges = false
            val saved = container.editingSessionStore.saveWorkingDraft(
                sessionId = null,
                studioKind = EditingStudioKind.DOCUMENT,
                fileCategory = ExpandedFileCategory.WORD_DOC,
                title = loadedRich.title,
                formatExtension = loadedRich.formatExtension,
                sourceDocumentId = doc.id,
                sourceFilePath = doc.filePath,
                workingPayloadJson = sessionJson.encodeToString(loadedRich),
                hasUnsavedChanges = false
            )
            sessionId = saved.sessionId
            versionSnapshots = saved.versionSnapshots
        }
        undoStack = emptyList()
        redoStack = emptyList()
        analysisReport = null
        busy = false
    }

    // Render paginated preview bitmaps when Page Preview mode is active
    LaunchedEffect(pagePreviewMode, richModel) {
        if (pagePreviewMode) {
            renderingPages = true
            renderedPages = container.richDocEngine.renderDocumentPages(richModel, targetWidthPx = 880, maxPages = 10)
            renderingPages = false
        }
    }

    val stats = remember(editorText) { container.docTextEngine.computeStats(editorText) }

    fun stageRichExport(ext: String) {
        busy = true
        scope.launch {
            runCatching {
                val base = richModel.title.ifBlank { docTitle.ifBlank { "Untitled_Document" } }
                val staged = container.sessionManager.createStagedFile(base, ext)
                val summary = when (ext) {
                    "docx" -> {
                        container.richDocEngine.exportToDocx(richModel, staged).getOrThrow()
                        "Exported Word DOCX (${richModel.contentSummary()})"
                    }
                    "pdf" -> {
                        container.richDocEngine.exportToPdf(richModel, staged).getOrThrow()
                        "Exported paginated PDF (${richModel.contentSummary()})"
                    }
                    "md" -> {
                        container.richDocEngine.exportToMarkdown(richModel, staged).getOrThrow()
                        "Exported Markdown (${richModel.wordCount()} words)"
                    }
                    else -> {
                        container.richDocEngine.exportToPlainText(richModel, staged).getOrThrow()
                        "Exported Plain Text (${richModel.wordCount()} words)"
                    }
                }
                sessionId?.let { sid ->
                    container.editingSessionStore.recordExportOutput(sid, staged.absolutePath, isFinalCommit = false)
                }
                val validation = container.outputValidator.validateOutput(staged, selectedDoc?.let { File(it.filePath) })
                StagedOutputResult(
                    toolId = "RICH_DOC_TO_${ext.uppercase()}",
                    toolTitle = "Export ${ext.uppercase()}",
                    summary = summary,
                    stagedFiles = listOf(staged),
                    primaryFile = staged,
                    originalFile = selectedDoc?.let { File(it.filePath) },
                    sourceDocId = selectedDoc?.id,
                    suggestedBaseName = base,
                    extension = ext,
                    mimeType = StudioMediaCategory.mimeForExtension(ext),
                    destinationKind = OutputDestinationKind.DOCUMENTS,
                    validation = validation
                )
            }.onSuccess { pendingReview = it }
                .onFailure { Toast.makeText(context, it.message ?: "Export failed", Toast.LENGTH_LONG).show() }
            busy = false
        }
    }

    fun stagePlainExport(ext: String) {
        if (editorText.isBlank()) return
        busy = true
        scope.launch {
            runCatching {
                val base = docTitle.ifBlank { "Untitled_Document" }
                val staged = container.sessionManager.createStagedFile(base, ext)
                val summary = when (ext) {
                    "pdf" -> {
                        val pages = container.docTextEngine.exportTextToPdf(editorText, staged, base).getOrThrow()
                        "Exported styled $pages-page PDF document"
                    }
                    "docx" -> {
                        val parsed = container.richDocEngine.parseMarkdownString(editorText, title = base)
                        container.richDocEngine.exportToDocx(parsed, staged).getOrThrow()
                        "Exported editable Word DOCX archive (${stats.words} words)"
                    }
                    "md" -> {
                        staged.writeText(editorText, Charsets.UTF_8)
                        "Saved Markdown document (${stats.words} words, ${stats.lines} lines)"
                    }
                    else -> {
                        staged.writeText(editorText, Charsets.UTF_8)
                        "Saved plain text file (${stats.words} words, ${stats.lines} lines)"
                    }
                }
                val validation = container.outputValidator.validateOutput(staged, selectedDoc?.let { File(it.filePath) })
                StagedOutputResult(
                    toolId = "DOC_TO_${ext.uppercase()}",
                    toolTitle = "Export ${ext.uppercase()}",
                    summary = summary,
                    stagedFiles = listOf(staged),
                    primaryFile = staged,
                    originalFile = selectedDoc?.let { File(it.filePath) },
                    sourceDocId = selectedDoc?.id,
                    suggestedBaseName = base,
                    extension = ext,
                    mimeType = StudioMediaCategory.mimeForExtension(ext),
                    destinationKind = OutputDestinationKind.DOCUMENTS,
                    validation = validation
                )
            }.onSuccess { pendingReview = it }
                .onFailure { Toast.makeText(context, it.message ?: "Export failed", Toast.LENGTH_LONG).show() }
            busy = false
        }
    }

    val docInspectorTarget = if (activeTab == DocStudioTab.RICH) {
        describeDocumentInspectorTarget(richModel, selectedBlockIndex)
    } else {
        InspectorTargetDescriptor(
            objectKindLabel = "Markdown & Text",
            title = docTitle.ifBlank { "Untitled Document" },
            subtitle = "${stats.words} words · ${stats.lines} lines",
            icon = Icons.Outlined.Description
        )
    }

    AdaptiveStudioWorkspace(
        title = "Document Studio",
        subtitle = "${richModel.title} · ${richModel.wordCount()} words · ${if (hasUnsavedChanges) "Modified" else "Saved"}",
        onBack = onBack,
        inspectorTitle = docInspectorTarget.objectKindLabel,
        inspectorTarget = docInspectorTarget,
        hasInspector = activeTab == DocStudioTab.RICH || activeTab == DocStudioTab.EDITOR,
        inspectorOpen = inspectorOpen && (activeTab == DocStudioTab.RICH || activeTab == DocStudioTab.EDITOR),
        onToggleInspector = { inspectorOpen = it },
        inspectorCanUndo = if (activeTab == DocStudioTab.RICH) richUndoCount > 0 else undoStack.isNotEmpty(),
        inspectorCanRedo = if (activeTab == DocStudioTab.RICH) richRedoCount > 0 else redoStack.isNotEmpty(),
        onInspectorUndo = {
            if (activeTab == DocStudioTab.RICH) {
                richHistory.undo()?.let { prev ->
                    richModel = prev
                    richUndoCount = richHistory.undoDepth
                    richRedoCount = richHistory.redoDepth
                    editorText = prev.toPlainText()
                }
            } else if (undoStack.isNotEmpty()) {
                val prev = undoStack.last()
                redoStack = redoStack + editorText
                undoStack = undoStack.dropLast(1)
                editorText = prev
            }
        },
        onInspectorRedo = {
            if (activeTab == DocStudioTab.RICH) {
                richHistory.redo()?.let { next ->
                    richModel = next
                    richUndoCount = richHistory.undoDepth
                    richRedoCount = richHistory.redoDepth
                    editorText = next.toPlainText()
                }
            } else if (redoStack.isNotEmpty()) {
                val next = redoStack.last()
                undoStack = undoStack + editorText
                redoStack = redoStack.dropLast(1)
                editorText = next
            }
        },
        topBarActions = {
            if (activeTab == DocStudioTab.RICH) {
                IconButton(
                    onClick = { showTemplatesDialog = true },
                    modifier = Modifier.testTag("doc_templates_btn")
                ) { Icon(Icons.Outlined.AutoAwesomeMosaic, contentDescription = "Document Templates") }
                IconButton(
                    onClick = { showVersionHistoryDialog = true },
                    modifier = Modifier.testTag("doc_history_btn")
                ) { Icon(Icons.Outlined.History, contentDescription = "Version History") }
                IconButton(
                    enabled = richUndoCount > 0,
                    onClick = {
                        richHistory.undo()?.let { prev ->
                            richModel = prev
                            richUndoCount = richHistory.undoDepth
                            richRedoCount = richHistory.redoDepth
                            editorText = prev.toPlainText()
                        }
                    }
                ) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
                IconButton(
                    enabled = richRedoCount > 0,
                    onClick = {
                        richHistory.redo()?.let { next ->
                            richModel = next
                            richUndoCount = richHistory.undoDepth
                            richRedoCount = richHistory.redoDepth
                            editorText = next.toPlainText()
                        }
                    }
                ) { Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "Redo") }
            } else if (activeTab == DocStudioTab.EDITOR) {
                IconButton(
                    enabled = undoStack.isNotEmpty(),
                    onClick = {
                        val prev = undoStack.last()
                        redoStack = redoStack + editorText
                        undoStack = undoStack.dropLast(1)
                        editorText = prev
                    }
                ) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
                IconButton(
                    enabled = redoStack.isNotEmpty(),
                    onClick = {
                        val next = redoStack.last()
                        undoStack = undoStack + editorText
                        redoStack = redoStack.dropLast(1)
                        editorText = next
                    }
                ) { Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "Redo") }
            }
        },
        inspectorContent = {
            if (activeTab == DocStudioTab.RICH) {
                DocumentObjectInspectorContent(
                    model = richModel,
                    selectedBlockIndex = selectedBlockIndex,
                    onUpdateModel = ::updateRichModel,
                    onJumpToBlock = { idx ->
                        selectedBlockIndex = idx
                        pagePreviewMode = false
                    },
                    onReplaceSelectedImage = {
                        replaceImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    onOpenTemplates = { showTemplatesDialog = true },
                    onOpenHistory = { showVersionHistoryDialog = true },
                    onRequestExport = ::stageRichExport
                )
            } else {
                Text("Quick Text Cleaners", style = MaterialTheme.typography.titleSmall)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { applyTransform(container.docTextEngine.cleanText(editorText)) },
                        enabled = editorText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Clean Extra Spaces & Blank Lines") }
                    OutlinedButton(
                        onClick = { applyTransform(container.docTextEngine.formatMarkdown(editorText)) },
                        enabled = editorText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Format Markdown Headings & Lists") }
                    OutlinedButton(
                        onClick = { applyTransform(container.docTextEngine.cleanText(editorText, removeDuplicateLines = true)) },
                        enabled = editorText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Deduplicate Identical Lines") }
                    OutlinedButton(
                        onClick = { applyTransform(container.docTextEngine.cleanText(editorText, sortLines = true)) },
                        enabled = editorText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Sort Lines A–Z") }
                }

                HorizontalDivider()
                Text("Review & Export Offline As", style = MaterialTheme.typography.titleSmall)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = editorText.isNotBlank() && !busy,
                        modifier = Modifier.fillMaxWidth().testTag("export_doc_pdf_btn"),
                        onClick = { stagePlainExport("pdf") }
                    ) {
                        Icon(Icons.Outlined.PictureAsPdf, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Review & Export PDF")
                    }
                    FilledTonalButton(
                        enabled = editorText.isNotBlank() && !busy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { stagePlainExport("docx") }
                    ) {
                        Icon(Icons.Outlined.Description, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Review & Export Word (.docx)")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = editorText.isNotBlank() && !busy,
                            modifier = Modifier.weight(1f),
                            onClick = { stagePlainExport("md") }
                        ) { Text("Markdown (.md)") }
                        OutlinedButton(
                            enabled = editorText.isNotBlank() && !busy,
                            modifier = Modifier.weight(1f),
                            onClick = { stagePlainExport("txt") }
                        ) { Text("Plain Text (.txt)") }
                    }
                }
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 920.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Crash / navigation recovery banner
            recoveryBannerSession?.let { rec ->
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
                            Text("Recover Unsaved Draft", style = MaterialTheme.typography.titleSmall)
                            Text(rec.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (recoveryCandidates.size > 1) {
                                TextButton(onClick = { showRecoveryChooserDialog = true }) {
                                    Text("All (${recoveryCandidates.size})")
                                }
                            }
                            TextButton(onClick = { recoveryBannerSession = null }) { Text("Dismiss") }
                            Button(onClick = {
                                runCatching { sessionJson.decodeFromString<RichDocumentModel>(rec.workingPayloadJson) }
                                    .onSuccess { restored ->
                                        richModel = restored
                                        richHistory.reset(restored)
                                        sessionId = rec.sessionId
                                        versionSnapshots = rec.versionSnapshots
                                        docTitle = restored.title
                                        editorText = restored.toPlainText()
                                        hasUnsavedChanges = true
                                        recoveryBannerSession = null
                                    }
                            }) { Text("Restore") }
                        }
                    }
                }
            }

            CompactFileAttachmentBar(
                label = "Source Document (.docx, .md, .txt, .pdf — or create new)",
                selectedDoc = selectedDoc,
                allowedCategories = setOf(StudioMediaCategory.DOCUMENT, StudioMediaCategory.PDF),
                workspaceDocs = workspaceDocs,
                workspaceRepo = container.workspaceRepo,
                onSelected = { selectedDoc = it },
                allowClear = selectedDoc != null,
                onClear = {
                    selectedDoc = null
                    richModel = RichDocumentModel()
                    richHistory.reset(richModel)
                    hasUnsavedChanges = false
                }
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(DocStudioTab.entries) { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        label = { Text(tab.label) },
                        modifier = Modifier.testTag("doc_tab_${tab.id.lowercase()}")
                    )
                }
            }

            // Compact Live Stats Strip
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("${richModel.wordCount()} words", style = MonoLabelStyle)
                    Text("${richModel.blocks.size} blocks", style = MonoLabelStyle)
                    Text("${stats.characters} chars", style = MonoLabelStyle)
                    Text("~${stats.estimatedReadMinutes} min", style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                }
            }

            if (busy) StudioProcessingBanner("Processing & validating document…")

            when (activeTab) {
                DocStudioTab.RICH -> {
                    RichDocumentCanvasPanel(
                        model = richModel,
                        selectedBlockIndex = selectedBlockIndex,
                        pagePreviewMode = pagePreviewMode,
                        renderedPages = renderedPages,
                        renderingPages = renderingPages,
                        hasUnsavedChanges = hasUnsavedChanges,
                        container = container,
                        onSelectBlock = { selectedBlockIndex = it },
                        onUpdateModel = ::updateRichModel,
                        onRequestExport = ::stageRichExport,
                        onOpenInspector = { inspectorOpen = true },
                        onTogglePagePreview = { pagePreviewMode = !pagePreviewMode },
                        workspaceDocs = workspaceDocs
                    )
                }

                DocStudioTab.EDITOR -> {
                    StudioTonalPanel {
                        OutlinedTextField(
                            value = docTitle,
                            onValueChange = { docTitle = it },
                            label = { Text("Document Title / File Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = editorText,
                            onValueChange = {
                                editorText = it
                                richModel = container.richDocEngine.parseMarkdownString(it, title = docTitle, sourcePath = selectedDoc?.filePath)
                            },
                            label = { Text("Markdown or Plain Text Content") },
                            minLines = 10,
                            maxLines = 22,
                            modifier = Modifier.fillMaxWidth().testTag("doc_studio_editor_input")
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { inspectorOpen = true },
                                modifier = Modifier.weight(0.45f)
                            ) {
                                Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Format / Export")
                            }
                            Button(
                                enabled = editorText.isNotBlank() && !busy,
                                onClick = { stagePlainExport("pdf") },
                                modifier = Modifier.weight(0.55f)
                            ) {
                                Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Review as PDF")
                            }
                        }
                    }
                }

                DocStudioTab.DIFF -> {
                    StudioTonalPanel {
                        Text("Compare Document Text (Original) vs Revised Draft", style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(
                            value = diffCompareText,
                            onValueChange = { diffCompareText = it },
                            label = { Text("Paste Revised / Second Text Draft") },
                            minLines = 5,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            modifier = Modifier.fillMaxWidth().testTag("run_text_diff_btn"),
                            onClick = { diffReport = container.docTextEngine.computeTextDiff(editorText, diffCompareText) }
                        ) { Text("Run Local Line-by-Line Diff") }

                        diffReport?.let { rep ->
                            Text(
                                "+${rep.addedCount} added · -${rep.removedCount} removed · ${rep.unchangedCount} unchanged",
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                rep.lines.take(80).forEach { line ->
                                    val bg = when (line.kind) {
                                        DiffLineKind.ADDED -> semantic.successContainer
                                        DiffLineKind.REMOVED -> semantic.dangerContainer
                                        DiffLineKind.SAME -> Color.Transparent
                                    }
                                    val prefix = when (line.kind) {
                                        DiffLineKind.ADDED -> "+ "
                                        DiffLineKind.REMOVED -> "- "
                                        DiffLineKind.SAME -> "  "
                                    }
                                    Text(
                                        text = "$prefix${line.text}",
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                DocStudioTab.ANALYZE -> {
                    StudioTonalPanel {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = semantic.warningContainer,
                            border = BorderStroke(1.dp, semantic.warning.copy(alpha = 0.35f))
                        ) {
                            Text(
                                "Deterministic Local Intelligence: Uses offline TF-IDF extractive sentence scoring and regex entity extraction on-device. Zero cloud uploads.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                        Button(
                            enabled = editorText.isNotBlank(),
                            modifier = Modifier.fillMaxWidth().testTag("run_local_summary_btn"),
                            onClick = { analysisReport = container.docTextEngine.analyzeAndSummarizeLocally(editorText) }
                        ) { Text("Generate Offline Summary & Extract Entities") }

                        analysisReport?.let { rep ->
                            if (rep.summarySentences.isNotEmpty()) {
                                Text("Extractive Key Sentences", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                rep.summarySentences.forEach { s -> Text("• $s", style = MaterialTheme.typography.bodySmall) }
                            }
                            if (rep.topKeywords.isNotEmpty()) Text("Top Terms: ${rep.topKeywords.joinToString(", ")}", style = MonoLabelStyle)
                            if (rep.emails.isNotEmpty()) Text("Emails: ${rep.emails.joinToString()}", style = MaterialTheme.typography.bodySmall)
                            if (rep.urls.isNotEmpty()) Text("URLs: ${rep.urls.joinToString()}", style = MaterialTheme.typography.bodySmall)
                            if (rep.dates.isNotEmpty()) Text("Dates: ${rep.dates.joinToString()}", style = MaterialTheme.typography.bodySmall)
                            if (rep.currencyAmounts.isNotEmpty()) Text("Amounts: ${rep.currencyAmounts.joinToString()}", style = MaterialTheme.typography.bodySmall)
                            if (rep.phoneNumbers.isNotEmpty()) Text("Phones: ${rep.phoneNumbers.joinToString()}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            lastSavedFile?.let { file ->
                ToolResultActionCard(
                    title = "Document Exported",
                    summary = lastSavedSummary,
                    outputFile = file,
                    workspaceRepo = container.workspaceRepo,
                    onOpenInReader = if (file.extension.equals("pdf", true)) onOpenReader else null
                )
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showTemplatesDialog) {
        UniversalTemplateLibraryDialog(
            category = TemplateCategory.DOCUMENT,
            templateStore = container.templateStore,
            currentPayloadJson = sessionJson.encodeToString(richModel),
            currentDefaultName = richModel.title.ifBlank { "Custom Document" },
            onDismiss = { showTemplatesDialog = false },
            onApplyTemplate = { tpl ->
                val decoded = container.templateStore.decodeDocumentTemplate(tpl)
                if (decoded != null) {
                    selectedDoc = null
                    selectedBlockIndex = 0
                    updateRichModel(decoded.copy(sourceFilePath = null))
                    Toast.makeText(context, "Applied template: ${tpl.name}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    if (showVersionHistoryDialog) {
        UniversalVersionHistoryDialog(
            snapshots = versionSnapshots,
            onDismiss = { showVersionHistoryDialog = false },
            onCreateNamedSnapshot = { label ->
                scope.launch {
                    val sid = sessionId ?: container.editingSessionStore.saveWorkingDraft(
                        studioKind = EditingStudioKind.DOCUMENT,
                        fileCategory = ExpandedFileCategory.WORD_DOC,
                        title = richModel.title,
                        formatExtension = richModel.formatExtension,
                        sourceDocumentId = selectedDoc?.id,
                        sourceFilePath = selectedDoc?.filePath,
                        workingPayloadJson = sessionJson.encodeToString(richModel),
                        hasUnsavedChanges = hasUnsavedChanges
                    ).sessionId.also { sessionId = it }
                    val updated = container.editingSessionStore.addVersionSnapshot(
                        sessionId = sid,
                        label = label,
                        summary = richModel.contentSummary(),
                        payloadJson = sessionJson.encodeToString(richModel)
                    )
                    if (updated != null) versionSnapshots = updated.versionSnapshots
                    Toast.makeText(context, "Saved checkpoint \"$label\".", Toast.LENGTH_SHORT).show()
                }
            },
            onRestoreSnapshot = { snap ->
                runCatching { sessionJson.decodeFromString<RichDocumentModel>(snap.payloadJson) }
                    .onSuccess { restored ->
                        updateRichModel(restored)
                        Toast.makeText(context, "Restored ${snap.label}.", Toast.LENGTH_SHORT).show()
                    }
            },
            onRenameSnapshot = { snapId, newLabel ->
                val sid = sessionId ?: return@UniversalVersionHistoryDialog
                scope.launch {
                    val updated = container.editingSessionStore.renameVersionSnapshot(sid, snapId, newLabel)
                    if (updated != null) versionSnapshots = updated.versionSnapshots
                }
            },
            onDeleteSnapshot = { snapId ->
                val sid = sessionId ?: return@UniversalVersionHistoryDialog
                scope.launch {
                    val updated = container.editingSessionStore.deleteVersionSnapshot(sid, snapId)
                    if (updated != null) versionSnapshots = updated.versionSnapshots
                }
            },
            onCompareSnapshot = { snap ->
                runCatching { sessionJson.decodeFromString<RichDocumentModel>(snap.payloadJson) }
                    .onSuccess { oldDoc ->
                        snapshotCompareReport = container.comparisonEngine.compareRichDocuments(
                            docA = oldDoc,
                            docB = richModel,
                            nameA = snap.label,
                            nameB = "Current Draft"
                        )
                    }
            }
        )
    }

    snapshotCompareReport?.let { rep ->
        AlertDialog(
            onDismissRequest = { snapshotCompareReport = null },
            title = { Text("Compare: ${rep.fileAName} vs ${rep.fileBName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${rep.totalDifferences} diff(s) · +${rep.addedCount} -${rep.removedCount} ~${rep.modifiedCount} · ${rep.formattingChangeCount} fmt · ${rep.structuralChangeCount} struct",
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (rep.items.isEmpty()) {
                        Text("No differences found between this checkpoint and your current draft.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        rep.items.take(12).forEach { item ->
                            Text("• [${item.location}] ${item.summary}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { snapshotCompareReport = null }) { Text("Close") } }
        )
    }

    if (showRecoveryChooserDialog && recoveryCandidates.isNotEmpty()) {
        SessionRecoveryDialog(
            candidates = recoveryCandidates,
            onRecover = { candidate ->
                runCatching { sessionJson.decodeFromString<RichDocumentModel>(candidate.payloadJson) }
                    .onSuccess { restored ->
                        richModel = restored
                        richHistory.reset(restored)
                        richUndoCount = 0
                        richRedoCount = 0
                        sessionId = candidate.sessionId
                        docTitle = restored.title
                        editorText = restored.toPlainText()
                        hasUnsavedChanges = true
                        recoveryBannerSession = null
                        showRecoveryChooserDialog = false
                        scope.launch {
                            container.editingSessionStore.getSessionById(candidate.sessionId)
                                ?.let { versionSnapshots = it.versionSnapshots }
                        }
                        Toast.makeText(context, "Resumed ${candidate.title}.", Toast.LENGTH_SHORT).show()
                    }
                    .onFailure {
                        Toast.makeText(context, "Could not decode saved state.", Toast.LENGTH_LONG).show()
                    }
            },
            onDiscardSession = { sid ->
                scope.launch {
                    container.editingSessionStore.deleteSession(sid)
                    val refreshed = container.editingSessionStore.listRecoverableCandidates(EditingStudioKind.DOCUMENT)
                    recoveryCandidates = refreshed
                    if (recoveryBannerSession?.sessionId == sid) recoveryBannerSession = null
                    if (refreshed.isEmpty()) showRecoveryChooserDialog = false
                }
            },
            onDismiss = { showRecoveryChooserDialog = false }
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
