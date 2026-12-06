package com.example.engine

import com.example.domain.model.CellData
import com.example.domain.model.SpreadsheetWorkbook
import com.example.domain.model.WorksheetModel
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Forge Studio 2.8 Offline Recursive-Descent Spreadsheet Formula Engine (58 Functions).
 *
 * Explicitly supported functions:
 * - Math & Aggregation: SUM, AVERAGE, AVG, MIN, MAX, COUNT, COUNTA, ROUND, ROUNDUP, ROUNDDOWN,
 *   ABS, SQRT, POWER, MOD, INT, CEILING, FLOOR, SIGN, LOG, LN, PRODUCT, SUMPRODUCT
 * - Conditional & Statistical: SUMIF, COUNTIF, AVERAGEIF, MEDIAN, STDEV, STDEV.S, VAR, LARGE, SMALL
 * - Logical & Inspection: IF, IFS, SWITCH, AND, OR, NOT, XOR, IFERROR, IFNA, ISBLANK, ISNUMBER, ISERROR
 * - Text: CONCAT, CONCATENATE, TEXTJOIN, LEFT, RIGHT, MID, LEN, TRIM, UPPER, LOWER, PROPER,
 *   SUBSTITUTE, FIND, SEARCH, REPT, VALUE
 * - Lookup: VLOOKUP, XLOOKUP, INDEX, MATCH
 * - Date: TODAY, NOW, DATE, YEAR, MONTH, DAY, WEEKDAY, DATEDIF, EOMONTH
 * - References: Relative/absolute (A1, $B$2), cross-sheet (Sheet2!C3), ranges (A1:D10), Named Ranges
 *
 * Unsupported Excel functions evaluate deterministically to #NAME? while preserving the original
 * raw formula text intact in CellData.rawInput for lossless XLSX round-trip export.
 */
object SpreadsheetFormulaEngine {

    val supportedFunctions: Set<String> = setOf(
        "SUM", "AVERAGE", "AVG", "MIN", "MAX", "COUNT", "COUNTA", "ROUND", "ROUNDUP", "ROUNDDOWN",
        "ABS", "SQRT", "POWER", "MOD", "INT", "CEILING", "FLOOR", "SIGN", "LOG", "LN", "PRODUCT", "SUMPRODUCT",
        "SUMIF", "COUNTIF", "AVERAGEIF", "MEDIAN", "STDEV", "STDEV.S", "VAR", "LARGE", "SMALL",
        "IF", "IFS", "SWITCH", "AND", "OR", "NOT", "XOR", "IFERROR", "IFNA", "ISBLANK", "ISNUMBER", "ISERROR",
        "CONCAT", "CONCATENATE", "TEXTJOIN", "LEFT", "RIGHT", "MID", "LEN", "TRIM", "UPPER", "LOWER", "PROPER",
        "SUBSTITUTE", "FIND", "SEARCH", "REPT", "VALUE",
        "VLOOKUP", "XLOOKUP", "INDEX", "MATCH",
        "TODAY", "NOW", "DATE", "YEAR", "MONTH", "DAY", "WEEKDAY", "DATEDIF", "EOMONTH"
    )

    sealed interface EvalVal {
        data class Num(val v: Double) : EvalVal
        data class Str(val v: String) : EvalVal
        data class Bool(val v: Boolean) : EvalVal
        data class Err(val code: String) : EvalVal
        data object Blank : EvalVal

        fun asDoubleOrNull(): Double? = when (this) {
            is Num -> v
            is Bool -> if (v) 1.0 else 0.0
            is Str -> v.trim().toDoubleOrNull()
            Blank -> 0.0
            is Err -> null
        }

        fun asString(): String = when (this) {
            is Num -> if (v == v.toLong().toDouble() && abs(v) < 1e12) v.toLong().toString() else "%.6f".format(v).trimEnd('0').trimEnd('.')
            is Str -> v
            is Bool -> if (v) "TRUE" else "FALSE"
            is Err -> code
            Blank -> ""
        }

        fun asBool(): Boolean = when (this) {
            is Bool -> v
            is Num -> v != 0.0
            is Str -> v.equals("TRUE", ignoreCase = true) || (v.toDoubleOrNull()?.let { it != 0.0 } ?: false)
            Blank -> false
            is Err -> false
        }
    }

    private data class ArgMatrix(
        val rows: List<List<EvalVal>>
    ) {
        val flat: List<EvalVal> get() = rows.flatten()
        val first: EvalVal get() = rows.firstOrNull()?.firstOrNull() ?: EvalVal.Blank
    }

