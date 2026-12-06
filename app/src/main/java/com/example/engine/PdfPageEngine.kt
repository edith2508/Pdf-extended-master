package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import com.example.domain.model.*
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

data class ImagePageInput(
    val filePath: String,
    val rotationDegrees: Int = 0,
    val cropLeftRatio: Float = 0f,
    val cropTopRatio: Float = 0f,
    val cropRightRatio: Float = 1f,
    val cropBottomRatio: Float = 1f
)

data class MergeSourceSpec(
    val filePath: String,
    val fileName: String,
    val pageSelectionSpec: String = "all"
)

enum class SplitMode(val label: String) {
    BY_RANGES("Custom Page Ranges (e.g., 1-3, 4-6)"),
    EVERY_PAGE("Split Every Page into Single PDFs"),
    SELECTED_PAGES("Extract Selected Pages as One PDF"),
    EQUAL_GROUPS("Split into Equal Page Groups"),
    FIXED_INTERVAL("Split at Fixed Page Interval")
}

class PdfPageEngine {

    /**
     * Tools 1 & 2: Create PDF / Image to PDF (supports multiple images, rotate, crop,
     * page size, orientation, margin, JPEG quality, and single or separate output PDFs).
     */
    suspend fun imagesToPdf(
        images: List<ImagePageInput>,
        outputFilesProvider: (index: Int) -> File,
        pageSize: PageSizePreset = PageSizePreset.A4,
        orientation: PageOrientation = PageOrientation.AUTO,
        marginPt: Float = 24f,
        jpegQuality: Int = 85,
        separatePdfs: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): List<File> = withContext(Dispatchers.IO) {
        require(images.isNotEmpty()) { "Select at least one image." }
        val outputs = mutableListOf<File>()

        if (separatePdfs) {
            images.forEachIndexed { idx, imgInput ->
                ensureActive()
                val outFile = outputFilesProvider(idx)
                PDDocument().use { doc ->
                    addImagePage(doc, imgInput, pageSize, orientation, marginPt, jpegQuality)
                    PdfValidationAndIo.saveAndValidate(doc, outFile)
                }
                outputs.add(outFile)
                onProgress((idx + 1f) / images.size)
            }
        } else {
            val outFile = outputFilesProvider(0)
            PDDocument().use { doc ->
                images.forEachIndexed { idx, imgInput ->
                    ensureActive()
                    addImagePage(doc, imgInput, pageSize, orientation, marginPt, jpegQuality)
                    onProgress((idx + 1f) / images.size)
                }
                PdfValidationAndIo.saveAndValidate(doc, outFile)
            }
            outputs.add(outFile)
        }
        outputs
    }

    private fun addImagePage(
        doc: PDDocument,
        input: ImagePageInput,
        pageSize: PageSizePreset,
        orientation: PageOrientation,
        marginPt: Float,
        jpegQuality: Int
    ) {
        val raw = decodeDownsampledBitmap(File(input.filePath), maxDim = 2200)
            ?: error("Could not decode image: ${File(input.filePath).name}")
        val cropped = applyCropAndRotate(raw, input)
        if (cropped !== raw) raw.recycle()

        val imgW = cropped.width.toFloat().coerceAtLeast(1f)
        val imgH = cropped.height.toFloat().coerceAtLeast(1f)

        val rect = when (pageSize) {
            PageSizePreset.FIT_IMAGE -> PDRectangle(imgW * 0.72f, imgH * 0.72f)
            else -> {
                val portrait = PDRectangle(pageSize.widthPt, pageSize.heightPt)
                val landscape = PDRectangle(pageSize.heightPt, pageSize.widthPt)
                when (orientation) {
                    PageOrientation.PORTRAIT -> portrait
                    PageOrientation.LANDSCAPE -> landscape
                    PageOrientation.AUTO -> if (imgW > imgH) landscape else portrait
                }
            }
        }

        val page = PDPage(rect)
        doc.addPage(page)

        val pdImage = if (jpegQuality >= 98) {
            LosslessFactory.createFromImage(doc, cropped)
        } else {
            JPEGFactory.createFromImage(doc, cropped, (jpegQuality / 100f).coerceIn(0.25f, 0.98f))
        }
        cropped.recycle()

        val availW = (rect.width - marginPt * 2f).coerceAtLeast(24f)
        val availH = (rect.height - marginPt * 2f).coerceAtLeast(24f)
        val scale = min(availW / imgW, availH / imgH)
        val drawW = imgW * scale
        val drawH = imgH * scale
        val drawX = (rect.width - drawW) / 2f
        val drawY = (rect.height - drawH) / 2f

        PDPageContentStream(doc, page).use { cs ->
            cs.drawImage(pdImage, drawX, drawY, drawW, drawH)
        }
    }

