package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Xml
import com.example.domain.model.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.min

class PdfConvertCompareBusinessEngine(
    private val scannerOcrEngine: ScannerAndOcrEngine
) {

    // =========================================================================
    // TOOL 4: PDF TO WORD (.docx) — Genuine Offline OOXML Generator
    // =========================================================================
    suspend fun pdfToWord(
        sourceFile: File,
        outputDocxFile: File,
        useOcrIfScanned: Boolean = true,
        includeEmbeddedImages: Boolean = true,
        password: String = "",
        onProgress: (Float) -> Unit = {}
    ): ConversionReport = withContext(Dispatchers.IO) {
        val warnings = mutableListOf<String>()
        val previewBuilder = StringBuilder()
        val mediaEntries = mutableListOf<Pair<String, ByteArray>>() // rId -> png bytes
        val bodyXml = StringBuilder()
        var pagesProcessed = 0
        var ocrPagesCount = 0

        PDDocument.load(sourceFile, password).use { doc ->
            val total = doc.numberOfPages.coerceAtLeast(1)
            val stripper = PDFTextStripper().apply {
                sortByPosition = true
                lineSeparator = "\n"
            }

            for (i in 0 until doc.numberOfPages) {
                ensureActive()
                stripper.startPage = i + 1
                stripper.endPage = i + 1
                var pageText = runCatching { stripper.getText(doc).trim() }.getOrDefault("")

                if (pageText.length < 12 && useOcrIfScanned) {
                    val bmp = PdfValidationAndIo.renderPageBitmap(sourceFile, i, targetWidthPx = 1200, password = password)
                    if (bmp != null) {
                        val ocr = runCatching { scannerOcrEngine.recognizeBitmap(bmp, i, "") }.getOrNull()
                        if (ocr != null && ocr.extractedText.isNotBlank()) {
                            pageText = ocr.extractedText
                            ocrPagesCount++
                        }
                    }
                }

                if (previewBuilder.length < 1800) {
                    previewBuilder.append("--- Page ${i + 1} ---\n")
                    previewBuilder.append(pageText.take(600)).append("\n\n")
                }

                // Emit paragraphs / headings / simple tab-aligned tables
                val lines = pageText.lines()
                var idx = 0
                while (idx < lines.size) {
                    val line = lines[idx].trim()
                    if (line.isEmpty()) {
                        idx++
                        continue
                    }
                    // Detect columnar table rows (multiple 2+ space columns)
                    val cols = line.split(Regex("\\s{3,}|\\t+")).map { it.trim() }.filter { it.isNotEmpty() }
                    if (cols.size >= 3) {
                        bodyXml.append("<w:tbl><w:tblPr><w:tblBorders>")
                        bodyXml.append("<w:top w:val=\"single\" w:sz=\"4\" w:color=\"CCCCCC\"/>")
                        bodyXml.append("<w:bottom w:val=\"single\" w:sz=\"4\" w:color=\"CCCCCC\"/>")
                        bodyXml.append("<w:insideH w:val=\"single\" w:sz=\"4\" w:color=\"E5E5E5\"/>")
                        bodyXml.append("</w:tblBorders></w:tblPr>")
                        while (idx < lines.size) {
                            val rowCols = lines[idx].trim().split(Regex("\\s{3,}|\\t+")).map { it.trim() }.filter { it.isNotEmpty() }
                            if (rowCols.size < 2) break
                            bodyXml.append("<w:tr>")
                            for (cell in rowCols) {
                                bodyXml.append("<w:tc><w:p><w:r><w:t xml:space=\"preserve\">")
                                bodyXml.append(escapeXml(cell))
                                bodyXml.append("</w:t></w:r></w:p></w:tc>")
                            }
                            bodyXml.append("</w:tr>")
                            idx++
                        }
                        bodyXml.append("</w:tbl>")
                        continue
                    }

                    val looksLikeHeading = line.length in 3..72 && (line == line.uppercase() || !line.endsWith("."))
                    bodyXml.append("<w:p>")
                    if (looksLikeHeading && idx < 4) {
                        bodyXml.append("<w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr>")
                    }
                    bodyXml.append("<w:r><w:t xml:space=\"preserve\">")
                    bodyXml.append(escapeXml(line))
                    bodyXml.append("</w:t></w:r></w:p>")
                    idx++
                }

                // Embed page images inside DOCX media folder
                if (includeEmbeddedImages) {
                    val res = doc.getPage(i).resources
                    res?.xObjectNames?.forEach { name ->
                        val xObj = runCatching { res.getXObject(name) }.getOrNull()
                        if (xObj is PDImageXObject) {
                            val bmp = runCatching { xObj.image }.getOrNull()
                            if (bmp != null) {
                                val baos = ByteArrayOutputStream()
                                bmp.compress(Bitmap.CompressFormat.PNG, 95, baos)
                                val rId = "rIdImg${mediaEntries.size + 10}"
                                val wEmu = (bmp.width.coerceIn(100, 520) * 9525L)
                                val hEmu = (bmp.height.coerceIn(80, 620) * 9525L)
                                bmp.recycle()
                                mediaEntries.add(rId to baos.toByteArray())
                                bodyXml.append(buildDocxImageParagraph(rId, mediaEntries.size, wEmu, hEmu))
                            }
                        }
                    }
                }

                if (i < doc.numberOfPages - 1) {
                    bodyXml.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
                }
                pagesProcessed++
                onProgress((i + 1f) / total)
            }
        }

        if (ocrPagesCount > 0) {
            warnings.add("Offline OCR was applied to $ocrPagesCount scanned page(s). Review recognized text carefully.")
        }
        warnings.add("Complex multi-column magazine layouts, custom vector drawings, and proprietary fonts are approximated into standard editable Word paragraphs and tables.")

        writeDocxArchive(outputDocxFile, bodyXml.toString(), mediaEntries)

        ConversionReport(
            outputPath = outputDocxFile.absolutePath,
            outputFileName = outputDocxFile.name,
            pagesProcessed = pagesProcessed,
            previewText = previewBuilder.toString().ifBlank { "(No selectable text detected)" },
            warnings = warnings
        )
    }

    private fun writeDocxArchive(target: File, bodyInnerXml: String, mediaEntries: List<Pair<String, ByteArray>>) {
        target.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            zos.putNextEntry(ZipEntry("[Content_Types].xml"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Default Extension="png" ContentType="image/png"/>
                  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
                </Types>""".trimIndent().toByteArray()
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("_rels/.rels"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>""".trimIndent().toByteArray()
            )
            zos.closeEntry()

            val relsSb = StringBuilder()
            relsSb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            relsSb.append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
            relsSb.append("""<Relationship Id="rIdStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
            mediaEntries.forEachIndexed { idx, (rId, _) ->
                relsSb.append("""<Relationship Id="$rId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/image${idx + 1}.png"/>""")
            }
            relsSb.append("</Relationships>")
            zos.putNextEntry(ZipEntry("word/_rels/document.xml.rels"))
            zos.write(relsSb.toString().toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("word/styles.xml"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:style w:type="paragraph" w:styleId="Heading1">
                    <w:name w:val="heading 1"/>
                    <w:rPr><w:b/><w:sz w:val="32"/><w:color w:val="1F2937"/></w:rPr>
                  </w:style>
                </w:styles>""".trimIndent().toByteArray()
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("word/document.xml"))
            val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                            xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                            xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
                  <w:body>$bodyInnerXml<w:sectPr/></w:body>
                </w:document>""".trimIndent()
            zos.write(docXml.toByteArray())
            zos.closeEntry()

            mediaEntries.forEachIndexed { idx, (_, bytes) ->
                zos.putNextEntry(ZipEntry("word/media/image${idx + 1}.png"))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }

    private fun buildDocxImageParagraph(rId: String, docPrId: Int, cx: Long, cy: Long): String =
        """<w:p><w:r><w:drawing><wp:inline><wp:extent cx="$cx" cy="$cy"/><wp:docPr id="$docPrId" name="Picture $docPrId"/>
        <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">
        <pic:pic><pic:nvPicPr><pic:cNvPr id="$docPrId" name="img$docPrId.png"/><pic:cNvPicPr/></pic:nvPicPr>
        <pic:blipFill><a:blip r:embed="$rId"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>
        <pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
        <a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic>
        </wp:inline></w:drawing></w:r></w:p>""".trimIndent()

    // =========================================================================
    // TOOL 5: WORD TO PDF (.docx & honest .doc fallback)
    // =========================================================================
    private sealed class DocxElement {
        data class Paragraph(val text: String, val isHeading: Boolean, val bold: Boolean, val italic: Boolean) : DocxElement()
        data class Table(val rows: List<List<String>>) : DocxElement()
        data class ImageBytes(val bytes: ByteArray) : DocxElement()
        data object PageBreak : DocxElement()
    }

    suspend fun wordToPdf(
        sourceFile: File,
        outputPdfFile: File,
        pageSize: PageSizePreset = PageSizePreset.A4,
        orientation: PageOrientation = PageOrientation.PORTRAIT,
        marginPt: Float = 48f
    ): ConversionReport = withContext(Dispatchers.IO) {
        val warnings = mutableListOf<String>()
        val ext = sourceFile.extension.lowercase()
        val elements = mutableListOf<DocxElement>()
        var headerText = ""
        var footerText = ""

        if (ext == "docx" || isZipFile(sourceFile)) {
            val zipEntries = readZipEntries(sourceFile)
            val relsMap = zipEntries["word/_rels/document.xml.rels"]?.let { parseRelationships(it) } ?: emptyMap()
            headerText = zipEntries.entries.firstOrNull { it.key.startsWith("word/header") && it.key.endsWith(".xml") }
                ?.value?.let { extractPlainTextFromXml(it) } ?: ""
            footerText = zipEntries.entries.firstOrNull { it.key.startsWith("word/footer") && it.key.endsWith(".xml") }
                ?.value?.let { extractPlainTextFromXml(it) } ?: ""

            val docXml = zipEntries["word/document.xml"]
                ?: error("Invalid DOCX file: word/document.xml was not found.")
            parseDocxBody(docXml, relsMap, zipEntries, elements, warnings)
        } else {
            // Legacy binary .doc: extract readable printable ASCII/UTF-16 blocks and warn clearly
            warnings.add("Legacy binary .doc format detected. Text content was extracted locally, but legacy binary styles/tables/embedded OLE objects require converting to .docx first for full fidelity.")
            val extracted = extractReadableTextFromBinaryDoc(sourceFile)
            extracted.lines().forEach { line ->
                if (line.isNotBlank()) elements.add(DocxElement.Paragraph(line, false, false, false))
            }
        }

        if (elements.isEmpty()) {
            elements.add(DocxElement.Paragraph("(Document contained no renderable text or images)", false, false, true))
        }

        val baseRect = if (pageSize == PageSizePreset.FIT_IMAGE) PDRectangle.A4
        else PDRectangle(pageSize.widthPt, pageSize.heightPt)
        val rect = if (orientation == PageOrientation.LANDSCAPE) {
            PDRectangle(baseRect.height, baseRect.width)
        } else baseRect

        val preview = StringBuilder()
        var pageCount = 0

        PDDocument().use { doc ->
            doc.documentInformation.creator = "PDF Master (Offline Word Converter)"
            doc.documentInformation.title = sourceFile.nameWithoutExtension
            var currentPage = PDPage(rect).also { doc.addPage(it) }
            var cs = PDPageContentStream(doc, currentPage)
            var y = rect.height - marginPt
            val maxW = rect.width - marginPt * 2f

            fun drawHeaderFooterOnCurrent(pageNum: Int) {
                if (headerText.isNotBlank()) {
                    cs.beginText()
                    cs.setNonStrokingColor(0.42f, 0.45f, 0.50f)
                    cs.setFont(PDType1Font.HELVETICA, 9f)
                    cs.newLineAtOffset(marginPt, rect.height - marginPt * 0.55f)
                    cs.showText(PdfValidationAndIo.sanitizeWinAnsi(headerText.take(90)))
                    cs.endText()
                }
                if (footerText.isNotBlank()) {
                    cs.beginText()
                    cs.setNonStrokingColor(0.42f, 0.45f, 0.50f)
                    cs.setFont(PDType1Font.HELVETICA, 9f)
                    cs.newLineAtOffset(marginPt, marginPt * 0.45f)
                    cs.showText(PdfValidationAndIo.sanitizeWinAnsi(footerText.take(90)))
                    cs.endText()
                }
                cs.setNonStrokingColor(0.10f, 0.12f, 0.15f)
            }

            drawHeaderFooterOnCurrent(1)

            fun newPage() {
                cs.close()
                currentPage = PDPage(rect).also { doc.addPage(it) }
                cs = PDPageContentStream(doc, currentPage)
                y = rect.height - marginPt
                drawHeaderFooterOnCurrent(doc.numberOfPages)
            }

            try {
                for (el in elements) {
                    when (el) {
                        is DocxElement.PageBreak -> newPage()
                        is DocxElement.Paragraph -> {
                            if (preview.length < 1600) preview.append(el.text).append("\n")
                            val fontSize = if (el.isHeading) 15.5f else 11f
                            val font = when {
                                el.isHeading || (el.bold && !el.italic) -> PDType1Font.HELVETICA_BOLD
                                el.bold && el.italic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
                                el.italic -> PDType1Font.HELVETICA_OBLIQUE
                                else -> PDType1Font.HELVETICA
                            }
                            val leading = fontSize * 1.42f
                            if (el.isHeading) y -= 6f
                            val safe = PdfValidationAndIo.sanitizeWinAnsi(el.text)
                            val wrapped = PdfPageEngine.wrapTextLine(safe, font, fontSize, maxW)
                            for (line in wrapped) {
                                if (y < marginPt + leading) newPage()
                                cs.beginText()
                                cs.setFont(font, fontSize)
                                cs.newLineAtOffset(marginPt, y)
                                cs.showText(line)
                                cs.endText()
                                y -= leading
                            }
                            y -= 4f
                        }
                        is DocxElement.Table -> {
                            val colCount = el.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                            val colW = maxW / colCount
                            val rowH = 22f
                            for ((rIdx, row) in el.rows.withIndex()) {
                                if (y - rowH < marginPt) newPage()
                                if (rIdx == 0) {
                                    cs.setNonStrokingColor(0.93f, 0.94f, 0.96f)
                                    cs.addRect(marginPt, y - rowH + 5f, maxW, rowH)
                                    cs.fill()
                                    cs.setNonStrokingColor(0.10f, 0.12f, 0.15f)
                                }
                                cs.setStrokingColor(0.75f, 0.78f, 0.82f)
                                cs.setLineWidth(0.6f)
                                cs.addRect(marginPt, y - rowH + 5f, maxW, rowH)
                                cs.stroke()
                                row.forEachIndexed { cIdx, cell ->
                                    val cellText = PdfValidationAndIo.sanitizeWinAnsi(cell).take((colW / 5.5f).toInt().coerceAtLeast(6))
                                    cs.beginText()
                                    cs.setFont(if (rIdx == 0) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, 9.5f)
                                    cs.newLineAtOffset(marginPt + cIdx * colW + 4f, y - 10f)
                                    cs.showText(cellText)
                                    cs.endText()
                                }
                                y -= rowH
                            }
                            y -= 8f
                        }
                        is DocxElement.ImageBytes -> {
                            val bmp = BitmapFactory.decodeByteArray(el.bytes, 0, el.bytes.size)
                            if (bmp != null) {
                                val scale = min(maxW / bmp.width.coerceAtLeast(1), 240f / bmp.height.coerceAtLeast(1)).coerceAtMost(1f)
                                val drawW = bmp.width * scale
                                val drawH = bmp.height * scale
                                if (y - drawH < marginPt) newPage()
                                val pdImg = JPEGFactory.createFromImage(doc, bmp, 0.88f)
                                bmp.recycle()
                                cs.drawImage(pdImg, marginPt, y - drawH, drawW, drawH)
                                y -= (drawH + 10f)
                            }
                        }
                    }
                }
            } finally {
                cs.close()
            }
            pageCount = PdfValidationAndIo.saveAndValidate(doc, outputPdfFile)
        }

        ConversionReport(
            outputPath = outputPdfFile.absolutePath,
            outputFileName = outputPdfFile.name,
            pagesProcessed = pageCount,
            previewText = preview.toString().ifBlank { "Converted $pageCount page(s)" },
            warnings = warnings
        )
    }

    private fun parseDocxBody(
        xmlBytes: ByteArray,
        rels: Map<String, String>,
        zipEntries: Map<String, ByteArray>,
        out: MutableList<DocxElement>,
        warnings: MutableList<String>
    ) {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        var inTable = false
        var currentRows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        var currentCell = StringBuilder()

        var inParagraph = false
        var paraText = StringBuilder()
        var isHeading = false
        var isBold = false
        var isItalic = false
        var unsupportedWarned = false

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.substringAfter(":") ?: ""
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (tag) {
                        "tbl" -> {
                            inTable = true
                            currentRows = mutableListOf()
                        }
                        "tr" -> if (inTable) currentRow = mutableListOf()
                        "tc" -> if (inTable) currentCell = StringBuilder()
                        "p" -> if (!inTable) {
                            inParagraph = true
                            paraText = StringBuilder()
                            isHeading = false
                            isBold = false
                            isItalic = false
                        }
                        "pStyle" -> {
                            val v = parser.getAttributeValue(null, "w:val") ?: parser.getAttributeValue(null, "val") ?: ""
                            if (v.contains("Heading", true) || v.contains("Title", true)) isHeading = true
                        }
                        "b" -> isBold = true
                        "i" -> isItalic = true
                        "br" -> {
                            val brType = parser.getAttributeValue(null, "w:type") ?: parser.getAttributeValue(null, "type")
                            if (brType == "page") out.add(DocxElement.PageBreak)
                        }
                        "blip" -> {
                            val rId = parser.getAttributeValue(null, "r:embed") ?: parser.getAttributeValue(null, "embed")
                            val target = rId?.let { rels[it] }
                            val path = target?.let { if (it.startsWith("word/")) it else "word/$it" }
                            val imgBytes = path?.let { zipEntries[it] }
                            if (imgBytes != null) out.add(DocxElement.ImageBytes(imgBytes))
                        }
                        "chart", "dgm", "oMath" -> {
                            if (!unsupportedWarned) {
                                warnings.add("Embedded Office charts, SmartArt diagrams, or equations were detected and cannot be natively rendered offline.")
                                unsupportedWarned = true
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val t = parser.text ?: ""
                    if (inTable) currentCell.append(t)
                    else if (inParagraph) paraText.append(t)
                }
                XmlPullParser.END_TAG -> {
                    when (tag) {
                        "tc" -> if (inTable) currentRow.add(currentCell.toString().trim())
                        "tr" -> if (inTable && currentRow.isNotEmpty()) currentRows.add(currentRow.toList())
                        "tbl" -> {
                            if (currentRows.isNotEmpty()) out.add(DocxElement.Table(currentRows.toList()))
                            inTable = false
                        }
                        "p" -> if (!inTable && inParagraph) {
                            val txt = paraText.toString().trim()
                            if (txt.isNotEmpty()) {
                                out.add(DocxElement.Paragraph(txt, isHeading, isBold, isItalic))
                            }
                            inParagraph = false
                        }
                    }
                }
            }
            event = parser.next()
        }
    }

    // =========================================================================
    // TOOL 6: POWERPOINT TO PDF (.pptx)
    // =========================================================================
    suspend fun powerPointToPdf(
        sourceFile: File,
        outputPdfFile: File,
        slideSelectionSpec: String = "all",
        landscape: Boolean = true
    ): ConversionReport = withContext(Dispatchers.IO) {
        require(isZipFile(sourceFile)) {
            "Only OOXML PowerPoint (.pptx) presentations are supported offline. Legacy binary .ppt files must be saved as .pptx first."
        }
        val warnings = mutableListOf(
            "Slide transitions, animations, SmartArt, and proprietary fonts are approximated with standard Helvetica typography."
        )
        val entries = readZipEntries(sourceFile)
        val slideKeys = entries.keys
            .filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
            .sortedBy { it.removePrefix("ppt/slides/slide").removeSuffix(".xml").toIntOrNull() ?: 0 }

        require(slideKeys.isNotEmpty()) { "No slides found inside PPTX archive." }

        val selectedIndices = PdfValidationAndIo.parsePageSelection(slideSelectionSpec, slideKeys.size)
        val rect = if (landscape) PDRectangle(792f, 540f) else PDRectangle(595.28f, 841.89f)
        val preview = StringBuilder()
        var pagesSaved = 0

        PDDocument().use { doc ->
            doc.documentInformation.creator = "PDF Master (Offline PPTX Converter)"
            doc.documentInformation.title = sourceFile.nameWithoutExtension

            for (sIdx in selectedIndices) {
                ensureActive()
                val key = slideKeys[sIdx]
                val slideNum = key.removePrefix("ppt/slides/slide").removeSuffix(".xml")
                val slideXml = entries[key] ?: continue
                val rels = entries["ppt/slides/_rels/slide$slideNum.xml.rels"]?.let { parseRelationships(it) } ?: emptyMap()

                val texts = extractSlideParagraphs(slideXml)
                val slideImages = rels.values.mapNotNull { target ->
                    val normalized = "ppt/" + target.removePrefix("../").removePrefix("/")
                    entries[normalized]
                }

                if (preview.length < 1600) {
                    preview.append("Slide ${sIdx + 1}: ${texts.firstOrNull() ?: "(Visual Slide)"}\n")
                }

                val page = PDPage(rect)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    // Crisp slide framing
                    cs.setNonStrokingColor(0.985f, 0.98f, 0.97f)
                    cs.addRect(0f, 0f, rect.width, rect.height)
                    cs.fill()
                    cs.setNonStrokingColor(0.14f, 0.23f, 0.33f)
                    cs.addRect(0f, rect.height - 14f, rect.width, 14f)
                    cs.fill()

                    var y = rect.height - 56f
                    val marginX = 48f
                    val textMaxW = if (slideImages.isNotEmpty()) rect.width * 0.54f else rect.width - marginX * 2f

                    texts.forEachIndexed { tIdx, para ->
                        val isTitle = tIdx == 0
                        val font = if (isTitle) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA
                        val size = if (isTitle) 22f else 13f
                        val safe = PdfValidationAndIo.sanitizeWinAnsi(if (isTitle) para else "* $para")
                        val wrapped = PdfPageEngine.wrapTextLine(safe, font, size, textMaxW)
                        for (line in wrapped) {
                            if (y < 42f) break
                            cs.setNonStrokingColor(if (isTitle) 0.09f else 0.18f, if (isTitle) 0.14f else 0.20f, if (isTitle) 0.20f else 0.24f)
                            cs.beginText()
                            cs.setFont(font, size)
                            cs.newLineAtOffset(marginX, y)
                            cs.showText(line)
                            cs.endText()
                            y -= size * 1.45f
                        }
                        if (isTitle) y -= 12f else y -= 4f
                    }

                    // Place first slide image cleanly on right half (or centered if no text)
                    slideImages.firstOrNull()?.let { imgBytes ->
                        val bmp = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.size)
                        if (bmp != null) {
                            val boxX = if (texts.isEmpty()) marginX else rect.width * 0.60f
                            val boxW = if (texts.isEmpty()) rect.width - marginX * 2f else rect.width * 0.34f
                            val boxH = rect.height - 120f
                            val scale = min(boxW / bmp.width.coerceAtLeast(1), boxH / bmp.height.coerceAtLeast(1))
                            val drawW = bmp.width * scale
                            val drawH = bmp.height * scale
                            val pdImg = JPEGFactory.createFromImage(doc, bmp, 0.88f)
                            bmp.recycle()
                            cs.drawImage(pdImg, boxX, (rect.height - drawH) / 2f, drawW, drawH)
                        }
                    }

                    // Slide number footer
                    cs.setNonStrokingColor(0.45f, 0.48f, 0.52f)
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 9f)
                    cs.newLineAtOffset(rect.width - 76f, 20f)
                    cs.showText("Slide ${sIdx + 1}/${slideKeys.size}")
                    cs.endText()
                }
            }
            pagesSaved = PdfValidationAndIo.saveAndValidate(doc, outputPdfFile)
        }

        ConversionReport(
            outputPath = outputPdfFile.absolutePath,
            outputFileName = outputPdfFile.name,
            pagesProcessed = pagesSaved,
            previewText = preview.toString(),
            warnings = warnings
        )
    }

    // =========================================================================
    // TOOL 35: COMPARE SUMMARY — Text LCS Diff + Visual Pixel Diff + Metadata Diff
    // =========================================================================
    suspend fun comparePdfs(
        fileA: File,
        fileB: File,
        passwordA: String = "",
        passwordB: String = "",
        onProgress: (Float) -> Unit = {}
    ): PdfComparisonReport = withContext(Dispatchers.IO) {
        val metaDiffs = mutableListOf<String>()
        val pageDiffs = mutableListOf<PageDiffItem>()
        var totalAdded = 0
        var totalRemoved = 0
        var totalChanged = 0

        val (pagesA, textA, infoA) = readPagesAndInfo(fileA, passwordA)
        val (pagesB, textB, infoB) = readPagesAndInfo(fileB, passwordB)

        if (pagesA != pagesB) metaDiffs.add("Page count changed: $pagesA page(s) vs $pagesB page(s).")
        if (infoA["Title"] != infoB["Title"]) metaDiffs.add("Title: '${infoA["Title"]}' → '${infoB["Title"]}'")
        if (infoA["Author"] != infoB["Author"]) metaDiffs.add("Author: '${infoA["Author"]}' → '${infoB["Author"]}'")
        if (fileA.length() != fileB.length()) {
            metaDiffs.add("File size: ${PdfValidationAndIo.formatBytes(fileA.length())} vs ${PdfValidationAndIo.formatBytes(fileB.length())}")
        }

        val maxPages = maxOf(pagesA, pagesB).coerceAtLeast(1)
        var visualSum = 0f

        for (i in 0 until maxPages) {
            ensureActive()
            val linesA = textA.getOrNull(i)?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            val linesB = textB.getOrNull(i)?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

            val (added, removed, changed) = computeLineDiff(linesA, linesB)
            totalAdded += added.size
            totalRemoved += removed.size
            totalChanged += changed.size

            val bmpA = if (i < pagesA) PdfValidationAndIo.renderPageBitmap(fileA, i, 240, passwordA) else null
            val bmpB = if (i < pagesB) PdfValidationAndIo.renderPageBitmap(fileB, i, 240, passwordB) else null
            val visualPct = computeVisualDiffPercent(bmpA, bmpB)
            visualSum += visualPct

            val status = when {
                i >= pagesA -> "Page Added in Document B"
                i >= pagesB -> "Page Removed from Document A"
                added.isEmpty() && removed.isEmpty() && changed.isEmpty() && visualPct < 0.8f -> "Identical"
                added.isEmpty() && removed.isEmpty() && changed.isEmpty() -> "Visual / Layout Change (${"%.1f".format(visualPct)}%)"
                else -> "Modified (${added.size} added, ${removed.size} removed, ${changed.size} changed)"
            }

            pageDiffs.add(
                PageDiffItem(
                    pageNumber = i + 1,
                    addedLines = added,
                    removedLines = removed,
                    changedPairs = changed,
                    visualDiffPercent = visualPct,
                    status = status
                )
            )
            onProgress((i + 1f) / maxPages)
        }

        PdfComparisonReport(
            fileAName = fileA.name,
            fileBName = fileB.name,
            pagesA = pagesA,
            pagesB = pagesB,
            metadataDifferences = metaDiffs,
            pageDiffs = pageDiffs,
            totalAddedLines = totalAdded,
            totalRemovedLines = totalRemoved,
            totalChangedLines = totalChanged,
            averageVisualDiffPercent = visualSum / maxPages
        )
    }

    private fun readPagesAndInfo(file: File, password: String): Triple<Int, List<String>, Map<String, String>> {
        PDDocument.load(file, password).use { doc ->
            val stripper = PDFTextStripper().apply { sortByPosition = true }
            val texts = (0 until doc.numberOfPages).map { idx ->
                stripper.startPage = idx + 1
                stripper.endPage = idx + 1
                runCatching { stripper.getText(doc) }.getOrDefault("")
            }
            val info = mapOf(
                "Title" to (doc.documentInformation.title ?: ""),
                "Author" to (doc.documentInformation.author ?: "")
            )
            return Triple(doc.numberOfPages, texts, info)
        }
    }

    private fun computeLineDiff(
        a: List<String>,
        b: List<String>
    ): Triple<List<String>, List<String>, List<Pair<String, String>>> {
        val setA = a.toSet()
        val setB = b.toSet()
        val onlyA = a.filter { it !in setB }.toMutableList()
        val onlyB = b.filter { it !in setA }.toMutableList()
        val changed = mutableListOf<Pair<String, String>>()

        // Pair lines with high token overlap as "changed" rather than raw remove+add
        val matchedB = mutableSetOf<Int>()
        val remIter = onlyA.iterator()
        while (remIter.hasNext()) {
            val lineA = remIter.next()
            val wordsA = lineA.lowercase().split(" ").filter { it.length > 2 }.toSet()
            var bestIdx = -1
            var bestScore = 0.42f
            onlyB.forEachIndexed { idx, lineB ->
                if (idx in matchedB) return@forEachIndexed
                val wordsB = lineB.lowercase().split(" ").filter { it.length > 2 }.toSet()
                val union = (wordsA + wordsB).size.coerceAtLeast(1)
                val score = (wordsA intersect wordsB).size.toFloat() / union
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = idx
                }
            }
            if (bestIdx >= 0) {
                changed.add(lineA to onlyB[bestIdx])
                matchedB.add(bestIdx)
                remIter.remove()
            }
        }
        val finalAdded = onlyB.filterIndexed { idx, _ -> idx !in matchedB }
        return Triple(finalAdded, onlyA, changed)
    }

    private fun computeVisualDiffPercent(a: Bitmap?, b: Bitmap?): Float {
        if (a == null && b == null) return 0f
        if (a == null || b == null) return 100f
        val w = min(a.width, b.width).coerceAtMost(240)
        val h = min(a.height, b.height).coerceAtMost(340)
        if (w <= 0 || h <= 0) return 0f
        val pxA = IntArray(w * h)
        val pxB = IntArray(w * h)
        a.getPixels(pxA, 0, w, 0, 0, w, h)
        b.getPixels(pxB, 0, w, 0, 0, w, h)
        var diffCount = 0
        for (i in pxA.indices) {
            val dr = abs(Color.red(pxA[i]) - Color.red(pxB[i]))
            val dg = abs(Color.green(pxA[i]) - Color.green(pxB[i]))
            val db = abs(Color.blue(pxA[i]) - Color.blue(pxB[i]))
            if (dr + dg + db > 42) diffCount++
        }
        return (diffCount.toFloat() / pxA.size) * 100f
    }

    // =========================================================================
    // TOOLS 36, 37, 38: PROFESSIONAL INVOICE, RECEIPT & QUOTE PDF ENGINE
    // =========================================================================
    suspend fun generateBusinessDocumentPdf(
        data: BusinessDocumentData,
        outputFile: File
    ): File = withContext(Dispatchers.IO) {
        val rect = PDRectangle.A4
        val margin = 44f
        val contentW = rect.width - margin * 2f

        val (primaryR, primaryG, primaryB) = when (data.template) {
            BusinessTemplateStyle.EXECUTIVE_SLATE -> Triple(0.14f, 0.23f, 0.33f)
            BusinessTemplateStyle.EDITORIAL_MINIMAL -> Triple(0.78f, 0.20f, 0.15f)
            BusinessTemplateStyle.CLASSIC_LEDGER -> Triple(0.13f, 0.16f, 0.19f)
        }

        PDDocument().use { doc ->
            doc.documentInformation.title = "${data.docType.title} ${data.documentNumber}"
            doc.documentInformation.author = data.businessName.ifBlank { "PDF Master" }
            doc.documentInformation.creator = "PDF Master Business Suite"

            val page = PDPage(rect)
            doc.addPage(page)

            PDPageContentStream(doc, page).use { cs ->
                // Header Styling per template
                when (data.template) {
                    BusinessTemplateStyle.EXECUTIVE_SLATE -> {
                        cs.setNonStrokingColor(primaryR, primaryG, primaryB)
                        cs.addRect(0f, rect.height - 112f, rect.width, 112f)
                        cs.fill()
                    }
                    BusinessTemplateStyle.EDITORIAL_MINIMAL -> {
                        cs.setNonStrokingColor(primaryR, primaryG, primaryB)
                        cs.addRect(0f, rect.height - 10f, rect.width, 10f)
                        cs.fill()
                    }
                    BusinessTemplateStyle.CLASSIC_LEDGER -> {
                        cs.setStrokingColor(primaryR, primaryG, primaryB)
                        cs.setLineWidth(2.2f)
                        cs.moveTo(margin, rect.height - 106f)
                        cs.lineTo(rect.width - margin, rect.height - 106f)
                        cs.stroke()
                        cs.setLineWidth(0.8f)
                        cs.moveTo(margin, rect.height - 110f)
                        cs.lineTo(rect.width - margin, rect.height - 110f)
                        cs.stroke()
                    }
                }

                val isDarkHeader = data.template == BusinessTemplateStyle.EXECUTIVE_SLATE
                val headerTextR = if (isDarkHeader) 1f else primaryR
                val headerTextG = if (isDarkHeader) 1f else primaryG
                val headerTextB = if (isDarkHeader) 1f else primaryB

                // Optional Logo
                var titleLeftX = margin
                data.logoPath?.takeIf { File(it).exists() }?.let { lp ->
                    val bmp = BitmapFactory.decodeFile(lp)
                    if (bmp != null) {
                        val h = 48f
                        val w = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1) * h).coerceAtMost(110f)
                        val pdLogo = LosslessFactory.createFromImage(doc, bmp)
                        bmp.recycle()
                        cs.drawImage(pdLogo, margin, rect.height - 82f, w, h)
                        titleLeftX = margin + w + 14f
                    }
                }

                // Business Name + Doc Type Title
                cs.setNonStrokingColor(headerTextR, headerTextG, headerTextB)
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 20f)
                cs.newLineAtOffset(titleLeftX, rect.height - 52f)
                cs.showText(PdfValidationAndIo.sanitizeWinAnsi(data.businessName.ifBlank { "Your Business" }))
                cs.endText()

                val docLabel = data.docType.title.uppercase()
                val labelW = PDType1Font.HELVETICA_BOLD.getStringWidth(docLabel) / 1000f * 22f
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 22f)
                cs.newLineAtOffset(rect.width - margin - labelW, rect.height - 52f)
                cs.showText(docLabel)
                cs.endText()

                cs.setNonStrokingColor(if (isDarkHeader) 0.88f else 0.35f, if (isDarkHeader) 0.90f else 0.38f, if (isDarkHeader) 0.93f else 0.42f)
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 10f)
                cs.newLineAtOffset(titleLeftX, rect.height - 70f)
                cs.showText(PdfValidationAndIo.sanitizeWinAnsi(listOf(data.businessEmail, data.businessPhone).filter { it.isNotBlank() }.joinToString("  |  ")))
                cs.endText()

                val numText = "# ${data.documentNumber}"
                val numW = PDType1Font.HELVETICA_BOLD.getStringWidth(numText) / 1000f * 11f
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                cs.newLineAtOffset(rect.width - margin - numW, rect.height - 72f)
                cs.showText(PdfValidationAndIo.sanitizeWinAnsi(numText))
                cs.endText()

                // Two-column From / Bill-To + Metadata grid
                var y = rect.height - 138f
                cs.setNonStrokingColor(0.45f, 0.48f, 0.52f)
                drawSmallLabel(cs, margin, y, "FROM")
                drawSmallLabel(cs, margin + 215f, y, if (data.docType == BusinessDocType.RECEIPT) "RECEIVED FROM" else "BILL TO")
                drawSmallLabel(cs, margin + 405f, y, "DETAILS")
                y -= 15f

                cs.setNonStrokingColor(0.10f, 0.12f, 0.15f)
                val fromLines = listOfNotNull(
                    data.businessAddress.takeIf { it.isNotBlank() },
                    data.businessTaxId.takeIf { it.isNotBlank() }?.let { "Tax ID: $it" }
                )
                val toLines = listOfNotNull(
                    data.customerName.ifBlank { "Client Name" },
                    data.customerAddress.takeIf { it.isNotBlank() },
                    data.customerEmail.takeIf { it.isNotBlank() },
                    data.customerPhone.takeIf { it.isNotBlank() }
                )
                val detailLines = buildList {
                    add("Date: ${data.issueDate}")
                    when (data.docType) {
                        BusinessDocType.INVOICE -> if (data.secondaryDate.isNotBlank()) add("Due: ${data.secondaryDate}")
                        BusinessDocType.QUOTE -> if (data.secondaryDate.isNotBlank()) add("Valid Until: ${data.secondaryDate}")
                        BusinessDocType.RECEIPT -> add("Method: ${data.paymentMethod}")
                    }
                    add("Currency: ${data.currencyCode}")
                }

                val maxBlock = maxOf(fromLines.size, toLines.size, detailLines.size).coerceAtLeast(2)
                for (i in 0 until maxBlock) {
                    fromLines.getOrNull(i)?.let { drawBodyLine(cs, margin, y - i * 14f, it.take(32), false) }
                    toLines.getOrNull(i)?.let { drawBodyLine(cs, margin + 215f, y - i * 14f, it.take(30), i == 0) }
                    detailLines.getOrNull(i)?.let { drawBodyLine(cs, margin + 405f, y - i * 14f, it.take(26), false) }
                }

                y -= (maxBlock * 14f + 22f)

                // Line Items Table Header
                val colDescX = margin + 8f
                val colQtyX = margin + contentW * 0.56f
                val colPriceX = margin + contentW * 0.70f
                val colTotalX = margin + contentW * 0.85f

                cs.setNonStrokingColor(primaryR, primaryG, primaryB)
                cs.addRect(margin, y - 22f, contentW, 24f)
                cs.fill()
                cs.setNonStrokingColor(1f, 1f, 1f)
                drawTableText(cs, colDescX, y - 14f, "DESCRIPTION", true)
                drawTableText(cs, colQtyX, y - 14f, "QTY", true)
                drawTableText(cs, colPriceX, y - 14f, "UNIT PRICE", true)
                drawTableText(cs, colTotalX, y - 14f, "AMOUNT", true)
                y -= 24f

                // Line Items Rows
                data.items.forEachIndexed { idx, item ->
                    val rowH = 24f
                    if (idx % 2 == 1) {
                        cs.setNonStrokingColor(0.965f, 0.96f, 0.95f)
                        cs.addRect(margin, y - rowH, contentW, rowH)
                        cs.fill()
                    }
                    cs.setNonStrokingColor(0.10f, 0.12f, 0.15f)
                    drawTableText(cs, colDescX, y - 16f, item.description.ifBlank { "Item ${idx + 1}" }.take(46), false)
                    drawTableText(cs, colQtyX, y - 16f, item.quantity, false)
                    drawTableText(cs, colPriceX, y - 16f, "${data.currencySymbol}${item.unitPrice}", false)
                    drawTableText(cs, colTotalX, y - 16f, data.formatMoney(item.lineTotal()), true)
                    cs.setStrokingColor(0.88f, 0.86f, 0.82f)
                    cs.setLineWidth(0.5f)
                    cs.moveTo(margin, y - rowH)
                    cs.lineTo(margin + contentW, y - rowH)
                    cs.stroke()
                    y -= rowH
                }

                y -= 18f

                // Accurate Totals Summary Box on right
                val sumLabelX = margin + contentW * 0.58f
                val sumValX = margin + contentW * 0.84f
                fun drawSummaryRow(label: String, value: String, bold: Boolean = false) {
                    cs.setNonStrokingColor(if (bold) primaryR else 0.25f, if (bold) primaryG else 0.28f, if (bold) primaryB else 0.32f)
                    drawTableText(cs, sumLabelX, y, label, bold)
                    drawTableText(cs, sumValX, y, value, bold)
                    y -= 17f
                }

                drawSummaryRow("Subtotal", data.formatMoney(data.subtotal()))
                if (data.discountAmount() > java.math.BigDecimal.ZERO) {
                    drawSummaryRow("Discount (${data.discountPercent}%)", "-${data.formatMoney(data.discountAmount())}")
                }
                if (data.taxAmount() > java.math.BigDecimal.ZERO) {
                    drawSummaryRow("Tax (${data.taxPercent}%)", data.formatMoney(data.taxAmount()))
                }
                cs.setStrokingColor(primaryR, primaryG, primaryB)
                cs.setLineWidth(1.2f)
                cs.moveTo(sumLabelX, y + 10f)
                cs.lineTo(margin + contentW, y + 10f)
                cs.stroke()
                y -= 4f
                drawSummaryRow(
                    if (data.docType == BusinessDocType.RECEIPT) "TOTAL PAID" else "GRAND TOTAL",
                    data.formatMoney(if (data.docType == BusinessDocType.RECEIPT) data.effectiveAmountPaid() else data.grandTotal()),
                    bold = true
                )

                // Payment Details, Notes & Terms
                y -= 14f
                if (data.paymentDetails.isNotBlank()) {
                    drawSmallLabel(cs, margin, y, "PAYMENT DETAILS")
                    y -= 14f
                    cs.setNonStrokingColor(0.15f, 0.17f, 0.20f)
                    for (line in PdfPageEngine.wrapTextLine(PdfValidationAndIo.sanitizeWinAnsi(data.paymentDetails), PDType1Font.HELVETICA, 9.5f, contentW)) {
                        drawBodyLine(cs, margin, y, line, false)
                        y -= 13f
                    }
                    y -= 8f
                }
                if (data.notes.isNotBlank()) {
                    drawSmallLabel(cs, margin, y, "NOTES")
                    y -= 14f
                    cs.setNonStrokingColor(0.15f, 0.17f, 0.20f)
                    for (line in PdfPageEngine.wrapTextLine(PdfValidationAndIo.sanitizeWinAnsi(data.notes), PDType1Font.HELVETICA, 9.5f, contentW)) {
                        drawBodyLine(cs, margin, y, line, false)
                        y -= 13f
                    }
                    y -= 8f
                }
                if (data.terms.isNotBlank()) {
                    drawSmallLabel(cs, margin, y, "TERMS & CONDITIONS")
                    y -= 14f
                    cs.setNonStrokingColor(0.28f, 0.30f, 0.34f)
                    for (line in PdfPageEngine.wrapTextLine(PdfValidationAndIo.sanitizeWinAnsi(data.terms), PDType1Font.HELVETICA, 9f, contentW)) {
                        drawBodyLine(cs, margin, y, line, false)
                        y -= 12f
                    }
                }

                // Receipt Acknowledgement Signature
                if (data.signaturePath != null && File(data.signaturePath).exists()) {
                    val sigBmp = BitmapFactory.decodeFile(data.signaturePath)
                    if (sigBmp != null) {
                        val pdSig = LosslessFactory.createFromImage(doc, sigBmp)
                        sigBmp.recycle()
                        cs.drawImage(pdSig, margin, 74f, 130f, 44f)
                        cs.setStrokingColor(0.55f, 0.58f, 0.62f)
                        cs.setLineWidth(0.7f)
                        cs.moveTo(margin, 72f)
                        cs.lineTo(margin + 150f, 72f)
                        cs.stroke()
                        drawBodyLine(cs, margin, 60f, data.signedByName.ifBlank { "Authorized Signature" }, false)
                    }
                }

                // Subtle footer
                cs.setNonStrokingColor(0.55f, 0.58f, 0.62f)
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 8f)
                cs.newLineAtOffset(margin, 26f)
                cs.showText("Generated locally offline with PDF Master")
                cs.endText()
            }

            PdfValidationAndIo.saveAndValidate(doc, outputFile)
        }
        outputFile
    }

    private fun drawSmallLabel(cs: PDPageContentStream, x: Float, y: Float, text: String) {
        cs.setNonStrokingColor(0.45f, 0.48f, 0.52f)
        cs.beginText()
        cs.setFont(PDType1Font.HELVETICA_BOLD, 8.5f)
        cs.newLineAtOffset(x, y)
        cs.showText(PdfValidationAndIo.sanitizeWinAnsi(text))
        cs.endText()
    }

    private fun drawBodyLine(cs: PDPageContentStream, x: Float, y: Float, text: String, bold: Boolean) {
        cs.beginText()
        cs.setFont(if (bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, 10f)
        cs.newLineAtOffset(x, y)
        cs.showText(PdfValidationAndIo.sanitizeWinAnsi(text))
        cs.endText()
    }

    private fun drawTableText(cs: PDPageContentStream, x: Float, y: Float, text: String, bold: Boolean) {
        cs.beginText()
        cs.setFont(if (bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, 9.5f)
        cs.newLineAtOffset(x, y)
        cs.showText(PdfValidationAndIo.sanitizeWinAnsi(text))
        cs.endText()
    }

    // ---- XML / ZIP Helpers ----
    private fun isZipFile(file: File): Boolean {
        return try {
            FileInputStream(file).use { fis ->
                val sig = ByteArray(2)
                fis.read(sig) == 2 && sig[0] == 0x50.toByte() && sig[1] == 0x4B.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun readZipEntries(file: File): Map<String, ByteArray> {
        val map = linkedMapOf<String, ByteArray>()
        ZipInputStream(FileInputStream(file)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    map[entry.name] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return map
    }

    private fun parseRelationships(xmlBytes: ByteArray): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && parser.name?.endsWith("Relationship") == true) {
                val id = parser.getAttributeValue(null, "Id")
                val target = parser.getAttributeValue(null, "Target")
                if (id != null && target != null) map[id] = target
            }
            ev = parser.next()
        }
        return map
    }

    private fun extractPlainTextFromXml(xmlBytes: ByteArray): String {
        val sb = StringBuilder()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.TEXT) sb.append(parser.text ?: "")
            ev = parser.next()
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    private fun extractSlideParagraphs(xmlBytes: ByteArray): List<String> {
        val list = mutableListOf<String>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
        var current = StringBuilder()
        var inP = false
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.substringAfter(":") ?: ""
            when (ev) {
                XmlPullParser.START_TAG -> if (tag == "p") {
                    inP = true
                    current = StringBuilder()
                }
                XmlPullParser.TEXT -> if (inP) current.append(parser.text ?: "")
                XmlPullParser.END_TAG -> if (tag == "p" && inP) {
                    val t = current.toString().trim()
                    if (t.isNotEmpty()) list.add(t)
                    inP = false
                }
            }
            ev = parser.next()
        }
        return list
    }

    private fun extractReadableTextFromBinaryDoc(file: File): String {
        val bytes = file.readBytes()
        val sb = StringBuilder()
        val run = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 32..126 || c == 10 || c == 13) {
                run.append(c.toChar())
            } else {
                if (run.length >= 6) sb.append(run).append('\n')
                run.clear()
            }
        }
        if (run.length >= 6) sb.append(run)
        return sb.toString().lines().map { it.trim() }.filter { it.length >= 4 }.distinct().take(400).joinToString("\n")
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
