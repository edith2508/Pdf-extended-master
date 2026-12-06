package com.example.domain.model

import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID

@Serializable
enum class CellNumberFormat(val label: String) {
    GENERAL("General"),
    DECIMAL_2("0.00"),
    INTEGER("0"),
    CURRENCY("$#,##0.00"),
    PERCENT("0.0%"),
    DATE_ISO("yyyy-MM-dd"),
    DATE_US("MM/dd/yyyy")
}

@Serializable
enum class CellAlign(val label: String) {
    LEFT("Left"),
    CENTER("Center"),
    RIGHT("Right")
}

@Serializable
data class CellStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val textColorArgb: Long = 0xFF1A1D21L,
    val fillColorArgb: Long? = null,
    val borderEnabled: Boolean = false,
    val align: CellAlign = CellAlign.LEFT,
    val numberFormat: CellNumberFormat = CellNumberFormat.GENERAL
)

@Serializable
data class CellData(
    val rawInput: String = "",
    val computedValue: String = "",
    val numericValue: Double? = null,
    val errorCode: String? = null,
    val style: CellStyle = CellStyle()
) {
    val isFormula: Boolean get() = rawInput.trimStart().startsWith("=")
    val displayText: String
        get() = when {
            errorCode != null -> errorCode
            isFormula -> formatDisplay(computedValue, numericValue, style.numberFormat)
            else -> formatDisplay(rawInput, rawInput.trim().toDoubleOrNull(), style.numberFormat)
        }

    companion object {
        fun formatDisplay(raw: String, num: Double?, fmt: CellNumberFormat): String {
            if (num == null) return raw
            return when (fmt) {
                CellNumberFormat.GENERAL -> {
                    if (num == num.toLong().toDouble() && kotlin.math.abs(num) < 1e12) num.toLong().toString()
                    else "%.4f".format(num).trimEnd('0').trimEnd('.')
                }
                CellNumberFormat.INTEGER -> kotlin.math.round(num).toLong().toString()
                CellNumberFormat.DECIMAL_2 -> "%.2f".format(num)
                CellNumberFormat.CURRENCY -> "$%,.2f".format(num)
                CellNumberFormat.PERCENT -> "%.1f%%".format(num * 100.0)
                CellNumberFormat.DATE_ISO -> excelSerialToDateString(num, iso = true)
                CellNumberFormat.DATE_US -> excelSerialToDateString(num, iso = false)
            }
        }

        /**
         * Converts an Excel 1900-epoch serial date number (e.g., 45658 = 2025-01-01)
         * to formatted date string.
         */
        fun excelSerialToDateString(serial: Double, iso: Boolean): String {
            val days = serial.toLong()
            if (days !in 1L..2958465L) return serial.toLong().toString()
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(1899, Calendar.DECEMBER, 30, 0, 0, 0)
                add(Calendar.DAY_OF_YEAR, days.toInt())
            }
            val y = cal.get(Calendar.YEAR)
            val m = cal.get(Calendar.MONTH) + 1
            val d = cal.get(Calendar.DAY_OF_MONTH)
            return if (iso) "%04d-%02d-%02d".format(y, m, d) else "%02d/%02d/%04d".format(m, d, y)
        }

        fun ymdToExcelSerial(year: Int, month: Int, day: Int): Double {
            val epoch = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(1899, Calendar.DECEMBER, 30, 0, 0, 0)
            }
            val target = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(year, month - 1, day, 0, 0, 0)
            }
            val diffMs = target.timeInMillis - epoch.timeInMillis
            return (diffMs / 86_400_000L).toDouble()
        }
    }
}

@Serializable
data class MergedCellRange(
    val startRow: Int,
    val startCol: Int,
    val endRow: Int,
    val endCol: Int
)

@Serializable
enum class ConditionalFormatOperator(val label: String) {
    GREATER_THAN("Greater Than"),
    LESS_THAN("Less Than"),
    EQUALS("Equals"),
    CONTAINS_TEXT("Contains Text")
}

@Serializable
data class ConditionalFormatRule(
    val id: String = "cf_${UUID.randomUUID().toString().take(8)}",
    val columnIndex: Int = 0,
    val operator: ConditionalFormatOperator = ConditionalFormatOperator.GREATER_THAN,
    val threshold: String = "0",
    val fillColorArgb: Long = 0xFFDCFCE7L,
    val textColorArgb: Long = 0xFF166534L
) {
    fun matches(cell: CellData): Boolean {
        val text = cell.displayText
        if (text.isBlank()) return false
        return when (operator) {
            ConditionalFormatOperator.GREATER_THAN -> {
                val v = cell.numericValue ?: cell.rawInput.trim().toDoubleOrNull() ?: return false
                val t = threshold.toDoubleOrNull() ?: return false
                v > t
            }
            ConditionalFormatOperator.LESS_THAN -> {
                val v = cell.numericValue ?: cell.rawInput.trim().toDoubleOrNull() ?: return false
                val t = threshold.toDoubleOrNull() ?: return false
                v < t
            }
            ConditionalFormatOperator.EQUALS -> {
                val v = cell.numericValue ?: cell.rawInput.trim().toDoubleOrNull()
                val t = threshold.toDoubleOrNull()
                if (v != null && t != null) kotlin.math.abs(v - t) < 1e-9 else text.equals(threshold, ignoreCase = true)
            }
            ConditionalFormatOperator.CONTAINS_TEXT -> text.contains(threshold, ignoreCase = true)
        }
    }
}

