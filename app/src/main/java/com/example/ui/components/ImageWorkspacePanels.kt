package com.example.ui.components

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.ImageAspectPreset
import com.example.engine.ImageFilterPreset
import com.example.engine.ImageLayerCompositor
import com.example.engine.PdfValidationAndIo
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun ImageLayerPanel(
    project: ImageProjectModel,
    compositor: ImageLayerCompositor,
    workspaceImages: List<WorkspaceDocumentEntity>,
    maskPreviewLayerId: String?,
    onToggleMaskPreview: (String?) -> Unit,
    onUpdateProject: (ImageProjectModel) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showRenameId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showAddImagePicker by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Add Layer Action Row
        Text("Add Layer", style = MaterialTheme.typography.titleSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FilledTonalButton(
                    onClick = { showAddImagePicker = true },
                    modifier = Modifier.testTag("img_add_raster_layer_btn")
                ) {
                    Icon(Icons.Outlined.Image, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Image")
                }
            }
            item {
                FilledTonalButton(
                    onClick = {
                        val layer = ImageLayer(
                            name = "Text ${project.layers.size + 1}",
                            kind = ImageLayerKind.TEXT,
                            textContent = "Forge Studio"
                        )
                        onUpdateProject(compositor.addLayer(project, layer))
                    },
                    modifier = Modifier.testTag("img_add_text_layer_btn")
                ) {
                    Icon(Icons.Outlined.Title, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Text")
                }
            }
            item {
                FilledTonalButton(
                    onClick = {
                        val layer = ImageLayer(
                            name = "Color Fill ${project.layers.size + 1}",
                            kind = ImageLayerKind.SOLID_FILL,
                            opacity = 0.35f,
                            blendMode = ImageBlendMode.OVERLAY,
                            fillColorArgb = AndroidColor.rgb(37, 99, 235)
                        )
                        onUpdateProject(compositor.addLayer(project, layer))
                    },
                    modifier = Modifier.testTag("img_add_fill_layer_btn")
                ) {
                    Icon(Icons.Outlined.FormatColorFill, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Fill")
                }
            }
            item {
                FilledTonalButton(
                    onClick = {
                        val layer = ImageLayer(
                            name = "Adjust ${project.layers.size + 1}",
                            kind = ImageLayerKind.ADJUSTMENT,
                            adjustments = LayerAdjustmentSpec(contrast = 1.15f, saturation = 1.15f)
                        )
                        onUpdateProject(compositor.addLayer(project, layer))
                    },
                    modifier = Modifier.testTag("img_add_adjust_layer_btn")
                ) {
                    Icon(Icons.Outlined.Tune, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Adjustment")
                }
            }
            item {
                FilledTonalButton(
                    onClick = {
                        val layer = ImageLayer(
                            name = "Shape ${project.layers.size + 1}",
                            kind = ImageLayerKind.SHAPE,
                            fillColorArgb = AndroidColor.rgb(224, 90, 43),
                            opacity = 0.7f
                        )
                        onUpdateProject(compositor.addLayer(project, layer))
                    }
                ) {
                    Icon(Icons.Outlined.Category, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Shape")
                }
            }
        }

        // Layer Groups strip
        if (project.groups.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(project.groups, key = { it.id }) { grp ->
                    FilterChip(
                        selected = grp.visible,
                        onClick = { onUpdateProject(compositor.toggleGroupVisibility(project, grp.id)) },
                        leadingIcon = {
                            Icon(
                                if (grp.visible) Icons.Outlined.Folder else Icons.Outlined.VisibilityOff,
                                null,
                                Modifier.size(16.dp)
                            )
                        },
                        label = { Text(grp.name) }
                    )
                }
            }
        }

        // Layer Stack (top-most shown first)
        Text("Layer Stack (${project.layers.size})", style = MaterialTheme.typography.titleSmall)
        project.layers.asReversed().forEach { layer ->
            val isActive = layer.id == project.activeLayer?.id
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    1.dp,
                    if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onUpdateProject(project.copy(activeLayerId = layer.id)) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = {
                            onUpdateProject(compositor.updateLayer(project, layer.id) { it.copy(visible = !it.visible) })
                        }
                    ) {
                        Icon(
                            if (layer.visible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                            contentDescription = "Toggle layer visibility",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(layer.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            buildString {
                                append("${layer.kind.label} · ${(layer.opacity * 100).roundToInt()}% · ${layer.blendMode.label}")
                                if (layer.mask != null && layer.mask.enabled) append(" · Mask")
                                if (layer.groupId != null) append(" · Grouped")
                            },
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { onUpdateProject(compositor.reorderLayer(project, layer.id, moveUp = true)) }) {
                        Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = "Move layer up", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { onUpdateProject(compositor.reorderLayer(project, layer.id, moveUp = false)) }) {
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Move layer down", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { onUpdateProject(compositor.duplicateLayer(project, layer.id)) }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Duplicate layer", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { showRenameId = layer.id; renameText = layer.name }) {
                        Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = "Rename layer", modifier = Modifier.size(18.dp))
                    }
                    if (project.layers.size > 1) {
                        IconButton(onClick = { onUpdateProject(compositor.deleteLayer(project, layer.id)) }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete layer", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // Active Layer Properties
        val active = project.activeLayer
        if (active != null) {
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Active: ${active.name}", style = MaterialTheme.typography.titleSmall)
                if (project.layers.size >= 2) {
                    TextButton(onClick = {
                        val topTwo = project.layers.takeLast(2).map { it.id }.toSet()
                        onUpdateProject(compositor.groupLayers(project, topTwo, "Group ${project.groups.size + 1}"))
                    }) { Text("Group Top 2") }
                }
            }

            ImageLabeledSlider("Opacity", active.opacity, 0f..1f, "${(active.opacity * 100).roundToInt()}%") { v ->
                onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(opacity = v) })
            }

            Text("Blend Mode", style = MaterialTheme.typography.labelLarge)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(ImageBlendMode.entries) { mode ->
                    FilterChip(
                        selected = active.blendMode == mode,
                        onClick = { onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(blendMode = mode) }) },
                        label = { Text(mode.label) }
                    )
                }
            }

            // Layer Transform controls
            ImageLabeledSlider("Layer Scale", active.scaleX, 0.2f..2.5f, "%.2fx".format(active.scaleX)) { v ->
                onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(scaleX = v, scaleY = v) })
            }
            ImageLabeledSlider("Layer Rotate", active.rotationDeg, -180f..180f, "${active.rotationDeg.roundToInt()}°") { v ->
                onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(rotationDeg = v) })
            }
            ImageLabeledSlider("Offset X", active.offsetXRatio, -0.6f..0.6f, "${(active.offsetXRatio * 100).roundToInt()}%") { v ->
                onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(offsetXRatio = v) })
            }
            ImageLabeledSlider("Offset Y", active.offsetYRatio, -0.6f..0.6f, "${(active.offsetYRatio * 100).roundToInt()}%") { v ->
                onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(offsetYRatio = v) })
            }

            // Layer Alignment & Merge/Flatten (Forge Studio 2.8)
            Text("Align Layer", style = MaterialTheme.typography.labelLarge)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(ImageLayerCompositor.ImageLayerAlignMode.entries) { alignMode ->
                    AssistChip(
                        onClick = { onUpdateProject(compositor.alignLayerToCanvas(project, active.id, alignMode)) },
                        label = { Text(alignMode.label) },
                        modifier = Modifier.testTag("img_align_${alignMode.name.lowercase()}_btn")
                    )
                }
            }
            if (project.layers.size > 1) {
                val activeIdx = project.layers.indexOfFirst { it.id == active.id }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = activeIdx > 0,
                        onClick = {
                            scope.launch {
                                compositor.mergeLayerDown(project, active.id, context.cacheDir)
                                    .onSuccess { onUpdateProject(it) }
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("img_merge_down_btn")
                    ) { Text("Merge Down") }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                compositor.flattenVisibleLayers(project, context.cacheDir)
                                    .onSuccess { onUpdateProject(it) }
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("img_flatten_layers_btn")
                    ) { Text("Flatten All") }
                }
            }

            // Content controls for Text / Fill / Shape layers
            if (active.kind == ImageLayerKind.TEXT) {
                OutlinedTextField(
                    value = active.textContent,
                    onValueChange = { txt ->
                        onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(textContent = txt) })
                    },
                    label = { Text("Text Layer Content") },
                    modifier = Modifier.fillMaxWidth()
                )
                ImageLabeledSlider("Text Size", active.textSizeRatio, 0.03f..0.22f, "${(active.textSizeRatio * 100).roundToInt()}%") { v ->
                    onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(textSizeRatio = v) })
                }
                ColorSwatchRow(selectedArgb = active.textColorArgb) { c ->
                    onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(textColorArgb = c) })
                }
            } else if (active.kind == ImageLayerKind.SOLID_FILL || active.kind == ImageLayerKind.SHAPE) {
                ColorSwatchRow(selectedArgb = active.fillColorArgb) { c ->
                    onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(fillColorArgb = c) })
                }
                if (active.kind == ImageLayerKind.SHAPE) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !active.shapeIsEllipse,
                            onClick = { onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(shapeIsEllipse = false) }) },
                            label = { Text("Rectangle") }
                        )
                        FilterChip(
                            selected = active.shapeIsEllipse,
                            onClick = { onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(shapeIsEllipse = true) }) },
                            label = { Text("Ellipse") }
                        )
                    }
                }
            }

            // Layer Mask actions
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = {
                        val updated = if (project.selection != null) {
                            compositor.convertSelectionToMask(project, active.id)
                        } else {
                            compositor.updateLayer(project, active.id) {
                                it.copy(mask = LayerMaskSpec(enabled = true, shape = SelectionShapeKind.ELLIPSE))
                            }
                        }
                        onUpdateProject(updated)
                    }
                ) { Text(if (active.mask == null) "Add Mask" else "Update Mask") }
                if (active.mask != null) {
                    OutlinedButton(onClick = {
                        onUpdateProject(compositor.updateLayer(project, active.id) {
                            it.copy(mask = it.mask?.copy(inverted = !it.mask.inverted))
                        })
                    }) { Text("Invert") }
                    OutlinedButton(onClick = {
                        onToggleMaskPreview(if (maskPreviewLayerId == active.id) null else active.id)
                    }) { Text(if (maskPreviewLayerId == active.id) "Hide Mask" else "Preview") }
                    TextButton(onClick = {
                        onToggleMaskPreview(null)
                        onUpdateProject(compositor.updateLayer(project, active.id) { it.copy(mask = null) })
                    }) { Text("Clear") }
                }
            }
        }
    }

    showRenameId?.let { id ->
        AlertDialog(
            onDismissRequest = { showRenameId = null },
            title = { Text("Rename Layer") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Layer Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    onUpdateProject(compositor.renameLayer(project, id, renameText))
                    showRenameId = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showRenameId = null }) { Text("Cancel") } }
        )
    }

    if (showAddImagePicker) {
        AlertDialog(
            onDismissRequest = { showAddImagePicker = false },
            title = { Text("Add Image Overlay Layer") },
            text = {
                if (workspaceImages.isEmpty()) {
                    Text("Import additional images into your Files library to stack them as layers.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        workspaceImages.take(8).forEach { doc ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    val layer = ImageLayer(
                                        name = doc.name.substringBeforeLast('.'),
                                        kind = ImageLayerKind.RASTER_IMAGE,
                                        sourceFilePath = doc.filePath,
                                        scaleX = 0.65f,
                                        scaleY = 0.65f
                                    )
                                    onUpdateProject(compositor.addLayer(project, layer))
                                    showAddImagePicker = false
                                }
                            ) {
                                Text(doc.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(10.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAddImagePicker = false }) { Text("Close") } }
        )
    }
}

