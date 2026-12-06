package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.AppContainer
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.ui.components.ToolResultActionCard
import com.example.ui.components.UniversalFileInputCard
import com.example.ui.components.UniversalOutputReviewDialog
import com.example.ui.theme.DangerCrimson
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.WarningAmber
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompareScreen(
    initialDocAId: Long,
    initialDocBId: Long = -1L,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var docA by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var docB by remember { mutableStateOf<WorkspaceDocumentEntity?>(null) }
    var isComparing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var report by remember { mutableStateOf<UniversalComparisonReport?>(null) }
    var filterScope by remember { mutableStateOf<DiffScopeCategory?>(null) }
    var activeDiffIndex by remember { mutableIntStateOf(0) }
    var exportedReportFile by remember { mutableStateOf<File?>(null) }
    var exportedReportMime by remember { mutableStateOf("text/plain") }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }

    LaunchedEffect(initialDocAId, initialDocBId) {
        docA = if (initialDocAId > 0) {
            container.workspaceRepo.getDocumentById(initialDocAId)
        } else {
            container.sessionManager.state.value.activeDocument
                ?.takeIf { File(it.filePath).exists() }
        }
        if (initialDocBId > 0) {
            docB = container.workspaceRepo.getDocumentById(initialDocBId)
        }
    }

    val filteredItems = remember(report, filterScope) {
        val base = report?.items.orEmpty().filter { it.kind != DiffKind.UNCHANGED }
        if (filterScope == null) base else base.filter { it.scopeCategory == filterScope }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text("Universal Compare")
                        Text(
                            "PDF · DOCX · XLSX/CSV · PPTX · Images · Text",
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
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
                    .widthIn(max = 940.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                UniversalFileInputCard(
                    title = "Original File (Version A)",
                    selectedDoc = docA,
                    workspaceDocs = workspaceDocs,
                    workspaceRepo = container.workspaceRepo,
                    acceptedCategory = null,
                    mimeTypes = arrayOf("*/*"),
                    onSelectFile = { docA = it }
                )

                UniversalFileInputCard(
                    title = "Revised File (Version B)",
                    selectedDoc = docB,
                    workspaceDocs = workspaceDocs,
                    workspaceRepo = container.workspaceRepo,
                    acceptedCategory = docA?.let { StudioMediaCategory.detect(it.name, it.mimeType) },
                    mimeTypes = arrayOf("*/*"),
                    onSelectFile = { docB = it }
                )

                Button(
                    onClick = {
                        val a = docA ?: return@Button
                        val b = docB ?: return@Button
                        scope.launch {
                            isComparing = true
                            progress = 0f
                            filterScope = null
                            activeDiffIndex = 0
                            container.comparisonEngine.compareFiles(File(a.filePath), File(b.filePath)) { p ->
                                progress = p
                            }.onSuccess { rep ->
                                report = rep
                                container.workspaceRepo.logProcessing(
                                    PdfToolId.COMPARE_SUMMARY.name,
                                    "Universal Compare (${rep.strategy.label})",
                                    "${a.name} vs ${b.name}",
                                    null,
                                    "COMPLETED",
                                    "${rep.totalDifferences} differences"
                                )
                            }.onFailure {
                                Toast.makeText(context, it.message ?: "Comparison failed", Toast.LENGTH_LONG).show()
                            }
                            isComparing = false
                        }
                    },
                    enabled = docA != null && docB != null && !isComparing,
                    modifier = Modifier.fillMaxWidth().testTag("compare_run_btn")
                ) {
                    Icon(Icons.Outlined.Compare, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (isComparing) "Comparing Locally…" else "Compare Both Files")
                }

                if (isComparing) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }

                report?.let { rep ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = WarningAmber.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(rep.strategy.label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            Text(rep.scopeDisclosure, style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatBadgeCard("+${rep.addedCount}", "Added", VerifiedEmerald, Modifier.weight(1f))
                        StatBadgeCard("-${rep.removedCount}", "Removed", DangerCrimson, Modifier.weight(1f))
                        StatBadgeCard("~${rep.modifiedCount}", "Modified", WarningAmber, Modifier.weight(1f))
                        StatBadgeCard("${rep.formattingChangeCount + rep.structuralChangeCount}", "Fmt/Struct", MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                    }

                    // Difference Scope Filter + Prev/Next Navigator
                    val presentScopes = remember(rep) {
                        rep.items.filter { it.kind != DiffKind.UNCHANGED }.map { it.scopeCategory }.distinct()
                    }
                    if (presentScopes.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                FilterChip(
                                    selected = filterScope == null,
                                    onClick = { filterScope = null; activeDiffIndex = 0 },
                                    label = { Text("All (${rep.totalDifferences})") }
                                )
                            }
                            items(presentScopes) { sc ->
                                val cnt = rep.items.count { it.kind != DiffKind.UNCHANGED && it.scopeCategory == sc }
                                FilterChip(
                                    selected = filterScope == sc,
                                    onClick = { filterScope = sc; activeDiffIndex = 0 },
                                    label = { Text("${sc.label} ($cnt)") }
                                )
                            }
                        }
                    }

                    if (filteredItems.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Difference ${activeDiffIndex.coerceIn(0, filteredItems.lastIndex) + 1} of ${filteredItems.size}",
                                    style = MonoLabelStyle
                                )
                                Row {
                                    IconButton(
                                        enabled = activeDiffIndex > 0,
                                        onClick = { activeDiffIndex = (activeDiffIndex - 1).coerceAtLeast(0) },
                                        modifier = Modifier.testTag("compare_prev_diff_btn")
                                    ) { Icon(Icons.Outlined.NavigateBefore, "Previous difference") }
                                    IconButton(
                                        enabled = activeDiffIndex < filteredItems.lastIndex,
                                        onClick = { activeDiffIndex = (activeDiffIndex + 1).coerceAtMost(filteredItems.lastIndex) },
                                        modifier = Modifier.testTag("compare_next_diff_btn")
                                    ) { Icon(Icons.Outlined.NavigateNext, "Next difference") }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                scope.launch {
                                    val staged = container.sessionManager.createStagedFile("Compare_Report", "pdf")
                                    container.comparisonEngine.exportReportToPdf(rep, staged)
                                        .onSuccess { pdfFile ->
                                            val validation = container.outputValidator.validateOutput(pdfFile)
                                            pendingReview = StagedOutputResult(
                                                toolId = PdfToolId.COMPARE_SUMMARY.name,
                                                toolTitle = "Universal Comparison Report (PDF)",
                                                summary = "${rep.strategy.label}: ${rep.totalDifferences} differences detected.",
                                                stagedFiles = listOf(pdfFile),
                                                primaryFile = pdfFile,
                                                suggestedBaseName = "Compare_Report",
                                                extension = "pdf",
                                                mimeType = "application/pdf",
                                                destinationKind = OutputDestinationKind.EXPORTS,
                                                validation = validation
                                            )
                                        }
                                        .onFailure {
                                            Toast.makeText(context, it.message ?: "PDF export failed", Toast.LENGTH_LONG).show()
                                        }
                                }
                            },
                            modifier = Modifier.weight(1f).testTag("compare_export_pdf_btn")
                        ) {
                            Icon(Icons.Outlined.PictureAsPdf, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export PDF")
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val staged = container.sessionManager.createStagedFile("Compare_Report", "txt")
                                    staged.writeText(rep.toPlainTextReport())
                                    val validation = container.outputValidator.validateOutput(staged)
                                    pendingReview = StagedOutputResult(
                                        toolId = PdfToolId.COMPARE_SUMMARY.name,
                                        toolTitle = "Universal Comparison Report (TXT)",
                                        summary = "${rep.strategy.label}: ${rep.totalDifferences} differences detected.",
                                        stagedFiles = listOf(staged),
                                        primaryFile = staged,
                                        suggestedBaseName = "Compare_Report",
                                        extension = "txt",
                                        mimeType = "text/plain",
                                        destinationKind = OutputDestinationKind.EXPORTS,
                                        validation = validation
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f).testTag("compare_export_txt_btn")
                        ) {
                            Icon(Icons.Outlined.SaveAlt, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export TXT")
                        }
                    }

                    exportedReportFile?.let { f ->
                        ToolResultActionCard(
                            title = "Comparison Report Saved",
                            summary = "Saved locally to your library.",
                            outputFile = f,
                            mimeType = exportedReportMime,
                            workspaceRepo = container.workspaceRepo
                        )
                    }

                    if (filteredItems.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = VerifiedEmerald.copy(alpha = 0.10f),
                            border = BorderStroke(1.dp, VerifiedEmerald.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "No differences detected within the selected scope (${rep.unchangedCount} unchanged item(s)).",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    } else {
                        filteredItems.take(80).forEachIndexed { idx, item ->
                            val isActive = idx == activeDiffIndex.coerceIn(0, filteredItems.lastIndex)
                            val accent = when (item.kind) {
                                DiffKind.ADDED -> VerifiedEmerald
                                DiffKind.REMOVED -> DangerCrimson
                                DiffKind.MODIFIED -> WarningAmber
                                DiffKind.FORMATTING_CHANGED -> MaterialTheme.colorScheme.primary
                                DiffKind.STRUCTURAL -> MaterialTheme.colorScheme.secondary
                                DiffKind.UNCHANGED -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isActive) accent.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(if (isActive) 1.5.dp else 1.dp, if (isActive) accent else MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(item.location, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                        Text("${item.kind.label} · ${item.scopeCategory.label}", style = MonoLabelStyle, color = accent)
                                    }
                                    Text(item.summary, style = MaterialTheme.typography.bodySmall)
                                    if (item.beforeDetail.isNotBlank()) {
                                        Text(
                                            "Before: ${item.beforeDetail}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = DangerCrimson,
                                            modifier = Modifier.fillMaxWidth().background(DangerCrimson.copy(alpha = 0.07f)).padding(6.dp)
                                        )
                                    }
                                    if (item.afterDetail.isNotBlank()) {
                                        Text(
                                            "After: ${item.afterDetail}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = VerifiedEmerald,
                                            modifier = Modifier.fillMaxWidth().background(VerifiedEmerald.copy(alpha = 0.07f)).padding(6.dp)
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

    pendingReview?.let { staged ->
        UniversalOutputReviewDialog(
            staged = staged,
            container = container,
            onBackToEdit = {
                container.sessionManager.dismissReviewAndCleanup(staged)
                pendingReview = null
            },
            onCommitted = { files, _ ->
                exportedReportFile = files.firstOrNull()
                exportedReportMime = staged.mimeType
                pendingReview = null
            }
        )
    }
}

@Composable
private fun StatBadgeCard(value: String, label: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = color.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.30f))
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(value, style = MaterialTheme.typography.titleMedium, color = color)
            Text(label, style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
