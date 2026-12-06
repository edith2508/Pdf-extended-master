package com.example.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.*
import com.example.domain.model.*
import com.example.engine.PdfValidationAndIo
import com.example.ui.components.LocalContinueInTool
import com.example.ui.components.MediaFileThumbnail
import com.example.ui.components.UniversalOutputReviewDialog
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LibraryFilterTab(val label: String) {
    ALL("All"),
    FAVORITES("Favorites"),
    RECENT("Recent"),
    EXPORTS("Outputs"),
    PROJECT("Active Project"),
    PDF("PDFs"),
    DOCUMENT("Docs"),
    SPREADSHEET("Sheets"),
    PRESENTATION("Slides"),
    IMAGE("Images"),
    VIDEO("Videos"),
    AUDIO("Audio"),
    ARCHIVE("Archives"),
    TRASH("Trash")
}

private enum class FileSortOrder(val label: String) {
    RECENT("Recent"),
    NAME("Name"),
    SIZE("Size")
}

private fun classifyFileOrigin(doc: WorkspaceDocumentEntity, hasLineage: Boolean): String {
    val src = doc.sourceTool.uppercase()
    return when {
        src == "COPY" -> "Working Copy"
        hasLineage || src.contains("BATCH") || src.contains("WORKFLOW") || src.contains("EXPORT") ||
            src.contains("RENDER") || src.contains("MIX") || src.contains("COMPRESS") ||
            src.contains("TRIM") || src.contains("SPLIT") || src.contains("PDF_") -> "Generated Output"
        src.contains("IMPORT") || src.contains("RECORDER") || src.contains("SCAN") -> "Original"
        else -> "Workspace File"
    }
}

