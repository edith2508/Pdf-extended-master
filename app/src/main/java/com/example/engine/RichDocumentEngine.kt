package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.example.domain.model.DocAlignment
import com.example.domain.model.DocBlock
import com.example.domain.model.DocComment
import com.example.domain.model.DocFontFamily
import com.example.domain.model.DocFootnote
import com.example.domain.model.DocListType
import com.example.domain.model.DocPageSettings
import com.example.domain.model.DocPageSize
import com.example.domain.model.DocProperties
import com.example.domain.model.DocTableMergeSpan
import com.example.domain.model.DocTableStyle
import com.example.domain.model.DocTextRun
import com.example.domain.model.RichDocumentModel
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Native offline OOXML (.docx), Markdown (.md), Plain Text (.txt) & PDF rendering engine
 * for Forge Studio 2.1 Document Studio.
 *
 * Preserves untouched ZIP entries from imported .docx archives (styles, themes, fonts, numbering,
 * customXml) and explicitly surfaces unsupported OOXML features (charts, SmartArt, footnotes,
 * tracked changes, comments) rather than silently dropping them.
 */
class RichDocumentEngine(private val context: Context) {

    private val mediaCacheDir: File
        get() = File(context.filesDir, "rich_doc_media").apply { mkdirs() }

    private fun secureXmlBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    }.newDocumentBuilder()

    // =========================================================================
    // IMPORT (DOCX / MD / TXT)
    // =========================================================================

    suspend fun loadDocument(file: File): Result<RichDocumentModel> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.exists() && file.isFile) { "Document file does not exist: ${file.name}" }
            when (file.extension.lowercase()) {
                "docx" -> parseDocx(file)
                "md", "markdown" -> parseMarkdown(file)
                "txt", "log", "json", "xml" -> parsePlainText(file)
                else -> error("Unsupported document editing format '.${file.extension}'. Supported editable formats: DOCX, MD, TXT.")
            }
        }
    }

    private fun parsePlainText(file: File): RichDocumentModel {
        val text = file.readText()
        val lines = text.replace("\r\n", "\n").split("\n")
        val blocks = lines.map { line ->
            DocBlock.Paragraph(runs = listOf(DocTextRun(line)))
        }.ifEmpty { listOf(DocBlock.Paragraph()) }
        return RichDocumentModel(
            title = file.nameWithoutExtension,
            sourceFilePath = file.absolutePath,
            formatExtension = file.extension.lowercase().ifBlank { "txt" },
            blocks = blocks
        )
    }

    fun parseMarkdownString(rawMarkdown: String, title: String = "Untitled", sourcePath: String? = null): RichDocumentModel {
        val lines = rawMarkdown.replace("\r\n", "\n").split("\n")
        val blocks = mutableListOf<DocBlock>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                trimmed == "---" || trimmed == "***" -> {
                    blocks += DocBlock.PageBreak()
                    i++
                }
                trimmed.startsWith("|") && trimmed.endsWith("|") && i + 1 < lines.size && lines[i + 1].trim().matches(Regex("^\\|[\\s:|\\-]+\\|$")) -> {
                    val rows = mutableListOf<List<String>>()
                    fun splitRow(r: String): List<String> = r.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
                    rows += splitRow(line)
                    i += 2
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        rows += splitRow(lines[i])
                        i++
                    }
                    val maxCols = rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                    val normalized = rows.map { r -> List(maxCols) { c -> r.getOrElse(c) { "" } } }
                    blocks += DocBlock.Table(rows = normalized, headerRow = true)
                }
                trimmed.startsWith("### ") -> {
                    blocks += DocBlock.Paragraph(
                        runs = parseInlineMarkdownRuns(trimmed.removePrefix("### "), defaultSize = 13.5f, forceBold = true),
                        headingLevel = 3
                    )
                    i++
                }
                trimmed.startsWith("## ") -> {
                    blocks += DocBlock.Paragraph(
                        runs = parseInlineMarkdownRuns(trimmed.removePrefix("## "), defaultSize = 16f, forceBold = true),
                        headingLevel = 2
                    )
                    i++
                }
                trimmed.startsWith("# ") -> {
                    blocks += DocBlock.Paragraph(
                        runs = parseInlineMarkdownRuns(trimmed.removePrefix("# "), defaultSize = 20f, forceBold = true),
                        headingLevel = 1
                    )
                    i++
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    blocks += DocBlock.Paragraph(
                        runs = parseInlineMarkdownRuns(trimmed.drop(2)),
                        listType = DocListType.BULLET
                    )
                    i++
                }
                trimmed.matches(Regex("^\\d+\\.\\s+.*")) -> {
                    val body = trimmed.replaceFirst(Regex("^\\d+\\.\\s+"), "")
                    blocks += DocBlock.Paragraph(
                        runs = parseInlineMarkdownRuns(body),
                        listType = DocListType.NUMBERED
                    )
                    i++
                }
                else -> {
                    blocks += DocBlock.Paragraph(runs = parseInlineMarkdownRuns(line))
                    i++
                }
            }
        }
        return RichDocumentModel(
            title = title,
            sourceFilePath = sourcePath,
            formatExtension = "md",
            blocks = blocks.ifEmpty { listOf(DocBlock.Paragraph()) }
        )
    }

    private fun parseMarkdown(file: File): RichDocumentModel =
        parseMarkdownString(file.readText(), title = file.nameWithoutExtension, sourcePath = file.absolutePath)

    private fun parseInlineMarkdownRuns(
        line: String,
        defaultSize: Float = 11.5f,
        forceBold: Boolean = false
    ): List<DocTextRun> {
        if (line.isEmpty()) return listOf(DocTextRun("", bold = forceBold, fontSizePt = defaultSize))
        val regex = Regex("(\\*\\*(.+?)\\*\\*|~~(.+?)~~|`(.+?)`|\\*(.+?)\\*|\\[(.+?)]\\((https?://[^)]+)\\))")
        val runs = mutableListOf<DocTextRun>()
        var cursor = 0
        regex.findAll(line).forEach { m ->
            if (m.range.first > cursor) {
                runs += DocTextRun(line.substring(cursor, m.range.first), bold = forceBold, fontSizePt = defaultSize)
            }
            when {
                m.groups[2] != null -> runs += DocTextRun(m.groups[2]!!.value, bold = true, fontSizePt = defaultSize)
                m.groups[3] != null -> runs += DocTextRun(m.groups[3]!!.value, bold = forceBold, strikethrough = true, fontSizePt = defaultSize)
                m.groups[4] != null -> runs += DocTextRun(m.groups[4]!!.value, bold = forceBold, fontFamily = DocFontFamily.MONO, fontSizePt = defaultSize - 0.5f, highlightColorArgb = 0xFFECEFF4L)
                m.groups[5] != null -> runs += DocTextRun(m.groups[5]!!.value, bold = forceBold, italic = true, fontSizePt = defaultSize)
                m.groups[6] != null && m.groups[7] != null -> runs += DocTextRun(
                    text = m.groups[6]!!.value,
                    bold = forceBold,
                    underline = true,
                    fontSizePt = defaultSize,
                    textColorArgb = 0xFF1D4ED8L,
                    hyperlinkUrl = m.groups[7]!!.value
                )
            }
            cursor = m.range.last + 1
        }
        if (cursor < line.length) {
            runs += DocTextRun(line.substring(cursor), bold = forceBold, fontSizePt = defaultSize)
        }
        return runs.ifEmpty { listOf(DocTextRun(line, bold = forceBold, fontSizePt = defaultSize)) }
    }

    private fun parseDocx(file: File): RichDocumentModel {
        val blocks = mutableListOf<DocBlock>()
        val unsupported = mutableSetOf<String>()
        val preservedEntries = mutableListOf<String>()
        var headerText = ""
        var firstPageHeaderText = ""
        var footerText = ""
        var author = ""
        var subject = ""
        var keywords = ""
        var title = file.nameWithoutExtension
        var pageSize = DocPageSize.LETTER
        var landscape = false
        var differentFirstPage = false
        var pageBorderEnabled = false
        var pageBorderColorArgb = 0xFFCBD5E1L
        var marginTopPt = 54f
        var marginBottomPt = 54f
        var marginLeftPt = 54f
        var marginRightPt = 54f
        val parsedFootnotes = mutableListOf<DocFootnote>()
        val parsedComments = mutableListOf<DocComment>()

        ZipFile(file).use { zip ->
            val docEntry = zip.getEntry("word/document.xml")
                ?: error("Invalid DOCX archive: missing word/document.xml")

            val allNames = zip.entries().toList().map { it.name }
            val managedByEditor = setOf(
                "word/document.xml",
                "word/_rels/document.xml.rels",
                "[Content_Types].xml",
                "word/header1.xml",
                "word/headerFirst.xml",
                "word/footer1.xml",
                "word/footnotes.xml",
                "word/comments.xml",
                "docProps/core.xml"
            )
            allNames.forEach { name ->
                if (!name.endsWith("/") && name !in managedByEditor) {
                    preservedEntries += name
                }
                when {
                    name.startsWith("word/charts/") -> unsupported += "Embedded Office charts (preserved in package)"
                    name.startsWith("word/diagrams/") -> unsupported += "SmartArt diagrams (preserved in package)"
                    name == "word/endnotes.xml" -> unsupported += "Endnotes XML (preserved in package)"
                    name.startsWith("word/embeddings/") -> unsupported += "Embedded OLE objects (preserved in package)"
                }
            }

            // Read relationships for images and hyperlinks
            val relsMap = mutableMapOf<String, Pair<String, String>>() // rId -> (type, target)
            zip.getEntry("word/_rels/document.xml.rels")?.let { relsEntry ->
                runCatching {
                    val relDoc = secureXmlBuilder().parse(zip.getInputStream(relsEntry))
                    val relNodes = relDoc.getElementsByTagNameNS("*", "Relationship")
                    for (idx in 0 until relNodes.length) {
                        val el = relNodes.item(idx) as? Element ?: continue
                        val id = el.getAttribute("Id")
                        val type = el.getAttribute("Type")
                        val target = el.getAttribute("Target")
                        if (id.isNotBlank()) relsMap[id] = type to target
                    }
                }
            }

            // Read core properties
            zip.getEntry("docProps/core.xml")?.let { coreEntry ->
                runCatching {
                    val coreDoc = secureXmlBuilder().parse(zip.getInputStream(coreEntry))
                    fun firstText(local: String): String =
                        coreDoc.getElementsByTagNameNS("*", local).let { nl ->
                            if (nl.length > 0) nl.item(0).textContent?.trim().orEmpty() else ""
                        }
                    firstText("title").takeIf { it.isNotBlank() }?.let { title = it }
                    author = firstText("creator")
                    subject = firstText("subject")
                    keywords = firstText("keywords")
                }
            }

            // Read headers, footers, footnotes, and comments if present
            zip.getEntry("word/header1.xml")?.let { hEntry ->
                runCatching {
                    val hDoc = secureXmlBuilder().parse(zip.getInputStream(hEntry))
                    headerText = extractAllWText(hDoc.documentElement).trim()
                }
            } ?: allNames.firstOrNull { it.matches(Regex("word/header\\d*\\.xml")) }?.let { hName ->
                runCatching {
                    val hDoc = secureXmlBuilder().parse(zip.getInputStream(zip.getEntry(hName)))
                    headerText = extractAllWText(hDoc.documentElement).trim()
                }
            }
            zip.getEntry("word/headerFirst.xml")?.let { hfEntry ->
                runCatching {
                    val hfDoc = secureXmlBuilder().parse(zip.getInputStream(hfEntry))
                    firstPageHeaderText = extractAllWText(hfDoc.documentElement).trim()
                }
            }
            allNames.firstOrNull { it.matches(Regex("word/footer\\d*\\.xml")) }?.let { fName ->
                runCatching {
                    val fDoc = secureXmlBuilder().parse(zip.getInputStream(zip.getEntry(fName)))
                    footerText = extractAllWText(fDoc.documentElement).trim()
                }
            }
            zip.getEntry("word/footnotes.xml")?.let { fnEntry ->
                runCatching {
                    val fnDoc = secureXmlBuilder().parse(zip.getInputStream(fnEntry))
                    val nodes = fnDoc.getElementsByTagNameNS("*", "footnote")
                    var fnNum = 1
                    for (i in 0 until nodes.length) {
                        val el = nodes.item(i) as? Element ?: continue
                        val idAttr = el.getAttr("id").toIntOrNull() ?: continue
                        if (idAttr <= 0) continue // skip separator / continuationSeparator
                        val txt = extractAllWText(el).trim()
                        if (txt.isNotBlank()) {
                            parsedFootnotes += DocFootnote(number = fnNum++, text = txt)
                        }
                    }
                }
            }
            zip.getEntry("word/comments.xml")?.let { cmtEntry ->
                runCatching {
                    val cDoc = secureXmlBuilder().parse(zip.getInputStream(cmtEntry))
                    val nodes = cDoc.getElementsByTagNameNS("*", "comment")
                    for (i in 0 until nodes.length) {
                        val el = nodes.item(i) as? Element ?: continue
                        val cAuthor = el.getAttr("author").ifBlank { "Reviewer" }
                        val txt = extractAllWText(el).trim()
                        if (txt.isNotBlank()) {
                            parsedComments += DocComment(author = cAuthor, text = txt)
                        }
                    }
                }
            }

            val xmlDoc = secureXmlBuilder().parse(zip.getInputStream(docEntry))
            val bodyList = xmlDoc.getElementsByTagNameNS("*", "body")
            val bodyEl = bodyList.item(0) as? Element
                ?: error("Invalid DOCX structure: missing w:body")

            // Check tracked changes
            if (bodyEl.getElementsByTagNameNS("*", "ins").length > 0 || bodyEl.getElementsByTagNameNS("*", "del").length > 0) {
                unsupported += "Tracked changes markup"
            }

            val childNodes = bodyEl.childNodes
            for (idx in 0 until childNodes.length) {
                val node = childNodes.item(idx)
                if (node.nodeType != Node.ELEMENT_NODE) continue
                val el = node as Element
                when (el.localName) {
                    "p" -> parseParagraphElement(el, zip, relsMap, blocks)
                    "tbl" -> parseTableElement(el)?.let { blocks += it }
                    "sectPr" -> {
                        val pgSz = el.getElementsByTagNameNS("*", "pgSz").item(0) as? Element
                        if (pgSz != null) {
                            val orient = pgSz.getAttributeNS("*", "orient").ifBlank { pgSz.getAttribute("w:orient") }
                            if (orient.equals("landscape", ignoreCase = true)) landscape = true
                            val wTw = pgSz.getAttr("w").toFloatOrNull()
                            val hTw = pgSz.getAttr("h").toFloatOrNull()
                            if (wTw != null && hTw != null) {
                                val shortPt = minOf(wTw, hTw) / 20f
                                val longPt = maxOf(wTw, hTw) / 20f
                                pageSize = when {
                                    longPt > 930f -> DocPageSize.LEGAL
                                    shortPt < 604f && longPt > 820f -> DocPageSize.A4
                                    else -> DocPageSize.LETTER
                                }
                            }
                        }
                        if (el.getElementsByTagNameNS("*", "titlePg").length > 0) {
                            differentFirstPage = true
                        }
                        val pgBorders = el.getElementsByTagNameNS("*", "pgBorders").item(0) as? Element
                        if (pgBorders != null) {
                            val topB = directChildByLocalName(pgBorders, "top")
                            if (topB != null && topB.getAttr("val") != "none") {
                                pageBorderEnabled = true
                                topB.getAttr("color").takeIf { it.matches(Regex("^[0-9A-Fa-f]{6}$")) }?.let {
                                    pageBorderColorArgb = 0xFF000000L or it.toLong(16)
                                }
                            }
                        }
                        val pgMar = el.getElementsByTagNameNS("*", "pgMar").item(0) as? Element
                        if (pgMar != null) {
                            fun twipsToPt(name: String, fallback: Float): Float {
                                val raw = pgMar.getAttributeNS("*", name).ifBlank { pgMar.getAttribute("w:$name") }
                                val tw = raw.toFloatOrNull() ?: return fallback
                                return (tw / 20f).coerceIn(18f, 144f)
                            }
                            marginTopPt = twipsToPt("top", marginTopPt)
                            marginBottomPt = twipsToPt("bottom", marginBottomPt)
                            marginLeftPt = twipsToPt("left", marginLeftPt)
                            marginRightPt = twipsToPt("right", marginRightPt)
                        }
                    }
                }
            }
        }

        return RichDocumentModel(
            title = title,
            sourceFilePath = file.absolutePath,
            formatExtension = "docx",
            blocks = blocks.ifEmpty { listOf(DocBlock.Paragraph()) },
            pageSettings = DocPageSettings(
                pageSize = pageSize,
                landscape = landscape,
                marginTopPt = marginTopPt,
                marginBottomPt = marginBottomPt,
                marginLeftPt = marginLeftPt,
                marginRightPt = marginRightPt,
                headerText = headerText,
                footerText = footerText,
                showPageNumbers = true,
                differentFirstPage = differentFirstPage,
                firstPageHeaderText = firstPageHeaderText,
                pageBorderEnabled = pageBorderEnabled,
                pageBorderColorArgb = pageBorderColorArgb
            ),
            properties = DocProperties(author = author, subject = subject, keywords = keywords),
            footnotes = parsedFootnotes,
            comments = parsedComments,
            preservedZipEntryNames = preservedEntries,
            unsupportedElements = unsupported.toList()
        )
    }

    private fun parseParagraphElement(
        pEl: Element,
        zip: ZipFile,
        relsMap: Map<String, Pair<String, String>>,
        outBlocks: MutableList<DocBlock>
    ) {
        var headingLevel = 0
        var alignment = DocAlignment.LEFT
        var listType = DocListType.NONE
        var indentLevel = 0
        var lineSpacing = 1.25f
        var spaceBeforePt = 0f
        var spaceAfterPt = 6f
        var styleName = ""

        val pPr = directChildByLocalName(pEl, "pPr")
        if (pPr != null) {
            val pStyle = directChildByLocalName(pPr, "pStyle")
            val styleVal = pStyle?.getAttr("val").orEmpty()
            styleName = styleVal
            when {
                styleVal.equals("Heading1", ignoreCase = true) || styleVal == "Title" -> headingLevel = 1
                styleVal.equals("Heading2", ignoreCase = true) || styleVal == "Subtitle" -> headingLevel = 2
                styleVal.equals("Heading3", ignoreCase = true) -> headingLevel = 3
            }
            val jc = directChildByLocalName(pPr, "jc")?.getAttr("val").orEmpty()
            alignment = when (jc.lowercase()) {
                "center" -> DocAlignment.CENTER
                "right" -> DocAlignment.RIGHT
                "both", "justify" -> DocAlignment.JUSTIFY
                else -> DocAlignment.LEFT
            }
            val numPr = directChildByLocalName(pPr, "numPr")
            if (numPr != null) {
                val numId = directChildByLocalName(numPr, "numId")?.getAttr("val")?.toIntOrNull() ?: 1
                listType = if (numId % 2 == 0) DocListType.NUMBERED else DocListType.BULLET
                indentLevel = directChildByLocalName(numPr, "ilvl")?.getAttr("val")?.toIntOrNull()?.coerceIn(0, 4) ?: 0
            } else {
                val ind = directChildByLocalName(pPr, "ind")?.getAttr("left")?.toIntOrNull() ?: 0
                indentLevel = (ind / 720).coerceIn(0, 4)
            }
            val spacingEl = directChildByLocalName(pPr, "spacing")
            val spacing = spacingEl?.getAttr("line")?.toIntOrNull()
            if (spacing != null && spacing > 100) {
                lineSpacing = (spacing / 240f).coerceIn(1.0f, 2.5f)
            }
            spacingEl?.getAttr("before")?.toFloatOrNull()?.let { spaceBeforePt = (it / 20f).coerceIn(0f, 48f) }
            spacingEl?.getAttr("after")?.toFloatOrNull()?.let { spaceAfterPt = (it / 20f).coerceIn(0f, 48f) }
        }

        val runs = mutableListOf<DocTextRun>()
        var hasPageBreak = false
        val embeddedImages = mutableListOf<DocBlock.Image>()

        val children = pEl.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            when (child.localName) {
                "r" -> {
                    if (child.getElementsByTagNameNS("*", "br").let { brs ->
                            (0 until brs.length).any { (brs.item(it) as? Element)?.getAttr("type") == "page" }
                        }
                    ) {
                        hasPageBreak = true
                    }
                    // Extract embedded drawing images + alt text
                    val docPrDescr = (child.getElementsByTagNameNS("*", "docPr").item(0) as? Element)
                        ?.getAttribute("descr").orEmpty()
                    val blips = child.getElementsByTagNameNS("*", "blip")
                    for (bIdx in 0 until blips.length) {
                        val blip = blips.item(bIdx) as? Element ?: continue
                        val embedId = blip.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "embed")
                            .ifBlank { blip.getAttribute("r:embed") }
                        val target = relsMap[embedId]?.second
                        if (!target.isNullOrBlank()) {
                            val zipPath = if (target.startsWith("word/")) target else "word/${target.removePrefix("/")}"
                            val mediaEntry = zip.getEntry(zipPath)
                            if (mediaEntry != null) {
                                val ext = zipPath.substringAfterLast('.', "png").lowercase()
                                val outImg = File(mediaCacheDir, "docx_img_${UUID.randomUUID().toString().take(8)}.$ext")
                                zip.getInputStream(mediaEntry).use { input ->
                                    FileOutputStream(outImg).use { output -> input.copyTo(output) }
                                }
                                embeddedImages += DocBlock.Image(
                                    localFilePath = outImg.absolutePath,
                                    altText = docPrDescr,
                                    alignment = alignment,
                                    mimeType = if (ext == "jpg" || ext == "jpeg") "image/jpeg" else "image/png"
                                )
                            }
                        }
                    }
                    parseRunElement(child, hyperlinkUrl = null, headingLevel = headingLevel)?.let { runs += it }
                }
                "hyperlink" -> {
                    val rId = child.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                        .ifBlank { child.getAttribute("r:id") }
                    val url = relsMap[rId]?.second
                    val hRuns = child.getElementsByTagNameNS("*", "r")
                    for (rIdx in 0 until hRuns.length) {
                        val rEl = hRuns.item(rIdx) as? Element ?: continue
                        parseRunElement(rEl, hyperlinkUrl = url, headingLevel = headingLevel)?.let { runs += it }
                    }
                }
            }
        }

        if (runs.isNotEmpty() || (embeddedImages.isEmpty() && !hasPageBreak)) {
            outBlocks += DocBlock.Paragraph(
                runs = runs.ifEmpty { listOf(DocTextRun("")) },
                headingLevel = headingLevel,
                alignment = alignment,
                lineSpacingMultiplier = lineSpacing,
                indentLevel = indentLevel,
                listType = listType,
                spaceBeforePt = spaceBeforePt,
                spaceAfterPt = spaceAfterPt,
                styleName = styleName
            )
        }
        embeddedImages.forEach { outBlocks += it }
        if (hasPageBreak) {
            outBlocks += DocBlock.PageBreak()
        }
    }

    private fun parseRunElement(rEl: Element, hyperlinkUrl: String?, headingLevel: Int): DocTextRun? {
        val textBuilder = StringBuilder()
        val children = rEl.childNodes
        for (i in 0 until children.length) {
            val c = children.item(i) as? Element ?: continue
            when (c.localName) {
                "t" -> textBuilder.append(c.textContent.orEmpty())
                "tab" -> textBuilder.append("    ")
                "br" -> if (c.getAttr("type") != "page") textBuilder.append("\n")
            }
        }
        val text = textBuilder.toString()
        if (text.isEmpty()) return null

        val rPr = directChildByLocalName(rEl, "rPr")
        var bold = headingLevel in 1..3
        var italic = false
        var underline = hyperlinkUrl != null
        var strike = false
        var superscript = false
        var subscript = false
        var charSpacingPt = 0f
        var fontFamily = DocFontFamily.SANS
        var fontSizePt = when (headingLevel) {
            1 -> 20f
            2 -> 16f
            3 -> 13.5f
            else -> 11.5f
        }
        var colorArgb = if (hyperlinkUrl != null) 0xFF1D4ED8L else 0xFF1A1D21L
        var highlightArgb: Long? = null

        if (rPr != null) {
            if (directChildByLocalName(rPr, "b")?.getAttr("val") != "0" && directChildByLocalName(rPr, "b") != null) bold = true
            if (directChildByLocalName(rPr, "i")?.getAttr("val") != "0" && directChildByLocalName(rPr, "i") != null) italic = true
            if (directChildByLocalName(rPr, "u")?.getAttr("val") != "none" && directChildByLocalName(rPr, "u") != null) underline = true
            if (directChildByLocalName(rPr, "strike")?.getAttr("val") != "0" && directChildByLocalName(rPr, "strike") != null) strike = true
            when (directChildByLocalName(rPr, "vertAlign")?.getAttr("val")?.lowercase()) {
                "superscript" -> superscript = true
                "subscript" -> subscript = true
            }
            directChildByLocalName(rPr, "spacing")?.getAttr("val")?.toFloatOrNull()?.let { tw ->
                charSpacingPt = (tw / 20f).coerceIn(-2f, 8f)
            }

            directChildByLocalName(rPr, "sz")?.getAttr("val")?.toFloatOrNull()?.let { halfPts ->
                if (halfPts > 4f) fontSizePt = (halfPts / 2f).coerceIn(8f, 48f)
            }
            directChildByLocalName(rPr, "color")?.getAttr("val")?.let { hex ->
                if (hex.matches(Regex("^[0-9A-Fa-f]{6}$"))) {
                    colorArgb = (0xFF000000L or hex.toLong(16))
                }
            }
            directChildByLocalName(rPr, "highlight")?.getAttr("val")?.let { hl ->
                highlightArgb = when (hl.lowercase()) {
                    "yellow" -> 0xFFFFF59DL
                    "green" -> 0xFFC8E6C9L
                    "cyan" -> 0xFFB2EBF2L
                    "magenta", "pink" -> 0xFFF8BBD0L
                    "lightgray", "light_gray" -> 0xFFECEFF4L
                    else -> null
                }
            }
            directChildByLocalName(rPr, "rFonts")?.getAttr("ascii")?.lowercase()?.let { f ->
                fontFamily = when {
                    f.contains("consolas") || f.contains("courier") || f.contains("mono") -> DocFontFamily.MONO
                    f.contains("georgia") || f.contains("times") || f.contains("serif") -> DocFontFamily.SERIF
                    else -> DocFontFamily.SANS
                }
            }
        }

        return DocTextRun(
            text = text,
            bold = bold,
            italic = italic,
            underline = underline,
            strikethrough = strike,
            superscript = superscript,
            subscript = subscript,
            characterSpacingPt = charSpacingPt,
            fontFamily = fontFamily,
            fontSizePt = fontSizePt,
            textColorArgb = colorArgb,
            highlightColorArgb = highlightArgb,
            hyperlinkUrl = hyperlinkUrl
        )
    }

    private fun parseTableElement(tblEl: Element): DocBlock.Table? {
        val rows = mutableListOf<List<String>>()
        val merges = mutableListOf<DocTableMergeSpan>()
        var headerFill = 0xFFE8EEF5L
        var cellAlign = DocAlignment.LEFT
        val trNodes = tblEl.childNodes
        var rowIdx = 0
        for (i in 0 until trNodes.length) {
            val tr = trNodes.item(i) as? Element ?: continue
            if (tr.localName != "tr") continue
            val rowCells = mutableListOf<String>()
            val tcNodes = tr.childNodes
            for (j in 0 until tcNodes.length) {
                val tc = tcNodes.item(j) as? Element ?: continue
                if (tc.localName != "tc") continue
                val startCol = rowCells.size
                val tcPr = directChildByLocalName(tc, "tcPr")
                val gridSpan = tcPr?.let { directChildByLocalName(it, "gridSpan")?.getAttr("val")?.toIntOrNull() } ?: 1
                if (rowIdx == 0 && tcPr != null) {
                    directChildByLocalName(tcPr, "shd")?.getAttr("fill")?.takeIf { it.matches(Regex("^[0-9A-Fa-f]{6}$")) }?.let {
                        headerFill = 0xFF000000L or it.toLong(16)
                    }
                }
                if (rowIdx == 0 && startCol == 0) {
                    val pPr = directChildByLocalName(tc, "p")?.let { directChildByLocalName(it, "pPr") }
                    val jc = pPr?.let { directChildByLocalName(it, "jc")?.getAttr("val") }.orEmpty()
                    cellAlign = when (jc.lowercase()) {
                        "center" -> DocAlignment.CENTER
                        "right" -> DocAlignment.RIGHT
                        else -> DocAlignment.LEFT
                    }
                }
                rowCells += extractAllWText(tc).trim()
                if (gridSpan > 1) {
                    merges += DocTableMergeSpan(row = rowIdx, startCol = startCol, span = gridSpan)
                    repeat(gridSpan - 1) { rowCells += "" }
                }
            }
            if (rowCells.isNotEmpty()) {
                rows += rowCells
                rowIdx++
            }
        }
        if (rows.isEmpty()) return null
        val maxCols = rows.maxOf { it.size }.coerceAtLeast(1)
        val normalized = rows.map { r -> List(maxCols) { idx -> r.getOrElse(idx) { "" } } }
        return DocBlock.Table(
            rows = normalized,
            headerRow = normalized.size > 1,
            headerFillArgb = headerFill,
            cellAlignment = cellAlign,
            mergedSpans = merges
        )
    }

    // =========================================================================
    // EXPORT (DOCX WITH PACKAGE PRESERVATION / MD / TXT / PDF)
    // =========================================================================

    suspend fun exportToDocx(model: RichDocumentModel, outFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.mkdirs()
            val relEntries = mutableListOf<Triple<String, String, String>>() // (rId, type, target)
            val externalRels = mutableSetOf<String>()
            val mediaFilesToWrite = mutableListOf<Pair<String, ByteArray>>() // ("word/media/...", bytes)
            var nextRelNum = 100

            val sourceZipFile = model.sourceFilePath?.let { File(it) }?.takeIf {
                it.exists() && it.extension.equals("docx", ignoreCase = true)
            }

            // Preserve existing non-conflicting rels if round-tripping
            val existingRelXmlItems = mutableListOf<String>()
            if (sourceZipFile != null) {
                runCatching {
                    ZipFile(sourceZipFile).use { zf ->
                        zf.getEntry("word/_rels/document.xml.rels")?.let { entry ->
                            val rDoc = secureXmlBuilder().parse(zf.getInputStream(entry))
                            val nodes = rDoc.getElementsByTagNameNS("*", "Relationship")
                            for (i in 0 until nodes.length) {
                                val el = nodes.item(i) as? Element ?: continue
                                val id = el.getAttribute("Id")
                                val type = el.getAttribute("Type")
                                val target = el.getAttribute("Target")
                                val mode = el.getAttribute("TargetMode")
                                // Keep styles, theme, numbering, fontTable, settings rels untouched (editor regenerates headers/footers/images/hyperlinks/footnotes/comments)
                                if (!type.endsWith("/header") &&
                                    !type.endsWith("/footer") &&
                                    !type.endsWith("/image") &&
                                    !type.endsWith("/hyperlink") &&
                                    !type.endsWith("/footnotes") &&
                                    !type.endsWith("/comments")
                                ) {
                                    val modeAttr = if (mode.isNotBlank()) " TargetMode=\"${xmlEsc(mode)}\"" else ""
                                    existingRelXmlItems += "<Relationship Id=\"${xmlEsc(id)}\" Type=\"${xmlEsc(type)}\" Target=\"${xmlEsc(target)}\"$modeAttr/>"
                                }
                            }
                        }
                    }
                }
            }

            val hasHeader = model.pageSettings.headerText.isNotBlank()
            val hasFirstHeader = model.pageSettings.differentFirstPage && model.pageSettings.firstPageHeaderText.isNotBlank()
            val hasFooter = model.pageSettings.footerText.isNotBlank() || model.pageSettings.showPageNumbers
            val hasFootnotes = model.footnotes.isNotEmpty()
            val hasComments = model.comments.isNotEmpty()

            val headerRelId = if (hasHeader) {
                val id = "rId${nextRelNum++}"
                relEntries += Triple(id, "http://schemas.openxmlformats.org/officeDocument/2006/relationships/header", "header1.xml")
                id
            } else null
            val firstHeaderRelId = if (hasFirstHeader) {
                val id = "rId${nextRelNum++}"
                relEntries += Triple(id, "http://schemas.openxmlformats.org/officeDocument/2006/relationships/header", "headerFirst.xml")
                id
            } else null
            val footerRelId = if (hasFooter) {
                val id = "rId${nextRelNum++}"
                relEntries += Triple(id, "http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer", "footer1.xml")
                id
            } else null
            if (hasFootnotes) {
                val id = "rId${nextRelNum++}"
                relEntries += Triple(id, "http://schemas.openxmlformats.org/officeDocument/2006/relationships/footnotes", "footnotes.xml")
            }
            if (hasComments) {
                val id = "rId${nextRelNum++}"
                relEntries += Triple(id, "http://schemas.openxmlformats.org/officeDocument/2006/relationships/comments", "comments.xml")
            }

            val bodyXml = buildString {
                model.blocks.forEach { block ->
                    when (block) {
                        is DocBlock.Paragraph -> {
                            append("<w:p><w:pPr>")
                            if (block.headingLevel in 1..3) {
                                append("<w:pStyle w:val=\"Heading${block.headingLevel}\"/>")
                            } else if (block.styleName.isNotBlank()) {
                                append("<w:pStyle w:val=\"${xmlEsc(block.styleName)}\"/>")
                            }
                            if (block.alignment != DocAlignment.LEFT) {
                                append("<w:jc w:val=\"${block.alignment.ooxmlVal}\"/>")
                            }
                            if (block.listType != DocListType.NONE) {
                                val numId = if (block.listType == DocListType.NUMBERED) 2 else 1
                                append("<w:numPr><w:ilvl w:val=\"${block.indentLevel}\"/><w:numId w:val=\"$numId\"/></w:numPr>")
                            } else if (block.indentLevel > 0) {
                                append("<w:ind w:left=\"${block.indentLevel * 720}\"/>")
                            }
                            val lineVal = (block.lineSpacingMultiplier * 240).toInt().coerceIn(240, 600)
                            val beforeVal = (block.spaceBeforePt * 20).toInt().coerceIn(0, 960)
                            val afterVal = (block.spaceAfterPt * 20).toInt().coerceIn(0, 960)
                            append("<w:spacing w:before=\"$beforeVal\" w:after=\"$afterVal\" w:line=\"$lineVal\" w:lineRule=\"auto\"/>")
                            append("</w:pPr>")

                            block.runs.forEach { run ->
                                val runXml = buildRunXml(run)
                                if (!run.hyperlinkUrl.isNullOrBlank()) {
                                    val rId = "rId${nextRelNum++}"
                                    relEntries += Triple(rId, "http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink", run.hyperlinkUrl)
                                    externalRels += rId
                                    append("<w:hyperlink r:id=\"$rId\">$runXml</w:hyperlink>")
                                } else {
                                    append(runXml)
                                }
                            }
                            append("</w:p>")
                        }
                        is DocBlock.Table -> {
                            append("<w:tbl><w:tblPr>")
                            append("<w:tblW w:w=\"9000\" w:type=\"dxa\"/>")
                            append("<w:tblBorders>")
                            val bColor = argbToHex6(block.borderColorArgb)
                            listOf("top", "left", "bottom", "right", "insideH", "insideV").forEach { side ->
                                append("<w:$side w:val=\"single\" w:sz=\"6\" w:space=\"0\" w:color=\"$bColor\"/>")
                            }
                            append("</w:tblBorders></w:tblPr>")
                            val fillHex = argbToHex6(block.headerFillArgb)
                            val stripeHex = block.tableStyle.defaultStripeFillArgb?.let { argbToHex6(it) }
                            val isDarkHeader = block.tableStyle == DocTableStyle.MODERN_BLUE
                            block.rows.forEachIndexed { rIdx, row ->
                                append("<w:tr>")
                                var cIdx = 0
                                while (cIdx < row.size) {
                                    val merge = block.mergedSpans.firstOrNull { it.row == rIdx && it.startCol == cIdx && it.span > 1 }
                                    val span = merge?.span?.coerceAtMost(row.size - cIdx) ?: 1
                                    val cell = row[cIdx]
                                    append("<w:tc><w:tcPr>")
                                    if (span > 1) append("<w:gridSpan w:val=\"$span\"/>")
                                    if (block.headerRow && rIdx == 0) {
                                        append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"$fillHex\"/>")
                                    } else if (stripeHex != null && rIdx % 2 == 1) {
                                        append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"$stripeHex\"/>")
                                    }
                                    append("</w:tcPr><w:p>")
                                    if (block.cellAlignment != DocAlignment.LEFT) {
                                        append("<w:pPr><w:jc w:val=\"${block.cellAlignment.ooxmlVal}\"/></w:pPr>")
                                    }
                                    append("<w:r>")
                                    if (block.headerRow && rIdx == 0) {
                                        val hdrColor = if (isDarkHeader) "<w:color w:val=\"FFFFFF\"/>" else ""
                                        append("<w:rPr><w:b/>$hdrColor</w:rPr>")
                                    }
                                    append("<w:t xml:space=\"preserve\">${xmlEsc(cell)}</w:t></w:r></w:p></w:tc>")
                                    cIdx += span
                                }
                                append("</w:tr>")
                            }
                            append("</w:tbl>")
                        }
                        is DocBlock.Image -> {
                            val imgFile = File(block.localFilePath)
                            if (imgFile.exists() && imgFile.length() > 0) {
                                val bytes = imgFile.readBytes()
                                val ext = imgFile.extension.lowercase().let { if (it == "jpg" || it == "jpeg") "jpeg" else "png" }
                                val mediaName = "image_${nextRelNum}.$ext"
                                val rId = "rId${nextRelNum++}"
                                relEntries += Triple(rId, "http://schemas.openxmlformats.org/officeDocument/2006/relationships/image", "media/$mediaName")
                                mediaFilesToWrite += "word/media/$mediaName" to bytes

                                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                                val aspect = if (opts.outWidth > 0 && opts.outHeight > 0) opts.outHeight.toFloat() / opts.outWidth.toFloat() else 0.65f
                                val cx = (5400000 * block.widthFraction.coerceIn(0.25f, 1f)).toLong()
                                val cy = (cx * aspect).toLong().coerceIn(800000L, 6500000L)
                                val docPrId = nextRelNum
                                val descrAttr = if (block.altText.isNotBlank()) """ descr="${xmlEsc(block.altText)}"""" else ""

                                append(
                                    """<w:p><w:pPr><w:jc w:val="${block.alignment.ooxmlVal}"/></w:pPr><w:r><w:drawing>""" +
                                        """<wp:inline distT="0" distB="0" distL="0" distR="0" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing">""" +
                                        """<wp:extent cx="$cx" cy="$cy"/><wp:docPr id="$docPrId" name="${xmlEsc(mediaName)}"$descrAttr/>""" +
                                        """<a:graphic xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">""" +
                                        """<a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">""" +
                                        """<pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">""" +
                                        """<pic:nvPicPr><pic:cNvPr id="$docPrId" name="${xmlEsc(mediaName)}"$descrAttr/><pic:cNvPicPr/></pic:nvPicPr>""" +
                                        """<pic:blipFill><a:blip r:embed="$rId"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>""" +
                                        """<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr>""" +
                                        """</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"""
                                )
                                if (block.caption.isNotBlank()) {
                                    append("""<w:p><w:pPr><w:jc w:val="${block.alignment.ooxmlVal}"/></w:pPr><w:r><w:rPr><w:i/><w:sz w:val="19"/><w:color w:val="64748B"/></w:rPr><w:t xml:space="preserve">${xmlEsc(block.caption)}</w:t></w:r></w:p>""")
                                }
                            }
                        }
                        is DocBlock.TableOfContents -> {
                            append("""<w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:rPr><w:b/><w:sz w:val="28"/></w:rPr><w:t xml:space="preserve">${xmlEsc(block.title)}</w:t></w:r></w:p>""")
                            val headings = model.outline().filter { it.headingLevel <= block.maxHeadingLevel }
                            if (headings.isEmpty()) {
                                append("""<w:p><w:r><w:rPr><w:i/><w:color w:val="64748B"/></w:rPr><w:t>No headings found in document.</w:t></w:r></w:p>""")
                            } else {
                                headings.forEach { h ->
                                    val ind = ((h.headingLevel - 1).coerceAtLeast(0)) * 360
                                    append("""<w:p><w:pPr><w:ind w:left="$ind"/><w:spacing w:after="60"/></w:pPr><w:r><w:rPr><w:sz w:val="21"/><w:color w:val="1E3A8A"/></w:rPr><w:t xml:space="preserve">${xmlEsc(h.title)}</w:t></w:r></w:p>""")
                                }
                            }
                        }
                        is DocBlock.PageBreak -> {
                            append("""<w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
                        }
                    }
                }

                // Section properties (page size, margins, page borders, header/footer refs, titlePg)
                val ps = model.pageSettings
                val wTwips = (ps.pageWidthPt * 20).toInt()
                val hTwips = (ps.pageHeightPt * 20).toInt()
                val orientAttr = if (ps.landscape) """ w:orient="landscape"""" else ""
                append("<w:sectPr>")
                if (headerRelId != null) append("""<w:headerReference w:type="default" r:id="$headerRelId"/>""")
                if (firstHeaderRelId != null) append("""<w:headerReference w:type="first" r:id="$firstHeaderRelId"/>""")
                if (footerRelId != null) append("""<w:footerReference w:type="default" r:id="$footerRelId"/>""")
                append("""<w:pgSz w:w="$wTwips" w:h="$hTwips"$orientAttr/>""")
                append(
                    """<w:pgMar w:top="${(ps.marginTopPt * 20).toInt()}" w:right="${(ps.marginRightPt * 20).toInt()}" """ +
                        """w:bottom="${(ps.marginBottomPt * 20).toInt()}" w:left="${(ps.marginLeftPt * 20).toInt()}" w:header="720" w:footer="720" w:gutter="0"/>"""
                )
                if (ps.pageBorderEnabled) {
                    val pbHex = argbToHex6(ps.pageBorderColorArgb)
                    append("""<w:pgBorders w:offsetFrom="page">""")
                    listOf("top", "left", "bottom", "right").forEach { side ->
                        append("""<w:$side w:val="single" w:sz="8" w:space="24" w:color="$pbHex"/>""")
                    }
                    append("</w:pgBorders>")
                }
                if (ps.differentFirstPage) append("<w:titlePg/>")
                append("</w:sectPr>")
            }

            val documentXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<w:body>$bodyXml</w:body>
</w:document>"""

            val documentRelsXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                existingRelXmlItems.forEach { append(it) }
                relEntries.forEach { (id, type, target) ->
                    val mode = if (id in externalRels) """ TargetMode="External"""" else ""
                    append("""<Relationship Id="$id" Type="$type" Target="${xmlEsc(target)}"$mode/>""")
                }
                append("</Relationships>")
            }

            val rootRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
</Relationships>"""

            val corePropsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:title>${xmlEsc(model.title)}</dc:title>
<dc:creator>${xmlEsc(model.properties.author)}</dc:creator>
<dc:subject>${xmlEsc(model.properties.subject)}</dc:subject>
<cp:keywords>${xmlEsc(model.properties.keywords)}</cp:keywords>
</cp:coreProperties>"""

            val writtenEntries = mutableSetOf<String>()
            ZipOutputStream(FileOutputStream(outFile)).use { zos ->
                fun writeEntry(name: String, bytes: ByteArray) {
                    if (!writtenEntries.add(name)) return
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(bytes)
                    zos.closeEntry()
                }

                // 1. Copy untouched entries verbatim from original .docx to preserve themes, styles, numbering, etc.
                val overrideSet = mutableSetOf(
                    "[Content_Types].xml",
                    "word/document.xml",
                    "word/_rels/document.xml.rels",
                    "docProps/core.xml"
                )
                if (hasHeader) overrideSet += "word/header1.xml"
                if (hasFirstHeader) overrideSet += "word/headerFirst.xml"
                if (hasFooter) overrideSet += "word/footer1.xml"
                if (hasFootnotes) overrideSet += "word/footnotes.xml"
                if (hasComments) overrideSet += "word/comments.xml"

                val preservedContentOverrides = mutableListOf<String>()
                if (sourceZipFile != null) {
                    runCatching {
                        ZipFile(sourceZipFile).use { srcZip ->
                            srcZip.entries().toList().forEach { e ->
                                if (!e.isDirectory && e.name !in overrideSet && !e.name.startsWith("word/media/image_")) {
                                    writeEntry(e.name, srcZip.getInputStream(e).readBytes())
                                    if (e.name == "word/styles.xml") {
                                        preservedContentOverrides += """<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>"""
                                    } else if (e.name == "word/numbering.xml") {
                                        preservedContentOverrides += """<Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/>"""
                                    } else if (e.name == "word/theme/theme1.xml") {
                                        preservedContentOverrides += """<Override PartName="/word/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>"""
                                    }
                                }
                            }
                        }
                    }
                }

                if ("_rels/.rels" !in writtenEntries) {
                    writeEntry("_rels/.rels", rootRelsXml.toByteArray(Charsets.UTF_8))
                }

                val contentTypesXml = buildString {
                    append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                    append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
                    append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
                    append("""<Default Extension="xml" ContentType="application/xml"/>""")
                    append("""<Default Extension="png" ContentType="image/png"/>""")
                    append("""<Default Extension="jpeg" ContentType="image/jpeg"/>""")
                    append("""<Default Extension="jpg" ContentType="image/jpeg"/>""")
                    append("""<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>""")
                    append("""<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>""")
                    if (hasHeader) append("""<Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>""")
                    if (hasFirstHeader) append("""<Override PartName="/word/headerFirst.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>""")
                    if (hasFooter) append("""<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>""")
                    if (hasFootnotes) append("""<Override PartName="/word/footnotes.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footnotes+xml"/>""")
                    if (hasComments) append("""<Override PartName="/word/comments.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.comments+xml"/>""")
                    preservedContentOverrides.distinct().forEach { append(it) }
                    append("</Types>")
                }

                writeEntry("[Content_Types].xml", contentTypesXml.toByteArray(Charsets.UTF_8))
                writeEntry("word/document.xml", documentXml.toByteArray(Charsets.UTF_8))
                writeEntry("word/_rels/document.xml.rels", documentRelsXml.toByteArray(Charsets.UTF_8))
                writeEntry("docProps/core.xml", corePropsXml.toByteArray(Charsets.UTF_8))

                if (hasHeader) {
                    val hdrXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:hdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:p><w:r><w:rPr><w:sz w:val="18"/><w:color w:val="64748B"/></w:rPr><w:t xml:space="preserve">${xmlEsc(model.pageSettings.headerText)}</w:t></w:r></w:p></w:hdr>"""
                    writeEntry("word/header1.xml", hdrXml.toByteArray(Charsets.UTF_8))
                }
                if (hasFirstHeader) {
                    val fHdrXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:hdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:p><w:r><w:rPr><w:sz w:val="18"/><w:color w:val="64748B"/></w:rPr><w:t xml:space="preserve">${xmlEsc(model.pageSettings.firstPageHeaderText)}</w:t></w:r></w:p></w:hdr>"""
                    writeEntry("word/headerFirst.xml", fHdrXml.toByteArray(Charsets.UTF_8))
                }
                if (hasFooter) {
                    val ftrText = buildString {
                        if (model.pageSettings.footerText.isNotBlank()) append(model.pageSettings.footerText)
                        if (model.pageSettings.showPageNumbers) {
                            if (isNotEmpty()) append("  ·  ")
                            append("Page")
                        }
                    }
                    val ftrXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:ftr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:rPr><w:sz w:val="18"/><w:color w:val="64748B"/></w:rPr><w:t xml:space="preserve">${xmlEsc(ftrText)}</w:t></w:r></w:p></w:ftr>"""
                    writeEntry("word/footer1.xml", ftrXml.toByteArray(Charsets.UTF_8))
                }
                if (hasFootnotes) {
                    val fnXml = buildString {
                        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:footnotes xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">""")
                        model.footnotes.forEachIndexed { idx, fn ->
                            append("""<w:footnote w:id="${idx + 1}"><w:p><w:r><w:rPr><w:sz w:val="18"/></w:rPr><w:t xml:space="preserve">${xmlEsc(fn.text)}</w:t></w:r></w:p></w:footnote>""")
                        }
                        append("</w:footnotes>")
                    }
                    writeEntry("word/footnotes.xml", fnXml.toByteArray(Charsets.UTF_8))
                }
                if (hasComments) {
                    val cmtXml = buildString {
                        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:comments xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">""")
                        model.comments.forEachIndexed { idx, c ->
                            append("""<w:comment w:id="${idx + 1}" w:author="${xmlEsc(c.author)}"><w:p><w:r><w:t xml:space="preserve">${xmlEsc(c.text)}</w:t></w:r></w:p></w:comment>""")
                        }
                        append("</w:comments>")
                    }
                    writeEntry("word/comments.xml", cmtXml.toByteArray(Charsets.UTF_8))
                }

                mediaFilesToWrite.forEach { (zipPath, bytes) ->
                    writeEntry(zipPath, bytes)
                }
            }
            outFile
        }
    }

    private fun buildRunXml(run: DocTextRun): String = buildString {
        append("<w:r><w:rPr>")
        append("""<w:rFonts w:ascii="${run.fontFamily.ooxmlName}" w:hAnsi="${run.fontFamily.ooxmlName}"/>""")
        if (run.bold) append("<w:b/>")
        if (run.italic) append("<w:i/>")
        if (run.underline) append("""<w:u w:val="single"/>""")
        if (run.strikethrough) append("<w:strike/>")
        if (run.superscript) append("""<w:vertAlign w:val="superscript"/>""")
        else if (run.subscript) append("""<w:vertAlign w:val="subscript"/>""")
        if (run.characterSpacingPt != 0f) {
            append("""<w:spacing w:val="${(run.characterSpacingPt * 20f).toInt()}"/>""")
        }
        val halfPt = (run.fontSizePt * 2f).toInt().coerceIn(14, 96)
        append("""<w:sz w:val="$halfPt"/><w:szCs w:val="$halfPt"/>""")
        append("""<w:color w:val="${argbToHex6(run.textColorArgb)}"/>""")
        run.highlightColorArgb?.let { hl ->
            val hlName = when (hl) {
                0xFFFFF59DL -> "yellow"
                0xFFC8E6C9L -> "green"
                0xFFB2EBF2L -> "cyan"
                0xFFF8BBD0L -> "magenta"
                else -> "lightGray"
            }
            append("""<w:highlight w:val="$hlName"/>""")
        }
        append("</w:rPr>")
        val parts = run.text.split("\n")
        parts.forEachIndexed { idx, part ->
            if (idx > 0) append("<w:br/>")
            append("""<w:t xml:space="preserve">${xmlEsc(part)}</w:t>""")
        }
        append("</w:r>")
    }

    suspend fun exportToMarkdown(model: RichDocumentModel, outFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.mkdirs()
            val md = buildString {
                var numCounter = 1
                model.blocks.forEach { block ->
                    when (block) {
                        is DocBlock.Paragraph -> {
                            if (block.listType != DocListType.NUMBERED) numCounter = 1
                            val prefix = when {
                                block.headingLevel == 1 -> "# "
                                block.headingLevel == 2 -> "## "
                                block.headingLevel == 3 -> "### "
                                block.listType == DocListType.BULLET -> "- "
                                block.listType == DocListType.NUMBERED -> "${numCounter++}. "
                                else -> ""
                            }
                            val formattedRuns = block.runs.joinToString("") { r ->
                                var s = r.text
                                if (s.isNotEmpty()) {
                                    if (!r.hyperlinkUrl.isNullOrBlank()) s = "[$s](${r.hyperlinkUrl})"
                                    if (r.fontFamily == DocFontFamily.MONO) s = "`$s`"
                                    if (r.strikethrough) s = "~~$s~~"
                                    if (r.italic) s = "*$s*"
                                    if (r.bold && block.headingLevel == 0) s = "**$s**"
                                }
                                s
                            }
                            appendLine(prefix + formattedRuns)
                        }
                        is DocBlock.Table -> {
                            if (block.rows.isNotEmpty()) {
                                val first = block.rows.first()
                                appendLine("| " + first.joinToString(" | ") + " |")
                                appendLine("| " + first.joinToString(" | ") { "---" } + " |")
                                block.rows.drop(1).forEach { row ->
                                    appendLine("| " + row.joinToString(" | ") + " |")
                                }
                                appendLine()
                            }
                        }
                        is DocBlock.Image -> {
                            appendLine("![${block.altText.ifBlank { block.caption.ifBlank { "Image" } }}](${block.localFilePath})")
                        }
                        is DocBlock.TableOfContents -> {
                            appendLine("## ${block.title}")
                            model.outline().filter { it.headingLevel <= block.maxHeadingLevel }.forEach { h ->
                                appendLine("${"  ".repeat((h.headingLevel - 1).coerceAtLeast(0))}- ${h.title}")
                            }
                            appendLine()
                        }
                        is DocBlock.PageBreak -> {
                            appendLine("\n---\n")
                        }
                    }
                }
                if (model.footnotes.isNotEmpty()) {
                    appendLine("\n---")
                    model.footnotes.forEach { fn -> appendLine("[^${fn.number}]: ${fn.text}") }
                }
            }
            outFile.writeText(md)
            outFile
        }
    }

    suspend fun exportToPlainText(model: RichDocumentModel, outFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.mkdirs()
            outFile.writeText(model.toPlainText())
            outFile
        }
    }

    // =========================================================================
    // REAL VISUAL PAGINATED DOCUMENT RENDERER (ANDROID CANVAS & PDFBOX)
    // =========================================================================

    /**
     * Renders actual paginated visual pages of a RichDocumentModel onto Bitmaps
     * with real page margins, headers, footers, page numbers, styled headings/paragraphs,
     * lists, bordered tables, embedded images, and page breaks.
     */
    suspend fun renderDocumentPages(
        model: RichDocumentModel,
        targetWidthPx: Int = 900,
        maxPages: Int = 12
    ): List<Bitmap> = withContext(Dispatchers.IO) {
        val ps = model.pageSettings
        val scale = targetWidthPx.toFloat() / ps.pageWidthPt
        val pageHeightPx = (ps.pageHeightPt * scale).toInt().coerceAtLeast(400)
        val marginL = ps.marginLeftPt * scale
        val marginR = ps.marginRightPt * scale
        val marginT = ps.marginTopPt * scale
        val marginB = ps.marginBottomPt * scale
        val contentW = (targetWidthPx - marginL - marginR).coerceAtLeast(120f)
        val contentBottom = pageHeightPx - marginB

        val pages = mutableListOf<Bitmap>()
        var currentBitmap: Bitmap? = null
        var canvas: Canvas? = null
        var y = marginT

        fun startNewPage() {
            if (pages.size >= maxPages) return
            val bmp = Bitmap.createBitmap(targetWidthPx, pageHeightPx, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.WHITE)
            // Subtle page edge + optional decorative page border
            val borderPaint = Paint().apply {
                color = 0xFFE2E8F0.toInt()
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            c.drawRect(1f, 1f, targetWidthPx - 1f, pageHeightPx - 1f, borderPaint)
            if (ps.pageBorderEnabled) {
                val inset = (marginL * 0.55f).coerceIn(12f, 36f)
                val pbPaint = Paint().apply {
                    color = ps.pageBorderColorArgb.toInt()
                    style = Paint.Style.STROKE
                    strokeWidth = (1.5f * scale).coerceAtLeast(1.5f)
                }
                c.drawRect(inset, inset, targetWidthPx - inset, pageHeightPx - inset, pbPaint)
            }

            // Header (respecting differentFirstPage)
            val isFirstPage = pages.isEmpty()
            val activeHeader = if (isFirstPage && ps.differentFirstPage) ps.firstPageHeaderText else ps.headerText
            if (activeHeader.isNotBlank()) {
                val hdrPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFF64748B.toInt()
                    textSize = 9.5f * scale
                    typeface = Typeface.SANS_SERIF
                }
                c.drawText(activeHeader, marginL, (marginT * 0.55f).coerceAtLeast(18f * scale), hdrPaint)
            }
            pages += bmp
            currentBitmap = bmp
            canvas = c
            y = marginT
        }

        startNewPage()
        var numberedListIndex = 1

        for (block in model.blocks) {
            if (pages.size >= maxPages && y >= contentBottom) break
            when (block) {
                is DocBlock.PageBreak -> {
                    numberedListIndex = 1
                    startNewPage()
                }
                is DocBlock.Paragraph -> {
                    if (block.listType != DocListType.NUMBERED) numberedListIndex = 1
                    y += block.spaceBeforePt * scale
                    val firstRun = block.runs.firstOrNull() ?: DocTextRun("")
                    val scriptScale = if (firstRun.superscript || firstRun.subscript) 0.72f else 1f
                    val fontSizePx = (firstRun.fontSizePt * scriptScale * scale).coerceAtLeast(9f)
                    val baselineShift = when {
                        firstRun.superscript -> -fontSizePx * 0.35f
                        firstRun.subscript -> fontSizePx * 0.22f
                        else -> 0f
                    }
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = fontSizePx
                        color = firstRun.textColorArgb.toInt()
                        isUnderlineText = firstRun.underline
                        isStrikeThruText = firstRun.strikethrough
                        if (firstRun.characterSpacingPt != 0f) {
                            letterSpacing = (firstRun.characterSpacingPt / firstRun.fontSizePt.coerceAtLeast(8f)).coerceIn(-0.15f, 0.5f)
                        }
                        val style = when {
                            firstRun.bold && firstRun.italic -> Typeface.BOLD_ITALIC
                            firstRun.bold -> Typeface.BOLD
                            firstRun.italic -> Typeface.ITALIC
                            else -> Typeface.NORMAL
                        }
                        typeface = Typeface.create(
                            when (firstRun.fontFamily) {
                                DocFontFamily.SERIF -> Typeface.SERIF
                                DocFontFamily.MONO -> Typeface.MONOSPACE
                                DocFontFamily.SANS -> Typeface.SANS_SERIF
                            },
                            style
                        )
                    }
                    val indentPx = (block.indentLevel * 18f * scale) + if (block.listType != DocListType.NONE) 14f * scale else 0f
                    val availW = (contentW - indentPx).coerceAtLeast(80f)
                    val prefix = when (block.listType) {
                        DocListType.BULLET -> "• "
                        DocListType.NUMBERED -> "${numberedListIndex++}. "
                        DocListType.NONE -> ""
                    }
                    val fullText = prefix + block.plainText()
                    val wrappedLines = wrapCanvasText(fullText, paint, availW)
                    val lineHeight = fontSizePx * block.lineSpacingMultiplier

                    for (line in wrappedLines) {
                        if (y + lineHeight > contentBottom) {
                            if (pages.size >= maxPages) break
                            startNewPage()
                        }
                        val c = canvas ?: break
                        val lineW = paint.measureText(line)
                        val x = when (block.alignment) {
                            DocAlignment.CENTER -> marginL + indentPx + ((availW - lineW) / 2f).coerceAtLeast(0f)
                            DocAlignment.RIGHT -> marginL + indentPx + (availW - lineW).coerceAtLeast(0f)
                            else -> marginL + indentPx
                        }
                        firstRun.highlightColorArgb?.let { hl ->
                            val hlPaint = Paint().apply { color = hl.toInt(); style = Paint.Style.FILL }
                            c.drawRect(x - 2f, y - fontSizePx * 0.82f, x + lineW + 2f, y + fontSizePx * 0.22f, hlPaint)
                        }
                        c.drawText(line, x, y + baselineShift, paint)
                        y += lineHeight
                    }
                    y += block.spaceAfterPt * scale
                }
                is DocBlock.Table -> {
                    numberedListIndex = 1
                    val cols = block.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                    val weights = if (block.columnWidthWeights.size == cols && block.columnWidthWeights.all { it > 0f }) {
                        val sum = block.columnWidthWeights.sum()
                        block.columnWidthWeights.map { it / sum }
                    } else List(cols) { 1f / cols }
                    val colWidths = weights.map { contentW * it }
                    val colOffsets = FloatArray(cols)
                    var runX = marginL
                    for (ci in 0 until cols) {
                        colOffsets[ci] = runX
                        runX += colWidths[ci]
                    }
                    val cellPad = 5f * scale
                    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 10f * scale
                        color = 0xFF1A1D21.toInt()
                        typeface = Typeface.SANS_SERIF
                    }
                    val headerPaint = Paint(textPaint).apply {
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        if (block.tableStyle == DocTableStyle.MODERN_BLUE) color = Color.WHITE
                    }
                    val borderPaint = Paint().apply {
                        color = block.borderColorArgb.toInt()
                        style = Paint.Style.STROKE
                        strokeWidth = (0.8f * scale).coerceAtLeast(1f)
                    }
                    val headerFillPaint = Paint().apply {
                        color = block.headerFillArgb.toInt()
                        style = Paint.Style.FILL
                    }
                    val stripeFillPaint = block.tableStyle.defaultStripeFillArgb?.let {
                        Paint().apply { color = it.toInt(); style = Paint.Style.FILL }
                    }

                    block.rows.forEachIndexed { rIdx, row ->
                        val isHdr = block.headerRow && rIdx == 0
                        val activePaint = if (isHdr) headerPaint else textPaint
                        val wrappedCols = List(cols) { cIdx ->
                            val merge = block.mergedSpans.firstOrNull { it.row == rIdx && it.startCol == cIdx && it.span > 1 }
                            val span = merge?.span?.coerceAtMost(cols - cIdx) ?: 1
                            val spanW = (cIdx until (cIdx + span)).sumOf { colWidths[it].toDouble() }.toFloat()
                            wrapCanvasText(row.getOrElse(cIdx) { "" }, activePaint, (spanW - cellPad * 2).coerceAtLeast(24f))
                        }
                        val maxLines = wrappedCols.maxOf { it.size }.coerceAtLeast(1)
                        val rowH = maxOf(block.rowHeightPt * scale, maxLines * (13f * scale) + cellPad * 2)
                        if (y + rowH > contentBottom) {
                            if (pages.size >= maxPages) return@forEachIndexed
                            startNewPage()
                        }
                        val c = canvas ?: return@forEachIndexed
                        var cIdx = 0
                        while (cIdx < cols) {
                            val merge = block.mergedSpans.firstOrNull { it.row == rIdx && it.startCol == cIdx && it.span > 1 }
                            val span = merge?.span?.coerceAtMost(cols - cIdx) ?: 1
                            val left = colOffsets[cIdx]
                            val spanW = (cIdx until (cIdx + span)).sumOf { colWidths[it].toDouble() }.toFloat()
                            val rect = RectF(left, y, left + spanW, y + rowH)
                            if (isHdr) c.drawRect(rect, headerFillPaint)
                            else if (stripeFillPaint != null && rIdx % 2 == 1) c.drawRect(rect, stripeFillPaint)
                            c.drawRect(rect, borderPaint)
                            var ty = y + cellPad + 10f * scale
                            wrappedCols[cIdx].forEach { l ->
                                val lw = activePaint.measureText(l)
                                val tx = when (block.cellAlignment) {
                                    DocAlignment.CENTER -> left + ((spanW - lw) / 2f).coerceAtLeast(cellPad)
                                    DocAlignment.RIGHT -> left + (spanW - lw - cellPad).coerceAtLeast(cellPad)
                                    else -> left + cellPad
                                }
                                c.drawText(l, tx, ty, activePaint)
                                ty += 13f * scale
                            }
                            cIdx += span
                        }
                        y += rowH
                    }
                    y += 10f * scale
                }
                is DocBlock.Image -> {
                    numberedListIndex = 1
                    val imgFile = File(block.localFilePath)
                    if (imgFile.exists()) {
                        val bmp = runCatching { BitmapFactory.decodeFile(imgFile.absolutePath) }.getOrNull()
                        if (bmp != null) {
                            val srcL = (bmp.width * block.cropLeftFraction.coerceIn(0f, 0.4f)).toInt()
                            val srcT = (bmp.height * block.cropTopFraction.coerceIn(0f, 0.4f)).toInt()
                            val srcR = (bmp.width * (1f - block.cropRightFraction.coerceIn(0f, 0.4f))).toInt().coerceAtLeast(srcL + 1)
                            val srcB = (bmp.height * (1f - block.cropBottomFraction.coerceIn(0f, 0.4f))).toInt().coerceAtLeast(srcT + 1)
                            val drawW = (contentW * block.widthFraction.coerceIn(0.25f, 1f))
                            val aspect = (srcB - srcT).toFloat() / (srcR - srcL).coerceAtLeast(1).toFloat()
                            val drawH = (drawW * aspect).coerceAtMost((contentBottom - marginT) * 0.65f)
                            if (y + drawH > contentBottom) {
                                if (pages.size < maxPages) startNewPage()
                            }
                            val c = canvas
                            if (c != null) {
                                val left = when (block.alignment) {
                                    DocAlignment.LEFT -> marginL
                                    DocAlignment.RIGHT -> marginL + (contentW - drawW).coerceAtLeast(0f)
                                    else -> marginL + (contentW - drawW) / 2f
                                }
                                c.drawBitmap(bmp, Rect(srcL, srcT, srcR, srcB), RectF(left, y, left + drawW, y + drawH), null)
                                y += drawH + 6f * scale
                                if (block.caption.isNotBlank()) {
                                    val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                        color = 0xFF64748B.toInt()
                                        textSize = 9.5f * scale
                                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
                                    }
                                    val capW = capPaint.measureText(block.caption)
                                    val capX = when (block.alignment) {
                                        DocAlignment.LEFT -> marginL
                                        DocAlignment.RIGHT -> marginL + (contentW - capW).coerceAtLeast(0f)
                                        else -> marginL + ((contentW - capW) / 2f).coerceAtLeast(0f)
                                    }
                                    c.drawText(block.caption, capX, y + 8f * scale, capPaint)
                                    y += 16f * scale
                                }
                            }
                            bmp.recycle()
                        }
                    }
                }
                is DocBlock.TableOfContents -> {
                    numberedListIndex = 1
                    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 13.5f * scale
                        color = 0xFF0F172A.toInt()
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    }
                    val itemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 10.5f * scale
                        color = 0xFF1E3A8A.toInt()
                        typeface = Typeface.SANS_SERIF
                    }
                    if (y + 24f * scale > contentBottom && pages.size < maxPages) startNewPage()
                    canvas?.drawText(block.title, marginL, y, titlePaint)
                    y += 18f * scale
                    val entries = model.outline().filter { it.headingLevel <= block.maxHeadingLevel }
                    if (entries.isEmpty()) {
                        canvas?.drawText("(No headings yet)", marginL, y, itemPaint)
                        y += 16f * scale
                    } else {
                        entries.forEach { entry ->
                            if (y + 15f * scale > contentBottom && pages.size < maxPages) startNewPage()
                            val ind = ((entry.headingLevel - 1).coerceAtLeast(0)) * 14f * scale
                            canvas?.drawText("• ${entry.title}", marginL + ind, y, itemPaint)
                            y += 15f * scale
                        }
                    }
                    y += 10f * scale
                }
            }
        }

        // Render footnotes section if present
        if (model.footnotes.isNotEmpty() && canvas != null) {
            if (y + 30f * scale > contentBottom && pages.size < maxPages) startNewPage()
            val c = canvas
            if (c != null) {
                val sepPaint = Paint().apply { color = 0xFF94A3B8.toInt(); strokeWidth = 1f * scale }
                c.drawLine(marginL, y + 4f * scale, marginL + contentW * 0.4f, y + 4f * scale, sepPaint)
                y += 16f * scale
                val fnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 9f * scale
                    color = 0xFF475569.toInt()
                    typeface = Typeface.SANS_SERIF
                }
                model.footnotes.forEach { fn ->
                    wrapCanvasText("[${fn.number}] ${fn.text}", fnPaint, contentW).forEach { line ->
                        if (y + 12f * scale > contentBottom && pages.size < maxPages) startNewPage()
                        canvas?.drawText(line, marginL, y, fnPaint)
                        y += 12f * scale
                    }
                }
            }
        }

        // Stamp footers and page numbers on every rendered page
        pages.forEachIndexed { idx, bmp ->
            val c = Canvas(bmp)
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF64748B.toInt()
                textSize = 9.5f * scale
                typeface = Typeface.SANS_SERIF
            }
            val footerY = pageHeightPx - (marginB * 0.45f).coerceAtLeast(14f * scale)
            val footerStr = buildString {
                if (ps.footerText.isNotBlank()) append(ps.footerText)
                if (ps.showPageNumbers) {
                    if (isNotEmpty()) append("  ·  ")
                    append("Page ${idx + 1} of ${pages.size}")
                }
            }
            if (footerStr.isNotBlank()) {
                val fw = footerPaint.measureText(footerStr)
                c.drawText(footerStr, ((targetWidthPx - fw) / 2f).coerceAtLeast(marginL), footerY, footerPaint)
            }
        }

        pages
    }

    /**
     * Exports the rich document directly to a clean, searchable vector PDF (with embedded images,
     * headings, styles, tables, headers, footers, page breaks, and page numbers).
     */
    suspend fun exportToPdf(model: RichDocumentModel, outFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.mkdirs()
            val ps = model.pageSettings
            val rect = PDRectangle(ps.pageWidthPt, ps.pageHeightPt)
            val contentW = (ps.pageWidthPt - ps.marginLeftPt - ps.marginRightPt).coerceAtLeast(100f)

            PDDocument().use { doc ->
                val createdPages = mutableListOf<PDPage>()
                var currentPage = PDPage(rect).also { doc.addPage(it); createdPages += it }
                var cs = PDPageContentStream(doc, currentPage)
                var y = ps.pageHeightPt - ps.marginTopPt

                fun drawHeaderOn(stream: PDPageContentStream, isFirstPage: Boolean) {
                    if (ps.pageBorderEnabled) {
                        val inset = (ps.marginLeftPt * 0.55f).coerceIn(14f, 36f)
                        val r = ((ps.pageBorderColorArgb shr 16) and 0xFF).toInt()
                        val g = ((ps.pageBorderColorArgb shr 8) and 0xFF).toInt()
                        val b = (ps.pageBorderColorArgb and 0xFF).toInt()
                        stream.setStrokingColor(r, g, b)
                        stream.setLineWidth(1.0f)
                        stream.addRect(inset, inset, ps.pageWidthPt - inset * 2, ps.pageHeightPt - inset * 2)
                        stream.stroke()
                    }
                    val hdr = if (isFirstPage && ps.differentFirstPage) ps.firstPageHeaderText else ps.headerText
                    if (hdr.isNotBlank()) {
                        stream.beginText()
                        stream.setFont(PDType1Font.HELVETICA, 9f)
                        stream.setNonStrokingColor(100, 116, 139)
                        stream.newLineAtOffset(ps.marginLeftPt, ps.pageHeightPt - (ps.marginTopPt * 0.55f))
                        stream.showText(sanitizePdfText(hdr))
                        stream.endText()
                    }
                }
                drawHeaderOn(cs, isFirstPage = true)

                fun nextPage() {
                    cs.close()
                    currentPage = PDPage(rect).also { doc.addPage(it); createdPages += it }
                    cs = PDPageContentStream(doc, currentPage)
                    y = ps.pageHeightPt - ps.marginTopPt
                    drawHeaderOn(cs, isFirstPage = false)
                }

                var numIndex = 1
                model.blocks.forEach { block ->
                    when (block) {
                        is DocBlock.PageBreak -> {
                            numIndex = 1
                            nextPage()
                        }
                        is DocBlock.Paragraph -> {
                            if (block.listType != DocListType.NUMBERED) numIndex = 1
                            y -= block.spaceBeforePt
                            val first = block.runs.firstOrNull() ?: DocTextRun("")
                            val pdFont = resolvePdfFont(first.fontFamily, first.bold, first.italic)
                            val scriptScale = if (first.superscript || first.subscript) 0.72f else 1f
                            val fontSize = (first.fontSizePt * scriptScale).coerceIn(7f, 36f)
                            val yOffset = when {
                                first.superscript -> fontSize * 0.35f
                                first.subscript -> -fontSize * 0.22f
                                else -> 0f
                            }
                            val indent = (block.indentLevel * 18f) + if (block.listType != DocListType.NONE) 14f else 0f
                            val availW = (contentW - indent).coerceAtLeast(80f)
                            val prefix = when (block.listType) {
                                DocListType.BULLET -> "* "
                                DocListType.NUMBERED -> "${numIndex++}. "
                                DocListType.NONE -> ""
                            }
                            val text = sanitizePdfText(prefix + block.plainText())
                            val lines = wrapPdfText(text, pdFont, fontSize, availW)
                            val lineH = fontSize * block.lineSpacingMultiplier
                            val r = ((first.textColorArgb shr 16) and 0xFF).toInt()
                            val g = ((first.textColorArgb shr 8) and 0xFF).toInt()
                            val b = (first.textColorArgb and 0xFF).toInt()

                            lines.forEach { line ->
                                if (y - lineH < ps.marginBottomPt) nextPage()
                                val lineW = runCatching { pdFont.getStringWidth(line) / 1000f * fontSize }.getOrDefault(0f)
                                val x = when (block.alignment) {
                                    DocAlignment.CENTER -> ps.marginLeftPt + indent + ((availW - lineW) / 2f).coerceAtLeast(0f)
                                    DocAlignment.RIGHT -> ps.marginLeftPt + indent + (availW - lineW).coerceAtLeast(0f)
                                    else -> ps.marginLeftPt + indent
                                }
                                cs.beginText()
                                cs.setFont(pdFont, fontSize)
                                cs.setNonStrokingColor(r, g, b)
                                cs.newLineAtOffset(x, y + yOffset)
                                cs.showText(line)
                                cs.endText()
                                y -= lineH
                            }
                            y -= block.spaceAfterPt
                        }
                        is DocBlock.Table -> {
                            numIndex = 1
                            val cols = block.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                            val colW = contentW / cols
                            val cellPad = 5f
                            val fontSize = 9.5f
                            val hdrR = ((block.headerFillArgb shr 16) and 0xFF).toInt()
                            val hdrG = ((block.headerFillArgb shr 8) and 0xFF).toInt()
                            val hdrB = (block.headerFillArgb and 0xFF).toInt()
                            block.rows.forEachIndexed { rIdx, row ->
                                val isHdr = block.headerRow && rIdx == 0
                                val pdFont = if (isHdr) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA
                                val wrappedCols = List(cols) { cIdx ->
                                    val merge = block.mergedSpans.firstOrNull { it.row == rIdx && it.startCol == cIdx && it.span > 1 }
                                    val span = merge?.span?.coerceAtMost(cols - cIdx) ?: 1
                                    wrapPdfText(sanitizePdfText(row.getOrElse(cIdx) { "" }), pdFont, fontSize, (colW * span - cellPad * 2).coerceAtLeast(24f))
                                }
                                val maxLines = wrappedCols.maxOf { it.size }.coerceAtLeast(1)
                                val rowH = maxOf(block.rowHeightPt, maxLines * 13f + cellPad * 2)
                                if (y - rowH < ps.marginBottomPt) nextPage()
                                var cIdx = 0
                                while (cIdx < cols) {
                                    val merge = block.mergedSpans.firstOrNull { it.row == rIdx && it.startCol == cIdx && it.span > 1 }
                                    val span = merge?.span?.coerceAtMost(cols - cIdx) ?: 1
                                    val spanW = colW * span
                                    val x = ps.marginLeftPt + cIdx * colW
                                    val bottomY = y - rowH
                                    if (isHdr) {
                                        cs.setNonStrokingColor(hdrR, hdrG, hdrB)
                                        cs.addRect(x, bottomY, spanW, rowH)
                                        cs.fill()
                                    }
                                    cs.setStrokingColor(197, 205, 216)
                                    cs.setLineWidth(0.75f)
                                    cs.addRect(x, bottomY, spanW, rowH)
                                    cs.stroke()

                                    var ty = y - cellPad - fontSize
                                    val textR = if (isHdr && block.tableStyle == DocTableStyle.MODERN_BLUE) 255 else 26
                                    val textG = if (isHdr && block.tableStyle == DocTableStyle.MODERN_BLUE) 255 else 29
                                    val textB = if (isHdr && block.tableStyle == DocTableStyle.MODERN_BLUE) 255 else 33
                                    wrappedCols[cIdx].forEach { l ->
                                        cs.beginText()
                                        cs.setFont(pdFont, fontSize)
                                        cs.setNonStrokingColor(textR, textG, textB)
                                        cs.newLineAtOffset(x + cellPad, ty)
                                        cs.showText(l)
                                        cs.endText()
                                        ty -= 13f
                                    }
                                    cIdx += span
                                }
                                y -= rowH
                            }
                            y -= 10f
                        }
                        is DocBlock.Image -> {
                            numIndex = 1
                            val imgFile = File(block.localFilePath)
                            if (imgFile.exists()) {
                                val rawBmp = runCatching { BitmapFactory.decodeFile(imgFile.absolutePath) }.getOrNull()
                                if (rawBmp != null) {
                                    val srcL = (rawBmp.width * block.cropLeftFraction.coerceIn(0f, 0.4f)).toInt()
                                    val srcT = (rawBmp.height * block.cropTopFraction.coerceIn(0f, 0.4f)).toInt()
                                    val cropW = (rawBmp.width * (1f - block.cropLeftFraction.coerceIn(0f, 0.4f) - block.cropRightFraction.coerceIn(0f, 0.4f))).toInt().coerceAtLeast(1)
                                    val cropH = (rawBmp.height * (1f - block.cropTopFraction.coerceIn(0f, 0.4f) - block.cropBottomFraction.coerceIn(0f, 0.4f))).toInt().coerceAtLeast(1)
                                    val bmp = if (srcL > 0 || srcT > 0 || cropW < rawBmp.width || cropH < rawBmp.height) {
                                        Bitmap.createBitmap(rawBmp, srcL, srcT, cropW.coerceAtMost(rawBmp.width - srcL), cropH.coerceAtMost(rawBmp.height - srcT))
                                    } else rawBmp
                                    val drawW = contentW * block.widthFraction.coerceIn(0.25f, 1f)
                                    val aspect = bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
                                    val drawH = (drawW * aspect).coerceAtMost((ps.pageHeightPt - ps.marginTopPt - ps.marginBottomPt) * 0.65f)
                                    if (y - drawH < ps.marginBottomPt) nextPage()
                                    val pdImg = LosslessFactory.createFromImage(doc, bmp)
                                    val x = when (block.alignment) {
                                        DocAlignment.LEFT -> ps.marginLeftPt
                                        DocAlignment.RIGHT -> ps.marginLeftPt + (contentW - drawW).coerceAtLeast(0f)
                                        else -> ps.marginLeftPt + (contentW - drawW) / 2f
                                    }
                                    cs.drawImage(pdImg, x, y - drawH, drawW, drawH)
                                    y -= (drawH + 10f)
                                    if (bmp !== rawBmp) bmp.recycle()
                                    rawBmp.recycle()
                                }
                            }
                        }
                        is DocBlock.TableOfContents -> {
                            numIndex = 1
                            if (y - 24f < ps.marginBottomPt) nextPage()
                            cs.beginText()
                            cs.setFont(PDType1Font.HELVETICA_BOLD, 13f)
                            cs.setNonStrokingColor(15, 23, 42)
                            cs.newLineAtOffset(ps.marginLeftPt, y)
                            cs.showText(sanitizePdfText(block.title))
                            cs.endText()
                            y -= 18f
                            model.outline().filter { it.headingLevel <= block.maxHeadingLevel }.forEach { entry ->
                                if (y - 14f < ps.marginBottomPt) nextPage()
                                val ind = ((entry.headingLevel - 1).coerceAtLeast(0)) * 14f
                                cs.beginText()
                                cs.setFont(PDType1Font.HELVETICA, 10f)
                                cs.setNonStrokingColor(30, 58, 138)
                                cs.newLineAtOffset(ps.marginLeftPt + ind, y)
                                cs.showText(sanitizePdfText("* ${entry.title}"))
                                cs.endText()
                                y -= 14f
                            }
                            y -= 8f
                        }
                    }
                }
                if (model.footnotes.isNotEmpty()) {
                    if (y - 28f < ps.marginBottomPt) nextPage()
                    y -= 8f
                    model.footnotes.forEach { fn ->
                        wrapPdfText(sanitizePdfText("[${fn.number}] ${fn.text}"), PDType1Font.HELVETICA, 8.5f, contentW).forEach { line ->
                            if (y - 12f < ps.marginBottomPt) nextPage()
                            cs.beginText()
                            cs.setFont(PDType1Font.HELVETICA, 8.5f)
                            cs.setNonStrokingColor(71, 85, 105)
                            cs.newLineAtOffset(ps.marginLeftPt, y)
                            cs.showText(line)
                            cs.endText()
                            y -= 12f
                        }
                    }
                }
                cs.close()

                // Footers & page numbers
                createdPages.forEachIndexed { idx, page ->
                    val footerStr = buildString {
                        if (ps.footerText.isNotBlank()) append(ps.footerText)
                        if (ps.showPageNumbers) {
                            if (isNotEmpty()) append("  |  ")
                            append("Page ${idx + 1} of ${createdPages.size}")
                        }
                    }
                    if (footerStr.isNotBlank()) {
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { fcs ->
                            val clean = sanitizePdfText(footerStr)
                            val fw = runCatching { PDType1Font.HELVETICA.getStringWidth(clean) / 1000f * 9f }.getOrDefault(60f)
                            fcs.beginText()
                            fcs.setFont(PDType1Font.HELVETICA, 9f)
                            fcs.setNonStrokingColor(100, 116, 139)
                            fcs.newLineAtOffset(((ps.pageWidthPt - fw) / 2f).coerceAtLeast(ps.marginLeftPt), (ps.marginBottomPt * 0.45f).coerceAtLeast(14f))
                            fcs.showText(clean)
                            fcs.endText()
                        }
                    }
                }

                doc.documentInformation.title = model.title
                doc.documentInformation.author = model.properties.author
                doc.documentInformation.subject = model.properties.subject
                doc.save(outFile)
            }
            outFile
        }
    }

    // =========================================================================
    // HELPERS
    // =========================================================================

    private fun resolvePdfFont(family: DocFontFamily, bold: Boolean, italic: Boolean): PDType1Font = when (family) {
        DocFontFamily.SERIF -> when {
            bold && italic -> PDType1Font.TIMES_BOLD_ITALIC
            bold -> PDType1Font.TIMES_BOLD
            italic -> PDType1Font.TIMES_ITALIC
            else -> PDType1Font.TIMES_ROMAN
        }
        DocFontFamily.MONO -> when {
            bold && italic -> PDType1Font.COURIER_BOLD_OBLIQUE
            bold -> PDType1Font.COURIER_BOLD
            italic -> PDType1Font.COURIER_OBLIQUE
            else -> PDType1Font.COURIER
        }
        DocFontFamily.SANS -> when {
            bold && italic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
            bold -> PDType1Font.HELVETICA_BOLD
            italic -> PDType1Font.HELVETICA_OBLIQUE
            else -> PDType1Font.HELVETICA
        }
    }

    private fun wrapCanvasText(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (text.isEmpty()) return listOf("")
        val result = mutableListOf<String>()
        text.split("\n").forEach { para ->
            if (para.isEmpty()) {
                result += ""
            } else {
                var current = ""
                para.split(" ").forEach { word ->
                    val candidate = if (current.isEmpty()) word else "$current $word"
                    if (paint.measureText(candidate) <= maxWidth) {
                        current = candidate
                    } else {
                        if (current.isNotEmpty()) result += current
                        current = word
                    }
                }
                if (current.isNotEmpty()) result += current
            }
        }
        return result.ifEmpty { listOf("") }
    }

    private fun wrapPdfText(text: String, font: PDType1Font, size: Float, maxWidth: Float): List<String> {
        if (text.isEmpty()) return listOf("")
        val result = mutableListOf<String>()
        text.split("\n").forEach { para ->
            if (para.isEmpty()) {
                result += ""
            } else {
                var current = ""
                para.split(" ").forEach { word ->
                    val candidate = if (current.isEmpty()) word else "$current $word"
                    val width = runCatching { font.getStringWidth(candidate) / 1000f * size }.getOrDefault(candidate.length * size * 0.55f)
                    if (width <= maxWidth) {
                        current = candidate
                    } else {
                        if (current.isNotEmpty()) result += current
                        current = word
                    }
                }
                if (current.isNotEmpty()) result += current
            }
        }
        return result.ifEmpty { listOf("") }
    }

    private fun sanitizePdfText(raw: String): String =
        raw.replace("\t", "    ")
            .replace("\u2014", "--")
            .replace("\u2013", "-")
            .replace("\u2018", "'")
            .replace("\u2019", "'")
            .replace("\u201C", "\"")
            .replace("\u201D", "\"")
            .replace("\u2022", "*")
            .map { ch -> if (ch.code in 32..126 || ch == '\n') ch else ' ' }
            .joinToString("")

    private fun directChildByLocalName(parent: Element, localName: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val c = children.item(i) as? Element ?: continue
            if (c.localName == localName) return c
        }
        return null
    }

    private fun Element.getAttr(localName: String): String =
        getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", localName)
            .ifBlank { getAttribute("w:$localName") }
            .ifBlank { getAttribute(localName) }

    private fun extractAllWText(el: Element): String {
        val sb = StringBuilder()
        val nodes = el.getElementsByTagNameNS("*", "t")
        for (i in 0 until nodes.length) {
            sb.append(nodes.item(i).textContent.orEmpty())
        }
        return sb.toString()
    }

    private fun argbToHex6(argb: Long): String = "%06X".format(argb and 0xFFFFFFL)

    private fun xmlEsc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