@Composable
fun ImageSelectionAndMaskPanel(
    project: ImageProjectModel,
    compositor: ImageLayerCompositor,
    selectedShapeKind: SelectionShapeKind,
    onSelectShapeKind: (SelectionShapeKind) -> Unit,
    onUpdateProject: (ImageProjectModel) -> Unit
) {
    val sel = project.selection
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Selection Tool (drag directly on canvas)", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionShapeKind.entries.forEach { kind ->
                FilterChip(
                    selected = selectedShapeKind == kind,
                    onClick = {
                        onSelectShapeKind(kind)
                        if (sel != null) {
                            onUpdateProject(project.copy(selection = sel.copy(shape = kind)))
                        }
                    },
                    label = { Text(kind.label) }
                )
            }
        }

        if (sel == null) {
            FilledTonalButton(
                onClick = {
                    onUpdateProject(
                        project.copy(
                            selection = ImageSelection(shape = selectedShapeKind)
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Create Default ${selectedShapeKind.label} Selection") }
        } else {
            Text(
                "Active: ${sel.shape.label}${if (sel.inverted) " (Inverted)" else ""} · ${(sel.rect.width * 100).roundToInt()}% × ${(sel.rect.height * 100).roundToInt()}%",
                style = MonoLabelStyle,
                color = MaterialTheme.colorScheme.primary
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    OutlinedButton(onClick = { onUpdateProject(compositor.invertSelection(project)) }) {
                        Text("Invert")
                    }
                }
                item {
                    OutlinedButton(onClick = { onUpdateProject(compositor.expandSelection(project, 0.04f)) }) {
                        Text("Expand")
                    }
                }
                item {
                    OutlinedButton(onClick = { onUpdateProject(compositor.expandSelection(project, -0.04f)) }) {
                        Text("Contract")
                    }
                }
                item {
                    FilledTonalButton(onClick = {
                        val targetId = project.activeLayer?.id ?: return@FilledTonalButton
                        onUpdateProject(compositor.convertSelectionToMask(project, targetId))
                    }) { Text("Apply as Layer Mask") }
                }
                item {
                    FilledTonalButton(onClick = {
                        onUpdateProject(project.copy(customCropRect = sel.rect.normalized(), selection = null))
                    }) { Text("Crop to Selection") }
                }
                item {
                    TextButton(onClick = { onUpdateProject(project.copy(selection = null)) }) {
                        Text("Clear")
                    }
                }
            }
        }
    }
}

@Composable
fun ImageAdjustmentsPanel(
    adjustments: LayerAdjustmentSpec,
    layerLabel: String,
    onUpdate: (LayerAdjustmentSpec) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Adjusting: $layerLabel", style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
        Text("Filter Presets", style = MaterialTheme.typography.titleSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ImageFilterPreset.entries) { preset ->
                FilterChip(
                    selected = adjustments.filter == preset,
                    onClick = { onUpdate(adjustments.copy(filter = preset)) },
                    label = { Text(preset.label) }
                )
            }
        }
        ImageLabeledSlider("Brightness", adjustments.brightness, -80f..80f, "${adjustments.brightness.roundToInt()}") {
            onUpdate(adjustments.copy(brightness = it))
        }
        ImageLabeledSlider("Contrast", adjustments.contrast, 0.5f..1.8f, "%.2fx".format(adjustments.contrast)) {
            onUpdate(adjustments.copy(contrast = it))
        }
        ImageLabeledSlider("Exposure", adjustments.exposure, -0.8f..0.8f, "%.2f EV".format(adjustments.exposure)) {
            onUpdate(adjustments.copy(exposure = it))
        }
        ImageLabeledSlider("Saturation", adjustments.saturation, 0f..2.0f, "%.2fx".format(adjustments.saturation)) {
            onUpdate(adjustments.copy(saturation = it))
        }
        ImageLabeledSlider("Temperature", adjustments.temperature, -45f..45f, "${adjustments.temperature.roundToInt()}") {
            onUpdate(adjustments.copy(temperature = it))
        }
        ImageLabeledSlider("Tint", adjustments.tint, -45f..45f, "${adjustments.tint.roundToInt()}") {
            onUpdate(adjustments.copy(tint = it))
        }
        HorizontalDivider()
        Text("Tone Recovery & Levels", style = MaterialTheme.typography.titleSmall)
        ImageLabeledSlider("Highlights", adjustments.highlights, -100f..100f, "${adjustments.highlights.roundToInt()}") {
            onUpdate(adjustments.copy(highlights = it))
        }
        ImageLabeledSlider("Shadows", adjustments.shadows, -100f..100f, "${adjustments.shadows.roundToInt()}") {
            onUpdate(adjustments.copy(shadows = it))
        }
        ImageLabeledSlider("Black Point", adjustments.levelsBlack, 0f..0.4f, "${(adjustments.levelsBlack * 100).roundToInt()}%") {
            onUpdate(adjustments.copy(levelsBlack = it))
        }
        ImageLabeledSlider("White Point", adjustments.levelsWhite, 0.6f..1.0f, "${(adjustments.levelsWhite * 100).roundToInt()}%") {
            onUpdate(adjustments.copy(levelsWhite = it))
        }
        ImageLabeledSlider("Gamma", adjustments.levelsGamma, 0.45f..2.2f, "%.2f".format(adjustments.levelsGamma)) {
            onUpdate(adjustments.copy(levelsGamma = it))
        }
        HorizontalDivider()
        ImageLabeledSlider("Sharpen", adjustments.sharpenAmount, 0f..1f, "${(adjustments.sharpenAmount * 100).roundToInt()}%") {
            onUpdate(adjustments.copy(sharpenAmount = it))
        }
        ImageLabeledSlider("Denoise", adjustments.denoiseAmount, 0f..1f, "${(adjustments.denoiseAmount * 100).roundToInt()}%") {
            onUpdate(adjustments.copy(denoiseAmount = it))
        }
        ImageLabeledSlider("Vignette", adjustments.vignetteAmount, 0f..1f, "${(adjustments.vignetteAmount * 100).roundToInt()}%") {
            onUpdate(adjustments.copy(vignetteAmount = it))
        }
        ImageLabeledSlider("Blur Radius", adjustments.blurRadius.toFloat(), 0f..10f, "${adjustments.blurRadius}px") {
            onUpdate(adjustments.copy(blurRadius = it.roundToInt()))
        }
    }
}

