package com.example.ui.screens.tools

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.*
import com.example.domain.model.*
import com.example.engine.PdfValidationAndIo
import com.example.ui.components.LocalToolWorkspaceHost
import com.example.ui.components.StudioProcessingBanner
import com.example.ui.components.StudioTonalPanel
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.WarningAmber
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.min

@Composable
fun SecureRedactionToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val host = LocalToolWorkspaceHost.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())
    val saved = profiles.pdfRedaction

    var currentPage by remember(selectedDoc?.id) { mutableIntStateOf(0) }
    var previewBitmap by remember(selectedDoc?.id, currentPage) { mutableStateOf<Bitmap?>(null) }
    var boxes by remember(selectedDoc?.id) { mutableStateOf<List<RedactionBox>>(emptyList()) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }
    var labelText by remember(saved.labelText) { mutableStateOf(saved.labelText) }
    var burnLabel by remember(saved.burnLabel) { mutableStateOf(saved.burnLabel) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(selectedDoc?.filePath, currentPage) {
        val doc = selectedDoc ?: return@LaunchedEffect
        previewBitmap = PdfValidationAndIo.renderPageBitmap(File(doc.filePath), currentPage, targetWidthPx = 900)
    }

    if (selectedDoc == null) {
        Text("Attach a PDF above to draw permanent redaction boxes.", style = MaterialTheme.typography.bodyMedium)
        return
    }

    StudioTonalPanel {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = WarningAmber.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.4f))
        ) {
            Text(
                text = "True Secure Redaction: Drag across any sensitive region below. Redacted pages are rasterized at 200 DPI and verified for 0 remaining text characters in Output Review before final approval.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(10.dp)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(enabled = currentPage > 0, onClick = { currentPage-- }) { Text("Prev Page") }
            Text("Page ${currentPage + 1} / ${selectedDoc.pageCount.coerceAtLeast(1)}", style = MaterialTheme.typography.titleSmall)
            OutlinedButton(enabled = currentPage + 1 < selectedDoc.pageCount, onClick = { currentPage++ }) { Text("Next Page") }
        }

        val bmp = previewBitmap
        if (bmp != null && !bmp.isRecycled) {
            val aspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect.coerceIn(0.55f, 1.8f))
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                    .pointerInput(currentPage, labelText) {
                        detectDragGestures(
                            onDragStart = { pos -> dragStart = pos; dragEnd = pos },
                            onDrag = { change, _ -> change.consume(); dragEnd = change.position },
                            onDragEnd = {
                                val s = dragStart
                                val e = dragEnd
                                if (s != null && e != null && size.width > 0 && size.height > 0) {
                                    val x = (min(s.x, e.x) / size.width).coerceIn(0f, 1f)
                                    val y = (min(s.y, e.y) / size.height).coerceIn(0f, 1f)
                                    val w = (abs(e.x - s.x) / size.width).coerceIn(0f, 1f - x)
                                    val h = (abs(e.y - s.y) / size.height).coerceIn(0f, 1f - y)
                                    if (w > 0.02f && h > 0.015f) {
                                        boxes = boxes + RedactionBox(currentPage, x, y, w, h, labelText)
                                    }
                                }
                                dragStart = null
                                dragEnd = null
                            }
                        )
                    }
            ) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Page ${currentPage + 1} redaction canvas",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )
                Canvas(modifier = Modifier.fillMaxSize()) {
                    boxes.filter { it.pageIndex == currentPage }.forEach { b ->
                        drawRect(
                            color = Color.Black.copy(alpha = 0.85f),
                            topLeft = Offset(b.xRatio * size.width, b.yRatio * size.height),
                            size = Size(b.widthRatio * size.width, b.heightRatio * size.height)
                        )
                    }
                    val s = dragStart
                    val e = dragEnd
                    if (s != null && e != null) {
                        drawRect(
                            color = Color.Red.copy(alpha = 0.35f),
                            topLeft = Offset(min(s.x, e.x), min(s.y, e.y)),
                            size = Size(abs(e.x - s.x), abs(e.y - s.y))
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = labelText,
                onValueChange = { labelText = it },
                label = { Text("Burned Label") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilterChip(selected = burnLabel, onClick = { burnLabel = !burnLabel }, label = { Text("Stamp Text") })
        }

        if (busy) StudioProcessingBanner("Rasterizing redacted pages & auditing text removal…")

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = boxes.isNotEmpty() && !busy,
                onClick = { boxes = boxes.dropLast(1) }
            ) { Text("Undo Box (${boxes.size})") }
            Button(
                enabled = boxes.isNotEmpty() && !busy,
                modifier = Modifier.weight(1f).height(48.dp).testTag("apply_secure_redaction_btn"),
                onClick = {
                    busy = true
                    scope.launch {
                        runCatching {
                            container.toolProfileStore.update(ToolProfileKeys.PDF_REDACTION) {
                                it.copy(pdfRedaction = PdfRedactionProfile(labelText = labelText, burnLabel = burnLabel))
                            }
                            val src = File(selectedDoc.filePath)
                            val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_redacted", "pdf")
                            val pagesRedacted = container.pdfAdvancedEngine.applySecureRedaction(
                                inputFile = src,
                                outputFile = staged,
                                redactions = boxes,
                                burnLabel = burnLabel
                            ).getOrThrow()
                            host?.stageAndPresent(
                                toolId = PdfToolId.SECURE_REDACT.name,
                                toolTitle = "Secure Redaction",
                                summary = "Permanently burned ${boxes.size} redaction box(es) across $pagesRedacted rasterized page(s).",
                                stagedFiles = listOf(staged),
                                originalFile = src,
                                sourceDocId = selectedDoc.id,
                                suggestedBaseName = "${src.nameWithoutExtension}_redacted",
                                extension = "pdf",
                                isDestructive = true,
                                verifyRedactionPages = boxes.map { it.pageIndex }.toSet()
                            )
                        }.onFailure { Toast.makeText(context, it.message ?: "Redaction failed", Toast.LENGTH_LONG).show() }
                        busy = false
                    }
                }
            ) { Text("Review & Apply Redaction") }
        }
    }
}

