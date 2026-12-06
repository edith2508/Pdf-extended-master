package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.*
import com.example.engine.PresentationStudioEngine
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.MonoLabelStyle

private val SLIDE_BG_SWATCHES: List<Pair<String, Long?>> = listOf(
    "White" to 0xFFFFFFFFL,
    "Slate" to 0xFFF8FAFC,
    "Midnight" to 0xFF0F172AL,
    "Navy" to 0xFF1E3A8AL,
    "Forest" to 0xFF064E3BL,
    "Warm" to 0xFFFFF7EDL
)

private val ELEMENT_COLOR_SWATCHES: List<Pair<String, Long?>> = listOf(
    "Ink" to 0xFF0F172AL,
    "White" to 0xFFFFFFFFL,
    "Blue" to 0xFF2563EBL,
    "Orange" to 0xFFF97316L,
    "Emerald" to 0xFF059669L,
    "Rose" to 0xFFDC2626L,
    "Muted" to 0xFF64748BL
)

@Composable
fun PresentationObjectInspectorContent(
    deck: PresentationDeck,
    selectedElementIds: Set<String>,
    snapToGrid: Boolean,
    busy: Boolean,
    onToggleSnapToGrid: (Boolean) -> Unit,
    onCommitDeck: (PresentationDeck) -> Unit,
    onUpdateActiveSlide: ((SlideModel) -> SlideModel) -> Unit,
    onUpdateSelectedElement: ((SlideElement) -> SlideElement) -> Unit,
    onDeleteSelected: () -> Unit,
    onDuplicateSelected: () -> Unit,
    onAlignSelected: (SlideAlignMode) -> Unit,
    onDistributeSelected: (horizontal: Boolean) -> Unit,
    onBringToFront: () -> Unit,
    onBringForward: () -> Unit,
    onSendBackward: () -> Unit,
    onSendToBack: () -> Unit,
    onGroupSelected: () -> Unit,
    onUngroupSelected: () -> Unit,
    onReplaceImage: () -> Unit,
    onApplyTheme: (PresentationThemePreset) -> Unit,
    onApplySlideLayout: (PresentationStudioEngine.SlideArrangementPreset) -> Unit = {},
    onOpenTemplates: () -> Unit,
    onOpenHistory: () -> Unit,
    onStageExport: (String) -> Unit
) {
    val semantic = LocalStudioSemanticColors.current
    val activeSlide = deck.activeSlide
    val selectedElements = activeSlide.elements.filter { it.id in selectedElementIds }
    val primaryElement = selectedElements.firstOrNull()
    val hasGroup = selectedElements.any { it.groupId != null }

    // 1. Contextual Selected Object(s) Section
    if (primaryElement != null) {
        val headerTitle = if (selectedElements.size > 1) {
            "Selection (${selectedElements.size} Objects)"
        } else {
            when (primaryElement) {
                is SlideElement.TextBox -> "Text Box"
                is SlideElement.Shape -> "Shape (${primaryElement.kind.label})"
                is SlideElement.Image -> "Slide Image"
            }
        }
        InspectorSection(headerTitle) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onDuplicateSelected,
                    modifier = Modifier.weight(1f).testTag("slide_duplicate_elem_btn")
                ) { Text("Duplicate") }
                OutlinedButton(
                    onClick = onDeleteSelected,
                    modifier = Modifier.weight(1f).testTag("slide_delete_elem_btn")
                ) { Text("Delete", color = semantic.danger) }
            }

            // Grouping & multi-select actions
            if (selectedElements.size >= 2 || hasGroup) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(
                        enabled = selectedElements.size >= 2,
                        onClick = onGroupSelected,
                        modifier = Modifier.weight(1f).testTag("slide_group_btn")
                    ) { Text("Group") }
                    OutlinedButton(
                        enabled = hasGroup,
                        onClick = onUngroupSelected,
                        modifier = Modifier.weight(1f).testTag("slide_ungroup_btn")
                    ) { Text("Ungroup") }
                }
            }

            if (selectedElements.size == 1) {
                when (primaryElement) {
                    is SlideElement.TextBox -> {
                        OutlinedTextField(
                            value = primaryElement.text,
                            onValueChange = { txt -> onUpdateSelectedElement { (it as SlideElement.TextBox).copy(text = txt) } },
                            label = { Text("Text Content") },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth().testTag("slide_selected_text_input")
                        )
                        Text("Font Size: ${primaryElement.fontSizePt.toInt()} pt", style = MonoLabelStyle)
                        Slider(
                            value = primaryElement.fontSizePt,
                            onValueChange = { sz -> onUpdateSelectedElement { (it as SlideElement.TextBox).copy(fontSizePt = sz) } },
                            valueRange = 12f..54f
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = primaryElement.bold,
                                onClick = { onUpdateSelectedElement { (it as SlideElement.TextBox).copy(bold = !primaryElement.bold) } },
                                label = { Text("Bold", fontWeight = FontWeight.Bold) }
                            )
                            FilterChip(
                                selected = primaryElement.italic,
                                onClick = { onUpdateSelectedElement { (it as SlideElement.TextBox).copy(italic = !primaryElement.italic) } },
                                label = { Text("Italic") }
                            )
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(DocAlignment.entries.take(3)) { al ->
                                FilterChip(
                                    selected = primaryElement.align == al,
                                    onClick = { onUpdateSelectedElement { (it as SlideElement.TextBox).copy(align = al) } },
                                    label = { Text(al.label) }
                                )
                            }
                        }
                        InspectorColorSwatchRow(
                            label = "Text Color",
                            colors = ELEMENT_COLOR_SWATCHES,
                            selectedArgb = primaryElement.textColorArgb,
                            onSelect = { c ->
                                if (c != null) onUpdateSelectedElement { (it as SlideElement.TextBox).copy(textColorArgb = c) }
                            }
                        )
                    }

                    is SlideElement.Shape -> {
                        OutlinedTextField(
                            value = primaryElement.labelText,
                            onValueChange = { txt -> onUpdateSelectedElement { (it as SlideElement.Shape).copy(labelText = txt) } },
                            label = { Text("Shape Label") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(SlideShapeKind.entries) { kind ->
                                FilterChip(
                                    selected = primaryElement.kind == kind,
                                    onClick = { onUpdateSelectedElement { (it as SlideElement.Shape).copy(kind = kind) } },
                                    label = { Text(kind.label) }
                                )
                            }
                        }
                        InspectorColorSwatchRow(
                            label = "Fill Color",
                            colors = ELEMENT_COLOR_SWATCHES,
                            selectedArgb = primaryElement.fillColorArgb,
                            onSelect = { c ->
                                if (c != null) onUpdateSelectedElement {
                                    (it as SlideElement.Shape).copy(fillColorArgb = c, strokeColorArgb = c)
                                }
                            }
                        )
                    }

                    is SlideElement.Image -> {
                        OutlinedButton(
                            onClick = onReplaceImage,
                            modifier = Modifier.fillMaxWidth().testTag("slide_replace_image_btn")
                        ) {
                            Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Replace Image")
                        }
                        OutlinedTextField(
                            value = primaryElement.altText,
                            onValueChange = { alt -> onUpdateSelectedElement { (it as SlideElement.Image).copy(altText = alt) } },
                            label = { Text("Alt Text (PPTX descr)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "Horizontal Crop: ${((primaryElement.cropLeftFraction + primaryElement.cropRightFraction) * 100).toInt()}%",
                            style = MonoLabelStyle
                        )
                        Slider(
                            value = primaryElement.cropLeftFraction,
                            onValueChange = { v ->
                                onUpdateSelectedElement {
                                    (it as SlideElement.Image).copy(cropLeftFraction = v, cropRightFraction = v)
                                }
                            },
                            valueRange = 0f..0.35f
                        )
                        Text(
                            "Vertical Crop: ${((primaryElement.cropTopFraction + primaryElement.cropBottomFraction) * 100).toInt()}%",
                            style = MonoLabelStyle
                        )
                        Slider(
                            value = primaryElement.cropTopFraction,
                            onValueChange = { v ->
                                onUpdateSelectedElement {
                                    (it as SlideElement.Image).copy(cropTopFraction = v, cropBottomFraction = v)
                                }
                            },
                            valueRange = 0f..0.35f
                        )
                    }
                }

                // Geometry & Layer Order
                Text(
                    "W: ${(primaryElement.width * 100).toInt()}% · H: ${(primaryElement.height * 100).toInt()}%",
                    style = MonoLabelStyle
                )
                Slider(
                    value = primaryElement.width,
                    onValueChange = { w -> onUpdateSelectedElement { it.withSize(w, it.height) } },
                    valueRange = 0.08f..0.96f
                )
                Slider(
                    value = primaryElement.height,
                    onValueChange = { h -> onUpdateSelectedElement { it.withSize(it.width, h) } },
                    valueRange = 0.04f..0.92f
                )

                Text("Layer Order", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = onSendToBack, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Back", maxLines = 1) }
                    OutlinedButton(onClick = onSendBackward, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("-1", maxLines = 1) }
                    OutlinedButton(onClick = onBringForward, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("+1", maxLines = 1) }
                    OutlinedButton(onClick = onBringToFront, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Front", maxLines = 1) }
                }
            }

            // Alignment & Distribution
            Text("Align ${if (selectedElements.size > 1) "Objects" else "to Slide"}", style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(SlideAlignMode.entries) { mode ->
                    AssistChip(
                        onClick = { onAlignSelected(mode) },
                        label = { Text(mode.label) }
                    )
                }
            }
            if (selectedElements.size >= 3) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { onDistributeSelected(true) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Distribute H") }
                    OutlinedButton(
                        onClick = { onDistributeSelected(false) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Distribute V") }
                }
            }
        }
    }

    // 2. Slide Properties & Transition
    InspectorSection("Slide ${deck.activeSlideIndex + 1} · Style & Transition") {
        InspectorColorSwatchRow(
            label = "Background",
            colors = SLIDE_BG_SWATCHES,
            selectedArgb = activeSlide.backgroundColorArgb,
            onSelect = { c ->
                if (c != null) onUpdateActiveSlide { it.copy(backgroundColorArgb = c) }
            }
        )
        Text("Transition (Saved to PPTX)", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(SlideTransitionKind.entries) { tr ->
                FilterChip(
                    selected = activeSlide.transition == tr,
                    onClick = { onUpdateActiveSlide { it.copy(transition = tr) } },
                    label = { Text(tr.label) }
                )
            }
        }
        Text("Slide Layout Preset (Preserves Text & Images)", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(PresentationStudioEngine.SlideArrangementPreset.entries) { preset ->
                AssistChip(
                    onClick = { onApplySlideLayout(preset) },
                    label = { Text(preset.label) },
                    modifier = Modifier.testTag("slide_layout_${preset.name.lowercase()}_btn")
                )
            }
        }
        OutlinedTextField(
            value = activeSlide.sectionTitle,
            onValueChange = { sec -> onUpdateActiveSlide { it.copy(sectionTitle = sec) } },
            label = { Text("Section Header (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }

    // 3. Deck-Wide Theme & Master Settings
    InspectorSection("Deck Theme & Master") {
        OutlinedTextField(
            value = deck.title,
            onValueChange = { onCommitDeck(deck.copy(title = it)) },
            label = { Text("Deck Title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SlideAspectRatio.entries.forEach { ar ->
                FilterChip(
                    selected = deck.aspectRatio == ar,
                    onClick = { onCommitDeck(deck.copy(aspectRatio = ar)) },
                    label = { Text(ar.label) }
                )
            }
        }
        Text("Apply Deck Theme", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(PresentationThemePresets.all) { theme ->
                FilterChip(
                    selected = deck.themeId == theme.id,
                    onClick = { onApplyTheme(theme) },
                    label = { Text(theme.name) }
                )
            }
        }
        InspectorToggleRow(
            label = "Show Slide Numbers",
            checked = deck.showSlideNumbers,
            onCheckedChange = { onCommitDeck(deck.copy(showSlideNumbers = it)) }
        )
        InspectorToggleRow(
            label = "Snap to Grid & Guides",
            checked = snapToGrid,
            onCheckedChange = onToggleSnapToGrid
        )
        OutlinedTextField(
            value = deck.masterFooterText,
            onValueChange = { onCommitDeck(deck.copy(masterFooterText = it)) },
            label = { Text("Master Footer Text") },
            placeholder = { Text("e.g., Confidential · Q4 Review") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }

    // 4. Templates, History & Export
    InspectorSection("Templates, History & Export") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenTemplates, modifier = Modifier.weight(1f)) {
                Text("Templates")
            }
            OutlinedButton(onClick = onOpenHistory, modifier = Modifier.weight(1f)) {
                Text("History")
            }
        }
        Button(
            enabled = !busy,
            onClick = { onStageExport("pptx") },
            modifier = Modifier.fillMaxWidth().testTag("slide_export_pptx_btn")
        ) { Text("Review & Export PPTX") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                enabled = !busy,
                onClick = { onStageExport("pdf") },
                modifier = Modifier.weight(1f).testTag("slide_export_pdf_btn")
            ) { Text("PDF Deck") }
            OutlinedButton(
                enabled = !busy,
                onClick = { onStageExport("png") },
                modifier = Modifier.weight(1f).testTag("slide_export_png_btn")
            ) { Text("PNG Slides") }
        }
    }
}