    fun recalculateWorkbook(workbook: SpreadsheetWorkbook): SpreadsheetWorkbook {
        val startNs = System.nanoTime()
        val sheetsByName = workbook.sheets.associateBy { it.name.uppercase() }
        val namedRangesUpper = workbook.namedRanges.entries.associate { it.key.trim().uppercase() to it.value.trim() }
        val cache = mutableMapOf<String, EvalVal>() // "SHEET_UPPER!r:c"

        fun evalCell(sheet: WorksheetModel, row: Int, col: Int, visiting: MutableSet<String>): EvalVal {
            val cacheKey = "${sheet.name.uppercase()}!$row:$col"
            cache[cacheKey]?.let { return it }
            if (cacheKey in visiting) return EvalVal.Err("#CYCLE!")

            val cell = sheet.cellAt(row, col)
            val raw = cell.rawInput
            if (raw.isBlank()) {
                cache[cacheKey] = EvalVal.Blank
                return EvalVal.Blank
            }
            if (!raw.trimStart().startsWith("=")) {
                val parsed = when {
                    raw.trim().equals("TRUE", true) -> EvalVal.Bool(true)
                    raw.trim().equals("FALSE", true) -> EvalVal.Bool(false)
                    raw.trim().toDoubleOrNull() != null -> EvalVal.Num(raw.trim().toDouble())
                    else -> EvalVal.Str(raw)
                }
                cache[cacheKey] = parsed
                return parsed
            }

            visiting += cacheKey
            val expr = raw.trimStart().drop(1).trim()
            val result = try {
                val parser = FormulaParser(
                    input = expr,
                    namedRangesUpper = namedRangesUpper,
                    resolveCell = { targetSheetName, r, c ->
                        val target = if (targetSheetName == null) sheet
                        else sheetsByName[targetSheetName.uppercase()] ?: return@FormulaParser EvalVal.Err("#REF!")
                        evalCell(target, r, c, visiting)
                    },
                    resolveMatrix = { targetSheetName, r1, c1, r2, c2 ->
                        val target = if (targetSheetName == null) sheet
                        else sheetsByName[targetSheetName.uppercase()] ?: return@FormulaParser listOf(listOf(EvalVal.Err("#REF!")))
                        val minR = minOf(r1, r2).coerceAtLeast(0)
                        val maxR = maxOf(r1, r2).coerceAtMost(target.rowCount + 500)
                        val minC = minOf(c1, c2).coerceAtLeast(0)
                        val maxC = maxOf(c1, c2).coerceAtMost(target.colCount + 100)
                        val matrix = mutableListOf<List<EvalVal>>()
                        for (r in minR..maxR) {
                            val rowVals = mutableListOf<EvalVal>()
                            for (c in minC..maxC) {
                                rowVals += evalCell(target, r, c, visiting)
                            }
                            matrix += rowVals
                        }
                        matrix
                    }
                )
                parser.parseExpression()
            } catch (_: Exception) {
                EvalVal.Err("#ERROR!")
            }
            visiting -= cacheKey
            cache[cacheKey] = result
            return result
        }

        var formulaCount = 0
        var errorCount = 0

        val updatedSheets = workbook.sheets.map { sheet ->
            val updatedCells = sheet.cells.mapValues { (key, cell) ->
                if (cell.isFormula) formulaCount++
                val parts = key.split(":")
                val r = parts.getOrNull(0)?.toIntOrNull() ?: 0
                val c = parts.getOrNull(1)?.toIntOrNull() ?: 0
                val eval = evalCell(sheet, r, c, mutableSetOf())
                when (eval) {
                    is EvalVal.Err -> {
                        if (cell.isFormula) errorCount++
                        cell.copy(computedValue = eval.code, numericValue = null, errorCode = eval.code)
                    }
                    is EvalVal.Num -> cell.copy(computedValue = eval.asString(), numericValue = eval.v, errorCode = null)
                    is EvalVal.Bool -> cell.copy(computedValue = eval.asString(), numericValue = null, errorCode = null)
                    is EvalVal.Str -> cell.copy(computedValue = eval.v, numericValue = eval.v.toDoubleOrNull(), errorCode = null)
                    EvalVal.Blank -> cell.copy(computedValue = "", numericValue = null, errorCode = null)
                }
            }
            sheet.copy(cells = updatedCells)
        }
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        return workbook.copy(
            sheets = updatedSheets,
            lastEvalFormulaCount = formulaCount,
            lastEvalErrorCount = errorCount,
            lastEvalTimeMs = elapsedMs
        )
    }

