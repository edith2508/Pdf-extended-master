package com.example.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class DocAlignment(val label: String, val ooxmlVal: String) {
    LEFT("Left", "left"),
    CENTER("Center", "center"),
    RIGHT("Right", "right"),
    JUSTIFY("Justify", "both")
}

@Serializable
enum class DocListType(val label: String) {
    NONE("None"),
    BULLET("Bullet"),
    NUMBERED("Numbered")
}

@Serializable
enum class DocFontFamily(val label: String, val ooxmlName: String) {
    SANS("Sans Serif", "Calibri"),
    SERIF("Serif", "Georgia"),
    MONO("Monospace", "Consolas")
}

@Serializable
enum class DocPageSize(val label: String, val portraitWidthPt: Float, val portraitHeightPt: Float) {
    LETTER("US Letter", 612f, 792f),
    A4("A4", 595.28f, 841.89f),
    LEGAL("US Legal", 612f, 1008f)
}

@Serializable
enum class DocTableStyle(
    val label: String,
    val defaultHeaderFillArgb: Long,
    val defaultStripeFillArgb: Long?,
    val defaultBorderArgb: Long
) {
    CLASSIC("Classic Grid", 0xFFE8EEF5L, null, 0xFFC5CDD8L),
    MODERN_BLUE("Modern Blue", 0xFF1E3A8AL, 0xFFF1F5F9L, 0xFF94A3B8L),
    MINIMAL_GRID("Minimal", 0xFFF8FAFCL, null, 0xFFE2E8F0L),
    STRIPED("Zebra Striped", 0xFFE2E8F0L, 0xFFF8FAFCL, 0xFFCBD5E1L)
}

@Serializable
data class DocTableMergeSpan(
    val row: Int,
    val startCol: Int,
    val span: Int
)

@Serializable
data class DocTextRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val superscript: Boolean = false,
    val subscript: Boolean = false,
    val characterSpacingPt: Float = 0f,
    val fontFamily: DocFontFamily = DocFontFamily.SANS,
    val fontSizePt: Float = 11.5f,
    val textColorArgb: Long = 0xFF1A1D21L,
    val highlightColorArgb: Long? = null,
    val hyperlinkUrl: String? = null
)

@Serializable
data class DocParagraphStylePreset(
    val name: String,
    val headingLevel: Int = 0,
    val fontFamily: DocFontFamily = DocFontFamily.SANS,
    val fontSizePt: Float = 11.5f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val textColorArgb: Long = 0xFF1A1D21L,
    val alignment: DocAlignment = DocAlignment.LEFT,
    val lineSpacingMultiplier: Float = 1.25f,
    val spaceBeforePt: Float = 0f,
    val spaceAfterPt: Float = 6f
)

@Serializable
data class DocFootnote(
    val id: String = "fn_${UUID.randomUUID().toString().take(8)}",
    val number: Int,
    val anchorBlockId: String = "",
    val text: String,
    val isEndnote: Boolean = false
)

@Serializable
data class DocComment(
    val id: String = "cmt_${UUID.randomUUID().toString().take(8)}",
    val anchorBlockId: String = "",
    val author: String = "Reviewer",
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val resolved: Boolean = false
)

@Serializable
sealed interface DocBlock {
    val id: String

    @Serializable
    @SerialName("paragraph")
    data class Paragraph(
        override val id: String = "p_${UUID.randomUUID().toString().take(8)}",
        val runs: List<DocTextRun> = listOf(DocTextRun("")),
        val headingLevel: Int = 0, // 0 = normal, 1..3 = H1..H3
        val alignment: DocAlignment = DocAlignment.LEFT,
        val lineSpacingMultiplier: Float = 1.25f,
        val indentLevel: Int = 0,
        val listType: DocListType = DocListType.NONE,
        val spaceBeforePt: Float = 0f,
        val spaceAfterPt: Float = 6f,
        val styleName: String = ""
    ) : DocBlock {
        fun plainText(): String = runs.joinToString("") { it.text }
    }