@Composable
fun FilesWorkspaceScreen(
    allDocs: List<WorkspaceDocumentEntity>,
    trashedDocs: List<WorkspaceDocumentEntity>,
    folders: List<WorkspaceFolderEntity>,
    projects: List<ProjectEntity>,
    container: AppContainer,
    onOpenFile: (WorkspaceDocumentEntity) -> Unit,
    onOpenBatchQueue: () -> Unit,
    onCompareFiles: (Long, Long) -> Unit = { _, _ -> },
    onSendToBatchQueue: ((List<Long>) -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val continueInTool = LocalContinueInTool.current
    val sessionState by container.sessionManager.state.collectAsStateWithLifecycle()
    val allProjectLinks by container.workspaceRepo.allProjectLinks.collectAsStateWithLifecycle(initialValue = emptyList())

    var searchQuery by remember { mutableStateOf("") }
    var activeTab by remember { mutableStateOf(LibraryFilterTab.ALL) }
    var activeFolderId by remember { mutableStateOf<Long?>(null) } // null = All Folders
    var sortOrder by remember { mutableStateOf(FileSortOrder.RECENT) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var moveFolderTargets by remember { mutableStateOf<List<WorkspaceDocumentEntity>>(emptyList()) }
    var bulkProjectLinkTargets by remember { mutableStateOf<List<WorkspaceDocumentEntity>>(emptyList()) }
    var confirmDeleteDocs by remember { mutableStateOf<Pair<Boolean, List<WorkspaceDocumentEntity>>?>(null) } // (permanent, docs)
    var confirmEmptyTrash by remember { mutableStateOf(false) }

    var showDuplicatesDialog by remember { mutableStateOf(false) }
    var duplicateGroups by remember { mutableStateOf<List<DuplicateFileGroup>>(emptyList()) }
    var renameDoc by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var tagDoc by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var tagInput by remember { mutableStateOf("") }
    var projectPickDoc by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var openWithDoc by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var detailsDoc by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var showBatchRenameDialog by remember { mutableStateOf(false) }
    var batchRenamePrefix by remember { mutableStateOf("ForgeFile") }
    var pendingZipReview by remember { mutableStateOf<StagedOutputResult?>(null) }

    val activeProjectDocIds = remember(allProjectLinks, sessionState.activeProjectId) {
        val pid = sessionState.activeProjectId ?: return@remember emptySet()
        allProjectLinks.filter { it.projectId == pid }.map { it.documentId }.toSet()
    }

    val importDocLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val activeProjId = sessionState.activeProjectId
                container.workspaceRepo.importUriToWorkspace(
                    uri = uri,
                    folderId = activeFolderId,
                    sourceTool = "FILES_IMPORT",
                    projectId = activeProjId
                )
                    .onSuccess {
                        container.sessionManager.setActiveDocument(it)
                        val msg = if (activeProjId != null && sessionState.activeProjectName != null) {
                            "Imported ${it.name} into ${sessionState.activeProjectName}"
                        } else {
                            "Imported ${it.name}"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                    .onFailure { Toast.makeText(context, it.message ?: "Import failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    val importMediaLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val activeProjId = sessionState.activeProjectId
                container.workspaceRepo.importUriToWorkspace(
                    uri = uri,
                    folderId = activeFolderId,
                    sourceTool = "MEDIA_IMPORT",
                    projectId = activeProjId
                )
                    .onSuccess {
                        container.sessionManager.setActiveDocument(it)
                        Toast.makeText(context, "Imported ${it.name}", Toast.LENGTH_SHORT).show()
                    }
                    .onFailure { Toast.makeText(context, it.message ?: "Import failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    val folderNameMap = remember(folders) { folders.associate { it.id to it.name } }
    val sourceList = remember(allDocs, trashedDocs, activeTab) {
        (if (activeTab == LibraryFilterTab.TRASH) trashedDocs else allDocs).distinctBy { it.id }
    }
    val recentThresholdMs = remember { System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L }
    val exportsDirPath = remember { container.workspaceRepo.exportsDir.absolutePath }

    val filteredDocs = remember(sourceList, activeTab, activeFolderId, searchQuery, sortOrder, activeProjectDocIds, sessionState.lineageByOutputDocId) {
        val q = searchQuery.trim().lowercase()
        val byFilter = sourceList.filter { doc ->
            val folderOk = activeTab == LibraryFilterTab.TRASH || activeFolderId == null || doc.folderId == activeFolderId
            if (!folderOk) return@filter false
            val cat = StudioMediaCategory.fromId(doc.mediaCategory).let {
                if (it == StudioMediaCategory.OTHER) StudioMediaCategory.detect(doc.name, doc.mimeType) else it
            }
            val isGeneratedOutput = doc.filePath.startsWith(exportsDirPath) ||
                classifyFileOrigin(doc, sessionState.lineageByOutputDocId.containsKey(doc.id)) == "Generated Output"
            val tabOk = when (activeTab) {
                LibraryFilterTab.ALL, LibraryFilterTab.TRASH -> true
                LibraryFilterTab.FAVORITES -> doc.isFavorite
                LibraryFilterTab.RECENT -> doc.lastOpenedAt >= recentThresholdMs
                LibraryFilterTab.EXPORTS -> isGeneratedOutput
                LibraryFilterTab.PROJECT -> doc.id in activeProjectDocIds
                LibraryFilterTab.PDF -> cat == StudioMediaCategory.PDF
                LibraryFilterTab.DOCUMENT -> cat == StudioMediaCategory.DOCUMENT
                LibraryFilterTab.SPREADSHEET -> cat == StudioMediaCategory.SPREADSHEET
                LibraryFilterTab.PRESENTATION -> cat == StudioMediaCategory.PRESENTATION
                LibraryFilterTab.IMAGE -> cat == StudioMediaCategory.IMAGE
                LibraryFilterTab.VIDEO -> cat == StudioMediaCategory.VIDEO
                LibraryFilterTab.AUDIO -> cat == StudioMediaCategory.AUDIO
                LibraryFilterTab.ARCHIVE -> cat == StudioMediaCategory.ARCHIVE
            }
            val qOk = q.isEmpty() ||
                doc.name.lowercase().contains(q) ||
                doc.tagsCsv.lowercase().contains(q) ||
                doc.mediaCategory.lowercase().contains(q) ||
                (folderNameMap[doc.folderId]?.lowercase()?.contains(q) == true)
            tabOk && qOk
        }
        when (sortOrder) {
            FileSortOrder.RECENT -> byFilter.sortedByDescending { it.lastOpenedAt }
            FileSortOrder.NAME -> byFilter.sortedBy { it.name.lowercase() }
            FileSortOrder.SIZE -> byFilter.sortedByDescending { it.sizeBytes }
        }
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Local File Library", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${allDocs.size} active · ${folders.size} folder(s) · ${trashedDocs.size} trash",
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(
                            onClick = { importMediaLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("files_import_media_btn")
                        ) {
                            Icon(Icons.Outlined.PermMedia, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Media")
                        }
                        Button(
                            onClick = { importDocLauncher.launch(arrayOf("*/*")) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("files_import_file_btn")
                        ) {
                            Icon(Icons.Outlined.UploadFile, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import")
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search files, folders, or tags…") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) { Icon(Icons.Outlined.Close, "Clear") }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedContainerColor = MaterialTheme.colorScheme.surface
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("files_search_input")
                )
            }

            // Folder Navigation Strip
            if (activeTab != LibraryFilterTab.TRASH) {
                item {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        item {
                            FilterChip(
                                selected = activeFolderId == null,
                                onClick = { activeFolderId = null },
                                leadingIcon = { Icon(Icons.Outlined.FolderOpen, null, Modifier.size(16.dp)) },
                                label = { Text("All Folders") },
                                modifier = Modifier.testTag("folder_chip_all")
                            )
                        }
                        items(folders, key = { it.id }) { folder ->
                            val count = allDocs.count { it.folderId == folder.id }
                            InputChip(
                                selected = activeFolderId == folder.id,
                                onClick = { activeFolderId = if (activeFolderId == folder.id) null else folder.id },
                                leadingIcon = { Icon(Icons.Outlined.Folder, null, Modifier.size(16.dp)) },
                                label = { Text("${folder.name} ($count)") },
                                trailingIcon = {
                                    Icon(
                                        Icons.Outlined.Close,
                                        contentDescription = "Delete folder",
                                        modifier = Modifier.size(14.dp).clickable {
                                            scope.launch {
                                                // Move contained docs back to root before deleting folder
                                                allDocs.filter { it.folderId == folder.id }.forEach {
                                                    container.workspaceRepo.moveDocumentToFolder(it.id, null)
                                                }
                                                container.workspaceRepo.deleteFolder(folder.id)
                                                if (activeFolderId == folder.id) activeFolderId = null
                                            }
                                        }
                                    )
                                }
                            )
                        }
                        item {
                            AssistChip(
                                onClick = { newFolderName = ""; showCreateFolderDialog = true },
                                leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, null, Modifier.size(16.dp)) },
                                label = { Text("New Folder") },
                                modifier = Modifier.testTag("files_new_folder_btn")
                            )
                        }
                    }
                }
            }

            // Category / Favorites / Recent / Trash Filter Tabs
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(LibraryFilterTab.entries) { tab ->
                        val badge = when (tab) {
                            LibraryFilterTab.TRASH -> if (trashedDocs.isNotEmpty()) " (${trashedDocs.size})" else ""
                            LibraryFilterTab.FAVORITES -> {
                                val favCount = allDocs.count { it.isFavorite }
                                if (favCount > 0) " ($favCount)" else ""
                            }
                            LibraryFilterTab.PROJECT -> {
                                if (activeProjectDocIds.isNotEmpty()) " (${activeProjectDocIds.size})" else ""
                            }
                            else -> ""
                        }
                        FilterChip(
                            selected = activeTab == tab,
                            onClick = {
                                activeTab = tab
                                selectedIds = emptySet()
                            },
                            label = { Text("${tab.label}$badge") },
                            modifier = Modifier.testTag("files_tab_${tab.name.lowercase()}")
                        )
                    }
                }
            }

            // Sort + Duplicate Scanner + Trash Actions bar
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FileSortOrder.entries.forEach { order ->
                            AssistChip(
                                onClick = { sortOrder = order },
                                label = { Text(order.label) },
                                leadingIcon = if (sortOrder == order) {
                                    { Icon(Icons.Outlined.Check, null, Modifier.size(14.dp)) }
                                } else null
                            )
                        }
                    }
                    if (activeTab == LibraryFilterTab.TRASH) {
                        if (trashedDocs.isNotEmpty()) {
                            TextButton(
                                onClick = { confirmEmptyTrash = true },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                            ) {
                                Icon(Icons.Outlined.DeleteForever, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Empty Trash")
                            }
                        }
                    } else {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    duplicateGroups = container.workspaceRepo.findDuplicateFiles()
                                    showDuplicatesDialog = true
                                }
                            },
                            modifier = Modifier.testTag("files_find_duplicates_btn")
                        ) {
                            Icon(Icons.Outlined.FindReplace, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Duplicates")
                        }
                    }
                }
            }

            // Multi-Select Bulk Action Bar
            if (selectedIds.isNotEmpty() && activeTab != LibraryFilterTab.TRASH) {
                val chosenDocs = allDocs.filter { it.id in selectedIds }
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("${chosenDocs.size} selected", style = MaterialTheme.typography.titleSmall)
                                TextButton(onClick = { selectedIds = emptySet() }) { Text("Clear") }
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (chosenDocs.size == 2) {
                                    item {
                                        Button(
                                            onClick = {
                                                val first = chosenDocs[0].id
                                                val second = chosenDocs[1].id
                                                selectedIds = emptySet()
                                                onCompareFiles(first, second)
                                            },
                                            modifier = Modifier.testTag("files_compare_selected_btn")
                                        ) {
                                            Icon(Icons.Outlined.Compare, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Compare (2)")
                                        }
                                    }
                                }
                                item {
                                    FilledTonalButton(onClick = { moveFolderTargets = chosenDocs }) {
                                        Icon(Icons.Outlined.DriveFileMove, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Move to Folder")
                                    }
                                }
                                item {
                                    FilledTonalButton(onClick = {
                                        scope.launch {
                                            var copied = 0
                                            chosenDocs.forEach { if (container.workspaceRepo.duplicateDocument(it).isSuccess) copied++ }
                                            selectedIds = emptySet()
                                            Toast.makeText(context, "Duplicated $copied file(s).", Toast.LENGTH_SHORT).show()
                                        }
                                    }) {
                                        Icon(Icons.Outlined.FileCopy, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Duplicate")
                                    }
                                }
                                item {
                                    FilledTonalButton(onClick = { showBatchRenameDialog = true }) {
                                        Icon(Icons.Outlined.DriveFileRenameOutline, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Batch Rename")
                                    }
                                }
                                item {
                                    FilledTonalButton(onClick = {
                                        scope.launch {
                                            val stagedZip = container.sessionManager.createStagedFile("ForgeArchive", "zip")
                                            container.fileUtilsEngine.createZipArchive(chosenDocs.map { File(it.filePath) }, stagedZip)
                                                .onSuccess { zip ->
                                                    val report = container.outputValidator.validateOutput(zip)
                                                    pendingZipReview = StagedOutputResult(
                                                        toolId = "ZIP_ARCHIVE",
                                                        toolTitle = "Pack ZIP Archive",
                                                        summary = "Packed ${chosenDocs.size} selected file(s) into a verified ZIP archive.",
                                                        stagedFiles = listOf(zip),
                                                        suggestedBaseName = "ForgeArchive",
                                                        extension = "zip",
                                                        mimeType = "application/zip",
                                                        destinationKind = OutputDestinationKind.ARCHIVES,
                                                        validation = report
                                                    )
                                                    selectedIds = emptySet()
                                                }
                                                .onFailure { Toast.makeText(context, it.message ?: "ZIP failed", Toast.LENGTH_LONG).show() }
                                        }
                                    }) {
                                        Icon(Icons.Outlined.FolderZip, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Pack ZIP")
                                    }
                                }
                                item {
                                    FilledTonalButton(
                                        onClick = { bulkProjectLinkTargets = chosenDocs },
                                        modifier = Modifier.testTag("files_bulk_link_project_btn")
                                    ) {
                                        Icon(Icons.Outlined.Workspaces, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Link to Project")
                                    }
                                }
                                item {
                                    Button(
                                        onClick = {
                                            val ids = chosenDocs.map { it.id }
                                            selectedIds = emptySet()
                                            if (onSendToBatchQueue != null) {
                                                onSendToBatchQueue(ids)
                                            } else {
                                                onOpenBatchQueue()
                                            }
                                        },
                                        modifier = Modifier.testTag("files_send_to_batch_btn")
                                    ) {
                                        Icon(Icons.Outlined.PlaylistPlay, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Send to Batch (${chosenDocs.size})")
                                    }
                                }
                                val pdfChosen = chosenDocs.filter { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.PDF }
                                if (pdfChosen.isNotEmpty()) {
                                    item {
                                        FilledTonalButton(onClick = {
                                            container.batchQueueManager.enqueueFiles(
                                                pdfChosen.map { it.filePath to it.name },
                                                BatchOperationType.COMPRESS
                                            )
                                            selectedIds = emptySet()
                                            onOpenBatchQueue()
                                        }) { Text("Batch Compress PDFs") }
                                    }
                                }
                                val imgChosen = chosenDocs.filter { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.IMAGE }
                                if (imgChosen.isNotEmpty()) {
                                    item {
                                        FilledTonalButton(onClick = {
                                            container.batchQueueManager.enqueueFiles(
                                                imgChosen.map { it.filePath to it.name },
                                                BatchOperationType.IMAGE_COMPRESS
                                            )
                                            selectedIds = emptySet()
                                            onOpenBatchQueue()
                                        }) { Text("Batch Optimize Images") }
                                    }
                                }
                                item {
                                    OutlinedButton(
                                        onClick = { confirmDeleteDocs = false to chosenDocs },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                    ) {
                                        Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Trash (${chosenDocs.size})")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (filteredDocs.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                if (activeTab == LibraryFilterTab.TRASH) Icons.Outlined.DeleteOutline else Icons.Outlined.FolderOpen,
                                null,
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                if (activeTab == LibraryFilterTab.TRASH) "Trash is empty" else "No matching files yet",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                if (activeTab == LibraryFilterTab.TRASH) "Deleted files appear here for safe recovery until permanently emptied."
                                else "Tap Import or Media above to bring files into your private offline library.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(filteredDocs, key = { it.id }) { doc ->
                    val isSelected = doc.id in selectedIds
                    val lineage = sessionState.lineageByOutputDocId[doc.id]
                    val isActive = sessionState.activeDocument?.id == doc.id
                    val originBadge = classifyFileOrigin(doc, lineage != null)
                    val folderLabel = doc.folderId?.let { folderNameMap[it] }
                    var menuOpen by remember { mutableStateOf(false) }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            when {
                                isSelected -> MaterialTheme.colorScheme.primary
                                isActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                else -> MaterialTheme.colorScheme.outlineVariant
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (activeTab == LibraryFilterTab.TRASH) {
                                    menuOpen = true
                                } else if (selectedIds.isNotEmpty()) {
                                    selectedIds = if (isSelected) selectedIds - doc.id else selectedIds + doc.id
                                } else {
                                    onOpenFile(doc)
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (activeTab != LibraryFilterTab.TRASH) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        selectedIds = if (checked) selectedIds + doc.id else selectedIds - doc.id
                                    }
                                )
                            }
                            MediaFileThumbnail(doc = doc, width = 44.dp, height = 54.dp)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(doc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    buildString {
                                        append("${doc.mediaCategory} · ${PdfValidationAndIo.formatBytes(doc.sizeBytes)} · $originBadge")
                                        if (folderLabel != null) append(" · 📁 $folderLabel")
                                    },
                                    style = MonoLabelStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (doc.tagsCsv.isNotBlank()) {
                                    Text(
                                        doc.tagsCsv.split(",").joinToString("  ") { "#${it.trim()}" },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (activeTab != LibraryFilterTab.TRASH) {
                                IconButton(
                                    onClick = { scope.launch { container.workspaceRepo.toggleDocumentFavorite(doc) } },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        if (doc.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                        contentDescription = "Toggle favorite",
                                        tint = if (doc.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(Icons.Outlined.MoreVert, contentDescription = "File options")
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    if (activeTab == LibraryFilterTab.TRASH) {
                                        DropdownMenuItem(
                                            text = { Text("Restore to Library") },
                                            leadingIcon = { Icon(Icons.Outlined.RestoreFromTrash, null) },
                                            onClick = {
                                                menuOpen = false
                                                scope.launch { container.workspaceRepo.restoreDocumentFromTrash(doc) }
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete Permanently") },
                                            leadingIcon = { Icon(Icons.Outlined.DeleteForever, null) },
                                            onClick = {
                                                menuOpen = false
                                                confirmDeleteDocs = true to listOf(doc)
                                            }
                                        )
                                    } else {
                                        DropdownMenuItem(
                                            text = { Text("Open in Default Studio") },
                                            leadingIcon = { Icon(Icons.Outlined.OpenInNew, null) },
                                            onClick = { menuOpen = false; onOpenFile(doc) }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Open with Compatible Tool…") },
                                            leadingIcon = { Icon(Icons.Outlined.AutoFixHigh, null) },
                                            onClick = { menuOpen = false; openWithDoc = doc }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Move to Folder…") },
                                            leadingIcon = { Icon(Icons.Outlined.DriveFileMove, null) },
                                            onClick = { menuOpen = false; moveFolderTargets = listOf(doc) }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Compare with Another File…") },
                                            leadingIcon = { Icon(Icons.Outlined.Compare, null) },
                                            onClick = { menuOpen = false; onCompareFiles(doc.id, -1L) }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Details & Lineage") },
                                            leadingIcon = { Icon(Icons.Outlined.Info, null) },
                                            onClick = { menuOpen = false; detailsDoc = doc }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Add to Project") },
                                            leadingIcon = { Icon(Icons.Outlined.Workspaces, null) },
                                            onClick = { menuOpen = false; projectPickDoc = doc }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Edit Tags") },
                                            leadingIcon = { Icon(Icons.Outlined.Label, null) },
                                            onClick = { menuOpen = false; tagDoc = doc; tagInput = doc.tagsCsv }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Rename") },
                                            leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) },
                                            onClick = {
                                                menuOpen = false
                                                renameDoc = doc
                                                renameInput = doc.name.substringBeforeLast('.')
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Duplicate") },
                                            leadingIcon = { Icon(Icons.Outlined.FileCopy, null) },
                                            onClick = {
                                                menuOpen = false
                                                scope.launch { container.workspaceRepo.duplicateDocument(doc) }
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Share") },
                                            leadingIcon = { Icon(Icons.Outlined.Share, null) },
                                            onClick = {
                                                menuOpen = false
                                                runCatching {
                                                    val intent = container.workspaceRepo.createShareIntent(File(doc.filePath), doc.mimeType)
                                                    context.startActivity(Intent.createChooser(intent, "Share ${doc.name}"))
                                                }
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Move to Trash") },
                                            leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null) },
                                            onClick = {
                                                menuOpen = false
                                                confirmDeleteDocs = false to listOf(doc)
                                            }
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

    // Create Folder Dialog
    if (showCreateFolderDialog) {
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text("Create Local Folder") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Folder Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = newFolderName.isNotBlank(),
                    onClick = {
                        scope.launch {
                            container.workspaceRepo.createFolder(newFolderName.trim())
                            showCreateFolderDialog = false
                        }
                    }
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateFolderDialog = false }) { Text("Cancel") } }
        )
    }

    // Move to Folder Dialog
    if (moveFolderTargets.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { moveFolderTargets = emptyList() },
            title = { Text("Move ${moveFolderTargets.size} File(s) to Folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth().clickable {
                            scope.launch {
                                moveFolderTargets.forEach { container.workspaceRepo.moveDocumentToFolder(it.id, null) }
                                moveFolderTargets = emptyList()
                                selectedIds = emptySet()
                            }
                        }
                    ) {
                        Text("Root Library (No Folder)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(12.dp))
                    }
                    folders.forEach { folder ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().clickable {
                                scope.launch {
                                    moveFolderTargets.forEach { container.workspaceRepo.moveDocumentToFolder(it.id, folder.id) }
                                    moveFolderTargets = emptyList()
                                    selectedIds = emptySet()
                                    Toast.makeText(context, "Moved to ${folder.name}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        ) {
                            Text("📁 ${folder.name}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { moveFolderTargets = emptyList() }) { Text("Cancel") } }
        )
    }

    // Bulk Link to Project Dialog (Forge Studio 2.7)
    if (bulkProjectLinkTargets.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { bulkProjectLinkTargets = emptyList() },
            title = { Text("Link ${bulkProjectLinkTargets.size} File(s) to Project") },
            text = {
                if (projects.isEmpty()) {
                    Text("No projects created yet. Create a project in the Projects tab first.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        projects.forEach { proj ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    scope.launch {
                                        bulkProjectLinkTargets.forEach {
                                            container.workspaceRepo.addFileToProject(proj.id, it.id)
                                        }
                                        val count = bulkProjectLinkTargets.size
                                        bulkProjectLinkTargets = emptyList()
                                        selectedIds = emptySet()
                                        Toast.makeText(context, "Linked $count file(s) to ${proj.name}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Text(proj.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(12.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { bulkProjectLinkTargets = emptyList() }) { Text("Close") } }
        )
    }

    // Explicit Delete Confirmation Dialog
    confirmDeleteDocs?.let { (permanent, docs) ->
        AlertDialog(
            onDismissRequest = { confirmDeleteDocs = null },
            title = { Text(if (permanent) "Permanently Delete ${docs.size} File(s)?" else "Move ${docs.size} File(s) to Trash?") },
            text = {
                Text(
                    if (permanent) "This permanently removes the file(s) from local device storage and cannot be undone."
                    else "Files will be moved to Trash where you can restore them later."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        scope.launch {
                            docs.forEach { doc ->
                                if (permanent) container.workspaceRepo.deleteDocument(doc)
                                else container.workspaceRepo.moveDocumentToTrash(doc)
                            }
                            selectedIds = emptySet()
                            confirmDeleteDocs = null
                        }
                    }
                ) { Text(if (permanent) "Delete Forever" else "Move to Trash") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteDocs = null }) { Text("Cancel") } }
        )
    }

    if (confirmEmptyTrash) {
        AlertDialog(
            onDismissRequest = { confirmEmptyTrash = false },
            title = { Text("Empty Trash Permanently?") },
            text = { Text("All ${trashedDocs.size} trashed file(s) will be permanently deleted from local storage.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        scope.launch {
                            val count = container.workspaceRepo.emptyTrash()
                            confirmEmptyTrash = false
                            Toast.makeText(context, "Permanently removed $count file(s).", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) { Text("Empty Trash") }
            },
            dismissButton = { TextButton(onClick = { confirmEmptyTrash = false }) { Text("Cancel") } }
        )
    }

    pendingZipReview?.let { staged ->
        UniversalOutputReviewDialog(
            staged = staged,
            container = container,
            onBackToEdit = {
                container.sessionManager.dismissReviewAndCleanup(staged)
                pendingZipReview = null
            },
            onCommitted = { files, _ ->
                pendingZipReview = null
                Toast.makeText(context, "Saved ${files.firstOrNull()?.name ?: "archive"}", Toast.LENGTH_SHORT).show()
            }
        )
    }

    openWithDoc?.let { target ->
        val compatible = remember(target.id) { StudioCapabilityRegistry.compatibleToolsForFile(target.name) }
        AlertDialog(
            onDismissRequest = { openWithDoc = null },
            title = { Text("Open \"${target.name}\" With") },
            text = {
                if (compatible.isEmpty()) {
                    Text("No specialized tool matched this file extension. You can still inspect checksums or archive it in File Utilities.")
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(compatible, key = { it.id }) { tool ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        container.sessionManager.setActiveDocument(target)
                                        openWithDoc = null
                                        continueInTool?.invoke(tool.target, target.id)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(tool.icon, null, tint = tool.suite.accent, modifier = Modifier.size(20.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(tool.title, style = MaterialTheme.typography.titleSmall)
                                        Text(tool.subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { openWithDoc = null }) { Text("Close") } }
        )
    }

    detailsDoc?.let { target ->
        val lineage = sessionState.lineageByOutputDocId[target.id]
        val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
        val expandedCat = ExpandedFileCategory.fromFileName(target.name)
        AlertDialog(
            onDismissRequest = { detailsDoc = null },
            title = { Text("File Details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(target.name, style = MaterialTheme.typography.titleSmall)
                    Text("Role: ${classifyFileOrigin(target, lineage != null)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Text("Category: ${expandedCat.label}", style = MaterialTheme.typography.bodySmall)
                    Text("MIME: ${target.mimeType}", style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Size: ${PdfValidationAndIo.formatBytes(target.sizeBytes)}", style = MonoLabelStyle)
                    if (target.pageCount > 0) {
                        Text("Pages: ${target.pageCount}", style = MonoLabelStyle)
                    }
                    Text("Source Tool: ${target.sourceTool}", style = MonoLabelStyle)
                    Text("Last Opened: ${dateFmt.format(Date(target.lastOpenedAt))}", style = MonoLabelStyle)
                    if (lineage != null) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text("Version Lineage", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text("Created by: ${lineage.toolTitle}", style = MaterialTheme.typography.bodySmall)
                        if (lineage.parentName != null) {
                            Text("Derived from original: ${lineage.parentName}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { detailsDoc = null }) { Text("Done") } }
        )
    }

    renameDoc?.let { target ->
        AlertDialog(
            onDismissRequest = { renameDoc = null },
            title = { Text("Rename File") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("New name (without extension)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        container.workspaceRepo.renameDocument(target, renameInput)
                            .onFailure { Toast.makeText(context, it.message ?: "Rename failed", Toast.LENGTH_LONG).show() }
                        renameDoc = null
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameDoc = null }) { Text("Cancel") } }
        )
    }

    tagDoc?.let { target ->
        AlertDialog(
            onDismissRequest = { tagDoc = null },
            title = { Text("Edit Tags") },
            text = {
                OutlinedTextField(
                    value = tagInput,
                    onValueChange = { tagInput = it },
                    label = { Text("Comma-separated tags (e.g. tax, client, draft)") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        container.workspaceRepo.updateDocumentTags(target.id, tagInput.split(","))
                        tagDoc = null
                    }
                }) { Text("Save Tags") }
            },
            dismissButton = { TextButton(onClick = { tagDoc = null }) { Text("Cancel") } }
        )
    }

    projectPickDoc?.let { target ->
        AlertDialog(
            onDismissRequest = { projectPickDoc = null },
            title = { Text("Link to Project") },
            text = {
                if (projects.isEmpty()) {
                    Text("No projects created yet. Visit the Projects tab to create one.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        projects.forEach { proj ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    scope.launch {
                                        container.workspaceRepo.addFileToProject(proj.id, target.id)
                                        Toast.makeText(context, "Linked to ${proj.name}", Toast.LENGTH_SHORT).show()
                                        projectPickDoc = null
                                    }
                                }
                            ) {
                                Text(proj.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(12.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { projectPickDoc = null }) { Text("Close") } }
        )
    }

    if (showBatchRenameDialog) {
        val chosen = allDocs.filter { it.id in selectedIds }
        AlertDialog(
            onDismissRequest = { showBatchRenameDialog = false },
            title = { Text("Batch Rename ${chosen.size} Files") },
            text = {
                OutlinedTextField(
                    value = batchRenamePrefix,
                    onValueChange = { batchRenamePrefix = it },
                    label = { Text("Prefix (outputs Prefix_01, Prefix_02…)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        container.workspaceRepo.batchRenameDocuments(chosen, batchRenamePrefix)
                            .onSuccess { count -> Toast.makeText(context, "Renamed $count file(s).", Toast.LENGTH_SHORT).show() }
                        selectedIds = emptySet()
                        showBatchRenameDialog = false
                    }
                }) { Text("Rename All") }
            },
            dismissButton = { TextButton(onClick = { showBatchRenameDialog = false }) { Text("Cancel") } }
        )
    }

    if (showDuplicatesDialog) {
        AlertDialog(
            onDismissRequest = { showDuplicatesDialog = false },
            title = { Text("Duplicate File Scanner (SHA-256)") },
            text = {
                if (duplicateGroups.isEmpty()) {
                    Text("Zero duplicate files found in your library.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Found ${duplicateGroups.size} exact duplicate group(s). Moving extra copies to Trash keeps the oldest original intact.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        duplicateGroups.forEach { grp ->
                            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        "${grp.files.size} identical copies · ${PdfValidationAndIo.formatBytes(grp.sizeBytes)} each",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    grp.files.forEachIndexed { i, f ->
                                        Text(
                                            if (i == 0) "Keep: ${f.name}" else "Duplicate: ${f.name}",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    TextButton(onClick = {
                                        scope.launch {
                                            grp.files.drop(1).forEach { container.workspaceRepo.moveDocumentToTrash(it) }
                                            duplicateGroups = container.workspaceRepo.findDuplicateFiles()
                                            Toast.makeText(context, "Moved redundant copies to Trash.", Toast.LENGTH_SHORT).show()
                                        }
                                    }) { Text("Trash Redundant Copies") }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDuplicatesDialog = false }) { Text("Done") } }
        )
    }
}
