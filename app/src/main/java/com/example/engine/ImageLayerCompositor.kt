package com.example.engine

import android.graphics.*
import android.media.ExifInterface
import android.os.Build
import com.example.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Forge Studio 2.4 Layered Image Compositor & Batch Image Processor.
 * Operates on the genuine multi-layer ImageProjectModel:
 * - Composites raster, fill, shape, text, and adjustment layers bottom-to-top.
 * - Evaluates per-layer opacity, PorterDuff blend modes, affine transforms, group visibility,
 *   and genuine alpha layer masks (rectangular, elliptical, freehand, inverted).
 * - Evaluates active selections so adjustments, fills, and retouching affect only the selected region.
 * - Implements Highlights/Shadows recovery, Levels (black/white/gamma LUT), Perspective warp,
 *   Blemish Healing, Red-Eye Correction, and independent per-file batch image processing.
 */
class ImageLayerCompositor(
    private val baseEngine: ImageStudioEngine = ImageStudioEngine(),
    private val validator: UniversalOutputValidator? = null,
    private val resourceManager: MediaResourceManager? = null
) {

    // ---- Layer & Selection Model Mutators ----

    fun addLayer(project: ImageProjectModel, layer: ImageLayer): ImageProjectModel =
        project.copy(layers = project.layers + layer, activeLayerId = layer.id)

    fun duplicateLayer(project: ImageProjectModel, layerId: String): ImageProjectModel {
        val idx = project.layers.indexOfFirst { it.id == layerId }
        if (idx < 0) return project
        val src = project.layers[idx]
        val copy = src.copy(
            id = "lyr_${System.nanoTime()}",
            name = "${src.name} Copy",
            offsetXRatio = (src.offsetXRatio + 0.03f).coerceIn(-0.9f, 0.9f),
            offsetYRatio = (src.offsetYRatio + 0.03f).coerceIn(-0.9f, 0.9f)
        )
        val mutable = project.layers.toMutableList()
        mutable.add(idx + 1, copy)
        return project.copy(layers = mutable, activeLayerId = copy.id)
    }

    fun deleteLayer(project: ImageProjectModel, layerId: String): ImageProjectModel {
        if (project.layers.size <= 1) return project
        val remaining = project.layers.filterNot { it.id == layerId }
        val nextActive = if (project.activeLayerId == layerId) remaining.lastOrNull()?.id else project.activeLayerId
        return project.copy(layers = remaining, activeLayerId = nextActive)
    }

    fun renameLayer(project: ImageProjectModel, layerId: String, newName: String): ImageProjectModel {
        val clean = newName.trim().ifBlank { return project }
        return project.copy(layers = project.layers.map { if (it.id == layerId) it.copy(name = clean) else it })
    }

    fun reorderLayer(project: ImageProjectModel, layerId: String, moveUp: Boolean): ImageProjectModel {
        val idx = project.layers.indexOfFirst { it.id == layerId }
        if (idx < 0) return project
        val targetIdx = if (moveUp) idx + 1 else idx - 1
        if (targetIdx !in project.layers.indices) return project
        val mutable = project.layers.toMutableList()
        val item = mutable.removeAt(idx)
        mutable.add(targetIdx, item)
        return project.copy(layers = mutable)
    }

    fun updateLayer(project: ImageProjectModel, layerId: String, transform: (ImageLayer) -> ImageLayer): ImageProjectModel =
        project.copy(layers = project.layers.map { if (it.id == layerId) transform(it) else it })

    fun groupLayers(project: ImageProjectModel, layerIds: Set<String>, groupName: String): ImageProjectModel {
        if (layerIds.isEmpty()) return project
        val group = ImageLayerGroup(name = groupName.trim().ifBlank { "Group ${project.groups.size + 1}" })
        return project.copy(
            groups = project.groups + group,
            layers = project.layers.map { if (it.id in layerIds) it.copy(groupId = group.id) else it }
        )
    }

    fun toggleGroupVisibility(project: ImageProjectModel, groupId: String): ImageProjectModel =
        project.copy(groups = project.groups.map { if (it.id == groupId) it.copy(visible = !it.visible) else it })

    fun convertSelectionToMask(project: ImageProjectModel, layerId: String): ImageProjectModel {
        val sel = project.selection ?: return project
        val mask = LayerMaskSpec(
            enabled = true,
            shape = sel.shape,
            rect = sel.rect.normalized(),
            freehandPoints = sel.freehandPoints,
            inverted = sel.inverted
        )
        return updateLayer(project, layerId) { it.copy(mask = mask) }
    }

    fun invertSelection(project: ImageProjectModel): ImageProjectModel {
        val sel = project.selection ?: return project
        return project.copy(selection = sel.copy(inverted = !sel.inverted))
    }

    fun expandSelection(project: ImageProjectModel, delta: Float): ImageProjectModel {
        val sel = project.selection ?: return project
        return project.copy(selection = sel.copy(rect = sel.rect.expanded(delta)))
    }

    enum class ImageLayerAlignMode(val label: String) {
        CENTER("Center"),
        LEFT("Left"),
        RIGHT("Right"),
        TOP("Top"),
        BOTTOM("Bottom")
    }

    fun alignLayerToCanvas(
        project: ImageProjectModel,
        layerId: String,
        mode: ImageLayerAlignMode
    ): ImageProjectModel = updateLayer(project, layerId) { layer ->
        val halfSpanX = ((1f - layer.scaleX.coerceIn(0.05f, 1f)) / 2f).coerceAtLeast(0f)
        val halfSpanY = ((1f - layer.scaleY.coerceIn(0.05f, 1f)) / 2f).coerceAtLeast(0f)
        when (mode) {
            ImageLayerAlignMode.CENTER -> layer.copy(offsetXRatio = 0f, offsetYRatio = 0f)
            ImageLayerAlignMode.LEFT -> layer.copy(offsetXRatio = -halfSpanX)
            ImageLayerAlignMode.RIGHT -> layer.copy(offsetXRatio = halfSpanX)
            ImageLayerAlignMode.TOP -> layer.copy(offsetYRatio = -halfSpanY)
            ImageLayerAlignMode.BOTTOM -> layer.copy(offsetYRatio = halfSpanY)
        }
    }

    /**
     * Composites the specified layer with the layer immediately below it into a lossless PNG raster layer.
     */
    suspend fun mergeLayerDown(
        project: ImageProjectModel,
        layerId: String,
        cacheDir: File
    ): Result<ImageProjectModel> = withContext(Dispatchers.Default) {
        runCatching {
            val idx = project.layers.indexOfFirst { it.id == layerId }
            require(idx > 0) { "Select a layer above the base layer to merge down." }
            val subProject = project.copy(
                layers = listOf(project.layers[idx - 1], project.layers[idx]),
                retouchSpots = emptyList(),
                perspective = PerspectiveWarpSpec(),
                customCropRect = null,
                aspectPreset = ImageAspectPreset.ORIGINAL,
                rotateDegrees = 0,
                straightenDegrees = 0f,
                flipHorizontal = false,
                flipVertical = false,
                borderWidthPx = 0,
                removeBackground = false,
                watermarkText = "",
                strokes = emptyList()
            )
            val mergedBmp = renderComposite(subProject, maxDimension = 2048).getOrThrow()
            cacheDir.mkdirs()
            val outPng = File(cacheDir, "merged_layer_${System.nanoTime()}.png")
            try {
                FileOutputStream(outPng).use { os ->
                    require(mergedBmp.compress(Bitmap.CompressFormat.PNG, 100, os)) { "Failed to write merged layer PNG." }
                }
            } finally {
                mergedBmp.recycle()
            }
            val mergedLayer = ImageLayer(
                id = "lyr_${System.nanoTime()}",
                name = "${project.layers[idx - 1].name} + ${project.layers[idx].name}",
                kind = ImageLayerKind.RASTER_IMAGE,
                sourceFilePath = outPng.absolutePath,
                visible = true,
                opacity = 1f,
                blendMode = ImageBlendMode.NORMAL
            )
            val nextLayers = project.layers.toMutableList().apply {
                removeAt(idx)
                set(idx - 1, mergedLayer)
            }
            project.copy(layers = nextLayers, activeLayerId = mergedLayer.id)
        }
    }

    /**
     * Flattens all visible layers into a single lossless PNG raster layer while preserving global transforms.
     */
    suspend fun flattenVisibleLayers(
        project: ImageProjectModel,
        cacheDir: File
    ): Result<ImageProjectModel> = withContext(Dispatchers.Default) {
        runCatching {
            require(project.layers.size > 1) { "Project already has a single layer." }
            val flatSub = project.copy(
                retouchSpots = emptyList(),
                perspective = PerspectiveWarpSpec(),
                customCropRect = null,
                aspectPreset = ImageAspectPreset.ORIGINAL,
                rotateDegrees = 0,
                straightenDegrees = 0f,
                flipHorizontal = false,
                flipVertical = false,
                borderWidthPx = 0,
                removeBackground = false,
                watermarkText = "",
                strokes = emptyList()
            )
            val flatBmp = renderComposite(flatSub, maxDimension = 2048).getOrThrow()
            cacheDir.mkdirs()
            val outPng = File(cacheDir, "flattened_${System.nanoTime()}.png")
            try {
                FileOutputStream(outPng).use { os ->
                    require(flatBmp.compress(Bitmap.CompressFormat.PNG, 100, os)) { "Failed to write flattened PNG." }
                }
            } finally {
                flatBmp.recycle()
            }
            val flatLayer = ImageLayer(
                id = "layer_base",
                name = "Flattened Canvas",
                kind = ImageLayerKind.RASTER_IMAGE,
                sourceFilePath = outPng.absolutePath,
                visible = true,
                opacity = 1f,
                blendMode = ImageBlendMode.NORMAL
            )
            project.copy(
                layers = listOf(flatLayer),
                groups = emptyList(),
                activeLayerId = flatLayer.id
            )
        }
    }

    // ---- Real Multi-Layer Rendering Engine ----

    suspend fun renderComposite(
        project: ImageProjectModel,
        maxDimension: Int = 1440,
        showMaskOverlayForLayerId: String? = null
    ): Result<Bitmap> = withContext(Dispatchers.Default) {
        runCatching {
            val safeCap = resourceManager?.queryMemoryBudget()?.recommendedMaxImageDim?.let {
                min(maxDimension, it)
            } ?: maxDimension

            val baseFile = File(project.baseSourcePath)
            val baseBitmap = baseEngine.decodeOrientedBitmap(baseFile, maxDimension = safeCap).getOrThrow()
            val canvasW = baseBitmap.width
            val canvasH = baseBitmap.height
            val composite = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(composite)
            val groupVisibility = project.groups.associate { it.id to it.visible }

            project.layers.forEach { layer ->
                val groupVisible = layer.groupId?.let { groupVisibility[it] ?: true } ?: true
                if (!layer.visible || !groupVisible || layer.opacity <= 0.005f) return@forEach

                when (layer.kind) {
                    ImageLayerKind.ADJUSTMENT -> {
                        if (!layer.adjustments.isNeutral()) {
                            val adjusted = applyLayerAdjustments(composite, layer.adjustments)
                            val masked = applyMaskAndSelection(
                                layerBitmap = adjusted,
                                mask = layer.mask,
                                selection = if (layer.id == project.activeLayerId) project.selection else null
                            )
                            if (masked !== adjusted) adjusted.recycle()
                            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                alpha = (layer.opacity.coerceIn(0f, 1f) * 255).roundToInt()
                            }
                            canvas.drawBitmap(masked, 0f, 0f, paint)
                            masked.recycle()
                        }
                    }

                    else -> {
                        val layerBmp = renderSingleLayerBitmap(
                            layer = layer,
                            canvasW = canvasW,
                            canvasH = canvasH,
                            baseFile = baseFile,
                            baseBitmap = baseBitmap,
                            maxDimension = safeCap
                        )
                        if (layerBmp != null) {
                            var processed = if (!layer.adjustments.isNeutral()) {
                                applyLayerAdjustments(layerBmp, layer.adjustments).also {
                                    if (it !== layerBmp) layerBmp.recycle()
                                }
                            } else layerBmp

                            // Apply layer mask (and active selection if targeting this non-base layer)
                            val maskToUse = layer.mask
                            val selToUse = if (layer.id == project.activeLayerId && layer.id != "layer_base") project.selection else null
                            if ((maskToUse != null && maskToUse.enabled) || selToUse != null) {
                                val masked = applyMaskAndSelection(processed, maskToUse, selToUse)
                                if (masked !== processed) processed.recycle()
                                processed = masked
                            }

                            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                                alpha = (layer.opacity.coerceIn(0f, 1f) * 255).roundToInt()
                                if (layer.blendMode != ImageBlendMode.NORMAL) {
                                    xfermode = PorterDuffXfermode(mapBlendMode(layer.blendMode))
                                }
                            }
                            canvas.drawBitmap(processed, 0f, 0f, paint)
                            processed.recycle()
                        }
                    }
                }
            }
            baseBitmap.recycle()

            var result = composite

            // Retouch spots (Blemish heal & Red-Eye correction)
            if (project.retouchSpots.isNotEmpty()) {
                val retouched = applyRetouchSpots(result, project.retouchSpots, project.selection)
                if (retouched !== result) result.recycle()
                result = retouched
            }

            // Perspective warp (keystone / tilt correction)
            if (!project.perspective.isNeutral) {
                val warped = applyPerspectiveWarp(result, project.perspective)
                if (warped !== result) result.recycle()
                result = warped
            }

            // Selection-based or custom crop + global transforms, background removal, border, strokes & watermark
            if (project.customCropRect != null) {
                val nr = project.customCropRect.normalized()
                val cx = (nr.left * result.width).roundToInt().coerceIn(0, result.width - 1)
                val cy = (nr.top * result.height).roundToInt().coerceIn(0, result.height - 1)
                val cw = (nr.width * result.width).roundToInt().coerceIn(1, result.width - cx)
                val ch = (nr.height * result.height).roundToInt().coerceIn(1, result.height - cy)
                val cropped = Bitmap.createBitmap(result, cx, cy, cw, ch)
                if (cropped !== result) result.recycle()
                result = cropped
            }

            val globalSpec = ImageEditSpec(
                aspectPreset = project.aspectPreset,
                rotateDegrees = project.rotateDegrees,
                straightenDegrees = project.straightenDegrees,
                flipHorizontal = project.flipHorizontal,
                flipVertical = project.flipVertical,
                borderWidthPx = project.borderWidthPx,
                borderColorArgb = project.borderColorArgb,
                removeBackground = project.removeBackground,
                bgTolerance = project.bgTolerance,
                bgReplacementColorArgb = project.bgReplacementColorArgb,
                watermarkText = project.watermarkText,
                watermarkOpacity = project.watermarkOpacity,
                watermarkColorArgb = project.watermarkColorArgb,
                resizeMaxWidth = project.resizeMaxWidth,
                strokes = project.strokes.map { s ->
                    ImageMarkupStroke(
                        points = s.points.map { it.x to it.y },
                        colorArgb = s.colorArgb,
                        widthRatio = s.widthRatio
                    )
                }
            )
            val finalBmp = baseEngine.applyEdits(result, globalSpec)
            if (finalBmp !== result) result.recycle()

            // Optional mask preview tint overlay (for interactive mask editing only, never exported)
            if (showMaskOverlayForLayerId != null) {
                val maskLayer = project.layers.firstOrNull { it.id == showMaskOverlayForLayerId }
                val maskSpec = maskLayer?.mask
                if (maskSpec != null && maskSpec.enabled) {
                    val overlayCanvas = Canvas(finalBmp)
                    val path = buildShapePath(maskSpec.shape, maskSpec.rect, maskSpec.freehandPoints, finalBmp.width.toFloat(), finalBmp.height.toFloat())
                    val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(95, 224, 62, 62)
                        style = Paint.Style.FILL
                    }
                    overlayCanvas.save()
                    if (!maskSpec.inverted) {
                        overlayCanvas.clipOutPathCompat(path)
                    } else {
                        overlayCanvas.clipPath(path)
                    }
                    overlayCanvas.drawRect(0f, 0f, finalBmp.width.toFloat(), finalBmp.height.toFloat(), maskPaint)
                    overlayCanvas.restore()
                }
            }

            finalBmp
        }
    }

    suspend fun exportLayeredProject(
        project: ImageProjectModel,
        outputFile: File,
        options: ImageExportOptions
    ): Result<ImageExportReport> = withContext(Dispatchers.IO) {
        runCatching {
            val preflight = resourceManager?.checkStoragePreflight(
                targetDir = outputFile.parentFile ?: outputFile,
                estimatedOutputBytes = 8L * 1024L * 1024L
            )
            if (preflight != null && !preflight.hasEnoughSpace) {
                error(preflight.message)
            }

            val maxDim = if (options.maxWidthPx in 64..6000) options.maxWidthPx else 3072
            var rendered = renderComposite(project, maxDimension = maxDim, showMaskOverlayForLayerId = null).getOrThrow()

            val effectiveFmt = if (project.removeBackground && project.bgReplacementColorArgb == null && options.preserveTransparency) {
                ImageExportFormat.PNG
            } else options.format

            // Flatten onto matte background when exporting opaque JPEG
            if (effectiveFmt == ImageExportFormat.JPEG || !options.preserveTransparency) {
                val flattened = Bitmap.createBitmap(rendered.width, rendered.height, Bitmap.Config.ARGB_8888)
                val c = Canvas(flattened)
                c.drawColor(options.matteColorArgb)
                c.drawBitmap(rendered, 0f, 0f, null)
                rendered.recycle()
                rendered = flattened
            }

            val compressFmt = when (effectiveFmt) {
                ImageExportFormat.PNG -> Bitmap.CompressFormat.PNG
                ImageExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
                ImageExportFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                }
            }

            var usedQuality = options.quality.coerceIn(15, 100)
            val targetKb = options.targetMaxKb
            if (targetKb != null && targetKb > 10 && effectiveFmt != ImageExportFormat.PNG) {
                val targetBytes = targetKb * 1024L
                var lo = 15
                var hi = 95
                var bestBytes: ByteArray? = null
                var bestQ = lo
                while (lo <= hi) {
                    val mid = (lo + hi) / 2
                    val baos = ByteArrayOutputStream()
                    rendered.compress(compressFmt, mid, baos)
                    val bytes = baos.toByteArray()
                    if (bytes.size <= targetBytes) {
                        bestBytes = bytes
                        bestQ = mid
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                val finalBytes = bestBytes ?: ByteArrayOutputStream().also {
                    rendered.compress(compressFmt, 15, it)
                }.toByteArray()
                usedQuality = bestQ
                FileOutputStream(outputFile).use { it.write(finalBytes) }
            } else {
                FileOutputStream(outputFile).use { out ->
                    rendered.compress(compressFmt, usedQuality, out)
                }
            }

            // Optionally preserve basic EXIF tags (artist/software/datetime) when requested on JPEG
            if (options.preserveExifMetadata && effectiveFmt == ImageExportFormat.JPEG) {
                runCatching {
                    val srcExif = ExifInterface(project.baseSourcePath)
                    val dstExif = ExifInterface(outputFile.absolutePath)
                    listOf(
                        ExifInterface.TAG_DATETIME,
                        ExifInterface.TAG_MAKE,
                        ExifInterface.TAG_MODEL,
                        ExifInterface.TAG_COPYRIGHT
                    ).forEach { tag ->
                        srcExif.getAttribute(tag)?.let { dstExif.setAttribute(tag, it) }
                    }
                    dstExif.saveAttributes()
                }
            }

            val srcSize = File(project.baseSourcePath).takeIf { it.exists() }?.length() ?: 0L
            val report = ImageExportReport(
                outputFile = outputFile,
                width = rendered.width,
                height = rendered.height,
                originalBytes = srcSize,
                resultingBytes = outputFile.length(),
                qualityUsed = usedQuality,
                format = effectiveFmt
            )
            rendered.recycle()
            report
        }
    }

    /**
     * Independent per-file batch image processing.
     * One corrupt or failing image never invalidates or corrupts other outputs.
     */
    suspend fun batchProcessImages(
        sourceFiles: List<File>,
        outputDir: File,
        settings: BatchImageSettings,
        onProgress: (index: Int, total: Int, fileName: String) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): BatchImageReport = withContext(Dispatchers.IO) {
        outputDir.mkdirs()
        val results = mutableListOf<BatchImageItemResult>()
        var wasCancelled = false

        for ((idx, src) in sourceFiles.withIndex()) {
            if (isCancelled()) {
                wasCancelled = true
                break
            }
            onProgress(idx, sourceFiles.size, src.name)
            val baseName = "${src.nameWithoutExtension}_${settings.suffix.ifBlank { "batch" }}"
            var outFile = File(outputDir, "$baseName.${settings.format.ext}")
            var counter = 1
            while (outFile.exists() || outFile.canonicalPath == src.canonicalPath) {
                outFile = File(outputDir, "${baseName}_$counter.${settings.format.ext}")
                counter++
            }

            val itemResult = runCatching {
                require(src.exists() && src.length() > 0) { "Source image is missing or empty." }
                val project = ImageProjectModel.fromBaseImage(src.absolutePath, src.nameWithoutExtension).let { p ->
                    p.copy(
                        layers = p.layers.map { it.copy(adjustments = settings.adjustments) },
                        resizeMaxWidth = settings.resizeMaxWidth,
                        watermarkText = settings.watermarkText
                    )
                }
                val rep = exportLayeredProject(
                    project = project,
                    outputFile = outFile,
                    options = ImageExportOptions(
                        format = settings.format,
                        quality = settings.quality,
                        maxWidthPx = settings.resizeMaxWidth.takeIf { it > 0 } ?: 3072,
                        preserveExifMetadata = !settings.stripExif
                    )
                ).getOrThrow()

                val validation = validator?.validateOutput(rep.outputFile, src)
                val isValid = validation?.isValid ?: (rep.outputFile.exists() && rep.outputFile.length() > 0)
                if (!isValid) {
                    runCatching { rep.outputFile.delete() }
                    BatchImageItemResult(
                        sourceFile = src,
                        outputFile = null,
                        succeeded = false,
                        validated = false,
                        errorMessage = validation?.summary ?: "Output failed validation"
                    )
                } else {
                    BatchImageItemResult(
                        sourceFile = src,
                        outputFile = rep.outputFile,
                        succeeded = true,
                        validated = true,
                        summary = "${rep.width}×${rep.height}px · ${PdfValidationAndIo.formatBytes(rep.resultingBytes)}"
                    )
                }
            }.getOrElse { err ->
                runCatching { if (outFile.exists()) outFile.delete() }
                BatchImageItemResult(
                    sourceFile = src,
                    outputFile = null,
                    succeeded = false,
                    validated = false,
                    errorMessage = err.message ?: "Image processing failed"
                )
            }
            results += itemResult
        }

        BatchImageReport(items = results, cancelled = wasCancelled)
    }

    // ---- Internal Rendering Helpers ----

    private suspend fun renderSingleLayerBitmap(
        layer: ImageLayer,
        canvasW: Int,
        canvasH: Int,
        baseFile: File,
        baseBitmap: Bitmap,
        maxDimension: Int
    ): Bitmap? {
        val out = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val tx = layer.offsetXRatio * canvasW
        val ty = layer.offsetYRatio * canvasH

        c.save()
        c.translate(canvasW / 2f + tx, canvasH / 2f + ty)
        c.rotate(layer.rotationDeg)
        c.scale(layer.scaleX.coerceIn(0.05f, 6f), layer.scaleY.coerceIn(0.05f, 6f))
        c.translate(-canvasW / 2f, -canvasH / 2f)

        when (layer.kind) {
            ImageLayerKind.RASTER_IMAGE -> {
                val srcBmp = if (layer.sourceFilePath == null || layer.sourceFilePath == baseFile.absolutePath) {
                    baseBitmap
                } else {
                    baseEngine.decodeOrientedBitmap(File(layer.sourceFilePath), maxDimension).getOrNull()
                }
                if (srcBmp != null) {
                    val dstRect = Rect(0, 0, canvasW, canvasH)
                    c.drawBitmap(srcBmp, null, dstRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    if (srcBmp !== baseBitmap) srcBmp.recycle()
                }
            }

            ImageLayerKind.SOLID_FILL -> {
                c.drawColor(layer.fillColorArgb)
            }

            ImageLayerKind.SHAPE -> {
                val nr = layer.shapeRect.normalized()
                val rectF = RectF(nr.left * canvasW, nr.top * canvasH, nr.right * canvasW, nr.bottom * canvasH)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = layer.fillColorArgb
                    style = Paint.Style.FILL
                }
                if (layer.shapeIsEllipse) {
                    c.drawOval(rectF, paint)
                } else {
                    c.drawRoundRect(rectF, 12f, 12f, paint)
                }
            }

            ImageLayerKind.TEXT -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = layer.textColorArgb
                    textSize = (min(canvasW, canvasH) * layer.textSizeRatio.coerceIn(0.02f, 0.3f)).coerceAtLeast(18f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                    setShadowLayer(4f, 1.5f, 1.5f, Color.argb(140, 0, 0, 0))
                }
                val lines = layer.textContent.lines().ifEmpty { listOf("") }
                val lineHeight = paint.textSize * 1.25f
                val startY = (canvasH / 2f) - ((lines.size - 1) * lineHeight / 2f)
                lines.forEachIndexed { idx, line ->
                    c.drawText(line, canvasW / 2f, startY + idx * lineHeight, paint)
                }
            }

            ImageLayerKind.ADJUSTMENT -> Unit
        }
        c.restore()
        return out
    }

    internal fun applyLayerAdjustments(src: Bitmap, adj: LayerAdjustmentSpec): Bitmap {
        // 1. Base ColorMatrix + Blur + Sharpen via existing ImageStudioEngine
        val mappedSpec = ImageEditSpec(
            filter = adj.filter,
            brightness = adj.brightness,
            contrast = adj.contrast,
            exposure = adj.exposure,
            saturation = adj.saturation,
            temperature = adj.temperature,
            tint = adj.tint,
            blurRadius = adj.blurRadius,
            sharpenAmount = adj.sharpenAmount
        )
        var cur = baseEngine.applyEdits(src, mappedSpec)

        // 2. Highlights / Shadows recovery + Levels (black/white/gamma) pixel LUT
        val needsToneLut = abs(adj.highlights) > 0.5f || abs(adj.shadows) > 0.5f ||
            adj.levelsBlack > 0.005f || adj.levelsWhite < 0.995f || abs(adj.levelsGamma - 1f) > 0.01f
        if (needsToneLut) {
            val toned = applyToneAndLevelsLut(cur, adj)
            if (toned !== cur) cur.recycle()
            cur = toned
        }

        // 3. Edge-preserving 3x3 luminance/chroma denoise smoothing (Forge Studio 2.8)
        if (adj.denoiseAmount > 0.01f) {
            val denoised = applyDenoiseSmoothing(cur, adj.denoiseAmount)
            if (denoised !== cur) cur.recycle()
            cur = denoised
        }

        // 4. Radial optical vignette falloff (Forge Studio 2.8)
        if (adj.vignetteAmount > 0.01f) {
            val vignetted = applyRadialVignette(cur, adj.vignetteAmount)
            if (vignetted !== cur) cur.recycle()
            cur = vignetted
        }
        return cur
    }

    private fun applyDenoiseSmoothing(src: Bitmap, amount: Float): Bitmap {
        val strength = amount.coerceIn(0f, 1f)
        val w = src.width
        val h = src.height
        if (w < 3 || h < 3) return src
        val input = IntArray(w * h)
        src.getPixels(input, 0, w, 0, 0, w, h)
        val output = input.copyOf()
        val edgeThreshold = 22f + strength * 38f

        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                val c = input[idx]
                val a = (c ushr 24) and 0xFF
                val cr = (c ushr 16) and 0xFF
                val cg = (c ushr 8) and 0xFF
                val cb = c and 0xFF
                var sumR = cr.toFloat()
                var sumG = cg.toFloat()
                var sumB = cb.toFloat()
                var weightSum = 1f

                for (dy in -1..1) {
                    val nRow = (y + dy) * w
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nc = input[nRow + x + dx]
                        val nr = (nc ushr 16) and 0xFF
                        val ng = (nc ushr 8) and 0xFF
                        val nb = nc and 0xFF
                        val diff = (abs(nr - cr) + abs(ng - cg) + abs(nb - cb)) / 3f
                        if (diff < edgeThreshold) {
                            val wt = (1f - diff / edgeThreshold) * strength
                            sumR += nr * wt
                            sumG += ng * wt
                            sumB += nb * wt
                            weightSum += wt
                        }
                    }
                }
                val r = (sumR / weightSum).roundToInt().coerceIn(0, 255)
                val g = (sumG / weightSum).roundToInt().coerceIn(0, 255)
                val b = (sumB / weightSum).roundToInt().coerceIn(0, 255)
                output[idx] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(output, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun applyRadialVignette(src: Bitmap, amount: Float): Bitmap {
        val strength = amount.coerceIn(0f, 1f) * 0.82f
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val cx = w * 0.5f
        val cy = h * 0.5f
        val invMaxDist = 1f / sqrt(cx * cx + cy * cy).coerceAtLeast(1f)

        for (y in 0 until h) {
            val dy = y - cy
            val dy2 = dy * dy
            val row = y * w
            for (x in 0 until w) {
                val dx = x - cx
                val normDist = (sqrt(dx * dx + dy2) * invMaxDist).coerceIn(0f, 1f)
                val falloff = 1f - strength * normDist * normDist
                val idx = row + x
                val px = pixels[idx]
                val a = (px ushr 24) and 0xFF
                val r = (((px ushr 16) and 0xFF) * falloff).roundToInt().coerceIn(0, 255)
                val g = (((px ushr 8) and 0xFF) * falloff).roundToInt().coerceIn(0, 255)
                val b = ((px and 0xFF) * falloff).roundToInt().coerceIn(0, 255)
                pixels[idx] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun applyToneAndLevelsLut(src: Bitmap, adj: LayerAdjustmentSpec): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val black = adj.levelsBlack.coerceIn(0f, 0.45f)
        val white = adj.levelsWhite.coerceIn(black + 0.1f, 1f)
        val invGamma = 1f / adj.levelsGamma.coerceIn(0.35f, 2.5f)
        val hiDelta = (adj.highlights / 100f).coerceIn(-1f, 1f) * 0.35f
        val shDelta = (adj.shadows / 100f).coerceIn(-1f, 1f) * 0.35f

        val lut = IntArray(256) { v ->
            var x = v / 255f
            // Levels remap
            x = ((x - black) / (white - black)).coerceIn(0f, 1f)
            x = x.pow(invGamma).coerceIn(0f, 1f)
            // Shadows affect low luminance, highlights affect high luminance smoothly
            val shadowWeight = (1f - x).pow(2f)
            val highlightWeight = x.pow(2f)
            x = (x + shDelta * shadowWeight + hiDelta * highlightWeight).coerceIn(0f, 1f)
            (x * 255f).roundToInt().coerceIn(0, 255)
        }

        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            val r = lut[(px ushr 16) and 0xFF]
            val g = lut[(px ushr 8) and 0xFF]
            val b = lut[px and 0xFF]
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun applyMaskAndSelection(
        layerBitmap: Bitmap,
        mask: LayerMaskSpec?,
        selection: ImageSelection?
    ): Bitmap {
        val w = layerBitmap.width
        val h = layerBitmap.height
        val out = layerBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)

        fun applyAlphaRegion(shape: SelectionShapeKind, rect: NormalizedRect, pts: List<NormalizedPoint>, inverted: Boolean) {
            val maskBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val mc = Canvas(maskBmp)
            val path = buildShapePath(shape, rect, pts, w.toFloat(), h.toFloat())
            val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            if (inverted) {
                mc.drawColor(Color.WHITE)
                val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                }
                mc.drawPath(path, clearPaint)
            } else {
                mc.drawPath(path, solid)
            }
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            c.drawBitmap(maskBmp, 0f, 0f, maskPaint)
            maskBmp.recycle()
        }

        if (mask != null && mask.enabled) {
            applyAlphaRegion(mask.shape, mask.rect, mask.freehandPoints, mask.inverted)
        }
        if (selection != null) {
            applyAlphaRegion(selection.shape, selection.rect, selection.freehandPoints, selection.inverted)
        }
        return out
    }

    private fun buildShapePath(
        shape: SelectionShapeKind,
        rect: NormalizedRect,
        points: List<NormalizedPoint>,
        w: Float,
        h: Float
    ): Path {
        val nr = rect.normalized()
        val rectF = RectF(nr.left * w, nr.top * h, nr.right * w, nr.bottom * h)
        return Path().apply {
            when (shape) {
                SelectionShapeKind.RECTANGLE -> addRect(rectF, Path.Direction.CW)
                SelectionShapeKind.ELLIPSE -> addOval(rectF, Path.Direction.CW)
                SelectionShapeKind.FREEHAND -> {
                    if (points.size >= 3) {
                        moveTo(points.first().x * w, points.first().y * h)
                        for (i in 1 until points.size) {
                            lineTo(points[i].x * w, points[i].y * h)
                        }
                        close()
                    } else {
                        addRect(rectF, Path.Direction.CW)
                    }
                }
            }
        }
    }

    private fun applyPerspectiveWarp(src: Bitmap, warp: PerspectiveWarpSpec): Bitmap {
        val w = src.width.toFloat()
        val h = src.height.toFloat()
        val dx = warp.horizontalTilt.coerceIn(-0.25f, 0.25f) * w * 0.5f
        val dy = warp.verticalTilt.coerceIn(-0.25f, 0.25f) * h * 0.5f

        val srcPoly = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
        val dstPoly = floatArrayOf(
            max(0f, dx), max(0f, dy),
            w - max(0f, dx), max(0f, -dy),
            w - max(0f, -dx), h - max(0f, -dy),
            max(0f, -dx), h - max(0f, dy)
        )
        val matrix = Matrix()
        matrix.setPolyToPoly(srcPoly, 0, dstPoly, 0, 4)

        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(src, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun applyRetouchSpots(src: Bitmap, spots: List<RetouchSpot>, selection: ImageSelection?): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val copy = pixels.copyOf()

        val selRect = selection?.rect?.normalized()

        spots.forEach { spot ->
            val cx = (spot.xRatio * w).roundToInt().coerceIn(0, w - 1)
            val cy = (spot.yRatio * h).roundToInt().coerceIn(0, h - 1)
            val rad = (spot.radiusRatio * min(w, h)).roundToInt().coerceIn(4, min(w, h) / 4)
            val radSq = rad * rad

            // For blemish healing, sample perimeter ring average color + smooth radial patch blend
            var ringR = 0L; var ringG = 0L; var ringB = 0L; var ringCount = 0L
            if (spot.kind == RetouchKind.BLEMISH_HEAL) {
                for (dy in -rad..rad) {
                    for (dx in -rad..rad) {
                        val dSq = dx * dx + dy * dy
                        if (dSq in ((rad - 2) * (rad - 2))..radSq) {
                            val px = (cx + dx).coerceIn(0, w - 1)
                            val py = (cy + dy).coerceIn(0, h - 1)
                            val col = copy[py * w + px]
                            ringR += (col ushr 16) and 0xFF
                            ringG += (col ushr 8) and 0xFF
                            ringB += col and 0xFF
                            ringCount++
                        }
                    }
                }
            }
            val avgR = if (ringCount > 0) (ringR / ringCount).toInt() else 128
            val avgG = if (ringCount > 0) (ringG / ringCount).toInt() else 128
            val avgB = if (ringCount > 0) (ringB / ringCount).toInt() else 128

            for (dy in -rad..rad) {
                val py = cy + dy
                if (py !in 0 until h) continue
                for (dx in -rad..rad) {
                    val px = cx + dx
                    if (px !in 0 until w) continue
                    val dSq = dx * dx + dy * dy
                    if (dSq > radSq) continue

                    if (selRect != null) {
                        val nx = px.toFloat() / w
                        val ny = py.toFloat() / h
                        val inside = nx in selRect.left..selRect.right && ny in selRect.top..selRect.bottom
                        if (selection.inverted && inside) continue
                        if (!selection.inverted && !inside) continue
                    }

                    val distRatio = sqrt(dSq.toFloat()) / rad.toFloat()
                    val falloff = ((1f - distRatio) * spot.strength).coerceIn(0f, 1f)
                    val idx = py * w + px
                    val orig = pixels[idx]
                    val a = (orig ushr 24) and 0xFF
                    val r = (orig ushr 16) and 0xFF
                    val g = (orig ushr 8) and 0xFF
                    val b = orig and 0xFF

                    when (spot.kind) {
                        RetouchKind.BLEMISH_HEAL -> {
                            val nr = (r * (1f - falloff) + avgR * falloff).roundToInt().coerceIn(0, 255)
                            val ng = (g * (1f - falloff) + avgG * falloff).roundToInt().coerceIn(0, 255)
                            val nb = (b * (1f - falloff) + avgB * falloff).roundToInt().coerceIn(0, 255)
                            pixels[idx] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                        }
                        RetouchKind.RED_EYE -> {
                            val avgGb = (g + b) / 2f
                            if (r > avgGb * 1.45f && r > 65) {
                                val target = (avgGb * 0.65f).roundToInt().coerceIn(0, 255)
                                val nr = (r * (1f - falloff) + target * falloff).roundToInt().coerceIn(0, 255)
                                val ng = (g * (1f - falloff * 0.3f)).roundToInt().coerceIn(0, 255)
                                val nb = (b * (1f - falloff * 0.3f)).roundToInt().coerceIn(0, 255)
                                pixels[idx] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                            }
                        }
                    }
                }
            }
        }

        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun mapBlendMode(mode: ImageBlendMode): PorterDuff.Mode = when (mode) {
        ImageBlendMode.NORMAL -> PorterDuff.Mode.SRC_OVER
        ImageBlendMode.MULTIPLY -> PorterDuff.Mode.MULTIPLY
        ImageBlendMode.SCREEN -> PorterDuff.Mode.SCREEN
        ImageBlendMode.OVERLAY -> PorterDuff.Mode.OVERLAY
        ImageBlendMode.DARKEN -> PorterDuff.Mode.DARKEN
        ImageBlendMode.LIGHTEN -> PorterDuff.Mode.LIGHTEN
        ImageBlendMode.ADD -> PorterDuff.Mode.ADD
    }

    private fun Canvas.clipOutPathCompat(path: Path) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            clipOutPath(path)
        } else {
            @Suppress("DEPRECATION")
            clipPath(path, Region.Op.DIFFERENCE)
        }
    }
}