@Composable
fun ImageTransformAndRetouchPanel(
    project: ImageProjectModel,
    activeRetouchKind: RetouchKind,
    retouchRadius: Float,
    resizeWidthText: String,
    onSelectRetouchKind: (RetouchKind) -> Unit,
    onChangeRetouchRadius: (Float) -> Unit,
    onResizeTextChange: (String) -> Unit,
    onUpdateProject: (ImageProjectModel) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Aspect Crop & Geometry", style = MaterialTheme.typography.titleSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ImageAspectPreset.entries) { preset ->
                FilterChip(
                    selected = project.aspectPreset == preset,
                    onClick = { onUpdateProject(project.copy(aspectPreset = preset, customCropRect = null)) },
                    label = { Text(preset.label) }
                )
            }
        }
        if (project.customCropRect != null) {
            TextButton(onClick = { onUpdateProject(project.copy(customCropRect = null)) }) {
                Text("Reset Selection Crop")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { onUpdateProject(project.copy(rotateDegrees = (project.rotateDegrees + 90) % 360)) }) {
                Icon(Icons.Outlined.RotateRight, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("90°")
            }
            OutlinedButton(onClick = { onUpdateProject(project.copy(flipHorizontal = !project.flipHorizontal)) }) { Text("Flip H") }
            OutlinedButton(onClick = { onUpdateProject(project.copy(flipVertical = !project.flipVertical)) }) { Text("Flip V") }
        }
        ImageLabeledSlider("Straighten", project.straightenDegrees, -20f..20f, "%.1f°".format(project.straightenDegrees)) {
            onUpdateProject(project.copy(straightenDegrees = it))
        }
        ImageLabeledSlider("Perspective H-Tilt", project.perspective.horizontalTilt, -0.25f..0.25f, "${(project.perspective.horizontalTilt * 100).roundToInt()}%") {
            onUpdateProject(project.copy(perspective = project.perspective.copy(horizontalTilt = it)))
        }
        ImageLabeledSlider("Perspective V-Tilt", project.perspective.verticalTilt, -0.25f..0.25f, "${(project.perspective.verticalTilt * 100).roundToInt()}%") {
            onUpdateProject(project.copy(perspective = project.perspective.copy(verticalTilt = it)))
        }
        ImageLabeledSlider("Border Frame", project.borderWidthPx.toFloat(), 0f..80f, "${project.borderWidthPx}px") {
            onUpdateProject(project.copy(borderWidthPx = it.roundToInt()))
        }
        OutlinedTextField(
            value = resizeWidthText,
            onValueChange = {
                val digits = it.filter { ch -> ch.isDigit() }
                onResizeTextChange(digits)
                onUpdateProject(project.copy(resizeMaxWidth = digits.toIntOrNull() ?: 0))
            },
            label = { Text("Resize Max Width (px, blank = original)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        HorizontalDivider()
        Text("Local Retouching (tap canvas while on Transform tab)", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RetouchKind.entries.forEach { kind ->
                FilterChip(
                    selected = activeRetouchKind == kind,
                    onClick = { onSelectRetouchKind(kind) },
                    label = { Text(kind.label) }
                )
            }
        }
        ImageLabeledSlider("Spot Brush Radius", retouchRadius, 0.015f..0.12f, "${(retouchRadius * 100).roundToInt()}%") {
            onChangeRetouchRadius(it)
        }
        if (project.retouchSpots.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${project.retouchSpots.size} retouch spot(s) applied", style = MonoLabelStyle)
                TextButton(onClick = { onUpdateProject(project.copy(retouchSpots = project.retouchSpots.dropLast(1))) }) {
                    Text("Undo Spot")
                }
            }
        }
    }
}

@Composable
fun ImageBatchProcessingPanel(
    workspaceImages: List<WorkspaceDocumentEntity>,
    selectedIds: Set<Long>,
    onToggleSelect: (Long) -> Unit,
    format: ImageExportFormat,
    onFormatChange: (ImageExportFormat) -> Unit,
    quality: Float,
    onQualityChange: (Float) -> Unit,
    maxWidthText: String,
    onMaxWidthChange: (String) -> Unit,
    stripExif: Boolean,
    onStripExifChange: (Boolean) -> Unit,
    busy: Boolean,
    progressLabel: String,
    lastReport: BatchImageReport?,
    onRunBatch: () -> Unit,
    onCancelBatch: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Batch Image Processing (${selectedIds.size} selected)", style = MaterialTheme.typography.titleSmall)
        Text(
            "Applies current active-layer adjustments, resize, format conversion & EXIF scrubbing independently to each image with per-file validation.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (workspaceImages.isEmpty()) {
            Text("No images found in your library.", style = MaterialTheme.typography.bodySmall)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                workspaceImages.take(12).forEach { doc ->
                    val checked = doc.id in selectedIds
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (checked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth().clickable { onToggleSelect(doc.id) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(checked = checked, onCheckedChange = { onToggleSelect(doc.id) })
                            Column(modifier = Modifier.weight(1f)) {
                                Text(doc.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(PdfValidationAndIo.formatBytes(doc.sizeBytes), style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ImageExportFormat.entries.forEach { fmt ->
                FilterChip(selected = format == fmt, onClick = { onFormatChange(fmt) }, label = { Text(fmt.ext.uppercase()) })
            }
        }
        ImageLabeledSlider("Batch Quality", quality, 30f..100f, "${quality.roundToInt()}%") { onQualityChange(it) }
        OutlinedTextField(
            value = maxWidthText,
            onValueChange = { onMaxWidthChange(it.filter(Char::isDigit)) },
            label = { Text("Max Width (px, blank = keep size)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = stripExif, onCheckedChange = onStripExifChange)
            Text("Strip EXIF metadata on batch outputs", style = MaterialTheme.typography.bodySmall)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy && selectedIds.isNotEmpty(),
                onClick = onRunBatch,
                modifier = Modifier.weight(1f).testTag("img_run_batch_btn")
            ) {
                Text(if (busy) progressLabel else "Process ${selectedIds.size} Image(s)")
            }
            if (busy) {
                OutlinedButton(onClick = onCancelBatch) { Text("Cancel") }
            }
        }

        lastReport?.let { rep ->
            StudioTonalPanel {
                Text(
                    if (rep.allSucceededAndValidated) "Batch Complete · ${rep.succeededCount}/${rep.items.size} Validated"
                    else "Batch Finished with Issues · ${rep.succeededCount} valid, ${rep.failedCount} failed${if (rep.cancelled) " (Cancelled)" else ""}",
                    style = MaterialTheme.typography.titleSmall
                )
                rep.items.forEach { item ->
                    Text(
                        "${if (item.succeeded && item.validated) "✓" else "✗"} ${item.sourceFile.name}: ${item.errorMessage ?: item.summary}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (item.succeeded && item.validated) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
fun ImageLabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(valueLabel, style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onValueChange, valueRange = range)
    }
}

@Composable
private fun ColorSwatchRow(selectedArgb: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(
            AndroidColor.WHITE,
            AndroidColor.BLACK,
            AndroidColor.rgb(224, 90, 43),
            AndroidColor.rgb(37, 99, 235),
            AndroidColor.rgb(16, 185, 129),
            AndroidColor.rgb(250, 204, 21)
        ).forEach { colorInt ->
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(colorInt))
                    .border(if (selectedArgb == colorInt) 3.dp else 1.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                    .clickable { onPick(colorInt) }
            )
        }
    }
}
