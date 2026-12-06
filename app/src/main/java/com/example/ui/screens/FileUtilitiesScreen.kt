package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.AppContainer
import com.example.data.local.DuplicateFileGroup
import com.example.data.local.StorageUsageInfo
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.OutputDestinationKind
import com.example.domain.model.StagedOutputResult
import com.example.domain.model.StudioMediaCategory
import com.example.engine.FileChecksumReport
import com.example.engine.PdfValidationAndIo
import com.example.engine.ZipInspectionReport
import com.example.ui.components.*
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.MonoLabelStyle
import kotlinx.coroutines.launch
import java.io.File

private enum class FileUtilTab(val id: String, val label: String) {
    ZIP("ZIP", "ZIP Create & Extract"),
    CHECKSUM("CHECKSUM", "SHA-256 & MD5"),
    STORAGE("STORAGE", "Duplicates & Storage")
}

@Composable
fun FileUtilitiesScreen(
    initialMode: String,
    initialDocId: Long,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val semantic = LocalStudioSemanticColors.current

    var activeTab by remember(initialMode) {
        mutableStateOf(FileUtilTab.entries.firstOrNull { it.id.equals(initialMode, true) } ?: FileUtilTab.ZIP)
    }

    var selectedDoc by remember(initialDocId, workspaceDocs) {
        mutableStateOf(if (initialDocId > 0L) workspaceDocs.firstOrNull { it.id == initialDocId } else null)
    }
    LaunchedEffect(initialDocId) {
        if (initialDocId > 0L && selectedDoc == null) {
            selectedDoc = container.workspaceRepo.getDocumentById(initialDocId)
        } else if (initialDocId <= 0L && selectedDoc == null) {
            container.sessionManager.state.value.activeDocument
                ?.takeIf { File(it.filePath).exists() }
                ?.let { selectedDoc = it }
        }
    }

    var zipSelectionIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var zipArchiveName by remember { mutableStateOf("ForgeBundle") }
    var zipReport by remember(selectedDoc?.id) { mutableStateOf<ZipInspectionReport?>(null) }

    var checksumReport by remember(selectedDoc?.id) { mutableStateOf<FileChecksumReport?>(null) }
    var expectedHashInput by remember { mutableStateOf("") }

    var storageInfo by remember { mutableStateOf<StorageUsageInfo?>(null) }
    var duplicateGroups by remember { mutableStateOf<List<DuplicateFileGroup>>(emptyList()) }

    var busy by remember { mutableStateOf(false) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }
    var lastSavedFile by remember { mutableStateOf<File?>(null) }
    var lastSavedSummary by remember { mutableStateOf("") }

    LaunchedEffect(activeTab) {
        if (activeTab == FileUtilTab.STORAGE) {
            storageInfo = container.workspaceRepo.computeStorageUsage()
            duplicateGroups = container.workspaceRepo.findDuplicateFiles()
        }
    }

    LaunchedEffect(selectedDoc?.filePath, activeTab) {
        val doc = selectedDoc ?: return@LaunchedEffect
        val file = File(doc.filePath)
        if (activeTab == FileUtilTab.ZIP && file.extension.equals("zip", true)) {
            zipReport = container.fileUtilsEngine.inspectZipArchive(file).getOrNull()
        }
        if (activeTab == FileUtilTab.CHECKSUM) {
            checksumReport = container.fileUtilsEngine.computeChecksums(file).getOrNull()
        }
    }

    AdaptiveStudioWorkspace(
        title = "File Utilities",
        subtitle = "ZIP archives, SHA-256 verification, duplicates & cleanup",
        onBack = onBack
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 900.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(FileUtilTab.entries) { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        label = { Text(tab.label) },
                        modifier = Modifier.testTag("util_tab_${tab.id.lowercase()}")
                    )
                }
            }

            if (busy) StudioProcessingBanner("Running local file utility…")

            when (activeTab) {
                FileUtilTab.ZIP -> {
                    // Part A: Create ZIP Archive
                    StudioTonalPanel {
                        Text("Create ZIP Archive", style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(
                            value = zipArchiveName,
                            onValueChange = { zipArchiveName = it },
                            label = { Text("Archive Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (workspaceDocs.isEmpty()) {
                            Text("Import files into your library first, then select them here to bundle into a ZIP.", style = MaterialTheme.typography.bodySmall)
                        } else {
                            workspaceDocs.take(14).forEach { doc ->
                                val checked = doc.id in zipSelectionIds
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        zipSelectionIds = if (checked) zipSelectionIds - doc.id else zipSelectionIds + doc.id
                                    },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(checked = checked, onCheckedChange = {
                                        zipSelectionIds = if (it) zipSelectionIds + doc.id else zipSelectionIds - doc.id
                                    })
                                    Text(doc.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text(PdfValidationAndIo.formatBytes(doc.sizeBytes), style = MonoLabelStyle)
                                }
                            }
                            Button(
                                enabled = zipSelectionIds.isNotEmpty() && !busy,
                                modifier = Modifier.fillMaxWidth().testTag("create_zip_btn"),
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        runCatching {
                                            val files = workspaceDocs.filter { it.id in zipSelectionIds }.map { File(it.filePath) }
                                            val base = zipArchiveName.ifBlank { "ForgeBundle" }
                                            val staged = container.sessionManager.createStagedFile(base, "zip")
                                            container.fileUtilsEngine.createZipArchive(files, staged).getOrThrow()
                                            val validation = container.outputValidator.validateOutput(staged)
                                            StagedOutputResult(
                                                toolId = "ZIP_CREATE",
                                                toolTitle = "Create ZIP Archive",
                                                summary = "Packed ${files.size} file(s) into $base.zip (${PdfValidationAndIo.formatBytes(staged.length())})",
                                                stagedFiles = listOf(staged),
                                                primaryFile = staged,
                                                suggestedBaseName = base,
                                                extension = "zip",
                                                mimeType = "application/zip",
                                                destinationKind = OutputDestinationKind.ARCHIVES,
                                                validation = validation
                                            )
                                        }.onSuccess { staged ->
                                            pendingReview = staged
                                            zipSelectionIds = emptySet()
                                        }.onFailure { Toast.makeText(context, it.message ?: "ZIP creation failed", Toast.LENGTH_LONG).show() }
                                        busy = false
                                    }
                                }
                            ) {
                                Icon(Icons.Outlined.Preview, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Create & Review ZIP (${zipSelectionIds.size} selected)")
                            }
                        }
                    }

                    // Part B: Inspect & Safely Extract ZIP
                    CompactFileAttachmentBar(
                        label = "Inspect & Extract ZIP Archive",
                        selectedDoc = selectedDoc?.takeIf { it.filePath.endsWith(".zip", true) },
                        allowedCategories = setOf(StudioMediaCategory.ARCHIVE),
                        workspaceDocs = workspaceDocs,
                        workspaceRepo = container.workspaceRepo,
                        onSelected = { selectedDoc = it }
                    )

                    zipReport?.let { rep ->
                        StudioTonalPanel {
                            Text("${rep.archiveName} · ${rep.entries.size} entries", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Compressed ${PdfValidationAndIo.formatBytes(rep.archiveBytes)} → Uncompressed ${PdfValidationAndIo.formatBytes(rep.totalUncompressedBytes)}",
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (rep.unsafePathCount > 0) {
                                StudioErrorBanner("Blocked ${rep.unsafePathCount} unsafe path-traversal entry (Zip Slip protection).")
                            }
                            rep.entries.take(12).forEach { e ->
                                Text(
                                    "${if (e.isDirectory) "[DIR] " else ""}${e.name} (${PdfValidationAndIo.formatBytes(e.uncompressedBytes)})",
                                    style = MonoLabelStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                enabled = !busy && rep.unsafePathCount == 0,
                                modifier = Modifier.fillMaxWidth().testTag("extract_zip_btn"),
                                onClick = {
                                    val doc = selectedDoc ?: return@Button
                                    busy = true
                                    scope.launch {
                                        val dest = File(container.workspaceRepo.exportsDir, "Unzipped_${System.currentTimeMillis() % 100000}")
                                        container.fileUtilsEngine.extractZipArchiveSafely(File(doc.filePath), dest)
                                            .onSuccess { extracted ->
                                                extracted.forEach { container.workspaceRepo.registerFileInWorkspace(it, sourceTool = "ZIP_EXTRACT") }
                                                extracted.firstOrNull()?.let { lastSavedFile = it }
                                                lastSavedSummary = "Safely extracted & registered ${extracted.size} file(s) into your local library."
                                                Toast.makeText(context, "Extracted ${extracted.size} file(s).", Toast.LENGTH_SHORT).show()
                                            }
                                            .onFailure { Toast.makeText(context, it.message ?: "Extract failed", Toast.LENGTH_LONG).show() }
                                        busy = false
                                    }
                                }
                            ) { Text("Safely Extract All to Library") }
                        }
                    }
                }

                FileUtilTab.CHECKSUM -> {
                    CompactFileAttachmentBar(
                        label = "Select Any File to Hash & Verify",
                        selectedDoc = selectedDoc,
                        allowedCategories = StudioMediaCategory.entries.toSet(),
                        workspaceDocs = workspaceDocs,
                        workspaceRepo = container.workspaceRepo,
                        onSelected = { selectedDoc = it }
                    )

                    checksumReport?.let { rep ->
                        StudioTonalPanel {
                            Text("SHA-256 Digest", style = MaterialTheme.typography.labelLarge)
                            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
                                Text(rep.sha256, style = MonoLabelStyle, modifier = Modifier.padding(10.dp))
                            }
                            Text("MD5 Digest", style = MaterialTheme.typography.labelLarge)
                            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
                                Text(rep.md5, style = MonoLabelStyle, modifier = Modifier.padding(10.dp))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    clipboard.setText(AnnotatedString(rep.sha256))
                                    Toast.makeText(context, "SHA-256 copied to clipboard.", Toast.LENGTH_SHORT).show()
                                }) {
                                    Icon(Icons.Outlined.ContentCopy, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy SHA-256")
                                }
                                FilledTonalButton(onClick = {
                                    scope.launch {
                                        val base = "${selectedDoc?.name?.substringBeforeLast('.') ?: "file"}_checksums"
                                        val staged = container.sessionManager.createStagedFile(base, "txt")
                                        staged.writeText(
                                            "File: ${selectedDoc?.name}\nSize: ${rep.sizeBytes} bytes\nSHA-256: ${rep.sha256}\nMD5: ${rep.md5}\n",
                                            Charsets.UTF_8
                                        )
                                        val validation = container.outputValidator.validateOutput(staged)
                                        pendingReview = StagedOutputResult(
                                            toolId = "CHECKSUM_REPORT",
                                            toolTitle = "Checksum Verification Report",
                                            summary = "SHA-256 & MD5 integrity report for ${selectedDoc?.name}",
                                            stagedFiles = listOf(staged),
                                            primaryFile = staged,
                                            suggestedBaseName = base,
                                            extension = "txt",
                                            mimeType = "text/plain",
                                            destinationKind = OutputDestinationKind.EXPORTS,
                                            validation = validation
                                        )
                                    }
                                }) { Text("Export Report") }
                            }
                            HorizontalDivider()
                            OutlinedTextField(
                                value = expectedHashInput,
                                onValueChange = { expectedHashInput = it },
                                label = { Text("Paste expected SHA-256 or MD5 to verify") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (expectedHashInput.isNotBlank()) {
                                val matched = container.fileUtilsEngine.verifyExpectedChecksum(rep, expectedHashInput)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(
                                        if (matched) Icons.Outlined.Verified else Icons.Outlined.ErrorOutline,
                                        null,
                                        tint = if (matched) semantic.success else semantic.danger
                                    )
                                    Text(
                                        if (matched) "Integrity Verified — Hash matches exactly!" else "Mismatch — Hash does not match this file.",
                                        color = if (matched) semantic.success else semantic.danger,
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                }
                            }
                        }
                    }
                }

                FileUtilTab.STORAGE -> {
                    storageInfo?.let { info ->
                        StudioTonalPanel {
                            Text("Local Storage Breakdown", style = MaterialTheme.typography.titleSmall)
                            Text("Total Used: ${PdfValidationAndIo.formatBytes(info.totalBytes)}", style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                            Text("Documents & PDFs: ${PdfValidationAndIo.formatBytes(info.documentsBytes)}", style = MaterialTheme.typography.bodySmall)
                            Text("Images, Video & Audio: ${PdfValidationAndIo.formatBytes(info.mediaBytes)}", style = MaterialTheme.typography.bodySmall)
                            Text("ZIP Archives: ${PdfValidationAndIo.formatBytes(info.archivesBytes)}", style = MaterialTheme.typography.bodySmall)
                            Text("Batch Exports: ${PdfValidationAndIo.formatBytes(info.exportsBytes)}", style = MaterialTheme.typography.bodySmall)
                            Text("Temporary & Staged Cache: ${PdfValidationAndIo.formatBytes(info.tempCacheBytes)}", style = MaterialTheme.typography.bodySmall)
                            FilledTonalButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    scope.launch {
                                        val freed = container.workspaceRepo.clearTempCache()
                                        storageInfo = container.workspaceRepo.computeStorageUsage()
                                        Toast.makeText(context, "Freed ${PdfValidationAndIo.formatBytes(freed)} temp cache.", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) { Text("Clear Safe Temp Cache") }
                        }
                    }

                    StudioTonalPanel {
                        Text("Duplicate Files (SHA-256)", style = MaterialTheme.typography.titleSmall)
                        if (duplicateGroups.isEmpty()) {
                            Text("No duplicate files detected across your local library.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            duplicateGroups.forEach { grp ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("${grp.files.size} identical copies · ${PdfValidationAndIo.formatBytes(grp.sizeBytes)}", style = MaterialTheme.typography.labelLarge)
                                        grp.files.forEachIndexed { idx, f ->
                                            Text(if (idx == 0) "Original: ${f.name}" else "Copy: ${f.name}", style = MaterialTheme.typography.bodySmall)
                                        }
                                        TextButton(onClick = {
                                            scope.launch {
                                                grp.files.drop(1).forEach { container.workspaceRepo.moveDocumentToTrash(it) }
                                                duplicateGroups = container.workspaceRepo.findDuplicateFiles()
                                                storageInfo = container.workspaceRepo.computeStorageUsage()
                                                Toast.makeText(context, "Moved duplicate copies to Trash.", Toast.LENGTH_SHORT).show()
                                            }
                                        }) { Text("Move Copies to Trash") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            lastSavedFile?.let { file ->
                ToolResultActionCard(
                    title = "Utility Output Ready",
                    summary = lastSavedSummary,
                    outputFile = file,
                    workspaceRepo = container.workspaceRepo
                )
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    pendingReview?.let { staged ->
        UniversalOutputReviewDialog(
            staged = staged,
            container = container,
            onBackToEdit = {
                container.sessionManager.dismissReviewAndCleanup(staged)
                pendingReview = null
            },
            onOpenPdfReader = { file ->
                lastSavedFile = file
                lastSavedSummary = staged.summary
                pendingReview = null
            }
        )
    }
}
