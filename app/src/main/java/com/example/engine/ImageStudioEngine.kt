package com.example.engine

import android.graphics.*
import android.media.ExifInterface
import android.os.Build
import com.example.domain.model.ImageExportFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

enum class ImageAspectPreset(val label: String, val ratio: Float?) {
    ORIGINAL("Original", null),
    SQUARE_1_1("1:1 Square", 1f),
    PORTRAIT_4_5("4:5 Portrait", 0.8f),
    PHOTO_4_3("4:3 Photo", 4f / 3f),
    WIDE_16_9("16:9 Wide", 16f / 9f),
    DOC_A4("A4 Vertical", 210f / 297f)
}

enum class ImageFilterPreset(val label: String) {
    ORIGINAL("Original"),
    VIVID("Vivid"),
    WARM("Warm"),
    COOL("Cool"),
    MONOCHROME("B&W"),
    SEPIA("Sepia"),
    CRISP_DOC("Crisp Doc")
}

data class ImageMarkupStroke(
    val points: List<Pair<Float, Float>>, // normalized 0..1
    val colorArgb: Int,
    val widthRatio: Float = 0.008f
)

data class ImageEditSpec(
    val aspectPreset: ImageAspectPreset = ImageAspectPreset.ORIGINAL,
    val rotateDegrees: Int = 0, // 0, 90, 180, 270
    val straightenDegrees: Float = 0f, // -25..25
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val brightness: Float = 0f, // -100..100
    val contrast: Float = 1f,   // 0.5..2.0
    val exposure: Float = 0f,   // -1.0..1.0
    val saturation: Float = 1f, // 0..2.0
    val temperature: Float = 0f, // -50..50
    val tint: Float = 0f,        // -50..50
    val blurRadius: Int = 0,     // 0..12
    val sharpenAmount: Float = 0f, // 0..1
    val filter: ImageFilterPreset = ImageFilterPreset.ORIGINAL,
    val borderWidthPx: Int = 0,
    val borderColorArgb: Int = Color.WHITE,
    val removeBackground: Boolean = false,
    val bgTolerance: Int = 36, // 8..110
    val bgReplacementColorArgb: Int? = null, // null = transparent PNG
    val watermarkText: String = "",
    val watermarkOpacity: Float = 0.45f,
    val watermarkColorArgb: Int = Color.WHITE,
    val resizeMaxWidth: Int = 0, // 0 = keep original
    val strokes: List<ImageMarkupStroke> = emptyList()
)

data class ExifMetadataReport(
    val fileName: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val entries: List<Pair<String, String>>,
    val hasGpsOrCameraData: Boolean
)

data class ImageExportReport(
    val outputFile: File,
    val width: Int,
    val height: Int,
    val originalBytes: Long,
    val resultingBytes: Long,
    val qualityUsed: Int,
    val format: ImageExportFormat
)

class ImageStudioEngine {