    @Serializable
    @SerialName("table")
    data class Table(
        override val id: String = "t_${UUID.randomUUID().toString().take(8)}",
        val rows: List<List<String>> = listOf(listOf("Column A", "Column B"), listOf("", "")),
        val headerRow: Boolean = true,
        val headerFillArgb: Long = 0xFFE8EEF5L,
        val borderColorArgb: Long = 0xFFC5CDD8L,
        val tableStyle: DocTableStyle = DocTableStyle.CLASSIC,
        val cellAlignment: DocAlignment = DocAlignment.LEFT,
        val columnWidthWeights: List<Float> = emptyList(),
        val rowHeightPt: Float = 24f,
        val mergedSpans: List<DocTableMergeSpan> = emptyList()
    ) : DocBlock

    @Serializable
    @SerialName("image")
    data class Image(
        override val id: String = "img_${UUID.randomUUID().toString().take(8)}",
        val localFilePath: String,
        val caption: String = "",
        val altText: String = "",
        val widthFraction: Float = 0.78f,
        val alignment: DocAlignment = DocAlignment.CENTER,
        val cropTopFraction: Float = 0f,
        val cropBottomFraction: Float = 0f,
        val cropLeftFraction: Float = 0f,
        val cropRightFraction: Float = 0f,
        val mimeType: String = "image/png"
    ) : DocBlock

    @Serializable
    @SerialName("table_of_contents")
    data class TableOfContents(
        override val id: String = "toc_${UUID.randomUUID().toString().take(8)}",
        val title: String = "Table of Contents",
        val maxHeadingLevel: Int = 3
    ) : DocBlock

    @Serializable
    @SerialName("page_break")
    data class PageBreak(
        override val id: String = "pb_${UUID.randomUUID().toString().take(8)}"
    ) : DocBlock
}

@Serializable
data class DocPageSettings(
    val pageSize: DocPageSize = DocPageSize.LETTER,
    val landscape: Boolean = false,
    val marginTopPt: Float = 54f,
    val marginBottomPt: Float = 54f,
    val marginLeftPt: Float = 54f,
    val marginRightPt: Float = 54f,
    val headerText: String = "",
    val footerText: String = "",
    val showPageNumbers: Boolean = true,
    val differentFirstPage: Boolean = false,
    val firstPageHeaderText: String = "",
    val pageBorderEnabled: Boolean = false,
    val pageBorderColorArgb: Long = 0xFFCBD5E1L
) {
    val pageWidthPt: Float get() = if (landscape) pageSize.portraitHeightPt else pageSize.portraitWidthPt
    val pageHeightPt: Float get() = if (landscape) pageSize.portraitWidthPt else pageSize.portraitHeightPt
}

@Serializable
data class DocProperties(
    val author: String = "",
    val subject: String = "",
    val keywords: String = ""
)

data class DocOutlineEntry(
    val blockIndex: Int,
    val blockId: String,
    val headingLevel: Int,
    val title: String
)

