package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.AppContainer
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.SpreadsheetFormulaEngine
import com.example.ui.components.*
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.StudioWindowWidthClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Composable
fun SpreadsheetStudioScreen(
    initialDocId: Long,
    initialMode: String,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenReader: (File) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val semantic = LocalStudioSemanticColors.current
    val windowClass = LocalStudioWindowClass.current
    val sessionJson = remember { Json { ignoreUnknownKeys = true; encodeDefaults = true } }

    var selectedDoc by remember(initialDocId, workspaceDocs) {
        mutableStateOf(if (initialDocId > 0L) workspaceDocs.firstOrNull { it.id == initialDocId } else null)
    }
    LaunchedEffect(initialDocId) {
        if (initialDocId > 0L && selectedDoc == null) {
            selectedDoc = container.workspaceRepo.getDocumentById(initialDocId)
        } else if (initialDocId <= 0L && selectedDoc == null) {
            container.sessionManager.state.value.activeDocument
                ?.takeIf { StudioMediaCategory.fromId(it.mediaCategory) == StudioMediaCategory.SPREADSHEET && File(it.filePath).exists() }
                ?.let { selectedDoc = it }
        }
    }

    var workbook by remember { mutableStateOf(SpreadsheetFormulaEngine.recalculateWorkbook(SpreadsheetWorkbook())) }
    val history = remember { UndoRedoHistory(workbook) }
    var undoDepth by remember { mutableIntStateOf(0) }
    var redoDepth by remember { mutableIntStateOf(0) }
    var sessionId by remember { mutableStateOf<String?>(null) }
    var hasUnsavedChanges by remember { mutableStateOf(false) }
    var snapshots by remember { mutableStateOf<List<EditingVersionSnapshot>>(emptyList()) }
    var recoverySession by remember { mutableStateOf<EditingSessionRecord?>(null) }
    var recoveryCandidates by remember { mutableStateOf<List<com.example.engine.RecoverableSessionCandidate>>(emptyList()) }
    var showRecoveryChooserDialog by remember { mutableStateOf(false) }

    var selectedRow by remember { mutableIntStateOf(0) }
    var selectedCol by remember { mutableIntStateOf(0) }
    var selectionEndRow by remember { mutableIntStateOf(0) }
    var selectionEndCol by remember { mutableIntStateOf(0) }
    var rangeSelectMode by remember { mutableStateOf(false) }
    var clipboardCell by remember { mutableStateOf<CellData?>(null) }
    var zoomScale by remember { mutableFloatStateOf(1.0f) }
    var inspectorOpen by remember(windowClass) { mutableStateOf(windowClass != StudioWindowWidthClass.COMPACT) }

    var showFindReplace by remember { mutableStateOf(false) }
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var filterQuery by remember { mutableStateOf("") }
    var showChartPanel by remember { mutableStateOf(false) }
    var showRenameSheetDialog by remember { mutableStateOf(false) }
    var renameSheetInput by remember { mutableStateOf("") }
    var showTemplatesDialog by remember { mutableStateOf(false) }
    var showVersionHistoryDialog by remember { mutableStateOf(false) }
    var snapshotCompareReport by remember { mutableStateOf<UniversalComparisonReport?>(null) }

    var busy by remember { mutableStateOf(false) }
    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }
    var lastSavedFile by remember { mutableStateOf<File?>(null) }
    var lastSavedSummary by remember { mutableStateOf("") }

    val activeSheet = workbook.activeSheet
    val activeCell = activeSheet.cellAt(selectedRow, selectedCol)
    var formulaBarInput by remember(workbook.activeSheetIndex, selectedRow, selectedCol, activeCell.rawInput) {
        mutableStateOf(activeCell.rawInput)
    }

    val minSelRow = minOf(selectedRow, selectionEndRow)
    val maxSelRow = maxOf(selectedRow, selectionEndRow)
    val minSelCol = minOf(selectedCol, selectionEndCol)
    val maxSelCol = maxOf(selectedCol, selectionEndCol)
    val selectionRefLabel = if (minSelRow == maxSelRow && minSelCol == maxSelCol) {
        SpreadsheetWorkbook.cellRef(selectedRow, selectedCol)
    } else {
        "${SpreadsheetWorkbook.cellRef(minSelRow, minSelCol)}:${SpreadsheetWorkbook.cellRef(maxSelRow, maxSelCol)}"
    }

    val activeColValidation = remember(activeSheet.validationRules, selectedCol) {
        activeSheet.validationRules.firstOrNull { it.columnIndex == selectedCol }
    }

    fun commitWorkbook(nextRaw: SpreadsheetWorkbook) {
        val evaluated = SpreadsheetFormulaEngine.recalculateWorkbook(nextRaw)
        history.commit(evaluated)
        workbook = evaluated
        undoDepth = history.undoDepth
        redoDepth = history.redoDepth
        hasUnsavedChanges = true
        scope.launch {
            val payload = sessionJson.encodeToString(evaluated)
            val saved = container.editingSessionStore.saveWorkingDraft(
                sessionId = sessionId,
                studioKind = EditingStudioKind.SPREADSHEET,
                fileCategory = ExpandedFileCategory.SPREADSHEET,
                title = evaluated.title,
                formatExtension = evaluated.formatExtension,
                sourceDocumentId = selectedDoc?.id,
                sourceFilePath = selectedDoc?.filePath,
                workingPayloadJson = payload,
                hasUnsavedChanges = true
            )
            sessionId = saved.sessionId
            snapshots = container.editingSessionStore.maybeAddAutoCheckpoint(
                sessionId = saved.sessionId,
                summary = "Auto · ${evaluated.activeSheet.name}",
                payloadJson = payload
            )?.versionSnapshots ?: saved.versionSnapshots
        }
    }

    fun updateActiveSheet(transform: (WorksheetModel) -> WorksheetModel) {
        val idx = workbook.activeSheetIndex.coerceIn(0, workbook.sheets.lastIndex)
        val nextSheets = workbook.sheets.toMutableList()
        nextSheets[idx] = transform(nextSheets[idx])
        commitWorkbook(workbook.copy(sheets = nextSheets))
    }

    fun guardProtected(): Boolean {
        if (activeSheet.isProtected) {
            Toast.makeText(context, "Sheet is protected — unlock in Inspector to edit.", Toast.LENGTH_SHORT).show()
            return true
        }
        return false
    }

    fun applyStyleToSelection(styleTransform: (CellStyle) -> CellStyle) {
        if (guardProtected()) return
        updateActiveSheet { s ->
            var next = s
            for (r in minSelRow..maxSelRow) {
                for (c in minSelCol..maxSelCol) {
                    val cur = next.cellAt(r, c)
                    next = next.withCell(r, c, cur.copy(style = styleTransform(cur.style)))
                }
            }
            next
        }
    }

    fun applyCellInput(row: Int, col: Int, rawInput: String) {
        if (guardProtected()) return
        val rule = activeSheet.validationRules.firstOrNull { it.columnIndex == col }
        if (rule != null && rawInput.isNotBlank() && !rawInput.trimStart().startsWith("=")) {
            val err = rule.validate(rawInput)
            if (err != null) {
                Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                return
            }
        }
        updateActiveSheet { s ->
            s.withCell(row, col, s.cellAt(row, col).copy(rawInput = rawInput))
        }
    }

    LaunchedEffect(Unit) {
        if (initialDocId <= 0L) {
            val candidates = container.editingSessionStore.listRecoverableCandidates(EditingStudioKind.SPREADSHEET)
            recoveryCandidates = candidates
            val rec = container.editingSessionStore.findRecoverableSession(EditingStudioKind.SPREADSHEET)
            if (rec != null && rec.hasUnsavedChanges) recoverySession = rec
            if (candidates.size > 1 && candidates.any { it.hasUnsavedChanges }) {
                showRecoveryChooserDialog = true
            }
        }
    }

    LaunchedEffect(selectedDoc?.filePath) {
        val doc = selectedDoc ?: return@LaunchedEffect
        container.sessionManager.setActiveDocument(doc)
        val f = File(doc.filePath)
        if (!f.exists()) return@LaunchedEffect
        busy = true
        container.spreadsheetEngine.loadWorkbook(f)
            .onSuccess { loaded ->
                workbook = loaded
                history.reset(loaded)
                undoDepth = 0
                redoDepth = 0
                selectedRow = 0
                selectedCol = 0
                selectionEndRow = 0
                selectionEndCol = 0
                hasUnsavedChanges = false
                val saved = container.editingSessionStore.saveWorkingDraft(
                    sessionId = null,
                    studioKind = EditingStudioKind.SPREADSHEET,
                    fileCategory = ExpandedFileCategory.SPREADSHEET,
                    title = loaded.title,
                    formatExtension = loaded.formatExtension,
                    sourceDocumentId = doc.id,
                    sourceFilePath = doc.filePath,
                    workingPayloadJson = sessionJson.encodeToString(loaded),
                    hasUnsavedChanges = false
                )
                sessionId = saved.sessionId
                snapshots = saved.versionSnapshots
            }
            .onFailure { Toast.makeText(context, it.message ?: "Unable to open spreadsheet", Toast.LENGTH_LONG).show() }
        busy = false
    }

    fun stageExport(ext: String) {
        busy = true
        scope.launch {
            runCatching {
                val base = workbook.title.ifBlank { "Untitled_Workbook" }
                val staged = container.sessionManager.createStagedFile(base, ext)
                val summary = when (ext) {
                    "xlsx" -> {
                        container.spreadsheetEngine.exportToXlsx(workbook, staged).getOrThrow()
                        "Exported multi-sheet Excel XLSX (${workbook.contentSummary()})"
                    }
                    "tsv" -> {
                        container.spreadsheetEngine.exportToCsv(
                            workbook,
                            staged,
                            options = workbook.csvOptions.copy(delimiter = '\t')
                        ).getOrThrow()
                        "Exported TSV (${activeSheet.name})"
                    }
                    "csv" -> {
                        container.spreadsheetEngine.exportToCsv(workbook, staged).getOrThrow()
                        "Exported RFC-4180 CSV (${activeSheet.name})"
                    }
                    else -> {
                        container.spreadsheetEngine.exportToPdf(workbook, staged).getOrThrow()
                        "Exported formatted multi-sheet PDF report"
                    }
                }
                val validation = container.outputValidator.validateOutput(staged, selectedDoc?.let { File(it.filePath) })
                StagedOutputResult(
                    toolId = "SHEET_TO_${ext.uppercase()}",
                    toolTitle = "Export ${ext.uppercase()}",
                    summary = summary,
                    stagedFiles = listOf(staged),
                    primaryFile = staged,
                    originalFile = selectedDoc?.let { File(it.filePath) },
                    sourceDocId = selectedDoc?.id,
                    suggestedBaseName = base,
                    extension = ext,
                    mimeType = StudioMediaCategory.mimeForExtension(ext),
                    destinationKind = OutputDestinationKind.DOCUMENTS,
                    validation = validation
                )
            }.onSuccess { pendingReview = it }
                .onFailure { Toast.makeText(context, it.message ?: "Export failed", Toast.LENGTH_LONG).show() }
            busy = false
        }
    }

    // Filtered row indices (keeps row 0 header visible when frozenRows > 0)
    val visibleRowIndices = remember(activeSheet, filterQuery) {
        val q = filterQuery.trim().lowercase()
        if (q.isEmpty()) (0 until activeSheet.rowCount).toList()
        else (0 until activeSheet.rowCount).filter { r ->
            if (r < activeSheet.frozenRows) true
            else (0 until activeSheet.colCount).any { c ->
                val cell = activeSheet.cellAt(r, c)
                cell.displayText.lowercase().contains(q) || cell.rawInput.lowercase().contains(q)
            }
        }
    }

    val sheetInspectorTarget = InspectorTargetDescriptor(
        objectKindLabel = "Spreadsheet Cell",
        title = selectionRefLabel,
        subtitle = "${activeSheet.name} · ${activeCell.displayText.ifBlank { "Empty" }}",
        icon = Icons.Outlined.TableChart
    )

    AdaptiveStudioWorkspace(
        title = "Spreadsheet Studio",
        subtitle = "${workbook.title} · ${activeSheet.name} · $selectionRefLabel${if (activeSheet.isProtected) " · Locked" else ""}",
        onBack = onBack,
        inspectorTitle = "Inspector · $selectionRefLabel",
        inspectorTarget = sheetInspectorTarget,
        hasInspector = true,
        inspectorOpen = inspectorOpen,
        onToggleInspector = { inspectorOpen = it },
        inspectorCanUndo = undoDepth > 0,
        inspectorCanRedo = redoDepth > 0,
        onInspectorUndo = {
            history.undo()?.let { prev ->
                workbook = prev
                undoDepth = history.undoDepth
                redoDepth = history.redoDepth
            }
        },
        onInspectorRedo = {
            history.redo()?.let { next ->
                workbook = next
                undoDepth = history.undoDepth
                redoDepth = history.redoDepth
            }
        },
        inspectorValidationBanner = if (activeSheet.isProtected) {
            "This worksheet is locked. Unlock sheet protection below before editing cells." to InspectorBannerSeverity.WARNING
        } else null,
        topBarActions = {
            IconButton(
                onClick = { showTemplatesDialog = true },
                modifier = Modifier.testTag("sheet_templates_btn")
            ) { Icon(Icons.Outlined.DashboardCustomize, "Templates") }
            IconButton(
                onClick = { showVersionHistoryDialog = true },
                modifier = Modifier.testTag("sheet_history_btn")
            ) { Icon(Icons.Outlined.History, "Version history") }
            IconButton(
                enabled = undoDepth > 0,
                onClick = {
                    history.undo()?.let { prev ->
                        workbook = prev
                        undoDepth = history.undoDepth
                        redoDepth = history.redoDepth
                    }
                }
            ) { Icon(Icons.AutoMirrored.Outlined.Undo, "Undo") }
            IconButton(
                enabled = redoDepth > 0,
                onClick = {
                    history.redo()?.let { next ->
                        workbook = next
                        undoDepth = history.undoDepth
                        redoDepth = history.redoDepth
                    }
                }
            ) { Icon(Icons.AutoMirrored.Outlined.Redo, "Redo") }
        },
        inspectorContent = {
            SpreadsheetObjectInspectorContent(
                workbook = workbook,
                selectedRow = selectedRow,
                selectedCol = selectedCol,
                selectionEndRow = selectionEndRow,
                selectionEndCol = selectionEndCol,
                busy = busy,
                onCommitWorkbook = { commitWorkbook(it) },
                onUpdateActiveSheet = { updateActiveSheet(it) },
                onApplyStyleToSelection = { applyStyleToSelection(it) },
                onMultiSort = { primaryCol, secondaryCol, asc ->
                    if (!guardProtected()) {
                        val criteria = buildList {
                            add(SortCriterion(primaryCol, asc))
                            if (secondaryCol != null && secondaryCol != primaryCol) add(SortCriterion(secondaryCol, asc))
                        }
                        updateActiveSheet { s -> container.spreadsheetEngine.sortSheetMultiColumn(s, criteria) }
                    }
                },
                onRemoveDuplicates = {
                    if (!guardProtected()) {
                        val (cleaned, removed) = container.spreadsheetEngine.removeDuplicateRows(activeSheet, listOf(selectedCol))
                        updateActiveSheet { cleaned }
                        Toast.makeText(context, "Removed $removed duplicate row(s).", Toast.LENGTH_SHORT).show()
                    }
                },
                onCleanWhitespace = {
                    if (!guardProtected()) {
                        val (cleaned, count) = container.spreadsheetEngine.cleanSheetWhitespace(activeSheet)
                        updateActiveSheet { cleaned }
                        Toast.makeText(context, "Cleaned whitespace in $count cell(s).", Toast.LENGTH_SHORT).show()
                    }
                },
                columnSummary = remember(activeSheet, selectedCol) {
                    container.spreadsheetEngine.computeColumnSummary(activeSheet, selectedCol)
                },
                onSplitTextToColumns = { delim ->
                    if (!guardProtected()) {
                        updateActiveSheet { s -> container.spreadsheetEngine.splitTextToColumns(s, selectedCol, delim) }
                        Toast.makeText(context, "Split Column ${SpreadsheetWorkbook.columnIndexToName(selectedCol)} by '$delim'.", Toast.LENGTH_SHORT).show()
                    }
                },
                onInsertRow = { if (!guardProtected()) updateActiveSheet { insertRowAt(it, selectedRow + 1) } },
                onDeleteRow = { if (!guardProtected()) updateActiveSheet { deleteRowAt(it, selectedRow) } },
                onInsertCol = { if (!guardProtected()) updateActiveSheet { insertColAt(it, selectedCol + 1) } },
                onDeleteCol = { if (!guardProtected()) updateActiveSheet { deleteColAt(it, selectedCol) } },
                onDuplicateSheet = {
                    commitWorkbook(container.spreadsheetEngine.duplicateSheet(workbook, workbook.activeSheetIndex))
                },
                onMoveSheetLeft = {
                    commitWorkbook(container.spreadsheetEngine.moveSheet(workbook, workbook.activeSheetIndex, workbook.activeSheetIndex - 1))
                },
                onMoveSheetRight = {
                    commitWorkbook(container.spreadsheetEngine.moveSheet(workbook, workbook.activeSheetIndex, workbook.activeSheetIndex + 1))
                },
                onOpenTemplates = { showTemplatesDialog = true },
                onOpenHistory = { showVersionHistoryDialog = true },
                onStageExport = { stageExport(it) }
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            recoverySession?.let { rec ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = semantic.infoContainer,
                    border = BorderStroke(1.dp, semantic.info.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Recover Unsaved Spreadsheet", style = MaterialTheme.typography.titleSmall)
                            Text(rec.title, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (recoveryCandidates.size > 1) {
                                TextButton(onClick = { showRecoveryChooserDialog = true }) {
                                    Text("All (${recoveryCandidates.size})")
                                }
                            }
                            TextButton(onClick = { recoverySession = null }) { Text("Dismiss") }
                            Button(onClick = {
                                runCatching { sessionJson.decodeFromString<SpreadsheetWorkbook>(rec.workingPayloadJson) }
                                    .onSuccess { restored ->
                                        workbook = SpreadsheetFormulaEngine.recalculateWorkbook(restored)
                                        history.reset(workbook)
                                        sessionId = rec.sessionId
                                        snapshots = rec.versionSnapshots
                                        hasUnsavedChanges = true
                                        recoverySession = null
                                    }
                            }) { Text("Restore") }
                        }
                    }
                }
            }

            CompactFileAttachmentBar(
                label = "Source Spreadsheet (.xlsx, .csv, .tsv — or edit workbook)",
                selectedDoc = selectedDoc,
                allowedCategories = setOf(StudioMediaCategory.SPREADSHEET),
                workspaceDocs = workspaceDocs,
                workspaceRepo = container.workspaceRepo,
                onSelected = { selectedDoc = it },
                allowClear = selectedDoc != null,
                onClear = {
                    selectedDoc = null
                    workbook = SpreadsheetFormulaEngine.recalculateWorkbook(SpreadsheetWorkbook())
                    history.reset(workbook)
                    selectedRow = 0
                    selectedCol = 0
                    selectionEndRow = 0
                    selectionEndCol = 0
                }
            )

            if (workbook.unsupportedElements.isNotEmpty() || workbook.preservedPackageEntryCount > 0) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (workbook.unsupportedElements.isNotEmpty()) semantic.warningContainer else semantic.infoContainer
                ) {
                    Text(
                        text = buildString {
                            if (workbook.preservedPackageEntryCount > 0) {
                                append("XLSX preservation active (${workbook.preservedPackageEntryCount} package parts kept). ")
                            }
                            if (workbook.unsupportedElements.isNotEmpty()) {
                                append("Non-editable preserved features: ${workbook.unsupportedElements.joinToString(", ")}")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Formula Diagnostics Banner (Forge Studio 2.7 / 2.8)
            val formulaErrorCells = remember(activeSheet) {
                activeSheet.cells.entries
                    .filter { it.value.errorCode != null || it.value.displayText.startsWith("#") }
                    .sortedBy { it.key }
            }
            if (formulaErrorCells.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.warningContainer,
                    border = BorderStroke(1.dp, semantic.warning.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth().testTag("sheet_formula_error_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "${formulaErrorCells.size} formula diagnostic(s) in ${activeSheet.name} — raw formulas are preserved on XLSX export.",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(formulaErrorCells.take(8), key = { it.key }) { (key, cell) ->
                                val parts = key.split(':')
                                val r = parts.getOrNull(0)?.toIntOrNull() ?: 0
                                val c = parts.getOrNull(1)?.toIntOrNull() ?: 0
                                val ref = SpreadsheetWorkbook.cellRef(r, c)
                                val errLabel = cell.errorCode ?: cell.displayText
                                AssistChip(
                                    onClick = {
                                        selectedRow = r
                                        selectedCol = c
                                        selectionEndRow = r
                                        selectionEndCol = c
                                        formulaBarInput = cell.rawInput
                                    },
                                    label = { Text("$ref · $errLabel", style = MonoLabelStyle) }
                                )
                            }
                        }
                    }
                }
            }

            // Formula Bar + Cell Reference
            StudioTonalPanel {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.widthIn(min = 54.dp)
                    ) {
                        Text(
                            selectionRefLabel,
                            style = MonoLabelStyle,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                        )
                    }
                    OutlinedTextField(
                        value = formulaBarInput,
                        onValueChange = { formulaBarInput = it },
                        enabled = !activeSheet.isProtected,
                        placeholder = { Text(if (activeSheet.isProtected) "Sheet is protected" else "Value or formula (=SUM(B2:B5))") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("sheet_formula_bar_input")
                    )
                    Button(
                        enabled = !activeSheet.isProtected,
                        onClick = { applyCellInput(selectedRow, selectedCol, formulaBarInput) },
                        modifier = Modifier.testTag("sheet_apply_cell_btn")
                    ) { Text("Set") }
                }

                // Data validation dropdown picker when active column has a DROPDOWN_LIST rule
                if (activeColValidation != null && activeColValidation.kind == DataValidationKind.DROPDOWN_LIST && activeColValidation.allowedValues.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        item {
                            Text("Allowed:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        itemsIndexed(activeColValidation.allowedValues) { _, opt ->
                            FilterChip(
                                selected = activeCell.displayText.equals(opt, ignoreCase = true),
                                onClick = {
                                    formulaBarInput = opt
                                    applyCellInput(selectedRow, selectedCol, opt)
                                },
                                label = { Text(opt) }
                            )
                        }
                    }
                }

                // Quick actions & formula helpers
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("=SUM(", "=AVERAGE(", "=IF(", "=IFERROR(", "=VLOOKUP(", "=INDEX(", "=MATCH(", "=TODAY()", "=AND(", "=ROUND(").forEach { fn ->
                        item {
                            AssistChip(
                                onClick = { formulaBarInput = fn },
                                label = { Text(fn.removePrefix("=").removeSuffix("("), style = MonoLabelStyle) }
                            )
                        }
                    }
                    item {
                        FilterChip(
                            selected = rangeSelectMode,
                            onClick = {
                                rangeSelectMode = !rangeSelectMode
                                if (!rangeSelectMode) {
                                    selectionEndRow = selectedRow
                                    selectionEndCol = selectedCol
                                }
                            },
                            label = { Text(if (rangeSelectMode) "Range On" else "Range") },
                            leadingIcon = { Icon(Icons.Outlined.SelectAll, null, Modifier.size(14.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = {
                                clipboardCell = activeCell
                                Toast.makeText(context, "Copied ${SpreadsheetWorkbook.cellRef(selectedRow, selectedCol)}", Toast.LENGTH_SHORT).show()
                            },
                            label = { Text("Copy") },
                            leadingIcon = { Icon(Icons.Outlined.ContentCopy, null, Modifier.size(14.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            enabled = clipboardCell != null && !activeSheet.isProtected,
                            onClick = {
                                clipboardCell?.let { clip ->
                                    if (!guardProtected()) {
                                        updateActiveSheet { s -> s.withCell(selectedRow, selectedCol, clip) }
                                    }
                                }
                            },
                            label = { Text("Paste") },
                            leadingIcon = { Icon(Icons.Outlined.ContentPaste, null, Modifier.size(14.dp)) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = showFindReplace,
                            onClick = { showFindReplace = !showFindReplace },
                            label = { Text("Find / Filter") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = showChartPanel,
                            onClick = { showChartPanel = !showChartPanel },
                            label = { Text("Chart") },
                            leadingIcon = { Icon(Icons.Outlined.BarChart, null, Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { zoomScale = (zoomScale - 0.1f).coerceAtLeast(0.75f) },
                            label = { Text("−") }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { zoomScale = (zoomScale + 0.1f).coerceAtMost(1.4f) },
                            label = { Text("+") }
                        )
                    }
                }

                // Live formula engine status strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${workbook.lastEvalFormulaCount} formulas · ${workbook.lastEvalErrorCount} errors · ${workbook.namedRanges.size} named range(s)",
                        style = MonoLabelStyle,
                        color = if (workbook.lastEvalErrorCount > 0) semantic.danger else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (activeSheet.conditionalRules.isNotEmpty() || activeSheet.validationRules.isNotEmpty()) {
                        Text(
                            "${activeSheet.conditionalRules.size} CF · ${activeSheet.validationRules.size} DV",
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                if (showFindReplace) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = filterQuery,
                            onValueChange = { filterQuery = it },
                            label = { Text("Filter rows") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = findText,
                            onValueChange = { findText = it },
                            label = { Text("Find") },
                            singleLine = true,
                            modifier = Modifier.weight(0.9f)
                        )
                        OutlinedTextField(
                            value = replaceText,
                            onValueChange = { replaceText = it },
                            label = { Text("Replace") },
                            singleLine = true,
                            modifier = Modifier.weight(0.9f)
                        )
                        FilledTonalButton(
                            enabled = findText.isNotEmpty() && !activeSheet.isProtected,
                            onClick = {
                                if (!guardProtected()) {
                                    var replaced = 0
                                    updateActiveSheet { sheet ->
                                        val nextCells = sheet.cells.mapValues { (_, c) ->
                                            if (c.rawInput.contains(findText, ignoreCase = true)) {
                                                replaced++
                                                c.copy(rawInput = c.rawInput.replace(findText, replaceText, ignoreCase = true))
                                            } else c
                                        }
                                        sheet.copy(cells = nextCells)
                                    }
                                    Toast.makeText(context, "Replaced $replaced cell(s).", Toast.LENGTH_SHORT).show()
                                }
                            }
                        ) { Text("All") }
                    }
                }
            }

            if (busy) StudioProcessingBanner("Loading or exporting workbook…")

            // Optional Live Canvas Chart Visualization
            if (showChartPanel) {
                val activeChartSpec = activeSheet.chartSpec ?: SpreadsheetChartSpec(
                    title = "${activeSheet.name} Overview",
                    type = SpreadsheetChartType.BAR,
                    labelColumn = 0,
                    valueColumn = 1.coerceAtMost(activeSheet.colCount - 1),
                    startRow = 1,
                    endRow = (activeSheet.usedBounds().first - 1).coerceAtLeast(1)
                )
                SpreadsheetChartCard(
                    sheet = activeSheet,
                    spec = activeChartSpec,
                    onUpdateSpec = { nextSpec -> updateActiveSheet { it.copy(chartSpec = nextSpec) } },
                    onExportChartPng = {
                        scope.launch {
                            busy = true
                            runCatching {
                                val base = "${workbook.title.replace(Regex("[^A-Za-z0-9_\\- ]"), "").trim().ifBlank { "Sheet" }}_chart"
                                val staged = container.sessionManager.createStagedFile(base, "png")
                                container.spreadsheetEngine.exportChartToPng(activeSheet, activeChartSpec, staged).getOrThrow()
                                val validation = container.outputValidator.validateOutput(staged, selectedDoc?.let { File(it.filePath) })
                                StagedOutputResult(
                                    toolId = "SHEET_CHART_PNG",
                                    toolTitle = "Export Chart PNG",
                                    summary = "Exported high-resolution ${activeChartSpec.type.label} chart PNG (1280×720) — reusable in Slides & Documents.",
                                    stagedFiles = listOf(staged),
                                    primaryFile = staged,
                                    originalFile = selectedDoc?.let { File(it.filePath) },
                                    sourceDocId = selectedDoc?.id,
                                    suggestedBaseName = base,
                                    extension = "png",
                                    mimeType = "image/png",
                                    destinationKind = OutputDestinationKind.MEDIA,
                                    validation = validation
                                )
                            }.onSuccess { pendingReview = it }
                                .onFailure { Toast.makeText(context, it.message ?: "Chart export failed", Toast.LENGTH_LONG).show() }
                            busy = false
                        }
                    }
                )
            }

            // 2D Spreadsheet Grid Canvas
            val hScroll = rememberScrollState()
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.horizontalScroll(hScroll)) {
                    val rowHeaderW = (40f * zoomScale).dp

                    // Column Letter Headers
                    Row(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                        Box(
                            modifier = Modifier
                                .width(rowHeaderW)
                                .height(30.dp)
                                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("#", style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        for (c in 0 until activeSheet.colCount) {
                            val colW = ((activeSheet.columnWidthsDp[c] ?: 104f) * zoomScale).dp
                            val colSelected = c in minSelCol..maxSelCol
                            Box(
                                modifier = Modifier
                                    .width(colW)
                                    .height(30.dp)
                                    .background(if (colSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else Color.Transparent)
                                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                    .clickable {
                                        selectedCol = c
                                        selectionEndCol = c
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    SpreadsheetWorkbook.columnIndexToName(c),
                                    style = MonoLabelStyle,
                                    fontWeight = if (colSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }

                    // Data Rows
                    visibleRowIndices.take(60).forEach { r ->
                        val isFrozen = r < activeSheet.frozenRows
                        val rowH = ((activeSheet.rowHeightsDp[r] ?: 36f) * zoomScale).dp
                        Row(
                            modifier = Modifier.background(
                                if (isFrozen) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent
                            )
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(rowHeaderW)
                                    .height(rowH)
                                    .background(
                                        if (r in minSelRow..maxSelRow) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                        else MaterialTheme.colorScheme.surfaceContainerHigh
                                    )
                                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                    .clickable {
                                        selectedRow = r
                                        selectionEndRow = r
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text("${r + 1}", style = MonoLabelStyle)
                            }
                            for (c in 0 until activeSheet.colCount) {
                                val colW = ((activeSheet.columnWidthsDp[c] ?: 104f) * zoomScale).dp
                                val cell = activeSheet.cellAt(r, c)
                                val isAnchor = r == selectedRow && c == selectedCol
                                val isInRange = r in minSelRow..maxSelRow && c in minSelCol..maxSelCol
                                val cfMatch = matchConditionalFormat(activeSheet.conditionalRules, c, cell)
                                val cellBg = when {
                                    isAnchor -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.34f)
                                    isInRange -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.18f)
                                    cfMatch != null -> Color(cfMatch.fillColorArgb)
                                    cell.style.fillColorArgb != null -> Color(cell.style.fillColorArgb)
                                    else -> Color.Transparent
                                }
                                val borderWidth = when {
                                    isAnchor -> 1.6.dp
                                    cell.style.borderEnabled -> 1.dp
                                    else -> 0.5.dp
                                }
                                val borderColor = when {
                                    isAnchor -> MaterialTheme.colorScheme.primary
                                    cell.style.borderEnabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                    else -> MaterialTheme.colorScheme.outlineVariant
                                }
                                Box(
                                    modifier = Modifier
                                        .width(colW)
                                        .height(rowH)
                                        .background(cellBg)
                                        .border(width = borderWidth, color = borderColor)
                                        .clickable {
                                            if (rangeSelectMode) {
                                                selectionEndRow = r
                                                selectionEndCol = c
                                            } else {
                                                selectedRow = r
                                                selectedCol = c
                                                selectionEndRow = r
                                                selectionEndCol = c
                                                formulaBarInput = cell.rawInput
                                            }
                                        }
                                        .padding(horizontal = 6.dp),
                                    contentAlignment = when (cell.style.align) {
                                        CellAlign.CENTER -> Alignment.Center
                                        CellAlign.RIGHT -> Alignment.CenterEnd
                                        CellAlign.LEFT -> Alignment.CenterStart
                                    }
                                ) {
                                    Text(
                                        text = cell.displayText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = (12.5f * zoomScale).sp,
                                        fontWeight = if (cell.style.bold) FontWeight.Bold else FontWeight.Normal,
                                        fontStyle = if (cell.style.italic) FontStyle.Italic else FontStyle.Normal,
                                        color = when {
                                            cell.errorCode != null -> semantic.danger
                                            cfMatch != null -> Color(cfMatch.textColorArgb)
                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Sheet Tabs Bar
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                itemsIndexed(workbook.sheets) { idx, sh ->
                    InputChip(
                        selected = idx == workbook.activeSheetIndex,
                        onClick = {
                            workbook = workbook.copy(activeSheetIndex = idx)
                            selectedRow = 0
                            selectedCol = 0
                            selectionEndRow = 0
                            selectionEndCol = 0
                        },
                        label = { Text(if (sh.isProtected) "${sh.name} (Locked)" else sh.name) },
                        trailingIcon = if (idx == workbook.activeSheetIndex && workbook.sheets.size > 1) {
                            {
                                Icon(
                                    Icons.Outlined.Close,
                                    contentDescription = "Delete sheet",
                                    modifier = Modifier.size(14.dp).clickable {
                                        val nextSheets = workbook.sheets.toMutableList().apply { removeAt(idx) }
                                        commitWorkbook(workbook.copy(sheets = nextSheets, activeSheetIndex = (idx - 1).coerceAtLeast(0)))
                                    }
                                )
                            }
                        } else null
                    )
                }
                item {
                    AssistChip(
                        onClick = {
                            val newName = "Sheet${workbook.sheets.size + 1}"
                            val nextSheets = workbook.sheets + WorksheetModel(name = newName)
                            commitWorkbook(workbook.copy(sheets = nextSheets, activeSheetIndex = nextSheets.lastIndex))
                        },
                        label = { Text("+ Sheet") }
                    )
                }
                item {
                    AssistChip(
                        onClick = {
                            renameSheetInput = activeSheet.name
                            showRenameSheetDialog = true
                        },
                        label = { Text("Rename") }
                    )
                }
            }

            // Primary Export Row
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !busy,
                    onClick = { stageExport("xlsx") },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.TableChart, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Export XLSX")
                }
                FilledTonalButton(
                    enabled = !busy,
                    onClick = { stageExport("csv") },
                    modifier = Modifier.weight(0.75f)
                ) { Text("CSV") }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { stageExport("pdf") },
                    modifier = Modifier.weight(0.75f)
                ) { Text("PDF") }
            }

            lastSavedFile?.let { file ->
                ToolResultActionCard(
                    title = "Spreadsheet Exported",
                    summary = lastSavedSummary,
                    outputFile = file,
                    workspaceRepo = container.workspaceRepo,
                    onOpenInReader = if (file.extension.equals("pdf", true)) onOpenReader else null
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (showRenameSheetDialog) {
        AlertDialog(
            onDismissRequest = { showRenameSheetDialog = false },
            title = { Text("Rename Sheet") },
            text = {
                OutlinedTextField(
                    value = renameSheetInput,
                    onValueChange = { renameSheetInput = it },
                    label = { Text("Sheet Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameSheetInput.isNotBlank(),
                    onClick = {
                        updateActiveSheet { it.copy(name = renameSheetInput.trim().take(31)) }
                        showRenameSheetDialog = false
                    }
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameSheetDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showTemplatesDialog) {
        UniversalTemplateLibraryDialog(
            category = TemplateCategory.SPREADSHEET,
            templateStore = container.templateStore,
            currentPayloadJson = sessionJson.encodeToString(workbook),
            currentDefaultName = workbook.title,
            onApplyTemplate = { tpl ->
                val decoded = container.templateStore.decodeSpreadsheetTemplate(tpl)
                if (decoded != null) {
                    selectedDoc = null
                    commitWorkbook(decoded)
                    selectedRow = 0
                    selectedCol = 0
                    selectionEndRow = 0
                    selectionEndCol = 0
                    Toast.makeText(context, "Applied template '${tpl.name}'", Toast.LENGTH_SHORT).show()
                }
                showTemplatesDialog = false
            },
            onDismiss = { showTemplatesDialog = false }
        )
    }

    if (showVersionHistoryDialog) {
        UniversalVersionHistoryDialog(
            snapshots = snapshots,
            onCreateNamedSnapshot = { label ->
                scope.launch {
                    val payload = sessionJson.encodeToString(workbook)
                    val sid = sessionId ?: container.editingSessionStore.saveWorkingDraft(
                        sessionId = null,
                        studioKind = EditingStudioKind.SPREADSHEET,
                        fileCategory = ExpandedFileCategory.SPREADSHEET,
                        title = workbook.title,
                        formatExtension = workbook.formatExtension,
                        sourceDocumentId = selectedDoc?.id,
                        sourceFilePath = selectedDoc?.filePath,
                        workingPayloadJson = payload,
                        hasUnsavedChanges = hasUnsavedChanges
                    ).sessionId.also { sessionId = it }
                    val updated = container.editingSessionStore.addVersionSnapshot(
                        sessionId = sid,
                        label = label,
                        summary = workbook.contentSummary(),
                        payloadJson = payload
                    )
                    if (updated != null) snapshots = updated.versionSnapshots
                }
            },
            onRestoreSnapshot = { snap ->
                runCatching { sessionJson.decodeFromString<SpreadsheetWorkbook>(snap.payloadJson) }
                    .onSuccess { restored ->
                        commitWorkbook(restored)
                        showVersionHistoryDialog = false
                        Toast.makeText(context, "Restored '${snap.label}'", Toast.LENGTH_SHORT).show()
                    }
            },
            onCompareSnapshot = { snap ->
                runCatching { sessionJson.decodeFromString<SpreadsheetWorkbook>(snap.payloadJson) }
                    .onSuccess { oldWb ->
                        snapshotCompareReport = container.comparisonEngine.compareWorkbooks(
                            wbA = oldWb,
                            wbB = workbook,
                            nameA = snap.label,
                            nameB = "Current (${workbook.title})"
                        )
                    }
            },
            onRenameSnapshot = { snapId, newName ->
                scope.launch {
                    sessionId?.let { sid ->
                        container.editingSessionStore.renameVersionSnapshot(sid, snapId, newName)
                            ?.let { snapshots = it.versionSnapshots }
                    }
                }
            },
            onDeleteSnapshot = { snapId ->
                scope.launch {
                    sessionId?.let { sid ->
                        container.editingSessionStore.deleteVersionSnapshot(sid, snapId)
                            ?.let { snapshots = it.versionSnapshots }
                    }
                }
            },
            onDismiss = { showVersionHistoryDialog = false }
        )
    }

    snapshotCompareReport?.let { rep ->
        AlertDialog(
            onDismissRequest = { snapshotCompareReport = null },
            title = { Text("Snapshot Comparison") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "${rep.totalDifferences} difference(s) · +${rep.addedCount} / -${rep.removedCount} / ~${rep.modifiedCount}",
                        style = MaterialTheme.typography.titleSmall
                    )
                    rep.items.filter { it.kind != DiffKind.UNCHANGED }.take(40).forEach { item ->
                        Text("• ${item.location}: ${item.summary}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = { snapshotCompareReport = null }) { Text("Close") }
            }
        )
    }

    if (showRecoveryChooserDialog && recoveryCandidates.isNotEmpty()) {
        SessionRecoveryDialog(
            candidates = recoveryCandidates,
            onRecover = { candidate ->
                runCatching { sessionJson.decodeFromString<SpreadsheetWorkbook>(candidate.payloadJson) }
                    .onSuccess { restored ->
                        workbook = SpreadsheetFormulaEngine.recalculateWorkbook(restored)
                        history.reset(workbook)
                        undoDepth = 0
                        redoDepth = 0
                        sessionId = candidate.sessionId
                        hasUnsavedChanges = true
                        recoverySession = null
                        showRecoveryChooserDialog = false
                        scope.launch {
                            container.editingSessionStore.getSessionById(candidate.sessionId)
                                ?.let { snapshots = it.versionSnapshots }
                        }
                        Toast.makeText(context, "Resumed ${candidate.title}.", Toast.LENGTH_SHORT).show()
                    }
                    .onFailure {
                        Toast.makeText(context, "Could not decode saved workbook state.", Toast.LENGTH_LONG).show()
                    }
            },
            onDiscardSession = { sid ->
                scope.launch {
                    container.editingSessionStore.deleteSession(sid)
                    val refreshed = container.editingSessionStore.listRecoverableCandidates(EditingStudioKind.SPREADSHEET)
                    recoveryCandidates = refreshed
                    if (recoverySession?.sessionId == sid) recoverySession = null
                    if (refreshed.isEmpty()) showRecoveryChooserDialog = false
                }
            },
            onDismiss = { showRecoveryChooserDialog = false }
        )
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
                hasUnsavedChanges = false
                scope.launch {
                    sessionId?.let { sid ->
                        container.editingSessionStore.recordExportOutput(sid, file.absolutePath, isFinalCommit = true)
                    }
                }
                pendingReview = null
                if (file.extension.equals("pdf", true)) onOpenReader(file)
            }
        )
    }
}

private fun matchConditionalFormat(rules: List<ConditionalFormatRule>, col: Int, cell: CellData): ConditionalFormatRule? =
    rules.firstOrNull { it.columnIndex == col && it.matches(cell) }

@Composable
private fun SpreadsheetChartCard(
    sheet: WorksheetModel,
    spec: SpreadsheetChartSpec,
    onUpdateSpec: (SpreadsheetChartSpec) -> Unit,
    onExportChartPng: () -> Unit = {}
) {
    val dataPoints = remember(sheet, spec) {
        (spec.startRow..spec.endRow.coerceAtMost(sheet.rowCount - 1)).mapNotNull { r ->
            val label = sheet.cellAt(r, spec.labelColumn).displayText.trim()
            val value = sheet.cellAt(r, spec.valueColumn).numericValue
                ?: sheet.cellAt(r, spec.valueColumn).rawInput.trim().toDoubleOrNull()
            if (value != null && label.isNotBlank()) label to value else null
        }.take(10)
    }
    val palette = listOf(
        Color(0xFF2563EB), Color(0xFF059669), Color(0xFFD97706),
        Color(0xFFDC2626), Color(0xFF7C3AED), Color(0xFF0891B2)
    )

    StudioTonalPanel {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(spec.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                FilledTonalButton(
                    onClick = onExportChartPng,
                    enabled = dataPoints.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("sheet_export_chart_png_btn")
                ) {
                    Icon(Icons.Outlined.Image, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Export PNG")
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(SpreadsheetChartType.entries) { _, t ->
                    FilterChip(
                        selected = spec.type == t,
                        onClick = { onUpdateSpec(spec.copy(type = t)) },
                        label = { Text(t.label) }
                    )
                }
            }
        }
        if (dataPoints.isEmpty()) {
            Text(
                "Add text labels in Column ${SpreadsheetWorkbook.columnIndexToName(spec.labelColumn)} and numeric values in Column ${SpreadsheetWorkbook.columnIndexToName(spec.valueColumn)} to plot.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Canvas(modifier = Modifier.fillMaxWidth().height(170.dp).padding(vertical = 6.dp)) {
                val maxVal = dataPoints.maxOf { kotlin.math.abs(it.second) }.coerceAtLeast(1.0).toFloat()
                when (spec.type) {
                    SpreadsheetChartType.BAR -> {
                        val slotW = size.width / dataPoints.size
                        val barW = (slotW * 0.6f).coerceAtLeast(14f)
                        dataPoints.forEachIndexed { idx, (_, v) ->
                            val frac = (kotlin.math.abs(v).toFloat() / maxVal).coerceIn(0.04f, 1f)
                            val h = (size.height - 16f) * frac
                            val x = idx * slotW + (slotW - barW) / 2f
                            drawRect(
                                color = palette[idx % palette.size],
                                topLeft = Offset(x, size.height - h),
                                size = Size(barW, h)
                            )
                        }
                    }
                    SpreadsheetChartType.LINE -> {
                        val stepX = if (dataPoints.size > 1) size.width / (dataPoints.size - 1) else size.width / 2f
                        val path = Path()
                        dataPoints.forEachIndexed { idx, (_, v) ->
                            val frac = (kotlin.math.abs(v).toFloat() / maxVal).coerceIn(0f, 1f)
                            val x = idx * stepX
                            val y = size.height - 12f - (size.height - 24f) * frac
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            drawCircle(color = palette[0], radius = 6f, center = Offset(x, y))
                        }
                        drawPath(path, color = palette[0], style = Stroke(width = 4f))
                    }
                    SpreadsheetChartType.AREA -> {
                        val stepX = if (dataPoints.size > 1) size.width / (dataPoints.size - 1) else size.width / 2f
                        val linePath = Path()
                        val fillPath = Path()
                        dataPoints.forEachIndexed { idx, (_, v) ->
                            val frac = (kotlin.math.abs(v).toFloat() / maxVal).coerceIn(0f, 1f)
                            val x = idx * stepX
                            val y = size.height - 12f - (size.height - 24f) * frac
                            if (idx == 0) {
                                linePath.moveTo(x, y)
                                fillPath.moveTo(x, size.height - 8f)
                                fillPath.lineTo(x, y)
                            } else {
                                linePath.lineTo(x, y)
                                fillPath.lineTo(x, y)
                            }
                            if (idx == dataPoints.lastIndex) {
                                fillPath.lineTo(x, size.height - 8f)
                                fillPath.close()
                            }
                            drawCircle(color = palette[1], radius = 5f, center = Offset(x, y))
                        }
                        drawPath(fillPath, color = palette[1].copy(alpha = 0.24f))
                        drawPath(linePath, color = palette[1], style = Stroke(width = 3.5f))
                    }
                    SpreadsheetChartType.PIE -> {
                        val total = dataPoints.sumOf { kotlin.math.abs(it.second) }.coerceAtLeast(1.0)
                        val diameter = minOf(size.width, size.height) - 16f
                        val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
                        var startAngle = -90f
                        dataPoints.forEachIndexed { idx, (_, v) ->
                            val sweep = ((kotlin.math.abs(v) / total) * 360.0).toFloat()
                            drawArc(
                                color = palette[idx % palette.size],
                                startAngle = startAngle,
                                sweepAngle = sweep,
                                useCenter = true,
                                topLeft = topLeft,
                                size = Size(diameter, diameter)
                            )
                            startAngle += sweep
                        }
                    }
                    SpreadsheetChartType.SCATTER -> {
                        // Subtle axis grid
                        drawLine(Color(0xFF94A3B8).copy(alpha = 0.4f), Offset(8f, size.height - 10f), Offset(size.width - 8f, size.height - 10f), strokeWidth = 1.5f)
                        drawLine(Color(0xFF94A3B8).copy(alpha = 0.4f), Offset(10f, 8f), Offset(10f, size.height - 10f), strokeWidth = 1.5f)
                        val stepX = if (dataPoints.size > 1) (size.width - 32f) / (dataPoints.size - 1) else (size.width - 32f) / 2f
                        dataPoints.forEachIndexed { idx, (_, v) ->
                            val frac = (kotlin.math.abs(v).toFloat() / maxVal).coerceIn(0f, 1f)
                            val x = 18f + idx * stepX
                            val y = size.height - 16f - (size.height - 30f) * frac
                            drawCircle(color = palette[idx % palette.size].copy(alpha = 0.28f), radius = 12f, center = Offset(x, y))
                            drawCircle(color = palette[idx % palette.size], radius = 6f, center = Offset(x, y))
                        }
                    }
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(dataPoints) { idx, (label, value) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(modifier = Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(palette[idx % palette.size]))
                        Text("$label: ${"%.1f".format(value)}", style = MonoLabelStyle)
                    }
                }
            }
        }
    }
}

private fun sortSheetByColumn(sheet: WorksheetModel, col: Int, ascending: Boolean): WorksheetModel? {
    val headerRows = sheet.frozenRows.coerceAtLeast(1)
    val (usedRows, _) = sheet.usedBounds()
    if (usedRows <= headerRows + 1) return null
    val dataRowIndices = (headerRows until usedRows).toList()
    val sortedIndices = dataRowIndices.sortedWith { r1, r2 ->
        val c1 = sheet.cellAt(r1, col)
        val c2 = sheet.cellAt(r2, col)
        val n1 = c1.numericValue ?: c1.rawInput.toDoubleOrNull()
        val n2 = c2.numericValue ?: c2.rawInput.toDoubleOrNull()
        val cmp = if (n1 != null && n2 != null) n1.compareTo(n2)
        else c1.displayText.compareTo(c2.displayText, ignoreCase = true)
        if (ascending) cmp else -cmp
    }
    val nextCells = mutableMapOf<String, CellData>()
    // Keep header rows and rows beyond usedRows
    sheet.cells.forEach { (k, v) ->
        val r = k.substringBefore(":").toIntOrNull() ?: return@forEach
        if (r < headerRows || r >= usedRows) nextCells[k] = v
    }
    sortedIndices.forEachIndexed { newOffset, oldRow ->
        val targetRow = headerRows + newOffset
        for (c in 0 until sheet.colCount) {
            val cell = sheet.cells["$oldRow:$c"]
            if (cell != null) nextCells["$targetRow:$c"] = cell
        }
    }
    return sheet.copy(cells = nextCells)
}

private fun insertRowAt(sheet: WorksheetModel, atRow: Int): WorksheetModel {
    val nextCells = mutableMapOf<String, CellData>()
    sheet.cells.forEach { (k, v) ->
        val parts = k.split(":")
        val r = parts[0].toInt()
        val c = parts[1].toInt()
        val nr = if (r >= atRow) r + 1 else r
        nextCells["$nr:$c"] = v
    }
    return sheet.copy(rowCount = sheet.rowCount + 1, cells = nextCells)
}

private fun deleteRowAt(sheet: WorksheetModel, delRow: Int): WorksheetModel {
    val nextCells = mutableMapOf<String, CellData>()
    sheet.cells.forEach { (k, v) ->
        val parts = k.split(":")
        val r = parts[0].toInt()
        val c = parts[1].toInt()
        if (r < delRow) nextCells["$r:$c"] = v
        else if (r > delRow) nextCells["${r - 1}:$c"] = v
    }
    return sheet.copy(rowCount = (sheet.rowCount - 1).coerceAtLeast(2), cells = nextCells)
}

private fun insertColAt(sheet: WorksheetModel, atCol: Int): WorksheetModel {
    val nextCells = mutableMapOf<String, CellData>()
    sheet.cells.forEach { (k, v) ->
        val parts = k.split(":")
        val r = parts[0].toInt()
        val c = parts[1].toInt()
        val nc = if (c >= atCol) c + 1 else c
        nextCells["$r:$nc"] = v
    }
    return sheet.copy(colCount = sheet.colCount + 1, cells = nextCells)
}

private fun deleteColAt(sheet: WorksheetModel, delCol: Int): WorksheetModel {
    val nextCells = mutableMapOf<String, CellData>()
    sheet.cells.forEach { (k, v) ->
        val parts = k.split(":")
        val r = parts[0].toInt()
        val c = parts[1].toInt()
        if (c < delCol) nextCells["$r:$c"] = v
        else if (c > delCol) nextCells["$r:${c - 1}"] = v
    }
    return sheet.copy(colCount = (sheet.colCount - 1).coerceAtLeast(2), cells = nextCells)
}