@Serializable
enum class DataValidationKind(val label: String) {
    DROPDOWN_LIST("Dropdown List"),
    NUMERIC_RANGE("Numeric Range")
}

@Serializable
data class DataValidationRule(
    val id: String = "dv_${UUID.randomUUID().toString().take(8)}",
    val columnIndex: Int,
    val kind: DataValidationKind = DataValidationKind.DROPDOWN_LIST,
    val allowedValues: List<String> = emptyList(),
    val minNumber: Double? = null,
    val maxNumber: Double? = null
) {
    fun validate(rawInput: String): String? {
        if (rawInput.isBlank() || rawInput.trimStart().startsWith("=")) return null
        return when (kind) {
            DataValidationKind.DROPDOWN_LIST -> {
                if (allowedValues.isEmpty() || allowedValues.any { it.equals(rawInput.trim(), ignoreCase = true) }) null
                else "Allowed values: ${allowedValues.joinToString(", ")}"
            }
            DataValidationKind.NUMERIC_RANGE -> {
                val v = rawInput.trim().toDoubleOrNull() ?: return "Must be a valid number"
                if (minNumber != null && v < minNumber) return "Must be ≥ $minNumber"
                if (maxNumber != null && v > maxNumber) return "Must be ≤ $maxNumber"
                null
            }
        }
    }
}

@Serializable
data class SortCriterion(
    val columnIndex: Int,
    val ascending: Boolean = true
)

@Serializable
enum class SpreadsheetChartType(val label: String) {
    BAR("Bar"),
    LINE("Line"),
    PIE("Pie"),
    AREA("Area"),
    SCATTER("Scatter")
}

@Serializable
data class SpreadsheetChartSpec(
    val title: String = "Chart",
    val type: SpreadsheetChartType = SpreadsheetChartType.BAR,
    val labelColumn: Int = 0,
    val valueColumn: Int = 1,
    val startRow: Int = 1,
    val endRow: Int = 10
)

@Serializable
data class CsvCodecOptions(
    val delimiter: Char = ',',
    val charsetName: String = "UTF-8",
    val includeUtf8Bom: Boolean = false
)

@Serializable
data class WorksheetModel(
    val id: String = "sh_${UUID.randomUUID().toString().take(8)}",
    val name: String = "Sheet1",
    val rowCount: Int = 20,
    val colCount: Int = 8,
    // Key format: "row:col" (0-indexed)
    val cells: Map<String, CellData> = emptyMap(),
    val columnWidthsDp: Map<Int, Float> = emptyMap(),
    val rowHeightsDp: Map<Int, Float> = emptyMap(),
    val frozenRows: Int = 1,
    val frozenCols: Int = 0,
    val isProtected: Boolean = false,
    val mergedRanges: List<MergedCellRange> = emptyList(),
    val conditionalRules: List<ConditionalFormatRule> = emptyList(),
    val validationRules: List<DataValidationRule> = emptyList(),
    val chartSpec: SpreadsheetChartSpec? = null
) {
    fun cellKey(row: Int, col: Int): String = "$row:$col"

    fun cellAt(row: Int, col: Int): CellData = cells[cellKey(row, col)] ?: CellData()

    fun withCell(row: Int, col: Int, data: CellData): WorksheetModel {
        val nextMap = cells.toMutableMap()
        if (data.rawInput.isEmpty() && data.style == CellStyle()) {
            nextMap.remove(cellKey(row, col))
        } else {
            nextMap[cellKey(row, col)] = data
        }
        return copy(
            rowCount = maxOf(rowCount, row + 1),
            colCount = maxOf(colCount, col + 1),
            cells = nextMap
        )
    }

    fun usedBounds(): Pair<Int, Int> {
        var maxR = 0
        var maxC = 0
        cells.forEach { (k, v) ->
            if (v.rawInput.isNotEmpty() || v.computedValue.isNotEmpty()) {
                val parts = k.split(":")
                val r = parts.getOrNull(0)?.toIntOrNull() ?: 0
                val c = parts.getOrNull(1)?.toIntOrNull() ?: 0
                if (r > maxR) maxR = r
                if (c > maxC) maxC = c
            }
        }
        return (maxR + 1) to (maxC + 1)
    }
}

