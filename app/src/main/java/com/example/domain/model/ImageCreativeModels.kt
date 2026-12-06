package com.example.domain.model

import com.example.engine.ImageAspectPreset
import com.example.engine.ImageFilterPreset
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
enum class ImageLayerKind(val label: String) {
    RASTER_IMAGE("Image"),
    SOLID_FILL("Solid Fill"),
    TEXT("Text"),
    ADJUSTMENT("Adjustment"),
    SHAPE("Shape")
}

@Serializable
enum class ImageBlendMode(val label: String) {
    NORMAL("Normal"),
    MULTIPLY("Multiply"),
    SCREEN("Screen"),
    OVERLAY("Overlay"),
    DARKEN("Darken"),
    LIGHTEN("Lighten"),
    ADD("Linear Dodge")
}

@Serializable
enum class SelectionShapeKind(val label: String) {
    RECTANGLE("Rectangle"),
    ELLIPSE("Ellipse"),
    FREEHAND("Freehand")
}

@Serializable
data class NormalizedPoint(
    val x: Float,
    val y: Float
)

@Serializable
data class NormalizedRect(
    val left: Float = 0.1f,
    val top: Float = 0.1f,
    val right: Float = 0.9f,
    val bottom: Float = 0.9f
) {
    val width: Float get() = (right - left).coerceAtLeast(0.01f)
    val height: Float get() = (bottom - top).coerceAtLeast(0.01f)

    fun normalized(): NormalizedRect {
        val l = minOf(left, right).coerceIn(0f, 1f)
        val r = maxOf(left, right).coerceIn(0f, 1f)
        val t = minOf(top, bottom).coerceIn(0f, 1f)
        val b = maxOf(top, bottom).coerceIn(0f, 1f)
        return NormalizedRect(l, t, r.coerceAtLeast(l + 0.01f).coerceAtMost(1f), b.coerceAtLeast(t + 0.01f).coerceAtMost(1f))
    }

    fun expanded(delta: Float): NormalizedRect = NormalizedRect(
        left = (left - delta).coerceIn(0f, 0.98f),
        top = (top - delta).coerceIn(0f, 0.98f),
        right = (right + delta).coerceIn(0.02f, 1f),
        bottom = (bottom + delta).coerceIn(0.02f, 1f)
    ).normalized()
}

@Serializable
data class ImageSelection(
    val shape: SelectionShapeKind = SelectionShapeKind.RECTANGLE,
    val rect: NormalizedRect = NormalizedRect(0.15f, 0.15f, 0.85f, 0.85f),
    val freehandPoints: List<NormalizedPoint> = emptyList(),
    val inverted: Boolean = false
)

@Serializable
data class LayerMaskSpec(
    val enabled: Boolean = true,
    val shape: SelectionShapeKind = SelectionShapeKind.RECTANGLE,
    val rect: NormalizedRect = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
    val freehandPoints: List<NormalizedPoint> = emptyList(),
    val inverted: Boolean = false
)

@Serializable
data class LayerAdjustmentSpec(
    val filter: ImageFilterPreset = ImageFilterPreset.ORIGINAL,
    val brightness: Float = 0f,     // -100..100
    val contrast: Float = 1f,       // 0.4..2.0
    val exposure: Float = 0f,       // -1.0..1.0
    val saturation: Float = 1f,     // 0..2.0
    val temperature: Float = 0f,    // -50..50
    val tint: Float = 0f,           // -50..50
    val highlights: Float = 0f,     // -100..100
    val shadows: Float = 0f,        // -100..100
    val levelsBlack: Float = 0f,    // 0..0.45
    val levelsWhite: Float = 1f,    // 0.55..1.0
    val levelsGamma: Float = 1f,    // 0.4..2.4
    val blurRadius: Int = 0,        // 0..12
    val sharpenAmount: Float = 0f,  // 0..1.0
    val denoiseAmount: Float = 0f,  // 0..1.0
    val vignetteAmount: Float = 0f  // 0..1.0
) {
    fun isNeutral(): Boolean =
        filter == ImageFilterPreset.ORIGINAL &&
            brightness == 0f && contrast == 1f && exposure == 0f &&
            saturation == 1f && temperature == 0f && tint == 0f &&
            highlights == 0f && shadows == 0f &&
            levelsBlack <= 0.001f && levelsWhite >= 0.999f && kotlin.math.abs(levelsGamma - 1f) < 0.01f &&
            blurRadius == 0 && sharpenAmount <= 0.01f &&
            denoiseAmount <= 0.01f && vignetteAmount <= 0.01f
}

@Serializable
enum class RetouchKind(val label: String) {
    BLEMISH_HEAL("Blemish Heal"),
    RED_EYE("Red-Eye Fix")
}

@Serializable
data class RetouchSpot(
    val id: String = "rt_${UUID.randomUUID().toString().take(8)}",
    val kind: RetouchKind = RetouchKind.BLEMISH_HEAL,
    val xRatio: Float,
    val yRatio: Float,
    val radiusRatio: Float = 0.045f,
    val strength: Float = 0.85f
)

