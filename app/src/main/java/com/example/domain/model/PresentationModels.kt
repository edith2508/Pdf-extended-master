package com.example.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class SlideAspectRatio(val label: String, val ratio: Float, val emuWidth: Long, val emuHeight: Long) {
    WIDESCREEN_16_9("16:9", 16f / 9f, 12192000L, 6858000L),
    STANDARD_4_3("4:3", 4f / 3f, 9144000L, 6858000L)
}

@Serializable
enum class SlideLayoutPreset(val label: String) {
    TITLE("Title Slide"),
    TITLE_BODY("Title + Body"),
    TWO_COLUMN("Two Column"),
    IMAGE_CAPTION("Visual + Caption"),
    BLANK("Blank Canvas")
}

@Serializable
enum class SlideShapeKind(val label: String, val ooxmlPrst: String) {
    RECTANGLE("Rectangle", "rect"),
    ROUNDED_RECT("Rounded", "roundRect"),
    OVAL("Oval", "ellipse"),
    LINE("Divider Line", "line"),
    BADGE("Pill Badge", "roundRect")
}

@Serializable
enum class SlideTransitionKind(val label: String, val ooxmlTag: String?) {
    NONE("None", null),
    FADE("Fade", "fade"),
    PUSH("Push", "push"),
    WIPE("Wipe", "wipe"),
    SPLIT("Split", "split")
}

@Serializable
enum class SlideAlignMode(val label: String) {
    LEFT("Left"),
    CENTER_H("Center"),
    RIGHT("Right"),
    TOP("Top"),
    MIDDLE_V("Middle"),
    BOTTOM("Bottom")
}

@Serializable
data class PresentationThemePreset(
    val id: String,
    val name: String,
    val titleBgArgb: Long,
    val contentBgArgb: Long,
    val titleTextOnDarkArgb: Long,
    val headingTextArgb: Long,
    val bodyTextArgb: Long,
    val accentArgb: Long,
    val secondarySurfaceArgb: Long
)

object PresentationThemePresets {
    val all: List<PresentationThemePreset> = listOf(
        PresentationThemePreset(
            id = "modern_slate",
            name = "Modern Slate",
            titleBgArgb = 0xFF0F172AL,
            contentBgArgb = 0xFFFFFFFFL,
            titleTextOnDarkArgb = 0xFFFFFFFFL,
            headingTextArgb = 0xFF0F172AL,
            bodyTextArgb = 0xFF334155L,
            accentArgb = 0xFFF97316L,
            secondarySurfaceArgb = 0xFFF8FAFC
        ),
        PresentationThemePreset(
            id = "executive_navy",
            name = "Executive Navy",
            titleBgArgb = 0xFF1E3A8AL,
            contentBgArgb = 0xFFF8FAFC,
            titleTextOnDarkArgb = 0xFFFFFFFFL,
            headingTextArgb = 0xFF1E3A8AL,
            bodyTextArgb = 0xFF1E293BL,
            accentArgb = 0xFF2563EBL,
            secondarySurfaceArgb = 0xFFEFF6FFL
        ),
        PresentationThemePreset(
            id = "warm_ivory",
            name = "Warm Ivory",
            titleBgArgb = 0xFF431407L,
            contentBgArgb = 0xFFFFFBF5L,
            titleTextOnDarkArgb = 0xFFFFF7EDL,
            headingTextArgb = 0xFF7C2D12L,
            bodyTextArgb = 0xFF44403CL,
            accentArgb = 0xFFD97706L,
            secondarySurfaceArgb = 0xFFFFF7EDL
        ),
        PresentationThemePreset(
            id = "emerald_studio",
            name = "Emerald Studio",
            titleBgArgb = 0xFF064E3BL,
            contentBgArgb = 0xFFFFFFFFL,
            titleTextOnDarkArgb = 0xFFECFDF5L,
            headingTextArgb = 0xFF065F46L,
            bodyTextArgb = 0xFF1F2937L,
            accentArgb = 0xFF059669L,
            secondarySurfaceArgb = 0xFFECFDF5L
        ),
        PresentationThemePreset(
            id = "charcoal_dark",
            name = "Charcoal Dark",
            titleBgArgb = 0xFF111827L,
            contentBgArgb = 0xFF1F2937L,
            titleTextOnDarkArgb = 0xFFF9FAFB,
            headingTextArgb = 0xFFF9FAFB,
            bodyTextArgb = 0xFFD1D5DBL,
            accentArgb = 0xFF38BDF8L,
            secondarySurfaceArgb = 0xFF374151L
        )
    )

    fun byId(id: String): PresentationThemePreset = all.firstOrNull { it.id == id } ?: all.first()
}

@Serializable
sealed interface SlideElement {
    val id: String
    val x: Float      // normalized 0f..1f
    val y: Float      // normalized 0f..1f
    val width: Float  // normalized 0.05f..1f
    val height: Float // normalized 0.04f..1f
    val groupId: String?