    suspend fun decodeOrientedBitmap(file: File, maxDimension: Int = 2048): Result<Bitmap> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.exists() && file.length() >= 8L) { "Image file is missing or too small: ${file.name}" }
            require(hasValidImageHeader(file)) { "Corrupted or unsupported image header in ${file.name}." }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unable to decode image file." }

            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > maxDimension) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = BitmapFactory.decodeFile(file.absolutePath, opts)
                ?: error("Image decode returned null.")

            val orientation = runCatching {
                ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            applyExifOrientation(raw, orientation)
        }
    }

    private fun hasValidImageHeader(file: File): Boolean {
        val header = ByteArray(12)
        val read = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(0)
        if (read < 4) return false
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        val isPng = read >= 8 && b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47
        val isJpeg = b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF
        val isWebp = read >= 12 &&
            b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            header[8].toInt() == 'W'.code && header[9].toInt() == 'E'.code &&
            header[10].toInt() == 'B'.code && header[11].toInt() == 'P'.code
        val isGif = b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38
        val isBmp = b0 == 0x42 && b1 == 0x4D
        val isTiff = (b0 == 0x49 && b1 == 0x49 && b2 == 0x2A && b3 == 0x00) ||
            (b0 == 0x4D && b1 == 0x4D && b2 == 0x00 && b3 == 0x2A)
        val isIsobmff = read >= 12 &&
            header[4].toInt() == 'f'.code && header[5].toInt() == 't'.code &&
            header[6].toInt() == 'y'.code && header[7].toInt() == 'p'.code
        return isPng || isJpeg || isWebp || isGif || isBmp || isTiff || isIsobmff
    }

    fun applyEdits(source: Bitmap, spec: ImageEditSpec): Bitmap {
        var current = source.copy(Bitmap.Config.ARGB_8888, true)

        // 1. Rotate / Flip / Straighten
        if (spec.rotateDegrees % 360 != 0 || spec.flipHorizontal || spec.flipVertical || abs(spec.straightenDegrees) > 0.1f) {
            val matrix = Matrix().apply {
                if (spec.flipHorizontal || spec.flipVertical) {
                    postScale(if (spec.flipHorizontal) -1f else 1f, if (spec.flipVertical) -1f else 1f)
                }
                val totalRot = (spec.rotateDegrees % 360) + spec.straightenDegrees
                if (abs(totalRot) > 0.05f) {
                    postRotate(totalRot)
                }
            }
            val transformed = Bitmap.createBitmap(current, 0, 0, current.width, current.height, matrix, true)
            if (transformed !== current) current.recycle()
            current = transformed
        }

        // 2. Aspect crop (center crop)
        spec.aspectPreset.ratio?.let { targetRatio ->
            val srcRatio = current.width.toFloat() / current.height.coerceAtLeast(1)
            if (abs(srcRatio - targetRatio) > 0.01f) {
                val (cropW, cropH) = if (srcRatio > targetRatio) {
                    (current.height * targetRatio).roundToInt().coerceAtLeast(1) to current.height
                } else {
                    current.width to (current.width / targetRatio).roundToInt().coerceAtLeast(1)
                }
                val x = ((current.width - cropW) / 2).coerceAtLeast(0)
                val y = ((current.height - cropH) / 2).coerceAtLeast(0)
                val cropped = Bitmap.createBitmap(current, x, y, cropW.coerceAtMost(current.width), cropH.coerceAtMost(current.height))
                if (cropped !== current) current.recycle()
                current = cropped
            }
        }

        // 3. Resize
        if (spec.resizeMaxWidth in 64..8000 && current.width > spec.resizeMaxWidth) {
            val ratio = spec.resizeMaxWidth.toFloat() / current.width
            val newH = (current.height * ratio).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(current, spec.resizeMaxWidth, newH, true)
            if (scaled !== current) current.recycle()
            current = scaled
        }

        // 4. ColorMatrix adjustments + Filter
        val needsColor = spec.brightness != 0f || spec.contrast != 1f || spec.exposure != 0f ||
            spec.saturation != 1f || spec.temperature != 0f || spec.tint != 0f ||
            spec.filter != ImageFilterPreset.ORIGINAL
        if (needsColor) {
            val out = Bitmap.createBitmap(current.width, current.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val cm = buildColorMatrix(spec)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(cm)
            }
            canvas.drawBitmap(current, 0f, 0f, paint)
            current.recycle()
            current = out
        }

        // 5. Optional Box Blur (fast separable pass)
        if (spec.blurRadius > 0) {
            val blurred = fastBoxBlur(current, spec.blurRadius.coerceIn(1, 12))
            current.recycle()
            current = blurred
        }

        // 6. Optional Unsharp-Mask Sharpen
        if (spec.sharpenAmount > 0.05f) {
            val sharpened = applyUnsharpMask(current, spec.sharpenAmount.coerceIn(0f, 1f))
            current.recycle()
            current = sharpened
        }

        // 7. Local Edge-Seeded Background Removal / Replacement
        if (spec.removeBackground) {
            val segmented = removeBackdropFloodFill(current, spec.bgTolerance, spec.bgReplacementColorArgb)
            current.recycle()
            current = segmented
        }

        // 8. Border / Frame
        if (spec.borderWidthPx > 0) {
            val b = spec.borderWidthPx.coerceIn(1, 200)
            val framed = Bitmap.createBitmap(current.width + b * 2, current.height + b * 2, Bitmap.Config.ARGB_8888)
            val c = Canvas(framed)
            c.drawColor(spec.borderColorArgb)
            c.drawBitmap(current, b.toFloat(), b.toFloat(), null)
            current.recycle()
            current = framed
        }

        // 9. Markup strokes & Watermark
        if (spec.strokes.isNotEmpty() || spec.watermarkText.isNotBlank()) {
            val canvas = Canvas(current)
            spec.strokes.forEach { stroke ->
                if (stroke.points.size >= 2) {
                    val path = Path()
                    val first = stroke.points.first()
                    path.moveTo(first.first * current.width, first.second * current.height)
                    for (i in 1 until stroke.points.size) {
                        val pt = stroke.points[i]
                        path.lineTo(pt.first * current.width, pt.second * current.height)
                    }
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = stroke.colorArgb
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        strokeWidth = (stroke.widthRatio * min(current.width, current.height)).coerceAtLeast(3f)
                    }
                    canvas.drawPath(path, paint)
                }
            }
            if (spec.watermarkText.isNotBlank()) {
                val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = spec.watermarkColorArgb
                    alpha = (spec.watermarkOpacity.coerceIn(0.1f, 1f) * 255).roundToInt()
                    textSize = (min(current.width, current.height) * 0.065f).coerceIn(20f, 120f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    textAlign = Paint.Align.RIGHT
                    setShadowLayer(4f, 2f, 2f, Color.argb(120, 0, 0, 0))
                }
                canvas.drawText(
                    spec.watermarkText,
                    current.width - current.width * 0.04f,
                    current.height - current.height * 0.04f,
                    wmPaint
                )
            }
        }

        return current
    }

    suspend fun exportEditedImage(
        sourceFile: File,
        outputFile: File,
        spec: ImageEditSpec,
        format: ImageExportFormat,
        quality: Int = 88,
        targetMaxKb: Int? = null
    ): Result<ImageExportReport> = withContext(Dispatchers.IO) {
        runCatching {
            val decoded = decodeOrientedBitmap(sourceFile, maxDimension = 3072).getOrThrow()
            val processed = applyEdits(decoded, spec)
            if (processed !== decoded) decoded.recycle()

            val effectiveFormat = if (spec.removeBackground && spec.bgReplacementColorArgb == null) {
                ImageExportFormat.PNG
            } else format

            val compressFmt = when (effectiveFormat) {
                ImageExportFormat.PNG -> Bitmap.CompressFormat.PNG
                ImageExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
                ImageExportFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                }
            }

            var usedQuality = quality.coerceIn(15, 100)
            if (targetMaxKb != null && targetMaxKb > 10 && effectiveFormat != ImageExportFormat.PNG) {
                val targetBytes = targetMaxKb * 1024L
                var low = 15
                var high = 95
                var bestBytes: ByteArray? = null
                var bestQ = low
                while (low <= high) {
                    val mid = (low + high) / 2
                    val baos = ByteArrayOutputStream()
                    processed.compress(compressFmt, mid, baos)
                    val bytes = baos.toByteArray()
                    if (bytes.size <= targetBytes) {
                        bestBytes = bytes
                        bestQ = mid
                        low = mid + 1
                    } else {
                        high = mid - 1
                    }
                }
                val finalBytes = bestBytes ?: ByteArrayOutputStream().also {
                    processed.compress(compressFmt, 15, it)
                }.toByteArray()
                usedQuality = bestQ
                FileOutputStream(outputFile).use { it.write(finalBytes) }
            } else {
                FileOutputStream(outputFile).use { out ->
                    processed.compress(compressFmt, usedQuality, out)
                }
            }

            val report = ImageExportReport(
                outputFile = outputFile,
                width = processed.width,
                height = processed.height,
                originalBytes = sourceFile.length(),
                resultingBytes = outputFile.length(),
                qualityUsed = usedQuality,
                format = effectiveFormat
            )
            processed.recycle()
            report
        }
    }

    suspend fun readExifSummary(file: File): Result<ExifMetadataReport> = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val entries = mutableListOf<Pair<String, String>>()
            var sensitive = false
            runCatching {
                val exif = ExifInterface(file.absolutePath)
                val tags = listOf(
                    ExifInterface.TAG_MAKE to "Camera Make",
                    ExifInterface.TAG_MODEL to "Camera Model",
                    ExifInterface.TAG_DATETIME to "Captured Date",
                    ExifInterface.TAG_EXPOSURE_TIME to "Exposure Time",
                    ExifInterface.TAG_F_NUMBER to "Aperture (f-stop)",
                    ExifInterface.TAG_FOCAL_LENGTH to "Focal Length",
                    ExifInterface.TAG_SOFTWARE to "Software",
                    ExifInterface.TAG_GPS_LATITUDE to "GPS Latitude",
                    ExifInterface.TAG_GPS_LONGITUDE to "GPS Longitude",
                    ExifInterface.TAG_ORIENTATION to "Orientation"
                )
                tags.forEach { (tag, label) ->
                    val v = exif.getAttribute(tag)
                    if (!v.isNullOrBlank() && v != "0" && v != "1") {
                        entries += label to v
                        if (tag.contains("GPS") || tag == ExifInterface.TAG_MAKE || tag == ExifInterface.TAG_MODEL) {
                            sensitive = true
                        }
                    }
                }
            }
            ExifMetadataReport(
                fileName = file.name,
                width = bounds.outWidth.coerceAtLeast(0),
                height = bounds.outHeight.coerceAtLeast(0),
                sizeBytes = file.length(),
                entries = entries,
                hasGpsOrCameraData = sensitive
            )
        }
    }

    suspend fun stripExifMetadata(sourceFile: File, outputFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            // Re-encoding bitmap without EXIF headers guarantees zero GPS/camera metadata leaks
            val bmp = decodeOrientedBitmap(sourceFile, maxDimension = 4096).getOrThrow()
            val fmt = when (outputFile.extension.lowercase()) {
                "png" -> Bitmap.CompressFormat.PNG
                "webp" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.JPEG
            }
            FileOutputStream(outputFile).use { out ->
                bmp.compress(fmt, 94, out)
            }
            bmp.recycle()
            outputFile
        }
    }

    private fun buildColorMatrix(spec: ImageEditSpec): ColorMatrix {
        val result = ColorMatrix()

        // Filter preset base
        when (spec.filter) {
            ImageFilterPreset.ORIGINAL -> Unit
            ImageFilterPreset.MONOCHROME -> result.postConcat(ColorMatrix().apply { setSaturation(0f) })
            ImageFilterPreset.VIVID -> result.postConcat(ColorMatrix().apply { setSaturation(1.42f) })
            ImageFilterPreset.WARM -> result.postConcat(ColorMatrix(floatArrayOf(
                1.10f, 0f, 0f, 0f, 8f,
                0f, 1.02f, 0f, 0f, 2f,
                0f, 0f, 0.90f, 0f, -6f,
                0f, 0f, 0f, 1f, 0f
            )))
            ImageFilterPreset.COOL -> result.postConcat(ColorMatrix(floatArrayOf(
                0.92f, 0f, 0f, 0f, -6f,
                0f, 1.0f, 0f, 0f, 2f,
                0f, 0f, 1.12f, 0f, 10f,
                0f, 0f, 0f, 1f, 0f
            )))
            ImageFilterPreset.SEPIA -> result.postConcat(ColorMatrix(floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )))
            ImageFilterPreset.CRISP_DOC -> {
                result.postConcat(ColorMatrix().apply { setSaturation(0.05f) })
                result.postConcat(ColorMatrix(floatArrayOf(
                    1.55f, 0f, 0f, 0f, -55f,
                    0f, 1.55f, 0f, 0f, -55f,
                    0f, 0f, 1.55f, 0f, -55f,
                    0f, 0f, 0f, 1f, 0f
                )))
            }
        }

        // Saturation
        if (abs(spec.saturation - 1f) > 0.01f) {
            result.postConcat(ColorMatrix().apply { setSaturation(spec.saturation.coerceIn(0f, 2.2f)) })
        }

        // Exposure + Contrast + Brightness + Temp/Tint
        val expScale = 2f.pow(spec.exposure.coerceIn(-1f, 1f))
        val c = spec.contrast.coerceIn(0.4f, 2.2f) * expScale
        val translate = (-0.5f * c + 0.5f) * 255f + spec.brightness.coerceIn(-100f, 100f)
        val tempR = spec.temperature * 0.6f
        val tempB = -spec.temperature * 0.6f
        val tintG = spec.tint * 0.5f

        result.postConcat(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, translate + tempR,
            0f, c, 0f, 0f, translate + tintG,
            0f, 0f, c, 0f, translate + tempB,
            0f, 0f, 0f, 1f, 0f
        )))

        return result
    }

    private fun fastBoxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val temp = IntArray(w * h)
        val out = IntArray(w * h)
        val div = radius * 2 + 1

        // Horizontal pass
        for (y in 0 until h) {
            var rSum = 0; var gSum = 0; var bSum = 0; var aSum = 0
            val rowOffset = y * w
            for (i in -radius..radius) {
                val px = pixels[rowOffset + i.coerceIn(0, w - 1)]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (x in 0 until w) {
                temp[rowOffset + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val addPx = pixels[rowOffset + (x + radius + 1).coerceAtMost(w - 1)]
                val remPx = pixels[rowOffset + (x - radius).coerceAtLeast(0)]
                aSum += ((addPx ushr 24) and 0xFF) - ((remPx ushr 24) and 0xFF)
                rSum += ((addPx ushr 16) and 0xFF) - ((remPx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((remPx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (remPx and 0xFF)
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var rSum = 0; var gSum = 0; var bSum = 0; var aSum = 0
            for (i in -radius..radius) {
                val px = temp[i.coerceIn(0, h - 1) * w + x]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (y in 0 until h) {
                out[y * w + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val addPx = temp[(y + radius + 1).coerceAtMost(h - 1) * w + x]
                val remPx = temp[(y - radius).coerceAtLeast(0) * w + x]
                aSum += ((addPx ushr 24) and 0xFF) - ((remPx ushr 24) and 0xFF)
                rSum += ((addPx ushr 16) and 0xFF) - ((remPx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((remPx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (remPx and 0xFF)
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun applyUnsharpMask(src: Bitmap, amount: Float): Bitmap {
        val blurred = fastBoxBlur(src, 2)
        val w = src.width
        val h = src.height
        val orig = IntArray(w * h)
        val blur = IntArray(w * h)
        src.getPixels(orig, 0, w, 0, 0, w, h)
        blurred.getPixels(blur, 0, w, 0, 0, w, h)
        blurred.recycle()

        val strength = amount * 1.4f
        for (i in orig.indices) {
            val o = orig[i]
            val b = blur[i]
            val a = (o ushr 24) and 0xFF
            val r = (((o ushr 16) and 0xFF) + strength * (((o ushr 16) and 0xFF) - ((b ushr 16) and 0xFF))).roundToInt().coerceIn(0, 255)
            val g = (((o ushr 8) and 0xFF) + strength * (((o ushr 8) and 0xFF) - ((b ushr 8) and 0xFF))).roundToInt().coerceIn(0, 255)
            val bl = ((o and 0xFF) + strength * ((o and 0xFF) - (b and 0xFF))).roundToInt().coerceIn(0, 255)
            orig[i] = (a shl 24) or (r shl 16) or (g shl 8) or bl
        }
        return Bitmap.createBitmap(orig, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * Local edge-seeded flood fill background remover. Samples the 4 corners to estimate
     * backdrop color and floods inward within Euclidean RGB tolerance, replacing with
     * transparency (null) or a solid backdrop color.
     */
    private fun removeBackdropFloodFill(src: Bitmap, tolerance: Int, replacementColorArgb: Int?): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val corners = listOf(0, w - 1, (h - 1) * w, h * w - 1)
        val refR = corners.sumOf { (pixels[it] ushr 16) and 0xFF } / 4
        val refG = corners.sumOf { (pixels[it] ushr 8) and 0xFF } / 4
        val refB = corners.sumOf { pixels[it] and 0xFF } / 4
        val tolSq = (tolerance.coerceIn(8, 130) * 1.8f).let { (it * it).toInt() }

        val visited = BooleanArray(w * h)
        val queue = ArrayDeque<Int>()
        // Seed perimeter pixels
        for (x in 0 until w) {
            queue.add(x)
            queue.add((h - 1) * w + x)
        }
        for (y in 1 until h - 1) {
            queue.add(y * w)
            queue.add(y * w + (w - 1))
        }

        val replacePx = replacementColorArgb ?: Color.TRANSPARENT
        while (queue.isNotEmpty()) {
            val idx = queue.removeFirst()
            if (visited[idx]) continue
            visited[idx] = true
            val px = pixels[idx]
            val dr = ((px ushr 16) and 0xFF) - refR
            val dg = ((px ushr 8) and 0xFF) - refG
            val db = (px and 0xFF) - refB
            if (dr * dr + dg * dg + db * db <= tolSq) {
                pixels[idx] = replacePx
                val x = idx % w
                val y = idx / w
                if (x > 0 && !visited[idx - 1]) queue.add(idx - 1)
                if (x + 1 < w && !visited[idx + 1]) queue.add(idx + 1)
                if (y > 0 && !visited[idx - w]) queue.add(idx - w)
                if (y + 1 < h && !visited[idx + w]) queue.add(idx + w)
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun applyExifOrientation(bmp: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            else -> return bmp
        }
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (out !== bmp) bmp.recycle()
        return out
    }
}
