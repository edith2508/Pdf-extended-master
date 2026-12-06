package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.AppContainer
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.PdfValidationAndIo
import com.example.ui.components.ColorSwatchRow
import com.example.ui.components.LocalContinueInTool
import com.example.ui.components.PdfPageThumbnail
import com.example.ui.components.SignedDocumentWarningBanner
import com.example.ui.components.ToolResultActionCard
import com.example.ui.components.UniversalOutputReviewDialog
import com.example.ui.theme.MonoLabelStyle
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderAnnotatorScreen(
    docId: Long,
    filePath: String,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenEditor: (WorkspaceDocumentEntity) -> Unit,
    onOpenTool: (PdfToolId, Long) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val continueInTool = LocalContinueInTool.current

    var docEntity by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var activeFile by remember { mutableStateOf<File?>(null) }
    var password by remember { mutableStateOf("") }
    var passwordRequired by remember { mutableStateOf(false) }
    var passwordError by remember { mutableStateOf<String?>(null) }

    var totalPages by remember { mutableIntStateOf(0) }
    var currentPage by remember { mutableIntStateOf(0) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var viewRotation by remember { mutableIntStateOf(0) }
    var continuousScroll by remember { mutableStateOf(false) }
    var bookmarkedPages by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var outline by remember { mutableStateOf<List<PdfOutlineEntry>>(emptyList()) }
    var docMetadata by remember { mutableStateOf<PdfDocumentMetadata?>(null) }
    var formFields by remember { mutableStateOf<List<FormFieldSpec>>(emptyList()) }

    // Panels & Dialogs
    var showThumbnails by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<Pair<Int, String>>>(emptyList()) }
    var showOutlineDialog by remember { mutableStateOf(false) }
    var showCopyTextDialog by remember { mutableStateOf(false) }
    var extractedPageText by remember { mutableStateOf("") }
    var showInfoDialog by remember { mutableStateOf(false) }
    var showFormDialog by remember { mutableStateOf(false) }

    // Annotation State
    var showAnnotateToolbar by remember { mutableStateOf(false) }
    var activeAnnotTool by remember { mutableStateOf(AnnotationToolType.NONE) }
    var annotColor by remember { mutableLongStateOf(0xFFFACC15L) }
    var annotStrokeWidth by remember { mutableFloatStateOf(3f) }
    var activeStampLabel by remember { mutableStateOf("APPROVED") }
    var pendingNoteText by remember { mutableStateOf("") }
    var pendingTextBoxDialogPos by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var overlays by remember { mutableStateOf<List<PageAnnotationOverlay>>(emptyList()) }
    var redoStack by remember { mutableStateOf<List<PageAnnotationOverlay>>(emptyList()) }
    var savedOutputFile by remember { mutableStateOf<File?>(null) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    fun loadPdf(file: File, pwd: String) {
        scope.launch {
            withContext(Dispatchers.IO) {
                try {
                    PDDocument.load(file, pwd).use { pd ->
                        val count = pd.numberOfPages
                        withContext(Dispatchers.Main) {
                            totalPages = count
                            passwordRequired = false
                            passwordError = null
                        }
                    }
                    val meta = container.editFormEngine.readDocumentInfo(file, pwd)
                    val toc = container.editFormEngine.readOutline(file, pwd)
                    val forms = container.editFormEngine.readFormFields(file, pwd)
                    withContext(Dispatchers.Main) {
                        docMetadata = meta
                        outline = toc
                        formFields = forms
                    }
                } catch (_: InvalidPasswordException) {
                    withContext(Dispatchers.Main) {
                        passwordRequired = true
                        passwordError = if (pwd.isNotEmpty()) "Incorrect password." else null
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Unable to open PDF: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    LaunchedEffect(docId, filePath) {
        val entity = if (docId > 0) container.workspaceRepo.getDocumentById(docId) else null
        val file = when {
            entity != null -> File(entity.filePath)
            filePath.isNotBlank() -> File(filePath)
            else -> null
        }
        docEntity = entity
        activeFile = file
        if (entity != null) {
            container.sessionManager.setActiveDocument(entity)
            currentPage = entity.lastReadPage.coerceAtLeast(0)
            zoomScale = entity.lastZoomScale.coerceIn(0.75f, 3f)
            bookmarkedPages = entity.bookmarkedPagesCsv.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
        }
        if (file != null && file.exists()) {
            loadPdf(file, "")
        }
    }

    // Persist reading position whenever page or zoom changes
    LaunchedEffect(currentPage, zoomScale) {
        val e = docEntity ?: return@LaunchedEffect
        if (totalPages > 0) {
            container.workspaceRepo.updateReadingState(e.id, currentPage.coerceIn(0, totalPages - 1), zoomScale)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("reader_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = docEntity?.name ?: activeFile?.name ?: "PDF Reader",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (totalPages > 0) {
                            Text(
                                text = "Page ${currentPage + 1} of $totalPages · ${(zoomScale * 100).toInt()}%",
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showSearchBar = !showSearchBar }, modifier = Modifier.testTag("reader_search_btn")) {
                        Icon(Icons.Outlined.Search, contentDescription = "Search document")
                    }
                    IconButton(onClick = { showAnnotateToolbar = !showAnnotateToolbar }, modifier = Modifier.testTag("reader_annotate_btn")) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = "Markup & annotations",
                            tint = if (showAnnotateToolbar) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    if (formFields.isNotEmpty()) {
                        IconButton(onClick = { showFormDialog = true }, modifier = Modifier.testTag("reader_forms_btn")) {
                            Icon(Icons.Outlined.DynamicForm, contentDescription = "Fill PDF form fields", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    var moreOpen by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { moreOpen = true }) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = "More reader options")
                        }
                        DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(if (continuousScroll) "Single-Page Mode" else "Continuous Scroll") },
                                leadingIcon = { Icon(Icons.Outlined.ViewStream, null) },
                                onClick = { continuousScroll = !continuousScroll; moreOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text("Select & Copy Page Text") },
                                leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                                onClick = {
                                    moreOpen = false
                                    activeFile?.let { f ->
                                        scope.launch {
                                            val map = container.editFormEngine.extractText(f, "${currentPage + 1}", password)
                                            extractedPageText = map[currentPage].orEmpty().ifBlank { "No selectable text found on page ${currentPage + 1}. Try Offline OCR." }
                                            showCopyTextDialog = true
                                        }
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Table of Contents & Bookmarks") },
                                leadingIcon = { Icon(Icons.Outlined.Bookmarks, null) },
                                onClick = { showOutlineDialog = true; moreOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text("Rotate View 90°") },
                                leadingIcon = { Icon(Icons.Outlined.RotateRight, null) },
                                onClick = { viewRotation = (viewRotation + 90) % 360; moreOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text("Document Info") },
                                leadingIcon = { Icon(Icons.Outlined.Info, null) },
                                onClick = { showInfoDialog = true; moreOpen = false }
                            )
                            docEntity?.let { entity ->
                                DropdownMenuItem(
                                    text = { Text("Open in Full Edit PDF Studio") },
                                    leadingIcon = { Icon(Icons.Outlined.EditNote, null) },
                                    onClick = { moreOpen = false; onOpenEditor(entity) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Extract & Edit in Document Studio") },
                                    leadingIcon = { Icon(Icons.Outlined.Description, null) },
                                    onClick = {
                                        moreOpen = false
                                        continueInTool?.invoke(StudioToolTarget.DocumentStudio("RICH"), entity.id)
                                    }
                                )
                            }
                            activeFile?.let { f ->
                                DropdownMenuItem(
                                    text = { Text("Share PDF") },
                                    leadingIcon = { Icon(Icons.Outlined.Share, null) },
                                    onClick = {
                                        moreOpen = false
                                        runCatching {
                                            val shareIntent = container.workspaceRepo.createShareIntent(f, "application/pdf")
                                            context.startActivity(android.content.Intent.createChooser(shareIntent, "Share ${f.name}"))
                                        }.onFailure {
                                            Toast.makeText(context, it.message ?: "Unable to share PDF", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Print PDF") },
                                    leadingIcon = { Icon(Icons.Outlined.Print, null) },
                                    onClick = { moreOpen = false; container.workspaceRepo.printPdfFile(context, f) }
                                )
                            }
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (totalPages > 0) {
                Surface(
                    tonalElevation = 3.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.navigationBarsPadding()) {
                        if (showAnnotateToolbar) {
                            AnnotationToolbarRow(
                                activeTool = activeAnnotTool,
                                selectedColor = annotColor,
                                strokeWidth = annotStrokeWidth,
                                stampLabel = activeStampLabel,
                                canUndo = overlays.isNotEmpty(),
                                canRedo = redoStack.isNotEmpty(),
                                isSaving = isSaving,
                                onSelectTool = { activeAnnotTool = it },
                                onSelectColor = { annotColor = it },
                                onStrokeWidthChange = { annotStrokeWidth = it },
                                onStampLabelChange = { activeStampLabel = it },
                                onUndo = {
                                    overlays.lastOrNull()?.let { last ->
                                        overlays = overlays.dropLast(1)
                                        redoStack = redoStack + last
                                    }
                                },
                                onRedo = {
                                    redoStack.lastOrNull()?.let { item ->
                                        redoStack = redoStack.dropLast(1)
                                        overlays = overlays + item
                                    }
                                },
                                onSaveAnnotations = {
                                    val src = activeFile ?: return@AnnotationToolbarRow
                                    scope.launch {
                                        isSaving = true
                                        runCatching {
                                            val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_annotated", "pdf")
                                            container.editFormEngine.applyEditsAndAnnotations(src, staged, overlays, true, password)
                                            val validation = container.outputValidator.validateOutput(staged, src, password)
                                            StagedOutputResult(
                                                toolId = PdfToolId.READ_PDF.name,
                                                toolTitle = "Save Annotations",
                                                summary = "Embedded ${overlays.size} annotation(s) on a safe copy",
                                                stagedFiles = listOf(staged),
                                                primaryFile = staged,
                                                originalFile = src,
                                                sourceDocId = docEntity?.id,
                                                suggestedBaseName = "${src.nameWithoutExtension}_annotated",
                                                extension = "pdf",
                                                mimeType = "application/pdf",
                                                validation = validation,
                                                previewPassword = password
                                            )
                                        }.onSuccess { staged ->
                                            pendingReview = staged
                                        }.onFailure {
                                            Toast.makeText(context, it.message ?: "Save failed", Toast.LENGTH_LONG).show()
                                        }
                                        isSaving = false
                                    }
                                }
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { if (currentPage > 0) currentPage-- },
                                    enabled = currentPage > 0
                                ) { Icon(Icons.Outlined.NavigateBefore, contentDescription = "Previous page") }
                                Text("${currentPage + 1}/$totalPages", style = MonoLabelStyle)
                                IconButton(
                                    onClick = { if (currentPage < totalPages - 1) currentPage++ },
                                    enabled = currentPage < totalPages - 1
                                ) { Icon(Icons.Outlined.NavigateNext, contentDescription = "Next page") }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { zoomScale = (zoomScale - 0.25f).coerceAtLeast(0.75f) }) {
                                    Icon(Icons.Outlined.ZoomOut, contentDescription = "Zoom out")
                                }
                                IconButton(onClick = { zoomScale = (zoomScale + 0.25f).coerceAtMost(3f) }) {
                                    Icon(Icons.Outlined.ZoomIn, contentDescription = "Zoom in")
                                }
                                IconButton(onClick = { showThumbnails = !showThumbnails }) {
                                    Icon(Icons.Outlined.GridView, contentDescription = "Toggle page thumbnails")
                                }
                                IconButton(onClick = {
                                    val e = docEntity ?: return@IconButton
                                    scope.launch { bookmarkedPages = container.workspaceRepo.toggleBookmark(e, currentPage) }
                                }) {
                                    Icon(
                                        imageVector = if (currentPage in bookmarkedPages) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                                        contentDescription = "Bookmark current page",
                                        tint = if (currentPage in bookmarkedPages) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            if (docMetadata?.hasDigitalSignatures == true && showAnnotateToolbar) {
                SignedDocumentWarningBanner(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }

            // Search bar
            if (showSearchBar) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Search text in PDF…") },
                        singleLine = true
                    )
                    Button(onClick = {
                        val f = activeFile ?: return@Button
                        scope.launch {
                            searchResults = container.editFormEngine.searchInDocument(f, searchQuery, password)
                            if (searchResults.isNotEmpty()) currentPage = searchResults.first().first
                        }
                    }) { Text("Find") }
                }
                if (searchResults.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(searchResults) { (pIdx, snippet) ->
                            AssistChip(
                                onClick = { currentPage = pIdx },
                                label = { Text("p.${pIdx + 1}: ${snippet.take(28)}", maxLines = 1) }
                            )
                        }
                    }
                }
            }

            // Saved Output Action Banner
            savedOutputFile?.let { saved ->
                ToolResultActionCard(
                    title = "Saved Validated Copy",
                    summary = "Your changes were saved safely to a new PDF without altering the original.",
                    outputFile = saved,
                    workspaceRepo = container.workspaceRepo,
                    modifier = Modifier.padding(12.dp)
                )
            }

            // Thumbnail strip
            if (showThumbnails && activeFile != null && totalPages > 0) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(vertical = 8.dp, horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(totalPages) { idx ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .border(
                                    width = if (idx == currentPage) 2.dp else 1.dp,
                                    color = if (idx == currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { currentPage = idx }
                                .padding(4.dp)
                        ) {
                            PdfPageThumbnail(filePath = activeFile!!.absolutePath, pageIndex = idx, width = 54.dp, height = 74.dp, password = password)
                            Text("${idx + 1}", style = MonoLabelStyle)
                        }
                    }
                }
            }

            // Main PDF Viewport
            val file = activeFile
            when {
                file == null || !file.exists() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Select a PDF from your workspace to read.", style = MaterialTheme.typography.bodyLarge)
                    }
                }
                passwordRequired -> {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        ElevatedCard(modifier = Modifier.widthIn(max = 420.dp)) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                                Text("Password-Protected PDF", style = MaterialTheme.typography.titleLarge)
                                Text("Enter the document opening password to decrypt and read locally.", style = MaterialTheme.typography.bodySmall)
                                OutlinedTextField(
                                    value = password,
                                    onValueChange = { password = it },
                                    label = { Text("Password") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    isError = passwordError != null,
                                    supportingText = passwordError?.let { { Text(it) } },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    onClick = { loadPdf(file, password) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Unlock & Read") }
                            }
                        }
                    }
                }
                totalPages > 0 && continuousScroll -> {
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentPage)
                    LaunchedEffect(currentPage) {
                        if (currentPage in 0 until totalPages && listState.firstVisibleItemIndex != currentPage) {
                            listState.animateScrollToItem(currentPage)
                        }
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        items(totalPages) { idx ->
                            InteractivePdfPageCanvas(
                                file = file,
                                pageIndex = idx,
                                password = password,
                                zoomScale = zoomScale,
                                viewRotation = viewRotation,
                                activeAnnotTool = activeAnnotTool,
                                annotColor = annotColor,
                                annotStrokeWidth = annotStrokeWidth,
                                activeStampLabel = activeStampLabel,
                                pageOverlays = overlays.filter { it.pageIndex == idx },
                                onAddOverlay = { ov ->
                                    overlays = overlays + ov
                                    redoStack = emptyList()
                                },
                                onRequestTextEntry = { rx, ry ->
                                    currentPage = idx
                                    pendingNoteText = ""
                                    pendingTextBoxDialogPos = rx to ry
                                }
                            )
                        }
                    }
                }
                totalPages > 0 -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        InteractivePdfPageCanvas(
                            file = file,
                            pageIndex = currentPage,
                            password = password,
                            zoomScale = zoomScale,
                            viewRotation = viewRotation,
                            activeAnnotTool = activeAnnotTool,
                            annotColor = annotColor,
                            annotStrokeWidth = annotStrokeWidth,
                            activeStampLabel = activeStampLabel,
                            pageOverlays = overlays.filter { it.pageIndex == currentPage },
                            onAddOverlay = { ov ->
                                overlays = overlays + ov
                                redoStack = emptyList()
                            },
                            onRequestTextEntry = { rx, ry ->
                                pendingNoteText = ""
                                pendingTextBoxDialogPos = rx to ry
                            }
                        )
                    }
                }
            }
        }
    }

    // Text / Sticky Note placement dialog
    pendingTextBoxDialogPos?.let { (rx, ry) ->
        AlertDialog(
            onDismissRequest = { pendingTextBoxDialogPos = null },
            title = { Text(if (activeAnnotTool == AnnotationToolType.NOTE) "Add Sticky Note" else "Add Text Box") },
            text = {
                OutlinedTextField(
                    value = pendingNoteText,
                    onValueChange = { pendingNoteText = it },
                    label = { Text("Enter text") },
                    minLines = 2
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (pendingNoteText.isNotBlank()) {
                        overlays = overlays + PageAnnotationOverlay(
                            id = "ov_${System.nanoTime()}",
                            pageIndex = currentPage,
                            type = activeAnnotTool,
                            xRatio = rx,
                            yRatio = ry,
                            widthRatio = if (activeAnnotTool == AnnotationToolType.NOTE) 0.06f else 0.42f,
                            heightRatio = if (activeAnnotTool == AnnotationToolType.NOTE) 0.04f else 0.08f,
                            colorArgb = annotColor,
                            text = pendingNoteText
                        )
                        redoStack = emptyList()
                    }
                    pendingTextBoxDialogPos = null
                }) { Text("Place") }
            },
            dismissButton = { TextButton(onClick = { pendingTextBoxDialogPos = null }) { Text("Cancel") } }
        )
    }

    // Copyable Text Dialog
    if (showCopyTextDialog) {
        AlertDialog(
            onDismissRequest = { showCopyTextDialog = false },
            title = { Text("Page ${currentPage + 1} Selectable Text") },
            text = {
                Box(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(extractedPageText, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("PDF Text", extractedPageText))
                    Toast.makeText(context, "Copied page text to clipboard", Toast.LENGTH_SHORT).show()
                    showCopyTextDialog = false
                }) { Text("Copy All") }
            },
            dismissButton = { TextButton(onClick = { showCopyTextDialog = false }) { Text("Close") } }
        )
    }

    // TOC & Bookmarks Dialog
    if (showOutlineDialog) {
        AlertDialog(
            onDismissRequest = { showOutlineDialog = false },
            title = { Text("Contents & Bookmarks") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Bookmarks (${bookmarkedPages.size})", style = MaterialTheme.typography.titleSmall)
                    if (bookmarkedPages.isEmpty()) {
                        Text("No bookmarked pages yet. Tap the bookmark icon in the bottom bar.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        bookmarkedPages.sorted().forEach { p ->
                            TextButton(onClick = { currentPage = p; showOutlineDialog = false }) {
                                Text("Jump to Page ${p + 1}")
                            }
                        }
                    }
                    HorizontalDivider()
                    Text("Table of Contents (${outline.size})", style = MaterialTheme.typography.titleSmall)
                    if (outline.isEmpty()) {
                        Text("This PDF has no embedded outline bookmarks.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        outline.forEach { entry ->
                            TextButton(
                                onClick = { currentPage = entry.pageIndex.coerceIn(0, (totalPages - 1).coerceAtLeast(0)); showOutlineDialog = false },
                                modifier = Modifier.padding(start = (entry.depth * 12).dp)
                            ) {
                                Text("${entry.title} (p.${entry.pageIndex + 1})")
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showOutlineDialog = false }) { Text("Close") } }
        )
    }

    // Document Info Dialog
    if (showInfoDialog && docMetadata != null) {
        val m = docMetadata!!
        AlertDialog(
            onDismissRequest = { showInfoDialog = false },
            title = { Text("Document Information") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Title: ${m.title.ifBlank { "—" }}", style = MaterialTheme.typography.bodySmall)
                    Text("Author: ${m.author.ifBlank { "—" }}", style = MaterialTheme.typography.bodySmall)
                    Text("Version: ${m.pdfVersion}", style = MonoLabelStyle)
                    Text("Pages: ${m.pageCount} (${m.pageWidthPt.toInt()}×${m.pageHeightPt.toInt()} pt)", style = MonoLabelStyle)
                    Text("Size: ${PdfValidationAndIo.formatBytes(m.fileSizeBytes)}", style = MonoLabelStyle)
                    Text("Encrypted: ${if (m.isEncrypted) "Yes" else "No"} · Signatures: ${m.signatureCount}", style = MaterialTheme.typography.bodySmall)
                    Text("Form Fields: ${m.formFieldCount} · Annotations: ${m.annotationCount}", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                docEntity?.let { entity ->
                    Button(onClick = { showInfoDialog = false; onOpenTool(PdfToolId.DOCUMENT_INFO, entity.id) }) {
                        Text("Edit Metadata")
                    }
                }
            },
            dismissButton = { TextButton(onClick = { showInfoDialog = false }) { Text("Close") } }
        )
    }

    // Interactive Form Filling Dialog (Section 9)
    if (showFormDialog && activeFile != null) {
        var editableFields by remember(formFields) { mutableStateOf(formFields) }
        var flattenOnSave by remember { mutableStateOf(false) }
        var validationError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showFormDialog = false },
            title = { Text("Fill Interactive PDF Form (${editableFields.size})") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    validationError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    editableFields.forEachIndexed { idx, field ->
                        val type = FormFieldType.entries.firstOrNull { it.name == field.type } ?: FormFieldType.TEXT
                        when (type) {
                            FormFieldType.CHECKBOX -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = field.checked,
                                        onCheckedChange = { checked ->
                                            editableFields = editableFields.toMutableList().also {
                                                it[idx] = field.copy(checked = checked)
                                            }
                                        }
                                    )
                                    Text("${field.label}${if (field.required) " *" else ""}")
                                }
                            }
                            FormFieldType.DROPDOWN, FormFieldType.RADIO -> {
                                Column {
                                    Text("${field.label}${if (field.required) " *" else ""}", style = MaterialTheme.typography.labelMedium)
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(field.options.ifEmpty { listOf("Yes", "No") }) { opt ->
                                            FilterChip(
                                                selected = field.currentValue == opt,
                                                onClick = {
                                                    editableFields = editableFields.toMutableList().also {
                                                        it[idx] = field.copy(currentValue = opt)
                                                    }
                                                },
                                                label = { Text(opt) }
                                            )
                                        }
                                    }
                                }
                            }
                            else -> {
                                OutlinedTextField(
                                    value = field.currentValue,
                                    onValueChange = { v ->
                                        editableFields = editableFields.toMutableList().also {
                                            it[idx] = field.copy(currentValue = v)
                                        }
                                    },
                                    label = { Text("${field.label}${if (field.required) " *" else ""}") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = flattenOnSave, onCheckedChange = { flattenOnSave = it })
                        Text("Flatten completed form (lock fields permanently)", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val missing = editableFields.filter { f ->
                        f.required && (if (f.type == FormFieldType.CHECKBOX.name) !f.checked else f.currentValue.isBlank())
                    }
                    if (missing.isNotEmpty()) {
                        validationError = "Required field(s) missing: ${missing.joinToString { it.label }}"
                        return@Button
                    }
                    scope.launch {
                        runCatching {
                            val src = activeFile!!
                            val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_filled", "pdf")
                            container.editFormEngine.fillAndSaveForm(src, staged, editableFields, flattenOnSave, password)
                            val validation = container.outputValidator.validateOutput(staged, src, password)
                            StagedOutputResult(
                                toolId = "FORM_FILL",
                                toolTitle = "Fill PDF Form",
                                summary = "Saved ${editableFields.size} form field value(s)${if (flattenOnSave) " (flattened)" else ""}",
                                stagedFiles = listOf(staged),
                                primaryFile = staged,
                                originalFile = src,
                                sourceDocId = docEntity?.id,
                                suggestedBaseName = "${src.nameWithoutExtension}_filled",
                                extension = "pdf",
                                mimeType = "application/pdf",
                                validation = validation,
                                previewPassword = password
                            )
                        }.onSuccess { staged ->
                            showFormDialog = false
                            pendingReview = staged
                        }.onFailure {
                            validationError = it.message ?: "Failed to save form"
                        }
                    }
                }) { Text("Review & Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        editableFields = editableFields.map { it.copy(currentValue = "", checked = false) }
                        validationError = null
                    }) { Text("Reset") }
                    TextButton(onClick = { showFormDialog = false }) { Text("Cancel") }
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
                savedOutputFile = file
                overlays = emptyList()
                activeFile = file
                loadPdf(file, password)
                pendingReview = null
            }
        )
    }
}

@Composable
private fun InteractivePdfPageCanvas(
    file: File,
    pageIndex: Int,
    password: String,
    zoomScale: Float,
    viewRotation: Int,
    activeAnnotTool: AnnotationToolType,
    annotColor: Long,
    annotStrokeWidth: Float,
    activeStampLabel: String,
    pageOverlays: List<PageAnnotationOverlay>,
    onAddOverlay: (PageAnnotationOverlay) -> Unit,
    onRequestTextEntry: (Float, Float) -> Unit
) {
    var bitmap by remember(file.absolutePath, file.lastModified(), pageIndex) { mutableStateOf<Bitmap?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragCurrent by remember { mutableStateOf<Offset?>(null) }
    var freehandPts by remember { mutableStateOf<List<Offset>>(emptyList()) }

    LaunchedEffect(file.absolutePath, file.lastModified(), pageIndex, zoomScale) {
        val targetW = (840 * zoomScale.coerceAtMost(2.2f)).toInt()
        bitmap = PdfValidationAndIo.renderPageBitmap(file, pageIndex, targetWidthPx = targetW, password = password)
    }

    val bmp = bitmap
    val pageWidthDp = (340f * zoomScale).dp
    val aspect = if (bmp != null && bmp.width > 0) bmp.height.toFloat() / bmp.width else 1.414f
    val pageHeightDp = (340f * zoomScale * aspect).dp

    Box(
        modifier = Modifier
            .size(width = pageWidthDp, height = pageHeightDp)
            .rotate(viewRotation.toFloat())
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
            .onSizeChanged { canvasSize = it }
            .pointerInput(activeAnnotTool, annotColor, annotStrokeWidth, activeStampLabel) {
                if (activeAnnotTool == AnnotationToolType.NONE) return@pointerInput
                if (activeAnnotTool in setOf(AnnotationToolType.NOTE, AnnotationToolType.TEXT_BOX, AnnotationToolType.STAMP)) {
                    detectTapGestures { offset ->
                        val rx = (offset.x / canvasSize.width.coerceAtLeast(1)).coerceIn(0f, 0.9f)
                        val ry = (offset.y / canvasSize.height.coerceAtLeast(1)).coerceIn(0f, 0.9f)
                        if (activeAnnotTool == AnnotationToolType.STAMP) {
                            onAddOverlay(
                                PageAnnotationOverlay(
                                    id = "ov_${System.nanoTime()}",
                                    pageIndex = pageIndex,
                                    type = AnnotationToolType.STAMP,
                                    xRatio = rx,
                                    yRatio = ry,
                                    widthRatio = 0.28f,
                                    heightRatio = 0.06f,
                                    colorArgb = annotColor,
                                    stampLabel = activeStampLabel
                                )
                            )
                        } else {
                            onRequestTextEntry(rx, ry)
                        }
                    }
                } else {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragStart = offset
                            dragCurrent = offset
                            if (activeAnnotTool == AnnotationToolType.FREEHAND) freehandPts = listOf(offset)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            dragCurrent = change.position
                            if (activeAnnotTool == AnnotationToolType.FREEHAND) {
                                freehandPts = freehandPts + change.position
                            }
                        },
                        onDragEnd = {
                            val w = canvasSize.width.coerceAtLeast(1).toFloat()
                            val h = canvasSize.height.coerceAtLeast(1).toFloat()
                            if (activeAnnotTool == AnnotationToolType.FREEHAND && freehandPts.size >= 2) {
                                onAddOverlay(
                                    PageAnnotationOverlay(
                                        id = "ov_${System.nanoTime()}",
                                        pageIndex = pageIndex,
                                        type = AnnotationToolType.FREEHAND,
                                        xRatio = 0f,
                                        yRatio = 0f,
                                        widthRatio = 1f,
                                        heightRatio = 1f,
                                        colorArgb = annotColor,
                                        strokeWidthPt = annotStrokeWidth,
                                        points = freehandPts.map { (it.x / w) to (it.y / h) }
                                    )
                                )
                            } else if (dragStart != null && dragCurrent != null) {
                                val s = dragStart!!
                                val e = dragCurrent!!
                                val lx = minOf(s.x, e.x) / w
                                val ty = minOf(s.y, e.y) / h
                                val rw = (kotlin.math.abs(e.x - s.x) / w).coerceAtLeast(0.05f)
                                val rh = (kotlin.math.abs(e.y - s.y) / h).coerceAtLeast(0.025f)
                                onAddOverlay(
                                    PageAnnotationOverlay(
                                        id = "ov_${System.nanoTime()}",
                                        pageIndex = pageIndex,
                                        type = activeAnnotTool,
                                        xRatio = lx,
                                        yRatio = ty,
                                        widthRatio = rw,
                                        heightRatio = rh,
                                        colorArgb = annotColor,
                                        strokeWidthPt = annotStrokeWidth
                                    )
                                )
                            }
                            dragStart = null
                            dragCurrent = null
                            freehandPts = emptyList()
                        }
                    )
                }
            }
    ) {
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "PDF Page ${pageIndex + 1}",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }

        // Live annotation overlay canvas
        Canvas(modifier = Modifier.fillMaxSize()) {
            pageOverlays.forEach { ov ->
                val c = Color(ov.colorArgb)
                val x = ov.xRatio * size.width
                val y = ov.yRatio * size.height
                val w = ov.widthRatio * size.width
                val h = ov.heightRatio * size.height
                when (ov.type) {
                    AnnotationToolType.HIGHLIGHT -> drawRect(c.copy(alpha = 0.35f), Offset(x, y), Size(w, h))
                    AnnotationToolType.UNDERLINE -> drawLine(c, Offset(x, y + h), Offset(x + w, y + h), strokeWidth = 5f)
                    AnnotationToolType.STRIKETHROUGH -> drawLine(c, Offset(x, y + h / 2f), Offset(x + w, y + h / 2f), strokeWidth = 4f)
                    AnnotationToolType.RECTANGLE, AnnotationToolType.STAMP -> drawRect(c, Offset(x, y), Size(w, h), style = Stroke(width = 4f))
                    AnnotationToolType.CIRCLE -> drawOval(c, Offset(x, y), Size(w, h), style = Stroke(width = 4f))
                    AnnotationToolType.ARROW -> drawLine(c, Offset(x, y), Offset(x + w, y + h), strokeWidth = 5f)
                    AnnotationToolType.NOTE -> drawRect(Color(0xFFFDE047), Offset(x, y), Size(28f, 28f))
                    AnnotationToolType.TEXT_BOX -> drawRect(c.copy(alpha = 0.2f), Offset(x, y), Size(w, h))
                    AnnotationToolType.FREEHAND -> {
                        if (ov.points.size >= 2) {
                            val path = Path().apply {
                                moveTo(ov.points.first().first * size.width, ov.points.first().second * size.height)
                                ov.points.drop(1).forEach { lineTo(it.first * size.width, it.second * size.height) }
                            }
                            drawPath(path, c, style = Stroke(width = ov.strokeWidthPt * 2f, cap = StrokeCap.Round))
                        }
                    }
                    AnnotationToolType.NONE -> Unit
                }
            }
            // Active stroke preview
            if (freehandPts.size >= 2) {
                val p = Path().apply {
                    moveTo(freehandPts.first().x, freehandPts.first().y)
                    freehandPts.drop(1).forEach { lineTo(it.x, it.y) }
                }
                drawPath(p, Color(annotColor), style = Stroke(width = annotStrokeWidth * 2f, cap = StrokeCap.Round))
            } else if (dragStart != null && dragCurrent != null) {
                val s = dragStart!!
                val e = dragCurrent!!
                drawRect(
                    Color(annotColor).copy(alpha = 0.35f),
                    Offset(minOf(s.x, e.x), minOf(s.y, e.y)),
                    Size(kotlin.math.abs(e.x - s.x), kotlin.math.abs(e.y - s.y))
                )
            }
        }
    }
}

@Composable
private fun AnnotationToolbarRow(
    activeTool: AnnotationToolType,
    selectedColor: Long,
    strokeWidth: Float,
    stampLabel: String,
    canUndo: Boolean,
    canRedo: Boolean,
    isSaving: Boolean,
    onSelectTool: (AnnotationToolType) -> Unit,
    onSelectColor: (Long) -> Unit,
    onStrokeWidthChange: (Float) -> Unit,
    onStampLabelChange: (String) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSaveAnnotations: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(AnnotationToolType.entries) { tool ->
                FilterChip(
                    selected = activeTool == tool,
                    onClick = { onSelectTool(tool) },
                    label = { Text(tool.label) }
                )
            }
        }
        if (activeTool == AnnotationToolType.STAMP) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(listOf("APPROVED", "CONFIDENTIAL", "DRAFT", "REVIEWED", "VOID")) { s ->
                    FilterChip(selected = stampLabel == s, onClick = { onStampLabelChange(s) }, label = { Text(s) })
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ColorSwatchRow(selectedArgb = selectedColor, onSelect = onSelectColor)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onUndo, enabled = canUndo) { Icon(Icons.Outlined.Undo, "Undo annotation") }
                IconButton(onClick = onRedo, enabled = canRedo) { Icon(Icons.Outlined.Redo, "Redo annotation") }
                Button(
                    onClick = onSaveAnnotations,
                    enabled = canUndo && !isSaving,
                    modifier = Modifier.testTag("reader_save_annotations_btn")
                ) {
                    Text(if (isSaving) "Saving…" else "Save")
                }
            }
        }
    }
}
