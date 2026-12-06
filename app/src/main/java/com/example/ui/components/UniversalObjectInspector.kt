package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.StudioWindowWidthClass

/**
 * Shared contextual editing target descriptor for the Universal Object Inspector.
 * Adapts across Document, Spreadsheet, and Presentation studios without cluttering the main canvas.
 */
data class InspectorTargetDescriptor(
    val objectKindLabel: String,
    val title: String,
    val subtitle: String = "",
    val icon: ImageVector = Icons.Outlined.Tune
)

/**
 * Adaptive Universal Object Inspector shell shared across all Forge Studio 2.6 workspaces:
 * - On Expanded screens (tablets/desktops): renders a docked contextual side inspector (360.dp)
 * - On Medium screens (large phones landscape / foldables): renders a docked side inspector (312.dp)
 * - On Compact screens (phones portrait): renders a contextual ModalBottomSheet that preserves
 *   the active selection when opened or dismissed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UniversalInspectorScaffold(
    isInspectorOpen: Boolean,
    onDismissInspector: () -> Unit,
    target: InspectorTargetDescriptor,
    modifier: Modifier = Modifier,
    headerActions: @Composable RowScope.() -> Unit = {},
    onReset: (() -> Unit)? = null,
    canUndo: Boolean = false,
    canRedo: Boolean = false,
    onUndo: (() -> Unit)? = null,
    onRedo: (() -> Unit)? = null,
    validationBanner: Pair<String, InspectorBannerSeverity>? = null,
    inspectorContent: @Composable ColumnScope.() -> Unit,
    workspaceContent: @Composable BoxScope.() -> Unit
) {
    val windowClass = LocalStudioWindowClass.current
    val useSidePane = windowClass != StudioWindowWidthClass.COMPACT
    val sidePaneWidth = if (windowClass == StudioWindowWidthClass.EXPANDED) 360.dp else 312.dp

    Row(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            workspaceContent()
        }

        if (useSidePane) {
            AnimatedVisibility(
                visible = isInspectorOpen,
                enter = expandHorizontally(),
                exit = shrinkHorizontally()
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 2.dp,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .width(sidePaneWidth)
                        .fillMaxHeight()
                        .testTag("universal_inspector_side_pane")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("studio_inspector_side_pane")
                    ) {
                        InspectorHeaderBar(
                            target = target,
                            onClose = onDismissInspector,
                            onReset = onReset,
                            actions = headerActions
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (validationBanner != null) {
                                InspectorValidationBanner(
                                    message = validationBanner.first,
                                    severity = validationBanner.second
                                )
                            }
                            if (onUndo != null && onRedo != null) {
                                InspectorUndoRedoBar(
                                    canUndo = canUndo,
                                    canRedo = canRedo,
                                    onUndo = onUndo,
                                    onRedo = onRedo
                                )
                            }
                            inspectorContent()
                        }
                    }
                }
            }
        }
    }

    if (!useSidePane && isInspectorOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismissInspector,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.testTag("universal_inspector_bottom_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .heightIn(max = 580.dp)
                    .testTag("studio_inspector_bottom_sheet")
            ) {
                InspectorHeaderBar(
                    target = target,
                    onClose = onDismissInspector,
                    onReset = onReset,
                    actions = headerActions
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (validationBanner != null) {
                        InspectorValidationBanner(
                            message = validationBanner.first,
                            severity = validationBanner.second
                        )
                    }
                    if (onUndo != null && onRedo != null) {
                        InspectorUndoRedoBar(
                            canUndo = canUndo,
                            canRedo = canRedo,
                            onUndo = onUndo,
                            onRedo = onRedo
                        )
                    }
                    inspectorContent()
                }
            }
        }
    }
}

@Composable
private fun InspectorHeaderBar(
    target: InspectorTargetDescriptor,
    onClose: () -> Unit,
    onReset: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Icon(
                imageVector = target.icon,
                contentDescription = target.objectKindLabel,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(8.dp).size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = target.objectKindLabel.uppercase(),
                style = MonoLabelStyle,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = target.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            if (target.subtitle.isNotBlank()) {
                Text(
                    text = target.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
        actions()
        if (onReset != null) {
            IconButton(
                onClick = onReset,
                modifier = Modifier.testTag("studio_inspector_reset_btn")
            ) {
                Icon(Icons.Outlined.RestartAlt, contentDescription = "Reset ${target.title}")
            }
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.testTag("universal_inspector_close_btn")
        ) {
            Icon(Icons.Outlined.Close, contentDescription = "Close inspector")
        }
    }
}

@Composable
fun InspectorSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            content()
        }
    }
}

@Composable
fun InspectorColorSwatchRow(
    label: String,
    colors: List<Pair<String, Long?>>,
    selectedArgb: Long?,
    onSelect: (Long?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(colors) { (name, argb) ->
                val isSelected = selectedArgb == argb
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (argb != null) Color(argb) else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            shape = CircleShape
                        )
                        .clickable { onSelect(argb) },
                    contentAlignment = Alignment.Center
                ) {
                    if (argb == null) {
                        Icon(
                            Icons.Outlined.Block,
                            contentDescription = name,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (isSelected) {
                        Icon(
                            Icons.Outlined.Check,
                            contentDescription = name,
                            modifier = Modifier.size(16.dp),
                            tint = if (argb == 0xFFFFFFFFL || argb == 0xFFF8FAFCL || argb == 0xFFFEF08AL) Color.Black else Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun InspectorToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * Collapsible inspector section with animated expand/collapse for dense property panels.
 */
