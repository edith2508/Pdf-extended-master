package com.example.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.*
import com.example.ui.theme.MonoLabelStyle

fun describeDocumentInspectorTarget(model: RichDocumentModel, selectedBlockIndex: Int): InspectorTargetDescriptor {
    return when (val block = model.blocks.getOrNull(selectedBlockIndex)) {
        is DocBlock.Paragraph -> InspectorTargetDescriptor(
            objectKindLabel = if (block.headingLevel > 0) "Heading ${block.headingLevel}" else "Paragraph",
            title = block.plainText().ifBlank { "Block ${selectedBlockIndex + 1}" }.take(28),
            subtitle = "${block.runs.firstOrNull()?.fontFamily?.label ?: "Sans"} · ${block.runs.firstOrNull()?.fontSizePt?.toInt() ?: 11} pt",
            icon = Icons.Outlined.TextFields
        )
        is DocBlock.Table -> InspectorTargetDescriptor(
            objectKindLabel = "Table Object",
            title = "Table (${block.rows.size}×${block.rows.firstOrNull()?.size ?: 0})",
            subtitle = "${block.tableStyle.label} · ${block.mergedSpans.size} merge(s)",
            icon = Icons.Outlined.TableChart
        )
        is DocBlock.Image -> InspectorTargetDescriptor(
            objectKindLabel = "Image Object",
            title = block.caption.ifBlank { "Embedded Image" }.take(28),
            subtitle = "${(block.widthFraction * 100).toInt()}% width · ${block.alignment.label}",
            icon = Icons.Outlined.Image
        )
        is DocBlock.TableOfContents -> InspectorTargetDescriptor(
            objectKindLabel = "Table of Contents",
            title = block.title,
            subtitle = "Auto-indexed up to H${block.maxHeadingLevel}",
            icon = Icons.Outlined.FormatListNumbered
        )
        is DocBlock.PageBreak -> InspectorTargetDescriptor(
            objectKindLabel = "Page Break",
            title = "Explicit Page Break",
            subtitle = "Forces new page on print & PDF",
            icon = Icons.Outlined.InsertPageBreak
        )
        null -> InspectorTargetDescriptor(
            objectKindLabel = "Document",
            title = model.title.ifBlank { "Untitled Document" },
            subtitle = "${model.pageSettings.pageSize.label} · ${model.wordCount()} words",
            icon = Icons.Outlined.Description
        )
    }
}

private val DOC_TEXT_COLORS: List<Pair<String, Long?>> = listOf(
    "Ink" to 0xFF1A1D21L,
    "Navy" to 0xFF1E3A8AL,
    "Teal" to 0xFF0F766EL,
    "Crimson" to 0xFFB91C1CL,
    "Amber" to 0xFFB45309L,
    "Slate" to 0xFF475569L
)

private val DOC_HIGHLIGHT_COLORS: List<Pair<String, Long?>> = listOf(
    "None" to null,
    "Yellow" to 0xFFFFF59DL,
    "Green" to 0xFFC8E6C9L,
    "Cyan" to 0xFFB2EBF2L,
    "Pink" to 0xFFF8BBD0L
)