    fun withPosition(nx: Float, ny: Float): SlideElement = when (this) {
        is TextBox -> copy(x = nx, y = ny)
        is Shape -> copy(x = nx, y = ny)
        is Image -> copy(x = nx, y = ny)
    }

    fun withSize(nw: Float, nh: Float): SlideElement = when (this) {
        is TextBox -> copy(width = nw, height = nh)
        is Shape -> copy(width = nw, height = nh)
        is Image -> copy(width = nw, height = nh)
    }

    fun withGroupId(gid: String?): SlideElement = when (this) {
        is TextBox -> copy(groupId = gid)
        is Shape -> copy(groupId = gid)
        is Image -> copy(groupId = gid)
    }

    @Serializable
    @SerialName("text_box")
    data class TextBox(
        override val id: String = "tb_${UUID.randomUUID().toString().take(8)}",
        override val x: Float = 0.08f,
        override val y: Float = 0.14f,
        override val width: Float = 0.84f,
        override val height: Float = 0.22f,
        override val groupId: String? = null,
        val text: String = "Text Box",
        val fontSizePt: Float = 24f,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val textColorArgb: Long = 0xFF0F172AL,
        val align: DocAlignment = DocAlignment.LEFT,
        val fillColorArgb: Long? = null
    ) : SlideElement

    @Serializable
    @SerialName("shape")
    data class Shape(
        override val id: String = "sh_${UUID.randomUUID().toString().take(8)}",
        override val x: Float = 0.10f,
        override val y: Float = 0.40f,
        override val width: Float = 0.28f,
        override val height: Float = 0.18f,
        override val groupId: String? = null,
        val kind: SlideShapeKind = SlideShapeKind.ROUNDED_RECT,
        val fillColorArgb: Long = 0xFF2563EBL,
        val strokeColorArgb: Long = 0xFF1E40AFL,
        val strokeWidthPt: Float = 1.5f,
        val labelText: String = "",
        val labelColorArgb: Long = 0xFFFFFFFFL
    ) : SlideElement

    @Serializable
    @SerialName("image")
    data class Image(
        override val id: String = "im_${UUID.randomUUID().toString().take(8)}",
        override val x: Float = 0.54f,
        override val y: Float = 0.20f,
        override val width: Float = 0.38f,
        override val height: Float = 0.56f,
        override val groupId: String? = null,
        val localFilePath: String,
        val caption: String = "",
        val altText: String = "",
        val cropLeftFraction: Float = 0f,
        val cropTopFraction: Float = 0f,
        val cropRightFraction: Float = 0f,
        val cropBottomFraction: Float = 0f
    ) : SlideElement
}