@Composable
fun InspectorExpandableSection(
    title: String,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = true,
    badgeText: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember(title) { mutableStateOf(initiallyExpanded) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("inspector_section_${title.lowercase().replace(Regex("[^a-z0-9]+"), "_")}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (!badgeText.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = badgeText,
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content
                )
            }
        }
    }
}

/**
 * Shared precision numeric stepper for exact numeric adjustments with optional reset to default.
 */
@Composable
fun InspectorNumericStepper(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float = 1f,
    unitSuffix: String = "",
    decimals: Int = 0,
    defaultValue: Float? = null,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val formatted = remember(value, decimals, unitSuffix) {
        val pattern = if (decimals <= 0) "%.0f" else "%.${decimals}f"
        String.format(java.util.Locale.US, pattern, value) + unitSuffix
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilledTonalIconButton(
                    onClick = { onValueChange((value - step).coerceIn(valueRange)) },
                    enabled = value > valueRange.start,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Outlined.Remove, contentDescription = "Decrease $label", modifier = Modifier.size(16.dp))
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = formatted,
                        style = MonoLabelStyle,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
                FilledTonalIconButton(
                    onClick = { onValueChange((value + step).coerceIn(valueRange)) },
                    enabled = value < valueRange.endInclusive,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = "Increase $label", modifier = Modifier.size(16.dp))
                }
                if (defaultValue != null && kotlin.math.abs(value - defaultValue) > (step * 0.05f)) {
                    IconButton(
                        onClick = { onValueChange(defaultValue) },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Outlined.RestartAlt,
                            contentDescription = "Reset $label",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Shared inspector reset row for clearing edits on the active object or section cleanly.
 */
@Composable
fun InspectorResetRow(
    label: String = "Reset properties to default",
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onReset,
        modifier = modifier
            .fillMaxWidth()
            .testTag("inspector_reset_btn"),
        shape = RoundedCornerShape(10.dp)
    ) {
        Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

enum class InspectorBannerSeverity { INFO, WARNING, ERROR }

/**
 * Contextual inline validation/capability banner for the shared inspector.
 */
@Composable
fun InspectorValidationBanner(
    message: String,
    severity: InspectorBannerSeverity = InspectorBannerSeverity.INFO,
    modifier: Modifier = Modifier
) {
    val containerColor = when (severity) {
        InspectorBannerSeverity.INFO -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
        InspectorBannerSeverity.WARNING -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f)
        InspectorBannerSeverity.ERROR -> MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = when (severity) {
        InspectorBannerSeverity.INFO -> MaterialTheme.colorScheme.onSecondaryContainer
        InspectorBannerSeverity.WARNING -> MaterialTheme.colorScheme.onTertiaryContainer
        InspectorBannerSeverity.ERROR -> MaterialTheme.colorScheme.onErrorContainer
    }
    val icon = when (severity) {
        InspectorBannerSeverity.INFO -> Icons.Outlined.Info
        InspectorBannerSeverity.WARNING -> Icons.Outlined.WarningAmber
        InspectorBannerSeverity.ERROR -> Icons.Outlined.ErrorOutline
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        modifier = modifier
            .fillMaxWidth()
            .testTag("inspector_validation_banner")
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(18.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/**
 * Compact Undo / Redo action strip usable inside any inspector header or footer.
 */
@Composable
fun InspectorUndoRedoBar(
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(
            onClick = onUndo,
            enabled = canUndo,
            modifier = Modifier
                .weight(1f)
                .testTag("inspector_undo_btn")
        ) {
            Icon(Icons.Outlined.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Undo")
        }
        OutlinedButton(
            onClick = onRedo,
            enabled = canRedo,
            modifier = Modifier
                .weight(1f)
                .testTag("inspector_redo_btn")
        ) {
            Icon(Icons.Outlined.Redo, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Redo")
        }
    }
}

