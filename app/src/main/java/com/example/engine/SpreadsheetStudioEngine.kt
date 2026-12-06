package com.example.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.example.domain.model.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class ColumnSummaryStats(
    val columnIndex: Int,
    val columnName: String,
    val nonEmptyCount: Int,
    val numericCount: Int,
    val blankCount: Int,
    val distinctCount: Int,
    val sum: Double,
    val mean: Double?,
    val median: Double?,
    val min: Double?,
    val max: Double?,
    val stdDev: Double?
)

data class DuplicateRowsReport(
    val duplicateRowIndices: List<Int>,
    val uniqueRowCount: Int,
    val scannedRowCount: Int
)

/**
 * Native offline Spreadsheet Engine for Forge Studio 2.8.
 * Supports RFC-4180 CSV/TSV import/export, native multi-sheet OOXML (.xlsx) import/export
 * with package entry preservation, 58+ formula evaluation, duplicate detection & data cleanup,
 * column summary analytics, exportable PNG chart visualizations, and multi-sheet PDF reports.
 */
class SpreadsheetStudioEngine {

    private fun secureXmlBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    }.newDocumentBuilder()

    // =========================================================================
    // LOAD (XLSX / CSV / TSV)
    // =========================================================================

    suspend fun loadWorkbook(
        file: File,
        csvOptions: CsvCodecOptions = CsvCodecOptions()
    ): Result<SpreadsheetWorkbook> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.exists() && file.isFile) { "Spreadsheet file not found: ${file.name}" }
            val loaded = when (file.extension.lowercase()) {
                "xlsx" -> parseXlsx(file)
                "tsv" -> parseCsv(file, csvOptions.copy(delimiter = '\t'))
                "csv" -> parseCsv(file, csvOptions)
                else -> error("Unsupported spreadsheet format '.${file.extension}'. Supported editable formats: XLSX, CSV, TSV.")
            }
            SpreadsheetFormulaEngine.recalculateWorkbook(loaded)
        }
    }

    fun parseCsvString(
        rawText: String,
        title: String = "Untitled",
        sourcePath: String? = null,
        options: CsvCodecOptions = CsvCodecOptions()
    ): SpreadsheetWorkbook {
        val clean = rawText.removePrefix("\uFEFF")
        val rows = parseRfc4180(clean, options.delimiter)
        val cells = mutableMapOf<String, CellData>()
        var maxCols = 6
        rows.forEachIndexed { rIdx, row ->
            if (row.size > maxCols) maxCols = row.size
            row.forEachIndexed { cIdx, value ->
                if (value.isNotEmpty()) {
                    val style = if (rIdx == 0) CellStyle(bold = true, fillColorArgb = 0xFFE8EEF5L) else CellStyle()
                    cells["$rIdx:$cIdx"] = CellData(rawInput = value, computedValue = value, style = style)
                }
            }
        }
        val sheet = WorksheetModel(
            name = title.take(28).ifBlank { "Data" },
            rowCount = maxOf(rows.size + 4, 16),
            colCount = maxOf(maxCols, 6),
            cells = cells,
            frozenRows = 1
        )
        return SpreadsheetFormulaEngine.recalculateWorkbook(
            SpreadsheetWorkbook(
                title = title,
                sourceFilePath = sourcePath,
                formatExtension = if (options.delimiter == '\t') "tsv" else "csv",
                sheets = listOf(sheet),
                csvOptions = options
            )
        )
    }

    private fun parseCsv(file: File, options: CsvCodecOptions): SpreadsheetWorkbook {
        val cs = runCatching { Charset.forName(options.charsetName) }.getOrDefault(Charsets.UTF_8)
        val raw = file.readText(cs)
        val autoDelim = if (file.extension.equals("tsv", true)) '\t' else detectDelimiter(raw, options.delimiter)
        return parseCsvString(raw, file.nameWithoutExtension, file.absolutePath, options.copy(delimiter = autoDelim))
    }

    private fun detectDelimiter(raw: String, preferred: Char): Char {
        val firstLine = raw.lineSequence().firstOrNull { it.isNotBlank() } ?: return preferred
        val candidates = listOf(',', ';', '\t', '|')
        if (firstLine.count { it == preferred } > 0) return preferred
        return candidates.maxByOrNull { c -> firstLine.count { it == c } }?.takeIf { firstLine.contains(it) } ?: preferred
    }

    private fun parseRfc4180(input: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < input.length && input[i + 1] == '"') {
                        field.append('"')
                        i += 2
                    } else {
                        inQuotes = false
                        i++
                    }
                } else {
                    field.append(ch)
                    i++
                }
            } else {
                when (ch) {
                    '"' -> { inQuotes = true; i++ }
                    delimiter -> { currentRow += field.toString(); field.clear(); i++ }
                    '\r' -> {
                        if (i + 1 < input.length && input[i + 1] == '\n') i += 2 else i++
                        currentRow += field.toString(); field.clear()
                        rows += currentRow; currentRow = mutableListOf()
                    }
                    '\n' -> {
                        i++
                        currentRow += field.toString(); field.clear()
                        rows += currentRow; currentRow = mutableListOf()
                    }
                    else -> { field.append(ch); i++ }
                }
            }
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow += field.toString()
            rows += currentRow
        }
        return rows
    }

    private fun parseXlsx(file: File): SpreadsheetWorkbook {
        val unsupported = mutableSetOf<String>()
        val preserved = mutableListOf<String>()
        val sheets = mutableListOf<WorksheetModel>()

        ZipFile(file).use { zip ->
            val wbEntry = zip.getEntry("xl/workbook.xml")
                ?: error("Invalid XLSX archive: missing xl/workbook.xml")

            val allNames = zip.entries().toList().map { it.name }
            allNames.forEach { name ->
                if (!name.endsWith("/") &&
                    name != "[Content_Types].xml" &&
                    name != "xl/workbook.xml" &&
                    name != "xl/_rels/workbook.xml.rels" &&
                    name != "xl/sharedStrings.xml" &&
                    !name.matches(Regex("xl/worksheets/sheet\\d+\\.xml"))
                ) {
                    preserved += name
                }
                when {
                    name.startsWith("xl/pivotTables/") || name.startsWith("xl/pivotCache/") -> unsupported += "PivotTables (preserved in archive)"
                    name.startsWith("xl/charts/") -> unsupported += "Native Excel charts (preserved in archive)"
                    name.endsWith(".bin") && name.contains("vbaProject") -> unsupported += "VBA macros (preserved, not executed)"
                    name.startsWith("xl/slicers/") -> unsupported += "Slicers (preserved in archive)"
                }
            }

            // Shared strings table
            val sharedStrings = mutableListOf<String>()
            zip.getEntry("xl/sharedStrings.xml")?.let { sstEntry ->
                runCatching {
                    val sstDoc = secureXmlBuilder().parse(zip.getInputStream(sstEntry))
                    val siNodes = sstDoc.getElementsByTagNameNS("*", "si")
                    for (i in 0 until siNodes.length) {
                        val si = siNodes.item(i) as? Element ?: continue
                        val tNodes = si.getElementsByTagNameNS("*", "t")
                        val sb = StringBuilder()
                        for (j in 0 until tNodes.length) sb.append(tNodes.item(j).textContent.orEmpty())
                        sharedStrings += sb.toString()
                    }
                }
            }

            // Workbook rels
            val relTargets = mutableMapOf<String, String>()
            zip.getEntry("xl/_rels/workbook.xml.rels")?.let { relEntry ->
                val relDoc = secureXmlBuilder().parse(zip.getInputStream(relEntry))
                val nodes = relDoc.getElementsByTagNameNS("*", "Relationship")
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as? Element ?: continue
                    val id = el.getAttribute("Id")
                    val target = el.getAttribute("Target")
                    if (id.isNotBlank()) relTargets[id] = target
                }
            }

            // Sheet declarations & defined names (named ranges)
            val wbDoc = secureXmlBuilder().parse(zip.getInputStream(wbEntry))
            val parsedNamedRanges = mutableMapOf<String, String>()
            val definedNodes = wbDoc.getElementsByTagNameNS("*", "definedName")
            for (i in 0 until definedNodes.length) {
                val dn = definedNodes.item(i) as? Element ?: continue
                val n = dn.getAttribute("name").trim()
                val ref = dn.textContent?.trim().orEmpty()
                if (n.isNotBlank() && ref.isNotBlank() && !n.startsWith("_xlnm.")) {
                    parsedNamedRanges[n] = ref
                }
            }
            val sheetNodes = wbDoc.getElementsByTagNameNS("*", "sheet")
            for (i in 0 until sheetNodes.length) {
                val sheetEl = sheetNodes.item(i) as? Element ?: continue
                val sheetName = sheetEl.getAttribute("name").ifBlank { "Sheet${i + 1}" }
                val rId = sheetEl.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                    .ifBlank { sheetEl.getAttribute("r:id") }
                val relTarget = relTargets[rId]?.removePrefix("/")
                val zipPath = when {
                    relTarget == null -> "xl/worksheets/sheet${i + 1}.xml"
                    relTarget.startsWith("xl/") -> relTarget
                    else -> "xl/$relTarget"
                }
                val wsEntry = zip.getEntry(zipPath) ?: continue
                sheets += parseWorksheetXml(sheetName, zip.getInputStream(wsEntry).readBytes(), sharedStrings)
            }
            return SpreadsheetWorkbook(
                title = file.nameWithoutExtension,
                sourceFilePath = file.absolutePath,
                formatExtension = "xlsx",
                sheets = sheets.ifEmpty { listOf(WorksheetModel()) },
                namedRanges = parsedNamedRanges,
                preservedZipEntryNames = preserved,
                unsupportedElements = unsupported.toList()
            )
        }
    }

    private fun parseWorksheetXml(
        sheetName: String,
        xmlBytes: ByteArray,
        sharedStrings: List<String>
    ): WorksheetModel {
        val doc = secureXmlBuilder().parse(xmlBytes.inputStream())
        val cells = mutableMapOf<String, CellData>()
        var maxRow = 15
        var maxCol = 7
        var frozenRows = 0
        var frozenCols = 0
        val colWidths = mutableMapOf<Int, Float>()
        val rowHeights = mutableMapOf<Int, Float>()
        val merged = mutableListOf<MergedCellRange>()
        val conditionalRules = mutableListOf<ConditionalFormatRule>()
        val validationRules = mutableListOf<DataValidationRule>()

        // Frozen panes
        val paneNodes = doc.getElementsByTagNameNS("*", "pane")
        if (paneNodes.length > 0) {
            val pane = paneNodes.item(0) as? Element
            frozenRows = pane?.getAttribute("ySplit")?.toFloatOrNull()?.toInt()?.coerceIn(0, 10) ?: 0
            frozenCols = pane?.getAttribute("xSplit")?.toFloatOrNull()?.toInt()?.coerceIn(0, 6) ?: 0
        }

        // Column widths
        val colNodes = doc.getElementsByTagNameNS("*", "col")
        for (i in 0 until colNodes.length) {
            val colEl = colNodes.item(i) as? Element ?: continue
            val min = (colEl.getAttribute("min").toIntOrNull() ?: 1) - 1
            val max = (colEl.getAttribute("max").toIntOrNull() ?: (min + 1)) - 1
            val wChars = colEl.getAttribute("width").toFloatOrNull() ?: continue
            val dp = (wChars * 8.5f).coerceIn(72f, 280f)
            for (c in min..minOf(max, min + 30)) colWidths[c] = dp
        }

        // Row heights
        val rowNodes = doc.getElementsByTagNameNS("*", "row")
        for (i in 0 until rowNodes.length) {
            val rowEl = rowNodes.item(i) as? Element ?: continue
            val rIdx = (rowEl.getAttribute("r").toIntOrNull() ?: continue) - 1
            val htPt = rowEl.getAttribute("ht").toFloatOrNull() ?: continue
            if (rIdx >= 0 && htPt > 0f) {
                rowHeights[rIdx] = (htPt * 1.45f).coerceIn(28f, 120f)
            }
        }

        // Merged cells
        val mergeNodes = doc.getElementsByTagNameNS("*", "mergeCell")
        for (i in 0 until mergeNodes.length) {
            val ref = (mergeNodes.item(i) as? Element)?.getAttribute("ref").orEmpty()
            val parts = ref.split(":")
            if (parts.size == 2) {
                val p1 = SpreadsheetWorkbook.parseCellRef(parts[0])
                val p2 = SpreadsheetWorkbook.parseCellRef(parts[1])
                if (p1 != null && p2 != null) {
                    merged += MergedCellRange(p1.first, p1.second, p2.first, p2.second)
                }
            }
        }

        // Conditional formatting rules
        val cfNodes = doc.getElementsByTagNameNS("*", "conditionalFormatting")
        for (i in 0 until cfNodes.length) {
            val cfEl = cfNodes.item(i) as? Element ?: continue
            val sqref = cfEl.getAttribute("sqref").trim()
            val firstRef = sqref.split(" ", ":").firstOrNull().orEmpty()
            val colIdx = SpreadsheetWorkbook.parseCellRef(firstRef)?.second ?: continue
            val ruleNodes = cfEl.getElementsByTagNameNS("*", "cfRule")
            for (j in 0 until ruleNodes.length) {
                val ruleEl = ruleNodes.item(j) as? Element ?: continue
                val ruleType = ruleEl.getAttribute("type")
                val opAttr = ruleEl.getAttribute("operator")
                val textAttr = ruleEl.getAttribute("text")
                val formulaText = ruleEl.getElementsByTagNameNS("*", "formula")
                    .let { if (it.length > 0) it.item(0).textContent?.trim().orEmpty() else "" }
                val op = when {
                    ruleType == "containsText" -> ConditionalFormatOperator.CONTAINS_TEXT
                    opAttr == "greaterThan" -> ConditionalFormatOperator.GREATER_THAN
                    opAttr == "lessThan" -> ConditionalFormatOperator.LESS_THAN
                    opAttr == "equal" -> ConditionalFormatOperator.EQUALS
                    else -> null
                } ?: continue
                val threshold = when (op) {
                    ConditionalFormatOperator.CONTAINS_TEXT -> textAttr.ifBlank { formulaText.trim('"') }
                    else -> formulaText.trim('"')
                }
                if (threshold.isNotBlank()) {
                    conditionalRules += ConditionalFormatRule(
                        columnIndex = colIdx,
                        operator = op,
                        threshold = threshold
                    )
                }
            }
        }

        // Data validation rules
        val dvNodes = doc.getElementsByTagNameNS("*", "dataValidation")
        for (i in 0 until dvNodes.length) {
            val dvEl = dvNodes.item(i) as? Element ?: continue
            val sqref = dvEl.getAttribute("sqref").trim()
            val firstRef = sqref.split(" ", ":").firstOrNull().orEmpty()
            val colIdx = SpreadsheetWorkbook.parseCellRef(firstRef)?.second ?: continue
            val dvType = dvEl.getAttribute("type")
            val f1 = dvEl.getElementsByTagNameNS("*", "formula1")
                .let { if (it.length > 0) it.item(0).textContent?.trim().orEmpty() else "" }
            val f2 = dvEl.getElementsByTagNameNS("*", "formula2")
                .let { if (it.length > 0) it.item(0).textContent?.trim().orEmpty() else "" }
            when (dvType) {
                "list" -> {
                    val values = f1.trim().removePrefix("\"").removeSuffix("\"")
                        .split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    if (values.isNotEmpty()) {
                        validationRules += DataValidationRule(
                            columnIndex = colIdx,
                            kind = DataValidationKind.DROPDOWN_LIST,
                            allowedValues = values
                        )
                    }
                }
                "decimal", "whole" -> {
                    val op = dvEl.getAttribute("operator")
                    val minV = if (op == "lessThanOrEqual") null else f1.toDoubleOrNull()
                    val maxV = when (op) {
                        "between" -> f2.toDoubleOrNull()
                        "lessThanOrEqual" -> f1.toDoubleOrNull()
                        else -> null
                    }
                    if (minV != null || maxV != null) {
                        validationRules += DataValidationRule(
                            columnIndex = colIdx,
                            kind = DataValidationKind.NUMERIC_RANGE,
                            minNumber = minV,
                            maxNumber = maxV
                        )
                    }
                }
            }
        }

        // Cells
        val cNodes = doc.getElementsByTagNameNS("*", "c")
        for (i in 0 until cNodes.length) {
            val cEl = cNodes.item(i) as? Element ?: continue
            val ref = cEl.getAttribute("r")
            val coord = SpreadsheetWorkbook.parseCellRef(ref) ?: continue
            val (r, c) = coord
            if (r + 1 > maxRow) maxRow = r + 1
            if (c + 1 > maxCol) maxCol = c + 1

            val type = cEl.getAttribute("t")
            val styleIdx = cEl.getAttribute("s").toIntOrNull() ?: 0
            val fText = cEl.getElementsByTagNameNS("*", "f").let { if (it.length > 0) it.item(0).textContent?.trim() else null }
            val vText = cEl.getElementsByTagNameNS("*", "v").let { if (it.length > 0) it.item(0).textContent else null }

            val resolvedText = when (type) {
                "s" -> vText?.toIntOrNull()?.let { sharedStrings.getOrNull(it) }.orEmpty()
                "inlineStr" -> {
                    val isNodes = cEl.getElementsByTagNameNS("*", "t")
                    buildString { for (j in 0 until isNodes.length) append(isNodes.item(j).textContent.orEmpty()) }
                }
                "b" -> if (vText == "1") "TRUE" else "FALSE"
                else -> vText.orEmpty()
            }

            val rawInput = if (!fText.isNullOrBlank()) "=$fText" else resolvedText
            if (rawInput.isNotEmpty()) {
                val style = when (styleIdx) {
                    1 -> CellStyle(bold = true, fillColorArgb = 0xFFE8EEF5L)
                    2 -> CellStyle(bold = true)
                    3 -> CellStyle(align = CellAlign.RIGHT, numberFormat = CellNumberFormat.CURRENCY)
                    4 -> CellStyle(align = CellAlign.RIGHT, numberFormat = CellNumberFormat.PERCENT)
                    5 -> CellStyle(numberFormat = CellNumberFormat.DATE_ISO)
                    6 -> CellStyle(borderEnabled = true)
                    7 -> CellStyle(numberFormat = CellNumberFormat.DATE_US)
                    8 -> CellStyle(align = CellAlign.RIGHT, numberFormat = CellNumberFormat.DECIMAL_2)
                    9 -> CellStyle(align = CellAlign.RIGHT, numberFormat = CellNumberFormat.INTEGER)
                    10 -> CellStyle(italic = true)
                    else -> CellStyle()
                }
                cells["$r:$c"] = CellData(
                    rawInput = rawInput,
                    computedValue = resolvedText,
                    numericValue = resolvedText.toDoubleOrNull(),
                    style = style
                )
            }
        }
        val isProtected = doc.getElementsByTagNameNS("*", "sheetProtection").length > 0

        return WorksheetModel(
            name = sheetName,
            rowCount = maxRow + 4,
            colCount = maxCol + 2,
            cells = cells,
            columnWidthsDp = colWidths,
            rowHeightsDp = rowHeights,
            frozenRows = frozenRows,
            frozenCols = frozenCols,
            isProtected = isProtected,
            mergedRanges = merged,
            conditionalRules = conditionalRules,
            validationRules = validationRules
        )
    }

    // =========================================================================
    // EXPORT (CSV / TSV / XLSX / PDF)
    // =========================================================================

    suspend fun exportToCsv(
        workbook: SpreadsheetWorkbook,
        outFile: File,
        sheetIndex: Int = workbook.activeSheetIndex,
        options: CsvCodecOptions = workbook.csvOptions
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val recalc = SpreadsheetFormulaEngine.recalculateWorkbook(workbook)
            val sheet = recalc.sheets.getOrElse(sheetIndex.coerceIn(0, recalc.sheets.lastIndex)) { recalc.activeSheet }
            val (usedRows, usedCols) = sheet.usedBounds()
            val delim = options.delimiter
            val sb = StringBuilder()
            if (options.includeUtf8Bom) sb.append('\uFEFF')

            for (r in 0 until usedRows) {
                for (c in 0 until usedCols) {
                    if (c > 0) sb.append(delim)
                    val value = sheet.cellAt(r, c).let { cell ->
                        if (cell.isFormula) cell.computedValue else cell.rawInput
                    }
                    val needsQuote = value.contains(delim) || value.contains('"') || value.contains('\n') || value.contains('\r')
                    if (needsQuote) {
                        sb.append('"').append(value.replace("\"", "\"\"")).append('"')
                    } else {
                        sb.append(value)
                    }
                }
                sb.append("\r\n")
            }
            outFile.parentFile?.mkdirs()
            val cs = runCatching { Charset.forName(options.charsetName) }.getOrDefault(Charsets.UTF_8)
            outFile.writeText(sb.toString(), cs)
            outFile
        }
    }

    suspend fun exportToXlsx(workbook: SpreadsheetWorkbook, outFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val recalc = SpreadsheetFormulaEngine.recalculateWorkbook(workbook)
            outFile.parentFile?.mkdirs()

            val sharedStrings = mutableListOf<String>()
            val sstIndex = mutableMapOf<String, Int>()
            fun internString(s: String): Int = sstIndex.getOrPut(s) {
                sharedStrings.add(s)
                sharedStrings.lastIndex
            }

            val sheetXmls = recalc.sheets.mapIndexed { idx, sheet ->
                "xl/worksheets/sheet${idx + 1}.xml" to buildWorksheetXml(sheet, ::internString)
            }

            val workbookXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""")
                recalc.sheets.forEachIndexed { idx, sheet ->
                    append("""<sheet name="${xmlEsc(sheet.name.take(31).ifBlank { "Sheet${idx + 1}" })}" sheetId="${idx + 1}" r:id="rId${idx + 1}"/>""")
                }
                append("</sheets>")
                if (recalc.namedRanges.isNotEmpty()) {
                    append("<definedNames>")
                    recalc.namedRanges.forEach { (name, ref) ->
                        append("""<definedName name="${xmlEsc(name)}">${xmlEsc(ref)}</definedName>""")
                    }
                    append("</definedNames>")
                }
                append("</workbook>")
            }

            val wbRelsXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                recalc.sheets.forEachIndexed { idx, _ ->
                    append("""<Relationship Id="rId${idx + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${idx + 1}.xml"/>""")
                }
                append("""<Relationship Id="rId${recalc.sheets.size + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
                append("""<Relationship Id="rId${recalc.sheets.size + 2}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>""")
                append("</Relationships>")
            }

            val sstXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${sharedStrings.size}" uniqueCount="${sharedStrings.size}">""")
                sharedStrings.forEach { s ->
                    append("""<si><t xml:space="preserve">${xmlEsc(s)}</t></si>""")
                }
                append("</sst>")
            }

            val stylesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<numFmts count="3">
  <numFmt numFmtId="164" formatCode="$#,##0.00"/>
  <numFmt numFmtId="165" formatCode="yyyy-mm-dd"/>
  <numFmt numFmtId="166" formatCode="mm/dd/yyyy"/>