@Serializable
data class SlideModel(
    val id: String = "sl_${UUID.randomUUID().toString().take(8)}",
    val layoutPreset: SlideLayoutPreset = SlideLayoutPreset.TITLE_BODY,
    val backgroundColorArgb: Long = 0xFFFFFFFFL,
    val elements: List<SlideElement> = emptyList(),
    val speakerNotes: String = "",
    val sectionTitle: String = "",
    val transition: SlideTransitionKind = SlideTransitionKind.NONE
) {
    fun titleSummary(): String =
        elements.filterIsInstance<SlideElement.TextBox>()
            .firstOrNull { it.text.isNotBlank() }
            ?.text
            ?.lineSequence()
            ?.firstOrNull()
            ?.take(36)
            ?: "Slide"

    companion object {
        fun fromPreset(preset: SlideLayoutPreset, index: Int = 1): SlideModel = when (preset) {
            SlideLayoutPreset.TITLE -> SlideModel(
                layoutPreset = preset,
                backgroundColorArgb = 0xFF0F172AL,
                elements = listOf(
                    SlideElement.Shape(
                        x = 0.08f, y = 0.24f, width = 0.14f, height = 0.018f,
                        kind = SlideShapeKind.RECTANGLE, fillColorArgb = 0xFFF97316L, strokeColorArgb = 0xFFF97316L
                    ),
                    SlideElement.TextBox(
                        x = 0.08f, y = 0.30f, width = 0.84f, height = 0.24f,
                        text = "Presentation Title",
                        fontSizePt = 36f, bold = true, textColorArgb = 0xFFFFFFFFL
                    ),
                    SlideElement.TextBox(
                        x = 0.08f, y = 0.56f, width = 0.72f, height = 0.16f,
                        text = "Subtitle or presenter name · Offline Forge Studio Deck",
                        fontSizePt = 18f, textColorArgb = 0xFFCBD5E1L
                    )
                ),
                speakerNotes = "Welcome remarks for slide $index."
            )
            SlideLayoutPreset.TITLE_BODY -> SlideModel(
                layoutPreset = preset,
                backgroundColorArgb = 0xFFFFFFFFL,
                elements = listOf(
                    SlideElement.TextBox(
                        x = 0.07f, y = 0.09f, width = 0.86f, height = 0.15f,
                        text = "Slide $index Heading",
                        fontSizePt = 28f, bold = true, textColorArgb = 0xFF0F172AL
                    ),
                    SlideElement.Shape(
                        x = 0.07f, y = 0.25f, width = 0.86f, height = 0.008f,
                        kind = SlideShapeKind.LINE, fillColorArgb = 0xFFE2E8F0L, strokeColorArgb = 0xFFE2E8F0L
                    ),
                    SlideElement.TextBox(
                        x = 0.07f, y = 0.30f, width = 0.86f, height = 0.56f,
                        text = "• Key point one\n• Key point two\n• Key point three",
                        fontSizePt = 19f, textColorArgb = 0xFF334155L
                    )
                )
            )
            SlideLayoutPreset.TWO_COLUMN -> SlideModel(
                layoutPreset = preset,
                backgroundColorArgb = 0xFFF8FAFC,
                elements = listOf(
                    SlideElement.TextBox(
                        x = 0.06f, y = 0.08f, width = 0.88f, height = 0.14f,
                        text = "Comparison Overview",
                        fontSizePt = 26f, bold = true, textColorArgb = 0xFF0F172AL
                    ),
                    SlideElement.TextBox(
                        x = 0.06f, y = 0.26f, width = 0.42f, height = 0.60f,
                        text = "Left Column\n\n• Metric or milestone\n• Key takeaway",
                        fontSizePt = 17f, textColorArgb = 0xFF1E293BL, fillColorArgb = 0xFFFFFFFFL
                    ),
                    SlideElement.TextBox(
                        x = 0.52f, y = 0.26f, width = 0.42f, height = 0.60f,
                        text = "Right Column\n\n• Outcome or plan\n• Next step",
                        fontSizePt = 17f, textColorArgb = 0xFF1E293BL, fillColorArgb = 0xFFFFFFFFL
                    )
                )
            )
            SlideLayoutPreset.IMAGE_CAPTION -> SlideModel(
                layoutPreset = preset,
                backgroundColorArgb = 0xFFFFFFFFL,
                elements = listOf(
                    SlideElement.TextBox(
                        x = 0.06f, y = 0.10f, width = 0.42f, height = 0.18f,
                        text = "Visual Highlight",
                        fontSizePt = 26f, bold = true, textColorArgb = 0xFF0F172AL
                    ),
                    SlideElement.TextBox(
                        x = 0.06f, y = 0.32f, width = 0.42f, height = 0.48f,
                        text = "Insert an image from your device using '+ Image' to showcase diagrams, charts, or photography alongside your notes.",
                        fontSizePt = 16f, textColorArgb = 0xFF475569L
                    ),
                    SlideElement.Shape(
                        x = 0.52f, y = 0.14f, width = 0.42f, height = 0.68f,
                        kind = SlideShapeKind.ROUNDED_RECT,
                        fillColorArgb = 0xFFE2E8F0L,
                        strokeColorArgb = 0xFFCBD5E1L,
                        labelText = "Tap + Image to place visual",
                        labelColorArgb = 0xFF475569L
                    )
                )
            )
            SlideLayoutPreset.BLANK -> SlideModel(
                layoutPreset = preset,
                backgroundColorArgb = 0xFFFFFFFFL,
                elements = emptyList()
            )
        }
    }
}

@Serializable
data class PresentationDeck(
    override val documentId: String = "deck_${UUID.randomUUID().toString().take(10)}",
    override val title: String = "Untitled_Presentation",
    override val sourceFilePath: String? = null,
    override val formatExtension: String = "pptx",
    val aspectRatio: SlideAspectRatio = SlideAspectRatio.WIDESCREEN_16_9,
    val slides: List<SlideModel> = listOf(
        SlideModel.fromPreset(SlideLayoutPreset.TITLE, 1),
        SlideModel.fromPreset(SlideLayoutPreset.TITLE_BODY, 2)
    ),
    val activeSlideIndex: Int = 0,
    val showSlideNumbers: Boolean = true,
    val themeId: String = "modern_slate",
    val masterFooterText: String = "",
    val preservedZipEntryNames: List<String> = emptyList(),
    override val unsupportedElements: List<String> = emptyList()
) : EditableDocument {

    override val preservedPackageEntryCount: Int
        get() = preservedZipEntryNames.size

    val activeSlide: SlideModel
        get() = slides.getOrElse(activeSlideIndex.coerceIn(0, (slides.size - 1).coerceAtLeast(0))) {
            SlideModel.fromPreset(SlideLayoutPreset.BLANK)
        }

    override fun contentSummary(): String {
        val elemCount = slides.sumOf { it.elements.size }
        return "${slides.size} slide(s) · $elemCount elements · ${aspectRatio.label}"
    }
}
