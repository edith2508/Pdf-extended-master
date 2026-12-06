package com.example.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.example.domain.model.*
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class PdfAdvancedStudioEngine {

    /**
     * Tool 39: True rasterized Secure Redaction. Renders pages at high resolution, burns solid black
     * or custom fill rectangles over sensitive coordinate regions, burns optional text labels,
     * and encodes flattened secure JPEG page images into a pristine non-searchable PDF.
     */
    suspend fun applySecureRedaction(
        inputFile: File,
        outputFile: File,
        redactions: List<RedactionBox>,
        fillColorArgb: Int = Color.BLACK,
        burnLabel: Boolean = true,
        password: String? = null,
        onProgress: (Float) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            require(redactions.isNotEmpty()) { "Add at least one redaction region before applying." }
            val byPage = redactions.groupBy { it.pageIndex }
            var redactedPageCount = 0

            PDDocument.load(inputFile, password ?: "").use { src ->
                val renderer = PDFRenderer(src)
                PDDocument().use { dst ->
                    val total = src.numberOfPages
                    for (pageIdx in 0 until total) {
                        val pageBoxes = byPage[pageIdx]
                        if (pageBoxes.isNullOrEmpty()) {
                            dst.importPage(src.getPage(pageIdx))
                        } else {
                            val srcBox = src.getPage(pageIdx).cropBox ?: src.getPage(pageIdx).mediaBox
                            val bitmap = renderer.renderImageWithDPI(pageIdx, 200f)
                            val mutable = bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
                            bitmap.recycle()
                            val canvas = Canvas(mutable)
                            val fillPaint = Paint().apply {
                                color = fillColorArgb
                                style = Paint.Style.FILL
                                isAntiAlias = true
                            }
                            val textPaint = Paint().apply {
                                color = Color.WHITE
                                isAntiAlias = true
                                textAlign = Paint.Align.CENTER
                            }
                            pageBoxes.forEach { box ->
                                val left = (box.xRatio.coerceIn(0f, 1f)) * mutable.width
                                val top = (box.yRatio.coerceIn(0f, 1f)) * mutable.height
                                val right = ((box.xRatio + box.widthRatio).coerceIn(0f, 1f)) * mutable.width
                                val bottom = ((box.yRatio + box.heightRatio).coerceIn(0f, 1f)) * mutable.height
                                canvas.drawRect(left, top, right, bottom, fillPaint)
                                if (burnLabel && box.label.isNotBlank() && (bottom - top) >= 24f) {
                                    textPaint.textSize = ((bottom - top) * 0.42f).coerceIn(14f, 44f)
                                    canvas.drawText(
                                        box.label,
                                        (left + right) / 2f,
                                        (top + bottom) / 2f + textPaint.textSize * 0.35f,
                                        textPaint
                                    )
                                }
                            }
                            val newPage = PDPage(PDRectangle(srcBox.width, srcBox.height))
                            dst.addPage(newPage)
                            val pdImg = JPEGFactory.createFromImage(dst, mutable, 0.92f)
                            PDPageContentStream(dst, newPage).use { cs ->
                                cs.drawImage(pdImg, 0f, 0f, srcBox.width, srcBox.height)
                            }
                            mutable.recycle()
                            redactedPageCount++
                        }
                        onProgress((pageIdx + 1).toFloat() / total.coerceAtLeast(1))
                    }
                    PdfValidationAndIo.saveAndValidate(dst, outputFile)
                }
            }
            Result.success(redactedPageCount)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Tool 40: N-Up imposition (2-up side-by-side landscape or 4-up 2x2 portrait) preserving vector quality.
     */
    suspend fun createNUpPdf(
        inputFile: File,
        outputFile: File,
        pagesPerSheet: Int = 2, // 2 or 4
        drawBorders: Boolean = true,
        password: String? = null,
        onProgress: (Float) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val cols = 2
            val rows = if (pagesPerSheet == 4) 2 else 1
            val perSheet = cols * rows
            val sheetRect = if (perSheet == 2) {
                PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width) // Landscape A4
            } else {
                PDRectangle.A4 // Portrait A4 for 2x2
            }
            val margin = 24f
            val gap = 14f
            val cellW = (sheetRect.width - margin * 2 - gap * (cols - 1)) / cols
            val cellH = (sheetRect.height - margin * 2 - gap * (rows - 1)) / rows

            var sheetsCreated = 0
            PDDocument.load(inputFile, password ?: "").use { src ->
                val total = src.numberOfPages
                require(total > 0) { "Source PDF has no pages." }
                PDDocument().use { dst ->
                    val layerUtil = LayerUtility(dst)
                    var pageIdx = 0
                    while (pageIdx < total) {
                        val outPage = PDPage(sheetRect)
                        dst.addPage(outPage)
                        sheetsCreated++
                        PDPageContentStream(dst, outPage).use { cs ->
                            for (slot in 0 until perSheet) {
                                if (pageIdx + slot >= total) break
                                val form = layerUtil.importPageAsForm(src, pageIdx + slot)
                                val srcBox = form.bBox ?: PDRectangle.A4
                                val col = slot % cols
                                val row = slot / cols
                                val cellX = margin + col * (cellW + gap)
                                val cellY = sheetRect.height - margin - (row + 1) * cellH - row * gap

                                val scale = minOf(cellW / srcBox.width.coerceAtLeast(1f), cellH / srcBox.height.coerceAtLeast(1f))
                                val drawW = srcBox.width * scale
                                val drawH = srcBox.height * scale
                                val dx = cellX + (cellW - drawW) / 2f
                                val dy = cellY + (cellH - drawH) / 2f

                                cs.saveGraphicsState()
                                cs.transform(Matrix(scale, 0f, 0f, scale, dx, dy))
                                cs.drawForm(form)
                                cs.restoreGraphicsState()

                                if (drawBorders) {
                                    cs.setStrokingColor(190, 196, 204)
                                    cs.setLineWidth(0.75f)
                                    cs.addRect(dx, dy, drawW, drawH)
                                    cs.stroke()
                                }
                            }
                        }
                        pageIdx += perSheet
                        onProgress(pageIdx.coerceAtMost(total).toFloat() / total)
                    }
                    PdfValidationAndIo.saveAndValidate(dst, outputFile)
                }
            }
            Result.success(sheetsCreated)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Tool 41: Extract text lines from a PDF into a structured RFC-4180 CSV file.
     */
    suspend fun pdfToCsv(
        inputFile: File,
        outputCsv: File,
        password: String? = null
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val rows = mutableListOf<List<String>>()
            PDDocument.load(inputFile, password ?: "").use { doc ->
                val stripper = PDFTextStripper().apply { sortByPosition = true }
                for (p in 1..doc.numberOfPages) {
                    stripper.startPage = p
                    stripper.endPage = p
                    val pageText = stripper.getText(doc)
                    pageText.lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach { line ->
                            val cells = if (line.contains('\t')) {
                                line.split('\t').map { it.trim() }
                            } else if (line.contains("  ")) {
                                line.split(Regex("\\s{2,}")).map { it.trim() }
                            } else {
                                listOf("Page $p", line)
                            }
                            rows += cells
                        }
                }
            }
            val csvText = buildString {
                rows.forEach { row ->
                    appendLine(row.joinToString(",") { escapeCsv(it) })
                }
            }
            outputCsv.writeText(csvText, Charsets.UTF_8)
            Result.success(rows.size)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Tool 41b: Render a CSV file into a clean, multi-page tabular PDF document.
     */
    suspend fun csvToPdf(
        inputCsv: File,
        outputPdf: File,
        title: String = inputCsv.nameWithoutExtension
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val rawLines = inputCsv.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            require(rawLines.isNotEmpty()) { "CSV file is empty." }
            val parsedRows = rawLines.map { parseCsvLine(it) }
            val colCount = parsedRows.maxOf { it.size }.coerceIn(1, 12)
            val useLandscape = colCount > 5
            val pageRect = if (useLandscape) {
                PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width)
            } else {
                PDRectangle.A4
            }
            val margin = 32f
            val tableW = pageRect.width - margin * 2
            val colW = tableW / colCount
            val rowH = 20f

            var pagesCreated = 0
            PDDocument().use { doc ->
                var rowIdx = 0
                while (rowIdx < parsedRows.size) {
                    val page = PDPage(pageRect)
                    doc.addPage(page)
                    pagesCreated++
                    PDPageContentStream(doc, page).use { cs ->
                        var y = pageRect.height - margin
                        if (pagesCreated == 1) {
                            cs.beginText()
                            cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                            cs.setNonStrokingColor(16, 42, 67)
                            cs.newLineAtOffset(margin, y - 12f)
                            cs.showText(sanitizePdfText(title.take(80)))
                            cs.endText()
                            y -= 28f
                        }

                        while (rowIdx < parsedRows.size && y - rowH >= margin) {
                            val row = parsedRows[rowIdx]
                            val isHeader = rowIdx == 0
                            if (isHeader) {
                                cs.setNonStrokingColor(16, 42, 67)
                                cs.addRect(margin, y - rowH, tableW, rowH)
                                cs.fill()
                            } else if (rowIdx % 2 == 0) {
                                cs.setNonStrokingColor(244, 246, 248)
                                cs.addRect(margin, y - rowH, tableW, rowH)
                                cs.fill()
                            }
                            cs.setStrokingColor(215, 222, 230)
                            cs.setLineWidth(0.5f)
                            cs.addRect(margin, y - rowH, tableW, rowH)
                            cs.stroke()

                            val maxChars = (colW / 5.4f).toInt().coerceAtLeast(6)
                            for (c in 0 until colCount) {
                                val cellText = sanitizePdfText(row.getOrNull(c).orEmpty().take(maxChars))
                                cs.beginText()
                                cs.setFont(if (isHeader) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, 8.5f)
                                if (isHeader) cs.setNonStrokingColor(255, 255, 255) else cs.setNonStrokingColor(30, 41, 59)
                                cs.newLineAtOffset(margin + c * colW + 4f, y - rowH + 6f)
                                cs.showText(cellText)
                                cs.endText()
                            }
                            y -= rowH
                            rowIdx++
                        }
                    }
                }
                PdfValidationAndIo.saveAndValidate(doc, outputPdf)
            }
            Result.success(pagesCreated)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Tool 42: Local Preflight & Accessibility Audit.
     */
    suspend fun auditPdfAccessibility(
        inputFile: File,
        password: String? = null
    ): Result<AccessibilityAuditReport> = withContext(Dispatchers.IO) {
        try {
            val checks = mutableListOf<AccessibilityCheckItem>()
            val scannedNoText = mutableListOf<Int>()
            var pageCount = 0

            PDDocument.load(inputFile, password ?: "").use { doc ->
                pageCount = doc.numberOfPages
                val info = doc.documentInformation
                val catalog = doc.documentCatalog

                val hasTitle = !info?.title.isNullOrBlank()
                checks += AccessibilityCheckItem(
                    title = "Document Title Metadata",
                    status = if (hasTitle) "PASS" else "WARN",
                    detail = if (hasTitle) "Title set: \"${info.title}\"" else "Missing document title."
                )

                val lang = catalog.language
                checks += AccessibilityCheckItem(
                    title = "Primary Document Language",
                    status = if (!lang.isNullOrBlank()) "PASS" else "WARN",
                    detail = if (!lang.isNullOrBlank()) "Language tag declared: $lang" else "No language tag declared."
                )

                val isMarked = catalog.markInfo?.isMarked == true && catalog.structureTreeRoot != null
                checks += AccessibilityCheckItem(
                    title = "Tagged PDF Structure Tree",
                    status = if (isMarked) "PASS" else "WARN",
                    detail = if (isMarked) "Tagged structure tree present." else "Untagged PDF."
                )

                val stripper = PDFTextStripper()
                val sizes = mutableSetOf<String>()
                for (p in 1..pageCount) {
                    stripper.startPage = p
                    stripper.endPage = p
                    val txt = runCatching { stripper.getText(doc).trim() }.getOrDefault("")
                    if (txt.length < 4) scannedNoText += p
                    val box = doc.getPage(p - 1).mediaBox
                    sizes += "${box.width.toInt()}×${box.height.toInt()}"
                }

                checks += AccessibilityCheckItem(
                    title = "Selectable Text Layer",
                    status = when {
                        scannedNoText.isEmpty() -> "PASS"
                        scannedNoText.size < pageCount -> "WARN"
                        else -> "FAIL"
                    },
                    detail = if (scannedNoText.isEmpty()) "All $pageCount page(s) have selectable text." else "${scannedNoText.size} page(s) lack text."
                )

                checks += AccessibilityCheckItem(
                    title = "Page Geometry Consistency",
                    status = if (sizes.size <= 1) "PASS" else "WARN",
                    detail = if (sizes.size <= 1) "Uniform page size." else "Mixed page dimensions."
                )

                val perm = doc.currentAccessPermission
                val accessAllowed = !doc.isEncrypted || perm.canExtractForAccessibility()
                checks += AccessibilityCheckItem(
                    title = "Assistive Access Permissions",
                    status = if (accessAllowed) "PASS" else "FAIL",
                    detail = if (accessAllowed) "Screen-reader text access permitted." else "Restricted by encryption."
                )
            }

            val totalWeight = checks.size * 100
            val earned = checks.sumOf { when (it.status) { "PASS" -> 100; "WARN" -> 55; else -> 0 } }
            val score = if (totalWeight > 0) (earned * 100) / totalWeight else 100

            Result.success(
                AccessibilityAuditReport(
                    fileName = inputFile.name,
                    pageCount = pageCount,
                    scorePercent = score,
                    checks = checks,
                    scannedPagesWithoutText = scannedNoText
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun escapeCsv(value: String): String {
        val needsQuotes = value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')
        return if (needsQuotes) "\"${value.replace("\"", "\"\"")}\"" else value
    }

    private fun parseCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> {
                    sb.append('"')
                    i++
                }
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    result += sb.toString().trim()
                    sb.clear()
                }
                else -> sb.append(ch)
            }
            i++
        }
        result += sb.toString().trim()
        return result
    }

    private fun sanitizePdfText(input: String): String =
        input.replace(Regex("[^\\x20-\\x7E]"), " ")
}
