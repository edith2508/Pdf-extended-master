package com.example.ui.components

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.PdfValidationAndIo
import com.example.engine.SpreadsheetFormulaEngine
import com.example.engine.ZipInspectionReport
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.MonoBodyStyle
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

/**
 * Universal Output Review, Validation & Final Approval Modal.
 * Inspects REAL generated temporary output before committing to final storage,
 * never silently overwrites original files, and supports reprocess/edit return,
 * single-tap Final Approval ("Confirm & Save Copy"), Export/Share/Print, and
 * cross-tool continuation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UniversalOutputReviewDialog(
    staged: StagedOutputResult,
    container: AppContainer,
    onBackToEdit: () -> Unit,
    onCommitted: (List<File>, WorkspaceDocumentEntity?) -> Unit = { _, _ -> },
    onOpenPdfReader: ((File) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val semantic = LocalStudioSemanticColors.current
    val continueInTool = LocalContinueInTool.current
    val projects by container.workspaceRepo.allProjects.collectAsStateWithLifecycle(emptyList())
    val sessionState by container.sessionManager.state.collectAsStateWithLifecycle()

    var customBaseName by remember(staged.id) { mutableStateOf(staged.suggestedBaseName) }
    var selectedProjectId by remember(staged.id) { mutableStateOf(sessionState.activeProjectId) }
    var isCommitting by remember(staged.id) { mutableStateOf(false) }
    var commitError by remember(staged.id) { mutableStateOf<String?>(null) }
    var committedFiles by remember(staged.id) { mutableStateOf<List<File>?>(null) }
    var committedPrimaryDoc by remember(staged.id) { mutableStateOf<WorkspaceDocumentEntity?>(null) }

    val primaryCommitted = committedFiles?.firstOrNull()
    val safExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(staged.mimeType)
    ) { uri ->
        val src = primaryCommitted ?: staged.primaryFile
        if (uri != null && src.exists()) {
            scope.launch {
                container.workspaceRepo.exportFileToUri(src, uri)
                    .onSuccess { Toast.makeText(context, "Exported to selected location", Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(context, it.message ?: "Export failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    Dialog(
        onDismissRequest = {
            if (committedFiles != null) {
                onBackToEdit()
            } else {
                container.sessionManager.dismissReviewAndCleanup(staged)
                onBackToEdit()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .testTag("universal_output_review_screen"),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (committedFiles == null) {
                                    container.sessionManager.dismissReviewAndCleanup(staged)
                                }
                                onBackToEdit()
                            },
                            modifier = Modifier.testTag("review_back_to_edit_btn")
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = "Return to editing")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = if (committedFiles != null) "Saved to Library" else "Output Review",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "${staged.toolTitle} · ${staged.validation.formatLabel}",
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        val (badgeColor, badgeBg, badgeIcon) = when (staged.validation.outcome) {
                            ValidationOutcome.VERIFIED -> Triple(semantic.success, semantic.successContainer, Icons.Outlined.Verified)
                            ValidationOutcome.VERIFIED_WITH_WARNINGS -> Triple(semantic.warning, semantic.warningContainer, Icons.Outlined.WarningAmber)
                            ValidationOutcome.INCOMPLETE -> Triple(semantic.warning, semantic.warningContainer, Icons.Outlined.HourglassEmpty)
                            ValidationOutcome.UNSUPPORTED -> Triple(semantic.danger, semantic.dangerContainer, Icons.Outlined.HelpOutline)
                            ValidationOutcome.FAILED -> Triple(semantic.danger, semantic.dangerContainer, Icons.Outlined.ErrorOutline)
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = badgeBg,
                            modifier = Modifier.padding(end = 12.dp).testTag("review_validation_outcome_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = badgeIcon,
                                    contentDescription = staged.validation.outcome.badgeLabel,
                                    tint = badgeColor,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = staged.validation.outcome.badgeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = badgeColor
                                )
                            }
                        }
                    }
                )
            },
            bottomBar = {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (committedFiles == null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        container.sessionManager.dismissReviewAndCleanup(staged)
                                        onBackToEdit()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("review_reprocess_btn")
                                ) {
                                    Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Back to Edit")
                                }
                                Button(
                                    onClick = {
                                        scope.launch {
                                            isCommitting = true
                                            commitError = null
                                            container.sessionManager.commitStagedOutput(
                                                staged = staged,
                                                customBaseName = customBaseName,
                                                linkToProjectId = selectedProjectId
                                            ).onSuccess { res ->
                                                committedFiles = res.savedFiles
                                                committedPrimaryDoc = res.registeredDocs.firstOrNull()
                                                onCommitted(res.savedFiles, committedPrimaryDoc)
                                                Toast.makeText(
                                                    context,
                                                    "Saved ${res.savedFiles.first().name}",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }.onFailure { err ->
                                                commitError = err.message ?: "Unable to finalize output."
                                            }
                                            isCommitting = false
                                        }
                                    },
                                    enabled = staged.validation.isValid && !isCommitting,
                                    modifier = Modifier
                                        .weight(1.4f)
                                        .height(48.dp)
                                        .testTag("review_confirm_save_btn")
                                ) {
                                    Icon(Icons.Outlined.CheckCircle, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (isCommitting) "Saving…" else "Confirm & Save Copy")
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (primaryCommitted != null && primaryCommitted.extension.equals("pdf", true) && onOpenPdfReader != null) {
                                    FilledTonalButton(
                                        onClick = {
                                            onBackToEdit()
                                            onOpenPdfReader(primaryCommitted)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Outlined.MenuBook, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Open")
                                    }
                                }
                                FilledTonalButton(
                                    onClick = {
                                        val name = primaryCommitted?.name ?: "${customBaseName}.${staged.extension}"
                                        safExportLauncher.launch(name)
                                    },
                                    modifier = Modifier.weight(1f).testTag("review_export_saf_btn")
                                ) {
                                    Icon(Icons.Outlined.SaveAlt, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Save As")
                                }
                                FilledTonalButton(
                                    onClick = {
                                        val f = primaryCommitted ?: return@FilledTonalButton
                                        runCatching {
                                            val share = container.workspaceRepo.createShareIntent(f, staged.mimeType)
                                            context.startActivity(Intent.createChooser(share, "Share ${f.name}"))
                                        }.onFailure {
                                            Toast.makeText(context, it.message ?: "Share failed", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    modifier = Modifier.weight(1f).testTag("review_share_btn")
                                ) {
                                    Icon(Icons.Outlined.Share, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Share")
                                }
                                Button(
                                    onClick = onBackToEdit,
                                    modifier = Modifier.testTag("review_done_btn")
                                ) { Text("Done") }
                            }
                        }
                    }
                }
            }
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 880.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    commitError?.let { err ->
                        StudioErrorBanner(message = err, onDismiss = { commitError = null })
                    }

                    // 1. Real Generated Output Preview Adapter
                    val fileToPreview = primaryCommitted ?: staged.primaryFile
                    StudioTonalPanel {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Generated Output Preview", style = MaterialTheme.typography.titleSmall)
                            Text(
                                buildString {
                                    append(PdfValidationAndIo.formatBytes(staged.validation.outputSizeBytes))
                                    staged.validation.sizeDeltaSummary?.let { append(" · $it") }
                                },
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        if (staged.stagedFiles.size > 1) {
                            Text(
                                "${staged.stagedFiles.size} files generated · previewing primary output",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        when (staged.validation.previewKind) {
                            PreviewAdapterKind.PDF -> PdfOutputPreviewAdapter(
                                outputPdf = fileToPreview,
                                originalPdf = staged.originalFile?.takeIf { it.extension.equals("pdf", true) },
                                pageCount = staged.validation.pageCount ?: 1,
                                password = staged.previewPassword
                            )
                            PreviewAdapterKind.RICH_DOCUMENT -> RichDocumentOutputPreviewAdapter(
                                docFile = fileToPreview,
                                container = container
                            )
                            PreviewAdapterKind.SPREADSHEET -> SpreadsheetOutputPreviewAdapter(
                                sheetFile = fileToPreview,
                                container = container
                            )
                            PreviewAdapterKind.PRESENTATION -> PresentationOutputPreviewAdapter(
                                deckFile = fileToPreview,
                                container = container
                            )
                            PreviewAdapterKind.IMAGE -> ImageOutputPreviewAdapter(
                                outputImage = fileToPreview,
                                originalImage = staged.originalFile?.takeIf {
                                    ExpandedFileCategory.fromFileName(it.name) == ExpandedFileCategory.IMAGE
                                }
                            )
                            PreviewAdapterKind.VIDEO -> VideoOutputPreviewAdapter(videoFile = fileToPreview)
                            PreviewAdapterKind.AUDIO -> AudioOutputPreviewAdapter(
                                audioFile = fileToPreview,
                                container = container
                            )
                            PreviewAdapterKind.DOCUMENT_TEXT -> DocumentOutputPreviewAdapter(docFile = fileToPreview)
                            PreviewAdapterKind.ARCHIVE -> ArchiveOutputPreviewAdapter(
                                zipFile = fileToPreview,
                                container = container
                            )
                            PreviewAdapterKind.UNSUPPORTED -> UnsupportedOutputPreviewAdapter(
                                file = fileToPreview,
                                formatLabel = staged.validation.formatLabel,
                                fidelityNote = staged.validation.fidelityNote
                            )
                            else -> ReportOutputPreviewAdapter(
                                summary = staged.summary,
                                lines = staged.reportLines
                            )
                        }
                    }

                    // 2. Output Summary & Validation Verification Checklist
                    StudioTonalPanel {
                        Text("Validation & Summary", style = MaterialTheme.typography.titleSmall)
                        Text(
                            staged.summary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (staged.isDestructive) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = semantic.warningContainer
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Outlined.Shield, null, tint = semantic.warning, modifier = Modifier.size(18.dp))
                                    Text(
                                        "This operation alters content permanently in the new output copy. Your original file remains untouched.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }

                        staged.validation.fidelityNote?.takeIf { it.isNotBlank() }?.let { note ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                    Text(note, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            staged.validation.checks.forEach { chk ->
                                val (icon, tint) = when (chk.status) {
                                    ValidationCheckStatus.PASS -> Icons.Outlined.CheckCircleOutline to semantic.success
                                    ValidationCheckStatus.WARNING -> Icons.Outlined.WarningAmber to semantic.warning
                                    ValidationCheckStatus.INCOMPLETE -> Icons.Outlined.HourglassEmpty to semantic.warning
                                    ValidationCheckStatus.UNSUPPORTED -> Icons.Outlined.HelpOutline to semantic.danger
                                    ValidationCheckStatus.FAIL -> Icons.Outlined.Cancel to semantic.danger
                                }
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
                                    Column {
                                        Text(chk.label, style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            chk.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        // Independent Per-File Audit Breakdown for Multi-File Batches
                        if (staged.validation.perFileResults.size > 1) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Text(
                                "Per-File Validation Audit (${staged.validation.perFileResults.size} files)",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Column(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.testTag("review_per_file_audit_list")
                            ) {
                                staged.validation.perFileResults.forEach { pf ->
                                    val pfColor = when (pf.outcome) {
                                        ValidationOutcome.VERIFIED -> semantic.success
                                        ValidationOutcome.VERIFIED_WITH_WARNINGS, ValidationOutcome.INCOMPLETE -> semantic.warning
                                        ValidationOutcome.FAILED, ValidationOutcome.UNSUPPORTED -> semantic.danger
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    pf.fileName,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    pf.outcome.badgeLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = pfColor
                                                )
                                            }
                                            Text(
                                                "${pf.formatLabel} · ${PdfValidationAndIo.formatBytes(pf.sizeBytes)}",
                                                style = MonoLabelStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            pf.checks.filter { it.status != ValidationCheckStatus.PASS }.take(2).forEach { issue ->
                                                Text(
                                                    "• ${issue.label}: ${issue.detail}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = pfColor
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (staged.validation.metadata.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(staged.validation.metadata.entries.toList()) { (k, v) ->
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow
                                    ) {
                                        Text(
                                            text = "$k: $v",
                                            style = MonoLabelStyle,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 3. Final Output Naming & Project Link (before commit)
                    if (committedFiles == null) {
                        StudioTonalPanel {
                            Text("Save Details", style = MaterialTheme.typography.titleSmall)
                            OutlinedTextField(
                                value = customBaseName,
                                onValueChange = { customBaseName = it },
                                label = { Text("Output File Name") },
                                suffix = { Text(".${staged.extension}") },
                                singleLine = true,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth().testTag("review_filename_input")
                            )
                            if (projects.isNotEmpty()) {
                                Text(
                                    "Link Copy to Project (optional)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    item {
                                        FilterChip(
                                            selected = selectedProjectId == null,
                                            onClick = { selectedProjectId = null },
                                            label = { Text("Library Only") }
                                        )
                                    }
                                    items(projects, key = { it.id }) { proj ->
                                        FilterChip(
                                            selected = selectedProjectId == proj.id,
                                            onClick = { selectedProjectId = proj.id },
                                            label = { Text(proj.name) }
                                        )
                                    }
                                }
                            }
                        }
                    } else if (primaryCommitted != null) {
                        // 4. Post-Commit Cross-Tool Continuation & Contextual Assistant
                        val dismissedPostRecs by container.recommendationEngine.dismissedIds.collectAsStateWithLifecycle()
                        val postRec = remember(primaryCommitted.absolutePath, staged.toolId, dismissedPostRecs) {
                            container.recommendationEngine.recommendAfterOutput(primaryCommitted, staged.toolId, dismissedPostRecs)
                        }
                        if (postRec != null && continueInTool != null) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth().testTag("review_contextual_rec")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Outlined.TipsAndUpdates, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(postRec.title, style = MaterialTheme.typography.labelLarge)
                                        Text(postRec.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    FilledTonalButton(
                                        onClick = {
                                            onBackToEdit()
                                            val docId = committedPrimaryDoc?.id ?: 0L
                                            if (docId > 0L) continueInTool(postRec.target, docId)
                                            else scope.launch {
                                                val doc = container.workspaceRepo.registerFileInWorkspace(primaryCommitted, sourceTool = "CONTINUITY")
                                                continueInTool(postRec.target, doc.id)
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) { Text(postRec.actionLabel, style = MaterialTheme.typography.labelMedium) }
                                    IconButton(
                                        onClick = { container.recommendationEngine.dismiss(postRec.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) { Icon(Icons.Outlined.Close, contentDescription = "Dismiss recommendation", modifier = Modifier.size(16.dp)) }
                                }
                            }
                        }

                        val nextTools = remember(primaryCommitted.name, staged.toolId) {
                            StudioCapabilityRegistry.recommendedNextTools(primaryCommitted.name, staged.toolId)
                        }
                        if (nextTools.isNotEmpty() && continueInTool != null) {
                            StudioTonalPanel {
                                Text("Continue in Compatible Tool", style = MaterialTheme.typography.titleSmall)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(nextTools, key = { it.id }) { next ->
                                        AssistChip(
                                            onClick = {
                                                onBackToEdit()
                                                val docId = committedPrimaryDoc?.id ?: 0L
                                                if (docId > 0L) {
                                                    continueInTool(next.target, docId)
                                                } else {
                                                    scope.launch {
                                                        val doc = container.workspaceRepo.registerFileInWorkspace(primaryCommitted, sourceTool = "CONTINUITY")
                                                        continueInTool(next.target, doc.id)
                                                    }
                                                }
                                            },
                                            leadingIcon = { Icon(next.icon, null, Modifier.size(16.dp)) },
                                            label = { Text(next.title) }
                                        )
                                    }
                                }
                            }
                        }
                        if (primaryCommitted.extension.equals("pdf", true)) {
                            OutlinedButton(
                                onClick = { container.workspaceRepo.printPdfFile(context, primaryCommitted) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Outlined.Print, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Print PDF")
                            }
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// REAL FORMAT-SPECIFIC OUTPUT PREVIEW ADAPTERS
// =========================================================================

@Composable
private fun PdfOutputPreviewAdapter(
    outputPdf: File,
    originalPdf: File?,
    pageCount: Int,
    password: String
) {
    var pageIdx by remember(outputPdf.absolutePath) { mutableIntStateOf(0) }
    var compareOriginal by remember(outputPdf.absolutePath) { mutableStateOf(false) }
    val targetFile = if (compareOriginal && originalPdf != null && originalPdf.exists()) originalPdf else outputPdf
    var renderedBitmap by remember(targetFile.absolutePath, pageIdx) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(targetFile.absolutePath, pageIdx, password) {
        renderedBitmap = PdfValidationAndIo.renderPageBitmap(
            file = targetFile,
            pageIndex = pageIdx.coerceAtLeast(0),
            targetWidthPx = 920,
            password = if (compareOriginal) "" else password
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (originalPdf != null && originalPdf.exists()) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !compareOriginal,
                    onClick = { compareOriginal = false },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text("Generated Output") }
                SegmentedButton(
                    selected = compareOriginal,
                    onClick = { compareOriginal = true },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text("Original Input") }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = renderedBitmap
            if (bmp != null && !bmp.isRecycled) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Rendered PDF output page ${pageIdx + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(6.dp)
                )
            } else {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
            }
        }

        if (pageCount > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { if (pageIdx > 0) pageIdx-- }, enabled = pageIdx > 0) {
                    Icon(Icons.Outlined.NavigateBefore, "Previous page")
                }
                Text("Page ${pageIdx + 1} of $pageCount", style = MonoLabelStyle)
                IconButton(onClick = { if (pageIdx < pageCount - 1) pageIdx++ }, enabled = pageIdx < pageCount - 1) {
                    Icon(Icons.Outlined.NavigateNext, "Next page")
                }
            }
        }
    }
}

@Composable
private fun ImageOutputPreviewAdapter(
    outputImage: File,
    originalImage: File?
) {
    var outBmp by remember(outputImage.absolutePath) { mutableStateOf<Bitmap?>(null) }
    var origBmp by remember(originalImage?.absolutePath) { mutableStateOf<Bitmap?>(null) }
    var splitPosition by remember(outputImage.absolutePath) { mutableFloatStateOf(0.5f) }
    var showSplitCompare by remember(outputImage.absolutePath) { mutableStateOf(originalImage != null) }

    LaunchedEffect(outputImage.absolutePath, originalImage?.absolutePath) {
        withContext(Dispatchers.IO) {
            val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
            outBmp = BitmapFactory.decodeFile(outputImage.absolutePath, opts)
            origBmp = originalImage?.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath, opts) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (origBmp != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (showSplitCompare) "Before / After Split Comparison" else "Generated Output Image",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilterChip(
                    selected = showSplitCompare,
                    onClick = { showSplitCompare = !showSplitCompare },
                    label = { Text("Compare Split") }
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .clip(RoundedCornerShape(10.dp))
                .clipToBounds()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            // Subtle checkerboard background to verify PNG transparency accurately
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cell = 14.dp.toPx()
                val cols = (size.width / cell).toInt() + 1
                val rows = (size.height / cell).toInt() + 1
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        drawRect(
                            color = if ((r + c) % 2 == 0) Color(0xFFE5E7EB) else Color(0xFFF9FAFB),
                            topLeft = Offset(c * cell, r * cell),
                            size = Size(cell, cell)
                        )
                    }
                }
            }

            val after = outBmp
            val before = origBmp
            if (after != null && !after.isRecycled) {
                if (showSplitCompare && before != null && !before.isRecycled) {
                    Image(
                        bitmap = after.asImageBitmap(),
                        contentDescription = "After processing image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val splitX = size.width * splitPosition
                        drawLine(
                            color = Color.White,
                            start = Offset(splitX, 0f),
                            end = Offset(splitX, size.height),
                            strokeWidth = 4f
                        )
                    }
                    // Left clipped Original overlay
                    Box(modifier = Modifier.fillMaxSize()) {
                        val frac = splitPosition.coerceIn(0.05f, 0.95f)
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(frac)
                                .clipToBounds()
                        ) {
                            Image(
                                bitmap = before.asImageBitmap(),
                                contentDescription = "Original before image",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                } else {
                    Image(
                        bitmap = after.asImageBitmap(),
                        contentDescription = "Generated output image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
            }
        }

        if (showSplitCompare && origBmp != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Before", style = MonoLabelStyle)
                Slider(
                    value = splitPosition,
                    onValueChange = { splitPosition = it },
                    valueRange = 0.05f..0.95f,
                    modifier = Modifier.weight(1f)
                )
                Text("After", style = MonoLabelStyle)
            }
        }
    }
}

@Composable
private fun VideoOutputPreviewAdapter(videoFile: File) {
    var videoViewRef by remember { mutableStateOf<VideoView?>(null) }
    var isPlaying by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        setVideoPath(videoFile.absolutePath)
                        setOnPreparedListener { mp ->
                            mp.isLooping = true
                            seekTo(1)
                        }
                        videoViewRef = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = {
                val vv = videoViewRef ?: return@FilledTonalButton
                if (vv.isPlaying) {
                    vv.pause()
                    isPlaying = false
                } else {
                    vv.start()
                    isPlaying = true
                }
            }) {
                Icon(if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isPlaying) "Pause Output" else "Play Output")
            }
            OutlinedButton(onClick = {
                videoViewRef?.seekTo(0)
            }) {
                Icon(Icons.Outlined.Replay, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Restart")
            }
        }
    }
}

@Composable
private fun AudioOutputPreviewAdapter(
    audioFile: File,
    container: AppContainer
) {
    var peaks by remember(audioFile.absolutePath) { mutableStateOf<List<Float>>(emptyList()) }
    var isPlaying by remember(audioFile.absolutePath) { mutableStateOf(false) }
    var positionMs by remember(audioFile.absolutePath) { mutableLongStateOf(0L) }
    var durationMs by remember(audioFile.absolutePath) { mutableLongStateOf(1L) }
    var player by remember(audioFile.absolutePath) { mutableStateOf<MediaPlayer?>(null) }

    LaunchedEffect(audioFile.absolutePath) {
        peaks = container.audioEngine.extractWaveformPeaks(audioFile, 64).getOrDefault(List(48) { 0.25f })
        val rep = container.audioEngine.inspectAudio(audioFile).getOrNull()
        if (rep != null && rep.durationMs > 0L) durationMs = rep.durationMs
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            val mp = player
            if (mp != null && runCatching { mp.isPlaying }.getOrDefault(false)) {
                positionMs = mp.currentPosition.toLong()
            } else {
                isPlaying = false
            }
            delay(100)
        }
    }

    DisposableEffect(audioFile.absolutePath) {
        onDispose {
            runCatching { player?.stop(); player?.release() }
            player = null
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.outline

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val progressRatio = (positionMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 8.dp, vertical = 10.dp)
        ) {
            val bars = if (peaks.isEmpty()) List(48) { 0.2f } else peaks
            val step = size.width / bars.size.coerceAtLeast(1)
            val barW = (step * 0.6f).coerceAtLeast(2f)
            bars.forEachIndexed { idx, amp ->
                val frac = idx.toFloat() / bars.size.coerceAtLeast(1)
                val barH = (amp.coerceIn(0.08f, 1f) * size.height)
                drawRect(
                    color = if (frac <= progressRatio) primary else muted.copy(alpha = 0.55f),
                    topLeft = Offset(idx * step, (size.height - barH) / 2f),
                    size = Size(barW, barH)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(onClick = {
                if (isPlaying) {
                    runCatching { player?.pause() }
                    isPlaying = false
                } else {
                    val mp = player ?: MediaPlayer().apply {
                        setDataSource(audioFile.absolutePath)
                        prepare()
                        setOnCompletionListener { isPlaying = false; positionMs = 0L }
                    }.also { player = it }
                    durationMs = mp.duration.toLong().coerceAtLeast(1L)
                    mp.start()
                    isPlaying = true
                }
            }) {
                Icon(if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isPlaying) "Pause Audio" else "Play Output")
            }
            Text(
                "${positionMs / 1000}s / ${durationMs / 1000}s",
                style = MonoLabelStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DocumentOutputPreviewAdapter(docFile: File) {
    var previewText by remember(docFile.absolutePath) { mutableStateOf("Loading preview…") }

    LaunchedEffect(docFile.absolutePath) {
        previewText = withContext(Dispatchers.IO) {
            runCatching {
                if (docFile.extension.equals("docx", ignoreCase = true)) {
                    extractDocxTextPreview(docFile)
                } else {
                    docFile.readText().take(4000)
                }
            }.getOrElse { "Unable to render preview: ${it.message}" }
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 120.dp, max = 260.dp)
    ) {
        Text(
            text = previewText.ifBlank { "(Empty text output)" },
            style = MonoBodyStyle,
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(12.dp)
        )
    }
}

private fun extractDocxTextPreview(docxFile: File): String {
    ZipInputStream(FileInputStream(docxFile)).use { zis ->
        var e = zis.nextEntry
        while (e != null) {
            if (e.name == "word/document.xml") {
                val xml = zis.bufferedReader().readText()
                return xml
                    .replace("</w:p>", "\n")
                    .replace(Regex("<[^>]+>"), "")
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&quot;", "\"")
                    .replace("&apos;", "'")
                    .trim()
                    .take(4000)
            }
            zis.closeEntry()
            e = zis.nextEntry
        }
    }
    return "DOCX package verified (no readable text nodes found)."
}

@Composable
private fun ArchiveOutputPreviewAdapter(
    zipFile: File,
    container: AppContainer
) {
    var report by remember(zipFile.absolutePath) { mutableStateOf<ZipInspectionReport?>(null) }

    LaunchedEffect(zipFile.absolutePath) {
        report = container.fileUtilsEngine.inspectZipArchive(zipFile).getOrNull()
    }

    val rep = report
    if (rep == null) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "${rep.entries.size} entries · ${PdfValidationAndIo.formatBytes(rep.totalUncompressedBytes)} extracted size",
                style = MonoLabelStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            rep.entries.take(12).forEach { entry ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        entry.name,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        PdfValidationAndIo.formatBytes(entry.uncompressedBytes),
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (rep.entries.size > 12) {
                Text(
                    "+ ${rep.entries.size - 12} more entries…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ReportOutputPreviewAdapter(summary: String, lines: List<String>) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(summary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            lines.take(16).forEach { line ->
                Text("• $line", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun RichDocumentOutputPreviewAdapter(
    docFile: File,
    container: AppContainer
) {
    var pages by remember(docFile.absolutePath) { mutableStateOf<List<Bitmap>>(emptyList()) }
    var pageIdx by remember(docFile.absolutePath) { mutableIntStateOf(0) }
    var docMeta by remember(docFile.absolutePath) { mutableStateOf<String?>(null) }
    var errorMsg by remember(docFile.absolutePath) { mutableStateOf<String?>(null) }
    var isLoading by remember(docFile.absolutePath) { mutableStateOf(true) }

    LaunchedEffect(docFile.absolutePath) {
        isLoading = true
        errorMsg = null
        val loaded = container.richDocEngine.loadDocument(docFile)
        loaded.onSuccess { model ->
            docMeta = "${model.wordCount()} words · ${model.blocks.size} block(s)"
            val rendered = container.richDocEngine.renderDocumentPages(model, targetWidthPx = 860, maxPages = 10)
            pages = rendered
            pageIdx = 0
            if (rendered.isEmpty()) {
                errorMsg = "Document loaded, but no visual pages could be rendered."
            }
        }.onFailure { err ->
            errorMsg = "Visual document rendering unavailable: ${err.message ?: "unsupported layout"}"
        }
        isLoading = false
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        docMeta?.let {
            Text("Rendered Paginated Document · $it", style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            when {
                isLoading -> CircularProgressIndicator(modifier = Modifier.size(28.dp))
                errorMsg != null -> Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(errorMsg ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                pages.isNotEmpty() -> {
                    val bmp = pages[pageIdx.coerceIn(0, pages.lastIndex)]
                    if (!bmp.isRecycled) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Rendered document page ${pageIdx + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(6.dp)
                        )
                    }
                }
            }
        }
        if (pages.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { if (pageIdx > 0) pageIdx-- }, enabled = pageIdx > 0) {
                    Icon(Icons.Outlined.NavigateBefore, "Previous document page")
                }
                Text("Page ${pageIdx + 1} of ${pages.size}", style = MonoLabelStyle)
                IconButton(onClick = { if (pageIdx < pages.lastIndex) pageIdx++ }, enabled = pageIdx < pages.lastIndex) {
                    Icon(Icons.Outlined.NavigateNext, "Next document page")
                }
            }
        }
    }
}

@Composable
private fun SpreadsheetOutputPreviewAdapter(
    sheetFile: File,
    container: AppContainer
) {
    var workbook by remember(sheetFile.absolutePath) { mutableStateOf<SpreadsheetWorkbook?>(null) }
    var activeSheetIdx by remember(sheetFile.absolutePath) { mutableIntStateOf(0) }
    var errorMsg by remember(sheetFile.absolutePath) { mutableStateOf<String?>(null) }
    var isLoading by remember(sheetFile.absolutePath) { mutableStateOf(true) }

    LaunchedEffect(sheetFile.absolutePath) {
        isLoading = true
        errorMsg = null
        container.spreadsheetEngine.loadWorkbook(sheetFile)
            .onSuccess { wb ->
                workbook = SpreadsheetFormulaEngine.recalculateWorkbook(wb)
                activeSheetIdx = 0
            }
            .onFailure { err ->
                errorMsg = "Spreadsheet preview unavailable: ${err.message ?: "unrecognized format"}"
            }
        isLoading = false
    }

    when {
        isLoading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        errorMsg != null -> Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(errorMsg ?: "", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
        }
        workbook != null -> {
            val wb = workbook!!
            val sheet = wb.sheets.getOrElse(activeSheetIdx.coerceIn(0, wb.sheets.lastIndex)) { wb.activeSheet }
            val (usedRows, usedCols) = sheet.usedBounds()
            val previewRows = usedRows.coerceIn(1, 18)
            val previewCols = usedCols.coerceIn(1, 10)

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (wb.sheets.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(wb.sheets.indices.toList()) { idx ->
                            FilterChip(
                                selected = activeSheetIdx == idx,
                                onClick = { activeSheetIdx = idx },
                                label = { Text(wb.sheets[idx].name) }
                            )
                        }
                    }
                }
                Text(
                    "Sheet \"${sheet.name}\" · $usedRows row(s) × $usedCols col(s) (evaluated)",
                    style = MonoLabelStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 280.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                        .horizontalScroll(rememberScrollState())
                        .verticalScroll(rememberScrollState())
                ) {
                    Column {
                        // Header row with column letters
                        Row(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                            Box(
                                modifier = Modifier
                                    .width(36.dp)
                                    .height(28.dp)
                                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                                contentAlignment = Alignment.Center
                            ) { Text("#", style = MonoLabelStyle) }
                            for (c in 0 until previewCols) {
                                Box(
                                    modifier = Modifier
                                        .width(96.dp)
                                        .height(28.dp)
                                        .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(SpreadsheetWorkbook.columnIndexToName(c), style = MonoLabelStyle, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        for (r in 0 until previewRows) {
                            Row(
                                modifier = Modifier.background(
                                    if (r == 0) MaterialTheme.colorScheme.surfaceContainerLow
                                    else MaterialTheme.colorScheme.surface
                                )
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(36.dp)
                                        .height(28.dp)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                                    contentAlignment = Alignment.Center
                                ) { Text("${r + 1}", style = MonoLabelStyle) }
                                for (c in 0 until previewCols) {
                                    val cell = sheet.cellAt(r, c)
                                    Box(
                                        modifier = Modifier
                                            .width(96.dp)
                                            .height(28.dp)
                                            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                            .padding(horizontal = 6.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        Text(
                                            text = cell.displayText,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = if (cell.style.bold || r == 0) FontWeight.SemiBold else FontWeight.Normal,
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
        }
    }
}

@Composable
private fun PresentationOutputPreviewAdapter(
    deckFile: File,
    container: AppContainer
) {
    var deck by remember(deckFile.absolutePath) { mutableStateOf<PresentationDeck?>(null) }
    var slideIdx by remember(deckFile.absolutePath) { mutableIntStateOf(0) }
    var slideBitmap by remember(deckFile.absolutePath, slideIdx) { mutableStateOf<Bitmap?>(null) }
    var errorMsg by remember(deckFile.absolutePath) { mutableStateOf<String?>(null) }
    var isLoading by remember(deckFile.absolutePath) { mutableStateOf(true) }

    LaunchedEffect(deckFile.absolutePath) {
        isLoading = true
        errorMsg = null
        container.presentationEngine.loadPresentation(deckFile)
            .onSuccess { loaded ->
                deck = loaded
                slideIdx = 0
            }
            .onFailure { err ->
                errorMsg = "Slide deck preview unavailable: ${err.message ?: "invalid PPTX"}"
            }
        isLoading = false
    }

    LaunchedEffect(deck, slideIdx) {
        val d = deck ?: return@LaunchedEffect
        val slide = d.slides.getOrNull(slideIdx.coerceIn(0, d.slides.lastIndex)) ?: return@LaunchedEffect
        slideBitmap = withContext(Dispatchers.IO) {
            container.presentationEngine.renderSlideBitmap(slide, d.aspectRatio, widthPx = 960)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val d = deck
        if (d != null) {
            Text(
                "${d.slides.size} slide(s) · ${d.aspectRatio.label}",
                style = MonoLabelStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            when {
                isLoading -> CircularProgressIndicator(modifier = Modifier.size(28.dp))
                errorMsg != null -> Text(errorMsg ?: "", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                slideBitmap != null && !slideBitmap!!.isRecycled -> Image(
                    bitmap = slideBitmap!!.asImageBitmap(),
                    contentDescription = "Rendered slide ${slideIdx + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(6.dp)
                )
                else -> CircularProgressIndicator(modifier = Modifier.size(24.dp))
            }
        }
        if (d != null && d.slides.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { if (slideIdx > 0) slideIdx-- }, enabled = slideIdx > 0) {
                    Icon(Icons.Outlined.NavigateBefore, "Previous slide")
                }
                Text("Slide ${slideIdx + 1} of ${d.slides.size}", style = MonoLabelStyle)
                IconButton(onClick = { if (slideIdx < d.slides.lastIndex) slideIdx++ }, enabled = slideIdx < d.slides.lastIndex) {
                    Icon(Icons.Outlined.NavigateNext, "Next slide")
                }
            }
        }
        val notes = d?.slides?.getOrNull(slideIdx)?.speakerNotes?.trim().orEmpty()
        if (notes.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Speaker notes: $notes",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
    }
}

@Composable
private fun UnsupportedOutputPreviewAdapter(
    file: File,
    formatLabel: String,
    fidelityNote: String?
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Outlined.VisibilityOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
            Text("No Visual Preview Available ($formatLabel)", style = MaterialTheme.typography.titleSmall)
            Text(
                fidelityNote ?: "Forge Studio does not have a native visual renderer for \"${file.name}\". Inspect validation checks below before deciding whether to save.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