@Composable
fun NUpLayoutToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val host = LocalToolWorkspaceHost.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())
    val saved = profiles.pdfNUp

    var pagesPerSheet by remember(saved.pagesPerSheet) { mutableIntStateOf(saved.pagesPerSheet) }
    var drawBorders by remember(saved.drawBorders) { mutableStateOf(saved.drawBorders) }
    var busy by remember { mutableStateOf(false) }

    if (selectedDoc == null) {
        Text("Attach a PDF above to create 2-up or 4-up printable sheets.", style = MaterialTheme.typography.bodyMedium)
        return
    }

    StudioTonalPanel {
        Text("Pages Per Sheet", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(selected = pagesPerSheet == 2, onClick = { pagesPerSheet = 2 }, label = { Text("2-Up (Landscape)") })
            FilterChip(selected = pagesPerSheet == 4, onClick = { pagesPerSheet = 4 }, label = { Text("4-Up (2×2 Grid)") })
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checkbox(checked = drawBorders, onCheckedChange = { drawBorders = it })
            Text("Draw subtle page frame borders", style = MaterialTheme.typography.bodyMedium)
        }
        if (busy) StudioProcessingBanner("Composing ${pagesPerSheet}-up vector sheets…")
        Button(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("apply_nup_btn"),
            onClick = {
                busy = true
                scope.launch {
                    runCatching {
                        container.toolProfileStore.update(ToolProfileKeys.PDF_NUP) {
                            it.copy(pdfNUp = PdfNUpProfile(pagesPerSheet = pagesPerSheet, drawBorders = drawBorders))
                        }
                        val src = File(selectedDoc.filePath)
                        val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_${pagesPerSheet}up", "pdf")
                        val sheets = container.pdfAdvancedEngine.createNUpPdf(src, staged, pagesPerSheet, drawBorders).getOrThrow()
                        host?.stageAndPresent(
                            toolId = PdfToolId.N_UP_LAYOUT.name,
                            toolTitle = "N-Up & Booklet",
                            summary = "Vector-preserved ${pagesPerSheet}-up layout generated across $sheets printable sheet(s).",
                            stagedFiles = listOf(staged),
                            originalFile = src,
                            sourceDocId = selectedDoc.id,
                            suggestedBaseName = "${src.nameWithoutExtension}_${pagesPerSheet}up",
                            extension = "pdf"
                        )
                    }.onFailure { Toast.makeText(context, it.message ?: "N-Up failed", Toast.LENGTH_LONG).show() }
                    busy = false
                }
            }
        ) { Text("Review & Generate ${pagesPerSheet}-Up PDF") }
    }
}

