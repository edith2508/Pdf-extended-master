package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.ProjectEntity
import com.example.data.local.WorkspaceDocumentEntity
import com.example.data.local.WorkspaceRepository
import com.example.domain.model.StudioMediaCategory
import com.example.domain.model.StudioToolEntry
import com.example.domain.model.StudioToolTarget
import com.example.domain.model.UnifiedStudioCatalog
import com.example.engine.PdfValidationAndIo
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.WarningAmber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Allows any ToolResultActionCard anywhere in the app to offer "Continue in Compatible Tool…"
 * seamlessly without requiring boilerplate callbacks across every sub-view.
 */
val LocalContinueInTool = staticCompositionLocalOf<((StudioToolTarget, Long) -> Unit)?> { null }

fun iconForMediaCategory(category: StudioMediaCategory): ImageVector = when (category) {
    StudioMediaCategory.PDF -> Icons.Outlined.PictureAsPdf
    StudioMediaCategory.IMAGE -> Icons.Outlined.Image
    StudioMediaCategory.VIDEO -> Icons.Outlined.Movie
    StudioMediaCategory.AUDIO -> Icons.Outlined.Audiotrack
    StudioMediaCategory.DOCUMENT -> Icons.Outlined.Description
    StudioMediaCategory.SPREADSHEET -> Icons.Outlined.TableChart
    StudioMediaCategory.PRESENTATION -> Icons.Outlined.Slideshow
    StudioMediaCategory.ARCHIVE -> Icons.Outlined.FolderZip
    StudioMediaCategory.OTHER -> Icons.Outlined.InsertDriveFile
}

fun formatDurationShort(durationMs: Long): String {
    if (durationMs <= 0L) return "0:00"
    val totalSec = durationMs / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}

@Composable
fun OfflinePrivacyBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = VerifiedEmerald.copy(alpha = 0.12f),
        contentColor = VerifiedEmerald,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, VerifiedEmerald.copy(alpha = 0.30f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.VerifiedUser,
                contentDescription = "Offline private processing active",
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "100% On-Device · Offline",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
fun SignedDocumentWarningBanner(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = WarningAmber.copy(alpha = 0.14f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = "Digital signature warning",
                tint = WarningAmber,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = "This PDF contains a digital signature. Modifying pages or metadata will invalidate existing cryptographic signatures. Forge Studio saves changes to a new copy so your original remains intact.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun MediaFileThumbnail(
    doc: WorkspaceDocumentEntity,
    width: Dp = 56.dp,
    height: Dp = 68.dp,
    modifier: Modifier = Modifier
) {
    val category = remember(doc.mediaCategory, doc.name) {
        StudioMediaCategory.fromId(doc.mediaCategory).let {
            if (it == StudioMediaCategory.OTHER) StudioMediaCategory.detect(doc.name, doc.mimeType) else it
        }
    }
    if (category == StudioMediaCategory.PDF) {
        PdfPageThumbnail(filePath = doc.filePath, width = width, height = height, modifier = modifier)
        return
    }
    var imageBitmap by remember(doc.filePath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(doc.filePath, category) {
        if (category == StudioMediaCategory.IMAGE) {
            imageBitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    BitmapFactory.decodeFile(doc.filePath, opts)
                }.getOrNull()
            }
        }
    }
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center
    ) {
        val bmp = imageBitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = doc.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = iconForMediaCategory(category),
                contentDescription = category.label,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
fun PdfPageThumbnail(
    filePath: String,
    pageIndex: Int = 0,
    width: Dp = 76.dp,
    height: Dp = 102.dp,
    password: String = "",
    modifier: Modifier = Modifier
) {
    var bitmap by remember(filePath, pageIndex) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(filePath, pageIndex) {
        val file = File(filePath)
        if (file.exists() && file.extension.equals("pdf", ignoreCase = true)) {
            bitmap = PdfValidationAndIo.renderPageBitmap(file, pageIndex, targetWidthPx = 220, password = password)
        }
    }

    Box(
        modifier = modifier
            .size(width = width, height = height)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Page ${pageIndex + 1} preview",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.PictureAsPdf,
                contentDescription = "PDF preview placeholder",
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                modifier = Modifier.size(28.dp)
            )
        }
    }
}

