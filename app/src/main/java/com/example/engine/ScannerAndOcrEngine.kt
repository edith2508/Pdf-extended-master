package com.example.engine

import android.graphics.*
import com.example.domain.model.OcrBlockInfo
import com.example.domain.model.OcrPageResult
import com.example.domain.model.ScannerFilter
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 4 normalized document corner points in order: Top-Left, Top-Right, Bottom-Right, Bottom-Left (0..1).
 */
data class DocumentQuad(
    val topLeft: Pair<Float, Float> = 0.08f to 0.08f,
    val topRight: Pair<Float, Float> = 0.92f to 0.08f,
    val bottomRight: Pair<Float, Float> = 0.92f to 0.92f,
    val bottomLeft: Pair<Float, Float> = 0.08f to 0.92f
)

class ScannerAndOcrEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    /**
     * Offline automatic document-edge heuristic: analyzes high-luminance foreground document region
     * against darker desk background to initialize accurate 4-corner quad bounds.
     */
    suspend fun detectDocumentEdges(bitmap: Bitmap): DocumentQuad = withContext(Dispatchers.Default) {
        val sampleW = 160
        val scale = sampleW.toFloat() / bitmap.width.coerceAtLeast(1)
        val sampleH = (bitmap.height * scale).toInt().coerceIn(80, 260)
        val small = Bitmap.createScaledBitmap(bitmap, sampleW, sampleH, true)
        val pixels = IntArray(sampleW * sampleH)
        small.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
        small.recycle()

        var sumLum = 0.0
        val lums = FloatArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val l = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
            lums[i] = l
            sumLum += l
        }
        val threshold = ((sumLum / pixels.size) * 1.06).toFloat().coerceIn(90f, 210f)

        var minX = sampleW
        var maxX = 0
        var minY = sampleH
        var maxY = 0
        var brightCount = 0

        for (y in 4 until sampleH - 4) {
            for (x in 4 until sampleW - 4) {
                if (lums[y * sampleW + x] >= threshold) {
                    brightCount++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        val areaRatio = brightCount.toFloat() / pixels.size
        if (areaRatio < 0.12f || areaRatio > 0.95f || maxX - minX < sampleW * 0.25f || maxY - minY < sampleH * 0.25f) {
            return@withContext DocumentQuad(0.06f to 0.06f, 0.94f to 0.06f, 0.94f to 0.94f, 0.06f to 0.94f)
        }

        val lx = (minX.toFloat() / sampleW).coerceIn(0.02f, 0.35f)
        val rx = (maxX.toFloat() / sampleW).coerceIn(0.65f, 0.98f)
        val ty = (minY.toFloat() / sampleH).coerceIn(0.02f, 0.35f)
        val by = (maxY.toFloat() / sampleH).coerceIn(0.65f, 0.98f)

        DocumentQuad(lx to ty, rx to ty, rx to by, lx to by)
    }

    /**
     * Real perspective correction using Android's Matrix.setPolyToPoly homography + rotation + enhancement filter.
     */
    suspend fun processScannedImage(
        sourceFile: File,
        outputFile: File,
        quad: DocumentQuad,
        rotationDegrees: Int = 0,
        filter: ScannerFilter = ScannerFilter.ENHANCED_COLOR,
        brightness: Float = 0f, // -50..50
        contrast: Float = 1.0f // 0.6..1.8
    ): File = withContext(Dispatchers.IO) {
        val raw = BitmapFactory.decodeFile(sourceFile.absolutePath)
            ?: error("Could not decode scanned image.")

        val w = raw.width.toFloat()
        val h = raw.height.toFloat()

        val srcPts = floatArrayOf(
            quad.topLeft.first * w, quad.topLeft.second * h,
            quad.topRight.first * w, quad.topRight.second * h,
            quad.bottomRight.first * w, quad.bottomRight.second * h,
            quad.bottomLeft.first * w, quad.bottomLeft.second * h
        )

        val outW = max(
            hypot((srcPts[2] - srcPts[0]).toDouble(), (srcPts[3] - srcPts[1]).toDouble()),
            hypot((srcPts[4] - srcPts[6]).toDouble(), (srcPts[5] - srcPts[7]).toDouble())
        ).toInt().coerceIn(320, 1800)

        val outH = max(
            hypot((srcPts[6] - srcPts[0]).toDouble(), (srcPts[7] - srcPts[1]).toDouble()),
            hypot((srcPts[4] - srcPts[2]).toDouble(), (srcPts[5] - srcPts[3]).toDouble())
        ).toInt().coerceIn(320, 2400)

        val dstPts = floatArrayOf(
            0f, 0f,
            outW.toFloat(), 0f,
            outW.toFloat(), outH.toFloat(),
            0f, outH.toFloat()
        )

        val warpMatrix = Matrix()
        warpMatrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)

        val warped = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(warped)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(buildColorMatrix(filter, brightness, contrast))
        canvas.drawBitmap(raw, warpMatrix, paint)
        raw.recycle()

        val finalBmp = if (rotationDegrees % 360 != 0) {
            val rm = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
            Bitmap.createBitmap(warped, 0, 0, warped.width, warped.height, rm, true).also {
                if (it !== warped) warped.recycle()
            }
        } else warped

        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 90, fos)
        }
        finalBmp.recycle()
        outputFile
    }

    private fun buildColorMatrix(filter: ScannerFilter, brightness: Float, contrast: Float): ColorMatrix {
        val cm = ColorMatrix()
        when (filter) {
            ScannerFilter.ORIGINAL -> Unit
            ScannerFilter.ENHANCED_COLOR -> {
                val c = contrast * 1.18f
                val t = (-0.5f * c + 0.5f) * 255f + brightness + 8f
                cm.set(
                    floatArrayOf(
                        c, 0f, 0f, 0f, t,
                        0f, c, 0f, 0f, t,
                        0f, 0f, c, 0f, t,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                return cm
            }
            ScannerFilter.GRAYSCALE -> {
                cm.setSaturation(0f)
            }
            ScannerFilter.BLACK_AND_WHITE -> {
                cm.setSaturation(0f)
                val c = contrast * 2.2f
                val t = (-0.5f * c + 0.5f) * 255f + brightness + 22f
                val bw = ColorMatrix(
                    floatArrayOf(
                        c, 0f, 0f, 0f, t,
                        0f, c, 0f, 0f, t,
                        0f, 0f, c, 0f, t,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                cm.postConcat(bw)
                return cm
            }
        }

        if (brightness != 0f || contrast != 1.0f) {
            val t = (-0.5f * contrast + 0.5f) * 255f + brightness
            val adj = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, t,
                    0f, contrast, 0f, 0f, t,
                    0f, 0f, contrast, 0f, t,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(adj)
        }
        return cm
    }

    /**
     * Section 7: Offline on-device OCR via bundled ML Kit Latin Text Recognition.
     */
    suspend fun recognizeBitmap(bitmap: Bitmap, pageIndex: Int, imagePath: String): OcrPageResult =
        withContext(Dispatchers.Default) {
            val image = InputImage.fromBitmap(bitmap, 0)
            val visionText = suspendCancellableCoroutine { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        if (cont.isActive) cont.resume(result)
                    }
                    .addOnFailureListener { ex ->
                        if (cont.isActive) cont.resumeWithException(ex)
                    }
            }

            val bw = bitmap.width.coerceAtLeast(1).toFloat()
            val bh = bitmap.height.coerceAtLeast(1).toFloat()
            val blocks = visionText.textBlocks.flatMap { block ->
                block.lines.map { line ->
                    val box = line.boundingBox ?: Rect(0, 0, bitmap.width, 40)
                    val conf = line.confidence
                    val hint = when {
                        conf == null -> "Standard"
                        conf >= 0.85f -> "High (${(conf * 100).toInt()}%)"
                        conf >= 0.65f -> "Medium (${(conf * 100).toInt()}%)"
                        else -> "Low (${(conf * 100).toInt()}%)"
                    }
                    OcrBlockInfo(
                        text = line.text,
                        leftRatio = (box.left / bw).coerceIn(0f, 1f),
                        topRatio = (box.top / bh).coerceIn(0f, 1f),
                        rightRatio = (box.right / bw).coerceIn(0f, 1f),
                        bottomRatio = (box.bottom / bh).coerceIn(0f, 1f),
                        confidenceHint = hint
                    )
                }
            }

            val qualityLabel = when {
                blocks.isEmpty() -> "No readable Latin text detected"
                blocks.size >= 5 -> "Good — ${blocks.size} text lines recognized"
                else -> "Partial — ${blocks.size} line(s) recognized (review recommended)"
            }

            OcrPageResult(
                pageIndex = pageIndex,
                imagePath = imagePath,
                extractedText = visionText.text,
                blocks = blocks,
                qualityLabel = qualityLabel
            )
        }

    suspend fun ocrPdfPages(
        sourcePdf: File,
        pageSelectionSpec: String = "all",
        password: String = "",
        onProgress: (Float) -> Unit = {}
    ): List<OcrPageResult> = withContext(Dispatchers.IO) {
        val total = PDDocument.load(sourcePdf, password).use { it.numberOfPages }
        val pages = PdfValidationAndIo.parsePageSelection(pageSelectionSpec, total)
        pages.mapIndexed { idx, pIdx ->
            val bmp = PdfValidationAndIo.renderPageBitmap(sourcePdf, pIdx, targetWidthPx = 1280, password = password)
                ?: error("Could not render page ${pIdx + 1} for OCR.")
            val res = recognizeBitmap(bmp, pIdx, sourcePdf.absolutePath)
            onProgress((idx + 1f) / pages.size.coerceAtLeast(1))
            res
        }
    }

    /**
     * Creates a genuine Searchable PDF: draws the original scanned page image preserving exact visual
     * appearance, and overlays an invisible selectable text layer (RenderingMode.NEITHER) aligned to
     * each recognized bounding box (or user-corrected text lines).
     */
    suspend fun createSearchablePdf(
        pages: List<OcrPageResult>,
        outputFile: File,
        onProgress: (Float) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        require(pages.isNotEmpty()) { "At least one scanned page is required." }
        PDDocument().use { doc ->
            doc.documentInformation.creator = "PDF Master (Offline OCR)"
            pages.forEachIndexed { idx, pageResult ->
                val bmp = BitmapFactory.decodeFile(pageResult.imagePath)
                    ?: error("Scanned page image missing: ${pageResult.imagePath}")
                val rect = PDRectangle.A4
                val page = PDPage(rect)
                doc.addPage(page)

                val pdImage = JPEGFactory.createFromImage(doc, bmp, 0.88f)
                val imgW = bmp.width.toFloat().coerceAtLeast(1f)
                val imgH = bmp.height.toFloat().coerceAtLeast(1f)
                bmp.recycle()

                val scale = min(rect.width / imgW, rect.height / imgH)
                val drawW = imgW * scale
                val drawH = imgH * scale
                val offsetX = (rect.width - drawW) / 2f
                val offsetY = (rect.height - drawH) / 2f

                PDPageContentStream(doc, page).use { cs ->
                    // 1. Visual scanned page preserved faithfully
                    cs.drawImage(pdImage, offsetX, offsetY, drawW, drawH)

                    // 2. Invisible searchable text layer (RenderingMode.NEITHER)
                    cs.setRenderingMode(RenderingMode.NEITHER)
                    val font = PDType1Font.HELVETICA
                    if (pageResult.blocks.isNotEmpty()) {
                        for (blk in pageResult.blocks) {
                            val safe = PdfValidationAndIo.sanitizeWinAnsi(blk.text).trim()
                            if (safe.isEmpty()) continue
                            val bx = offsetX + blk.leftRatio * drawW
                            val boxH = ((blk.bottomRatio - blk.topRatio) * drawH).coerceIn(7f, 36f)
                            val by = offsetY + (1f - blk.bottomRatio) * drawH
                            cs.beginText()
                            cs.setFont(font, (boxH * 0.85f).coerceIn(7f, 28f))
                            cs.newLineAtOffset(bx, by)
                            cs.showText(safe)
                            cs.endText()
                        }
                    } else if (pageResult.extractedText.isNotBlank()) {
                        var ty = rect.height - 40f
                        for (line in pageResult.extractedText.lines()) {
                            val safe = PdfValidationAndIo.sanitizeWinAnsi(line).trim()
                            if (safe.isEmpty()) continue
                            cs.beginText()
                            cs.setFont(font, 10f)
                            cs.newLineAtOffset(36f, ty)
                            cs.showText(safe)
                            cs.endText()
                            ty -= 14f
                            if (ty < 24f) break
                        }
                    }
                }
                onProgress((idx + 1f) / pages.size)
            }
            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
        outputFile
    }
}
