package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.*
import com.example.engine.ColumnSummaryStats
import com.example.ui.theme.MonoLabelStyle

private val CELL_FILL_PALETTE: List<Pair<String, Long?>> = listOf(
    "None" to null,
    "Ice" to 0xFFE8EEF5L,
    "Mint" to 0xFFDCFCE7L,
    "Amber" to 0xFFFEF3C7L,
    "Rose" to 0xFFFEE2E2L,
    "Lavender" to 0xFFEDE9FEL
)

@Composable
fun SpreadsheetObjectInspectorContent(
    workbook: SpreadsheetWorkbook,
    selectedRow: Int,
    selectedCol: Int,
    selectionEndRow: Int,
    selectionEndCol: Int,
    busy: Boolean,
    onCommitWorkbook: (SpreadsheetWorkbook) -> Unit,
    onUpdateActiveSheet: ((WorksheetModel) -> WorksheetModel) -> Unit,
    onApplyStyleToSelection: ((CellStyle) -> CellStyle) -> Unit,
    onMultiSort: (primaryCol: Int, secondaryCol: Int?, ascending: Boolean) -> Unit,
    onRemoveDuplicates: () -> Unit,
    onCleanWhitespace: () -> Unit = {},
    columnSummary: ColumnSummaryStats? = null,
    onSplitTextToColumns: (delimiter: String) -> Unit,
    onInsertRow: () -> Unit,
    onDeleteRow: () -> Unit,
    onInsertCol: () -> Unit,
    onDeleteCol: () -> Unit,
    onDuplicateSheet: () -> Unit,
    onMoveSheetLeft: () -> Unit,
    onMoveSheetRight: () -> Unit,
    onOpenTemplates: () -> Unit,
    onOpenHistory: () -> Unit,
    onStageExport: (String) -> Unit
) {
    val activeSheet = workbook.activeSheet
    val activeCell = activeSheet.cellAt(selectedRow, selectedCol)
    val colLetter = SpreadsheetWorkbook.columnIndexToName(selectedCol)
    val rangeLabel = if (selectedRow == selectionEndRow && selectedCol == selectionEndCol) {
        SpreadsheetWorkbook.cellRef(selectedRow, selectedCol)
    } else {
        "${SpreadsheetWorkbook.cellRef(minOf(selectedRow, selectionEndRow), minOf(selectedCol, selectionEndCol))}:" +
            SpreadsheetWorkbook.cellRef(maxOf(selectedRow, selectionEndRow), maxOf(selectedCol, selectionEndCol))
    }

    var cfOperator by remember { mutableStateOf(ConditionalFormatOperator.GREATER_THAN) }
    var cfThreshold by remember { mutableStateOf("0") }
    var dvDropdownCsv by remember { mutableStateOf("Planned, In Progress, Done") }
    var namedRangeName by remember { mutableStateOf("") }
    var splitDelimiter by remember { mutableStateOf(",") }

    // 1. Selected Cell / Range Formatting
    InspectorSection("Selection $rangeLabel · Formatting") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = activeCell.style.bold,
                onClick = { onApplyStyleToSelection { it.copy(bold = !activeCell.style.bold) } },
                label = { Text("Bold", fontWeight = FontWeight.Bold) }
            )
            FilterChip(
                selected = activeCell.style.italic,
                onClick = { onApplyStyleToSelection { it.copy(italic = !activeCell.style.italic) } },
                label = { Text("Italic", fontStyle = FontStyle.Italic) }
            )
            FilterChip(
                selected = activeCell.style.borderEnabled,
                onClick = { onApplyStyleToSelection { it.copy(borderEnabled = !activeCell.style.borderEnabled) } },
                label = { Text("Border") }
            )
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(CellAlign.entries) { al ->
                FilterChip(
                    selected = activeCell.style.align == al,
                    onClick = { onApplyStyleToSelection { it.copy(align = al) } },
                    label = { Text(al.label) }
                )
            }
        }
        Text("Number & Date Format", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(CellNumberFormat.entries) { fmt ->
                FilterChip(
                    selected = activeCell.style.numberFormat == fmt,
                    onClick = { onApplyStyleToSelection { it.copy(numberFormat = fmt) } },
                    label = { Text(fmt.label) }
                )
            }
        }
        InspectorColorSwatchRow(
            label = "Cell Fill",
            colors = CELL_FILL_PALETTE,
            selectedArgb = activeCell.style.fillColorArgb,
            onSelect = { color -> onApplyStyleToSelection { it.copy(fillColorArgb = color) } }
        )
    }

    // 2. Column & Row Sizing + Structure
    InspectorSection("Row & Column Structure") {
        val currentColW = activeSheet.columnWidthsDp[selectedCol] ?: 110f
        Text("Column $colLetter Width: ${currentColW.toInt()} dp", style = MonoLabelStyle)
        Slider(
            value = currentColW,
            onValueChange = { w -> onUpdateActiveSheet { s -> s.copy(columnWidthsDp = s.columnWidthsDp + (selectedCol to w)) } },
            valueRange = 72f..240f
        )
        val currentRowH = activeSheet.rowHeightsDp[selectedRow] ?: 36f
        Text("Row ${selectedRow + 1} Height: ${currentRowH.toInt()} dp", style = MonoLabelStyle)
        Slider(
            value = currentRowH,
            onValueChange = { h -> onUpdateActiveSheet { s -> s.copy(rowHeightsDp = s.rowHeightsDp + (selectedRow to h)) } },
            valueRange = 28f..72f
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onInsertRow, modifier = Modifier.weight(1f)) { Text("+ Row") }
            OutlinedButton(enabled = activeSheet.rowCount > 2, onClick = onDeleteRow, modifier = Modifier.weight(1f)) { Text("- Row") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onInsertCol, modifier = Modifier.weight(1f)) { Text("+ Col") }
            OutlinedButton(enabled = activeSheet.colCount > 2, onClick = onDeleteCol, modifier = Modifier.weight(1f)) { Text("- Col") }
        }
    }

    // 3. Data Management Tools (Multi-Column Sort, Remove Duplicates, Text-to-Columns, Named Ranges)
    InspectorSection("Data Tools & Named Ranges") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = { onMultiSort(selectedCol, (selectedCol + 1).takeIf { it < activeSheet.colCount }, true) },
                modifier = Modifier.weight(1f).testTag("sheet_sort_asc_btn")
            ) { Text("Sort $colLetter A→Z") }
            OutlinedButton(
                onClick = { onMultiSort(selectedCol, (selectedCol + 1).takeIf { it < activeSheet.colCount }, false) },
                modifier = Modifier.weight(1f)
            ) { Text("Sort $colLetter Z→A") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = onRemoveDuplicates,
                modifier = Modifier.weight(1f).testTag("sheet_remove_dups_btn")
            ) { Text("Remove Dups") }
            OutlinedButton(
                onClick = onCleanWhitespace,
                modifier = Modifier.weight(1f).testTag("sheet_clean_whitespace_btn")
            ) { Text("Trim Spaces") }
        }
        if (columnSummary != null) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().testTag("sheet_column_summary_card")
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        "Column $colLetter Stats (${columnSummary.columnName})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Values: ${columnSummary.nonEmptyCount} · Distinct: ${columnSummary.distinctCount} · Blanks: ${columnSummary.blankCount}",
                        style = MonoLabelStyle
                    )
                    if (columnSummary.numericCount > 0) {
                        val meanStr = columnSummary.mean?.let { "%.2f".format(it) } ?: "-"
                        val medStr = columnSummary.median?.let { "%.2f".format(it) } ?: "-"
                        val minStr = columnSummary.min?.let { "%.2f".format(it) } ?: "-"
                        val maxStr = columnSummary.max?.let { "%.2f".format(it) } ?: "-"
                        Text(
                            "Sum: ${"%.2f".format(columnSummary.sum)} · Avg: $meanStr · Med: $medStr",
                            style = MonoLabelStyle
                        )
                        Text(
                            "Min: $minStr · Max: $maxStr${columnSummary.stdDev?.let { " · SD: ${"%.2f".format(it)}" } ?: ""}",
                            style = MonoLabelStyle
                        )
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = splitDelimiter,
                onValueChange = { splitDelimiter = it.take(2) },
                label = { Text("Delim") },
                singleLine = true,
                modifier = Modifier.width(80.dp)
            )
            OutlinedButton(
                onClick = { onSplitTextToColumns(splitDelimiter.ifEmpty { "," }) },
                modifier = Modifier.weight(1f)
            ) { Text("Split Col $colLetter") }
        }

        HorizontalDivider()
        Text("Define Named Range for $rangeLabel", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = namedRangeName,
                onValueChange = { namedRangeName = it },
                label = { Text("Name (e.g. Revenue)") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                enabled = namedRangeName.trim().matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$")),
                onClick = {
                    val key = namedRangeName.trim()
                    val ref = "${activeSheet.name}!$rangeLabel"
                    onCommitWorkbook(workbook.copy(namedRanges = workbook.namedRanges + (key to ref)))
                    namedRangeName = ""
                }
            ) { Text("Add") }
        }
        workbook.namedRanges.forEach { (k, v) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$k = $v", style = MonoLabelStyle, modifier = Modifier.weight(1f))
                IconButton(
                    onClick = { onCommitWorkbook(workbook.copy(namedRanges = workbook.namedRanges - k)) },
                    modifier = Modifier.size(28.dp)
                ) { Icon(Icons.Outlined.Close, "Remove named range", Modifier.size(16.dp)) }
            }
        }
    }

    // 4. Conditional Formatting & Data Validation (Column-scoped)
    InspectorSection("Conditional Formatting & Validation (Col $colLetter)") {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(ConditionalFormatOperator.entries) { op ->
                FilterChip(
                    selected = cfOperator == op,
                    onClick = { cfOperator = op },
                    label = { Text(op.label) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = cfThreshold,
                onValueChange = { cfThreshold = it },
                label = { Text("Value") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                enabled = cfThreshold.isNotBlank(),
                onClick = {
                    val rule = ConditionalFormatRule(
                        columnIndex = selectedCol,
                        operator = cfOperator,
                        threshold = cfThreshold.trim(),
                        fillColorArgb = if (cfOperator == ConditionalFormatOperator.LESS_THAN) 0xFFFEE2E2L else 0xFFDCFCE7L,
                        textColorArgb = if (cfOperator == ConditionalFormatOperator.LESS_THAN) 0xFF991B1BL else 0xFF166534L
                    )
                    onUpdateActiveSheet { it.copy(conditionalRules = it.conditionalRules + rule) }
                }
            ) { Text("+ Rule") }
        }
        activeSheet.conditionalRules.forEach { rule ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Col ${SpreadsheetWorkbook.columnIndexToName(rule.columnIndex)} ${rule.operator.label} ${rule.threshold}",
                    style = MonoLabelStyle,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { onUpdateActiveSheet { s -> s.copy(conditionalRules = s.conditionalRules.filterNot { it.id == rule.id }) } },
                    modifier = Modifier.size(28.dp)
                ) { Icon(Icons.Outlined.Close, "Remove rule", Modifier.size(16.dp)) }
            }
        }

        HorizontalDivider()
        Text("Dropdown List Validation for Col $colLetter", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = dvDropdownCsv,
                onValueChange = { dvDropdownCsv = it },
                label = { Text("Options (comma-sep)") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                enabled = dvDropdownCsv.isNotBlank(),
                onClick = {
                    val vals = dvDropdownCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    if (vals.isNotEmpty()) {
                        val rule = DataValidationRule(
                            columnIndex = selectedCol,
                            kind = DataValidationKind.DROPDOWN_LIST,
                            allowedValues = vals
                        )
                        onUpdateActiveSheet { s ->
                            s.copy(validationRules = s.validationRules.filterNot { it.columnIndex == selectedCol } + rule)
                        }
                    }
                }
            ) { Text("Set") }
        }
    }

    // 5. Worksheet Management, Protection & Export
    InspectorSection("Worksheet & Workbook") {
        OutlinedTextField(
            value = workbook.title,
            onValueChange = { onCommitWorkbook(workbook.copy(title = it)) },
            label = { Text("Workbook Title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        InspectorToggleRow(
            label = "Freeze Header Row",
            checked = activeSheet.frozenRows > 0,
            onCheckedChange = { freeze -> onUpdateActiveSheet { it.copy(frozenRows = if (freeze) 1 else 0) } }
        )
        InspectorToggleRow(
            label = "Protect Active Sheet",
            subtitle = "Prevents accidental cell edits",
            checked = activeSheet.isProtected,
            onCheckedChange = { prot -> onUpdateActiveSheet { it.copy(isProtected = prot) } }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onDuplicateSheet, modifier = Modifier.weight(1f)) { Text("Duplicate") }
            OutlinedButton(enabled = workbook.activeSheetIndex > 0, onClick = onMoveSheetLeft) { Text("←") }
            OutlinedButton(enabled = workbook.activeSheetIndex < workbook.sheets.lastIndex, onClick = onMoveSheetRight) { Text("→") }
        }
        Text("CSV Delimiter", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(',' to "Comma", ';' to "Semi", '\t' to "Tab", '|' to "Pipe").forEach { (d, label) ->
                FilterChip(
                    selected = workbook.csvOptions.delimiter == d,
                    onClick = { onCommitWorkbook(workbook.copy(csvOptions = workbook.csvOptions.copy(delimiter = d))) },
                    label = { Text(label) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenTemplates, modifier = Modifier.weight(1f)) { Text("Templates") }
            OutlinedButton(onClick = onOpenHistory, modifier = Modifier.weight(1f)) { Text("History") }
        }
        Button(
            enabled = !busy,
            onClick = { onStageExport("xlsx") },
            modifier = Modifier.fillMaxWidth().testTag("sheet_export_xlsx_btn")
        ) { Text("Review & Export Excel (.xlsx)") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(enabled = !busy, onClick = { onStageExport("csv") }, modifier = Modifier.weight(1f).testTag("sheet_export_csv_btn")) { Text("CSV") }
            FilledTonalButton(enabled = !busy, onClick = { onStageExport("pdf") }, modifier = Modifier.weight(1f).testTag("sheet_export_pdf_btn")) { Text("PDF Report") }
        }
    }
}
