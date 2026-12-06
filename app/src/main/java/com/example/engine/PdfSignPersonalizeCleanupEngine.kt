package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.example.domain.model.*
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PdfSignPersonalizeCleanupEngine {

    /**
     * Tool 27: Apply handwritten visual signature PNG onto selected pages at specified normalized coordinates.
     */
    suspend fun applyHandwrittenSignature(
        sourceFile: File,
        outputFile: File,
        signaturePngFile: File,
        pageSelectionSpec: String = "1",
        xRatio: Float = 0.55f,
        yRatio: Float = 0.78f,
        widthRatio: Float = 0.30f,
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        val sigBmp = BitmapFactory.decodeFile(signaturePngFile.absolutePath)
            ?: error("Unable to read handwritten signature image.")
        val aspect = sigBmp.height.toFloat() / sigBmp.width.coerceAtLeast(1)

        PDDocument.load(sourceFile, password).use { doc ->
            val pages = PdfValidationAndIo.parsePageSelection(pageSelectionSpec, doc.numberOfPages)
            require(pages.isNotEmpty()) { "Select at least one valid page." }
            val pdSig = LosslessFactory.createFromImage(doc, sigBmp)
            sigBmp.recycle()

            for (pIdx in pages) {
                val page = doc.getPage(pIdx)
                val box = page.cropBox ?: page.mediaBox
                val drawW = (box.width * widthRatio.coerceIn(0.08f, 0.85f))
                val drawH = (drawW * aspect).coerceAtMost(box.height * 0.45f)
                val drawX = (box.lowerLeftX + xRatio.coerceIn(0f, 0.9f) * box.width)
                    .coerceAtMost(box.upperRightX - drawW)
                val drawY = (box.upperRightY - yRatio.coerceIn(0.05f, 0.95f) * box.height - drawH)
                    .coerceAtLeast(box.lowerLeftY)

                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.drawImage(pdSig, drawX, drawY, drawW, drawH)
                }
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
    }

    /**
     * Tool 28: Watermark PDF — supports Text & Image watermarks, position or tiled repeat,
     * size, rotation, opacity, color, font, foreground/background placement, and page selection.
     */
    suspend fun applyWatermark(
        sourceFile: File,
        outputFile: File,
        text: String,
        imageFile: File? = null,
        position: StampPosition = StampPosition.CENTER,
        fontSizePt: Float = 44f,
        rotationDeg: Float = 45f,
        opacity: Float = 0.25f,
        colorArgb: Long = 0xFFC63226,
        backgroundPlacement: Boolean = false,
        pageSelectionSpec: String = "all",
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        val safeText = PdfValidationAndIo.sanitizeWinAnsi(text.ifBlank { "CONFIDENTIAL" })
        val (r, g, b) = argbToRgb(colorArgb)
        val appendMode = if (backgroundPlacement) {
            PDPageContentStream.AppendMode.PREPEND
        } else {
            PDPageContentStream.AppendMode.APPEND
        }

        PDDocument.load(sourceFile, password).use { doc ->
            val pages = PdfValidationAndIo.parsePageSelection(pageSelectionSpec, doc.numberOfPages)
            val pdImg = imageFile?.takeIf { it.exists() }?.let { file ->
                BitmapFactory.decodeFile(file.absolutePath)?.let { bmp ->
                    val xObj = LosslessFactory.createFromImage(doc, bmp)
                    bmp.recycle()
                    xObj
                }
            }

            for (pIdx in pages) {
                ensureActive()
                val page = doc.getPage(pIdx)
                val box = page.cropBox ?: page.mediaBox
                val gs = PDExtendedGraphicsState().apply {
                    nonStrokingAlphaConstant = opacity.coerceIn(0.05f, 1f)
                    strokingAlphaConstant = opacity.coerceIn(0.05f, 1f)
                }

                PDPageContentStream(doc, page, appendMode, true, true).use { cs ->
                    cs.saveGraphicsState()
                    cs.setGraphicsStateParameters(gs)
                    cs.setNonStrokingColor(r, g, b)

                    val coords = computeWatermarkPoints(box, position)
                    for ((cx, cy) in coords) {
                        cs.saveGraphicsState()
                        val mat = Matrix.getTranslateInstance(cx, cy)
                        mat.concatenate(Matrix.getRotateInstance(Math.toRadians(rotationDeg.toDouble()), 0f, 0f))
                        if (pdImg != null) {
                            val drawW = (fontSizePt * 3.2f).coerceIn(60f, box.width * 0.7f)
                            val drawH = drawW * (pdImg.height.toFloat() / pdImg.width.coerceAtLeast(1))
                            cs.transform(mat)
                            cs.drawImage(pdImg, -drawW / 2f, -drawH / 2f, drawW, drawH)
                        } else {
                            val font = PDType1Font.HELVETICA_BOLD
                            val textW = runCatching { font.getStringWidth(safeText) / 1000f * fontSizePt }.getOrDefault(120f)
                            cs.beginText()
                            cs.setFont(font, fontSizePt)
                            cs.setTextMatrix(mat)
                            cs.newLineAtOffset(-textW / 2f, -fontSizePt * 0.35f)
                            cs.showText(safeText)
                            cs.endText()
                        }
                        cs.restoreGraphicsState()
                    }
                    cs.restoreGraphicsState()
                }
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
    }

    private fun computeWatermarkPoints(box: com.tom_roush.pdfbox.pdmodel.common.PDRectangle, pos: StampPosition): List<Pair<Float, Float>> {
        val m = 72f
        return when (pos) {
            StampPosition.CENTER -> listOf(box.lowerLeftX + box.width / 2f to box.lowerLeftY + box.height / 2f)
            StampPosition.TOP_LEFT -> listOf(box.lowerLeftX + m to box.upperRightY - m)
            StampPosition.TOP_CENTER -> listOf(box.lowerLeftX + box.width / 2f to box.upperRightY - m)
            StampPosition.TOP_RIGHT -> listOf(box.upperRightX - m to box.upperRightY - m)
            StampPosition.BOTTOM_LEFT -> listOf(box.lowerLeftX + m to box.lowerLeftY + m)
            StampPosition.BOTTOM_CENTER -> listOf(box.lowerLeftX + box.width / 2f to box.lowerLeftY + m)
            StampPosition.BOTTOM_RIGHT -> listOf(box.upperRightX - m to box.lowerLeftY + m)
            StampPosition.TILED -> {
                val pts = mutableListOf<Pair<Float, Float>>()
                val cols = 3
                val rows = 4
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        pts.add(
                            box.lowerLeftX + (c + 0.5f) * (box.width / cols) to
                                box.lowerLeftY + (r + 0.5f) * (box.height / rows)
                        )
                    }
                }
                pts
            }
        }
    }

    /**
     * Tool 29: Add Page Numbers with styles, offsets, prefixes, suffixes, exclusions & colors.
     */
    suspend fun addPageNumbers(
        sourceFile: File,
        outputFile: File,
        position: StampPosition = StampPosition.BOTTOM_CENTER,
        style: NumberingStyle = NumberingStyle.ARABIC,
        startNumber: Int = 1,
        startFromPageIndex: Int = 0, // page offset
        prefix: String = "Page ",
        suffix: String = "",
        excludePagesSpec: String = "",
        fontSizePt: Float = 11f,
        colorArgb: Long = 0xFF243B53,
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        val (r, g, b) = argbToRgb(colorArgb)
        PDDocument.load(sourceFile, password).use { doc ->
            val total = doc.numberOfPages
            val excluded = if (excludePagesSpec.isBlank()) emptySet()
            else PdfValidationAndIo.parsePageSelection(excludePagesSpec, total).toSet()
            val font = PDType1Font.HELVETICA
            var runningNum = startNumber

            for (i in 0 until total) {
                if (i < startFromPageIndex || i in excluded) continue
                val page = doc.getPage(i)
                val box = page.cropBox ?: page.mediaBox
                val formatted = formatNumber(runningNum, style)
                val label = PdfValidationAndIo.sanitizeWinAnsi("$prefix$formatted$suffix".replace("{total}", total.toString()))
                val textW = runCatching { font.getStringWidth(label) / 1000f * fontSizePt }.getOrDefault(40f)
                val margin = 28f
                val (x, y) = when (position) {
                    StampPosition.TOP_LEFT -> box.lowerLeftX + margin to box.upperRightY - margin
                    StampPosition.TOP_CENTER -> box.lowerLeftX + (box.width - textW) / 2f to box.upperRightY - margin
                    StampPosition.TOP_RIGHT -> box.upperRightX - margin - textW to box.upperRightY - margin
                    StampPosition.BOTTOM_LEFT -> box.lowerLeftX + margin to box.lowerLeftY + margin
                    StampPosition.BOTTOM_RIGHT -> box.upperRightX - margin - textW to box.lowerLeftY + margin
                    else -> box.lowerLeftX + (box.width - textW) / 2f to box.lowerLeftY + margin
                }
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.setNonStrokingColor(r, g, b)
                    cs.beginText()
                    cs.setFont(font, fontSizePt)
                    cs.newLineAtOffset(x, y)
                    cs.showText(label)
                    cs.endText()
                }
                runningNum++
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
    }

    /**
     * Tool 30: Header & Footer with dynamic {page}, {total}, {date} fields, alignment & first-page exception.
     */
    suspend fun applyHeaderFooter(
        sourceFile: File,
        outputFile: File,
        headerText: String,
        footerText: String,
        alignment: Int = 1, // 0=left, 1=center, 2=right
        fontSizePt: Float = 10f,
        marginPt: Float = 28f,
        skipFirstPage: Boolean = false,
        pageSelectionSpec: String = "all",
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val font = PDType1Font.HELVETICA
        PDDocument.load(sourceFile, password).use { doc ->
            val total = doc.numberOfPages
            val pages = PdfValidationAndIo.parsePageSelection(pageSelectionSpec, total)
            for (pIdx in pages) {
                if (skipFirstPage && pIdx == 0) continue
                val page = doc.getPage(pIdx)
                val box = page.cropBox ?: page.mediaBox
                val resolvedHeader = PdfValidationAndIo.sanitizeWinAnsi(
                    headerText.replace("{page}", "${pIdx + 1}")
                        .replace("{total}", "$total")
                        .replace("{date}", today)
                )
                val resolvedFooter = PdfValidationAndIo.sanitizeWinAnsi(
                    footerText.replace("{page}", "${pIdx + 1}")
                        .replace("{total}", "$total")
                        .replace("{date}", today)
                )
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.setNonStrokingColor(0.22f, 0.25f, 0.30f)
                    if (resolvedHeader.isNotBlank()) {
                        val w = runCatching { font.getStringWidth(resolvedHeader) / 1000f * fontSizePt }.getOrDefault(60f)
                        val x = alignedX(box, marginPt, w, alignment)
                        cs.beginText()
                        cs.setFont(font, fontSizePt)
                        cs.newLineAtOffset(x, box.upperRightY - marginPt)
                        cs.showText(resolvedHeader)
                        cs.endText()
                    }
                    if (resolvedFooter.isNotBlank()) {
                        val w = runCatching { font.getStringWidth(resolvedFooter) / 1000f * fontSizePt }.getOrDefault(60f)
                        val x = alignedX(box, marginPt, w, alignment)
                        cs.beginText()
                        cs.setFont(font, fontSizePt)
                        cs.newLineAtOffset(x, box.lowerLeftY + marginPt)
                        cs.showText(resolvedFooter)
                        cs.endText()
                    }
                }
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
    }

    private fun alignedX(box: com.tom_roush.pdfbox.pdmodel.common.PDRectangle, margin: Float, textW: Float, align: Int): Float =
        when (align) {
            0 -> box.lowerLeftX + margin
            2 -> box.upperRightX - margin - textW
            else -> box.lowerLeftX + (box.width - textW) / 2f
        }

    /**
     * Tool 32: Inspect comments & annotations across all pages.
     */
    suspend fun listComments(sourceFile: File, password: String = ""): List<PdfCommentInfo> =
        withContext(Dispatchers.IO) {
            val items = mutableListOf<PdfCommentInfo>()
            PDDocument.load(sourceFile, password).use { doc ->
                for (pIdx in 0 until doc.numberOfPages) {
                    val anns = doc.getPage(pIdx).annotations
                    anns.forEachIndexed { aIdx, ann ->
                        val subtype = ann.subtype ?: "Annotation"
                        if (subtype == "Widget") return@forEachIndexed // preserve form fields
                        val author = (ann as? PDAnnotationMarkup)?.titlePopup ?: ""
                        items.add(
                            PdfCommentInfo(
                                id = "p${pIdx}_a$aIdx",
                                pageIndex = pIdx,
                                annotationIndex = aIdx,
                                subtype = subtype,
                                author = author.ifBlank { "Unspecified" },
                                contents = ann.contents?.ifBlank { "($subtype markup)" } ?: "($subtype markup)",
                                modifiedDate = ann.modifiedDate ?: ""
                            )
                        )
                    }
                }
            }
            items
        }

    /**
     * Tool 32: Remove selected comments/annotations safely.
     */
    suspend fun removeSelectedComments(
        sourceFile: File,
        outputFile: File,
        selectedCommentIds: Set<String>,
        password: String = ""
    ): Int = withContext(Dispatchers.IO) {
        PDDocument.load(sourceFile, password).use { doc ->
            for (pIdx in 0 until doc.numberOfPages) {
                val page = doc.getPage(pIdx)
                val kept = page.annotations.filterIndexed { aIdx, _ ->
                    "p${pIdx}_a$aIdx" !in selectedCommentIds
                }
                page.annotations = kept.toMutableList()
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
    }

    /**
     * Tools 31 & 33: Remove Hidden Info / Consolidated Clean Up.
     * Removes ONLY the inspected & user-selected categories.
     */
    suspend fun cleanDocument(
        sourceFile: File,
        outputFile: File,
        removeMetadata: Boolean = true,
        removeXmp: Boolean = true,
        removeCommentsAndAnnotations: Boolean = true,
        removeAttachments: Boolean = true,
        removeJavaScriptAndActions: Boolean = true,
        password: String = ""
    ): Pair<Int, List<String>> = withContext(Dispatchers.IO) {
        val actionsTaken = mutableListOf<String>()
        val pages = PDDocument.load(sourceFile, password).use { doc ->
            if (removeMetadata) {
                val info = doc.documentInformation
                info.title = null
                info.author = null
                info.subject = null
                info.keywords = null
                info.creator = null
                info.producer = null
                info.creationDate = null
                info.modificationDate = null
                actionsTaken.add("Cleared document metadata dictionary (Title, Author, Dates, Creator, Producer)")
            }
            if (removeXmp && doc.documentCatalog.metadata != null) {
                doc.documentCatalog.metadata = null
                actionsTaken.add("Removed embedded XMP metadata stream")
            }
            if (removeCommentsAndAnnotations) {
                var removedCount = 0
                for (i in 0 until doc.numberOfPages) {
                    val page = doc.getPage(i)
                    val before = page.annotations.size
                    val kept = page.annotations.filter { it.subtype == "Widget" || it.subtype == "Link" }
                    removedCount += (before - kept.size)
                    page.annotations = kept.toMutableList()
                }
                actionsTaken.add("Removed $removedCount comment/markup annotation(s) (form fields preserved)")
            }
            if (removeAttachments) {
                doc.documentCatalog.names?.let { names ->
                    if (names.embeddedFiles != null) {
                        names.embeddedFiles = null
                        actionsTaken.add("Removed embedded file attachments")
                    }
                }
            }
            if (removeJavaScriptAndActions) {
                doc.documentCatalog.names?.let { names ->
                    if (names.javaScript != null) {
                        names.cosObject.removeItem(com.tom_roush.pdfbox.cos.COSName.JAVA_SCRIPT)
                        actionsTaken.add("Removed document-level JavaScript tree")
                    }
                }
                if (doc.documentCatalog.openAction != null) {
                    doc.documentCatalog.setOpenAction(null)
                    actionsTaken.add("Cleared automatic OpenAction trigger")
                }
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
        pages to actionsTaken
    }

    /**
     * Tool 34: Inspect & extract all embedded images (recursively traversing Form XObjects).
     */
    suspend fun inspectEmbeddedImages(
        sourceFile: File,
        previewDir: File,
        password: String = ""
    ): List<EmbeddedImageInfo> = withContext(Dispatchers.IO) {
        previewDir.mkdirs()
        val results = mutableListOf<EmbeddedImageInfo>()
        var counter = 0

        PDDocument.load(sourceFile, password).use { doc ->
            for (pIdx in 0 until doc.numberOfPages) {
                ensureActive()
                val res = doc.getPage(pIdx).resources ?: continue
                collectImages(res, pIdx, previewDir) { info ->
                    counter++
                    results.add(info.copy(id = "img_$counter"))
                }
            }
        }
        results
    }

    private fun collectImages(
        resources: com.tom_roush.pdfbox.pdmodel.PDResources,
        pageIndex: Int,
        previewDir: File,
        onFound: (EmbeddedImageInfo) -> Unit
    ) {
        for (name in resources.xObjectNames) {
            val xObj = runCatching { resources.getXObject(name) }.getOrNull() ?: continue
            when (xObj) {
                is PDImageXObject -> {
                    val bmp = runCatching { xObj.image }.getOrNull() ?: continue
                    val out = File(previewDir, "extracted_p${pageIndex + 1}_${name.name}_${System.nanoTime()}.png")
                    FileOutputStream(out).use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 100, fos) }
                    val csName = runCatching { xObj.colorSpace?.name ?: "RGB" }.getOrDefault("RGB")
                    onFound(
                        EmbeddedImageInfo(
                            id = name.name,
                            pageIndex = pageIndex,
                            name = "${name.name} (Page ${pageIndex + 1})",
                            width = bmp.width,
                            height = bmp.height,
                            colorSpace = csName,
                            previewPath = out.absolutePath
                        )
                    )
                    bmp.recycle()
                }
                is PDFormXObject -> {
                    xObj.resources?.let { collectImages(it, pageIndex, previewDir, onFound) }
                }
            }
        }
    }

    suspend fun exportSelectedImages(
        images: List<EmbeddedImageInfo>,
        outputDir: File,
        baseName: String,
        format: ImageExportFormat = ImageExportFormat.PNG
    ): List<File> = withContext(Dispatchers.IO) {
        outputDir.mkdirs()
        images.mapIndexedNotNull { idx, item ->
            val src = File(item.previewPath)
            if (!src.exists()) return@mapIndexedNotNull null
            val dst = File(outputDir, "${baseName}_p${item.pageIndex + 1}_img${idx + 1}.${format.ext}")
            if (format == ImageExportFormat.PNG) {
                src.copyTo(dst, overwrite = true)
            } else {
                val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: return@mapIndexedNotNull null
                FileOutputStream(dst).use { fos ->
                    val fmt = if (format == ImageExportFormat.WEBP) Bitmap.CompressFormat.WEBP else Bitmap.CompressFormat.JPEG
                    bmp.compress(fmt, 92, fos)
                }
                bmp.recycle()
            }
            dst
        }
    }

    private fun formatNumber(num: Int, style: NumberingStyle): String = when (style) {
        NumberingStyle.ARABIC -> num.toString()
        NumberingStyle.ROMAN_UPPER -> toRoman(num)
        NumberingStyle.ROMAN_LOWER -> toRoman(num).lowercase()
        NumberingStyle.ALPHA_UPPER -> {
            val n = (num - 1).coerceAtLeast(0)
            (('A'.code + (n % 26)).toChar()).toString()
        }
    }

    private fun toRoman(number: Int): String {
        val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val symbols = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var n = number.coerceIn(1, 3999)
        val sb = StringBuilder()
        for (i in values.indices) {
            while (n >= values[i]) {
                n -= values[i]
                sb.append(symbols[i])
            }
        }
        return sb.toString()
    }

    private fun argbToRgb(argb: Long): Triple<Float, Float, Float> {
        val c = argb.toInt()
        return Triple(Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
    }
}