@Serializable
data class RichDocumentModel(
    override val documentId: String = "doc_${UUID.randomUUID().toString().take(10)}",
    override val title: String = "Untitled Document",
    override val sourceFilePath: String? = null,
    override val formatExtension: String = "docx",
    val blocks: List<DocBlock> = listOf(
        DocBlock.Paragraph(
            runs = listOf(DocTextRun("Untitled Document", bold = true, fontSizePt = 20f)),
            headingLevel = 1
        ),
        DocBlock.Paragraph(
            runs = listOf(DocTextRun("Start writing here. Use the toolbar to format text, insert tables, add images, or preview paginated pages."))
        )
    ),
    val pageSettings: DocPageSettings = DocPageSettings(),
    val properties: DocProperties = DocProperties(),
    val footnotes: List<DocFootnote> = emptyList(),
    val comments: List<DocComment> = emptyList(),
    val customStyles: List<DocParagraphStylePreset> = defaultParagraphStyles(),
    val preservedZipEntryNames: List<String> = emptyList(),
    override val unsupportedElements: List<String> = emptyList()
) : EditableDocument {

    companion object {
        fun defaultParagraphStyles(): List<DocParagraphStylePreset> = listOf(
            DocParagraphStylePreset("Body", headingLevel = 0, fontSizePt = 11.5f, lineSpacingMultiplier = 1.25f, spaceAfterPt = 6f),
            DocParagraphStylePreset("Title", headingLevel = 1, fontSizePt = 22f, bold = true, textColorArgb = 0xFF0F172AL, spaceBeforePt = 4f, spaceAfterPt = 10f),
            DocParagraphStylePreset("Section Heading", headingLevel = 2, fontSizePt = 16f, bold = true, textColorArgb = 0xFF1E3A8AL, spaceBeforePt = 10f, spaceAfterPt = 6f),
            DocParagraphStylePreset("Subheading", headingLevel = 3, fontSizePt = 13.5f, bold = true, textColorArgb = 0xFF334155L, spaceBeforePt = 8f, spaceAfterPt = 4f),
            DocParagraphStylePreset("Callout Quote", headingLevel = 0, fontFamily = DocFontFamily.SERIF, fontSizePt = 11.5f, italic = true, textColorArgb = 0xFF334155L, lineSpacingMultiplier = 1.4f, spaceBeforePt = 6f, spaceAfterPt = 8f),
            DocParagraphStylePreset("Code Block", headingLevel = 0, fontFamily = DocFontFamily.MONO, fontSizePt = 10f, textColorArgb = 0xFF0F172AL, lineSpacingMultiplier = 1.2f, spaceBeforePt = 4f, spaceAfterPt = 6f)
        )
    }

    override val preservedPackageEntryCount: Int
        get() = preservedZipEntryNames.size

    fun outline(): List<DocOutlineEntry> = blocks.mapIndexedNotNull { idx, block ->
        if (block is DocBlock.Paragraph && block.headingLevel in 1..3 && block.plainText().isNotBlank()) {
            DocOutlineEntry(idx, block.id, block.headingLevel, block.plainText().trim())
        } else null
    }

    fun wordCount(): Int {
        var total = 0
        blocks.forEach { block ->
            when (block) {
                is DocBlock.Paragraph -> total += block.plainText().trim().split(Regex("\\s+")).count { it.isNotBlank() }
                is DocBlock.Table -> block.rows.forEach { row ->
                    row.forEach { cell -> total += cell.trim().split(Regex("\\s+")).count { it.isNotBlank() } }
                }
                is DocBlock.Image -> if (block.caption.isNotBlank()) {
                    total += block.caption.trim().split(Regex("\\s+")).count { it.isNotBlank() }
                }
                is DocBlock.TableOfContents -> total += block.title.trim().split(Regex("\\s+")).count { it.isNotBlank() }
                is DocBlock.PageBreak -> Unit
            }
        }
        footnotes.forEach { fn ->
            total += fn.text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        }
        return total
    }

    fun characterCount(): Int = toPlainText().length

    fun toPlainText(): String = buildString {
        blocks.forEach { block ->
            when (block) {
                is DocBlock.Paragraph -> {
                    val prefix = when (block.listType) {
                        DocListType.BULLET -> "• "
                        DocListType.NUMBERED -> "1. "
                        DocListType.NONE -> ""
                    }
                    appendLine(prefix + block.plainText())
                }
                is DocBlock.Table -> {
                    block.rows.forEach { row -> appendLine(row.joinToString(" | ")) }
                    appendLine()
                }
                is DocBlock.Image -> {
                    if (block.caption.isNotBlank()) appendLine("[Image: ${block.caption}]")
                }
                is DocBlock.TableOfContents -> {
                    appendLine(block.title)
                    outline().filter { it.headingLevel <= block.maxHeadingLevel }.forEach { h ->
                        appendLine("${"  ".repeat((h.headingLevel - 1).coerceAtLeast(0))}• ${h.title}")
                    }
                    appendLine()
                }
                is DocBlock.PageBreak -> appendLine("\n--- Page Break ---\n")
            }
        }
        if (footnotes.isNotEmpty()) {
            appendLine("\nNotes:")
            footnotes.forEach { fn -> appendLine("[${fn.number}] ${fn.text}") }
        }
    }.trimEnd()

    override fun contentSummary(): String {
        val tables = blocks.count { it is DocBlock.Table }
        val images = blocks.count { it is DocBlock.Image }
        return "${wordCount()} words · ${blocks.size} blocks" +
            (if (tables > 0) " · $tables table(s)" else "") +
            (if (images > 0) " · $images image(s)" else "") +
            (if (footnotes.isNotEmpty()) " · ${footnotes.size} note(s)" else "") +
            (if (comments.isNotEmpty()) " · ${comments.size} comment(s)" else "")
    }
}
