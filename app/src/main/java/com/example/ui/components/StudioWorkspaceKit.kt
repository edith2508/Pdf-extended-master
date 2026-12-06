package com.example.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.ToolProfileStore
import com.example.data.local.WorkspaceDocumentEntity
import com.example.data.local.WorkspaceRepository
import com.example.domain.model.ExpandedFileCategory
import com.example.domain.model.StudioMediaCategory
import com.example.engine.PdfValidationAndIo
import com.example.engine.StudioSessionManager
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.StudioWindowWidthClass
import kotlinx.coroutines.launch
import java.io.File

val LocalStudioSessionManager = staticCompositionLocalOf<StudioSessionManager?> { null }
val LocalToolProfileStore = staticCompositionLocalOf<ToolProfileStore?> { null }

/**
 * Unified adaptive workspace shell for all Forge Studio 2.6 tools & studios.
 * Delegates inspector hosting directly to [UniversalInspectorScaffold] so every studio
 * shares one adaptive side-pane (Medium/Expanded) & ModalBottomSheet (Compact) inspector architecture.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveStudioWorkspace(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    inspectorTitle: String = "Options",
    inspectorTarget: InspectorTargetDescriptor? = null,
    hasInspector: Boolean = false,
    inspectorOpen: Boolean = false,
    onToggleInspector: (Boolean) -> Unit = {},
    topBarActions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    onResetInspector: (() -> Unit)? = null,
    inspectorCanUndo: Boolean = false,
    inspectorCanRedo: Boolean = false,
    onInspectorUndo: (() -> Unit)? = null,
    onInspectorRedo: (() -> Unit)? = null,
    inspectorValidationBanner: Pair<String, InspectorBannerSeverity>? = null,
    inspectorContent: @Composable ColumnScope.() -> Unit = {},
    content: @Composable BoxScope.() -> Unit
) {
    val windowClass = LocalStudioWindowClass.current
    val isSideInspectorLayout = hasInspector && windowClass != StudioWindowWidthClass.COMPACT
    val resolvedTarget = inspectorTarget ?: InspectorTargetDescriptor(
        objectKindLabel = title,
        title = inspectorTitle,
        subtitle = subtitle.orEmpty(),
        icon = Icons.Outlined.Tune
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("studio_workspace_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    topBarActions()
                    if (hasInspector) {
                        val active = inspectorOpen
                        FilledTonalIconToggleButton(
                            checked = active,
                            onCheckedChange = { onToggleInspector(it) },
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .testTag("studio_inspector_toggle_btn")
                        ) {
                            Icon(
                                imageVector = if (active && isSideInspectorLayout) Icons.Outlined.ViewSidebar else Icons.Outlined.Tune,
                                contentDescription = inspectorTitle
                            )
                        }
                    }
                }
            )
        },
        bottomBar = bottomBar
    ) { padding ->
        if (hasInspector) {
            UniversalInspectorScaffold(
                isInspectorOpen = inspectorOpen,
                onDismissInspector = { onToggleInspector(false) },
                target = resolvedTarget,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                onReset = onResetInspector,
                canUndo = inspectorCanUndo,
                canRedo = inspectorCanRedo,
                onUndo = onInspectorUndo,
                onRedo = onInspectorRedo,
                validationBanner = inspectorValidationBanner,
                inspectorContent = inspectorContent,
                workspaceContent = content
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                content = content
            )
        }
    }
}

/**
 * Clean, single-row file attachment bar replacing bulky multi-button cards.
 * Supports automatic active-session file binding, library browsing, recent outputs, and device import.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompactFileAttachmentBar(
    label: String,
    selectedDoc: WorkspaceDocumentEntity?,
    allowedCategories: Set<StudioMediaCategory>,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    workspaceRepo: WorkspaceRepository,
    onSelected: (WorkspaceDocumentEntity) -> Unit,
    modifier: Modifier = Modifier,
    allowClear: Boolean = false,
    onClear: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionManager = LocalStudioSessionManager.current
    val sessionState = sessionManager?.state?.collectAsStateWithLifecycle()?.value
    var showPickerSheet by remember { mutableStateOf(false) }

    val matchingDocs = remember(workspaceDocs, allowedCategories) {
        workspaceDocs.filter { StudioMediaCategory.fromId(it.mediaCategory) in allowedCategories }
    }
    val recentCompatible = remember(sessionState?.recentOutputs, allowedCategories) {
        sessionState?.recentOutputs.orEmpty().filter {
            StudioMediaCategory.fromId(it.mediaCategory) in allowedCategories && File(it.filePath).exists()
        }
    }

    val isVisualOnly = remember(allowedCategories) {
        allowedCategories.all { it == StudioMediaCategory.IMAGE || it == StudioMediaCategory.VIDEO }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                workspaceRepo.importUriToWorkspace(uri, sourceTool = "STUDIO_IMPORT")
                    .onSuccess { doc ->
                        sessionManager?.setActiveDocument(doc)
                        onSelected(doc)
                        showPickerSheet = false
                    }
                    .onFailure {
                        Toast.makeText(context, it.message ?: "Import failed", Toast.LENGTH_LONG).show()
                    }
            }
        }
    }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                workspaceRepo.importUriToWorkspace(uri, sourceTool = "STUDIO_IMPORT")
                    .onSuccess { doc ->
                        sessionManager?.setActiveDocument(doc)
                        onSelected(doc)
                        showPickerSheet = false
                    }
                    .onFailure {
                        Toast.makeText(context, it.message ?: "Import failed", Toast.LENGTH_LONG).show()
                    }
            }
        }
    }

    fun launchDeviceImport() {
        if (isVisualOnly) {
            val type = when {
                allowedCategories == setOf(StudioMediaCategory.IMAGE) -> ActivityResultContracts.PickVisualMedia.ImageOnly
                allowedCategories == setOf(StudioMediaCategory.VIDEO) -> ActivityResultContracts.PickVisualMedia.VideoOnly
                else -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
            }
            photoPickerLauncher.launch(PickVisualMediaRequest(type))
        } else {
            val mimes = buildList {
                if (StudioMediaCategory.PDF in allowedCategories) add("application/pdf")
                if (StudioMediaCategory.IMAGE in allowedCategories) add("image/*")
                if (StudioMediaCategory.VIDEO in allowedCategories) add("video/*")
                if (StudioMediaCategory.AUDIO in allowedCategories) add("audio/*")
                if (StudioMediaCategory.DOCUMENT in allowedCategories) {
                    add("text/*")
                    add("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                    add("application/vnd.openxmlformats-officedocument.presentationml.presentation")
                }
                if (StudioMediaCategory.ARCHIVE in allowedCategories) add("application/zip")
                if (isEmpty() || StudioMediaCategory.OTHER in allowedCategories) add("*/*")
            }.toTypedArray()
            safLauncher.launch(mimes)
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { showPickerSheet = true }
            .testTag("compact_file_attachment_bar"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (selectedDoc != null) {
                MediaFileThumbnail(doc = selectedDoc, width = 40.dp, height = 46.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedDoc.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = buildString {
                        append(ExpandedFileCategory.fromFileName(selectedDoc.name).shortLabel)
                        if (selectedDoc.pageCount > 0) append(" · ${selectedDoc.pageCount} pg")
                        append(" · ${PdfValidationAndIo.formatBytes(selectedDoc.sizeBytes)}")
                    }
                    Text(
                        text = meta,
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                if (allowClear) {
                    IconButton(onClick = onClear) {
                        Icon(Icons.Outlined.Close, contentDescription = "Clear attached file")
                    }
                }
                FilledTonalButton(
                    onClick = { showPickerSheet = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("Change")
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.AttachFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Pick from Library, Recent Outputs, or Device",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = { showPickerSheet = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("Select")
                }
            }
        }
    }

    if (showPickerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPickerSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            var search by remember { mutableStateOf("") }
            val filtered = remember(matchingDocs, search) {
                val q = search.trim().lowercase()
                if (q.isEmpty()) matchingDocs else matchingDocs.filter { it.name.lowercase().contains(q) }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(label, style = MaterialTheme.typography.titleMedium)
                    FilledTonalButton(
                        onClick = { launchDeviceImport() },
                        modifier = Modifier.testTag("picker_import_device_btn")
                    ) {
                        Icon(Icons.Outlined.UploadFile, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import Device")
                    }
                }

                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Filter local files…") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (recentCompatible.isNotEmpty() && search.isBlank()) {
                        item {
                            Text(
                                "Recent Session Outputs",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        items(recentCompatible.take(3), key = { "recent_${it.id}" }) { doc ->
                            PickerDocRow(doc = doc, badge = "Recent") {
                                sessionManager?.setActiveDocument(doc)
                                onSelected(doc)
                                showPickerSheet = false
                            }
                        }
                        item { Spacer(Modifier.height(4.dp)) }
                    }

                    item {
                        Text(
                            "Local Library (${filtered.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (filtered.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    "No compatible files in your local library yet. Tap 'Import Device' above to bring in a file locally.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }
                    } else {
                        items(filtered, key = { it.id }) { doc ->
                            PickerDocRow(doc = doc) {
                                sessionManager?.setActiveDocument(doc)
                                onSelected(doc)
                                showPickerSheet = false
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerDocRow(
    doc: WorkspaceDocumentEntity,
    badge: String? = null,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MediaFileThumbnail(doc = doc, width = 36.dp, height = 42.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(doc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    buildString {
                        append(ExpandedFileCategory.fromFileName(doc.name).shortLabel)
                        if (doc.pageCount > 0) append(" · ${doc.pageCount} pg")
                        append(" · ${PdfValidationAndIo.formatBytes(doc.sizeBytes)}")
                    },
                    style = MonoLabelStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (badge != null) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

/**
 * Subtle single-row indicator that saved reusable tool preferences are active ("Enter once, reuse everywhere").
 */
@Composable
fun ReusableProfileStrip(
    profileLabel: String,
    isSavedProfile: Boolean,
    onOpenInspector: () -> Unit,
    onReset: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isSavedProfile) Icons.Outlined.AutoAwesome else Icons.Outlined.Tune,
                contentDescription = null,
                tint = if (isSavedProfile) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = if (isSavedProfile) "Saved profile · $profileLabel" else profileLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onOpenInspector,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.height(30.dp)
            ) {
                Text("Options", style = MaterialTheme.typography.labelMedium)
            }
            if (isSavedProfile && onReset != null) {
                TextButton(
                    onClick = onReset,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text("Reset", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/**
 * Refined section header used across Forge Studio 2.0 screens without visual noise.
 */
@Composable
fun StudioSectionHeader(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

/**
 * Clean tonal container replacing heavy elevated cards.
 */
@Composable
fun StudioTonalPanel(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    bordered: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = if (bordered) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
fun StudioProcessingBanner(
    message: String,
    progress: Float? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(message, style = MaterialTheme.typography.labelLarge)
            }
            if (progress != null && progress > 0f) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
            }
        }
    }
}

@Composable
fun StudioErrorBanner(
    message: String,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val semantic = LocalStudioSemanticColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = semantic.dangerContainer,
        border = BorderStroke(1.dp, semantic.danger.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = semantic.danger)
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (onDismiss != null) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = "Dismiss error")
                }
            }
        }
    }
}

@Composable
fun StudioEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.size(56.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            }
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (actionLabel != null && onAction != null) {
            FilledTonalButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}
