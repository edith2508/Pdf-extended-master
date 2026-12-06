package com.example.ui.screens

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.AppContainer
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.AnnotationToolType
import com.example.domain.model.PageAnnotationOverlay
import com.example.domain.model.PdfToolId
import com.example.domain.model.StagedOutputResult
import com.example.engine.PdfValidationAndIo
import com.example.ui.components.ColorSwatchRow
import com.example.ui.components.DocumentSelectorCard
import com.example.ui.components.SignedDocumentWarningBanner
import com.example.ui.components.ToolResultActionCard
import com.example.ui.components.UniversalOutputReviewDialog
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    initialDocId: Long,
    initialFilePath: String,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedDoc by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var activeFile by remember { mutableStateOf<File?>(null) }
    var currentPage by remember { mutableIntStateOf(0) }
    var totalPages by remember { mutableIntStateOf(0) }
    var pageBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var extractedLines by remember { mutableStateOf<List<String>>(emptyList()) }

    var objects by remember { mutableStateOf<List<PageAnnotationOverlay>>(emptyList()) }
    var redoObjects by remember { mutableStateOf<List<PageAnnotationOverlay>>(emptyList()) }
    var selectedObjectId by remember { mutableStateOf<String?>(null) }

    // Text styling state for adding / replacing text
    var editorText by remember { mutableStateOf("") }
    var fontSize by remember { mutableFloatStateOf(14f) }
    var bold by remember { mutableStateOf(false) }
    var italic by remember { mutableStateOf(false) }
    var alignment by remember { mutableIntStateOf(0) } // 0=left,1=center,2=right
    var colorArgb by remember { mutableLongStateOf(0xFF16191DL) }
    var isRedactReplace by remember { mutableStateOf(false) }

    var editingObjectId by remember { mutableStateOf<String?>(null) }
    var showTextComposer by remember { mutableStateOf(false) }
    var showReplaceExistingDialog by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var savedFile by remember { mutableStateOf<File?>(null) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching { container.workspaceRepo.copyUriToTemp(uri, "jpg") }
                    .onSuccess { imgFile ->
                        val newObj = PageAnnotationOverlay(
                            id = "img_${System.nanoTime()}",
                            pageIndex = currentPage,
                            type = AnnotationToolType.TEXT_BOX,
                            xRatio = 0.25f,
                            yRatio = 0.25f,
                            widthRatio = 0.36f,
                            heightRatio = 0.22f,
                            colorArgb = 0xFF16191DL,
                            imagePath = imgFile.absolutePath,
                            text = "Image: ${imgFile.name}"
                        )
                        objects = objects + newObj
                        selectedObjectId = newObj.id
                        redoObjects = emptyList()
                    }
            }
        }
    }

    LaunchedEffect(initialDocId, initialFilePath) {
        val doc = when {
            initialDocId > 0 -> container.workspaceRepo.getDocumentById(initialDocId)
            initialFilePath.isBlank() -> container.sessionManager.state.value.activeDocument
                ?.takeIf { it.filePath.endsWith(".pdf", true) && File(it.filePath).exists() }
            else -> null
        }
        selectedDoc = doc
        val f = when {
            doc != null -> File(doc.filePath)
            initialFilePath.isNotBlank() -> File(initialFilePath)
            else -> null
        }
        activeFile = f
    }

    LaunchedEffect(activeFile, currentPage) {
        val f = activeFile ?: return@LaunchedEffect
        if (f.exists()) {
            val info = runCatching { container.editFormEngine.readDocumentInfo(f) }.getOrNull()
            totalPages = info?.pageCount ?: 0
            if (totalPages > 0) {
                pageBitmap = PdfValidationAndIo.renderPageBitmap(f, currentPage.coerceIn(0, totalPages - 1), 900)
                val map = runCatching { container.editFormEngine.extractText(f, "${currentPage + 1}") }.getOrDefault(emptyMap())
                extractedLines = map[currentPage]?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            }
        }
    }

    val selectedObj = objects.firstOrNull { it.id == selectedObjectId }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("editor_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text("Edit PDF Studio", style = MaterialTheme.typography.titleLarge)
                        Text(
                            activeFile?.name ?: "Choose a PDF to edit",
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            objects.lastOrNull()?.let { last ->
                                objects = objects.dropLast(1)
                                redoObjects = redoObjects + last
                            }
                        },
                        enabled = objects.isNotEmpty()
                    ) { Icon(Icons.Outlined.Undo, "Undo") }
                    IconButton(
                        onClick = {
                            redoObjects.lastOrNull()?.let { item ->
                                redoObjects = redoObjects.dropLast(1)
                                objects = objects + item
                            }
                        },
                        enabled = redoObjects.isNotEmpty()
                    ) { Icon(Icons.Outlined.Redo, "Redo") }
                    Button(
                        onClick = {
                            val src = activeFile ?: return@Button
                            scope.launch {
                                isSaving = true
                                runCatching {
                                    val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_edited", "pdf")
                                    container.editFormEngine.applyEditsAndAnnotations(src, staged, objects, saveAsNativeAnnotations = false)
                                    val validation = container.outputValidator.validateOutput(staged, src)
                                    StagedOutputResult(
                                        toolId = PdfToolId.EDIT_PDF.name,
                                        toolTitle = "Edit PDF",
                                        summary = "Applied ${objects.size} edit object(s) on a safe copy",
                                        stagedFiles = listOf(staged),
                                        primaryFile = staged,
                                        originalFile = src,
                                        sourceDocId = selectedDoc?.id,
                                        suggestedBaseName = "${src.nameWithoutExtension}_edited",
                                        extension = "pdf",
                                        mimeType = "application/pdf",
                                        validation = validation
                                    )
                                }.onSuccess { staged ->
                                    pendingReview = staged
                                }.onFailure {
                                    Toast.makeText(context, it.message ?: "Edit save failed", Toast.LENGTH_LONG).show()
                                }
                                isSaving = false
                            }
                        },
                        enabled = activeFile != null && objects.isNotEmpty() && !isSaving,
                        modifier = Modifier.padding(end = 8.dp).testTag("editor_save_btn")
                    ) {
                        Text(if (isSaving) "Staging…" else "Review & Save")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            DocumentSelectorCard(
                title = "Document to Edit",
                selectedDoc = selectedDoc,
                workspaceDocs = workspaceDocs,
                workspaceRepo = container.workspaceRepo,
                onSelectWorkspaceDoc = { selectedDoc = it; activeFile = File(it.filePath); currentPage = 0; objects = emptyList() },
                onImportedFile = { selectedDoc = it; activeFile = File(it.filePath); currentPage = 0; objects = emptyList() }
            )

            if (selectedDoc?.isSigned == true) {
                SignedDocumentWarningBanner()
            }

            // Honest editing-mode distinction banner (Requirement 8)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "PDF Editing Method: Add new text blocks, images, and shapes directly into the page content stream, or use 'Replace Existing Text' to cleanly mask & overwrite extracted text lines while preserving your original file untouched.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }

            savedFile?.let { out ->
                ToolResultActionCard(
                    title = "Edited PDF Validated",
                    summary = "Saved safely as a new copy with all ${objects.size} edit objects embedded.",
                    outputFile = out,
                    workspaceRepo = container.workspaceRepo,
                    onOpenInReader = onOpenReader
                )
            }

            if (activeFile != null && totalPages > 0) {
                // Quick insert actions
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilledTonalButton(
                            onClick = { editingObjectId = null; isRedactReplace = false; editorText = ""; showTextComposer = true },
                            modifier = Modifier.testTag("editor_add_text_btn")
                        ) {
                            Icon(Icons.Outlined.Title, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Add Text")
                        }
                    }
                    item {
                        FilledTonalButton(
                            onClick = { showReplaceExistingDialog = true },
                            modifier = Modifier.testTag("editor_replace_text_btn")
                        ) {
                            Icon(Icons.Outlined.FindReplace, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Replace Text (${extractedLines.size})")
                        }
                    }
                    item {
                        FilledTonalButton(
                            onClick = {
                                imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            modifier = Modifier.testTag("editor_add_image_btn")
                        ) {
                            Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Add Image")
                        }
                    }
                    item {
                        OutlinedButton(onClick = {
                            val obj = PageAnnotationOverlay(
                                id = "rect_${System.nanoTime()}", pageIndex = currentPage,
                                type = AnnotationToolType.RECTANGLE, xRatio = 0.2f, yRatio = 0.3f,
                                widthRatio = 0.35f, heightRatio = 0.14f, colorArgb = colorArgb, strokeWidthPt = 2.5f
                            )
                            objects = objects + obj; selectedObjectId = obj.id
                        }) { Text("+ Box") }
                    }
                    item {
                        OutlinedButton(onClick = {
                            val obj = PageAnnotationOverlay(
                                id = "circle_${System.nanoTime()}", pageIndex = currentPage,
                                type = AnnotationToolType.CIRCLE, xRatio = 0.3f, yRatio = 0.35f,
                                widthRatio = 0.22f, heightRatio = 0.16f, colorArgb = colorArgb, strokeWidthPt = 2.5f
                            )
                            objects = objects + obj; selectedObjectId = obj.id
                        }) { Text("+ Circle") }
                    }
                    item {
                        OutlinedButton(onClick = {
                            val obj = PageAnnotationOverlay(
                                id = "arrow_${System.nanoTime()}", pageIndex = currentPage,
                                type = AnnotationToolType.ARROW, xRatio = 0.2f, yRatio = 0.4f,
                                widthRatio = 0.30f, heightRatio = 0.10f, colorArgb = colorArgb, strokeWidthPt = 2.5f
                            )
                            objects = objects + obj; selectedObjectId = obj.id
                        }) { Text("+ Arrow") }
                    }
                }

                // Page switcher
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Page ${currentPage + 1} of $totalPages", style = MonoLabelStyle)
                    Row {
                        IconButton(onClick = { if (currentPage > 0) currentPage-- }, enabled = currentPage > 0) {
                            Icon(Icons.Outlined.NavigateBefore, "Previous page")
                        }
                        IconButton(onClick = { if (currentPage < totalPages - 1) currentPage++ }, enabled = currentPage < totalPages - 1) {
                            Icon(Icons.Outlined.NavigateNext, "Next page")
                        }
                    }
                }

                // Visual Page Preview with placed objects
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                ) {
                    pageBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Editable PDF page preview",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        objects.filter { it.pageIndex == currentPage }.forEach { ov ->
                            val x = ov.xRatio * size.width
                            val y = ov.yRatio * size.height
                            val w = ov.widthRatio * size.width
                            val h = ov.heightRatio * size.height
                            val isSel = ov.id == selectedObjectId
                            val c = Color(ov.colorArgb)
                            if (ov.isRedactionReplace) {
                                drawRect(Color.White.copy(alpha = 0.92f), Offset(x, y), Size(w, h))
                            }
                            when (ov.type) {
                                AnnotationToolType.CIRCLE -> drawOval(c, Offset(x, y), Size(w, h), style = Stroke(4f))
                                AnnotationToolType.ARROW -> drawLine(c, Offset(x, y), Offset(x + w, y + h), strokeWidth = 5f)
                                else -> drawRect(
                                    color = if (isSel) Color(0xFFC63226) else c,
                                    topLeft = Offset(x, y),
                                    size = Size(w, h),
                                    style = Stroke(width = if (isSel) 5f else 3f)
                                )
                            }
                        }
                    }
                }

                // Placed objects inspector: select, reposition, resize, delete!
                val pageObjs = objects.filter { it.pageIndex == currentPage }
                if (pageObjs.isNotEmpty()) {
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Inserted Page Objects (${pageObjs.size})", style = MaterialTheme.typography.titleSmall)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(pageObjs, key = { it.id }) { obj ->
                                    FilterChip(
                                        selected = obj.id == selectedObjectId,
                                        onClick = { selectedObjectId = obj.id },
                                        label = {
                                            Text(
                                                when {
                                                    obj.imagePath != null -> "Image"
                                                    obj.text.isNotBlank() -> obj.text.take(16)
                                                    else -> obj.type.label
                                                }
                                            )
                                        }
                                    )
                                }
                            }
                            selectedObj?.let { sel ->
                                Text("Position X: ${(sel.xRatio * 100).toInt()}%  ·  Y: ${(sel.yRatio * 100).toInt()}%", style = MonoLabelStyle)
                                Slider(
                                    value = sel.xRatio,
                                    onValueChange = { nx -> objects = objects.map { if (it.id == sel.id) it.copy(xRatio = nx) else it } },
                                    valueRange = 0.02f..0.85f
                                )
                                Slider(
                                    value = sel.yRatio,
                                    onValueChange = { ny -> objects = objects.map { if (it.id == sel.id) it.copy(yRatio = ny) else it } },
                                    valueRange = 0.02f..0.88f
                                )
                                Text("Size W: ${(sel.widthRatio * 100).toInt()}%  ·  H: ${(sel.heightRatio * 100).toInt()}%", style = MonoLabelStyle)
                                Slider(
                                    value = sel.widthRatio,
                                    onValueChange = { nw -> objects = objects.map { if (it.id == sel.id) it.copy(widthRatio = nw) else it } },
                                    valueRange = 0.08f..0.90f
                                )
                                Slider(
                                    value = sel.heightRatio,
                                    onValueChange = { nh -> objects = objects.map { if (it.id == sel.id) it.copy(heightRatio = nh) else it } },
                                    valueRange = 0.04f..0.60f
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (sel.imagePath == null && sel.type == AnnotationToolType.TEXT_BOX) {
                                        FilledTonalButton(
                                            onClick = {
                                                editingObjectId = sel.id
                                                editorText = sel.text
                                                fontSize = sel.fontSizePt
                                                bold = sel.bold
                                                italic = sel.italic
                                                alignment = sel.alignment
                                                colorArgb = sel.colorArgb
                                                isRedactReplace = sel.isRedactionReplace
                                                showTextComposer = true
                                            }
                                        ) {
                                            Icon(Icons.Outlined.Edit, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Edit Text")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            objects = objects.filterNot { it.id == sel.id }
                                            selectedObjectId = null
                                        }
                                    ) {
                                        Icon(Icons.Outlined.Delete, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Delete Object")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Add / Replace Text Composer Dialog
    if (showTextComposer) {
        AlertDialog(
            onDismissRequest = { showTextComposer = false },
            title = { Text(if (isRedactReplace) "Replace Text Block" else "Add Formatted Text") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = editorText,
                        onValueChange = { editorText = it },
                        label = { Text("Text content") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Font Size: ${fontSize.toInt()} pt", style = MonoLabelStyle)
                    Slider(value = fontSize, onValueChange = { fontSize = it }, valueRange = 8f..36f)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = bold, onClick = { bold = !bold }, label = { Text("Bold", fontWeight = FontWeight.Bold) })
                        FilterChip(selected = italic, onClick = { italic = !italic }, label = { Text("Italic") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = alignment == 0, onClick = { alignment = 0 }, label = { Text("Left") })
                        FilterChip(selected = alignment == 1, onClick = { alignment = 1 }, label = { Text("Center") })
                        FilterChip(selected = alignment == 2, onClick = { alignment = 2 }, label = { Text("Right") })
                    }
                    ColorSwatchRow(selectedArgb = colorArgb, onSelect = { colorArgb = it })
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (editorText.isNotBlank()) {
                        val editId = editingObjectId
                        if (editId != null) {
                            objects = objects.map {
                                if (it.id == editId) it.copy(
                                    text = editorText,
                                    fontSizePt = fontSize,
                                    bold = bold,
                                    italic = italic,
                                    alignment = alignment,
                                    colorArgb = colorArgb,
                                    isRedactionReplace = isRedactReplace
                                ) else it
                            }
                        } else {
                            val obj = PageAnnotationOverlay(
                                id = "txt_${System.nanoTime()}",
                                pageIndex = currentPage,
                                type = AnnotationToolType.TEXT_BOX,
                                xRatio = 0.12f,
                                yRatio = 0.18f + (objects.size % 6) * 0.09f,
                                widthRatio = 0.72f,
                                heightRatio = 0.07f,
                                colorArgb = colorArgb,
                                text = editorText,
                                fontSizePt = fontSize,
                                bold = bold,
                                italic = italic,
                                alignment = alignment,
                                isRedactionReplace = isRedactReplace
                            )
                            objects = objects + obj
                            selectedObjectId = obj.id
                            redoObjects = emptyList()
                        }
                    }
                    editingObjectId = null
                    showTextComposer = false
                }) { Text(if (editingObjectId != null) "Update Text" else "Place on Page") }
            },
            dismissButton = { TextButton(onClick = { editingObjectId = null; showTextComposer = false }) { Text("Cancel") } }
        )
    }

    // Existing Page Text Line Picker for Redact & Replace
    if (showReplaceExistingDialog) {
        AlertDialog(
            onDismissRequest = { showReplaceExistingDialog = false },
            title = { Text("Extracted Page Text Lines") },
            text = {
                if (extractedLines.isEmpty()) {
                    Text("No selectable text lines detected on page ${currentPage + 1}. You can still add new text overlays.")
                } else {
                    Column(
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("Tap a line to edit & replace it with a clean white-backed replacement block:", style = MaterialTheme.typography.bodySmall)
                        extractedLines.take(25).forEach { line ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    editorText = line
                                    isRedactReplace = true
                                    showReplaceExistingDialog = false
                                    showTextComposer = true
                                }
                            ) {
                                Text(line, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showReplaceExistingDialog = false }) { Text("Close") } }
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
                savedFile = file
                pendingReview = null
                onOpenReader(file)
            }
        )
    }
}
