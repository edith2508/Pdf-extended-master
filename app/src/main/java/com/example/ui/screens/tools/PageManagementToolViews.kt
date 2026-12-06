package com.example.ui.screens.tools

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.AppContainer
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.BlankClassification
import com.example.domain.model.BlankPageAnalysis
import com.example.domain.model.PdfToolId
import com.example.engine.MergeSourceSpec
import com.example.engine.PdfValidationAndIo
import com.example.engine.SplitMode
import com.example.ui.components.LocalToolWorkspaceHost
import com.example.ui.components.PdfPageThumbnail
import com.example.ui.components.StudioProcessingBanner
import com.example.ui.components.StudioTonalPanel
import com.example.ui.components.ToolResultActionCard
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun MergePdfToolView(
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var sources by remember { mutableStateOf<List<MergeSourceSpec>>(emptyList()) }
    var outputName by remember { mutableStateOf("") }
    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var fallbackFile by remember { mutableStateOf<File?>(null) }

    val multiPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        scope.launch {
            val added = uris.mapNotNull { uri ->
                container.workspaceRepo.importUriToWorkspace(uri, sourceTool = "MERGE_INPUT").getOrNull()
                    ?.let { MergeSourceSpec(it.filePath, it.name, "all") }
            }
            sources = sources + added
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioTonalPanel {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("PDFs to Merge (${sources.size})", style = MaterialTheme.typography.titleSmall)
                Button(onClick = { multiPicker.launch(arrayOf("application/pdf")) }) {
                    Icon(Icons.Outlined.UploadFile, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pick PDFs")
                }
            }
            if (workspaceDocs.isNotEmpty()) {
                Text("Quick-add from local library:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(workspaceDocs.filter { it.filePath.endsWith(".pdf", true) }.take(10), key = { it.id }) { d ->
                        AssistChip(
                            onClick = { sources = sources + MergeSourceSpec(d.filePath, d.name, "all") },
                            label = { Text("+ ${d.name.take(20)}") }
                        )
                    }
                }
            }
            sources.forEachIndexed { idx, spec ->
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${idx + 1}. ${spec.fileName}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            if (idx > 0) {
                                IconButton(onClick = {
                                    val m = sources.toMutableList()
                                    val t = m[idx]; m[idx] = m[idx - 1]; m[idx - 1] = t
                                    sources = m
                                }) { Icon(Icons.Outlined.ArrowUpward, "Move up") }
                            }
                            IconButton(onClick = { sources = sources.filterIndexed { i, _ -> i != idx } }) {
                                Icon(Icons.Outlined.Close, "Remove")
                            }
                        }
                        OutlinedTextField(
                            value = spec.pageSelectionSpec,
                            onValueChange = { v -> sources = sources.mapIndexed { i, it -> if (i == idx) it.copy(pageSelectionSpec = v) else it } },
                            label = { Text("Pages (all or e.g. 1-3, 5)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            OutlinedTextField(
                value = outputName,
                onValueChange = { outputName = it },
                label = { Text("Suggested Output PDF Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (isRunning) StudioProcessingBanner("Merging ${sources.size} PDFs…", progress = progress)

        Button(
            onClick = {
                scope.launch {
                    isRunning = true
                    progress = 0f
                    runCatching {
                        val base = outputName.ifBlank { "Merged_${sources.size}_PDFs" }
                        val staged = container.sessionManager.createStagedFile(base, "pdf")
                        container.pageEngine.mergePdfs(sources, staged) { progress = it }
                        staged to base
                    }.onSuccess { (staged, base) ->
                        if (host != null) {
                            host.stageAndPresent(
                                toolId = PdfToolId.MERGE_PDF.name,
                                toolTitle = "Merge PDF",
                                summary = "Combined ${sources.size} PDFs preserving page sizes",
                                stagedFiles = listOf(staged),
                                suggestedBaseName = base
                            )
                        } else {
                            fallbackFile = staged
                        }
                    }.onFailure { Toast.makeText(context, it.message ?: "Merge failed", Toast.LENGTH_LONG).show() }
                    isRunning = false
                }
            },
            enabled = sources.size >= 2 && !isRunning,
            modifier = Modifier.fillMaxWidth().testTag("merge_execute_btn")
        ) {
            Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (isRunning) "Merging…" else "Merge & Review PDF")
        }

        fallbackFile?.let { f ->
            ToolResultActionCard("Merged PDF Validated", "Combined cleanly preserving page sizes.", f, workspaceRepo = container.workspaceRepo, onOpenInReader = onOpenReader)
        }
    }
}

@Composable
fun SplitPdfToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var mode by remember { mutableStateOf(SplitMode.BY_RANGES) }
    var rangeSpec by remember { mutableStateOf("") }
    var countText by remember { mutableStateOf("2") }
    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var fallbackOutputs by remember { mutableStateOf<List<File>>(emptyList()) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioTonalPanel {
            Text("Split Strategy", style = MaterialTheme.typography.titleSmall)
            SplitMode.entries.forEach { sm ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { mode = sm }) {
                    RadioButton(selected = mode == sm, onClick = { mode = sm })
                    Text(sm.label, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (mode == SplitMode.BY_RANGES || mode == SplitMode.SELECTED_PAGES) {
                OutlinedTextField(
                    value = rangeSpec,
                    onValueChange = { rangeSpec = it },
                    label = { Text("Page Spec (e.g., 1-2, 3-5)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            } else if (mode == SplitMode.EQUAL_GROUPS || mode == SplitMode.FIXED_INTERVAL) {
                OutlinedTextField(
                    value = countText,
                    onValueChange = { countText = it },
                    label = { Text(if (mode == SplitMode.EQUAL_GROUPS) "Number of Groups" else "Pages per Interval") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }
        }

        if (isRunning) StudioProcessingBanner("Splitting PDF safely…", progress = progress)

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isRunning = true
                    progress = 0f
                    runCatching {
                        val src = File(doc.filePath)
                        val base = src.nameWithoutExtension
                        container.pageEngine.splitPdf(
                            sourceFile = src,
                            outputFileProvider = { label -> container.sessionManager.createStagedFile("${base}_$label", "pdf") },
                            mode = mode,
                            rangeSpec = rangeSpec,
                            groupOrIntervalCount = countText.toIntOrNull() ?: 2,
                            onProgress = { progress = it }
                        )
                    }.onSuccess { parts ->
                        if (host != null && parts.isNotEmpty()) {
                            host.stageAndPresent(
                                toolId = PdfToolId.SPLIT_PDF.name,
                                toolTitle = "Split PDF",
                                summary = "Created ${parts.size} validated split PDF part(s)",
                                stagedFiles = parts,
                                originalFile = File(doc.filePath),
                                sourceDocId = doc.id,
                                suggestedBaseName = "${File(doc.filePath).nameWithoutExtension}_split"
                            )
                        } else {
                            fallbackOutputs = parts
                        }
                    }.onFailure { Toast.makeText(context, it.message ?: "Split failed", Toast.LENGTH_LONG).show() }
                    isRunning = false
                }
            },
            enabled = selectedDoc != null && !isRunning,
            modifier = Modifier.fillMaxWidth().testTag("split_execute_btn")
        ) {
            Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (isRunning) "Splitting…" else "Split & Review Outputs")
        }

        fallbackOutputs.forEach { f ->
            ToolResultActionCard(f.name, "Validated split output.", f, workspaceRepo = container.workspaceRepo, onOpenInReader = onOpenReader)
        }
    }
}

@Composable
fun VisualPageOperationsToolView(
    toolId: PdfToolId, // DELETE_PAGES, REORDER_PAGES, EXTRACT_PAGES, ROTATE_PAGES
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val total = selectedDoc?.pageCount ?: 0

    var pageOrder by remember(selectedDoc?.filePath, total) { mutableStateOf((0 until total).toList()) }
    var undoOrderStack by remember { mutableStateOf<List<List<Int>>>(emptyList()) }
    var redoOrderStack by remember { mutableStateOf<List<List<Int>>>(emptyList()) }
    var selectedPages by remember(selectedDoc?.filePath) { mutableStateOf<Set<Int>>(emptySet()) }
    var rotations by remember(selectedDoc?.filePath) { mutableStateOf<Map<Int, Int>>(emptyMap()) }
    var extractSpec by remember { mutableStateOf("1") }
    var confirmDeleteDialog by remember { mutableStateOf(false) }
    var isRunning by remember { mutableStateOf(false) }
    var fallbackFile by remember { mutableStateOf<File?>(null) }

    fun pushOrder(next: List<Int>) {
        undoOrderStack = undoOrderStack + listOf(pageOrder)
        redoOrderStack = emptyList()
        pageOrder = next
    }

    fun executeAction() {
        val doc = selectedDoc ?: return
        val src = File(doc.filePath)
        scope.launch {
            isRunning = true
            runCatching {
                val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_${toolId.name.lowercase()}", "pdf")
                when (toolId) {
                    PdfToolId.DELETE_PAGES -> container.pageEngine.deletePages(src, staged, selectedPages)
                    PdfToolId.REORDER_PAGES -> container.pageEngine.reorderPages(src, staged, pageOrder)
                    PdfToolId.EXTRACT_PAGES -> {
                        val spec = if (selectedPages.isNotEmpty()) selectedPages.sorted().joinToString(",") { "${it + 1}" } else extractSpec
                        container.pageEngine.extractPages(src, staged, spec)
                    }
                    PdfToolId.ROTATE_PAGES -> container.pageEngine.rotatePages(src, staged, rotations)
                    else -> error("Unsupported operation")
                }
                staged
            }.onSuccess { staged ->
                if (host != null) {
                    host.stageAndPresent(
                        toolId = toolId.name,
                        toolTitle = toolId.title,
                        summary = "${toolId.title} completed on a safe new copy (original untouched)",
                        stagedFiles = listOf(staged),
                        originalFile = src,
                        sourceDocId = doc.id,
                        suggestedBaseName = "${src.nameWithoutExtension}_${toolId.name.lowercase()}",
                        isDestructive = toolId == PdfToolId.DELETE_PAGES
                    )
                } else {
                    fallbackFile = staged
                }
            }.onFailure { Toast.makeText(context, it.message ?: "Operation failed", Toast.LENGTH_LONG).show() }
            isRunning = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (selectedDoc != null && total > 0) {
            if (toolId == PdfToolId.REORDER_PAGES) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            undoOrderStack.lastOrNull()?.let { prev ->
                                redoOrderStack = redoOrderStack + listOf(pageOrder)
                                undoOrderStack = undoOrderStack.dropLast(1)
                                pageOrder = prev
                            }
                        },
                        enabled = undoOrderStack.isNotEmpty()
                    ) { Text("Undo") }
                    OutlinedButton(
                        onClick = {
                            redoOrderStack.lastOrNull()?.let { nxt ->
                                undoOrderStack = undoOrderStack + listOf(pageOrder)
                                redoOrderStack = redoOrderStack.dropLast(1)
                                pageOrder = nxt
                            }
                        },
                        enabled = redoOrderStack.isNotEmpty()
                    ) { Text("Redo") }
                    OutlinedButton(onClick = { pushOrder(pageOrder.reversed()) }) { Text("Reverse All") }
                }
            }

            if (toolId == PdfToolId.ROTATE_PAGES) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(90, 180, 270).forEach { deg ->
                        FilledTonalButton(onClick = {
                            val targets = if (selectedPages.isEmpty()) (0 until total).toSet() else selectedPages
                            val next = rotations.toMutableMap()
                            targets.forEach { p -> next[p] = ((next[p] ?: 0) + deg) % 360 }
                            rotations = next
                        }) { Text("All +${deg}°") }
                    }
                }
            }

            if (toolId == PdfToolId.EXTRACT_PAGES) {
                OutlinedTextField(
                    value = extractSpec,
                    onValueChange = { extractSpec = it },
                    label = { Text("Or enter page range (e.g., 1-3, 5)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                pageOrder.chunked(3).forEach { rowPages ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowPages.forEach { pIdx ->
                            val isSel = pIdx in selectedPages
                            val rot = rotations[pIdx] ?: 0
                            val posInOrder = pageOrder.indexOf(pIdx)
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        selectedPages = if (isSel) selectedPages - pIdx else selectedPages + pIdx
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSel) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                else MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(
                                    if (isSel) 2.dp else 1.dp,
                                    if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    PdfPageThumbnail(
                                        filePath = selectedDoc.filePath,
                                        pageIndex = pIdx,
                                        width = 72.dp,
                                        height = 96.dp,
                                        modifier = Modifier.rotate(rot.toFloat())
                                    )
                                    Text(
                                        text = "P.${pIdx + 1}" + if (rot != 0) " (${rot}°)" else "",
                                        style = MonoLabelStyle
                                    )
                                    if (toolId == PdfToolId.REORDER_PAGES) {
                                        Row {
                                            IconButton(
                                                onClick = {
                                                    if (posInOrder > 0) {
                                                        val m = pageOrder.toMutableList()
                                                        val t = m[posInOrder]; m[posInOrder] = m[posInOrder - 1]; m[posInOrder - 1] = t
                                                        pushOrder(m)
                                                    }
                                                },
                                                modifier = Modifier.size(30.dp)
                                            ) { Icon(Icons.Outlined.ChevronLeft, "Move earlier", Modifier.size(18.dp)) }
                                            IconButton(
                                                onClick = {
                                                    if (posInOrder < pageOrder.lastIndex) {
                                                        val m = pageOrder.toMutableList()
                                                        val t = m[posInOrder]; m[posInOrder] = m[posInOrder + 1]; m[posInOrder + 1] = t
                                                        pushOrder(m)
                                                    }
                                                },
                                                modifier = Modifier.size(30.dp)
                                            ) { Icon(Icons.Outlined.ChevronRight, "Move later", Modifier.size(18.dp)) }
                                        }
                                    }
                                    if (toolId == PdfToolId.ROTATE_PAGES) {
                                        TextButton(
                                            onClick = {
                                                val next = rotations.toMutableMap()
                                                next[pIdx] = ((next[pIdx] ?: 0) + 90) % 360
                                                rotations = next
                                            }
                                        ) { Text("+90°") }
                                    }
                                }
                            }
                        }
                        repeat(3 - rowPages.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            if (isRunning) StudioProcessingBanner("Applying ${toolId.title}…")

            Button(
                onClick = {
                    if (toolId == PdfToolId.DELETE_PAGES) confirmDeleteDialog = true else executeAction()
                },
                enabled = !isRunning && when (toolId) {
                    PdfToolId.DELETE_PAGES -> selectedPages.isNotEmpty() && selectedPages.size < total
                    PdfToolId.ROTATE_PAGES -> rotations.values.any { it % 360 != 0 }
                    else -> true
                },
                modifier = Modifier.fillMaxWidth().testTag("page_op_execute_btn")
            ) {
                Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    when (toolId) {
                        PdfToolId.DELETE_PAGES -> "Delete ${selectedPages.size} Page(s) & Review"
                        PdfToolId.REORDER_PAGES -> "Reorder & Review PDF"
                        PdfToolId.EXTRACT_PAGES -> "Extract & Review Pages"
                        else -> "Rotate & Review PDF"
                    }
                )
            }
        }

        fallbackFile?.let { f ->
            ToolResultActionCard("${toolId.title} Complete", "Saved cleanly without altering original file.", f, workspaceRepo = container.workspaceRepo, onOpenInReader = onOpenReader)
        }
    }

    if (confirmDeleteDialog) {
        AlertDialog(
            onDismissRequest = { confirmDeleteDialog = false },
            title = { Text("Confirm Page Deletion") },
            text = { Text("Remove ${selectedPages.size} page(s) and generate a new ${total - selectedPages.size}-page PDF for review? Your original document will remain unchanged.") },
            confirmButton = {
                Button(onClick = { confirmDeleteDialog = false; executeAction() }) { Text("Generate & Review") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun CropPdfToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    var leftInset by remember { mutableFloatStateOf(0.06f) }
    var topInset by remember { mutableFloatStateOf(0.06f) }
    var rightInset by remember { mutableFloatStateOf(0.06f) }
    var bottomInset by remember { mutableFloatStateOf(0.06f) }
    var pageSpec by remember { mutableStateOf("all") }
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }
    var isRunning by remember { mutableStateOf(false) }
    var fallbackFile by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(selectedDoc?.filePath) {
        val doc = selectedDoc ?: return@LaunchedEffect
        previewBmp = PdfValidationAndIo.renderPageBitmap(File(doc.filePath), 0, 720)
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)) {
            Text(
                "Non-Destructive CropBox: Updates the visible PDF page CropBox while keeping underlying page objects intact and saving to a new copy.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        previewBmp?.takeIf { !it.isRecycled }?.let { bmp ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            ) {
                Image(bitmap = bmp.asImageBitmap(), contentDescription = "Crop preview", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val lx = leftInset * size.width
                    val ty = topInset * size.height
                    val cw = (1f - leftInset - rightInset).coerceAtLeast(0.1f) * size.width
                    val ch = (1f - topInset - bottomInset).coerceAtLeast(0.1f) * size.height
                    drawRect(Color(0xFFC63226), Offset(lx, ty), Size(cw, ch), style = Stroke(width = 5f))
                }
            }
        }

        StudioTonalPanel {
            Text("Left ${(leftInset * 100).toInt()}% · Right ${(rightInset * 100).toInt()}% · Top ${(topInset * 100).toInt()}% · Bottom ${(bottomInset * 100).toInt()}%", style = MonoLabelStyle)
            Slider(value = leftInset, onValueChange = { leftInset = it }, valueRange = 0f..0.40f)
            Slider(value = rightInset, onValueChange = { rightInset = it }, valueRange = 0f..0.40f)
            Slider(value = topInset, onValueChange = { topInset = it }, valueRange = 0f..0.40f)
            Slider(value = bottomInset, onValueChange = { bottomInset = it }, valueRange = 0f..0.40f)
            OutlinedTextField(value = pageSpec, onValueChange = { pageSpec = it }, label = { Text("Apply to Pages (all or e.g. 1-3)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        }

        if (isRunning) StudioProcessingBanner("Updating CropBox…")

        Button(
            onClick = {
                val doc = selectedDoc ?: return@Button
                scope.launch {
                    isRunning = true
                    runCatching {
                        val src = File(doc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_cropped", "pdf")
                        val pages = PdfValidationAndIo.parsePageSelection(pageSpec, doc.pageCount.coerceAtLeast(1))
                        container.pageEngine.cropPages(src, staged, pages, leftInset, topInset, rightInset, bottomInset)
                        staged
                    }.onSuccess { staged ->
                        if (host != null) {
                            host.stageAndPresent(
                                toolId = PdfToolId.CROP_PDF.name,
                                toolTitle = "Crop PDF",
                                summary = "Applied non-destructive CropBox margins to pages ($pageSpec)",
                                stagedFiles = listOf(staged),
                                originalFile = File(doc.filePath),
                                sourceDocId = doc.id,
                                suggestedBaseName = "${File(doc.filePath).nameWithoutExtension}_cropped"
                            )
                        } else {
                            fallbackFile = staged
                        }
                    }.onFailure { Toast.makeText(context, it.message ?: "Crop failed", Toast.LENGTH_LONG).show() }
                    isRunning = false
                }
            },
            enabled = selectedDoc != null && !isRunning,
            modifier = Modifier.fillMaxWidth().testTag("crop_execute_btn")
        ) {
            Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Apply Crop & Review")
        }

        fallbackFile?.let { f ->
            ToolResultActionCard("Cropped PDF Saved", "Visible CropBox updated cleanly.", f, workspaceRepo = container.workspaceRepo, onOpenInReader = onOpenReader)
        }
    }
}

@Composable
fun RemoveBlankPagesToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalToolWorkspaceHost.current
    val semantic = LocalStudioSemanticColors.current

    var sensitivity by remember { mutableFloatStateOf(0.35f) }
    var isScanning by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var analysis by remember { mutableStateOf<List<BlankPageAnalysis>>(emptyList()) }
    var fallbackFile by remember { mutableStateOf<File?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioTonalPanel {
            Text("Detection Sensitivity: ${(sensitivity * 100).toInt()}%", style = MonoLabelStyle)
            Slider(value = sensitivity, onValueChange = { sensitivity = it }, valueRange = 0f..1f)
            Text("Pages are NEVER auto-deleted without your explicit review below.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(
                onClick = {
                    val doc = selectedDoc ?: return@Button
                    scope.launch {
                        isScanning = true
                        progress = 0f
                        runCatching {
                            container.pageEngine.analyzeBlankPages(File(doc.filePath), sensitivity) { progress = it }
                        }.onSuccess { analysis = it }
                            .onFailure { Toast.makeText(context, it.message ?: "Scan failed", Toast.LENGTH_LONG).show() }
                        isScanning = false
                    }
                },
                enabled = selectedDoc != null && !isScanning,
                modifier = Modifier.fillMaxWidth().testTag("blank_scan_btn")
            ) { Text(if (isScanning) "Inspecting Pages…" else "Scan for Blank & Faint Pages") }
            if (isScanning) StudioProcessingBanner("Analyzing page ink coverage & text density…", progress = progress)
        }

        if (analysis.isNotEmpty()) {
            val markedCount = analysis.count { it.selectedForDeletion }
            Text("Review Results · $markedCount page(s) marked for removal", style = MaterialTheme.typography.titleSmall)
            analysis.forEachIndexed { idx, item ->
                val color = when (item.classification) {
                    BlankClassification.GENUINELY_BLANK -> semantic.danger
                    BlankClassification.FAINT_MARKS -> semantic.warning
                    BlankClassification.HAS_CONTENT -> semantic.success
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Checkbox(
                            checked = item.selectedForDeletion,
                            onCheckedChange = { checked ->
                                analysis = analysis.mapIndexed { i, it -> if (i == idx) it.copy(selectedForDeletion = checked) else it }
                            }
                        )
                        PdfPageThumbnail(filePath = selectedDoc!!.filePath, pageIndex = item.pageIndex, width = 44.dp, height = 58.dp)
                        Column(Modifier.weight(1f)) {
                            Text("Page ${item.pageIndex + 1} · ${item.classification.label}", style = MaterialTheme.typography.titleSmall, color = color)
                            Text("Ink coverage: ${"%.2f".format(item.inkRatio * 100)}% · Text chars: ${item.charCount}", style = MonoLabelStyle)
                        }
                    }
                }
            }

            Button(
                onClick = {
                    val doc = selectedDoc ?: return@Button
                    val toDelete = analysis.filter { it.selectedForDeletion }.map { it.pageIndex }.toSet()
                    scope.launch {
                        runCatching {
                            val src = File(doc.filePath)
                            val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_no_blanks", "pdf")
                            container.pageEngine.deletePages(src, staged, toDelete)
                            staged
                        }.onSuccess { staged ->
                            if (host != null) {
                                host.stageAndPresent(
                                    toolId = PdfToolId.REMOVE_BLANK_PAGES.name,
                                    toolTitle = "Remove Blank Pages",
                                    summary = "Removed $markedCount blank/faint page(s) on a safe copy",
                                    stagedFiles = listOf(staged),
                                    originalFile = File(doc.filePath),
                                    sourceDocId = doc.id,
                                    suggestedBaseName = "${File(doc.filePath).nameWithoutExtension}_no_blanks",
                                    isDestructive = true
                                )
                            } else {
                                fallbackFile = staged
                            }
                        }.onFailure { Toast.makeText(context, it.message ?: "Removal failed", Toast.LENGTH_LONG).show() }
                    }
                },
                enabled = markedCount > 0 && markedCount < analysis.size,
                modifier = Modifier.fillMaxWidth().testTag("blank_remove_confirm_btn")
            ) {
                Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Remove $markedCount Marked Page(s) & Review")
            }
        }

        fallbackFile?.let { f ->
            ToolResultActionCard("Blank Pages Removed", "Original file preserved untouched.", f, workspaceRepo = container.workspaceRepo, onOpenInReader = onOpenReader)
        }
    }
}