@Serializable
data class PerspectiveWarpSpec(
    val horizontalTilt: Float = 0f, // -0.25..0.25
    val verticalTilt: Float = 0f    // -0.25..0.25
) {
    val isNeutral: Boolean get() = kotlin.math.abs(horizontalTilt) < 0.005f && kotlin.math.abs(verticalTilt) < 0.005f
}

@Serializable
data class SerializableStroke(
    val points: List<NormalizedPoint>,
    val colorArgb: Int,
    val widthRatio: Float = 0.008f
)

@Serializable
data class ImageLayer(
    val id: String = "lyr_${UUID.randomUUID().toString().take(8)}",
    val name: String,
    val kind: ImageLayerKind,
    val sourceFilePath: String? = null,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val opacity: Float = 1f,
    val blendMode: ImageBlendMode = ImageBlendMode.NORMAL,
    val offsetXRatio: Float = 0f,
    val offsetYRatio: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotationDeg: Float = 0f,
    val groupId: String? = null,
    val mask: LayerMaskSpec? = null,
    val adjustments: LayerAdjustmentSpec = LayerAdjustmentSpec(),
    val fillColorArgb: Int = 0xFF2563EB.toInt(),
    val textContent: String = "Title Layer",
    val textColorArgb: Int = 0xFFFFFFFF.toInt(),
    val textSizeRatio: Float = 0.075f,
    val shapeRect: NormalizedRect = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f),
    val shapeIsEllipse: Boolean = false
)

@Serializable
data class ImageLayerGroup(
    val id: String = "grp_${UUID.randomUUID().toString().take(8)}",
    val name: String,
    val visible: Boolean = true
)

@Serializable
data class ImageProjectModel(
    val projectId: String = "imgproj_${UUID.randomUUID().toString().take(8)}",
    val title: String = "Untitled Image",
    val baseSourcePath: String,
    val layers: List<ImageLayer> = emptyList(),
    val groups: List<ImageLayerGroup> = emptyList(),
    val activeLayerId: String? = null,
    val selection: ImageSelection? = null,
    val aspectPreset: ImageAspectPreset = ImageAspectPreset.ORIGINAL,
    val customCropRect: NormalizedRect? = null,
    val rotateDegrees: Int = 0,
    val straightenDegrees: Float = 0f,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val perspective: PerspectiveWarpSpec = PerspectiveWarpSpec(),
    val resizeMaxWidth: Int = 0,
    val borderWidthPx: Int = 0,
    val borderColorArgb: Int = 0xFFFFFFFF.toInt(),
    val removeBackground: Boolean = false,
    val bgTolerance: Int = 36,
    val bgReplacementColorArgb: Int? = null,
    val retouchSpots: List<RetouchSpot> = emptyList(),
    val watermarkText: String = "",
    val watermarkOpacity: Float = 0.45f,
    val watermarkColorArgb: Int = 0xFFFFFFFF.toInt(),
    val strokes: List<SerializableStroke> = emptyList()
) {
    val activeLayer: ImageLayer?
        get() = layers.firstOrNull { it.id == activeLayerId } ?: layers.lastOrNull()

    companion object {
        fun fromBaseImage(filePath: String, title: String): ImageProjectModel {
            val baseLayer = ImageLayer(
                id = "layer_base",
                name = "Background",
                kind = ImageLayerKind.RASTER_IMAGE,
                sourceFilePath = filePath
            )
            return ImageProjectModel(
                title = title,
                baseSourcePath = filePath,
                layers = listOf(baseLayer),
                activeLayerId = baseLayer.id
            )
        }
    }
}

@Serializable
data class ImageExportOptions(
    val format: ImageExportFormat = ImageExportFormat.JPEG,
    val quality: Int = 88,
    val targetMaxKb: Int? = null,
    val maxWidthPx: Int = 0,
    val preserveTransparency: Boolean = true,
    val matteColorArgb: Int = 0xFFFFFFFF.toInt(),
    val preserveExifMetadata: Boolean = false
)

data class BatchImageSettings(
    val adjustments: LayerAdjustmentSpec = LayerAdjustmentSpec(),
    val resizeMaxWidth: Int = 1920,
    val format: ImageExportFormat = ImageExportFormat.JPEG,
    val quality: Int = 84,
    val stripExif: Boolean = true,
    val watermarkText: String = "",
    val suffix: String = "batch"
)

data class BatchImageItemResult(
    val sourceFile: File,
    val outputFile: File?,
    val succeeded: Boolean,
    val validated: Boolean,
    val errorMessage: String? = null,
    val summary: String = ""
)

data class BatchImageReport(
    val items: List<BatchImageItemResult>,
    val cancelled: Boolean = false
) {
    val succeededCount: Int get() = items.count { it.succeeded && it.validated }
    val failedCount: Int get() = items.count { !it.succeeded || !it.validated }
    val allSucceededAndValidated: Boolean get() = items.isNotEmpty() && failedCount == 0 && !cancelled
}
