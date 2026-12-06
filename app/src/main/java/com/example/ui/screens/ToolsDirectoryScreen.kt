package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.*
import com.example.ui.components.LocalContinueInTool
import com.example.ui.components.LocalStudioSessionManager
import com.example.ui.theme.MonoLabelStyle

@Composable
fun ToolsDirectoryScreen(
    favoriteToolIds: Set<String>,
    onToggleFavorite: (PdfToolId) -> Unit,
    onOpenToolTarget: (StudioToolTarget) -> Unit
) {
    val sessionManager = LocalStudioSessionManager.current
    val continueInTool = LocalContinueInTool.current
    val sessionState = sessionManager?.state?.collectAsStateWithLifecycle()?.value
    val activeDoc = sessionState?.activeDocument

    var searchQuery by remember { mutableStateOf("") }
    var selectedSuite by remember { mutableStateOf<StudioSuiteCategory?>(null) }
    var filterCompatibleOnly by remember { mutableStateOf(false) }
    var showRoadmap by remember { mutableStateOf(false) }

    val compatibleIds = remember(activeDoc?.name) {
        if (activeDoc == null) emptySet()
        else StudioCapabilityRegistry.compatibleToolsForFile(activeDoc.name).map { it.id }.toSet()
    }

    val filteredTools = remember(searchQuery, selectedSuite, filterCompatibleOnly, compatibleIds) {
        val base = UnifiedStudioCatalog.search(searchQuery, selectedSuite)
        if (filterCompatibleOnly && compatibleIds.isNotEmpty()) base.filter { it.id in compatibleIds } else base
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 980.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Studio Tools", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${UnifiedStudioCatalog.allTools.size} local offline tools · shared profiles · verified output review",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (activeDoc != null) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.AttachFile, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Active file ready to auto-attach", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text(activeDoc.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            FilterChip(
                                selected = filterCompatibleOnly,
                                onClick = { filterCompatibleOnly = !filterCompatibleOnly },
                                label = { Text("Compatible (${compatibleIds.size})") }
                            )
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search tools (“docx”, “formula”, “slides”, “compress”, “redact”, “zip”)…") },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = "Search tools") },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedContainerColor = MaterialTheme.colorScheme.surface
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("tools_search_input")
                )
            }

            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = selectedSuite == null,
                            onClick = { selectedSuite = null },
                            label = { Text("All (${UnifiedStudioCatalog.allTools.size})") }
                        )
                    }
                    items(StudioSuiteCategory.entries) { suite ->
                        val count = remember(suite) { UnifiedStudioCatalog.allTools.count { it.suite == suite } }
                        FilterChip(
                            selected = selectedSuite == suite,
                            onClick = { selectedSuite = if (selectedSuite == suite) null else suite },
                            leadingIcon = { Icon(suite.icon, null, Modifier.size(16.dp)) },
                            label = { Text("${suite.shortTitle} ($count)") },
                            modifier = Modifier.testTag("suite_chip_${suite.id}")
                        )
                    }
                }
            }

            if (filteredTools.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "No tools matched \"$searchQuery\". Clear filters or try broader keywords.",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(18.dp)
                        )
                    }
                }
            } else {
                items(filteredTools, key = { it.id }) { tool ->
                    val pdfTarget = tool.target as? StudioToolTarget.PdfTool
                    val isFav = pdfTarget != null && pdfTarget.toolId.name in favoriteToolIds
                    val isCompatibleWithActive = activeDoc != null && tool.id in compatibleIds
                    val reg = remember(tool.id) { StudioCapabilityRegistry.registrationFor(tool.id) }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            if (isCompatibleWithActive && filterCompatibleOnly) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                            else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (isCompatibleWithActive && activeDoc != null && continueInTool != null) {
                                    continueInTool(tool.target, activeDoc.id)
                                } else {
                                    onOpenToolTarget(tool.target)
                                }
                            }
                            .testTag("tool_entry_${tool.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(13.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = tool.suite.accent.copy(alpha = 0.14f)
                            ) {
                                Icon(
                                    imageVector = tool.icon,
                                    contentDescription = tool.title,
                                    tint = tool.suite.accent,
                                    modifier = Modifier.padding(9.dp).size(20.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        tool.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = tool.suite.accent.copy(alpha = 0.12f)
                                    ) {
                                        Text(
                                            tool.suite.shortTitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tool.suite.accent,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (reg?.supportsReusableProfile == true) {
                                        Icon(
                                            Icons.Outlined.Tune,
                                            contentDescription = "Supports reusable presets",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                                Text(
                                    tool.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${tool.inputFormats} → ${tool.outputFormats}",
                                    style = MonoLabelStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (pdfTarget != null) {
                                IconButton(onClick = { onToggleFavorite(pdfTarget.toolId) }) {
                                    Icon(
                                        imageVector = if (isFav) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                                        contentDescription = if (isFav) "Unpin tool" else "Pin tool",
                                        tint = if (isFav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Honest Architecture Disclosure: Planned Future Studio Extension Points
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showRoadmap = !showRoadmap }
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Extension, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Text("Format Fidelity & Planned Extensions", style = MaterialTheme.typography.titleSmall)
                            }
                            Icon(if (showRoadmap) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = "Toggle format extensions")
                        }
                        if (showRoadmap) {
                            Text(
                                "Forge Studio 2.8 provides offline local editing for PDF, DOCX/Markdown/Text, XLSX/CSV/TSV, PPTX, multi-layer Image, multi-track Video, multi-track Audio, and ZIP archives. Unsupported legacy binary formats and advanced OOXML features are disclosed transparently:",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            StudioCapabilityRegistry.futureStudios.forEach { ext ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(ext.title, style = MaterialTheme.typography.labelLarge)
                                        Text(ext.currentSupportNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            "Planned: ${ext.plannedCapabilities.joinToString(" · ")}",
                                            style = MonoLabelStyle,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}