    private fun decodeDownsampledBitmap(file: File, maxDim: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        var sample = 1
        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
    }

    private fun applyCropAndRotate(src: Bitmap, input: ImagePageInput): Bitmap {
        val left = (src.width * input.cropLeftRatio.coerceIn(0f, 0.9f)).roundToInt()
        val top = (src.height * input.cropTopRatio.coerceIn(0f, 0.9f)).roundToInt()
        val right = (src.width * input.cropRightRatio.coerceIn(0.1f, 1f)).roundToInt().coerceAtLeast(left + 10)
        val bottom = (src.height * input.cropBottomRatio.coerceIn(0.1f, 1f)).roundToInt().coerceAtLeast(top + 10)
        val cropW = (right - left).coerceAtMost(src.width - left).coerceAtLeast(1)
        val cropH = (bottom - top).coerceAtMost(src.height - top).coerceAtLeast(1)

        val matrix = Matrix()
        val rot = ((input.rotationDegrees % 360) + 360) % 360
        if (rot != 0) matrix.postRotate(rot.toFloat())

        return if (left > 0 || top > 0 || cropW < src.width || cropH < src.height || rot != 0) {
            Bitmap.createBitmap(src, left, top, cropW, cropH, matrix, true)
        } else {
            src
        }
    }

    /**
     * Tool 1 helper: Create a clean multi-page PDF from plain text / markdown files.
     */
    suspend fun textToPdf(
        title: String,
        bodyText: String,
        outputFile: File,
        pageSize: PageSizePreset = PageSizePreset.A4,
        marginPt: Float = 48f
    ): File = withContext(Dispatchers.IO) {
        val rect = if (pageSize == PageSizePreset.FIT_IMAGE) PDRectangle.A4
        else PDRectangle(pageSize.widthPt, pageSize.heightPt)

        PDDocument().use { doc ->
            doc.documentInformation.title = title
            doc.documentInformation.creator = "PDF Master"
            val font = PDType1Font.HELVETICA
            val bold = PDType1Font.HELVETICA_BOLD
            val fontSize = 11f
            val leading = 15.5f
            val maxWidth = rect.width - marginPt * 2f

            val lines = mutableListOf<Pair<String, Boolean>>()
            if (title.isNotBlank()) {
                lines.add(PdfValidationAndIo.sanitizeWinAnsi(title) to true)
                lines.add("" to false)
            }
            for (rawPara in bodyText.replace("\r\n", "\n").split("\n")) {
                val safe = PdfValidationAndIo.sanitizeWinAnsi(rawPara)
                if (safe.isBlank()) {
                    lines.add("" to false)
                } else {
                    wrapTextLine(safe, font, fontSize, maxWidth).forEach { lines.add(it to false) }
                }
            }
            if (lines.isEmpty()) lines.add(" " to false)

            var idx = 0
            while (idx < lines.size) {
                val page = PDPage(rect)
                doc.addPage(page)
                var y = rect.height - marginPt
                PDPageContentStream(doc, page).use { cs ->
                    while (idx < lines.size && y > marginPt + leading) {
                        val (line, isHeading) = lines[idx]
                        if (line.isNotEmpty()) {
                            cs.beginText()
                            cs.setFont(if (isHeading) bold else font, if (isHeading) 16f else fontSize)
                            cs.newLineAtOffset(marginPt, y)
                            cs.showText(line)
                            cs.endText()
                        }
                        y -= if (isHeading) 22f else leading
                        idx++
                    }
                }
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
        outputFile
    }

    /**
     * Tool 3: PDF to Image (renders selected/all pages to PNG, JPEG, or WebP at chosen DPI).
     */
    suspend fun pdfToImages(
        sourceFile: File,
        outputDir: File,
        pageSelectionSpec: String = "all",
        format: ImageExportFormat = ImageExportFormat.PNG,
        dpi: Int = 150,
        quality: Int = 90,
        password: String = "",
        onProgress: (Float) -> Unit = {}
    ): List<File> = withContext(Dispatchers.IO) {
        outputDir.mkdirs()
        val totalPages = PDDocument.load(sourceFile, password).use { it.numberOfPages }
        val pages = PdfValidationAndIo.parsePageSelection(pageSelectionSpec, totalPages)
        require(pages.isNotEmpty()) { "No valid pages selected." }

        val targetWidth = ((dpi / 72f) * 595f).roundToInt().coerceIn(400, 2400)
        val outFiles = mutableListOf<File>()
        val baseName = sourceFile.nameWithoutExtension

        pages.forEachIndexed { i, pageIdx ->
            ensureActive()
            val bmp = PdfValidationAndIo.renderPageBitmap(sourceFile, pageIdx, targetWidth, password)
                ?: error("Failed to render page ${pageIdx + 1}.")
            val outFile = File(outputDir, "${baseName}_page_${pageIdx + 1}.${format.ext}")
            FileOutputStream(outFile).use { fos ->
                val compressFmt = when (format) {
                    ImageExportFormat.PNG -> Bitmap.CompressFormat.PNG
                    ImageExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
                    ImageExportFormat.WEBP -> Bitmap.CompressFormat.WEBP
                }
                bmp.compress(compressFmt, quality.coerceIn(30, 100), fos)
            }
            outFiles.add(outFile)
            onProgress((i + 1f) / pages.size)
        }
        outFiles
    }

    /**
     * Tool 12: Merge PDF with document ordering & page-level selection.
     */
    suspend fun mergePdfs(
        sources: List<MergeSourceSpec>,
        outputFile: File,
        onProgress: (Float) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        require(sources.size >= 2) { "Select at least two PDF documents to merge." }
        val tempParts = mutableListOf<File>()
        try {
            val merger = PDFMergerUtility()
            merger.destinationFileName = outputFile.absolutePath

            sources.forEachIndexed { idx, spec ->
                ensureActive()
                val srcFile = File(spec.filePath)
                if (spec.pageSelectionSpec.isBlank() || spec.pageSelectionSpec.equals("all", true)) {
                    merger.addSource(srcFile)
                } else {
                    // Extract selected pages into a temp part preserving page dimensions/orientation
                    val part = File(outputFile.parentFile, ".merge_part_${idx}_${System.currentTimeMillis()}.pdf")
                    extractPages(srcFile, part, spec.pageSelectionSpec)
                    tempParts.add(part)
                    merger.addSource(part)
                }
                onProgress((idx + 0.5f) / sources.size)
            }
            val tempMerged = File(outputFile.parentFile, ".tmp_merged_${System.currentTimeMillis()}.pdf")
            merger.destinationFileName = tempMerged.absolutePath
            merger.mergeDocuments(null)

            // Validate merged PDF
            PDDocument.load(tempMerged).use { checkDoc ->
                check(checkDoc.numberOfPages > 0) { "Merged PDF has 0 pages." }
            }
            if (outputFile.exists()) outputFile.delete()
            if (!tempMerged.renameTo(outputFile)) {
                tempMerged.copyTo(outputFile, overwrite = true)
                tempMerged.delete()
            }
            onProgress(1f)
            outputFile
        } finally {
            tempParts.forEach { runCatching { it.delete() } }
        }
    }

    /**
     * Tool 13: Split PDF (ranges, every page, selected pages, equal groups, or fixed interval).
     */
    suspend fun splitPdf(
        sourceFile: File,
        outputFileProvider: (partLabel: String) -> File,
        mode: SplitMode,
        rangeSpec: String = "1-2",
        groupOrIntervalCount: Int = 2,
        password: String = "",
        onProgress: (Float) -> Unit = {}
    ): List<File> = withContext(Dispatchers.IO) {
        val outputs = mutableListOf<File>()
        PDDocument.load(sourceFile, password).use { srcDoc ->
            val total = srcDoc.numberOfPages
            require(total > 0) { "Source PDF has no pages." }

            val chunks: List<Pair<String, List<Int>>> = when (mode) {
                SplitMode.EVERY_PAGE -> (0 until total).map { "p${it + 1}" to listOf(it) }
                SplitMode.SELECTED_PAGES -> {
                    val selected = PdfValidationAndIo.parsePageSelection(rangeSpec, total)
                    require(selected.isNotEmpty()) { "Enter valid page numbers to split." }
                    listOf("selected" to selected)
                }
                SplitMode.BY_RANGES -> {
                    val groups = rangeSpec.split(";").flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }
                    val parsed = groups.mapIndexedNotNull { idx, token ->
                        val pages = PdfValidationAndIo.parsePageSelection(token, total)
                        if (pages.isEmpty()) null else "part${idx + 1}_${token.replace("-", "to")}" to pages
                    }
                    require(parsed.isNotEmpty()) { "Enter valid page ranges such as 1-3, 4-6." }
                    parsed
                }
                SplitMode.FIXED_INTERVAL -> {
                    val step = groupOrIntervalCount.coerceIn(1, total)
                    (0 until total step step).mapIndexed { idx, start ->
                        val end = min(start + step, total)
                        "part${idx + 1}_p${start + 1}to$end" to (start until end).toList()
                    }
                }
                SplitMode.EQUAL_GROUPS -> {
                    val groups = groupOrIntervalCount.coerceIn(1, total)
                    val baseSize = total / groups
                    val remainder = total % groups
                    val res = mutableListOf<Pair<String, List<Int>>>()
                    var cursor = 0
                    for (g in 0 until groups) {
                        val size = baseSize + if (g < remainder) 1 else 0
                        if (size > 0) {
                            res.add("group${g + 1}_p${cursor + 1}to${cursor + size}" to (cursor until cursor + size).toList())
                            cursor += size
                        }
                    }
                    res
                }
            }

            chunks.forEachIndexed { idx, (label, indices) ->
                ensureActive()
                val outFile = outputFileProvider(label)
                PDDocument().use { partDoc ->
                    for (pIdx in indices) {
                        partDoc.importPage(srcDoc.getPage(pIdx))
                    }
                    PdfValidationAndIo.saveAndValidate(partDoc, outFile)
                }
                outputs.add(outFile)
                onProgress((idx + 1f) / chunks.size)
            }
        }
        outputs
    }

    /**
     * Tool 14: Delete selected pages safely into a new PDF.
     */
    suspend fun deletePages(
        sourceFile: File,
        outputFile: File,
        pagesToDeleteZeroBased: Set<Int>,
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        PDDocument.load(sourceFile, password).use { doc ->
            val total = doc.numberOfPages
            val remaining = (0 until total).filter { it !in pagesToDeleteZeroBased }
            require(remaining.isNotEmpty()) { "Cannot delete all pages—at least one page must remain." }
            PDDocument().use { newDoc ->
                newDoc.documentInformation = doc.documentInformation
                for (p in remaining) newDoc.importPage(doc.getPage(p))
                PdfValidationAndIo.saveAndValidate(newDoc, outputFile)
            }
        }
    }

    /**
     * Tool 15: Reorder pages using an explicit 0-based page order list.
     */
    suspend fun reorderPages(
        sourceFile: File,
        outputFile: File,
        newOrderZeroBased: List<Int>,
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        PDDocument.load(sourceFile, password).use { doc ->
            require(newOrderZeroBased.isNotEmpty()) { "Page order cannot be empty." }
            PDDocument().use { outDoc ->
                outDoc.documentInformation = doc.documentInformation
                for (idx in newOrderZeroBased) {
                    if (idx in 0 until doc.numberOfPages) {
                        outDoc.importPage(doc.getPage(idx))
                    }
                }
                PdfValidationAndIo.saveAndValidate(outDoc, outputFile)
            }
        }
    }

    /**
     * Tool 16: Extract selected pages (preserving custom order if provided) without altering original.
     */
    suspend fun extractPages(
        sourceFile: File,
        outputFile: File,
        pageSelectionSpec: String,
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        PDDocument.load(sourceFile, password).use { doc ->
            val indices = PdfValidationAndIo.parsePageSelection(pageSelectionSpec, doc.numberOfPages)
            require(indices.isNotEmpty()) { "No valid pages selected for extraction." }
            PDDocument().use { outDoc ->
                outDoc.documentInformation = doc.documentInformation
                for (idx in indices) outDoc.importPage(doc.getPage(idx))
                PdfValidationAndIo.saveAndValidate(outDoc, outputFile)
            }
        }
    }

    /**
     * Tool 17: Rotate individual or ranged pages by 90°, 180°, or 270°.
     */
    suspend fun rotatePages(
        sourceFile: File,
        outputFile: File,
        pageRotationsDegrees: Map<Int, Int>, // pageIndex -> delta degrees
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        PDDocument.load(sourceFile, password).use { doc ->
            for ((idx, delta) in pageRotationsDegrees) {
                if (idx in 0 until doc.numberOfPages) {
                    val page = doc.getPage(idx)
                    val current = page.rotation
                    page.rotation = ((current + delta) % 360 + 360) % 360
                }
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
    }

    /**
     * Tool 18: Non-destructive page CropBox update using ratio insets or numeric margins.
     */
    suspend fun cropPages(
        sourceFile: File,
        outputFile: File,
        pageIndices: List<Int>,
        leftInsetRatio: Float,
        topInsetRatio: Float,
        rightInsetRatio: Float,
        bottomInsetRatio: Float,
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        require(leftInsetRatio + rightInsetRatio < 0.92f && topInsetRatio + bottomInsetRatio < 0.92f) {
            "Crop margins leave too little page area."
        }
        PDDocument.load(sourceFile, password).use { doc ->
            val targets = if (pageIndices.isEmpty()) (0 until doc.numberOfPages).toList() else pageIndices
            for (idx in targets) {
                if (idx !in 0 until doc.numberOfPages) continue
                val page = doc.getPage(idx)
                val base = page.cropBox ?: page.mediaBox
                val newLlx = base.lowerLeftX + base.width * leftInsetRatio.coerceIn(0f, 0.45f)
                val newUry = base.upperRightY - base.height * topInsetRatio.coerceIn(0f, 0.45f)
                val newUrx = base.upperRightX - base.width * rightInsetRatio.coerceIn(0f, 0.45f)
                val newLly = base.lowerLeftY + base.height * bottomInsetRatio.coerceIn(0f, 0.45f)
                page.cropBox = PDRectangle(newLlx, newLly, (newUrx - newLlx).coerceAtLeast(36f), (newUry - newLly).coerceAtLeast(36f))
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
    }

    /**
     * Tool 19: Analyze blank & faint-mark pages using real rendered pixel ink density + extracted text count.
     * Sensitivity 0.0 (strictly empty) .. 1.0 (sensitive to faint scans/marks).
     */
    suspend fun analyzeBlankPages(
        sourceFile: File,
        sensitivity: Float = 0.35f,
        password: String = "",
        onProgress: (Float) -> Unit = {}
    ): List<BlankPageAnalysis> = withContext(Dispatchers.IO) {
        val results = mutableListOf<BlankPageAnalysis>()
        PDDocument.load(sourceFile, password).use { doc ->
            val total = doc.numberOfPages
            val stripper = PDFTextStripper()
            val blankThreshold = 0.002f + sensitivity * 0.012f
            val faintThreshold = blankThreshold * 3.2f

            for (i in 0 until total) {
                ensureActive()
                stripper.startPage = i + 1
                stripper.endPage = i + 1
                val textChars = runCatching { stripper.getText(doc).replace(Regex("\\s+"), "").length }.getOrDefault(0)
                val bmp = PdfValidationAndIo.renderPageBitmap(sourceFile, i, targetWidthPx = 180, password = password)
                val inkRatio = if (bmp != null) computeNonWhiteRatio(bmp) else if (textChars == 0) 0f else 0.05f

                val classification = when {
                    textChars == 0 && inkRatio <= blankThreshold -> BlankClassification.GENUINELY_BLANK
                    textChars <= 15 && inkRatio <= faintThreshold -> BlankClassification.FAINT_MARKS
                    else -> BlankClassification.HAS_CONTENT
                }
                results.add(
                    BlankPageAnalysis(
                        pageIndex = i,
                        inkRatio = inkRatio,
                        charCount = textChars,
                        classification = classification,
                        selectedForDeletion = classification == BlankClassification.GENUINELY_BLANK
                    )
                )
                onProgress((i + 1f) / total.coerceAtLeast(1))
            }
        }
        results
    }

    private fun computeNonWhiteRatio(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return 0f
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var nonWhite = 0
        for (px in pixels) {
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            val lum = (0.299f * r + 0.587f * g + 0.114f * b)
            if (lum < 238f) nonWhite++
        }
        return nonWhite.toFloat() / pixels.size
    }

    companion object {
        fun wrapTextLine(text: String, font: PDType1Font, fontSize: Float, maxWidth: Float): List<String> {
            val words = text.split(" ")
            val result = mutableListOf<String>()
            var current = StringBuilder()
            for (word in words) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                val w = runCatching { font.getStringWidth(candidate) / 1000f * fontSize }.getOrDefault(candidate.length * fontSize * 0.55f)
                if (w <= maxWidth || current.isEmpty()) {
                    current = StringBuilder(candidate)
                } else {
                    result.add(current.toString())
                    current = StringBuilder(word)
                }
            }
            if (current.isNotEmpty()) result.add(current.toString())
            return result
        }
    }
}
