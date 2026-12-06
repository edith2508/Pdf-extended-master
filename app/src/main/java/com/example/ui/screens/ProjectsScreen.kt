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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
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
import com.example.data.local.ProjectAssetHealthStatus
import com.example.data.local.ProjectEntity
import com.example.data.local.ProjectFileCrossRefEntity
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.StudioCapabilityRegistry
import com.example.domain.model.StudioToolTarget
import com.example.engine.PdfValidationAndIo
import com.example.ui.components.LocalContinueInTool
import com.example.ui.components.MediaFileThumbnail
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch

@Composable
fun ProjectsScreen(
    projects: List<ProjectEntity>,
    projectLinks: List<ProjectFileCrossRefEntity>,
    container: AppContainer,
    onOpenProject: (Long) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val sessionState by container.sessionManager.state.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }
    var showCreateDialog by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newDesc by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<ProjectEntity?>(null) }

    val linkCounts = remember(projectLinks) { projectLinks.groupingBy { it.projectId }.eachCount() }
    val filtered = remember(projects, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) projects
        else projects.filter { it.name.lowercase().contains(q) || it.description.lowercase().contains(q) || it.notes.lowercase().contains(q) }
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
                        Text("Projects", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Organize PDFs, media, audio & notes without duplicating files",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = { showCreateDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag("create_project_btn")
                    ) {
                        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New Project")
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search projects & notes…") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedContainerColor = MaterialTheme.colorScheme.surface
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (filtered.isEmpty()) {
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
                            Icon(Icons.Outlined.Workspaces, null, modifier = Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
                            Text("No Projects Yet", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Create a project for a client deliverable, study packet, or media launch to keep related assets together.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(filtered, key = { it.id }) { proj ->
                    val isActiveProject = sessionState.activeProjectId == proj.id
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            if (isActiveProject) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenProject(proj.id) }
                            .testTag("project_card_${proj.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Icon(
                                    Icons.Outlined.Workspaces,
                                    contentDescription = proj.name,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(9.dp).size(22.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        proj.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isActiveProject) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                        ) {
                                            Text(
                                                "Active",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                if (proj.description.isNotBlank()) {
                                    Text(proj.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(
                                    "${linkCounts[proj.id] ?: 0} linked file(s)",
                                    style = MonoLabelStyle,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(onClick = { confirmDelete = proj }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete project")
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Create Project") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("Project Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("project_name_input")
                    )
                    OutlinedTextField(
                        value = newDesc,
                        onValueChange = { newDesc = it },
                        label = { Text("Short Description (optional)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        scope.launch {
                            val id = container.workspaceRepo.createProject(newName, newDesc)
                            newName = ""
                            newDesc = ""
                            showCreateDialog = false
                            onOpenProject(id)
                        }
                    }
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") } }
        )
    }

    confirmDelete?.let { proj ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete Project \"${proj.name}\"?") },
            text = { Text("This removes only the project container and its notes. All linked source files remain completely safe in your Local File Library.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        scope.launch {
                            if (sessionState.activeProjectId == proj.id) {
                                container.sessionManager.setActiveProject(null, null)
                            }
                            container.workspaceRepo.deleteProjectPreservingFiles(proj.id)
                            Toast.makeText(context, "Project deleted; source files preserved.", Toast.LENGTH_SHORT).show()
                            confirmDelete = null
                        }
                    }
                ) { Text("Delete Project") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        )
    }
}

private enum class ProjectAssetRoleFilter(val label: String) {
    ALL("All"),
    ORIGINALS("Originals"),
    DERIVED("Derived Outputs"),
    ATTENTION("Needs Attention")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectDetailScreen(
    projectId: Long,
    allDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenFile: (WorkspaceDocumentEntity) -> Unit,
    onOpenActivity: () -> Unit = {},
    onSendToBatchQueue: ((List<Long>) -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val continueInTool = LocalContinueInTool.current
    val project by container.workspaceRepo.observeProject(projectId).collectAsStateWithLifecycle(initialValue = null)
    val linkedFiles by container.workspaceRepo.observeProjectFiles(projectId).collectAsStateWithLifecycle(initialValue = emptyList())
    val assetRelations by container.workspaceRepo.observeProjectAssetRelations(projectId).collectAsStateWithLifecycle(initialValue = emptyList())
    val tasks by container.workspaceRepo.observeProjectTasks(projectId).collectAsStateWithLifecycle(initialValue = emptyList())
    val workflowRuns by container.workspaceRepo.observeProjectWorkflowRuns(projectId).collectAsStateWithLifecycle(initialValue = emptyList())
    val projectCheckpoints by container.workspaceRepo.observeProjectWorkflowCheckpoints(projectId).collectAsStateWithLifecycle(initialValue = emptyList())
    val allSessions by container.editingSessionStore.sessions.collectAsStateWithLifecycle()
    val sessionState by container.sessionManager.state.collectAsStateWithLifecycle()

    var notesText by remember(project?.id) { mutableStateOf(project?.notes ?: "") }
    var newTaskTitle by remember { mutableStateOf("") }
    var searchInProject by remember { mutableStateOf("") }
    var assetRoleFilter by remember { mutableStateOf(ProjectAssetRoleFilter.ALL) }
    var showAddFromLibrary by remember { mutableStateOf(false) }
    var openWithDoc by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var relinkTargetDoc by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var healthAuditNonce by remember { mutableIntStateOf(0) }

    val assetHealthEntries by produceState(
        initialValue = emptyList<com.example.data.local.ProjectAssetHealthEntry>(),
        linkedFiles,
        healthAuditNonce
    ) {
        value = container.workspaceRepo.auditProjectAssetHealth(linkedFiles)
    }
    val healthByDocId = remember(assetHealthEntries) {
        assetHealthEntries.associateBy { it.document.id }
    }
    val unhealthyCount = remember(assetHealthEntries) {
        assetHealthEntries.count { it.status != ProjectAssetHealthStatus.HEALTHY }
    }

    val isActiveSessionProject = sessionState.activeProjectId == projectId

    val linkedPaths = remember(linkedFiles) { linkedFiles.map { it.filePath }.toSet() }
    val linkedDocIds = remember(linkedFiles) { linkedFiles.map { it.id }.toSet() }
    val docsById = remember(allDocs, linkedFiles) {
        (allDocs + linkedFiles).associateBy { it.id }
    }
    val connectedSessions = remember(allSessions, linkedPaths, linkedDocIds) {
        allSessions.filter { rec ->
            (rec.sourceFilePath != null && rec.sourceFilePath in linkedPaths) ||
                (rec.sourceDocumentId != null && rec.sourceDocumentId in linkedDocIds)
        }
    }

    LaunchedEffect(project?.notes) {
        if (project != null && notesText.isEmpty() && project!!.notes.isNotEmpty()) {
            notesText = project!!.notes
        }
    }

    val relinkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = relinkTargetDoc
        relinkTargetDoc = null
        if (uri != null && target != null) {
            scope.launch {
                runCatching {
                    val pickedName = runCatching {
                        context.contentResolver.query(
                            uri,
                            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                            null,
                            null,
                            null
                        )?.use { c ->
                            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
                        }
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    val pickedExt = pickedName?.substringAfterLast('.', "")
                        ?.lowercase()
                        ?.takeIf { it.isNotBlank() && it != pickedName.lowercase() }
                        ?: target.name.substringAfterLast('.', "bin").lowercase()
                    val tempFile = container.workspaceRepo.copyUriToTemp(uri, pickedExt)
                    val validation = container.outputValidator.validateOutput(tempFile)
                    if (!validation.isValid) {
                        val failReason = validation.checks
                            .firstOrNull { it.status == com.example.domain.model.ValidationCheckStatus.FAIL }
                            ?.detail ?: "Selected replacement file is empty or corrupted."
                        tempFile.delete()
                        error("Relink rejected: $failReason")
                    }
                    val safeFileName = (pickedName ?: target.name)
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .ifBlank { "relinked_asset.$pickedExt" }
                    val permanentFile = java.io.File(
                        container.workspaceRepo.documentsDir,
                        "relinked_${System.currentTimeMillis()}_$safeFileName"
                    )
                    tempFile.copyTo(permanentFile, overwrite = true)
                    tempFile.delete()
                    container.workspaceRepo.relinkDocumentFile(target.id, permanentFile).getOrThrow()
                }
                    .onSuccess { updated ->
                        healthAuditNonce++
                        Toast.makeText(context, "Verified & relinked ${updated.name}.", Toast.LENGTH_SHORT).show()
                    }
                    .onFailure {
                        Toast.makeText(context, it.message ?: "Relink failed", Toast.LENGTH_LONG).show()
                    }
            }
        }
    }

    val importDirectLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                container.workspaceRepo.importUriToWorkspace(uri, sourceTool = "PROJECT_IMPORT", projectId = projectId)
                    .onSuccess {
                        container.sessionManager.setActiveDocument(it)
                        Toast.makeText(context, "Imported & linked ${it.name}", Toast.LENGTH_SHORT).show()
                    }
                    .onFailure { Toast.makeText(context, it.message ?: "Import failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    val derivedTargetIds = remember(assetRelations) { assetRelations.map { it.targetDocumentId }.toSet() }
    val filteredLinked = remember(linkedFiles, searchInProject, assetRoleFilter, derivedTargetIds, healthByDocId) {
        val q = searchInProject.trim().lowercase()
        linkedFiles.filter { doc ->
            val qOk = q.isEmpty() || doc.name.lowercase().contains(q) || doc.mediaCategory.lowercase().contains(q)
            val isDerived = doc.id in derivedTargetIds
            val health = healthByDocId[doc.id]
            val roleOk = when (assetRoleFilter) {
                ProjectAssetRoleFilter.ALL -> true
                ProjectAssetRoleFilter.ORIGINALS -> !isDerived
                ProjectAssetRoleFilter.DERIVED -> isDerived
                ProjectAssetRoleFilter.ATTENTION -> health != null && health.status != ProjectAssetHealthStatus.HEALTHY
            }
            qOk && roleOk
        }
    }
    val grouped = remember(filteredLinked) { filteredLinked.groupBy { it.mediaCategory } }
    val completedTasks = remember(tasks) { tasks.count { it.isCompleted } }

    fun activateProjectContextAndLaunch(target: StudioToolTarget) {
        container.sessionManager.setActiveProject(projectId, project?.name)
        scope.launch { container.settingsStore.setLastActiveProject(projectId, project?.name) }
        continueInTool?.invoke(target, -1L)
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(project?.name ?: "Project", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        project?.let { p ->
                            Text(
                                "${p.projectType} · ${p.status} · ${linkedFiles.size} assets",
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showAddFromLibrary = true }) {
                        Icon(Icons.Outlined.AddLink, contentDescription = "Link existing file")
                    }
                    IconButton(onClick = { importDirectLauncher.launch(arrayOf("*/*")) }) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = "Import file to project")
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 920.dp)
                    .testTag("project_detail_workspace"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Active Project Continuity Banner
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isActiveSessionProject) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    if (isActiveSessionProject) "Active Output Target Project" else "Auto-link new outputs to this project",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    "When active, any studio's Final Approval screen pre-selects this project and tracks asset lineage.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = isActiveSessionProject,
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        container.sessionManager.setActiveProject(projectId, project?.name)
                                        scope.launch { container.settingsStore.setLastActiveProject(projectId, project?.name) }
                                    } else {
                                        container.sessionManager.setActiveProject(null, null)
                                        scope.launch { container.settingsStore.setLastActiveProject(null, null) }
                                    }
                                }
                            )
                        }
                    }
                }



                // Asset Health Alert Banner (Forge Studio 2.6)
                if (unhealthyCount > 0) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth().testTag("project_asset_health_banner")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "$unhealthyCount Project Asset(s) Need Attention",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Text(
                                        "Missing, empty, or externally modified files are flagged below. Use Relink or Unlink to repair project integrity.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                    }
                }

                // Project Classification: Type & Status
                project?.let { p ->
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Project Status & Category", style = MaterialTheme.typography.titleSmall)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf("ACTIVE", "IN_REVIEW", "COMPLETED", "ARCHIVED").forEach { st ->
                                        FilterChip(
                                            selected = p.status == st,
                                            onClick = {
                                                scope.launch {
                                                    container.workspaceRepo.updateProjectClassification(projectId, p.projectType, st)
                                                }
                                            },
                                            label = { Text(st.replace('_', ' '), maxLines = 1) },
                                            modifier = Modifier.testTag("project_status_${st.lowercase()}")
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf("GENERAL", "DOCUMENT", "MEDIA", "REPORT").forEach { kind ->
                                        FilterChip(
                                            selected = p.projectType == kind,
                                            onClick = {
                                                scope.launch {
                                                    container.workspaceRepo.updateProjectClassification(projectId, kind, p.status)
                                                }
                                            },
                                            label = { Text(kind, maxLines = 1) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Project Tasks Checklist
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth().testTag("project_tasks_card")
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
                                Text("Deliverables & Tasks", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "$completedTasks/${tasks.size} done",
                                    style = MonoLabelStyle,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = newTaskTitle,
                                    onValueChange = { newTaskTitle = it },
                                    placeholder = { Text("Add a deliverable or review step…") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f).testTag("project_task_input")
                                )
                                FilledTonalButton(
                                    enabled = newTaskTitle.isNotBlank(),
                                    onClick = {
                                        val title = newTaskTitle.trim()
                                        newTaskTitle = ""
                                        scope.launch { container.workspaceRepo.addProjectTask(projectId, title) }
                                    },
                                    modifier = Modifier.testTag("project_task_add_btn")
                                ) { Text("Add") }
                            }
                            tasks.forEach { task ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Checkbox(
                                        checked = task.isCompleted,
                                        onCheckedChange = { checked ->
                                            scope.launch { container.workspaceRepo.setProjectTaskCompleted(task.id, checked) }
                                        }
                                    )
                                    Text(
                                        task.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (task.isCompleted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = {
                                        scope.launch { container.workspaceRepo.deleteProjectTask(task.id) }
                                    }) {
                                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete task", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                // Project Quick-Create & Studio Launcher Strip (Forge Studio 2.7)
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Create or Process in This Project",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.testTag("project_quick_studio_strip")
                        ) {
                            item {
                                FilledTonalButton(
                                    onClick = { activateProjectContextAndLaunch(StudioToolTarget.DocumentStudio("RICH")) },
                                    modifier = Modifier.testTag("project_new_doc_btn")
                                ) {
                                    Icon(Icons.Outlined.Description, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("New Doc")
                                }
                            }
                            item {
                                FilledTonalButton(
                                    onClick = { activateProjectContextAndLaunch(StudioToolTarget.SpreadsheetStudio("WORKBOOK")) },
                                    modifier = Modifier.testTag("project_new_sheet_btn")
                                ) {
                                    Icon(Icons.Outlined.TableChart, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("New Sheet")
                                }
                            }
                            item {
                                FilledTonalButton(
                                    onClick = { activateProjectContextAndLaunch(StudioToolTarget.PresentationStudio("DECK")) },
                                    modifier = Modifier.testTag("project_new_slides_btn")
                                ) {
                                    Icon(Icons.Outlined.Slideshow, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("New Slides")
                                }
                            }
                            if (linkedFiles.isNotEmpty()) {
                                item {
                                    Button(
                                        onClick = {
                                            container.sessionManager.setActiveProject(projectId, project?.name)
                                            scope.launch { container.settingsStore.setLastActiveProject(projectId, project?.name) }
                                            val ids = linkedFiles.map { it.id }
                                            if (onSendToBatchQueue != null) {
                                                onSendToBatchQueue(ids)
                                            } else {
                                                onOpenActivity()
                                            }
                                        },
                                        modifier = Modifier.testTag("project_batch_files_btn")
                                    ) {
                                        Icon(Icons.AutoMirrored.Outlined.PlaylistPlay, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("Batch Files (${linkedFiles.size})")
                                    }
                                }
                            }
                            item {
                                OutlinedButton(
                                    onClick = { activateProjectContextAndLaunch(StudioToolTarget.WorkflowBuilder) },
                                    modifier = Modifier.testTag("project_open_workflows_btn")
                                ) {
                                    Icon(Icons.Outlined.AccountTree, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Workflows")
                                }
                            }
                        }
                    }
                }

                // Project Deliverables & Validation Rollup Card (Forge Studio 2.8)
                item {
                    val derivedCount = linkedFiles.count { it.id in derivedTargetIds }
                    val originalsCount = (linkedFiles.size - derivedCount).coerceAtLeast(0)
                    val healthyCount = (linkedFiles.size - unhealthyCount).coerceAtLeast(0)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth().testTag("project_deliverables_rollup_card")
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Project Deliverables & Integrity", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (unhealthyCount == 0) "All Assets Verified" else "$unhealthyCount Need Attention",
                                    style = MonoLabelStyle,
                                    color = if (unhealthyCount == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text("$originalsCount", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        Text("Originals", style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text("$derivedCount", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        Text("Deliverables", style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text("$healthyCount/${linkedFiles.size}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        Text("Healthy", style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text("$completedTasks/${tasks.size}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        Text("Tasks Done", style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }

                // Connected Editing Sessions (1-tap resume without remembering studio)
                if (connectedSessions.isNotEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth().testTag("project_sessions_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Connected Editing Drafts (${connectedSessions.size})", style = MaterialTheme.typography.titleSmall)
                                connectedSessions.take(5).forEach { rec ->
                                    val targetStudio = when (rec.studioKind) {
                                        com.example.domain.model.EditingStudioKind.DOCUMENT -> com.example.domain.model.StudioToolTarget.DocumentStudio("RICH")
                                        com.example.domain.model.EditingStudioKind.SPREADSHEET -> com.example.domain.model.StudioToolTarget.SpreadsheetStudio("WORKBOOK")
                                        com.example.domain.model.EditingStudioKind.PRESENTATION -> com.example.domain.model.StudioToolTarget.PresentationStudio("DECK")
                                        com.example.domain.model.EditingStudioKind.IMAGE -> com.example.domain.model.StudioToolTarget.ImageStudio("ADJUST")
                                        com.example.domain.model.EditingStudioKind.VIDEO -> com.example.domain.model.StudioToolTarget.VideoStudio("TRIM")
                                        com.example.domain.model.EditingStudioKind.AUDIO -> com.example.domain.model.StudioToolTarget.AudioStudio("EDIT")
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(rec.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                "${rec.studioKind.label} · ${if (rec.hasUnsavedChanges) "Unsaved draft" else "Saved"} · ${rec.versionSnapshots.size} checkpoints",
                                                style = MonoLabelStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        FilledTonalButton(onClick = {
                                            val docId = rec.sourceDocumentId ?: linkedFiles.firstOrNull { it.filePath == rec.sourceFilePath }?.id ?: 0L
                                            continueInTool?.invoke(targetStudio, docId)
                                        }) { Text("Resume") }
                                    }
                                }
                            }
                        }
                    }
                }

                // Asset Lineage Graph (Source -> Derived Outputs)
                if (assetRelations.isNotEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth().testTag("project_lineage_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Asset Lineage (${assetRelations.size})", style = MaterialTheme.typography.titleSmall)
                                assetRelations.take(8).forEach { rel ->
                                    val srcDoc = docsById[rel.sourceDocumentId]
                                    val dstDoc = docsById[rel.targetDocumentId]
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { dstDoc?.let(onOpenFile) }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(Icons.Outlined.AccountTree, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    "${srcDoc?.name ?: "Asset #${rel.sourceDocumentId}"} → ${dstDoc?.name ?: "Output #${rel.targetDocumentId}"}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    "${rel.relationType} · ${rel.summary.ifBlank { rel.toolId }}",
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
                }

                // Connected Workflow Runs & Durable Recovery Checkpoints
                if (workflowRuns.isNotEmpty() || projectCheckpoints.isNotEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth().testTag("project_workflow_history_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Workflow History & Checkpoints (${workflowRuns.size + projectCheckpoints.size})",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                projectCheckpoints.take(4).forEach { cp ->
                                    val isRecoverable = cp.status in setOf("INTERRUPTED", "FAILED", "CANCELLED")
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isRecoverable) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
                                        else MaterialTheme.colorScheme.surfaceContainer,
                                        border = BorderStroke(
                                            1.dp,
                                            if (isRecoverable) MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
                                            else MaterialTheme.colorScheme.outlineVariant
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onOpenActivity() }
                                            .testTag("project_checkpoint_${cp.executionId}")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(cp.presetName, style = MaterialTheme.typography.bodyMedium)
                                                Text(
                                                    "Checkpoint · ${cp.status} · ${cp.nextStepIndex}/${cp.totalStepCount} steps",
                                                    style = MonoLabelStyle,
                                                    color = if (isRecoverable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(
                                                    if (isRecoverable) "Recover" else "View",
                                                    style = MonoLabelStyle,
                                                    color = if (isRecoverable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                                )
                                                Icon(
                                                    Icons.Outlined.ChevronRight,
                                                    contentDescription = "Open in Activity Center",
                                                    modifier = Modifier.size(18.dp),
                                                    tint = if (isRecoverable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                                workflowRuns.take(5).forEach { run ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(run.presetName, style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                "${run.status} · ${run.completedStepCount}/${run.totalStepCount} steps · ${run.summary}",
                                                style = MonoLabelStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Project Notes", style = MaterialTheme.typography.titleSmall)
                            OutlinedTextField(
                                value = notesText,
                                onValueChange = { notesText = it },
                                placeholder = { Text("Add deliverables checklist, deadlines, or review notes…") },
                                minLines = 3,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                FilledTonalButton(onClick = {
                                    scope.launch {
                                        container.workspaceRepo.updateProjectNotes(projectId, notesText)
                                        Toast.makeText(context, "Project notes saved locally.", Toast.LENGTH_SHORT).show()
                                    }
                                }) {
                                    Icon(Icons.Outlined.Save, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Save Notes")
                                }
                            }
                        }
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = searchInProject,
                                onValueChange = { searchInProject = it },
                                placeholder = { Text("Search inside project…") },
                                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(onClick = { showAddFromLibrary = true }) { Text("Link File") }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(ProjectAssetRoleFilter.entries) { filter ->
                                val badge = when (filter) {
                                    ProjectAssetRoleFilter.ALL -> " (${linkedFiles.size})"
                                    ProjectAssetRoleFilter.DERIVED -> if (derivedTargetIds.isNotEmpty()) " (${linkedFiles.count { it.id in derivedTargetIds }})" else ""
                                    ProjectAssetRoleFilter.ATTENTION -> if (unhealthyCount > 0) " ($unhealthyCount)" else ""
                                    ProjectAssetRoleFilter.ORIGINALS -> ""
                                }
                                FilterChip(
                                    selected = assetRoleFilter == filter,
                                    onClick = { assetRoleFilter = filter },
                                    label = { Text("${filter.label}$badge") },
                                    modifier = Modifier.testTag("project_role_filter_${filter.name.lowercase()}")
                                )
                            }
                        }
                    }
                }

                if (filteredLinked.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "No files linked yet. Tap 'Link File' to connect existing library assets or use the top-right Upload button to import directly into this project.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                } else {
                    grouped.forEach { (category, files) ->
                        item {
                            Text("$category (${files.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        items(files, key = { it.id }) { doc ->
                            val isDerived = doc.id in derivedTargetIds
                            val health = healthByDocId[doc.id]
                            val isMissingOrEmpty = health != null &&
                                (health.status == ProjectAssetHealthStatus.MISSING_FILE || health.status == ProjectAssetHealthStatus.EMPTY_FILE)
                            val healthLabel = when (health?.status) {
                                ProjectAssetHealthStatus.MISSING_FILE -> "Missing on Disk"
                                ProjectAssetHealthStatus.EMPTY_FILE -> "Empty / Corrupted"
                                ProjectAssetHealthStatus.MODIFIED_ON_DISK -> "Modified on Disk"
                                else -> "Healthy"
                            }
                            Surface(
                                shape = RoundedCornerShape(13.dp),
                                color = if (isMissingOrEmpty) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
                                else MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(
                                    1.dp,
                                    if (isMissingOrEmpty) MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
                                    else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (isMissingOrEmpty) {
                                            Toast.makeText(context, "File is missing on disk. Tap Relink to restore.", Toast.LENGTH_LONG).show()
                                        } else {
                                            container.sessionManager.setActiveProject(projectId, project?.name)
                                            onOpenFile(doc)
                                        }
                                    }
                                    .testTag("project_asset_row_${doc.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    MediaFileThumbnail(doc = doc, width = 44.dp, height = 54.dp)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(doc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            buildString {
                                                append(PdfValidationAndIo.formatBytes(doc.sizeBytes))
                                                append(if (isDerived) " · Derived Output" else " · Source Asset")
                                                append(" · $healthLabel")
                                            },
                                            style = MonoLabelStyle,
                                            color = if (isMissingOrEmpty) MaterialTheme.colorScheme.error
                                            else if (health?.status == ProjectAssetHealthStatus.MODIFIED_ON_DISK) MaterialTheme.colorScheme.tertiary
                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (isMissingOrEmpty) {
                                        FilledTonalButton(
                                            onClick = {
                                                relinkTargetDoc = doc
                                                relinkLauncher.launch(arrayOf("*/*"))
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.testTag("project_relink_btn_${doc.id}")
                                        ) { Text("Relink") }
                                    } else {
                                        IconButton(onClick = { openWithDoc = doc }) {
                                            Icon(Icons.Outlined.AutoFixHigh, contentDescription = "Handoff to compatible studio")
                                        }
                                    }
                                    IconButton(onClick = {
                                        scope.launch { container.workspaceRepo.removeFileFromProject(projectId, doc.id) }
                                    }) {
                                        Icon(Icons.Outlined.LinkOff, contentDescription = "Unlink from project")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    openWithDoc?.let { target ->
        val compatible = remember(target.id) { StudioCapabilityRegistry.compatibleToolsForFile(target.name) }
        AlertDialog(
            onDismissRequest = { openWithDoc = null },
            title = { Text("Cross-Studio Handoff · ${target.name}") },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 340.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        Text(
                            "Project context and asset lineage will remain connected when you save outputs from the target studio.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    items(compatible, key = { it.id }) { tool ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().clickable {
                                container.sessionManager.setActiveProject(projectId, project?.name)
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
                                Icon(tool.icon, null, tint = tool.suite.accent, modifier = Modifier.size(18.dp))
                                Text(tool.title, style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { openWithDoc = null }) { Text("Close") } }
        )
    }

    if (showAddFromLibrary) {
        val linkedIds = linkedFiles.map { it.id }.toSet()
        val candidates = allDocs.filter { it.id !in linkedIds }
        AlertDialog(
            onDismissRequest = { showAddFromLibrary = false },
            title = { Text("Link Library File") },
            text = {
                if (candidates.isEmpty()) {
                    Text("All files in your library are already linked to this project (or library is empty).")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        candidates.take(15).forEach { doc ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    scope.launch {
                                        container.workspaceRepo.addFileToProject(projectId, doc.id)
                                        Toast.makeText(context, "Linked ${doc.name}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(doc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text(doc.mediaCategory, style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAddFromLibrary = false }) { Text("Done") } }
        )
    }
}