</numFmts>
<fonts count="3">
  <font><sz val="11"/><name val="Calibri"/></font>
  <font><b/><sz val="11"/><name val="Calibri"/></font>
  <font><i/><sz val="11"/><name val="Calibri"/></font>
</fonts>
<fills count="3">
  <fill><patternFill patternType="none"/></fill>
  <fill><patternFill patternType="gray125"/></fill>
  <fill><patternFill patternType="solid"><fgColor rgb="FFE8EEF5"/><bgColor indexed="64"/></patternFill></fill>
</fills>
<borders count="2">
  <border><left/><right/><top/><bottom/><diagonal/></border>
  <border><left style="thin"/><right style="thin"/><top style="thin"/><bottom style="thin"/><diagonal/></border>
</borders>
<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
<cellXfs count="11">
  <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
  <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/>
  <xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>
  <xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
  <xf numFmtId="10" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
  <xf numFmtId="165" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
  <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1"/>
  <xf numFmtId="166" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
  <xf numFmtId="2" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
  <xf numFmtId="1" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
  <xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1"/>
</cellXfs>
<dxfs count="1">
  <dxf><font><color rgb="FF166534"/></font><fill><patternFill><bgColor rgb="FFDCFCE7"/></patternFill></fill></dxf>
</dxfs>
</styleSheet>"""

            val rootRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

            val contentTypesXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
                append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
                append("""<Default Extension="xml" ContentType="application/xml"/>""")
                append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
                recalc.sheets.indices.forEach { idx ->
                    append("""<Override PartName="/xl/worksheets/sheet${idx + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
                }
                append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
                append("""<Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>""")
                append("</Types>")
            }

            val sourceZip = recalc.sourceFilePath?.let { File(it) }?.takeIf {
                it.exists() && it.extension.equals("xlsx", ignoreCase = true)
            }

            val written = mutableSetOf<String>()
            ZipOutputStream(FileOutputStream(outFile)).use { zos ->
                fun writeEntry(name: String, bytes: ByteArray) {
                    if (!written.add(name)) return
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(bytes)
                    zos.closeEntry()
                }

                // Preserve untouched entries from original XLSX (charts, themes, drawings, customXml, etc.)
                if (sourceZip != null) {
                    runCatching {
                        ZipFile(sourceZip).use { zf ->
                            zf.entries().toList().forEach { e ->
                                if (!e.isDirectory &&
                                    e.name != "[Content_Types].xml" &&
                                    e.name != "_rels/.rels" &&
                                    e.name != "xl/workbook.xml" &&
                                    e.name != "xl/_rels/workbook.xml.rels" &&
                                    e.name != "xl/sharedStrings.xml" &&
                                    e.name != "xl/styles.xml" &&
                                    !e.name.matches(Regex("xl/worksheets/sheet\\d+\\.xml"))
                                ) {
                                    writeEntry(e.name, zf.getInputStream(e).readBytes())
                                }
                            }
                        }
                    }
                }

                writeEntry("[Content_Types].xml", contentTypesXml.toByteArray(Charsets.UTF_8))
                writeEntry("_rels/.rels", rootRelsXml.toByteArray(Charsets.UTF_8))
                writeEntry("xl/workbook.xml", workbookXml.toByteArray(Charsets.UTF_8))
                writeEntry("xl/_rels/workbook.xml.rels", wbRelsXml.toByteArray(Charsets.UTF_8))
                writeEntry("xl/styles.xml", stylesXml.toByteArray(Charsets.UTF_8))
                writeEntry("xl/sharedStrings.xml", sstXml.toByteArray(Charsets.UTF_8))
                sheetXmls.forEach { (path, xml) ->
                    writeEntry(path, xml.toByteArray(Charsets.UTF_8))
                }
            }
            outFile
        }
    }

    private fun buildWorksheetXml(sheet: WorksheetModel, internString: (String) -> Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
        if (sheet.frozenRows > 0 || sheet.frozenCols > 0) {
            val topLeft = SpreadsheetWorkbook.cellRef(sheet.frozenRows, sheet.frozenCols)
            append("""<sheetViews><sheetView tabSelected="1" workbookViewId="0">""")
            append("""<pane xSplit="${sheet.frozenCols}" ySplit="${sheet.frozenRows}" topLeftCell="$topLeft" activePane="bottomLeft" state="frozen"/>""")
            append("</sheetView></sheetViews>")
        }
        if (sheet.columnWidthsDp.isNotEmpty()) {
            append("<cols>")
            sheet.columnWidthsDp.entries.sortedBy { it.key }.forEach { (cIdx, dp) ->
                val chars = (dp / 8.5f).coerceIn(8f, 45f)
                append("""<col min="${cIdx + 1}" max="${cIdx + 1}" width="${"%.2f".format(chars)}" customWidth="1"/>""")
            }
            append("</cols>")
        }
        append("<sheetData>")
        val groupedByRow = sheet.cells.entries
            .mapNotNull { (k, cell) ->
                if (cell.rawInput.isEmpty()) return@mapNotNull null
                val parts = k.split(":")
                val r = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
                val c = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
                Triple(r, c, cell)
            }
            .groupBy { it.first }
            .toSortedMap()

        val allRowIndices = (groupedByRow.keys + sheet.rowHeightsDp.keys).toSortedSet()
        allRowIndices.forEach { rIdx ->
            val rowCells = groupedByRow[rIdx].orEmpty()
            val htDp = sheet.rowHeightsDp[rIdx]
            val htAttr = if (htDp != null) """ ht="${"%.1f".format((htDp / 1.45f).coerceIn(14f, 96f))}" customHeight="1"""" else ""
            append("""<row r="${rIdx + 1}"$htAttr>""")
            rowCells.sortedBy { it.second }.forEach { (_, cIdx, cell) ->
                val ref = SpreadsheetWorkbook.cellRef(rIdx, cIdx)
                val styleIdx = when {
                    cell.style.bold && cell.style.fillColorArgb != null -> 1
                    cell.style.bold -> 2
                    cell.style.numberFormat == CellNumberFormat.CURRENCY -> 3
                    cell.style.numberFormat == CellNumberFormat.PERCENT -> 4
                    cell.style.numberFormat == CellNumberFormat.DATE_ISO -> 5
                    cell.style.numberFormat == CellNumberFormat.DATE_US -> 7
                    cell.style.numberFormat == CellNumberFormat.DECIMAL_2 -> 8
                    cell.style.numberFormat == CellNumberFormat.INTEGER -> 9
                    cell.style.italic -> 10
                    cell.style.borderEnabled -> 6
                    else -> 0
                }
                val sAttr = if (styleIdx > 0) """ s="$styleIdx"""" else ""
                if (cell.isFormula) {
                    val expr = cell.rawInput.trimStart().drop(1)
                    val numVal = cell.numericValue
                    if (numVal != null) {
                        append("""<c r="$ref"$sAttr><f>${xmlEsc(expr)}</f><v>$numVal</v></c>""")
                    } else {
                        append("""<c r="$ref" t="str"$sAttr><f>${xmlEsc(expr)}</f><v>${xmlEsc(cell.computedValue)}</v></c>""")
                    }
                } else {
                    val numVal = cell.rawInput.trim().toDoubleOrNull()
                    if (numVal != null) {
                        append("""<c r="$ref"$sAttr><v>$numVal</v></c>""")
                    } else {
                        val sIdx = internString(cell.rawInput)
                        append("""<c r="$ref" t="s"$sAttr><v>$sIdx</v></c>""")
                    }
                }
            }
            append("</row>")
        }
        append("</sheetData>")
        if (sheet.isProtected) {
            append("""<sheetProtection sheet="1" objects="1" scenarios="1"/>""")
        }
        if (sheet.mergedRanges.isNotEmpty()) {
            append("""<mergeCells count="${sheet.mergedRanges.size}">""")
            sheet.mergedRanges.forEach { m ->
                val r1 = SpreadsheetWorkbook.cellRef(m.startRow, m.startCol)
                val r2 = SpreadsheetWorkbook.cellRef(m.endRow, m.endCol)
                append("""<mergeCell ref="$r1:$r2"/>""")
            }
            append("</mergeCells>")
        }
        val maxRuleRow = maxOf(sheet.rowCount, 100)
        sheet.conditionalRules.forEachIndexed { idx, rule ->
            val colName = SpreadsheetWorkbook.columnIndexToName(rule.columnIndex)
            val sqref = "${colName}2:${colName}$maxRuleRow"
            val prio = idx + 1
            append("""<conditionalFormatting sqref="$sqref">""")
            when (rule.operator) {
                ConditionalFormatOperator.CONTAINS_TEXT -> {
                    append("""<cfRule type="containsText" dxfId="0" priority="$prio" operator="containsText" text="${xmlEsc(rule.threshold)}">""")
                    append("""<formula>NOT(ISERROR(SEARCH("${xmlEsc(rule.threshold)}",${colName}2)))</formula></cfRule>""")
                }
                else -> {
                    val op = when (rule.operator) {
                        ConditionalFormatOperator.GREATER_THAN -> "greaterThan"
                        ConditionalFormatOperator.LESS_THAN -> "lessThan"
                        ConditionalFormatOperator.EQUALS -> "equal"
                        ConditionalFormatOperator.CONTAINS_TEXT -> "containsText"
                    }
                    val formulaVal = if (rule.threshold.toDoubleOrNull() != null) rule.threshold else "\"${xmlEsc(rule.threshold)}\""
                    append("""<cfRule type="cellIs" dxfId="0" priority="$prio" operator="$op"><formula>$formulaVal</formula></cfRule>""")
                }
            }
            append("</conditionalFormatting>")
        }
        if (sheet.validationRules.isNotEmpty()) {
            append("""<dataValidations count="${sheet.validationRules.size}">""")
            sheet.validationRules.forEach { rule ->
                val colName = SpreadsheetWorkbook.columnIndexToName(rule.columnIndex)
                val sqref = "${colName}2:${colName}$maxRuleRow"
                when (rule.kind) {
                    DataValidationKind.DROPDOWN_LIST -> {
                        val csv = rule.allowedValues.joinToString(",")
                        append("""<dataValidation type="list" allowBlank="1" showDropDown="0" sqref="$sqref"><formula1>"${xmlEsc(csv)}"</formula1></dataValidation>""")
                    }
                    DataValidationKind.NUMERIC_RANGE -> {
                        val min = rule.minNumber
                        val max = rule.maxNumber
                        when {
                            min != null && max != null ->
                                append("""<dataValidation type="decimal" operator="between" allowBlank="1" sqref="$sqref"><formula1>$min</formula1><formula2>$max</formula2></dataValidation>""")
                            min != null ->
                                append("""<dataValidation type="decimal" operator="greaterThanOrEqual" allowBlank="1" sqref="$sqref"><formula1>$min</formula1></dataValidation>""")
                            max != null ->
                                append("""<dataValidation type="decimal" operator="lessThanOrEqual" allowBlank="1" sqref="$sqref"><formula1>$max</formula1></dataValidation>""")
                        }
                    }
                }
            }
            append("</dataValidations>")
        }
        append("</worksheet>")
    }

    // =========================================================================
    // FORGE STUDIO 2.2 DATA MANAGEMENT & SHEET OPERATIONS
    // =========================================================================

    fun sortSheetMultiColumn(sheet: WorksheetModel, criteria: List<SortCriterion>): WorksheetModel {
        if (criteria.isEmpty()) return sheet
        val headerRows = sheet.frozenRows.coerceAtLeast(1)
        val (usedRows, _) = sheet.usedBounds()
        if (usedRows <= headerRows + 1) return sheet
        val dataRowIndices = (headerRows until usedRows).toList()
        val sortedIndices = dataRowIndices.sortedWith { r1, r2 ->
            var cmp = 0
            for (crit in criteria) {
                val c1 = sheet.cellAt(r1, crit.columnIndex)
                val c2 = sheet.cellAt(r2, crit.columnIndex)
                val n1 = c1.numericValue ?: c1.rawInput.trim().toDoubleOrNull()
                val n2 = c2.numericValue ?: c2.rawInput.trim().toDoubleOrNull()
                val rawCmp = if (n1 != null && n2 != null) n1.compareTo(n2)
                else c1.displayText.compareTo(c2.displayText, ignoreCase = true)
                if (rawCmp != 0) {
                    cmp = if (crit.ascending) rawCmp else -rawCmp
                    break
                }
            }
            cmp
        }
        val nextCells = mutableMapOf<String, CellData>()
        sheet.cells.forEach { (k, v) ->
            val r = k.substringBefore(":").toIntOrNull() ?: return@forEach
            if (r < headerRows || r >= usedRows) nextCells[k] = v
        }
        sortedIndices.forEachIndexed { offset, oldRow ->
            val targetRow = headerRows + offset
            for (c in 0 until sheet.colCount) {
                sheet.cells["$oldRow:$c"]?.let { nextCells["$targetRow:$c"] = it }
            }
        }
        return sheet.copy(cells = nextCells)
    }

    fun removeDuplicateRows(sheet: WorksheetModel, keyColumns: List<Int> = emptyList()): Pair<WorksheetModel, Int> {
        val headerRows = sheet.frozenRows.coerceAtLeast(1)
        val (usedRows, usedCols) = sheet.usedBounds()
        if (usedRows <= headerRows) return sheet to 0
        val colsToCheck = keyColumns.ifEmpty { (0 until usedCols).toList() }
        val seen = mutableSetOf<List<String>>()
        val keptRows = mutableListOf<Int>()
        var removed = 0
        for (r in headerRows until usedRows) {
            val sig = colsToCheck.map { c -> sheet.cellAt(r, c).displayText.trim().lowercase() }
            if (sig.all { it.isEmpty() } || seen.add(sig)) {
                keptRows += r
            } else {
                removed++
            }
        }
        if (removed == 0) return sheet to 0
        val nextCells = mutableMapOf<String, CellData>()
        sheet.cells.forEach { (k, v) ->
            val r = k.substringBefore(":").toIntOrNull() ?: return@forEach
            if (r < headerRows || r >= usedRows) nextCells[k] = v
        }
        keptRows.forEachIndexed { offset, oldRow ->
            val targetRow = headerRows + offset
            for (c in 0 until sheet.colCount) {
                sheet.cells["$oldRow:$c"]?.let { nextCells["$targetRow:$c"] = it }
            }
        }
        return sheet.copy(cells = nextCells) to removed
    }

    fun splitTextToColumns(sheet: WorksheetModel, colIndex: Int, delimiter: String = ","): WorksheetModel {
        if (delimiter.isEmpty()) return sheet
        val (usedRows, _) = sheet.usedBounds()
        val nextCells = sheet.cells.toMutableMap()
        var maxCol = sheet.colCount
        for (r in 0 until usedRows) {
            val cell = sheet.cellAt(r, colIndex)
            if (cell.isFormula || !cell.rawInput.contains(delimiter)) continue
            val parts = cell.rawInput.split(delimiter).map { it.trim() }
            parts.forEachIndexed { idx, piece ->
                val targetCol = colIndex + idx
                if (targetCol + 1 > maxCol) maxCol = targetCol + 1
                nextCells["$r:$targetCol"] = CellData(
                    rawInput = piece,
                    computedValue = piece,
                    numericValue = piece.toDoubleOrNull(),
                    style = if (idx == 0) cell.style else CellStyle()
                )
            }
        }
        return sheet.copy(colCount = maxCol, cells = nextCells)
    }

    fun duplicateSheet(workbook: SpreadsheetWorkbook, sheetIndex: Int): SpreadsheetWorkbook {
        val src = workbook.sheets.getOrNull(sheetIndex) ?: return workbook
        val copyName = "${src.name.take(25)} Copy"
        val duplicated = src.copy(
            id = "sh_${java.util.UUID.randomUUID().toString().take(8)}",
            name = copyName
        )
        val nextSheets = workbook.sheets.toMutableList().apply { add(sheetIndex + 1, duplicated) }
        return workbook.copy(sheets = nextSheets, activeSheetIndex = sheetIndex + 1)
    }

    fun moveSheet(workbook: SpreadsheetWorkbook, fromIndex: Int, toIndex: Int): SpreadsheetWorkbook {
        if (fromIndex !in workbook.sheets.indices || toIndex !in workbook.sheets.indices || fromIndex == toIndex) return workbook
        val list = workbook.sheets.toMutableList()
        val item = list.removeAt(fromIndex)
        list.add(toIndex, item)
        return workbook.copy(sheets = list, activeSheetIndex = toIndex)
    }

    // =========================================================================
    // DATA ANALYSIS, DUPLICATE DETECTION & CLEANUP (Forge Studio 2.8)
    // =========================================================================

    fun computeColumnSummary(sheet: WorksheetModel, colIndex: Int, skipHeaderRow: Boolean = true): ColumnSummaryStats {
        val (usedRows, _) = sheet.usedBounds()
        val startRow = if (skipHeaderRow && usedRows > 1) 1 else 0
        val nums = mutableListOf<Double>()
        val distinct = mutableSetOf<String>()
        var nonEmpty = 0
        var blanks = 0
        for (r in startRow until usedRows) {
            val cell = sheet.cellAt(r, colIndex)
            val txt = cell.displayText.trim()
            if (txt.isEmpty()) {
                blanks++
            } else {
                nonEmpty++
                distinct += txt.lowercase()
                val num = cell.numericValue ?: txt.replace("$", "").replace(",", "").toDoubleOrNull()
                if (num != null) nums += num
            }
        }
        val sorted = nums.sorted()
        val mean = if (sorted.isNotEmpty()) sorted.average() else null
        val median = when {
            sorted.isEmpty() -> null
            sorted.size % 2 == 1 -> sorted[sorted.size / 2]
            else -> (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        }
        val stdDev = if (sorted.size >= 2 && mean != null) {
            sqrt(sorted.sumOf { (it - mean) * (it - mean) } / (sorted.size - 1))
        } else null
        val headerLabel = sheet.cellAt(0, colIndex).displayText.ifBlank { SpreadsheetWorkbook.columnIndexToName(colIndex) }
        return ColumnSummaryStats(
            columnIndex = colIndex,
            columnName = headerLabel,
            nonEmptyCount = nonEmpty,
            numericCount = sorted.size,
            blankCount = blanks,
            distinctCount = distinct.size,
            sum = sorted.sum(),
            mean = mean,
            median = median,
            min = sorted.firstOrNull(),
            max = sorted.lastOrNull(),
            stdDev = stdDev
        )
    }

    fun findDuplicateRows(sheet: WorksheetModel, headerRow: Boolean = true): DuplicateRowsReport {
        val (usedRows, usedCols) = sheet.usedBounds()
        val startRow = if (headerRow && usedRows > 1) 1 else 0
        val seen = mutableSetOf<String>()
        val duplicates = mutableListOf<Int>()
        var scanned = 0
        for (r in startRow until usedRows) {
            val rowValues = (0 until usedCols).map { c -> sheet.cellAt(r, c).displayText.trim() }
            if (rowValues.all { it.isEmpty() }) continue
            scanned++
            val signature = rowValues.joinToString("\u001F") { it.lowercase() }
            if (!seen.add(signature)) {
                duplicates += r
            }
        }
        return DuplicateRowsReport(
            duplicateRowIndices = duplicates,
            uniqueRowCount = seen.size,
            scannedRowCount = scanned
        )
    }

    fun removeExactDuplicateRows(sheet: WorksheetModel, headerRow: Boolean = true): Pair<WorksheetModel, Int> {
        val report = findDuplicateRows(sheet, headerRow)
        if (report.duplicateRowIndices.isEmpty()) return sheet to 0
        val toRemove = report.duplicateRowIndices.toSet()
        val (usedRows, usedCols) = sheet.usedBounds()
        val nextCells = mutableMapOf<String, CellData>()
        var destRow = 0
        for (r in 0 until usedRows) {
            if (r in toRemove) continue
            for (c in 0 until usedCols) {
                val cell = sheet.cells["$r:$c"] ?: continue
                nextCells["$destRow:$c"] = cell
            }
            destRow++
        }
        return sheet.copy(
            rowCount = maxOf(destRow + 4, 16),
            cells = nextCells
        ) to toRemove.size
    }

    fun cleanSheetWhitespace(sheet: WorksheetModel): Pair<WorksheetModel, Int> {
        var cleanedCount = 0
        val nextCells = sheet.cells.mapValues { (_, cell) ->
            if (cell.isFormula || cell.rawInput.isEmpty()) {
                cell
            } else {
                val trimmed = cell.rawInput.trim().replace(Regex("\\s{2,}"), " ")
                if (trimmed != cell.rawInput) {
                    cleanedCount++
                    cell.copy(rawInput = trimmed, computedValue = trimmed)
                } else cell
            }
        }
        return sheet.copy(cells = nextCells) to cleanedCount
    }

    // =========================================================================
    // HIGH-RESOLUTION EXPORTABLE CHART VISUALIZATION (Forge Studio 2.8)
    // =========================================================================

    fun renderChartToBitmap(
        sheet: WorksheetModel,
        spec: SpreadsheetChartSpec,
        widthPx: Int = 1280,
        heightPx: Int = 720
    ): Bitmap {
        val bmp = Bitmap.createBitmap(widthPx.coerceIn(480, 2400), heightPx.coerceIn(320, 1600), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        val entries = mutableListOf<Pair<String, Double>>()
        for (r in spec.startRow..spec.endRow) {
            val label = sheet.cellAt(r, spec.labelColumn).displayText.ifBlank { "Row ${r + 1}" }
            val vCell = sheet.cellAt(r, spec.valueColumn)
            val value = vCell.numericValue ?: vCell.displayText.replace("$", "").replace(",", "").toDoubleOrNull()
            if (value != null) entries += label to value
        }

        val palette = intArrayOf(
            0xFF2563EB.toInt(),
            0xFF10B981.toInt(),
            0xFFF59E0B.toInt(),
            0xFFEC4899.toInt(),
            0xFF8B5CF6.toInt(),
            0xFF06B6D4.toInt(),
            0xFFEF4444.toInt()
        )
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF0F172A.toInt()
            textSize = heightPx * 0.048f
            isFakeBoldText = true
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF64748B.toInt()
            textSize = heightPx * 0.025f
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF334155.toInt()
            textSize = heightPx * 0.024f
        }
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFE2E8F0.toInt()
            strokeWidth = 2f
        }
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF94A3B8.toInt()
            strokeWidth = 3f
        }

        val padL = widthPx * 0.10f
        val padR = widthPx * 0.06f
        val padT = heightPx * 0.17f
        val padB = heightPx * 0.16f
        val chartW = widthPx - padL - padR
        val chartH = heightPx - padT - padB

        canvas.drawText(spec.title.ifBlank { "${sheet.name} Chart" }, padL, heightPx * 0.08f, titlePaint)
        canvas.drawText("${spec.type.label} Chart · ${sheet.name} (${entries.size} data points)", padL, heightPx * 0.125f, subtitlePaint)

        if (entries.isEmpty()) {
            canvas.drawText("No numeric data in selected chart range.", padL, padT + chartH * 0.5f, labelPaint)
            return bmp
        }

        if (spec.type == SpreadsheetChartType.PIE) {
            val total = entries.sumOf { max(0.0, it.second) }.coerceAtLeast(1e-6)
            val diameter = min(chartW * 0.52f, chartH * 0.92f)
            val cx = padL + diameter * 0.55f
            val cy = padT + chartH * 0.5f
            val oval = RectF(cx - diameter / 2f, cy - diameter / 2f, cx + diameter / 2f, cy + diameter / 2f)
            var startAngle = -90f
            val slicePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val legendX = oval.right + widthPx * 0.06f
            var legendY = padT + 24f

            entries.forEachIndexed { idx, (lbl, v) ->
                val safeV = max(0.0, v)
                val sweep = ((safeV / total) * 360.0).toFloat()
                slicePaint.color = palette[idx % palette.size]
                canvas.drawArc(oval, startAngle, sweep, true, slicePaint)
                startAngle += sweep

                if (legendY < heightPx - padB) {
                    canvas.drawRect(legendX, legendY - 18f, legendX + 20f, legendY + 2f, slicePaint)
                    val pct = (safeV / total * 100.0)
                    canvas.drawText("${lbl.take(22)} · %.1f%% (%.1f)".format(pct, v), legendX + 30f, legendY, labelPaint)
                    legendY += heightPx * 0.052f
                }
            }
            return bmp
        }

        val maxVal = max(entries.maxOf { it.second }, 1.0)
        val minVal = min(entries.minOf { it.second }, 0.0)
        val span = (maxVal - minVal).coerceAtLeast(1e-6)

        // Horizontal gridlines & Y ticks
        for (i in 0..4) {
            val frac = i / 4f
            val y = padT + chartH * (1f - frac)
            canvas.drawLine(padL, y, padL + chartW, y, gridPaint)
            val tickVal = minVal + span * frac
            canvas.drawText("%.1f".format(tickVal), widthPx * 0.02f, y + 6f, labelPaint)
        }
        canvas.drawLine(padL, padT, padL, padT + chartH, axisPaint)
        canvas.drawLine(padL, padT + chartH, padL + chartW, padT + chartH, axisPaint)

        val stepX = chartW / entries.size.coerceAtLeast(1)
        val points = entries.mapIndexed { idx, (_, v) ->
            val x = padL + stepX * idx + stepX * 0.5f
            val y = padT + chartH - (((v - minVal) / span) * chartH).toFloat()
            x to y
        }

        when (spec.type) {
            SpreadsheetChartType.BAR -> {
                val barW = (stepX * 0.58f).coerceAtMost(96f)
                val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                val zeroY = padT + chartH - (((0.0 - minVal) / span) * chartH).toFloat()
                entries.forEachIndexed { idx, (_, v) ->
                    val (cx, topY) = points[idx]
                    barPaint.color = palette[idx % palette.size]
                    val rect = RectF(cx - barW / 2f, min(topY, zeroY), cx + barW / 2f, max(topY, zeroY))
                    canvas.drawRoundRect(rect, 8f, 8f, barPaint)
                    canvas.drawText("%.1f".format(v), cx - barW * 0.35f, min(topY, zeroY) - 10f, labelPaint)
                }
            }
            SpreadsheetChartType.LINE, SpreadsheetChartType.AREA -> {
                val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = palette[0]
                    style = Paint.Style.STROKE
                    strokeWidth = 6f
                }
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = palette[0]
                    style = Paint.Style.FILL
                }
                val path = Path()
                points.forEachIndexed { idx, (x, y) ->
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                if (spec.type == SpreadsheetChartType.AREA && points.isNotEmpty()) {
                    val areaPath = Path(path).apply {
                        lineTo(points.last().first, padT + chartH)
                        lineTo(points.first().first, padT + chartH)
                        close()
                    }
                    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0x332563EB
                        style = Paint.Style.FILL
                    }
                    canvas.drawPath(areaPath, fillPaint)
                }
                canvas.drawPath(path, linePaint)
                points.forEachIndexed { idx, (x, y) ->
                    canvas.drawCircle(x, y, 8f, dotPaint)
                    canvas.drawText("%.1f".format(entries[idx].second), x - 18f, y - 14f, labelPaint)
                }
            }
            SpreadsheetChartType.SCATTER -> {
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                points.forEachIndexed { idx, (x, y) ->
                    dotPaint.color = palette[idx % palette.size]
                    canvas.drawCircle(x, y, 12f, dotPaint)
                }
            }
            else -> Unit
        }

        // X labels
        entries.forEachIndexed { idx, (lbl, _) ->
            val x = points[idx].first
            canvas.drawText(lbl.take(12), (x - stepX * 0.32f).coerceAtLeast(padL), padT + chartH + heightPx * 0.055f, labelPaint)
        }
        return bmp
    }

    suspend fun exportChartToPng(
        sheet: WorksheetModel,
        spec: SpreadsheetChartSpec,
        outFile: File,
        widthPx: Int = 1280,
        heightPx: Int = 720
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.mkdirs()
            val bmp = renderChartToBitmap(sheet, spec, widthPx, heightPx)
            try {
                FileOutputStream(outFile).use { out ->
                    require(bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG compression failed." }
                }
            } finally {
                bmp.recycle()
            }
            outFile
        }
    }

    suspend fun exportToPdf(workbook: SpreadsheetWorkbook, outFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val recalc = SpreadsheetFormulaEngine.recalculateWorkbook(workbook)
            outFile.parentFile?.mkdirs()
            val landscape = PDRectangle(PDRectangle.LETTER.height, PDRectangle.LETTER.width)
            val margin = 36f
            val contentW = landscape.width - margin * 2

            PDDocument().use { doc ->
                recalc.sheets.forEach { sheet ->
                    val (usedRows, usedCols) = sheet.usedBounds()
                    val cols = usedCols.coerceIn(1, 14)
                    val colW = contentW / cols
                    val rowH = 18f

                    var page = PDPage(landscape).also { doc.addPage(it) }
                    var cs = PDPageContentStream(doc, page)
                    var y = landscape.height - margin

                    fun drawSheetHeader() {
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA_BOLD, 13f)
                        cs.setNonStrokingColor(26, 29, 33)
                        cs.newLineAtOffset(margin, y)
                        cs.showText(sanitizePdf("${recalc.title} - ${sheet.name}"))
                        cs.endText()
                        y -= 22f
                    }
                    drawSheetHeader()

                    for (r in 0 until usedRows) {
                        if (y - rowH < margin) {
                            cs.close()
                            page = PDPage(landscape).also { doc.addPage(it) }
                            cs = PDPageContentStream(doc, page)
                            y = landscape.height - margin
                            drawSheetHeader()
                        }
                        for (c in 0 until cols) {
                            val cell = sheet.cellAt(r, c)
                            val x = margin + c * colW
                            val bottomY = y - rowH
                            if (cell.style.fillColorArgb != null || r == 0) {
                                cs.setNonStrokingColor(232, 238, 245)
                                cs.addRect(x, bottomY, colW, rowH)
                                cs.fill()
                            }
                            cs.setStrokingColor(197, 205, 216)
                            cs.setLineWidth(0.5f)
                            cs.addRect(x, bottomY, colW, rowH)
                            cs.stroke()

                            val font = if (cell.style.bold || r == 0) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA
                            val txt = sanitizePdf(cell.displayText).take((colW / 5.2f).toInt().coerceAtLeast(4))
                            if (txt.isNotEmpty()) {
                                cs.beginText()
                                cs.setFont(font, 8.5f)
                                cs.setNonStrokingColor(26, 29, 33)
                                cs.newLineAtOffset(x + 4f, bottomY + 5.5f)
                                cs.showText(txt)
                                cs.endText()
                            }
                        }
                        y -= rowH
                    }
                    cs.close()
                }
                doc.documentInformation.title = recalc.title
                doc.save(outFile)
            }
            outFile
        }
    }

    private fun sanitizePdf(s: String): String =
        s.map { if (it.code in 32..126) it else ' ' }.joinToString("")

    private fun xmlEsc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
