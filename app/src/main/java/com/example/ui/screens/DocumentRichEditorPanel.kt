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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.ui.components.ColorSwatchRow
import com.example.ui.components.MediaFileThumbnail
import com.example.ui.components.StudioTonalPanel
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun RichDocumentCanvasPanel(
    model: RichDocumentModel,
    selectedBlockIndex: Int,
    pagePreviewMode: Boolean,
    renderedPages: List<Bitmap>,
    renderingPages: Boolean,
    hasUnsavedChanges: Boolean,
    container: AppContainer,
    onSelectBlock: (Int) -> Unit,
    onUpdateModel: (RichDocumentModel) -> Unit,
    onRequestExport: (String) -> Unit,
    onOpenInspector: () -> Unit,
    onTogglePagePreview: () -> Unit,
    workspaceDocs: List<WorkspaceDocumentEntity> = emptyList()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val semantic = LocalStudioSemanticColors.current
    val sessionState by container.sessionManager.state.collectAsStateWithLifecycle()
    val allProjectLinks by container.workspaceRepo.allProjectLinks.collectAsStateWithLifecycle(initialValue = emptyList())

    var showFindReplace by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var showHyperlinkDialog by remember { mutableStateOf(false) }
    var showImageSourceDialog by remember { mutableStateOf(false) }
    var linkUrl by remember { mutableStateOf("https://") }
    var activePreviewPage by remember(renderedPages.size) { mutableIntStateOf(0) }

    val activeProjectDocIds = remember(allProjectLinks, sessionState.activeProjectId) {
        val pid = sessionState.activeProjectId ?: return@remember emptySet()
        allProjectLinks.filter { it.projectId == pid }.map { it.documentId }.toSet()
    }
    val libraryImages = remember(workspaceDocs, activeProjectDocIds) {
        workspaceDocs
            .filter { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.IMAGE && File(it.filePath).exists() }
            .sortedByDescending { it.id in activeProjectDocIds }
    }

    fun embedLocalImageFile(source: File, captionLabel: String) {
        runCatching {
            val mediaDir = File(context.filesDir, "rich_doc_media").apply { mkdirs() }
            val ext = source.extension.ifBlank { "png" }
            val stored = File(mediaDir, "embedded_${System.currentTimeMillis()}.$ext")
            source.copyTo(stored, overwrite = true)
            val insertAt = (selectedBlockIndex + 1).coerceIn(0, model.blocks.size)
            val nextBlocks = model.blocks.toMutableList().apply {
                add(insertAt, DocBlock.Image(localFilePath = stored.absolutePath, caption = captionLabel))
            }
            onUpdateModel(model.copy(blocks = nextBlocks))
            onSelectBlock(insertAt)
        }.onFailure {
            Toast.makeText(context, it.message ?: "Failed to insert image", Toast.LENGTH_SHORT).show()
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val tempImg = container.workspaceRepo.copyUriToTemp(uri, "png")
                    val mediaDir = File(context.filesDir, "rich_doc_media").apply { mkdirs() }
                    val stored = File(mediaDir, "embedded_${System.currentTimeMillis()}.${tempImg.extension.ifBlank { "png" }}")
                    tempImg.copyTo(stored, overwrite = true)
                    tempImg.delete()
                    val insertAt = (selectedBlockIndex + 1).coerceIn(0, model.blocks.size)
                    val nextBlocks = model.blocks.toMutableList().apply {
                        add(insertAt, DocBlock.Image(localFilePath = stored.absolutePath, caption = "Figure"))
                    }
                    onUpdateModel(model.copy(blocks = nextBlocks))
                    onSelectBlock(insertAt)
                }.onFailure {
                    Toast.makeText(context, it.message ?: "Failed to insert image", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val selectedBlock = model.blocks.getOrNull(selectedBlockIndex)
    val selectedPara = selectedBlock as? DocBlock.Paragraph
    val activeRun = selectedPara?.runs?.firstOrNull()

    fun updateSelectedParagraph(transform: (DocBlock.Paragraph) -> DocBlock.Paragraph) {
        val current = model.blocks.getOrNull(selectedBlockIndex) as? DocBlock.Paragraph ?: return
        val nextBlocks = model.blocks.toMutableList()
        nextBlocks[selectedBlockIndex] = transform(current)
        onUpdateModel(model.copy(blocks = nextBlocks))
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Unsupported OOXML fidelity notice (honest disclosure, never silent loss)
        if (model.unsupportedElements.isNotEmpty() || model.preservedPackageEntryCount > 0) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (model.unsupportedElements.isNotEmpty()) semantic.warningContainer else semantic.infoContainer,
                border = BorderStroke(
                    1.dp,
                    (if (model.unsupportedElements.isNotEmpty()) semantic.warning else semantic.info).copy(alpha = 0.35f)
                )
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (model.preservedPackageEntryCount > 0) {
                        Text(
                            "OOXML Package Preservation Active (${model.preservedPackageEntryCount} untouched entries kept on export)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (model.unsupportedElements.isNotEmpty()) {
                        Text(
                            "Preserved non-editable OOXML parts: ${model.unsupportedElements.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Primary Formatting & Insert Toolbar
        StudioTonalPanel {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (hasUnsavedChanges) "Unsaved changes" else "Draft synced locally",
                        style = MonoLabelStyle,
                        color = if (hasUnsavedChanges) semantic.warning else semantic.success
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = showFindReplace,
                        onClick = { showFindReplace = !showFindReplace },
                        label = { Text("Find") },
                        leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(16.dp)) }
                    )
                    FilterChip(
                        selected = pagePreviewMode,
                        onClick = onTogglePagePreview,
                        label = { Text(if (pagePreviewMode) "Edit" else "Page Preview") },
                        leadingIcon = {
                            Icon(
                                if (pagePreviewMode) Icons.Outlined.Edit else Icons.Outlined.MenuBook,
                                null,
                                Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.testTag("rich_doc_toggle_preview_btn")
                    )
                }
            }

            if (!pagePreviewMode) {
                // Inline rich formatting controls
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = activeRun?.bold == true,
                            enabled = selectedPara != null,
                            onClick = {
                                updateSelectedParagraph { p ->
                                    p.copy(runs = p.runs.map { it.copy(bold = !(activeRun?.bold ?: false)) })
                                }
                            },
                            label = { Text("B", fontWeight = FontWeight.Bold) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = activeRun?.italic == true,
                            enabled = selectedPara != null,
                            onClick = {
                                updateSelectedParagraph { p ->
                                    p.copy(runs = p.runs.map { it.copy(italic = !(activeRun?.italic ?: false)) })
                                }
                            },
                            label = { Text("I", fontStyle = FontStyle.Italic) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = activeRun?.underline == true,
                            enabled = selectedPara != null,
                            onClick = {
                                updateSelectedParagraph { p ->
                                    p.copy(runs = p.runs.map { it.copy(underline = !(activeRun?.underline ?: false)) })
                                }
                            },
                            label = { Text("U", textDecoration = TextDecoration.Underline) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = activeRun?.strikethrough == true,
                            enabled = selectedPara != null,
                            onClick = {
                                updateSelectedParagraph { p ->
                                    p.copy(runs = p.runs.map { it.copy(strikethrough = !(activeRun?.strikethrough ?: false)) })
                                }
                            },
                            label = { Text("S", textDecoration = TextDecoration.LineThrough) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedPara?.headingLevel == 1,
                            enabled = selectedPara != null,
                            onClick = {
                                updateSelectedParagraph { p ->
                                    val nextLvl = if (p.headingLevel == 1) 0 else 1
                                    p.copy(
                                        headingLevel = nextLvl,
                                        runs = p.runs.map {
                                            it.copy(
                                                bold = nextLvl > 0,
                                                fontSizePt = if (nextLvl == 1) 20f else 11.5f
                                            )
                                        }
                                    )
                                }
                            },
                            label = { Text("H1") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedPara?.headingLevel == 2,
                            enabled = selectedPara != null,
                            onClick = {
                                updateSelectedParagraph { p ->
                                    val nextLvl = if (p.headingLevel == 2) 0 else 2
                                    p.copy(
                                        headingLevel = nextLvl,
                                        runs = p.runs.map {
                                            it.copy(
                                                bold = nextLvl > 0,
                                                fontSizePt = if (nextLvl == 2) 16f else 11.5f
                                            )
                                        }
                                    )
                                }
                            },
                            label = { Text("H2") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedPara?.listType == DocListType.BULLET,
                            enabled = selectedPara != null,
                            onClick = {
                                updateSelectedParagraph { p ->
                                    p.copy(listType = if (p.listType == DocListType.BULLET) DocListType.NONE else DocListType.BULLET)
                                }
                            },
                            label = { Text("• List") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedPara?.listType == DocListType.NUMBERED,
                            enabled = selectedPara != null,
                            onClick = {
                                updateSelectedParagraph { p ->
                                    p.copy(listType = if (p.listType == DocListType.NUMBERED) DocListType.NONE else DocListType.NUMBERED)
                                }
                            },
                            label = { Text("1. List") }
                        )
                    }
                    item {
                        AssistChip(
                            enabled = selectedPara != null,
                            onClick = {
                                linkUrl = activeRun?.hyperlinkUrl ?: "https://"
                                showHyperlinkDialog = true
                            },
                            label = { Text("Link") },
                            leadingIcon = { Icon(Icons.Outlined.Link, null, Modifier.size(16.dp)) }
                        )
                    }
                }

                // Reusable Paragraph Style Presets (Forge Studio 2.8)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val stylePresets: List<Triple<String, String, (DocBlock.Paragraph) -> DocBlock.Paragraph>> = listOf(
                        Triple("Title", "style_title") { p ->
                            p.copy(
                                headingLevel = 1,
                                alignment = DocAlignment.LEFT,
                                runs = p.runs.map { it.copy(bold = true, italic = false, fontSizePt = 24f, textColorArgb = 0xFF0F172AL) }
                            )
                        },
                        Triple("Subtitle", "style_subtitle") { p ->
                            p.copy(
                                headingLevel = 0,
                                alignment = DocAlignment.LEFT,
                                runs = p.runs.map { it.copy(bold = false, italic = true, fontSizePt = 14f, textColorArgb = 0xFF475569L) }
                            )
                        },
                        Triple("Body", "style_body") { p ->
                            p.copy(
                                headingLevel = 0,
                                listType = DocListType.NONE,
                                runs = p.runs.map { it.copy(bold = false, italic = false, fontSizePt = 11.5f, textColorArgb = 0xFF1E293BL, highlightColorArgb = null) }
                            )
                        },
                        Triple("Quote", "style_quote") { p ->
                            p.copy(
                                headingLevel = 0,
                                alignment = DocAlignment.LEFT,
                                runs = p.runs.map { it.copy(bold = false, italic = true, fontSizePt = 12.5f, textColorArgb = 0xFF334155L, highlightColorArgb = 0xFFF1F5F9L) }
                            )
                        },
                        Triple("Callout", "style_callout") { p ->
                            p.copy(
                                headingLevel = 0,
                                alignment = DocAlignment.LEFT,
                                runs = p.runs.map { it.copy(bold = true, italic = false, fontSizePt = 12f, textColorArgb = 0xFF1E3A8AL, highlightColorArgb = 0xFFDBEAFEL) }
                            )
                        }
                    )
                    items(stylePresets) { (label, tag, applyFn) ->
                        AssistChip(
                            enabled = selectedPara != null,
                            onClick = { updateSelectedParagraph(applyFn) },
                            label = { Text(label) },
                            modifier = Modifier.testTag("doc_$tag")
                        )
                    }
                }

                // Insert block actions
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        AssistChip(
                            onClick = {
                                val at = (selectedBlockIndex + 1).coerceIn(0, model.blocks.size)
                                val next = model.blocks.toMutableList().apply { add(at, DocBlock.Paragraph()) }
                                onUpdateModel(model.copy(blocks = next))
                                onSelectBlock(at)
                            },
                            label = { Text("+ Paragraph") }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = {
                                val at = (selectedBlockIndex + 1).coerceIn(0, model.blocks.size)
                                val next = model.blocks.toMutableList().apply {
                                    add(
                                        at,
                                        DocBlock.Table(
                                            rows = listOf(
                                                listOf("Item", "Notes", "Value"),
                                                listOf("Entry 1", "", "")
                                            )
                                        )
                                    )
                                }
                                onUpdateModel(model.copy(blocks = next))
                                onSelectBlock(at)
                            },
                            label = { Text("+ Table") },
                            leadingIcon = { Icon(Icons.Outlined.TableChart, null, Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("rich_doc_add_table_btn")
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { showImageSourceDialog = true },
                            label = { Text("+ Image") },
                            leadingIcon = { Icon(Icons.Outlined.Image, null, Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("rich_doc_add_image_btn")
                        )
                    }
                    item {
                        AssistChip(
                            onClick = {
                                val at = (selectedBlockIndex + 1).coerceIn(0, model.blocks.size)
                                val next = model.blocks.toMutableList().apply { add(at, DocBlock.TableOfContents()) }
                                onUpdateModel(model.copy(blocks = next))
                                onSelectBlock(at)
                            },
                            label = { Text("+ TOC") },
                            leadingIcon = { Icon(Icons.Outlined.FormatListNumbered, null, Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("rich_doc_add_toc_btn")
                        )
                    }
                    item {
                        AssistChip(
                            onClick = {
                                val at = (selectedBlockIndex + 1).coerceIn(0, model.blocks.size)
                                val next = model.blocks.toMutableList().apply { add(at, DocBlock.PageBreak()) }
                                onUpdateModel(model.copy(blocks = next))
                                onSelectBlock(at)
                            },
                            label = { Text("+ Page Break") },
                            leadingIcon = { Icon(Icons.Outlined.InsertPageBreak, null, Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = onOpenInspector,
                            label = { Text("Inspector") },
                            leadingIcon = { Icon(Icons.Outlined.Tune, null, Modifier.size(16.dp)) }
                        )
                    }
                }
            }

            if (showFindReplace) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = findQuery,
                        onValueChange = { findQuery = it },
                        label = { Text("Find") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = replaceQuery,
                        onValueChange = { replaceQuery = it },
                        label = { Text("Replace") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        enabled = findQuery.isNotEmpty(),
                        onClick = {
                            var count = 0
                            val updatedBlocks = model.blocks.map { block ->
                                when (block) {
                                    is DocBlock.Paragraph -> block.copy(
                                        runs = block.runs.map { run ->
                                            if (run.text.contains(findQuery, ignoreCase = true)) {
                                                count++
                                                run.copy(text = run.text.replace(findQuery, replaceQuery, ignoreCase = true))
                                            } else run
                                        }
                                    )
                                    is DocBlock.Table -> block.copy(
                                        rows = block.rows.map { r ->
                                            r.map { c ->
                                                if (c.contains(findQuery, ignoreCase = true)) {
                                                    count++
                                                    c.replace(findQuery, replaceQuery, ignoreCase = true)
                                                } else c
                                            }
                                        }
                                    )
                                    else -> block
                                }
                            }
                            onUpdateModel(model.copy(blocks = updatedBlocks))
                            Toast.makeText(context, "Replaced across $count match(es).", Toast.LENGTH_SHORT).show()
                        }
                    ) { Text("All") }
                }
            }
        }

        // Document Surface: Either Real Paginated Page Preview or Interactive Rich Canvas
        if (pagePreviewMode) {
            StudioTonalPanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Paginated Print Preview (${renderedPages.size} page${if (renderedPages.size == 1) "" else "s"})",
                        style = MaterialTheme.typography.titleSmall
                    )
                    if (renderedPages.size > 1) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                enabled = activePreviewPage > 0,
                                onClick = { activePreviewPage-- }
                            ) { Icon(Icons.Outlined.ChevronLeft, "Previous page") }
                            Text("${activePreviewPage + 1}/${renderedPages.size}", style = MonoLabelStyle)
                            IconButton(
                                enabled = activePreviewPage < renderedPages.lastIndex,
                                onClick = { activePreviewPage++ }
                            ) { Icon(Icons.Outlined.ChevronRight, "Next page") }
                        }
                    }
                }
                if (renderingPages) {
                    Box(modifier = Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    val bmp = renderedPages.getOrNull(activePreviewPage.coerceIn(0, (renderedPages.size - 1).coerceAtLeast(0)))
                    if (bmp != null && !bmp.isRecycled) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Rendered document page ${activePreviewPage + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 280.dp, max = 560.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        )
                    } else {
                        Text("No rendered pages available.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        } else {
            // Document Page Sheet Container
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (model.pageSettings.headerText.isNotBlank()) {
                        Text(
                            model.pageSettings.headerText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }

                    var numCounter = 1
                    model.blocks.forEachIndexed { idx, block ->
                        val isSelected = idx == selectedBlockIndex
                        val borderColor = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent

                        when (block) {
                            is DocBlock.Paragraph -> {
                                if (block.listType != DocListType.NUMBERED) numCounter = 1
                                val firstRun = block.runs.firstOrNull() ?: DocTextRun("")
                                val prefix = when (block.listType) {
                                    DocListType.BULLET -> "•  "
                                    DocListType.NUMBERED -> "${numCounter++}.  "
                                    DocListType.NONE -> ""
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.16f) else Color.Transparent,
                                    border = BorderStroke(if (isSelected) 1.dp else 0.dp, borderColor),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectBlock(idx) }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(
                                            start = (8 + block.indentLevel * 14).dp,
                                            end = 8.dp,
                                            top = 4.dp,
                                            bottom = 4.dp
                                        )
                                    ) {
                                        val textStyle = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = firstRun.fontSizePt.coerceIn(10f, 24f).sp,
                                            fontWeight = if (firstRun.bold || block.headingLevel in 1..3) FontWeight.Bold else FontWeight.Normal,
                                            fontStyle = if (firstRun.italic) FontStyle.Italic else FontStyle.Normal,
                                            textDecoration = when {
                                                firstRun.underline && firstRun.strikethrough -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                                                firstRun.underline -> TextDecoration.Underline
                                                firstRun.strikethrough -> TextDecoration.LineThrough
                                                else -> TextDecoration.None
                                            },
                                            fontFamily = when (firstRun.fontFamily) {
                                                DocFontFamily.SERIF -> FontFamily.Serif
                                                DocFontFamily.MONO -> FontFamily.Monospace
                                                DocFontFamily.SANS -> FontFamily.SansSerif
                                            },
                                            textAlign = when (block.alignment) {
                                                DocAlignment.CENTER -> TextAlign.Center
                                                DocAlignment.RIGHT -> TextAlign.End
                                                DocAlignment.JUSTIFY -> TextAlign.Justify
                                                DocAlignment.LEFT -> TextAlign.Start
                                            },
                                            color = if (firstRun.textColorArgb == 0xFF1A1D21L) MaterialTheme.colorScheme.onSurface else Color(firstRun.textColorArgb)
                                        )

                                        OutlinedTextField(
                                            value = block.plainText(),
                                            onValueChange = { updatedText ->
                                                onSelectBlock(idx)
                                                val baseRun = block.runs.firstOrNull() ?: DocTextRun("")
                                                val nextBlocks = model.blocks.toMutableList()
                                                nextBlocks[idx] = block.copy(runs = listOf(baseRun.copy(text = updatedText)))
                                                onUpdateModel(model.copy(blocks = nextBlocks))
                                            },
                                            prefix = if (prefix.isNotEmpty()) ({ Text(prefix, style = textStyle) }) else null,
                                            placeholder = {
                                                Text(
                                                    if (block.headingLevel > 0) "Heading ${block.headingLevel}…" else "Write paragraph…",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                                )
                                            },
                                            textStyle = textStyle,
                                            colors = OutlinedTextFieldDefaults.colors(
                                                unfocusedBorderColor = Color.Transparent,
                                                focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                                                focusedContainerColor = firstRun.highlightColorArgb?.let { Color(it).copy(alpha = 0.35f) } ?: Color.Transparent,
                                                unfocusedContainerColor = firstRun.highlightColorArgb?.let { Color(it).copy(alpha = 0.28f) } ?: Color.Transparent
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("rich_doc_block_$idx")
                                        )

                                        if (isSelected) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                                horizontalArrangement = Arrangement.End,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (!firstRun.hyperlinkUrl.isNullOrBlank()) {
                                                    Text(
                                                        firstRun.hyperlinkUrl,
                                                        style = MonoLabelStyle,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                }
                                                IconButton(
                                                    enabled = idx > 0,
                                                    onClick = {
                                                        val list = model.blocks.toMutableList()
                                                        val item = list.removeAt(idx)
                                                        list.add(idx - 1, item)
                                                        onUpdateModel(model.copy(blocks = list))
                                                        onSelectBlock(idx - 1)
                                                    },
                                                    modifier = Modifier.size(32.dp)
                                                ) { Icon(Icons.Outlined.KeyboardArrowUp, "Move up", Modifier.size(16.dp)) }
                                                IconButton(
                                                    enabled = idx < model.blocks.lastIndex,
                                                    onClick = {
                                                        val list = model.blocks.toMutableList()
                                                        val item = list.removeAt(idx)
                                                        list.add(idx + 1, item)
                                                        onUpdateModel(model.copy(blocks = list))
                                                        onSelectBlock(idx + 1)
                                                    },
                                                    modifier = Modifier.size(32.dp)
                                                ) { Icon(Icons.Outlined.KeyboardArrowDown, "Move down", Modifier.size(16.dp)) }
                                                IconButton(
                                                    enabled = model.blocks.size > 1,
                                                    onClick = {
                                                        val list = model.blocks.toMutableList()
                                                        list.removeAt(idx)
                                                        onUpdateModel(model.copy(blocks = list))
                                                        onSelectBlock((idx - 1).coerceAtLeast(0))
                                                    },
                                                    modifier = Modifier.size(32.dp)
                                                ) { Icon(Icons.Outlined.DeleteOutline, "Delete block", Modifier.size(16.dp)) }
                                            }
                                        }
                                    }
                                }
                            }

                            is DocBlock.Table -> {
                                numCounter = 1
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectBlock(idx) }
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Table (${block.rows.size}×${block.rows.firstOrNull()?.size ?: 0})", style = MonoLabelStyle)
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                TextButton(onClick = {
                                                    val cols = block.rows.firstOrNull()?.size ?: 2
                                                    val nextTbl = block.copy(rows = block.rows + listOf(List(cols) { "" }))
                                                    val next = model.blocks.toMutableList().apply { this[idx] = nextTbl }
                                                    onUpdateModel(model.copy(blocks = next))
                                                }) { Text("+ Row") }
                                                TextButton(onClick = {
                                                    val nextTbl = block.copy(rows = block.rows.map { it + "" })
                                                    val next = model.blocks.toMutableList().apply { this[idx] = nextTbl }
                                                    onUpdateModel(model.copy(blocks = next))
                                                }) { Text("+ Col") }
                                                IconButton(onClick = {
                                                    val list = model.blocks.toMutableList().apply { removeAt(idx) }
                                                    onUpdateModel(model.copy(blocks = list.ifEmpty { listOf(DocBlock.Paragraph()) }))
                                                    onSelectBlock((idx - 1).coerceAtLeast(0))
                                                }) { Icon(Icons.Outlined.DeleteOutline, "Delete table", Modifier.size(18.dp)) }
                                            }
                                        }
                                        block.rows.forEachIndexed { rIdx, row ->
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                                                row.forEachIndexed { cIdx, cellVal ->
                                                    OutlinedTextField(
                                                        value = cellVal,
                                                        onValueChange = { nextVal ->
                                                            val nextRows = block.rows.mapIndexed { ri, rr ->
                                                                if (ri == rIdx) rr.mapIndexed { ci, cc -> if (ci == cIdx) nextVal else cc }
                                                                else rr
                                                            }
                                                            val next = model.blocks.toMutableList().apply { this[idx] = block.copy(rows = nextRows) }
                                                            onUpdateModel(model.copy(blocks = next))
                                                        },
                                                        singleLine = true,
                                                        textStyle = MaterialTheme.typography.bodySmall.copy(
                                                            fontWeight = if (block.headerRow && rIdx == 0) FontWeight.Bold else FontWeight.Normal
                                                        ),
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            is DocBlock.Image -> {
                                numCounter = 1
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectBlock(idx) }
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val bmp = remember(block.localFilePath) {
                                            runCatching { android.graphics.BitmapFactory.decodeFile(block.localFilePath) }.getOrNull()
                                        }
                                        if (bmp != null) {
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = block.caption.ifBlank { "Document image" },
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(8.dp))
                                            )
                                        } else {
                                            Text("Missing image: ${File(block.localFilePath).name}", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedTextField(
                                                value = block.caption,
                                                onValueChange = { cap ->
                                                    val next = model.blocks.toMutableList().apply { this[idx] = block.copy(caption = cap) }
                                                    onUpdateModel(model.copy(blocks = next))
                                                },
                                                label = { Text("Image Caption") },
                                                singleLine = true,
                                                modifier = Modifier.weight(1f)
                                            )
                                            IconButton(onClick = {
                                                val list = model.blocks.toMutableList().apply { removeAt(idx) }
                                                onUpdateModel(model.copy(blocks = list.ifEmpty { listOf(DocBlock.Paragraph()) }))
                                                onSelectBlock((idx - 1).coerceAtLeast(0))
                                            }) { Icon(Icons.Outlined.DeleteOutline, "Remove image") }
                                        }
                                    }
                                }
                            }

                            is DocBlock.TableOfContents -> {
                                numCounter = 1
                                val headings = remember(model.blocks, block.maxHeadingLevel) {
                                    model.outline().filter { it.headingLevel <= block.maxHeadingLevel }
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectBlock(idx) }
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(block.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                            IconButton(
                                                onClick = {
                                                    val list = model.blocks.toMutableList().apply { removeAt(idx) }
                                                    onUpdateModel(model.copy(blocks = list.ifEmpty { listOf(DocBlock.Paragraph()) }))
                                                    onSelectBlock((idx - 1).coerceAtLeast(0))
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) { Icon(Icons.Outlined.Close, "Remove TOC", Modifier.size(16.dp)) }
                                        }
                                        if (headings.isEmpty()) {
                                            Text(
                                                "Add H1–H${block.maxHeadingLevel} headings to populate this Table of Contents.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        } else {
                                            headings.forEach { h ->
                                                Text(
                                                    "${"  ".repeat((h.headingLevel - 1).coerceAtLeast(0))}• ${h.title}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable { onSelectBlock(h.blockIndex) }
                                                        .padding(vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            is DocBlock.PageBreak -> {
                                numCounter = 1
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectBlock(idx) }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                                    Text("Page Break", style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                                    HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                                    IconButton(
                                        onClick = {
                                            val list = model.blocks.toMutableList().apply { removeAt(idx) }
                                            onUpdateModel(model.copy(blocks = list.ifEmpty { listOf(DocBlock.Paragraph()) }))
                                            onSelectBlock((idx - 1).coerceAtLeast(0))
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) { Icon(Icons.Outlined.Close, "Remove page break", Modifier.size(16.dp)) }
                                }
                            }
                        }
                    }

                    if (model.footnotes.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Footnotes", style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                            model.footnotes.forEach { fn ->
                                Text(
                                    "[${fn.number}] ${fn.text}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (model.pageSettings.footerText.isNotBlank() || model.pageSettings.showPageNumbers) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Text(
                            buildString {
                                if (model.pageSettings.footerText.isNotBlank()) append(model.pageSettings.footerText)
                                if (model.pageSettings.showPageNumbers) {
                                    if (isNotEmpty()) append("  ·  ")
                                    append("Page numbering enabled")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // Direct Export Bar
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { onRequestExport("docx") },
                modifier = Modifier.weight(1f).testTag("rich_doc_export_docx_btn")
            ) {
                Icon(Icons.Outlined.Description, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Review & Export DOCX")
            }
            FilledTonalButton(
                onClick = { onRequestExport("pdf") },
                modifier = Modifier.weight(1f).testTag("rich_doc_export_pdf_btn")
            ) {
                Icon(Icons.Outlined.PictureAsPdf, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Export PDF")
            }
        }
    }

    if (showHyperlinkDialog && selectedPara != null) {
        AlertDialog(
            onDismissRequest = { showHyperlinkDialog = false },
            title = { Text("Attach Hyperlink") },
            text = {
                OutlinedTextField(
                    value = linkUrl,
                    onValueChange = { linkUrl = it },
                    label = { Text("URL (https://...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val clean = linkUrl.trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    updateSelectedParagraph { p ->
                        p.copy(
                            runs = p.runs.map {
                                it.copy(
                                    hyperlinkUrl = clean,
                                    underline = clean != null,
                                    textColorArgb = if (clean != null) 0xFF1D4ED8L else 0xFF1A1D21L
                                )
                            }
                        )
                    }
                    showHyperlinkDialog = false
                }) { Text("Apply Link") }
            },
            dismissButton = {
                TextButton(onClick = { showHyperlinkDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showImageSourceDialog) {
        AlertDialog(
            onDismissRequest = { showImageSourceDialog = false },
            title = { Text("Insert Image into Document") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            showImageSourceDialog = false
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
                                    showImageSourceDialog = false
                                    embedLocalImageFile(File(imgDoc.filePath), imgDoc.name.substringBeforeLast('.'))
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MediaFileThumbnail(doc = imgDoc, width = 40.dp, height = 40.dp)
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
                TextButton(onClick = { showImageSourceDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
fun RichDocumentInspectorContent(
    model: RichDocumentModel,
    selectedBlockIndex: Int,
    snapshots: List<EditingVersionSnapshot>,
    onUpdateModel: (RichDocumentModel) -> Unit,
    onJumpToBlock: (Int) -> Unit,
    onSaveSnapshot: () -> Unit,
    onRestoreSnapshot: (EditingVersionSnapshot) -> Unit,
    onRequestExport: (String) -> Unit
) {
    val selectedPara = model.blocks.getOrNull(selectedBlockIndex) as? DocBlock.Paragraph
    val activeRun = selectedPara?.runs?.firstOrNull()

    fun updatePara(transform: (DocBlock.Paragraph) -> DocBlock.Paragraph) {
        val current = model.blocks.getOrNull(selectedBlockIndex) as? DocBlock.Paragraph ?: return
        val next = model.blocks.toMutableList().apply { this[selectedBlockIndex] = transform(current) }
        onUpdateModel(model.copy(blocks = next))
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Document Properties", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = model.title,
            onValueChange = { onUpdateModel(model.copy(title = it)) },
            label = { Text("Document Title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = model.properties.author,
            onValueChange = { onUpdateModel(model.copy(properties = model.properties.copy(author = it))) },
            label = { Text("Author") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (selectedPara != null && activeRun != null) {
            HorizontalDivider()
            Text("Selected Paragraph Style", style = MaterialTheme.typography.titleSmall)

            // Font family
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(DocFontFamily.entries) { ff ->
                    FilterChip(
                        selected = activeRun.fontFamily == ff,
                        onClick = { updatePara { p -> p.copy(runs = p.runs.map { it.copy(fontFamily = ff) }) } },
                        label = { Text(ff.label) }
                    )
                }
            }

            // Font size
            Text("Font Size: ${activeRun.fontSizePt.toInt()} pt", style = MonoLabelStyle)
            Slider(
                value = activeRun.fontSizePt,
                onValueChange = { sz -> updatePara { p -> p.copy(runs = p.runs.map { it.copy(fontSizePt = sz) }) } },
                valueRange = 9f..28f
            )

            // Alignment
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(DocAlignment.entries) { align ->
                    FilterChip(
                        selected = selectedPara.alignment == align,
                        onClick = { updatePara { it.copy(alignment = align) } },
                        label = { Text(align.label) }
                    )
                }
            }

            // Indentation & line spacing
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = selectedPara.indentLevel > 0,
                    onClick = { updatePara { it.copy(indentLevel = (it.indentLevel - 1).coerceAtLeast(0)) } },
                    modifier = Modifier.weight(1f)
                ) { Text("Outdent") }
                OutlinedButton(
                    enabled = selectedPara.indentLevel < 4,
                    onClick = { updatePara { it.copy(indentLevel = (it.indentLevel + 1).coerceAtMost(4)) } },
                    modifier = Modifier.weight(1f)
                ) { Text("Indent") }
            }

            Text("Line Spacing: ${"%.2f".format(selectedPara.lineSpacingMultiplier)}×", style = MonoLabelStyle)
            Slider(
                value = selectedPara.lineSpacingMultiplier,
                onValueChange = { ls -> updatePara { it.copy(lineSpacingMultiplier = ls) } },
                valueRange = 1.0f..2.0f
            )

            Text("Text Color", style = MaterialTheme.typography.labelMedium)
            ColorSwatchRow(
                selectedArgb = activeRun.textColorArgb,
                onSelect = { color -> updatePara { p -> p.copy(runs = p.runs.map { it.copy(textColorArgb = color) }) } }
            )

            Text("Highlight", style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val highlights = listOf(
                    null to "None",
                    0xFFFFF59DL to "Yellow",
                    0xFFC8E6C9L to "Green",
                    0xFFB2EBF2L to "Cyan",
                    0xFFF8BBD0L to "Pink"
                )
                items(highlights) { (argb, label) ->
                    FilterChip(
                        selected = activeRun.highlightColorArgb == argb,
                        onClick = { updatePara { p -> p.copy(runs = p.runs.map { it.copy(highlightColorArgb = argb) }) } },
                        label = { Text(label) }
                    )
                }
            }
        }

        HorizontalDivider()
        Text("Page Layout & Headers", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !model.pageSettings.landscape,
                onClick = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(landscape = false))) },
                label = { Text("Portrait") }
            )
            FilterChip(
                selected = model.pageSettings.landscape,
                onClick = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(landscape = true))) },
                label = { Text("Landscape") }
            )
        }
        Text("Margins: ${model.pageSettings.marginLeftPt.toInt()} pt", style = MonoLabelStyle)
        Slider(
            value = model.pageSettings.marginLeftPt,
            onValueChange = { m ->
                onUpdateModel(
                    model.copy(
                        pageSettings = model.pageSettings.copy(
                            marginLeftPt = m, marginRightPt = m, marginTopPt = m, marginBottomPt = m
                        )
                    )
                )
            },
            valueRange = 28f..96f
        )
        OutlinedTextField(
            value = model.pageSettings.headerText,
            onValueChange = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(headerText = it))) },
            label = { Text("Header Text") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = model.pageSettings.footerText,
            onValueChange = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(footerText = it))) },
            label = { Text("Footer Text") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Show Page Numbers", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = model.pageSettings.showPageNumbers,
                onCheckedChange = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(showPageNumbers = it))) }
            )
        }

        // Document Outline
        val outline = remember(model.blocks) { model.outline() }
        if (outline.isNotEmpty()) {
            HorizontalDivider()
            Text("Document Outline", style = MaterialTheme.typography.titleSmall)
            outline.forEach { entry ->
                TextButton(
                    onClick = { onJumpToBlock(entry.blockIndex) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "${"  ".repeat((entry.headingLevel - 1).coerceAtLeast(0))}H${entry.headingLevel} · ${entry.title}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Version History Snapshots
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Version History (${snapshots.size})", style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = onSaveSnapshot) { Text("+ Snapshot") }
        }
        snapshots.take(5).forEach { snap ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().clickable { onRestoreSnapshot(snap) }
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(snap.label, style = MaterialTheme.typography.labelLarge)
                    Text(snap.summary, style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        HorizontalDivider()
        Text("Export Document", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onRequestExport("md") }, modifier = Modifier.weight(1f)) { Text("Markdown") }
            OutlinedButton(onClick = { onRequestExport("txt") }, modifier = Modifier.weight(1f)) { Text("Plain Text") }
        }
    }
}