/**
 * Direct-Tool File Input Card: supports Import from Device (using Android Photo Picker for
 * images/videos and SAF for all documents), Pick from Library (filtered by category),
 * 1-tap Recent compatible files, and Pick from Project — always binding the file directly
 * to the active tool without redirecting away.
 */
@Composable
fun UniversalFileInputCard(
    title: String,
    selectedDoc: WorkspaceDocumentEntity?,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    workspaceRepo: WorkspaceRepository,
    acceptedCategory: StudioMediaCategory? = null,
    mimeTypes: Array<String> = arrayOf("*/*"),
    onSelectFile: (WorkspaceDocumentEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val sessionManager = LocalStudioSessionManager.current
    var showLibraryDialog by remember { mutableStateOf(false) }

    val onPickAndSync: (WorkspaceDocumentEntity) -> Unit = { doc ->
        sessionManager?.setActiveDocument(doc)
        onSelectFile(doc)
    }

    val matchingDocs = remember(workspaceDocs, acceptedCategory) {
        if (acceptedCategory == null) workspaceDocs
        else workspaceDocs.filter {
            StudioMediaCategory.fromId(it.mediaCategory) == acceptedCategory ||
                StudioMediaCategory.detect(it.name, it.mimeType) == acceptedCategory
        }
    }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                workspaceRepo.importUriToWorkspace(uri, sourceTool = "DIRECT_TOOL_IMPORT")
                    .onSuccess { imported -> onPickAndSync(imported) }
                    .onFailure { Toast.makeText(context, it.message ?: "Import failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                workspaceRepo.importUriToWorkspace(uri, sourceTool = "DIRECT_MEDIA_IMPORT")
                    .onSuccess { imported -> onPickAndSync(imported) }
                    .onFailure { Toast.makeText(context, it.message ?: "Import failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(
                        onClick = { showLibraryDialog = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("pick_workspace_doc_btn")
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Library")
                    }
                    OutlinedButton(
                        onClick = {
                            when (acceptedCategory) {
                                StudioMediaCategory.IMAGE -> photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                                StudioMediaCategory.VIDEO -> photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                )
                                else -> openDocLauncher.launch(mimeTypes)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("import_device_doc_btn")
                    ) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Device")
                    }
                }
            }

            if (selectedDoc != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MediaFileThumbnail(doc = selectedDoc, width = 48.dp, height = 60.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = selectedDoc.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val detailLine = buildString {
                            if (selectedDoc.pageCount > 0) append("${selectedDoc.pageCount} pg · ")
                            if (selectedDoc.widthPx > 0 && selectedDoc.heightPx > 0) append("${selectedDoc.widthPx}×${selectedDoc.heightPx} · ")
                            if (selectedDoc.durationMs > 0L) append("${formatDurationShort(selectedDoc.durationMs)} · ")
                            append(PdfValidationAndIo.formatBytes(selectedDoc.sizeBytes))
                        }
                        Text(
                            text = detailLine,
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (selectedDoc.isEncrypted) {
                                Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(Icons.Outlined.Lock, contentDescription = "Protected", modifier = Modifier.size(12.dp))
                                        Text("Protected", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                            if (selectedDoc.isSigned) {
                                Surface(shape = RoundedCornerShape(999.dp), color = VerifiedEmerald.copy(alpha = 0.14f)) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(Icons.Outlined.VerifiedUser, contentDescription = "Signed", tint = VerifiedEmerald, modifier = Modifier.size(12.dp))
                                        Text("Signed", style = MaterialTheme.typography.labelSmall, color = VerifiedEmerald)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                Text(
                    text = "Import directly from your device or pick a compatible file from your local library to begin immediately.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (matchingDocs.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(matchingDocs.take(5), key = { it.id }) { recent ->
                            AssistChip(
                                onClick = { onPickAndSync(recent) },
                                label = {
                                    Text(recent.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp))
                                },
                                leadingIcon = {
                                    Icon(
                                        iconForMediaCategory(StudioMediaCategory.detect(recent.name, recent.mimeType)),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showLibraryDialog) {
        AlertDialog(
            onDismissRequest = { showLibraryDialog = false },
            title = { Text("Select from Local Library") },
            text = {
                if (matchingDocs.isEmpty()) {
                    Text("No matching files in your library yet. Tap 'Device' to import directly into this tool.")
                } else {
                    Column(
                        modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        matchingDocs.take(25).forEach { doc ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onPickAndSync(doc)
                                        showLibraryDialog = false
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        iconForMediaCategory(StudioMediaCategory.detect(doc.name, doc.mimeType)),
                                        null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(doc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            PdfValidationAndIo.formatBytes(doc.sizeBytes),
                                            style = MonoLabelStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLibraryDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
fun DocumentSelectorCard(
    title: String = "Source Document",
    selectedDoc: WorkspaceDocumentEntity?,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    workspaceRepo: WorkspaceRepository,
    mimeTypes: Array<String> = arrayOf("application/pdf"),
    onSelectWorkspaceDoc: (WorkspaceDocumentEntity) -> Unit,
    onImportedFile: (WorkspaceDocumentEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    val category = if (mimeTypes.size == 1 && mimeTypes.first() == "application/pdf") StudioMediaCategory.PDF else null
    UniversalFileInputCard(
        title = title,
        selectedDoc = selectedDoc,
        workspaceDocs = workspaceDocs,
        workspaceRepo = workspaceRepo,
        acceptedCategory = category,
        mimeTypes = mimeTypes,
        onSelectFile = { doc ->
            onSelectWorkspaceDoc(doc)
            onImportedFile(doc)
        },
        modifier = modifier
    )
}

@Composable
fun ToolResultActionCard(
    title: String,
    summary: String,
    outputFile: File,
    mimeType: String = StudioMediaCategory.mimeForExtension(outputFile.extension),
    workspaceRepo: WorkspaceRepository,
    onOpenInReader: ((File) -> Unit)? = null,
    onContinueInTool: ((StudioToolTarget, Long) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ambientContinue = LocalContinueInTool.current
    val effectiveContinue = onContinueInTool ?: ambientContinue
    val projects by workspaceRepo.allProjects.collectAsStateWithLifecycle(initialValue = emptyList())
    var showAddToProjectDialog by remember { mutableStateOf(false) }
    var showContinueMenu by remember { mutableStateOf(false) }
    var newProjectName by remember { mutableStateOf("") }

    val outCategory = remember(outputFile.name) { StudioMediaCategory.detect(outputFile.name, mimeType) }
    val compatibleNextTools = remember(outCategory) { UnifiedStudioCatalog.compatibleNextToolsFor(outCategory) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(mimeType)
    ) { uri ->
        if (uri != null) {
            scope.launch {
                workspaceRepo.exportFileToUri(outputFile, uri)
                    .onSuccess { Toast.makeText(context, "Saved copy to selected folder.", Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(context, it.message ?: "Export failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = VerifiedEmerald.copy(alpha = 0.09f),
        border = BorderStroke(1.dp, VerifiedEmerald.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.CheckCircle, contentDescription = "Operation validated", tint = VerifiedEmerald)
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            }
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = "${outputFile.name} · ${PdfValidationAndIo.formatBytes(outputFile.length())} · Original preserved",
                style = MonoLabelStyle,
                color = MaterialTheme.colorScheme.onSurface
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onOpenInReader != null && outputFile.extension.equals("pdf", ignoreCase = true)) {
                    item {
                        Button(
                            onClick = { onOpenInReader(outputFile) },
                            modifier = Modifier.testTag("result_open_reader_btn")
                        ) {
                            Icon(Icons.Outlined.MenuBook, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open")
                        }
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = { exportLauncher.launch(outputFile.name) },
                        modifier = Modifier.testTag("result_export_btn")
                    ) {
                        Icon(Icons.Outlined.SaveAlt, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save As")
                    }
                }
                item {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val intent = workspaceRepo.createShareIntent(outputFile, mimeType)
                                context.startActivity(android.content.Intent.createChooser(intent, "Share ${outputFile.name}"))
                            }.onFailure { Toast.makeText(context, it.message ?: "Unable to share", Toast.LENGTH_SHORT).show() }
                        },
                        modifier = Modifier.testTag("result_share_btn")
                    ) {
                        Icon(Icons.Outlined.Share, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Share")
                    }
                }
                item {
                    OutlinedButton(
                        onClick = { showAddToProjectDialog = true },
                        modifier = Modifier.testTag("result_add_project_btn")
                    ) {
                        Icon(Icons.Outlined.CreateNewFolder, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add to Project")
                    }
                }
                if (effectiveContinue != null && compatibleNextTools.isNotEmpty()) {
                    item {
                        Box {
                            FilledTonalButton(
                                onClick = { showContinueMenu = true },
                                modifier = Modifier.testTag("result_continue_tool_btn")
                            ) {
                                Icon(Icons.Outlined.ArrowForward, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Continue In…")
                            }
                            DropdownMenu(
                                expanded = showContinueMenu,
                                onDismissRequest = { showContinueMenu = false }
                            ) {
                                compatibleNextTools.forEach { nextTool ->
                                    DropdownMenuItem(
                                        text = { Text(nextTool.title) },
                                        leadingIcon = { Icon(nextTool.icon, null, Modifier.size(18.dp)) },
                                        onClick = {
                                            showContinueMenu = false
                                            scope.launch {
                                                val doc = workspaceRepo.registerFileInWorkspace(outputFile, sourceTool = "CONTINUITY")
                                                effectiveContinue(nextTool.target, doc.id)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                if (outputFile.extension.equals("pdf", ignoreCase = true)) {
                    item {
                        OutlinedButton(
                            onClick = {
                                workspaceRepo.printPdfFile(context, outputFile)
                                    .onFailure { Toast.makeText(context, it.message ?: "Print unavailable", Toast.LENGTH_SHORT).show() }
                            },
                            modifier = Modifier.testTag("result_print_btn")
                        ) {
                            Icon(Icons.Outlined.Print, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Print")
                        }
                    }
                }
            }
        }
    }

    if (showAddToProjectDialog) {
        AlertDialog(
            onDismissRequest = { showAddToProjectDialog = false },
            title = { Text("Add Output to Project") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (projects.isNotEmpty()) {
                        Text("Existing Projects", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        projects.take(6).forEach { proj ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch {
                                            val doc = workspaceRepo.registerFileInWorkspace(outputFile, sourceTool = "PROJECT_LINK")
                                            workspaceRepo.addFileToProject(proj.id, doc.id)
                                            Toast.makeText(context, "Linked to project \"${proj.name}\".", Toast.LENGTH_SHORT).show()
                                            showAddToProjectDialog = false
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Outlined.Workspaces, null, tint = MaterialTheme.colorScheme.primary)
                                    Text(proj.name, style = MaterialTheme.typography.titleSmall)
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = newProjectName,
                        onValueChange = { newProjectName = it },
                        label = { Text("Or create new project") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = newProjectName.isNotBlank(),
                    onClick = {
                        scope.launch {
                            val pid = workspaceRepo.createProject(newProjectName)
                            val doc = workspaceRepo.registerFileInWorkspace(outputFile, sourceTool = "PROJECT_LINK")
                            workspaceRepo.addFileToProject(pid, doc.id)
                            Toast.makeText(context, "Created project & linked file.", Toast.LENGTH_SHORT).show()
                            newProjectName = ""
                            showAddToProjectDialog = false
                        }
                    }
                ) { Text("Create & Link") }
            },
            dismissButton = {
                TextButton(onClick = { showAddToProjectDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
fun SignatureDrawPad(
    strokes: List<List<Offset>>,
    inkColor: Color,
    strokeWidth: Float,
    onAddStroke: (List<Offset>) -> Unit,
    modifier: Modifier = Modifier
) {
    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(180.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White)
            .border(1.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .pointerInput(inkColor, strokeWidth) {
                detectDragGestures(
                    onDragStart = { offset -> activePoints = listOf(offset) },
                    onDrag = { change, _ ->
                        change.consume()
                        activePoints = activePoints + change.position
                    },
                    onDragEnd = {
                        if (activePoints.size >= 2) onAddStroke(activePoints)
                        activePoints = emptyList()
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val guideY = size.height * 0.76f
            drawLine(
                color = Color(0xFFE0DDD5),
                start = Offset(24f, guideY),
                end = Offset(size.width - 24f, guideY),
                strokeWidth = 2f
            )
            fun drawPathPoints(pts: List<Offset>) {
                if (pts.size < 2) return
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(pts.first().x, pts.first().y)
                    for (i in 1 until pts.size) {
                        val prev = pts[i - 1]
                        val curr = pts[i]
                        quadraticTo(prev.x, prev.y, (prev.x + curr.x) / 2f, (prev.y + curr.y) / 2f)
                    }
                }
                drawPath(
                    path = path,
                    color = inkColor,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
            strokes.forEach { drawPathPoints(it) }
            drawPathPoints(activePoints)
        }
        if (strokes.isEmpty() && activePoints.isEmpty()) {
            Text(
                text = "Sign here with finger or stylus",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF9AA1AC),
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

fun renderSignatureStrokesToPng(
    strokes: List<List<Offset>>,
    canvasWidthPx: Int = 900,
    canvasHeightPx: Int = 340,
    inkColor: Color = Color(0xFF16191D),
    targetFile: File
): File {
    val bmp = Bitmap.createBitmap(canvasWidthPx, canvasHeightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor.toArgb()
        style = Paint.Style.STROKE
        strokeWidth = 8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val allPts = strokes.flatten()
    if (allPts.isNotEmpty()) {
        val minX = allPts.minOf { it.x }
        val maxX = allPts.maxOf { it.x }.coerceAtLeast(minX + 10f)
        val minY = allPts.minOf { it.y }
        val maxY = allPts.maxOf { it.y }.coerceAtLeast(minY + 10f)
        val scale = minOf((canvasWidthPx - 60f) / (maxX - minX), (canvasHeightPx - 60f) / (maxY - minY))
        for (stroke in strokes) {
            if (stroke.size < 2) continue
            val path = Path()
            path.moveTo(30f + (stroke[0].x - minX) * scale, 30f + (stroke[0].y - minY) * scale)
            for (i in 1 until stroke.size) {
                path.lineTo(30f + (stroke[i].x - minX) * scale, 30f + (stroke[i].y - minY) * scale)
            }
            canvas.drawPath(path, paint)
        }
    }
    targetFile.parentFile?.mkdirs()
    FileOutputStream(targetFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bmp.recycle()
    return targetFile
}

fun renderTypedSignatureToPng(
    typedName: String,
    inkColor: Color = Color(0xFF16191D),
    targetFile: File
): File {
    val bmp = Bitmap.createBitmap(900, 260, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor.toArgb()
        textSize = 110f
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.ITALIC)
        textSkewX = -0.25f
    }
    val text = typedName.ifBlank { "Signature" }
    val width = paint.measureText(text).coerceAtLeast(1f)
    if (width > 820f) paint.textSize *= (820f / width)
    canvas.drawText(text, 40f, 175f, paint)
    targetFile.parentFile?.mkdirs()
    FileOutputStream(targetFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bmp.recycle()
    return targetFile
}

@Composable
fun ColorSwatchRow(
    selectedArgb: Long,
    onSelect: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val swatches = listOf(
        0xFF16191DL,
        0xFFC63226L,
        0xFF1D4ED8L,
        0xFF0F766EL,
        0xFFD97706L,
        0xFF6D28D9L,
        0xFFFACC15L
    )
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        swatches.forEach { argb ->
            val selected = argb == selectedArgb
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .border(
                        width = if (selected) 3.dp else 1.dp,
                        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                        shape = CircleShape
                    )
                    .clickable { onSelect(argb) }
            )
        }
    }
}