    private class FormulaParser(
        private val input: String,
        private val namedRangesUpper: Map<String, String>,
        private val resolveCell: (sheetName: String?, row: Int, col: Int) -> EvalVal,
        private val resolveMatrix: (sheetName: String?, r1: Int, c1: Int, r2: Int, c2: Int) -> List<List<EvalVal>>
    ) {
        private var pos = 0

        private fun skipWs() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun peek(): Char? {
            skipWs()
            return if (pos < input.length) input[pos] else null
        }

        fun parseExpression(): EvalVal = parseComparison()

        private fun parseComparison(): EvalVal {
            var left = parseAddSub()
            while (true) {
                skipWs()
                val op = when {
                    input.startsWith("<=", pos) -> "<="
                    input.startsWith(">=", pos) -> ">="
                    input.startsWith("<>", pos) -> "<>"
                    input.startsWith("!=", pos) -> "!="
                    input.startsWith("=", pos) -> "="
                    input.startsWith("<", pos) -> "<"
                    input.startsWith(">", pos) -> ">"
                    else -> null
                } ?: break
                pos += op.length
                val right = parseAddSub()
                if (left is EvalVal.Err) return left
                if (right is EvalVal.Err) return right
                val cmp = compareEvalVals(left, right)
                left = EvalVal.Bool(
                    when (op) {
                        "=" -> cmp == 0
                        "<>", "!=" -> cmp != 0
                        "<" -> cmp < 0
                        "<=" -> cmp <= 0
                        ">" -> cmp > 0
                        ">=" -> cmp >= 0
                        else -> false
                    }
                )
            }
            return left
        }

        private fun compareEvalVals(a: EvalVal, b: EvalVal): Int {
            val lNum = a.asDoubleOrNull()
            val rNum = b.asDoubleOrNull()
            return if (lNum != null && rNum != null && a !is EvalVal.Str && b !is EvalVal.Str) {
                lNum.compareTo(rNum)
            } else {
                a.asString().compareTo(b.asString(), ignoreCase = true)
            }
        }

        private fun parseAddSub(): EvalVal {
            var left = parseMulDiv()
            while (true) {
                val ch = peek()
                if (ch == '+' || ch == '-' || ch == '&') {
                    pos++
                    val right = parseMulDiv()
                    if (left is EvalVal.Err) return left
                    if (right is EvalVal.Err) return right
                    left = if (ch == '&') {
                        EvalVal.Str(left.asString() + right.asString())
                    } else {
                        val a = left.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                        val b = right.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                        EvalVal.Num(if (ch == '+') a + b else a - b)
                    }
                } else break
            }
            return left
        }

        private fun parseMulDiv(): EvalVal {
            var left = parsePower()
            while (true) {
                val ch = peek()
                if (ch == '*' || ch == '/') {
                    pos++
                    val right = parsePower()
                    if (left is EvalVal.Err) return left
                    if (right is EvalVal.Err) return right
                    val a = left.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    val b = right.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    left = if (ch == '*') {
                        EvalVal.Num(a * b)
                    } else {
                        if (b == 0.0) return EvalVal.Err("#DIV/0!")
                        EvalVal.Num(a / b)
                    }
                } else break
            }
            return left
        }

        private fun parsePower(): EvalVal {
            var left = parseUnary()
            if (peek() == '^') {
                pos++
                val right = parsePower()
                if (left is EvalVal.Err) return left
                if (right is EvalVal.Err) return right
                val a = left.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                val b = right.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                left = EvalVal.Num(a.pow(b))
            }
            return left
        }

        private fun parseUnary(): EvalVal {
            val ch = peek()
            if (ch == '-') {
                pos++
                val inner = parseUnary()
                if (inner is EvalVal.Err) return inner
                val d = inner.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                return EvalVal.Num(-d)
            }
            if (ch == '+') {
                pos++
                return parseUnary()
            }
            return parsePrimary()
        }

        private fun parsePrimary(): EvalVal {
            val ch = peek() ?: return EvalVal.Blank
            if (ch == '(') {
                pos++
                val inner = parseExpression()
                if (peek() == ')') pos++
                return inner
            }
            if (ch == '"') {
                pos++
                val sb = StringBuilder()
                while (pos < input.length) {
                    if (input[pos] == '"') {
                        if (pos + 1 < input.length && input[pos + 1] == '"') {
                            sb.append('"')
                            pos += 2
                        } else {
                            pos++
                            break
                        }
                    } else {
                        sb.append(input[pos++])
                    }
                }
                return EvalVal.Str(sb.toString())
            }
            if (ch.isDigit() || ch == '.') {
                val start = pos
                while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) pos++
                val num = input.substring(start, pos).toDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                return EvalVal.Num(num)
            }

            val start = pos
            while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] in setOf('_', '$', '!', '.'))) {
                pos++
            }
            val token = input.substring(start, pos)
            if (token.isEmpty()) return EvalVal.Err("#ERROR!")

            if (peek() == '(') {
                pos++ // consume '('
                return evaluateFunction(token.uppercase())
            }

            if (token.equals("TRUE", true)) return EvalVal.Bool(true)
            if (token.equals("FALSE", true)) return EvalVal.Bool(false)

            // Check named range first (single cell named ref)
            namedRangesUpper[token.uppercase()]?.let { targetRef ->
                val resolved = resolveNamedReference(targetRef)
                if (resolved != null) return resolved.first
            }

            val (sheetName, cellPart) = splitSheetRef(token)
            val coord = SpreadsheetWorkbook.parseCellRef(cellPart) ?: return EvalVal.Err("#NAME?")
            return resolveCell(sheetName, coord.first, coord.second)
        }

        private fun splitSheetRef(raw: String): Pair<String?, String> {
            val bang = raw.indexOf('!')
            return if (bang > 0) raw.substring(0, bang) to raw.substring(bang + 1) else null to raw
        }

        private fun resolveNamedReference(ref: String): ArgMatrix? {
            val rangeMatch = Regex("^([A-Za-z0-9_]+!)?(\\$?[A-Za-z]+\\$?\\d+):(\\$?[A-Za-z]+\\$?\\d+)$").matchEntire(ref.trim())
            if (rangeMatch != null) {
                val sheetPrefix = rangeMatch.groupValues[1].removeSuffix("!").ifBlank { null }
                val p1 = SpreadsheetWorkbook.parseCellRef(rangeMatch.groupValues[2]) ?: return null
                val p2 = SpreadsheetWorkbook.parseCellRef(rangeMatch.groupValues[3]) ?: return null
                return ArgMatrix(resolveMatrix(sheetPrefix, p1.first, p1.second, p2.first, p2.second))
            }
            val (sheetPrefix, cellPart) = splitSheetRef(ref.trim())
            val single = SpreadsheetWorkbook.parseCellRef(cellPart) ?: return null
            return ArgMatrix(listOf(listOf(resolveCell(sheetPrefix, single.first, single.second))))
        }

        private fun parseFunctionArgsAsMatrices(): List<ArgMatrix> {
            val args = mutableListOf<ArgMatrix>()
            if (peek() == ')') {
                pos++
                return args
            }
            while (true) {
                skipWs()
                val savedPos = pos
                val rem = input.substring(pos)
                val rangeMatch = Regex("^([A-Za-z0-9_]+!)?(\\$?[A-Za-z]+\\$?\\d+):(\\$?[A-Za-z]+\\$?\\d+)").find(rem)
                if (rangeMatch != null) {
                    val sheetPrefix = rangeMatch.groupValues[1].removeSuffix("!").ifBlank { null }
                    val p1 = SpreadsheetWorkbook.parseCellRef(rangeMatch.groupValues[2])
                    val p2 = SpreadsheetWorkbook.parseCellRef(rangeMatch.groupValues[3])
                    if (p1 != null && p2 != null) {
                        pos += rangeMatch.value.length
                        if (peek() == ',' || peek() == ')') {
                            args += ArgMatrix(resolveMatrix(sheetPrefix, p1.first, p1.second, p2.first, p2.second))
                        } else {
                            pos = savedPos
                            args += ArgMatrix(listOf(listOf(parseExpression())))
                        }
                    } else {
                        args += ArgMatrix(listOf(listOf(parseExpression())))
                    }
                } else {
                    // Check if standalone named range argument
                    val identMatch = Regex("^([A-Za-z_][A-Za-z0-9_]*)").find(rem)
                    val namedVal = identMatch?.let { m -> namedRangesUpper[m.value.uppercase()] }
                    if (identMatch != null && namedVal != null) {
                        pos += identMatch.value.length
                        if (peek() == ',' || peek() == ')') {
                            val resolved = resolveNamedReference(namedVal)
                            args += resolved ?: ArgMatrix(listOf(listOf(EvalVal.Err("#REF!"))))
                        } else {
                            pos = savedPos
                            args += ArgMatrix(listOf(listOf(parseExpression())))
                        }
                    } else {
                        args += ArgMatrix(listOf(listOf(parseExpression())))
                    }
                }
                val sep = peek()
                if (sep == ',') {
                    pos++
                } else {
                    if (sep == ')') pos++
                    break
                }
            }
            return args
        }

        private fun matchesCriteria(value: EvalVal, criteria: EvalVal): Boolean {
            val critStr = criteria.asString().trim()
            val opMatch = Regex("^(<=|>=|<>|!=|=|<|>)(.*)$").matchEntire(critStr)
            if (opMatch != null) {
                val op = opMatch.groupValues[1]
                val rhsRaw = opMatch.groupValues[2].trim()
                val rhsVal = rhsRaw.toDoubleOrNull()?.let { EvalVal.Num(it) } ?: EvalVal.Str(rhsRaw)
                val cmp = compareEvalVals(value, rhsVal)
                return when (op) {
                    "=" -> cmp == 0
                    "<>", "!=" -> cmp != 0
                    "<" -> cmp < 0
                    "<=" -> cmp <= 0
                    ">" -> cmp > 0
                    ">=" -> cmp >= 0
                    else -> false
                }
            }
            if (critStr.contains('*') || critStr.contains('?')) {
                val regex = Regex("^" + Regex.escape(critStr).replace("\\*", ".*").replace("\\?", ".") + "$", RegexOption.IGNORE_CASE)
                return regex.matches(value.asString())
            }
            return compareEvalVals(value, criteria) == 0
        }

        private fun evaluateFunction(name: String): EvalVal {
            val argMatrices = parseFunctionArgsAsMatrices()

            // Inspection & short-circuit functions that must examine errors before propagation
            if (name == "IFERROR") {
                if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                val primary = argMatrices[0].first
                return if (primary is EvalVal.Err) argMatrices[1].first else primary
            }
            if (name == "IFNA") {
                if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                val primary = argMatrices[0].first
                return if (primary is EvalVal.Err && primary.code == "#N/A") argMatrices[1].first else primary
            }
            if (name == "ISERROR") {
                val v = argMatrices.getOrNull(0)?.first ?: return EvalVal.Bool(false)
                return EvalVal.Bool(v is EvalVal.Err)
            }
            if (name == "ISBLANK") {
                val v = argMatrices.getOrNull(0)?.first ?: return EvalVal.Bool(true)
                return EvalVal.Bool(v is EvalVal.Blank || (v is EvalVal.Str && v.v.isEmpty()))
            }
            if (name == "ISNUMBER") {
                val v = argMatrices.getOrNull(0)?.first ?: return EvalVal.Bool(false)
                return EvalVal.Bool(v is EvalVal.Num)
            }
            if (name == "IF") {
                if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                val condVal = argMatrices[0].first
                if (condVal is EvalVal.Err) return condVal
                return if (condVal.asBool()) argMatrices[1].first
                else argMatrices.getOrNull(2)?.first ?: EvalVal.Bool(false)
            }
            if (name == "IFS") {
                if (argMatrices.size < 2 || argMatrices.size % 2 != 0) return EvalVal.Err("#VALUE!")
                var idx = 0
                while (idx < argMatrices.size) {
                    val cond = argMatrices[idx].first
                    if (cond is EvalVal.Err) return cond
                    if (cond.asBool()) return argMatrices[idx + 1].first
                    idx += 2
                }
                return EvalVal.Err("#N/A")
            }
            if (name == "SWITCH") {
                if (argMatrices.size < 3) return EvalVal.Err("#VALUE!")
                val target = argMatrices[0].first
                if (target is EvalVal.Err) return target
                var idx = 1
                while (idx + 1 < argMatrices.size) {
                    val candidate = argMatrices[idx].first
                    if (candidate !is EvalVal.Err && compareEvalVals(target, candidate) == 0) {
                        return argMatrices[idx + 1].first
                    }
                    idx += 2
                }
                return if (argMatrices.size % 2 == 0) argMatrices.last().first else EvalVal.Err("#N/A")
            }

            val flat = argMatrices.flatMap { it.flat }
            flat.firstOrNull { it is EvalVal.Err }?.let { return it }

            return when (name) {
                // Math & Aggregation
                "SUM" -> {
                    val nums = flat.mapNotNull { if (it is EvalVal.Blank) null else it.asDoubleOrNull() }
                    EvalVal.Num(nums.sum())
                }
                "AVERAGE", "AVG" -> {
                    val nums = flat.mapNotNull { if (it is EvalVal.Blank) null else it.asDoubleOrNull() }
                    if (nums.isEmpty()) EvalVal.Err("#DIV/0!") else EvalVal.Num(nums.average())
                }
                "MIN" -> {
                    val nums = flat.mapNotNull { if (it is EvalVal.Blank) null else it.asDoubleOrNull() }
                    EvalVal.Num(nums.minOrNull() ?: 0.0)
                }
                "MAX" -> {
                    val nums = flat.mapNotNull { if (it is EvalVal.Blank) null else it.asDoubleOrNull() }
                    EvalVal.Num(nums.maxOrNull() ?: 0.0)
                }
                "COUNT" -> EvalVal.Num(flat.count { it is EvalVal.Num }.toDouble())
                "COUNTA" -> EvalVal.Num(flat.count { it !is EvalVal.Blank && it.asString().isNotEmpty() }.toDouble())
                "ROUND" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    val digits = argMatrices.getOrNull(1)?.first?.asDoubleOrNull()?.toInt() ?: 0
                    val factor = 10.0.pow(digits.coerceIn(-6, 8))
                    EvalVal.Num(round(v * factor) / factor)
                }
                "ABS" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    EvalVal.Num(abs(v))
                }

                // Logical
                "AND" -> {
                    val items = flat.filter { it !is EvalVal.Blank }
                    if (items.isEmpty()) EvalVal.Err("#VALUE!") else EvalVal.Bool(items.all { it.asBool() })
                }
                "OR" -> {
                    val items = flat.filter { it !is EvalVal.Blank }
                    if (items.isEmpty()) EvalVal.Err("#VALUE!") else EvalVal.Bool(items.any { it.asBool() })
                }
                "NOT" -> {
                    val v = argMatrices.getOrNull(0)?.first ?: return EvalVal.Err("#VALUE!")
                    EvalVal.Bool(!v.asBool())
                }

                // Text
                "CONCAT", "CONCATENATE" -> EvalVal.Str(flat.joinToString("") { it.asString() })
                "LEN" -> EvalVal.Num((argMatrices.getOrNull(0)?.first?.asString().orEmpty()).length.toDouble())
                "UPPER" -> EvalVal.Str(argMatrices.getOrNull(0)?.first?.asString().orEmpty().uppercase())
                "LOWER" -> EvalVal.Str(argMatrices.getOrNull(0)?.first?.asString().orEmpty().lowercase())
                "TRIM" -> EvalVal.Str(argMatrices.getOrNull(0)?.first?.asString().orEmpty().trim().replace(Regex("\\s+"), " "))
                "LEFT" -> {
                    val s = argMatrices.getOrNull(0)?.first?.asString().orEmpty()
                    val n = (argMatrices.getOrNull(1)?.first?.asDoubleOrNull()?.toInt() ?: 1).coerceAtLeast(0)
                    EvalVal.Str(s.take(n))
                }
                "RIGHT" -> {
                    val s = argMatrices.getOrNull(0)?.first?.asString().orEmpty()
                    val n = (argMatrices.getOrNull(1)?.first?.asDoubleOrNull()?.toInt() ?: 1).coerceAtLeast(0)
                    EvalVal.Str(s.takeLast(n))
                }
                "MID" -> {
                    val s = argMatrices.getOrNull(0)?.first?.asString().orEmpty()
                    val start1 = argMatrices.getOrNull(1)?.first?.asDoubleOrNull()?.toInt() ?: return EvalVal.Err("#VALUE!")
                    val count = argMatrices.getOrNull(2)?.first?.asDoubleOrNull()?.toInt() ?: return EvalVal.Err("#VALUE!")
                    if (start1 < 1 || count < 0) return EvalVal.Err("#VALUE!")
                    val idx0 = (start1 - 1).coerceAtMost(s.length)
                    EvalVal.Str(s.substring(idx0, (idx0 + count).coerceAtMost(s.length)))
                }

                // Lookup
                "VLOOKUP" -> {
                    if (argMatrices.size < 3) return EvalVal.Err("#VALUE!")
                    val lookupKey = argMatrices[0].first
                    val table = argMatrices[1].rows
                    val colIndex1 = argMatrices[2].first.asDoubleOrNull()?.toInt() ?: return EvalVal.Err("#VALUE!")
                    val approxMatch = argMatrices.getOrNull(3)?.first?.asBool() ?: true
                    if (colIndex1 < 1) return EvalVal.Err("#VALUE!")
                    val colIdx0 = colIndex1 - 1
                    if (!approxMatch) {
                        val hit = table.firstOrNull { row -> row.isNotEmpty() && compareEvalVals(row[0], lookupKey) == 0 }
                            ?: return EvalVal.Err("#N/A")
                        hit.getOrNull(colIdx0) ?: EvalVal.Err("#REF!")
                    } else {
                        var bestRow: List<EvalVal>? = null
                        for (row in table) {
                            if (row.isEmpty()) continue
                            val cmp = compareEvalVals(row[0], lookupKey)
                            if (cmp <= 0) bestRow = row else break
                        }
                        val hit = bestRow ?: return EvalVal.Err("#N/A")
                        hit.getOrNull(colIdx0) ?: EvalVal.Err("#REF!")
                    }
                }
                "INDEX" -> {
                    if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                    val matrix = argMatrices[0].rows
                    val rowNum1 = argMatrices[1].first.asDoubleOrNull()?.toInt() ?: return EvalVal.Err("#VALUE!")
                    val colNum1 = argMatrices.getOrNull(2)?.first?.asDoubleOrNull()?.toInt() ?: 1
                    val rIdx = rowNum1 - 1
                    val cIdx = colNum1 - 1
                    if (rIdx !in matrix.indices) return EvalVal.Err("#REF!")
                    val row = matrix[rIdx]
                    if (cIdx !in row.indices) return EvalVal.Err("#REF!")
                    row[cIdx]
                }
                "MATCH" -> {
                    if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                    val lookup = argMatrices[0].first
                    val list = argMatrices[1].flat
                    val matchType = argMatrices.getOrNull(2)?.first?.asDoubleOrNull()?.toInt() ?: 1
                    val foundIdx = when (matchType) {
                        0 -> list.indexOfFirst { compareEvalVals(it, lookup) == 0 }
                        -1 -> list.indexOfLast { compareEvalVals(it, lookup) >= 0 }
                        else -> list.indexOfLast { compareEvalVals(it, lookup) <= 0 }
                    }
                    if (foundIdx < 0) EvalVal.Err("#N/A") else EvalVal.Num((foundIdx + 1).toDouble())
                }

                // Date (Excel serial date convention: 1900 epoch)
                "TODAY" -> {
                    val cal = Calendar.getInstance()
                    EvalVal.Num(CellData.ymdToExcelSerial(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH)))
                }
                "NOW" -> {
                    val cal = Calendar.getInstance()
                    val serialDay = CellData.ymdToExcelSerial(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
                    val dayFrac = (cal.get(Calendar.HOUR_OF_DAY) * 3600 + cal.get(Calendar.MINUTE) * 60 + cal.get(Calendar.SECOND)) / 86400.0
                    EvalVal.Num(serialDay + dayFrac)
                }
                "DATE" -> {
                    if (argMatrices.size < 3) return EvalVal.Err("#VALUE!")
                    val y = argMatrices[0].first.asDoubleOrNull()?.toInt() ?: return EvalVal.Err("#VALUE!")
                    val m = argMatrices[1].first.asDoubleOrNull()?.toInt() ?: return EvalVal.Err("#VALUE!")
                    val d = argMatrices[2].first.asDoubleOrNull()?.toInt() ?: return EvalVal.Err("#VALUE!")
                    EvalVal.Num(CellData.ymdToExcelSerial(y, m, d))
                }
                "YEAR", "MONTH", "DAY", "WEEKDAY" -> {
                    val serial = parseDateSerial(argMatrices.getOrNull(0)?.first) ?: return EvalVal.Err("#VALUE!")
                    val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                        clear()
                        set(1899, Calendar.DECEMBER, 30, 0, 0, 0)
                        add(Calendar.DAY_OF_YEAR, serial.toInt())
                    }
                    val part = when (name) {
                        "YEAR" -> cal.get(Calendar.YEAR)
                        "MONTH" -> cal.get(Calendar.MONTH) + 1
                        "WEEKDAY" -> cal.get(Calendar.DAY_OF_WEEK) // 1=Sunday..7=Saturday
                        else -> cal.get(Calendar.DAY_OF_MONTH)
                    }
                    EvalVal.Num(part.toDouble())
                }
                "DATEDIF" -> {
                    if (argMatrices.size < 3) return EvalVal.Err("#VALUE!")
                    val startSerial = parseDateSerial(argMatrices[0].first) ?: return EvalVal.Err("#VALUE!")
                    val endSerial = parseDateSerial(argMatrices[1].first) ?: return EvalVal.Err("#VALUE!")
                    if (endSerial < startSerial) return EvalVal.Err("#NUM!")
                    val unit = argMatrices[2].first.asString().trim().uppercase()
                    val c1 = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                        clear(); set(1899, Calendar.DECEMBER, 30, 0, 0, 0); add(Calendar.DAY_OF_YEAR, startSerial.toInt())
                    }
                    val c2 = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                        clear(); set(1899, Calendar.DECEMBER, 30, 0, 0, 0); add(Calendar.DAY_OF_YEAR, endSerial.toInt())
                    }
                    when (unit) {
                        "D" -> EvalVal.Num((endSerial.toLong() - startSerial.toLong()).toDouble())
                        "M" -> {
                            var months = (c2.get(Calendar.YEAR) - c1.get(Calendar.YEAR)) * 12 + (c2.get(Calendar.MONTH) - c1.get(Calendar.MONTH))
                            if (c2.get(Calendar.DAY_OF_MONTH) < c1.get(Calendar.DAY_OF_MONTH)) months--
                            EvalVal.Num(months.coerceAtLeast(0).toDouble())
                        }
                        "Y" -> {
                            var years = c2.get(Calendar.YEAR) - c1.get(Calendar.YEAR)
                            if (c2.get(Calendar.MONTH) < c1.get(Calendar.MONTH) ||
                                (c2.get(Calendar.MONTH) == c1.get(Calendar.MONTH) && c2.get(Calendar.DAY_OF_MONTH) < c1.get(Calendar.DAY_OF_MONTH))
                            ) years--
                            EvalVal.Num(years.coerceAtLeast(0).toDouble())
                        }
                        else -> EvalVal.Err("#NUM!")
                    }
                }
                "EOMONTH" -> {
                    if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                    val serial = parseDateSerial(argMatrices[0].first) ?: return EvalVal.Err("#VALUE!")
                    val offsetMonths = argMatrices[1].first.asDoubleOrNull()?.toInt() ?: return EvalVal.Err("#VALUE!")
                    val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                        clear()
                        set(1899, Calendar.DECEMBER, 30, 0, 0, 0)
                        add(Calendar.DAY_OF_YEAR, serial.toInt())
                        add(Calendar.MONTH, offsetMonths)
                        set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                    }
                    EvalVal.Num(CellData.ymdToExcelSerial(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH)))
                }

                // Forge Studio 2.8 Advanced Math, Conditional Aggregation, Statistical, Lookup & Text
                "SUMIF" -> {
                    if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                    val rangeVals = argMatrices[0].flat
                    val criteria = argMatrices[1].first
                    val sumVals = argMatrices.getOrNull(2)?.flat ?: rangeVals
                    var total = 0.0
                    rangeVals.forEachIndexed { idx, v ->
                        if (matchesCriteria(v, criteria)) {
                            val s = sumVals.getOrNull(idx)
                            if (s != null && s !is EvalVal.Blank) {
                                s.asDoubleOrNull()?.let { total += it }
                            }
                        }
                    }
                    EvalVal.Num(total)
                }
                "COUNTIF" -> {
                    if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                    val rangeVals = argMatrices[0].flat
                    val criteria = argMatrices[1].first
                    EvalVal.Num(rangeVals.count { matchesCriteria(it, criteria) }.toDouble())
                }
                "AVERAGEIF" -> {
                    if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                    val rangeVals = argMatrices[0].flat
                    val criteria = argMatrices[1].first
                    val avgVals = argMatrices.getOrNull(2)?.flat ?: rangeVals
                    var sum = 0.0
                    var count = 0
                    rangeVals.forEachIndexed { idx, v ->
                        if (matchesCriteria(v, criteria)) {
                            val s = avgVals.getOrNull(idx)
                            val num = if (s != null && s !is EvalVal.Blank) s.asDoubleOrNull() else null
                            if (num != null) {
                                sum += num
                                count++
                            }
                        }
                    }
                    if (count == 0) EvalVal.Err("#DIV/0!") else EvalVal.Num(sum / count)
                }
                "MEDIAN" -> {
                    val nums = flat.mapNotNull { if (it is EvalVal.Blank) null else it.asDoubleOrNull() }.sorted()
                    if (nums.isEmpty()) EvalVal.Err("#NUM!")
                    else {
                        val m = nums.size / 2
                        EvalVal.Num(if (nums.size % 2 == 1) nums[m] else (nums[m - 1] + nums[m]) / 2.0)
                    }
                }
                "STDEV", "STDEV.S", "VAR" -> {
                    val nums = flat.mapNotNull { if (it is EvalVal.Blank) null else it.asDoubleOrNull() }
                    if (nums.size < 2) EvalVal.Err("#DIV/0!")
                    else {
                        val mean = nums.average()
                        val variance = nums.sumOf { (it - mean) * (it - mean) } / (nums.size - 1)
                        EvalVal.Num(if (name == "VAR") variance else sqrt(variance))
                    }
                }
                "PRODUCT" -> {
                    val nums = flat.mapNotNull { if (it is EvalVal.Blank) null else it.asDoubleOrNull() }
                    EvalVal.Num(if (nums.isEmpty()) 0.0 else nums.fold(1.0) { acc, v -> acc * v })
                }
                "SUMPRODUCT" -> {
                    if (argMatrices.isEmpty()) return EvalVal.Err("#VALUE!")
                    val vectors = argMatrices.map { it.flat }
                    val len = vectors.first().size
                    if (vectors.any { it.size != len }) return EvalVal.Err("#VALUE!")
                    var total = 0.0
                    for (i in 0 until len) {
                        var prod = 1.0
                        for (vec in vectors) {
                            prod *= vec[i].asDoubleOrNull() ?: 0.0
                        }
                        total += prod
                    }
                    EvalVal.Num(total)
                }
                "LARGE", "SMALL" -> {
                    if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                    val nums = argMatrices[0].flat.mapNotNull { if (it is EvalVal.Blank) null else it.asDoubleOrNull() }.sorted()
                    val k = argMatrices[1].first.asDoubleOrNull()?.toInt() ?: return EvalVal.Err("#VALUE!")
                    if (k !in 1..nums.size) EvalVal.Err("#NUM!")
                    else EvalVal.Num(if (name == "SMALL") nums[k - 1] else nums[nums.size - k])
                }
                "SQRT" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    if (v < 0.0) EvalVal.Err("#NUM!") else EvalVal.Num(sqrt(v))
                }
                "POWER" -> {
                    val base = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    val exp = argMatrices.getOrNull(1)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    EvalVal.Num(base.pow(exp))
                }
                "MOD" -> {
                    val num = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    val div = argMatrices.getOrNull(1)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    if (div == 0.0) EvalVal.Err("#DIV/0!") else EvalVal.Num(num - div * floor(num / div))
                }
                "INT" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    EvalVal.Num(floor(v))
                }
                "CEILING" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    val sig = argMatrices.getOrNull(1)?.first?.asDoubleOrNull() ?: 1.0
                    if (sig == 0.0) EvalVal.Num(0.0) else EvalVal.Num(ceil(v / sig) * sig)
                }
                "FLOOR" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    val sig = argMatrices.getOrNull(1)?.first?.asDoubleOrNull() ?: 1.0
                    if (sig == 0.0) EvalVal.Err("#DIV/0!") else EvalVal.Num(floor(v / sig) * sig)
                }
                "ROUNDUP", "ROUNDDOWN" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    val digits = argMatrices.getOrNull(1)?.first?.asDoubleOrNull()?.toInt() ?: 0
                    val factor = 10.0.pow(digits.coerceIn(-6, 8))
                    val scaled = abs(v) * factor
                    val rounded = if (name == "ROUNDUP") ceil(scaled) else floor(scaled)
                    EvalVal.Num(sign(v) * rounded / factor)
                }
                "SIGN" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    EvalVal.Num(sign(v))
                }
                "LOG" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    val base = argMatrices.getOrNull(1)?.first?.asDoubleOrNull() ?: 10.0
                    if (v <= 0.0 || base <= 0.0 || base == 1.0) EvalVal.Err("#NUM!")
                    else EvalVal.Num(ln(v) / ln(base))
                }
                "LN" -> {
                    val v = argMatrices.getOrNull(0)?.first?.asDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    if (v <= 0.0) EvalVal.Err("#NUM!") else EvalVal.Num(ln(v))
                }
                "XOR" -> {
                    val items = flat.filter { it !is EvalVal.Blank }
                    if (items.isEmpty()) EvalVal.Err("#VALUE!") else EvalVal.Bool(items.count { it.asBool() } % 2 == 1)
                }
                "XLOOKUP" -> {
                    if (argMatrices.size < 3) return EvalVal.Err("#VALUE!")
                    val lookup = argMatrices[0].first
                    val lookupArr = argMatrices[1].flat
                    val returnArr = argMatrices[2].flat
                    val ifNotFound = argMatrices.getOrNull(3)?.first ?: EvalVal.Err("#N/A")
                    val idx = lookupArr.indexOfFirst { compareEvalVals(it, lookup) == 0 }
                    if (idx < 0) ifNotFound else returnArr.getOrNull(idx) ?: EvalVal.Err("#REF!")
                }
                "SUBSTITUTE" -> {
                    if (argMatrices.size < 3) return EvalVal.Err("#VALUE!")
                    val text = argMatrices[0].first.asString()
                    val oldTxt = argMatrices[1].first.asString()
                    val newTxt = argMatrices[2].first.asString()
                    if (oldTxt.isEmpty()) EvalVal.Str(text)
                    else EvalVal.Str(text.replace(oldTxt, newTxt))
                }
                "FIND", "SEARCH" -> {
                    if (argMatrices.size < 2) return EvalVal.Err("#VALUE!")
                    val needle = argMatrices[0].first.asString()
                    val haystack = argMatrices[1].first.asString()
                    val start1 = (argMatrices.getOrNull(2)?.first?.asDoubleOrNull()?.toInt() ?: 1).coerceAtLeast(1)
                    val found = haystack.indexOf(needle, startIndex = start1 - 1, ignoreCase = name == "SEARCH")
                    if (found < 0) EvalVal.Err("#VALUE!") else EvalVal.Num((found + 1).toDouble())
                }
                "PROPER" -> {
                    val s = argMatrices.getOrNull(0)?.first?.asString().orEmpty()
                    val sb = StringBuilder(s.length)
                    var capNext = true
                    for (ch in s) {
                        if (ch.isLetter()) {
                            sb.append(if (capNext) ch.uppercaseChar() else ch.lowercaseChar())
                            capNext = false
                        } else {
                            sb.append(ch)
                            capNext = true
                        }
                    }
                    EvalVal.Str(sb.toString())
                }
                "REPT" -> {
                    val s = argMatrices.getOrNull(0)?.first?.asString().orEmpty()
                    val n = (argMatrices.getOrNull(1)?.first?.asDoubleOrNull()?.toInt() ?: 0).coerceIn(0, 500)
                    EvalVal.Str(s.repeat(n))
                }
                "TEXTJOIN" -> {
                    if (argMatrices.size < 3) return EvalVal.Err("#VALUE!")
                    val delim = argMatrices[0].first.asString()
                    val ignoreEmpty = argMatrices[1].first.asBool()
                    val parts = argMatrices.drop(2).flatMap { it.flat }
                        .map { it.asString() }
                        .filter { !ignoreEmpty || it.isNotEmpty() }
                    EvalVal.Str(parts.joinToString(delim))
                }
                "VALUE" -> {
                    val raw = argMatrices.getOrNull(0)?.first?.asString().orEmpty().trim().replace("$", "").replace(",", "")
                    val num = raw.toDoubleOrNull() ?: return EvalVal.Err("#VALUE!")
                    EvalVal.Num(num)
                }

                else -> EvalVal.Err("#NAME?")
            }
        }

        private fun parseDateSerial(value: EvalVal?): Double? {
            if (value == null) return null
            value.asDoubleOrNull()?.let { return it }
            val text = value.asString().trim()
            val match = Regex("^(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})$").matchEntire(text) ?: return null
            val y = match.groupValues[1].toIntOrNull() ?: return null
            val m = match.groupValues[2].toIntOrNull() ?: return null
            val d = match.groupValues[3].toIntOrNull() ?: return null
            if (m !in 1..12 || d !in 1..31) return null
            return CellData.ymdToExcelSerial(y, m, d)
        }
    }
}