@Composable
fun PdfCsvConvertToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer,
    onOpenReader: (File) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val host = LocalToolWorkspaceHost.current
    var mode by remember { mutableIntStateOf(0) } // 0 = PDF -> CSV, 1 = CSV -> PDF
    var busy by remember { mutableStateOf(false) }

    val pickCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                runCatching {
                    val tempCsv = container.workspaceRepo.copyUriToTemp(uri, "csv")
                    val name = container.workspaceRepo.resolveDisplayName(uri)?.substringBeforeLast('.') ?: "Table"
                    val stagedPdf = container.sessionManager.createStagedFile("${name}_table", "pdf")
                    val pages = container.pdfAdvancedEngine.csvToPdf(tempCsv, stagedPdf, title = name).getOrThrow()
                    tempCsv.delete()
                    host?.stageAndPresent(
                        toolId = PdfToolId.PDF_CSV_CONVERT.name,
                        toolTitle = "CSV to PDF",
                        summary = "Converted CSV spreadsheet into a formatted $pages-page PDF table.",
                        stagedFiles = listOf(stagedPdf),
                        suggestedBaseName = "${name}_table",
                        extension = "pdf"
                    )
                }.onFailure { Toast.makeText(context, it.message ?: "CSV to PDF failed", Toast.LENGTH_LONG).show() }
                busy = false
            }
        }
    }

    StudioTonalPanel {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = mode == 0, onClick = { mode = 0 }, label = { Text("PDF → CSV") })
            FilterChip(selected = mode == 1, onClick = { mode = 1 }, label = { Text("CSV → PDF") })
        }
        if (busy) StudioProcessingBanner("Converting structured table…")
        if (mode == 0) {
            Text(
                "Extracts structured lines and spaced columns from the attached PDF into a clean RFC-4180 CSV spreadsheet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                enabled = selectedDoc != null && !busy,
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("pdf_to_csv_btn"),
                onClick = {
                    val doc = selectedDoc ?: return@Button
                    busy = true
                    scope.launch {
                        runCatching {
                            val src = File(doc.filePath)
                            val stagedCsv = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_tables", "csv")
                            val rows = container.pdfAdvancedEngine.pdfToCsv(src, stagedCsv).getOrThrow()
                            host?.stageAndPresent(
                                toolId = PdfToolId.PDF_CSV_CONVERT.name,
                                toolTitle = "PDF to CSV",
                                summary = "Extracted $rows structured row(s) into RFC-4180 CSV.",
                                stagedFiles = listOf(stagedCsv),
                                originalFile = src,
                                sourceDocId = doc.id,
                                suggestedBaseName = "${src.nameWithoutExtension}_tables",
                                extension = "csv"
                            )
                        }.onFailure { Toast.makeText(context, it.message ?: "Extraction failed", Toast.LENGTH_LONG).show() }
                        busy = false
                    }
                }
            ) { Text("Review & Export PDF to CSV") }
        } else {
            Text(
                "Pick any .csv file from your device to render a paginated, header-styled PDF table offline.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("csv_to_pdf_btn"),
                onClick = { pickCsvLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*")) }
            ) { Text("Import CSV & Convert to PDF") }
        }
    }
}

@Composable
fun AccessibilityAuditToolView(
    selectedDoc: WorkspaceDocumentEntity?,
    container: AppContainer
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var report by remember(selectedDoc?.id) { mutableStateOf<AccessibilityAuditReport?>(null) }
    var busy by remember { mutableStateOf(false) }

    if (selectedDoc == null) {
        Text("Attach a PDF above to run a local Preflight & Accessibility check.", style = MaterialTheme.typography.bodyMedium)
        return
    }

    StudioTonalPanel {
        Text(
            "Audits title metadata, document language tag, tagged structure tree, selectable text layer per page, page geometry, and assistive permissions.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("run_accessibility_audit_btn"),
            onClick = {
                busy = true
                scope.launch {
                    container.pdfAdvancedEngine.auditPdfAccessibility(File(selectedDoc.filePath))
                        .onSuccess { report = it }
                        .onFailure { Toast.makeText(context, it.message ?: "Audit failed", Toast.LENGTH_LONG).show() }
                    busy = false
                }
            }
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Text("Run Local Preflight & Accessibility Audit")
        }
    }

    report?.let { rep ->
        StudioTonalPanel {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Readiness Score", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${rep.scorePercent}%",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (rep.scorePercent >= 80) VerifiedEmerald else WarningAmber
                )
            }
            HorizontalDivider()
            rep.checks.forEach { item ->
                val badgeColor = when (item.status) {
                    "PASS" -> VerifiedEmerald
                    "WARN" -> WarningAmber
                    else -> MaterialTheme.colorScheme.error
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Surface(shape = RoundedCornerShape(6.dp), color = badgeColor.copy(alpha = 0.14f)) {
                        Text(item.status, style = MonoLabelStyle, color = badgeColor, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall)
                        Text(item.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
