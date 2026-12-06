package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.ProcessingHistoryEntity
import com.example.data.local.ProjectEntity
import com.example.data.local.ProjectFileCrossRefEntity
import com.example.data.local.ProjectTaskEntity
import com.example.data.local.WorkspaceDocumentEntity
import com.example.data.local.WorkspaceRepository
import com.example.domain.model.*
import com.example.engine.ActiveOperationEntry
import com.example.engine.PdfValidationAndIo
import com.example.engine.StudioRecommendationEngine
import com.example.ui.components.LocalContinueInTool
import com.example.ui.components.LocalStudioSessionManager
import com.example.ui.components.MediaFileThumbnail
import com.example.ui.components.OfflinePrivacyBadge
import com.example.ui.components.iconForMediaCategory
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.StudioWindowWidthClass
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.WarningAmber
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun HomeScreen(
    allDocs: List<WorkspaceDocumentEntity>,
    recentDocs: List<WorkspaceDocumentEntity>,
    projects: List<ProjectEntity>,
    projectLinks: List<ProjectFileCrossRefEntity>,
    favoriteToolIds: Set<String>,
    workspaceRepo: WorkspaceRepository,
    onOpenFile: (WorkspaceDocumentEntity) -> Unit,
    onOpenToolTarget: (StudioToolTarget) -> Unit,
    onOpenProject: (Long) -> Unit,
    onOpenScanner: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenWorkflows: () -> Unit,
    onOpenAllTools: () -> Unit,
    activeOperations: List<ActiveOperationEntry> = emptyList(),
    recoverableCheckpointCount: Int = 0,
    pendingTasks: List<ProjectTaskEntity> = emptyList(),
    recentOutputs: List<ProcessingHistoryEntity> = emptyList(),
    onOpenActivity: () -> Unit = {},
    onOpenFileByPath: ((File) -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val sessionManager = LocalStudioSessionManager.current
    val continueInTool = LocalContinueInTool.current
    val windowClass = LocalStudioWindowClass.current
    val sessionState = sessionManager?.state?.collectAsStateWithLifecycle()?.value

    var searchQuery by remember { mutableStateOf("") }

    val importAnyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val activeProjId = sessionState?.activeProjectId
                workspaceRepo.importUriToWorkspace(
                    uri = uri,
                    sourceTool = "HOME_IMPORT",
                    projectId = activeProjId
                )
                    .onSuccess { doc ->
                        sessionManager?.setActiveDocument(doc)
                        val msg = if (activeProjId != null && sessionState?.activeProjectName != null) {
                            "Imported ${doc.name} into ${sessionState.activeProjectName}"
                        } else {
                            "Imported ${doc.name}"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        onOpenFile(doc)
                    }
                    .onFailure { Toast.makeText(context, it.message ?: "Import failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    val trimmedQuery = searchQuery.trim()
    val matchedTools = remember(trimmedQuery) {
        if (trimmedQuery.isEmpty()) emptyList() else UnifiedStudioCatalog.search(trimmedQuery).take(6)
    }
    val matchedFiles = remember(trimmedQuery, allDocs) {
        if (trimmedQuery.isEmpty()) emptyList()
        else allDocs.filter {
            it.name.contains(trimmedQuery, ignoreCase = true) ||
                it.tagsCsv.contains(trimmedQuery, ignoreCase = true) ||
                it.mediaCategory.contains(trimmedQuery, ignoreCase = true)
        }.take(6)
    }
    val matchedProjects = remember(trimmedQuery, projects) {
        if (trimmedQuery.isEmpty()) emptyList()
        else projects.filter {
            it.name.contains(trimmedQuery, ignoreCase = true) ||
                it.description.contains(trimmedQuery, ignoreCase = true) ||
                it.notes.contains(trimmedQuery, ignoreCase = true)
        }.take(4)
    }

    val pinnedPdfTools = remember(favoriteToolIds) {
        PdfToolId.entries.filter { it.name in favoriteToolIds }.ifEmpty {
            listOf(PdfToolId.READ_PDF, PdfToolId.MERGE_PDF, PdfToolId.COMPRESS_PDF, PdfToolId.SIGN_PDF)
        }
    }

    val linkCountByProject = remember(projectLinks) {
        projectLinks.groupingBy { it.projectId }.eachCount()
    }

    // Prefer live session document if still present in library, otherwise most recent file
    val activeContinueDoc = remember(sessionState?.activeDocument, recentDocs, allDocs) {
        val sess = sessionState?.activeDocument
        if (sess != null && allDocs.any { it.id == sess.id }) sess else recentDocs.firstOrNull()
    }

    val nextToolsForActive = remember(activeContinueDoc?.id, activeContinueDoc?.name) {
        if (activeContinueDoc == null) emptyList()
        else StudioCapabilityRegistry.recommendedNextTools(activeContinueDoc.name).take(5)
    }

    // 2.5 Deterministic Offline Contextual Suggestions (non-intrusive & dismissible)
    val recommendationEngine = remember { StudioRecommendationEngine() }
    val dismissedRecs by recommendationEngine.dismissedIds.collectAsStateWithLifecycle()
    val contextualSuggestions = remember(recentDocs, activeContinueDoc?.id, sessionState?.activeProjectId, dismissedRecs) {
        recommendationEngine.recommendForWorkspace(
            recentDocs = recentDocs,
            activeDoc = activeContinueDoc,
            activeProjectId = sessionState?.activeProjectId,
            dismissed = dismissedRecs
        )
    }

    val studioColumns = if (windowClass == StudioWindowWidthClass.EXPANDED) 3 else 2
    val busyOps = remember(activeOperations) { activeOperations.filter { it.phase.isBusy } }
    val projectNameById = remember(projects) { projects.associate { it.id to it.name } }
    val existingRecentOutputs = remember(recentOutputs) {
        recentOutputs
            .filter {
                val path = it.outputFilePath
                it.status.equals("COMPLETED", ignoreCase = true) && !path.isNullOrBlank() && File(path).exists()
            }
            .distinctBy { it.outputFilePath }
            .take(6)
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 1040.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Minimal, authoritative studio top bar — no noisy gradient hero banner
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Forge Studio",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "${allDocs.size} files · ${projects.size} projects",
                                    style = MonoLabelStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (sessionState?.activeProjectName != null) {
                                    Text(
                                        text = "· Project: ${sessionState.activeProjectName}",
                                        style = MonoLabelStyle,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            OfflinePrivacyBadge()
                            IconButton(
                                onClick = onOpenWorkflows,
                                modifier = Modifier.testTag("home_workflows_btn")
                            ) {
                                Icon(Icons.Outlined.AccountTree, contentDescription = "Workflows")
                            }
                            IconButton(
                                onClick = onOpenSettings,
                                modifier = Modifier.testTag("home_settings_btn")
                            ) {
                                Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                            }
                        }
                    }

                    // Universal Search Bar (Tools + Files + Projects)
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search tools, files, or actions (“docx”, “sheet”, “slides”, “compress pdf”)…") },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = "Universal search") },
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("universal_search_input")
                    )
                }
            }

            // Live Grouped Universal Search Results
            if (trimmedQuery.isNotEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (matchedTools.isEmpty() && matchedFiles.isEmpty() && matchedProjects.isEmpty()) {
                                Text(
                                    "No tools, files, or projects matched \"$trimmedQuery\". Try \"compress\", \"trim video\", \"zip\", or \"redact\".",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                if (matchedTools.isNotEmpty()) {
                                    Text("Tools (${matchedTools.size})", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    matchedTools.forEach { tool ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable { onOpenToolTarget(tool.target) }
                                                .padding(vertical = 8.dp, horizontal = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(tool.icon, null, tint = tool.suite.accent)
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(tool.title, style = MaterialTheme.typography.titleSmall)
                                                Text(
                                                    tool.subtitle,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Text(tool.suite.shortTitle, style = MonoLabelStyle, color = tool.suite.accent)
                                        }
                                    }
                                }
                                if (matchedFiles.isNotEmpty()) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    Text("Library Files (${matchedFiles.size})", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    matchedFiles.forEach { doc ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable { onOpenFile(doc) }
                                                .padding(vertical = 8.dp, horizontal = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(iconForMediaCategory(StudioMediaCategory.detect(doc.name, doc.mimeType)), null, tint = MaterialTheme.colorScheme.secondary)
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(doc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(
                                                    "${doc.mediaCategory} · ${PdfValidationAndIo.formatBytes(doc.sizeBytes)}",
                                                    style = MonoLabelStyle,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                                if (matchedProjects.isNotEmpty()) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    Text("Projects (${matchedProjects.size})", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    matchedProjects.forEach { proj ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable { onOpenProject(proj.id) }
                                                .padding(vertical = 8.dp, horizontal = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Outlined.Workspaces, null, tint = MaterialTheme.colorScheme.primary)
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(proj.name, style = MaterialTheme.typography.titleSmall)
                                                if (proj.description.isNotBlank()) {
                                                    Text(proj.description, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Contextual Offline Suggestions (2.5 Productivity Assistant)
            if (contextualSuggestions.isNotEmpty() && trimmedQuery.isEmpty()) {
                item {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.testTag("home_contextual_suggestions")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.TipsAndUpdates,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text("Suggested Next Actions", style = MaterialTheme.typography.titleSmall)
                            }
                            Text("Local rules", style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(contextualSuggestions, key = { it.id }) { rec ->
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.width(270.dp).testTag("suggestion_card_${rec.id}")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                rec.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            IconButton(
                                                onClick = { recommendationEngine.dismiss(rec.id) },
                                                modifier = Modifier.size(28.dp).testTag("dismiss_suggestion_${rec.id}")
                                            ) {
                                                Icon(Icons.Outlined.Close, contentDescription = "Dismiss suggestion", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                        Text(
                                            rec.reason,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        FilledTonalButton(
                                            onClick = {
                                                val docId = rec.documentId
                                                if (docId != null && continueInTool != null) {
                                                    continueInTool(rec.target, docId)
                                                } else {
                                                    onOpenToolTarget(rec.target)
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            modifier = Modifier.height(34.dp)
                                        ) {
                                            Text(rec.actionLabel, style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Quick Actions Row
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Button(
                            onClick = { importAnyLauncher.launch(arrayOf("*/*")) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("home_import_any_btn")
                        ) {
                            Icon(Icons.Outlined.UploadFile, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Import File")
                        }
                    }
                    item {
                        FilledTonalButton(
                            onClick = onOpenScanner,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("home_scan_btn")
                        ) {
                            Icon(Icons.Outlined.DocumentScanner, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Scan PDF")
                        }
                    }
                    item {
                        FilledTonalButton(
                            onClick = { onOpenToolTarget(StudioToolTarget.DocumentStudio("RICH")) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("home_new_doc_btn")
                        ) {
                            Icon(Icons.Outlined.Description, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("New Doc")
                        }
                    }
                    item {
                        FilledTonalButton(
                            onClick = { onOpenToolTarget(StudioToolTarget.SpreadsheetStudio("WORKBOOK")) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("home_new_sheet_btn")
                        ) {
                            Icon(Icons.Outlined.TableChart, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("New Sheet")
                        }
                    }
                    item {
                        FilledTonalButton(
                            onClick = { onOpenToolTarget(StudioToolTarget.PresentationStudio("DECK")) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("home_new_deck_btn")
                        ) {
                            Icon(Icons.Outlined.Slideshow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("New Slides")
                        }
                    }
                    item {
                        OutlinedButton(
                            onClick = { onOpenToolTarget(StudioToolTarget.PdfTool(PdfToolId.COMPARE_SUMMARY)) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("home_compare_files_chip")
                        ) {
                            Icon(Icons.Outlined.Compare, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Compare")
                        }
                    }
                    item {
                        OutlinedButton(
                            onClick = onOpenActivity,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("home_open_activity_chip")
                        ) {
                            Icon(Icons.Outlined.PlaylistPlay, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (busyOps.isNotEmpty() || recoverableCheckpointCount > 0) {
                                    "Activity (${busyOps.size + recoverableCheckpointCount})"
                                } else {
                                    "Batch & Queue"
                                }
                            )
                        }
                    }
                }
            }

            // Live Active Operations & Recoverable Checkpoints Strip (Forge Studio 2.7)
            if (busyOps.isNotEmpty() || recoverableCheckpointCount > 0) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (busyOps.isNotEmpty()) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        else WarningAmber.copy(alpha = 0.14f),
                        border = BorderStroke(
                            1.dp,
                            if (busyOps.isNotEmpty()) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                            else WarningAmber.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenActivity)
                            .testTag("home_activity_status_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        if (busyOps.isNotEmpty()) Icons.Outlined.Sync else Icons.Outlined.Restore,
                                        contentDescription = null,
                                        tint = if (busyOps.isNotEmpty()) MaterialTheme.colorScheme.primary else WarningAmber,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column {
                                        Text(
                                            text = when {
                                                busyOps.isNotEmpty() -> "${busyOps.size} Active Operation(s): ${busyOps.first().title}"
                                                else -> "$recoverableCheckpointCount Recoverable Workflow Checkpoint(s)"
                                            },
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = when {
                                                busyOps.isNotEmpty() -> "${busyOps.first().studioLabel} · ${busyOps.first().phase.label} · ${(busyOps.first().progress * 100).toInt()}%"
                                                else -> "Tap to resume or inspect interrupted workflow steps in Activity Center."
                                            },
                                            style = MonoLabelStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                TextButton(onClick = onOpenActivity) { Text("Open") }
                            }
                            if (busyOps.isNotEmpty()) {
                                LinearProgressIndicator(
                                    progress = { busyOps.first().progress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }

            // Active Session / Continue Working Strip with Cross-Tool Continuation Pills
            activeContinueDoc?.let { active ->
                val lineage = sessionState?.lineageByOutputDocId?.get(active.id)
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("continue_working_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onOpenFile(active) },
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MediaFileThumbnail(doc = active, width = 48.dp, height = 58.dp)
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = if (sessionState?.activeDocument?.id == active.id) "Active Workspace File" else "Continue Working",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        active.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        buildString {
                                            append("${active.mediaCategory} · ${PdfValidationAndIo.formatBytes(active.sizeBytes)}")
                                            if (lineage != null) append(" · Derived via ${lineage.toolTitle}")
                                        },
                                        style = MonoLabelStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                FilledTonalIconButton(onClick = { onOpenFile(active) }) {
                                    Icon(Icons.Outlined.ChevronRight, contentDescription = "Resume file")
                                }
                            }

                            if (nextToolsForActive.isNotEmpty()) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(nextToolsForActive, key = { it.id }) { tool ->
                                        AssistChip(
                                            onClick = {
                                                if (continueInTool != null) {
                                                    continueInTool(tool.target, active.id)
                                                } else {
                                                    onOpenToolTarget(tool.target)
                                                }
                                            },
                                            leadingIcon = { Icon(tool.icon, null, Modifier.size(16.dp), tint = tool.suite.accent) },
                                            label = { Text(tool.title) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Specialized Studios Grid (Adaptive 2 or 3 columns)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Studios", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        TextButton(onClick = onOpenAllTools) { Text("All ${UnifiedStudioCatalog.allTools.size} Tools") }
                    }

                    val studioTiles = listOf(
                        Triple("PDF Studio", "42 tools · Edit, Redact, Sign, OCR", StudioSuiteCategory.PDF to StudioToolTarget.PdfTool(PdfToolId.MERGE_PDF)),
                        Triple("Document Studio", "DOCX, Tables, TOC, Notes, Templates", StudioSuiteCategory.DOCUMENT to StudioToolTarget.DocumentStudio("RICH")),
                        Triple("Spreadsheet Studio", "XLSX/CSV, 30+ Formulas, Rules, Charts", StudioSuiteCategory.SPREADSHEET to StudioToolTarget.SpreadsheetStudio("WORKBOOK")),
                        Triple("Presentation Studio", "PPTX Slides, Guides, Themes, Groups", StudioSuiteCategory.PRESENTATION to StudioToolTarget.PresentationStudio("DECK")),
                        Triple("Image Studio", "Layers, Masks, Curves, Retouch, Batch", StudioSuiteCategory.IMAGE to StudioToolTarget.ImageStudio("ADJUST")),
                        Triple("Video Studio", "Timeline, Overlays, Audio Mix, Export", StudioSuiteCategory.VIDEO to StudioToolTarget.VideoStudio("TRIM")),
                        Triple("Audio Studio", "Multi-Track DAW, DSP, Automation, WAV", StudioSuiteCategory.AUDIO to StudioToolTarget.AudioStudio("EDIT")),
                        Triple("File Utilities", "ZIP/Unzip, SHA-256, Duplicates", StudioSuiteCategory.FILES to StudioToolTarget.FileUtilities("ZIP"))
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        studioTiles.chunked(studioColumns).forEach { rowItems ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                rowItems.forEach { (title, subtitle, suiteAndTarget) ->
                                    val (suite, target) = suiteAndTarget
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable {
                                                if (suite == StudioSuiteCategory.PDF) onOpenAllTools()
                                                else onOpenToolTarget(target)
                                            }
                                            .testTag("studio_card_${suite.id}")
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(9.dp),
                                                    color = suite.accent.copy(alpha = 0.14f)
                                                ) {
                                                    Icon(
                                                        imageVector = suite.icon,
                                                        contentDescription = title,
                                                        tint = suite.accent,
                                                        modifier = Modifier.padding(7.dp).size(19.dp)
                                                    )
                                                }
                                                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            Text(
                                                subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                repeat(studioColumns - rowItems.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            // Pinned PDF Quick Tools
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Pinned PDF Shortcuts", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(pinnedPdfTools, key = { it.name }) { tool ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.clickable { onOpenToolTarget(StudioToolTarget.PdfTool(tool)) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(tool.icon, null, tint = tool.category.accent, modifier = Modifier.size(17.dp))
                                    Text(tool.title, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }

            // Recent Projects Strip
            if (projects.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Recent Projects", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(projects.take(6), key = { it.id }) { proj ->
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .width(188.dp)
                                        .clickable { onOpenProject(proj.id) }
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Icon(Icons.Outlined.Workspaces, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(17.dp))
                                            Text(proj.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Text(
                                            "${linkCountByProject[proj.id] ?: 0} linked file(s)",
                                            style = MonoLabelStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Pending Project Deliverables (Forge Studio 2.7)
            if (pendingTasks.isNotEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(15.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_pending_tasks_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Pending Project Deliverables (${pendingTasks.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Icon(Icons.Outlined.TaskAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            }
                            pendingTasks.take(4).forEach { task ->
                                val parentName = projectNameById[task.projectId] ?: "Project"
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onOpenProject(task.projectId) }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Checkbox(
                                        checked = task.isCompleted,
                                        onCheckedChange = { done ->
                                            scope.launch { workspaceRepo.setProjectTaskCompleted(task.id, done) }
                                        },
                                        modifier = Modifier.testTag("home_task_checkbox_${task.id}")
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            task.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            parentName,
                                            style = MonoLabelStyle,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        Icons.Outlined.ChevronRight,
                                        contentDescription = "Open project",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Recent Verified Outputs Strip (Forge Studio 2.7)
            if (existingRecentOutputs.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Recent Verified Outputs", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = onOpenActivity) { Text("History") }
                        }
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.testTag("home_recent_outputs_strip")
                        ) {
                            items(existingRecentOutputs, key = { it.id }) { item ->
                                val outPath = item.outputFilePath ?: return@items
                                val file = File(outPath)
                                val matchingDoc = allDocs.firstOrNull { it.filePath == outPath }
                                Surface(
                                    shape = RoundedCornerShape(13.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(1.dp, VerifiedEmerald.copy(alpha = 0.28f)),
                                    modifier = Modifier
                                        .width(210.dp)
                                        .clickable {
                                            when {
                                                matchingDoc != null -> onOpenFile(matchingDoc)
                                                onOpenFileByPath != null -> onOpenFileByPath(file)
                                                else -> Toast.makeText(context, "Saved at ${file.name}", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(Icons.Outlined.Verified, null, tint = VerifiedEmerald, modifier = Modifier.size(16.dp))
                                            Text(
                                                item.toolTitle,
                                                style = MaterialTheme.typography.labelLarge,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            file.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            PdfValidationAndIo.formatBytes(file.length()),
                                            style = MonoLabelStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Recent Files Across All Categories
            if (recentDocs.isNotEmpty()) {
                item { Text("Recent Local Files", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(recentDocs.take(8), key = { it.id }) { doc ->
                    val lineage = sessionState?.lineageByOutputDocId?.get(doc.id)
                    Surface(
                        shape = RoundedCornerShape(13.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenFile(doc) }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MediaFileThumbnail(doc = doc, width = 42.dp, height = 52.dp)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(doc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    buildString {
                                        append("${doc.mediaCategory} · ${PdfValidationAndIo.formatBytes(doc.sizeBytes)}")
                                        if (lineage != null) append(" · ${lineage.toolTitle}")
                                    },
                                    style = MonoLabelStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(Icons.Outlined.OpenInNew, contentDescription = "Open file", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Outlined.FolderSpecial, null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                            Text("Your Offline Studio Is Ready", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Import or create any PDF, DOCX document, XLSX/CSV spreadsheet, PPTX deck, image, video, or audio clip — every tool validates outputs before saving and preserves originals.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}