@Serializable
data class SpreadsheetWorkbook(
    override val documentId: String = "wb_${UUID.randomUUID().toString().take(10)}",
    override val title: String = "Untitled_Workbook",
    override val sourceFilePath: String? = null,
    override val formatExtension: String = "xlsx",
    val sheets: List<WorksheetModel> = listOf(defaultStarterSheet()),
    val activeSheetIndex: Int = 0,
    val csvOptions: CsvCodecOptions = CsvCodecOptions(),
    val namedRanges: Map<String, String> = emptyMap(),
    val lastEvalFormulaCount: Int = 0,
    val lastEvalErrorCount: Int = 0,
    val lastEvalTimeMs: Long = 0L,
    val preservedZipEntryNames: List<String> = emptyList(),
    override val unsupportedElements: List<String> = emptyList()
) : EditableDocument {

    override val preservedPackageEntryCount: Int
        get() = preservedZipEntryNames.size

    val activeSheet: WorksheetModel
        get() = sheets.getOrElse(activeSheetIndex.coerceIn(0, (sheets.size - 1).coerceAtLeast(0))) {
            WorksheetModel()
        }

    override fun contentSummary(): String {
        val totalCells = sheets.sumOf { s -> s.cells.values.count { it.rawInput.isNotEmpty() } }
        return "${sheets.size} sheet(s) · $totalCells populated cells" +
            (if (namedRanges.isNotEmpty()) " · ${namedRanges.size} named range(s)" else "")
    }

    companion object {
        fun columnIndexToName(colIndex: Int): String {
            var n = colIndex + 1
            val sb = StringBuilder()
            while (n > 0) {
                val rem = (n - 1) % 26
                sb.append(('A'.code + rem).toChar())
                n = (n - 1) / 26
            }
            return sb.reverse().toString()
        }

        fun columnNameToIndex(name: String): Int {
            var result = 0
            for (ch in name.uppercase()) {
                if (ch !in 'A'..'Z') return -1
                result = result * 26 + (ch.code - 'A'.code + 1)
            }
            return result - 1
        }

        fun cellRef(row: Int, col: Int): String = "${columnIndexToName(col)}${row + 1}"

        fun parseCellRef(ref: String): Pair<Int, Int>? {
            val clean = ref.replace("$", "").trim().uppercase()
            val match = Regex("^([A-Z]+)(\\d+)$").matchEntire(clean) ?: return null
            val col = columnNameToIndex(match.groupValues[1])
            val row = match.groupValues[2].toIntOrNull()?.minus(1) ?: return null
            if (col < 0 || row < 0) return null
            return row to col
        }

        fun defaultStarterSheet(): WorksheetModel {
            val hdrStyle = CellStyle(bold = true, fillColorArgb = 0xFFE8EEF5L)
            val currStyle = CellStyle(align = CellAlign.RIGHT, numberFormat = CellNumberFormat.CURRENCY)
            return WorksheetModel(
                name = "Budget",
                rowCount = 16,
                colCount = 6,
                frozenRows = 1,
                cells = mapOf(
                    "0:0" to CellData("Category", "Category", style = hdrStyle),
                    "0:1" to CellData("Planned", "Planned", style = hdrStyle.copy(align = CellAlign.RIGHT)),
                    "0:2" to CellData("Actual", "Actual", style = hdrStyle.copy(align = CellAlign.RIGHT)),
                    "0:3" to CellData("Variance", "Variance", style = hdrStyle.copy(align = CellAlign.RIGHT)),
                    "1:0" to CellData("Operations", "Operations"),
                    "1:1" to CellData("1200", "1200", 1200.0, style = currStyle),
                    "1:2" to CellData("1050", "1050", 1050.0, style = currStyle),
                    "1:3" to CellData("=B2-C2", "150", 150.0, style = currStyle),
                    "2:0" to CellData("Equipment", "Equipment"),
                    "2:1" to CellData("850", "850", 850.0, style = currStyle),
                    "2:2" to CellData("920", "920", 920.0, style = currStyle),
                    "2:3" to CellData("=B3-C3", "-70", -70.0, style = currStyle),
                    "3:0" to CellData("Total", "Total", style = CellStyle(bold = true)),
                    "3:1" to CellData("=SUM(B2:B3)", "2050", 2050.0, style = currStyle.copy(bold = true)),
                    "3:2" to CellData("=SUM(C2:C3)", "1970", 1970.0, style = currStyle.copy(bold = true)),
                    "3:3" to CellData("=SUM(D2:D3)", "80", 80.0, style = currStyle.copy(bold = true))
                )
            )
        }
    }
}