@Composable
fun DocumentObjectInspectorContent(
    model: RichDocumentModel,
    selectedBlockIndex: Int,
    onUpdateModel: (RichDocumentModel) -> Unit,
    onJumpToBlock: (Int) -> Unit,
    onReplaceSelectedImage: () -> Unit,
    onOpenTemplates: () -> Unit,
    onOpenHistory: () -> Unit,
    onRequestExport: (String) -> Unit
) {
    val selectedBlock = model.blocks.getOrNull(selectedBlockIndex)
    var newFootnoteText by remember { mutableStateOf("") }
    var newCommentText by remember { mutableStateOf("") }
    var newStyleName by remember { mutableStateOf("") }

    fun replaceSelectedBlock(nextBlock: DocBlock) {
        if (selectedBlockIndex !in model.blocks.indices) return
        val next = model.blocks.toMutableList().apply { this[selectedBlockIndex] = nextBlock }
        onUpdateModel(model.copy(blocks = next))
    }

    // 1. Contextual Selected Object Section
    when (selectedBlock) {
        is DocBlock.Paragraph -> {
            val activeRun = selectedBlock.runs.firstOrNull() ?: DocTextRun("")
            fun updatePara(transform: (DocBlock.Paragraph) -> DocBlock.Paragraph) = replaceSelectedBlock(transform(selectedBlock))

            InspectorSection("Paragraph Styles") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(model.customStyles) { preset ->
                        FilterChip(
                            selected = selectedBlock.styleName == preset.name,
                            onClick = {
                                updatePara { p ->
                                    p.copy(
                                        styleName = preset.name,
                                        headingLevel = preset.headingLevel,
                                        alignment = preset.alignment,
                                        lineSpacingMultiplier = preset.lineSpacingMultiplier,
                                        spaceBeforePt = preset.spaceBeforePt,
                                        spaceAfterPt = preset.spaceAfterPt,
                                        runs = p.runs.map { r ->
                                            r.copy(
                                                fontFamily = preset.fontFamily,
                                                fontSizePt = preset.fontSizePt,
                                                bold = preset.bold,
                                                italic = preset.italic,
                                                textColorArgb = preset.textColorArgb
                                            )
                                        }
                                    )
                                }
                            },
                            label = { Text(preset.name) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newStyleName,
                        onValueChange = { newStyleName = it },
                        label = { Text("Save custom style") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        enabled = newStyleName.isNotBlank(),
                        onClick = {
                            val preset = DocParagraphStylePreset(
                                name = newStyleName.trim(),
                                headingLevel = selectedBlock.headingLevel,
                                fontFamily = activeRun.fontFamily,
                                fontSizePt = activeRun.fontSizePt,
                                bold = activeRun.bold,
                                italic = activeRun.italic,
                                textColorArgb = activeRun.textColorArgb,
                                alignment = selectedBlock.alignment,
                                lineSpacingMultiplier = selectedBlock.lineSpacingMultiplier,
                                spaceBeforePt = selectedBlock.spaceBeforePt,
                                spaceAfterPt = selectedBlock.spaceAfterPt
                            )
                            val updatedStyles = model.customStyles.filterNot { it.name.equals(preset.name, true) } + preset
                            onUpdateModel(model.copy(customStyles = updatedStyles))
                            newStyleName = ""
                        }
                    ) { Text("Save") }
                }
            }

            InspectorSection("Typography & Script") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(DocFontFamily.entries) { ff ->
                        FilterChip(
                            selected = activeRun.fontFamily == ff,
                            onClick = { updatePara { p -> p.copy(runs = p.runs.map { it.copy(fontFamily = ff) }) } },
                            label = { Text(ff.label) }
                        )
                    }
                }
                Text("Font Size: ${activeRun.fontSizePt.toInt()} pt", style = MonoLabelStyle)
                Slider(
                    value = activeRun.fontSizePt,
                    onValueChange = { sz -> updatePara { p -> p.copy(runs = p.runs.map { it.copy(fontSizePt = sz) }) } },
                    valueRange = 8f..32f
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = activeRun.superscript,
                        onClick = {
                            updatePara { p ->
                                p.copy(runs = p.runs.map { it.copy(superscript = !activeRun.superscript, subscript = false) })
                            }
                        },
                        label = { Text("x² Super") },
                        modifier = Modifier.testTag("doc_inspector_superscript_chip")
                    )
                    FilterChip(
                        selected = activeRun.subscript,
                        onClick = {
                            updatePara { p ->
                                p.copy(runs = p.runs.map { it.copy(subscript = !activeRun.subscript, superscript = false) })
                            }
                        },
                        label = { Text("x₂ Sub") },
                        modifier = Modifier.testTag("doc_inspector_subscript_chip")
                    )
                }
                Text("Character Spacing: ${"%.1f".format(activeRun.characterSpacingPt)} pt", style = MonoLabelStyle)
                Slider(
                    value = activeRun.characterSpacingPt,
                    onValueChange = { cs -> updatePara { p -> p.copy(runs = p.runs.map { it.copy(characterSpacingPt = cs) }) } },
                    valueRange = -1f..5f
                )
                InspectorColorSwatchRow(
                    label = "Text Color",
                    colors = DOC_TEXT_COLORS,
                    selectedArgb = activeRun.textColorArgb,
                    onSelect = { color ->
                        if (color != null) updatePara { p -> p.copy(runs = p.runs.map { it.copy(textColorArgb = color) }) }
                    }
                )
                InspectorColorSwatchRow(
                    label = "Highlight",
                    colors = DOC_HIGHLIGHT_COLORS,
                    selectedArgb = activeRun.highlightColorArgb,
                    onSelect = { color -> updatePara { p -> p.copy(runs = p.runs.map { it.copy(highlightColorArgb = color) }) } }
                )
            }

            InspectorSection("Alignment & Spacing") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(DocAlignment.entries) { align ->
                        FilterChip(
                            selected = selectedBlock.alignment == align,
                            onClick = { updatePara { it.copy(alignment = align) } },
                            label = { Text(align.label) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = selectedBlock.indentLevel > 0,
                        onClick = { updatePara { it.copy(indentLevel = (it.indentLevel - 1).coerceAtLeast(0)) } },
                        modifier = Modifier.weight(1f)
                    ) { Text("Outdent") }
                    OutlinedButton(
                        enabled = selectedBlock.indentLevel < 4,
                        onClick = { updatePara { it.copy(indentLevel = (it.indentLevel + 1).coerceAtMost(4)) } },
                        modifier = Modifier.weight(1f)
                    ) { Text("Indent") }
                }
                Text("Line Spacing: ${"%.2f".format(selectedBlock.lineSpacingMultiplier)}×", style = MonoLabelStyle)
                Slider(
                    value = selectedBlock.lineSpacingMultiplier,
                    onValueChange = { ls -> updatePara { it.copy(lineSpacingMultiplier = ls) } },
                    valueRange = 1.0f..2.2f
                )
                Text("Space Before: ${selectedBlock.spaceBeforePt.toInt()} pt · After: ${selectedBlock.spaceAfterPt.toInt()} pt", style = MonoLabelStyle)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Slider(
                        value = selectedBlock.spaceBeforePt,
                        onValueChange = { v -> updatePara { it.copy(spaceBeforePt = v) } },
                        valueRange = 0f..24f,
                        modifier = Modifier.weight(1f)
                    )
                    Slider(
                        value = selectedBlock.spaceAfterPt,
                        onValueChange = { v -> updatePara { it.copy(spaceAfterPt = v) } },
                        valueRange = 0f..24f,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        is DocBlock.Table -> {
            InspectorSection("Table Style & Alignment") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(DocTableStyle.entries) { st ->
                        FilterChip(
                            selected = selectedBlock.tableStyle == st,
                            onClick = {
                                replaceSelectedBlock(
                                    selectedBlock.copy(
                                        tableStyle = st,
                                        headerFillArgb = st.defaultHeaderFillArgb,
                                        borderColorArgb = st.defaultBorderArgb
                                    )
                                )
                            },
                            label = { Text(st.label) }
                        )
                    }
                }
                InspectorToggleRow(
                    label = "Styled Header Row",
                    checked = selectedBlock.headerRow,
                    onCheckedChange = { replaceSelectedBlock(selectedBlock.copy(headerRow = it)) }
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(listOf(DocAlignment.LEFT, DocAlignment.CENTER, DocAlignment.RIGHT)) { align ->
                        FilterChip(
                            selected = selectedBlock.cellAlignment == align,
                            onClick = { replaceSelectedBlock(selectedBlock.copy(cellAlignment = align)) },
                            label = { Text("Cell ${align.label}") }
                        )
                    }
                }
                Text("Min Row Height: ${selectedBlock.rowHeightPt.toInt()} pt", style = MonoLabelStyle)
                Slider(
                    value = selectedBlock.rowHeightPt,
                    onValueChange = { h -> replaceSelectedBlock(selectedBlock.copy(rowHeightPt = h)) },
                    valueRange = 18f..48f
                )
            }

            InspectorSection("Rows, Columns & Merging") {
                val cols = selectedBlock.rows.firstOrNull()?.size ?: 1
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        enabled = selectedBlock.rows.size > 1,
                        onClick = {
                            replaceSelectedBlock(selectedBlock.copy(rows = selectedBlock.rows.dropLast(1)))
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("- Last Row") }
                    OutlinedButton(
                        enabled = cols > 1,
                        onClick = {
                            replaceSelectedBlock(
                                selectedBlock.copy(
                                    rows = selectedBlock.rows.map { it.dropLast(1) },
                                    mergedSpans = selectedBlock.mergedSpans.filter { it.startCol + it.span <= cols - 1 }
                                )
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("- Last Col") }
                }
                val hasHeaderMerge = selectedBlock.mergedSpans.any { it.row == 0 && it.startCol == 0 && it.span > 1 }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(
                        enabled = cols >= 2 && !hasHeaderMerge,
                        onClick = {
                            val nextMerges = selectedBlock.mergedSpans + DocTableMergeSpan(row = 0, startCol = 0, span = 2)
                            replaceSelectedBlock(selectedBlock.copy(mergedSpans = nextMerges))
                        },
                        modifier = Modifier.weight(1f).testTag("doc_table_merge_btn")
                    ) { Text("Merge Top 2") }
                    OutlinedButton(
                        enabled = selectedBlock.mergedSpans.isNotEmpty(),
                        onClick = {
                            replaceSelectedBlock(selectedBlock.copy(mergedSpans = emptyList()))
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Split All") }
                }
            }
        }

        is DocBlock.Image -> {
            InspectorSection("Image Placement & Alt Text") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(listOf(DocAlignment.LEFT, DocAlignment.CENTER, DocAlignment.RIGHT)) { align ->
                        FilterChip(
                            selected = selectedBlock.alignment == align,
                            onClick = { replaceSelectedBlock(selectedBlock.copy(alignment = align)) },
                            label = { Text(align.label) }
                        )
                    }
                }
                Text("Width: ${(selectedBlock.widthFraction * 100).toInt()}%", style = MonoLabelStyle)
                Slider(
                    value = selectedBlock.widthFraction,
                    onValueChange = { w -> replaceSelectedBlock(selectedBlock.copy(widthFraction = w)) },
                    valueRange = 0.25f..1.0f
                )
                OutlinedTextField(
                    value = selectedBlock.altText,
                    onValueChange = { alt -> replaceSelectedBlock(selectedBlock.copy(altText = alt)) },
                    label = { Text("Accessibility Alt Text") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FilledTonalButton(
                    onClick = onReplaceSelectedImage,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Replace Image")
                }
            }

            InspectorSection("Crop Image") {
                Text(
                    "Top ${(selectedBlock.cropTopFraction * 100).toInt()}% · Bottom ${(selectedBlock.cropBottomFraction * 100).toInt()}%",
                    style = MonoLabelStyle
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Slider(
                        value = selectedBlock.cropTopFraction,
                        onValueChange = { v -> replaceSelectedBlock(selectedBlock.copy(cropTopFraction = v)) },
                        valueRange = 0f..0.35f,
                        modifier = Modifier.weight(1f)
                    )
                    Slider(
                        value = selectedBlock.cropBottomFraction,
                        onValueChange = { v -> replaceSelectedBlock(selectedBlock.copy(cropBottomFraction = v)) },
                        valueRange = 0f..0.35f,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    "Left ${(selectedBlock.cropLeftFraction * 100).toInt()}% · Right ${(selectedBlock.cropRightFraction * 100).toInt()}%",
                    style = MonoLabelStyle
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Slider(
                        value = selectedBlock.cropLeftFraction,
                        onValueChange = { v -> replaceSelectedBlock(selectedBlock.copy(cropLeftFraction = v)) },
                        valueRange = 0f..0.35f,
                        modifier = Modifier.weight(1f)
                    )
                    Slider(
                        value = selectedBlock.cropRightFraction,
                        onValueChange = { v -> replaceSelectedBlock(selectedBlock.copy(cropRightFraction = v)) },
                        valueRange = 0f..0.35f,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        is DocBlock.TableOfContents -> {
            InspectorSection("Table of Contents") {
                OutlinedTextField(
                    value = selectedBlock.title,
                    onValueChange = { t -> replaceSelectedBlock(selectedBlock.copy(title = t)) },
                    label = { Text("TOC Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1, 2, 3).forEach { lvl ->
                        FilterChip(
                            selected = selectedBlock.maxHeadingLevel == lvl,
                            onClick = { replaceSelectedBlock(selectedBlock.copy(maxHeadingLevel = lvl)) },
                            label = { Text("Up to H$lvl") }
                        )
                    }
                }
            }
        }

        is DocBlock.PageBreak, null -> Unit
    }

    // 2. Page Layout, Borders & Headers
    InspectorSection("Page Layout & Borders") {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(DocPageSize.entries) { sz ->
                FilterChip(
                    selected = model.pageSettings.pageSize == sz,
                    onClick = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(pageSize = sz))) },
                    label = { Text(sz.label) }
                )
            }
        }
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
        InspectorToggleRow(
            label = "Page Border",
            checked = model.pageSettings.pageBorderEnabled,
            onCheckedChange = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(pageBorderEnabled = it))) }
        )
        InspectorToggleRow(
            label = "Different First Page Header",
            checked = model.pageSettings.differentFirstPage,
            onCheckedChange = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(differentFirstPage = it))) }
        )
        if (model.pageSettings.differentFirstPage) {
            OutlinedTextField(
                value = model.pageSettings.firstPageHeaderText,
                onValueChange = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(firstPageHeaderText = it))) },
                label = { Text("First Page Header") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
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
        InspectorToggleRow(
            label = "Show Page Numbers",
            checked = model.pageSettings.showPageNumbers,
            onCheckedChange = { onUpdateModel(model.copy(pageSettings = model.pageSettings.copy(showPageNumbers = it))) }
        )
    }

    // 3. Footnotes & Review Comments
    InspectorSection("Footnotes (${model.footnotes.size}) & Comments (${model.comments.size})") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newFootnoteText,
                onValueChange = { newFootnoteText = it },
                label = { Text("Add footnote") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                enabled = newFootnoteText.isNotBlank(),
                onClick = {
                    val nextNum = (model.footnotes.maxOfOrNull { it.number } ?: 0) + 1
                    val fn = DocFootnote(
                        number = nextNum,
                        anchorBlockId = selectedBlock?.id.orEmpty(),
                        text = newFootnoteText.trim()
                    )
                    onUpdateModel(model.copy(footnotes = model.footnotes + fn))
                    newFootnoteText = ""
                }
            ) { Text("+") }
        }
        model.footnotes.forEach { fn ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("[${fn.number}] ${fn.text}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 2)
                IconButton(
                    onClick = { onUpdateModel(model.copy(footnotes = model.footnotes.filterNot { it.id == fn.id })) },
                    modifier = Modifier.size(28.dp)
                ) { Icon(Icons.Outlined.Close, "Remove footnote", Modifier.size(16.dp)) }
            }
        }

        HorizontalDivider()
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newCommentText,
                onValueChange = { newCommentText = it },
                label = { Text("Add review comment") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                enabled = newCommentText.isNotBlank(),
                onClick = {
                    val cmt = DocComment(
                        anchorBlockId = selectedBlock?.id.orEmpty(),
                        author = model.properties.author.ifBlank { "Reviewer" },
                        text = newCommentText.trim()
                    )
                    onUpdateModel(model.copy(comments = model.comments + cmt))
                    newCommentText = ""
                }
            ) { Text("+") }
        }
        model.comments.forEach { c ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "${c.author} · ${if (c.resolved) "Resolved" else "Open"}",
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(c.text, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(
                        onClick = {
                            onUpdateModel(
                                model.copy(comments = model.comments.map { if (it.id == c.id) it.copy(resolved = !it.resolved) else it })
                            )
                        },
                        modifier = Modifier.size(28.dp)
                    ) { Icon(Icons.Outlined.CheckCircle, "Toggle resolved", Modifier.size(16.dp)) }
                    IconButton(
                        onClick = { onUpdateModel(model.copy(comments = model.comments.filterNot { it.id == c.id })) },
                        modifier = Modifier.size(28.dp)
                    ) { Icon(Icons.Outlined.DeleteOutline, "Delete comment", Modifier.size(16.dp)) }
                }
            }
        }
    }

    // 4. Document Properties, Outline & Quick Actions
    InspectorSection("Document Properties & Outline") {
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
        val outline = remember(model.blocks) { model.outline() }
        if (outline.isNotEmpty()) {
            Text("Headings Outline", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            outline.forEach { entry ->
                Text(
                    "${"  ".repeat((entry.headingLevel - 1).coerceAtLeast(0))}H${entry.headingLevel} · ${entry.title}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onJumpToBlock(entry.blockIndex) }
                        .padding(vertical = 3.dp)
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenTemplates, modifier = Modifier.weight(1f)) { Text("Templates") }
            OutlinedButton(onClick = onOpenHistory, modifier = Modifier.weight(1f)) { Text("History") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onRequestExport("md") }, modifier = Modifier.weight(1f)) { Text("Markdown") }
            OutlinedButton(onClick = { onRequestExport("txt") }, modifier = Modifier.weight(1f)) { Text("Plain Text") }
        }
    }
}
