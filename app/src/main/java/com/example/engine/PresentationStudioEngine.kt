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
import com.example.domain.model.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Native offline Presentation Engine for Forge Studio 2.1.
 * Reads & writes real OOXML .pptx packages while preserving untouched masters, layouts,
 * themes, and embedded parts; renders proportional slide Bitmaps for interactive canvas &
 * Output Review previews; exports valid PPTX, multi-page PDF decks, and per-slide PNG images.
 */
class PresentationStudioEngine(private val context: Context) {

    private val mediaCacheDir: File
        get() = File(context.filesDir, "slide_media").apply { mkdirs() }

    private fun secureXmlBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    }.newDocumentBuilder()

    // =========================================================================
    // IMPORT PPTX
    // =========================================================================

    suspend fun loadPresentation(file: File): Result<PresentationDeck> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.exists() && file.isFile) { "Presentation file does not exist: ${file.name}" }
            require(file.extension.equals("pptx", ignoreCase = true)) {
                "Unsupported presentation editing format '.${file.extension}'. Only OOXML .pptx files are editable."
            }

            val unsupported = mutableSetOf<String>()
            val preserved = mutableListOf<String>()
            val slides = mutableListOf<SlideModel>()
            var aspect = SlideAspectRatio.WIDESCREEN_16_9
            var slideCx = aspect.emuWidth
            var slideCy = aspect.emuHeight

            ZipFile(file).use { zip ->
                val presEntry = zip.getEntry("ppt/presentation.xml")
                    ?: error("Invalid PPTX archive: missing ppt/presentation.xml")

                val allNames = zip.entries().toList().map { it.name }
                allNames.forEach { name ->
                    if (!name.endsWith("/") &&
                        name != "[Content_Types].xml" &&
                        name != "ppt/presentation.xml" &&
                        name != "ppt/_rels/presentation.xml.rels" &&
                        !name.matches(Regex("ppt/slides/slide\\d+\\.xml")) &&
                        !name.matches(Regex("ppt/slides/_rels/slide\\d+\\.xml\\.rels")) &&
                        !name.matches(Regex("ppt/notesSlides/notesSlide\\d+\\.xml"))
                    ) {
                        preserved += name
                    }
                    when {
                        name.startsWith("ppt/diagrams/") -> unsupported += "SmartArt diagrams (preserved in package)"
                        name.startsWith("ppt/charts/") -> unsupported += "Embedded PowerPoint charts (preserved in package)"
                        name.startsWith("ppt/embeddings/") -> unsupported += "Embedded OLE objects (preserved in package)"
                    }
                }

                val presDoc = secureXmlBuilder().parse(zip.getInputStream(presEntry))
                val sldSz = presDoc.getElementsByTagNameNS("*", "sldSz").item(0) as? Element
                if (sldSz != null) {
                    val cx = sldSz.getAttribute("cx").toLongOrNull() ?: slideCx
                    val cy = sldSz.getAttribute("cy").toLongOrNull() ?: slideCy
                    if (cx > 0 && cy > 0) {
                        slideCx = cx
                        slideCy = cy
                        aspect = if (cx.toFloat() / cy.toFloat() < 1.5f) SlideAspectRatio.STANDARD_4_3 else SlideAspectRatio.WIDESCREEN_16_9
                    }
                }

                // Read presentation.xml.rels
                val presRels = mutableMapOf<String, String>()
                zip.getEntry("ppt/_rels/presentation.xml.rels")?.let { relsEntry ->
                    val relDoc = secureXmlBuilder().parse(zip.getInputStream(relsEntry))
                    val nodes = relDoc.getElementsByTagNameNS("*", "Relationship")
                    for (i in 0 until nodes.length) {
                        val el = nodes.item(i) as? Element ?: continue
                        val id = el.getAttribute("Id")
                        val target = el.getAttribute("Target")
                        if (id.isNotBlank()) presRels[id] = target
                    }
                }

                // Ordered slide list from p:sldIdLst
                val orderedSlidePaths = mutableListOf<String>()
                val sldIdNodes = presDoc.getElementsByTagNameNS("*", "sldId")
                for (i in 0 until sldIdNodes.length) {
                    val el = sldIdNodes.item(i) as? Element ?: continue
                    val rId = el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                        .ifBlank { el.getAttribute("r:id") }
                    val target = presRels[rId]?.removePrefix("/")
                    if (!target.isNullOrBlank()) {
                        orderedSlidePaths += if (target.startsWith("ppt/")) target else "ppt/$target"
                    }
                }
                if (orderedSlidePaths.isEmpty()) {
                    allNames.filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                        .sortedBy { it.substringAfter("slide").substringBefore(".xml").toIntOrNull() ?: 999 }
                        .forEach { orderedSlidePaths += it }
                }

                orderedSlidePaths.forEachIndexed { slideIdx, slidePath ->
                    val entry = zip.getEntry(slidePath) ?: return@forEachIndexed
                    val slideXml = secureXmlBuilder().parse(zip.getInputStream(entry))

                    var slideTransition = SlideTransitionKind.NONE
                    val transNodes = slideXml.getElementsByTagNameNS("*", "transition")
                    if (transNodes.length > 0) {
                        val trEl = transNodes.item(0) as? Element
                        slideTransition = when {
                            trEl?.getElementsByTagNameNS("*", "fade")?.length ?: 0 > 0 -> SlideTransitionKind.FADE
                            trEl?.getElementsByTagNameNS("*", "push")?.length ?: 0 > 0 -> SlideTransitionKind.PUSH
                            trEl?.getElementsByTagNameNS("*", "wipe")?.length ?: 0 > 0 -> SlideTransitionKind.WIPE
                            trEl?.getElementsByTagNameNS("*", "split")?.length ?: 0 > 0 -> SlideTransitionKind.SPLIT
                            else -> {
                                unsupported += "Complex slide transitions"
                                SlideTransitionKind.NONE
                            }
                        }
                    }
                    if (slideXml.getElementsByTagNameNS("*", "timing").length > 0) {
                        unsupported += "Slide animations"
                    }

                    // Slide rels (images & notes)
                    val slideFileName = slidePath.substringAfterLast('/')
                    val slideRelsPath = "ppt/slides/_rels/$slideFileName.rels"
                    val slideRels = mutableMapOf<String, Pair<String, String>>()
                    zip.getEntry(slideRelsPath)?.let { srEntry ->
                        runCatching {
                            val srDoc = secureXmlBuilder().parse(zip.getInputStream(srEntry))
                            val nodes = srDoc.getElementsByTagNameNS("*", "Relationship")
                            for (i in 0 until nodes.length) {
                                val el = nodes.item(i) as? Element ?: continue
                                slideRels[el.getAttribute("Id")] = el.getAttribute("Type") to el.getAttribute("Target")
                            }
                        }
                    }

                    // Background fill color
                    var bgColor = 0xFFFFFFFFL
                    val bgNodes = slideXml.getElementsByTagNameNS("*", "bg")
                    if (bgNodes.length > 0) {
                        val bgEl = bgNodes.item(0) as? Element
                        val srgb = bgEl?.getElementsByTagNameNS("*", "srgbClr")?.item(0) as? Element
                        srgb?.getAttribute("val")?.let { hex ->
                            if (hex.matches(Regex("^[0-9A-Fa-f]{6}$"))) {
                                bgColor = 0xFF000000L or hex.toLong(16)
                            }
                        }
                    }

                    val elements = mutableListOf<SlideElement>()

                    // Parse shapes & text boxes (p:sp)
                    val spNodes = slideXml.getElementsByTagNameNS("*", "sp")
                    for (i in 0 until spNodes.length) {
                        val sp = spNodes.item(i) as? Element ?: continue
                        val bounds = extractNormalizedBounds(sp, slideCx, slideCy, fallbackIndex = i)
                        val text = extractParagraphText(sp)
                        val prst = (sp.getElementsByTagNameNS("*", "prstGeom").item(0) as? Element)?.getAttribute("prst").orEmpty()
                        val spPr = sp.getElementsByTagNameNS("*", "spPr").item(0) as? Element
                        val solidFillHex = spPr?.let { findDirectSolidFillHex(it) }
                        val fillColor = solidFillHex?.let { 0xFF000000L or it.toLong(16) }

                        if (text.isNotBlank()) {
                            var fontSizePt = 20f
                            var bold = false
                            var italic = false
                            var textColor = if (isDarkColor(bgColor)) 0xFFFFFFFFL else 0xFF0F172AL
                            val rPr = sp.getElementsByTagNameNS("*", "rPr").item(0) as? Element
                            if (rPr != null) {
                                rPr.getAttribute("sz").toFloatOrNull()?.let { hundredths ->
                                    if (hundredths >= 600f) fontSizePt = (hundredths / 100f).coerceIn(10f, 54f)
                                }
                                if (rPr.getAttribute("b") == "1") bold = true
                                if (rPr.getAttribute("i") == "1") italic = true
                                findDirectSolidFillHex(rPr)?.let { hex ->
                                    textColor = 0xFF000000L or hex.toLong(16)
                                }
                            }
                            if (fillColor != null && prst in setOf("roundRect", "ellipse")) {
                                elements += SlideElement.Shape(
                                    x = bounds.x, y = bounds.y, width = bounds.w, height = bounds.h,
                                    kind = if (prst == "ellipse") SlideShapeKind.OVAL else SlideShapeKind.ROUNDED_RECT,
                                    fillColorArgb = fillColor,
                                    strokeColorArgb = fillColor,
                                    labelText = text,
                                    labelColorArgb = textColor
                                )
                            } else {
                                elements += SlideElement.TextBox(
                                    x = bounds.x, y = bounds.y, width = bounds.w, height = bounds.h,
                                    text = text,
                                    fontSizePt = fontSizePt,
                                    bold = bold,
                                    italic = italic,
                                    textColorArgb = textColor,
                                    fillColorArgb = fillColor
                                )
                            }
                        } else if (fillColor != null || prst.isNotBlank()) {
                            val kind = when (prst) {
                                "ellipse" -> SlideShapeKind.OVAL
                                "roundRect" -> SlideShapeKind.ROUNDED_RECT
                                "line" -> SlideShapeKind.LINE
                                else -> SlideShapeKind.RECTANGLE
                            }
                            elements += SlideElement.Shape(
                                x = bounds.x, y = bounds.y, width = bounds.w, height = bounds.h,
                                kind = kind,
                                fillColorArgb = fillColor ?: 0xFF2563EBL,
                                strokeColorArgb = fillColor ?: 0xFF1E40AFL
                            )
                        }
                    }

                    // Parse embedded images (p:pic)
                    val picNodes = slideXml.getElementsByTagNameNS("*", "pic")
                    for (i in 0 until picNodes.length) {
                        val pic = picNodes.item(i) as? Element ?: continue
                        val bounds = extractNormalizedBounds(pic, slideCx, slideCy, fallbackIndex = i)
                        val blip = pic.getElementsByTagNameNS("*", "blip").item(0) as? Element ?: continue
                        val embedId = blip.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "embed")
                            .ifBlank { blip.getAttribute("r:embed") }
                        val target = slideRels[embedId]?.second ?: continue
                        val zipPath = resolvePptTarget(target)
                        val mediaEntry = zip.getEntry(zipPath) ?: continue
                        val ext = zipPath.substringAfterLast('.', "png").lowercase()
                        val outImg = File(mediaCacheDir, "pptx_img_${UUID.randomUUID().toString().take(8)}.$ext")
                        zip.getInputStream(mediaEntry).use { input ->
                            FileOutputStream(outImg).use { output -> input.copyTo(output) }
                        }
                        val cNvPr = pic.getElementsByTagNameNS("*", "cNvPr").item(0) as? Element
                        val altText = cNvPr?.getAttribute("descr").orEmpty()
                        val srcRect = pic.getElementsByTagNameNS("*", "srcRect").item(0) as? Element
                        val cropL = ((srcRect?.getAttribute("l")?.toFloatOrNull() ?: 0f) / 100000f).coerceIn(0f, 0.45f)
                        val cropT = ((srcRect?.getAttribute("t")?.toFloatOrNull() ?: 0f) / 100000f).coerceIn(0f, 0.45f)
                        val cropR = ((srcRect?.getAttribute("r")?.toFloatOrNull() ?: 0f) / 100000f).coerceIn(0f, 0.45f)
                        val cropB = ((srcRect?.getAttribute("b")?.toFloatOrNull() ?: 0f) / 100000f).coerceIn(0f, 0.45f)
                        elements += SlideElement.Image(
                            x = bounds.x, y = bounds.y, width = bounds.w, height = bounds.h,
                            localFilePath = outImg.absolutePath,
                            altText = altText,
                            cropLeftFraction = cropL,
                            cropTopFraction = cropT,
                            cropRightFraction = cropR,
                            cropBottomFraction = cropB
                        )
                    }

                    // Parse speaker notes if linked
                    var speakerNotes = ""
                    val notesTarget = slideRels.values.firstOrNull { it.first.contains("notesSlide") }?.second
                        ?: "../notesSlides/notesSlide${slideIdx + 1}.xml"
                    val notesZipPath = resolvePptTarget(notesTarget)
                    zip.getEntry(notesZipPath)?.let { nEntry ->
                        runCatching {
                            val nDoc = secureXmlBuilder().parse(zip.getInputStream(nEntry))
                            speakerNotes = extractParagraphText(nDoc.documentElement)
                        }
                    }

                    slides += SlideModel(
                        layoutPreset = SlideLayoutPreset.BLANK,
                        backgroundColorArgb = bgColor,
                        elements = elements,
                        speakerNotes = speakerNotes,
                        transition = slideTransition
                    )
                }
            }

            PresentationDeck(
                title = file.nameWithoutExtension,
                sourceFilePath = file.absolutePath,
                formatExtension = "pptx",
                aspectRatio = aspect,
                slides = slides.ifEmpty { listOf(SlideModel.fromPreset(SlideLayoutPreset.TITLE, 1)) },
                preservedZipEntryNames = preserved,
                unsupportedElements = unsupported.toList()
            )
        }
    }

    // =========================================================================
    // EXPORT PPTX (WITH PACKAGE PRESERVATION)
    // =========================================================================

    suspend fun exportToPptx(deck: PresentationDeck, outFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.mkdirs()
            val cx = deck.aspectRatio.emuWidth
            val cy = deck.aspectRatio.emuHeight
            val mediaFiles = mutableListOf<Pair<String, ByteArray>>()
            val slideXmlEntries = mutableListOf<Pair<String, String>>()
            val slideRelEntries = mutableListOf<Pair<String, String>>()
            val notesXmlEntries = mutableListOf<Pair<String, String>>()
            var mediaCounter = 1

            deck.slides.forEachIndexed { idx, slide ->
                val slideNum = idx + 1
                val rels = mutableListOf<Triple<String, String, String>>()
                var nextRel = 2
                var shapeId = 2

                val spTreeContent = buildString {
                    slide.elements.forEach { elem ->
                        val offX = (elem.x.coerceIn(0f, 0.95f) * cx).toLong()
                        val offY = (elem.y.coerceIn(0f, 0.95f) * cy).toLong()
                        val extX = (elem.width.coerceIn(0.04f, 1f) * cx).toLong()
                        val extY = (elem.height.coerceIn(0.02f, 1f) * cy).toLong()
                        val curId = shapeId++

                        when (elem) {
                            is SlideElement.TextBox -> {
                                val fillXml = elem.fillColorArgb?.let {
                                    """<a:solidFill><a:srgbClr val="${argbToHex6(it)}"/></a:solidFill>"""
                                } ?: "<a:noFill/>"
                                val szHundredths = (elem.fontSizePt * 100f).toInt().coerceIn(800, 7200)
                                val bAttr = if (elem.bold) """ b="1"""" else ""
                                val iAttr = if (elem.italic) """ i="1"""" else ""
                                val algn = when (elem.align) {
                                    DocAlignment.CENTER -> "ctr"
                                    DocAlignment.RIGHT -> "r"
                                    DocAlignment.JUSTIFY -> "just"
                                    DocAlignment.LEFT -> "l"
                                }
                                append("""<p:sp><p:nvSpPr><p:cNvPr id="$curId" name="TextBox $curId"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>""")
                                append("""<p:spPr><a:xfrm><a:off x="$offX" y="$offY"/><a:ext cx="$extX" cy="$extY"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom>$fillXml</p:spPr>""")
                                append("""<p:txBody><a:bodyPr wrap="square"/><a:lstStyle/>""")
                                elem.text.split("\n").forEach { line ->
                                    append("""<a:p><a:pPr algn="$algn"/><a:r><a:rPr lang="en-US" sz="$szHundredths"$bAttr$iAttr><a:solidFill><a:srgbClr val="${argbToHex6(elem.textColorArgb)}"/></a:solidFill></a:rPr><a:t>${xmlEsc(line)}</a:t></a:r></a:p>""")
                                }
                                append("</p:txBody></p:sp>")
                            }

                            is SlideElement.Shape -> {
                                append("""<p:sp><p:nvSpPr><p:cNvPr id="$curId" name="Shape $curId"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>""")
                                append("""<p:spPr><a:xfrm><a:off x="$offX" y="$offY"/><a:ext cx="$extX" cy="$extY"/></a:xfrm>""")
                                append("""<a:prstGeom prst="${elem.kind.ooxmlPrst}"><a:avLst/></a:prstGeom>""")
                                append("""<a:solidFill><a:srgbClr val="${argbToHex6(elem.fillColorArgb)}"/></a:solidFill>""")
                                append("""<a:ln w="${(elem.strokeWidthPt * 12700).toInt()}"><a:solidFill><a:srgbClr val="${argbToHex6(elem.strokeColorArgb)}"/></a:solidFill></a:ln>""")
                                append("</p:spPr>")
                                if (elem.labelText.isNotBlank()) {
                                    append("""<p:txBody><a:bodyPr anchor="ctr"/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr lang="en-US" sz="1600" b="1"><a:solidFill><a:srgbClr val="${argbToHex6(elem.labelColorArgb)}"/></a:solidFill></a:rPr><a:t>${xmlEsc(elem.labelText)}</a:t></a:r></a:p></p:txBody>""")
                                }
                                append("</p:sp>")
                            }

                            is SlideElement.Image -> {
                                val f = File(elem.localFilePath)
                                if (f.exists() && f.length() > 0) {
                                    val ext = f.extension.lowercase().let { if (it == "jpg" || it == "jpeg") "jpeg" else "png" }
                                    val mediaName = "image${mediaCounter++}.$ext"
                                    val rId = "rId${nextRel++}"
                                    mediaFiles += "ppt/media/$mediaName" to f.readBytes()
                                    rels += Triple(rId, "http://schemas.openxmlformats.org/officeDocument/2006/relationships/image", "../media/$mediaName")

                                    val descrAttr = if (elem.altText.isNotBlank()) """ descr="${xmlEsc(elem.altText)}"""" else ""
                                    val hasCrop = elem.cropLeftFraction > 0.001f || elem.cropTopFraction > 0.001f ||
                                        elem.cropRightFraction > 0.001f || elem.cropBottomFraction > 0.001f
                                    val srcRectXml = if (hasCrop) {
                                        val l = (elem.cropLeftFraction.coerceIn(0f, 0.45f) * 100000).toInt()
                                        val t = (elem.cropTopFraction.coerceIn(0f, 0.45f) * 100000).toInt()
                                        val r = (elem.cropRightFraction.coerceIn(0f, 0.45f) * 100000).toInt()
                                        val b = (elem.cropBottomFraction.coerceIn(0f, 0.45f) * 100000).toInt()
                                        """<a:srcRect l="$l" t="$t" r="$r" b="$b"/>"""
                                    } else ""
                                    append("""<p:pic><p:nvPicPr><p:cNvPr id="$curId" name="Picture $curId"$descrAttr/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>""")
                                    append("""<p:blipFill><a:blip r:embed="$rId"/>$srcRectXml<a:stretch><a:fillRect/></a:stretch></p:blipFill>""")
                                    append("""<p:spPr><a:xfrm><a:off x="$offX" y="$offY"/><a:ext cx="$extX" cy="$extY"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>""")
                                }
                            }
                        }
                    }
                }

                val transitionXml = slide.transition.ooxmlTag?.let { tag ->
                    """<p:transition spd="med"><p:$tag/></p:transition>"""
                } ?: ""

                val slideXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:cSld>
<p:bg><p:bgPr><a:solidFill><a:srgbClr val="${argbToHex6(slide.backgroundColorArgb)}"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>
<p:spTree>
<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
$spTreeContent
</p:spTree>
</p:cSld>
$transitionXml
</p:sld>"""
                slideXmlEntries += "ppt/slides/slide$slideNum.xml" to slideXml

                if (slide.speakerNotes.isNotBlank()) {
                    val notesRelId = "rId${nextRel++}"
                    rels += Triple(notesRelId, "http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide", "../notesSlides/notesSlide$slideNum.xml")
                    val notesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:notes xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:cSld><p:spTree>
<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
<p:grpSpPr/>
<p:sp><p:nvSpPr><p:cNvPr id="2" name="Notes"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr/><p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>${xmlEsc(slide.speakerNotes)}</a:t></a:r></a:p></p:txBody></p:sp>
</p:spTree></p:cSld>
</p:notes>"""
                    notesXmlEntries += "ppt/notesSlides/notesSlide$slideNum.xml" to notesXml
                }

                val slideRelsXml = buildString {
                    append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                    append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                    rels.forEach { (id, type, target) ->
                        append("""<Relationship Id="$id" Type="$type" Target="${xmlEsc(target)}"/>""")
                    }
                    append("</Relationships>")
                }
                slideRelEntries += "ppt/slides/_rels/slide$slideNum.xml.rels" to slideRelsXml
            }

            val presentationXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""")
                append("<p:sldIdLst>")
                deck.slides.indices.forEach { idx ->
                    append("""<p:sldId id="${256 + idx}" r:id="rId${idx + 1}"/>""")
                }
                append("</p:sldIdLst>")
                append("""<p:sldSz cx="$cx" cy="$cy"/><p:notesSz cx="6858000" cy="9144000"/>""")
                append("</p:presentation>")
            }

            val presRelsXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                deck.slides.indices.forEach { idx ->
                    append("""<Relationship Id="rId${idx + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide${idx + 1}.xml"/>""")
                }
                append("</Relationships>")
            }

            val rootRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
</Relationships>"""

            val contentTypesXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
                append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
                append("""<Default Extension="xml" ContentType="application/xml"/>""")
                append("""<Default Extension="png" ContentType="image/png"/>""")
                append("""<Default Extension="jpeg" ContentType="image/jpeg"/>""")
                append("""<Default Extension="jpg" ContentType="image/jpeg"/>""")
                append("""<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>""")
                deck.slides.indices.forEach { idx ->
                    append("""<Override PartName="/ppt/slides/slide${idx + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
                }
                notesXmlEntries.forEach { (path, _) ->
                    append("""<Override PartName="/$path" ContentType="application/vnd.openxmlformats-officedocument.presentationml.notesSlide+xml"/>""")
                }
                append("</Types>")
            }

            val sourceZip = deck.sourceFilePath?.let { File(it) }?.takeIf {
                it.exists() && it.extension.equals("pptx", ignoreCase = true)
            }

            val written = mutableSetOf<String>()
            ZipOutputStream(FileOutputStream(outFile)).use { zos ->
                fun writeEntry(name: String, bytes: ByteArray) {
                    if (!written.add(name)) return
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(bytes)
                    zos.closeEntry()
                }

                // Preserve untouched OOXML package entries (masters, layouts, themes, diagrams, etc.)
                if (sourceZip != null) {
                    runCatching {
                        ZipFile(sourceZip).use { zf ->
                            zf.entries().toList().forEach { e ->
                                if (!e.isDirectory &&
                                    e.name != "[Content_Types].xml" &&
                                    e.name != "_rels/.rels" &&
                                    e.name != "ppt/presentation.xml" &&
                                    e.name != "ppt/_rels/presentation.xml.rels" &&
                                    !e.name.matches(Regex("ppt/slides/slide\\d+\\.xml")) &&
                                    !e.name.matches(Regex("ppt/slides/_rels/slide\\d+\\.xml\\.rels")) &&
                                    !e.name.matches(Regex("ppt/notesSlides/notesSlide\\d+\\.xml"))
                                ) {
                                    writeEntry(e.name, zf.getInputStream(e).readBytes())
                                }
                            }
                        }
                    }
                }

                writeEntry("[Content_Types].xml", contentTypesXml.toByteArray(Charsets.UTF_8))
                writeEntry("_rels/.rels", rootRelsXml.toByteArray(Charsets.UTF_8))
                writeEntry("ppt/presentation.xml", presentationXml.toByteArray(Charsets.UTF_8))
                writeEntry("ppt/_rels/presentation.xml.rels", presRelsXml.toByteArray(Charsets.UTF_8))
                slideXmlEntries.forEach { (p, xml) -> writeEntry(p, xml.toByteArray(Charsets.UTF_8)) }
                slideRelEntries.forEach { (p, xml) -> writeEntry(p, xml.toByteArray(Charsets.UTF_8)) }
                notesXmlEntries.forEach { (p, xml) -> writeEntry(p, xml.toByteArray(Charsets.UTF_8)) }
                mediaFiles.forEach { (p, bytes) -> writeEntry(p, bytes) }
            }
            outFile
        }
    }

    // =========================================================================
    // OBJECT MANIPULATION, ALIGNMENT, GROUPING & DECK THEMES (FORGE STUDIO 2.2)
    // =========================================================================

    fun alignElements(slide: SlideModel, selectedIds: Set<String>, mode: SlideAlignMode): SlideModel {
        val targets = slide.elements.filter { it.id in selectedIds }
        if (targets.isEmpty()) return slide
        val margin = 0.05f
        val minX = if (targets.size > 1) targets.minOf { it.x } else margin
        val maxRight = if (targets.size > 1) targets.maxOf { it.x + it.width } else 1f - margin
        val minY = if (targets.size > 1) targets.minOf { it.y } else margin
        val maxBottom = if (targets.size > 1) targets.maxOf { it.y + it.height } else 1f - margin
        val midX = if (targets.size > 1) (minX + maxRight) / 2f else 0.5f
        val midY = if (targets.size > 1) (minY + maxBottom) / 2f else 0.5f

        val next = slide.elements.map { el ->
            if (el.id !in selectedIds) el
            else when (mode) {
                SlideAlignMode.LEFT -> el.withPosition(minX.coerceIn(0f, 1f - el.width), el.y)
                SlideAlignMode.CENTER_H -> el.withPosition((midX - el.width / 2f).coerceIn(0f, 1f - el.width), el.y)
                SlideAlignMode.RIGHT -> el.withPosition((maxRight - el.width).coerceIn(0f, 1f - el.width), el.y)
                SlideAlignMode.TOP -> el.withPosition(el.x, minY.coerceIn(0f, 1f - el.height))
                SlideAlignMode.MIDDLE_V -> el.withPosition(el.x, (midY - el.height / 2f).coerceIn(0f, 1f - el.height))
                SlideAlignMode.BOTTOM -> el.withPosition(el.x, (maxBottom - el.height).coerceIn(0f, 1f - el.height))
            }
        }
        return slide.copy(elements = next)
    }

    fun distributeElements(slide: SlideModel, selectedIds: Set<String>, horizontal: Boolean): SlideModel {
        val targets = slide.elements.filter { it.id in selectedIds }
        if (targets.size < 3) return slide
        val sorted = if (horizontal) targets.sortedBy { it.x } else targets.sortedBy { it.y }
        val positions = mutableMapOf<String, Pair<Float, Float>>()
        if (horizontal) {
            val start = sorted.first().x
            val end = sorted.last().x + sorted.last().width
            val totalW = sorted.sumOf { it.width.toDouble() }.toFloat()
            val gap = ((end - start) - totalW) / (sorted.size - 1)
            var cursor = start
            sorted.forEach { el ->
                positions[el.id] = cursor.coerceIn(0f, (1f - el.width).coerceAtLeast(0f)) to el.y
                cursor += el.width + gap
            }
        } else {
            val start = sorted.first().y
            val end = sorted.last().y + sorted.last().height
            val totalH = sorted.sumOf { it.height.toDouble() }.toFloat()
            val gap = ((end - start) - totalH) / (sorted.size - 1)
            var cursor = start
            sorted.forEach { el ->
                positions[el.id] = el.x to cursor.coerceIn(0f, (1f - el.height).coerceAtLeast(0f))
                cursor += el.height + gap
            }
        }
        return slide.copy(elements = slide.elements.map { el ->
            val pos = positions[el.id] ?: return@map el
            el.withPosition(pos.first, pos.second)
        })
    }

    fun bringForward(slide: SlideModel, elementId: String): SlideModel {
        val idx = slide.elements.indexOfFirst { it.id == elementId }
        if (idx < 0 || idx >= slide.elements.lastIndex) return slide
        val list = slide.elements.toMutableList()
        val item = list.removeAt(idx)
        list.add(idx + 1, item)
        return slide.copy(elements = list)
    }

    fun sendBackward(slide: SlideModel, elementId: String): SlideModel {
        val idx = slide.elements.indexOfFirst { it.id == elementId }
        if (idx <= 0) return slide
        val list = slide.elements.toMutableList()
        val item = list.removeAt(idx)
        list.add(idx - 1, item)
        return slide.copy(elements = list)
    }

    fun bringToFront(slide: SlideModel, elementId: String): SlideModel {
        val idx = slide.elements.indexOfFirst { it.id == elementId }
        if (idx < 0 || idx >= slide.elements.lastIndex) return slide
        val list = slide.elements.toMutableList()
        val item = list.removeAt(idx)
        list.add(item)
        return slide.copy(elements = list)
    }

    fun sendToBack(slide: SlideModel, elementId: String): SlideModel {
        val idx = slide.elements.indexOfFirst { it.id == elementId }
        if (idx <= 0) return slide
        val list = slide.elements.toMutableList()
        val item = list.removeAt(idx)
        list.add(0, item)
        return slide.copy(elements = list)
    }

    fun groupElements(slide: SlideModel, selectedIds: Set<String>): SlideModel {
        if (selectedIds.size < 2) return slide
        val gid = "grp_${UUID.randomUUID().toString().take(8)}"
        return slide.copy(elements = slide.elements.map { if (it.id in selectedIds) it.withGroupId(gid) else it })
    }

    fun ungroupElements(slide: SlideModel, selectedIds: Set<String>): SlideModel {
        val groupIds = slide.elements.filter { it.id in selectedIds }.mapNotNull { it.groupId }.toSet()
        if (groupIds.isEmpty()) return slide
        return slide.copy(elements = slide.elements.map {
            if (it.groupId in groupIds) it.withGroupId(null) else it
        })
    }

    fun duplicateElement(slide: SlideModel, elementId: String): Pair<SlideModel, SlideElement?> {
        val orig = slide.elements.firstOrNull { it.id == elementId } ?: return slide to null
        val nx = (orig.x + 0.03f).coerceAtMost((1f - orig.width).coerceAtLeast(0f))
        val ny = (orig.y + 0.03f).coerceAtMost((1f - orig.height).coerceAtLeast(0f))
        val copy: SlideElement = when (orig) {
            is SlideElement.TextBox -> orig.copy(id = "tb_${UUID.randomUUID().toString().take(8)}", x = nx, y = ny, groupId = null)
            is SlideElement.Shape -> orig.copy(id = "sh_${UUID.randomUUID().toString().take(8)}", x = nx, y = ny, groupId = null)
            is SlideElement.Image -> orig.copy(id = "im_${UUID.randomUUID().toString().take(8)}", x = nx, y = ny, groupId = null)
        }
        return slide.copy(elements = slide.elements + copy) to copy
    }

    fun applyThemeToDeck(deck: PresentationDeck, preset: PresentationThemePreset): PresentationDeck {
        val nextSlides = deck.slides.mapIndexed { idx, slide ->
            val isTitle = slide.layoutPreset == SlideLayoutPreset.TITLE || (idx == 0 && isDarkColor(slide.backgroundColorArgb))
            val bg = if (isTitle) preset.titleBgArgb else preset.contentBgArgb
            val darkBg = isDarkColor(bg)
            val nextElems = slide.elements.map { el ->
                when (el) {
                    is SlideElement.TextBox -> {
                        val isHeading = el.bold && el.fontSizePt >= 24f
                        val txtColor = when {
                            darkBg -> preset.titleTextOnDarkArgb
                            isHeading -> preset.headingTextArgb
                            else -> preset.bodyTextArgb
                        }
                        val nextFill = if (el.fillColorArgb != null) preset.secondarySurfaceArgb else null
                        el.copy(textColorArgb = txtColor, fillColorArgb = nextFill)
                    }
                    is SlideElement.Shape -> {
                        if (el.kind == SlideShapeKind.LINE) {
                            el.copy(fillColorArgb = preset.accentArgb, strokeColorArgb = preset.accentArgb)
                        } else {
                            el.copy(
                                fillColorArgb = preset.accentArgb,
                                strokeColorArgb = preset.accentArgb,
                                labelColorArgb = if (isDarkColor(preset.accentArgb)) 0xFFFFFFFFL else 0xFF0F172AL
                            )
                        }
                    }
                    is SlideElement.Image -> el
                }
            }
            slide.copy(backgroundColorArgb = bg, elements = nextElems)
        }
        return deck.copy(themeId = preset.id, slides = nextSlides)
    }

    // =========================================================================
    // VISUAL SLIDE RENDERER, PDF DECK EXPORT & PNG SLIDE EXPORT
    // =========================================================================

    fun renderSlideBitmap(
        slide: SlideModel,
        aspectRatio: SlideAspectRatio = SlideAspectRatio.WIDESCREEN_16_9,
        widthPx: Int = 1280,
        slideNumber: Int? = null,
        totalSlides: Int? = null,
        masterFooterText: String = ""
    ): Bitmap {
        val heightPx = (widthPx / aspectRatio.ratio).toInt().coerceAtLeast(240)
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(slide.backgroundColorArgb.toInt())

        val scaleFactor = widthPx / 960f

        slide.elements.forEach { elem ->
            val left = elem.x * widthPx
            val top = elem.y * heightPx
            val right = (elem.x + elem.width) * widthPx
            val bottom = (elem.y + elem.height) * heightPx
            val rect = RectF(left, top, right, bottom)

            when (elem) {
                is SlideElement.Shape -> {
                    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = elem.fillColorArgb.toInt()
                        style = Paint.Style.FILL
                    }
                    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = elem.strokeColorArgb.toInt()
                        style = Paint.Style.STROKE
                        strokeWidth = (elem.strokeWidthPt * scaleFactor).coerceAtLeast(1.5f)
                    }
                    when (elem.kind) {
                        SlideShapeKind.RECTANGLE -> {
                            canvas.drawRect(rect, fillPaint)
                            canvas.drawRect(rect, strokePaint)
                        }
                        SlideShapeKind.ROUNDED_RECT -> {
                            val r = 16f * scaleFactor
                            canvas.drawRoundRect(rect, r, r, fillPaint)
                            canvas.drawRoundRect(rect, r, r, strokePaint)
                        }
                        SlideShapeKind.BADGE -> {
                            val r = rect.height() / 2f
                            canvas.drawRoundRect(rect, r, r, fillPaint)
                            canvas.drawRoundRect(rect, r, r, strokePaint)
                        }
                        SlideShapeKind.OVAL -> {
                            canvas.drawOval(rect, fillPaint)
                            canvas.drawOval(rect, strokePaint)
                        }
                        SlideShapeKind.LINE -> {
                            val midY = rect.centerY()
                            canvas.drawLine(rect.left, midY, rect.right, midY, strokePaint.apply { strokeWidth = (3f * scaleFactor).coerceAtLeast(2f) })
                        }
                    }
                    if (elem.labelText.isNotBlank()) {
                        val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = elem.labelColorArgb.toInt()
                            textSize = 16f * scaleFactor
                            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                            textAlign = Paint.Align.CENTER
                        }
                        val ty = rect.centerY() - ((lp.descent() + lp.ascent()) / 2f)
                        canvas.drawText(elem.labelText, rect.centerX(), ty, lp)
                    }
                }

                is SlideElement.Image -> {
                    val imgFile = File(elem.localFilePath)
                    if (imgFile.exists()) {
                        val imgBmp = runCatching { BitmapFactory.decodeFile(imgFile.absolutePath) }.getOrNull()
                        if (imgBmp != null) {
                            val srcL = (imgBmp.width * elem.cropLeftFraction.coerceIn(0f, 0.45f)).toInt()
                            val srcT = (imgBmp.height * elem.cropTopFraction.coerceIn(0f, 0.45f)).toInt()
                            val srcR = (imgBmp.width * (1f - elem.cropRightFraction.coerceIn(0f, 0.45f))).toInt().coerceAtLeast(srcL + 1)
                            val srcB = (imgBmp.height * (1f - elem.cropBottomFraction.coerceIn(0f, 0.45f))).toInt().coerceAtLeast(srcT + 1)
                            canvas.drawBitmap(imgBmp, Rect(srcL, srcT, srcR, srcB), rect, Paint(Paint.FILTER_BITMAP_FLAG))
                            imgBmp.recycle()
                        }
                    }
                }

                is SlideElement.TextBox -> {
                    elem.fillColorArgb?.let { fill ->
                        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill.toInt(); style = Paint.Style.FILL }
                        canvas.drawRoundRect(rect, 10f * scaleFactor, 10f * scaleFactor, bg)
                    }
                    val pad = 10f * scaleFactor
                    val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = elem.textColorArgb.toInt()
                        textSize = (elem.fontSizePt * scaleFactor * 1.15f).coerceAtLeast(12f)
                        val style = when {
                            elem.bold && elem.italic -> Typeface.BOLD_ITALIC
                            elem.bold -> Typeface.BOLD
                            elem.italic -> Typeface.ITALIC
                            else -> Typeface.NORMAL
                        }
                        typeface = Typeface.create(Typeface.SANS_SERIF, style)
                    }
                    val maxW = (rect.width() - pad * 2).coerceAtLeast(30f)
                    val lines = wrapText(elem.text, tp, maxW)
                    var ty = rect.top + pad + tp.textSize
                    val lineH = tp.textSize * 1.28f
                    for (line in lines) {
                        if (ty > rect.bottom) break
                        val lw = tp.measureText(line)
                        val tx = when (elem.align) {
                            DocAlignment.CENTER -> rect.left + pad + ((maxW - lw) / 2f).coerceAtLeast(0f)
                            DocAlignment.RIGHT -> rect.left + pad + (maxW - lw).coerceAtLeast(0f)
                            else -> rect.left + pad
                        }
                        canvas.drawText(line, tx, ty, tp)
                        ty += lineH
                    }
                }
            }
        }

        // Master footer & slide number overlay
        val footerTint = if (isDarkColor(slide.backgroundColorArgb)) Color.argb(180, 226, 232, 240) else Color.argb(180, 71, 85, 105)
        if (masterFooterText.isNotBlank() || slideNumber != null) {
            val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = footerTint
                textSize = 11.5f * scaleFactor
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val baseY = heightPx - 14f * scaleFactor
            if (masterFooterText.isNotBlank()) {
                fp.textAlign = Paint.Align.LEFT
                canvas.drawText(masterFooterText, 24f * scaleFactor, baseY, fp)
            }
            if (slideNumber != null) {
                fp.textAlign = Paint.Align.RIGHT
                val numText = if (totalSlides != null) "$slideNumber / $totalSlides" else "$slideNumber"
                canvas.drawText(numText, widthPx - 24f * scaleFactor, baseY, fp)
            }
        }

        return bmp
    }

    suspend fun exportToPdf(deck: PresentationDeck, outFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.mkdirs()
            val pdfW = if (deck.aspectRatio == SlideAspectRatio.WIDESCREEN_16_9) 960f else 720f
            val pdfH = 540f
            val pageRect = PDRectangle(pdfW, pdfH)

            PDDocument().use { doc ->
                deck.slides.forEachIndexed { idx, slide ->
                    val page = PDPage(pageRect)
                    doc.addPage(page)
                    val bmp = renderSlideBitmap(
                        slide = slide,
                        aspectRatio = deck.aspectRatio,
                        widthPx = 1280,
                        slideNumber = if (deck.showSlideNumbers) idx + 1 else null,
                        totalSlides = if (deck.showSlideNumbers) deck.slides.size else null,
                        masterFooterText = deck.masterFooterText
                    )
                    try {
                        val pdImg = LosslessFactory.createFromImage(doc, bmp)
                        PDPageContentStream(doc, page).use { cs ->
                            cs.drawImage(pdImg, 0f, 0f, pdfW, pdfH)
                        }
                    } finally {
                        bmp.recycle()
                    }
                }
                doc.documentInformation.title = deck.title
                doc.save(outFile)
            }
            outFile
        }
    }

    suspend fun exportSlidesToPngs(deck: PresentationDeck, outDir: File, baseName: String): Result<List<File>> =
        withContext(Dispatchers.IO) {
            runCatching {
                outDir.mkdirs()
                val files = mutableListOf<File>()
                deck.slides.forEachIndexed { idx, slide ->
                    val target = File(outDir, "${baseName}_slide_${(idx + 1).toString().padStart(2, '0')}.png")
                    val bmp = renderSlideBitmap(
                        slide = slide,
                        aspectRatio = deck.aspectRatio,
                        widthPx = 1280,
                        slideNumber = if (deck.showSlideNumbers) idx + 1 else null,
                        totalSlides = if (deck.showSlideNumbers) deck.slides.size else null,
                        masterFooterText = deck.masterFooterText
                    )
                    try {
                        FileOutputStream(target).use { out ->
                            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                        files += target
                    } finally {
                        bmp.recycle()
                    }
                }
                files
            }
        }

    // =========================================================================
    // SLIDE LAYOUT ASSISTANCE (Forge Studio 2.8)
    // =========================================================================

    enum class SlideArrangementPreset(val label: String) {
        TITLE_SLIDE("Title Slide"),
        TITLE_CONTENT("Title + Body"),
        TWO_COLUMN("Two Columns"),
        CHART_TAKEAWAY("Visual + Takeaways"),
        BLANK("Blank Canvas")
    }

    fun applySlideLayout(slide: SlideModel, layout: SlideArrangementPreset): SlideModel {
        val textBoxes = slide.elements.filterIsInstance<SlideElement.TextBox>()
        val images = slide.elements.filterIsInstance<SlideElement.Image>()
        val titleText = textBoxes.firstOrNull()?.text?.ifBlank { "Slide Title" } ?: "Slide Title"
        val bodyText = textBoxes.drop(1).firstOrNull()?.text?.ifBlank { "• Key point one\n• Key point two\n• Key point three" }
            ?: "• Key point one\n• Key point two\n• Key point three"
        val dark = isDarkColor(slide.backgroundColorArgb)
        val titleColor = if (dark) 0xFFFFFFFFL else 0xFF0F172AL
        val bodyColor = if (dark) 0xFFE2E8F0L else 0xFF334155L
        val accentFill = if (dark) 0xFF1E293BL else 0xFFF1F5F9L

        val arranged: List<SlideElement> = when (layout) {
            SlideArrangementPreset.TITLE_SLIDE -> listOf(
                SlideElement.TextBox(
                    x = 0.08f, y = 0.30f, width = 0.84f, height = 0.22f,
                    text = titleText, fontSizePt = 34f, bold = true, textColorArgb = titleColor
                ),
                SlideElement.TextBox(
                    x = 0.08f, y = 0.56f, width = 0.72f, height = 0.16f,
                    text = bodyText.lineSequence().firstOrNull() ?: "Subtitle or presenter note",
                    fontSizePt = 18f, textColorArgb = bodyColor
                )
            )
            SlideArrangementPreset.TITLE_CONTENT -> listOf(
                SlideElement.TextBox(
                    x = 0.06f, y = 0.08f, width = 0.88f, height = 0.15f,
                    text = titleText, fontSizePt = 26f, bold = true, textColorArgb = titleColor
                ),
                SlideElement.TextBox(
                    x = 0.06f, y = 0.26f, width = 0.88f, height = 0.58f,
                    text = bodyText, fontSizePt = 17f, textColorArgb = bodyColor
                )
            )
            SlideArrangementPreset.TWO_COLUMN -> listOf(
                SlideElement.TextBox(
                    x = 0.06f, y = 0.07f, width = 0.88f, height = 0.14f,
                    text = titleText, fontSizePt = 26f, bold = true, textColorArgb = titleColor
                ),
                SlideElement.TextBox(
                    x = 0.06f, y = 0.24f, width = 0.42f, height = 0.60f,
                    text = bodyText, fontSizePt = 16f, textColorArgb = bodyColor, fillColorArgb = accentFill
                ),
                SlideElement.TextBox(
                    x = 0.52f, y = 0.24f, width = 0.42f, height = 0.60f,
                    text = textBoxes.drop(2).firstOrNull()?.text ?: "• Comparison point A\n• Comparison point B",
                    fontSizePt = 16f, textColorArgb = bodyColor, fillColorArgb = accentFill
                )
            )
            SlideArrangementPreset.CHART_TAKEAWAY -> buildList {
                add(
                    SlideElement.TextBox(
                        x = 0.06f, y = 0.07f, width = 0.88f, height = 0.14f,
                        text = titleText, fontSizePt = 25f, bold = true, textColorArgb = titleColor
                    )
                )
                val firstImg = images.firstOrNull()
                if (firstImg != null) {
                    add(firstImg.copy(x = 0.06f, y = 0.24f, width = 0.54f, height = 0.60f))
                } else {
                    add(
                        SlideElement.Shape(
                            x = 0.06f, y = 0.24f, width = 0.54f, height = 0.60f,
                            kind = SlideShapeKind.ROUNDED_RECT,
                            fillColorArgb = accentFill,
                            strokeColorArgb = 0xFF94A3B8L,
                            labelText = "Insert Chart or Visual",
                            labelColorArgb = bodyColor
                        )
                    )
                }
                add(
                    SlideElement.TextBox(
                        x = 0.64f, y = 0.24f, width = 0.30f, height = 0.60f,
                        text = bodyText, fontSizePt = 16f, textColorArgb = bodyColor
                    )
                )
            }
            SlideArrangementPreset.BLANK -> emptyList()
        }
        return slide.copy(elements = arranged)
    }

    // =========================================================================
    // HELPERS
    // =========================================================================

    private data class NormBounds(val x: Float, val y: Float, val w: Float, val h: Float)

    private fun extractNormalizedBounds(el: Element, cx: Long, cy: Long, fallbackIndex: Int): NormBounds {
        val xfrm = el.getElementsByTagNameNS("*", "xfrm").item(0) as? Element
        val off = xfrm?.getElementsByTagNameNS("*", "off")?.item(0) as? Element
        val ext = xfrm?.getElementsByTagNameNS("*", "ext")?.item(0) as? Element
        val xEmu = off?.getAttribute("x")?.toLongOrNull()
        val yEmu = off?.getAttribute("y")?.toLongOrNull()
        val wEmu = ext?.getAttribute("cx")?.toLongOrNull()
        val hEmu = ext?.getAttribute("cy")?.toLongOrNull()
        if (xEmu != null && yEmu != null && wEmu != null && hEmu != null && cx > 0 && cy > 0) {
            return NormBounds(
                x = (xEmu.toFloat() / cx.toFloat()).coerceIn(0f, 0.92f),
                y = (yEmu.toFloat() / cy.toFloat()).coerceIn(0f, 0.92f),
                w = (wEmu.toFloat() / cx.toFloat()).coerceIn(0.06f, 1f),
                h = (hEmu.toFloat() / cy.toFloat()).coerceIn(0.04f, 1f)
            )
        }
        return NormBounds(0.08f, (0.12f + fallbackIndex * 0.20f).coerceAtMost(0.75f), 0.84f, 0.18f)
    }

    private fun extractParagraphText(root: Element): String {
        val pNodes = root.getElementsByTagNameNS("*", "p")
        val lines = mutableListOf<String>()
        for (i in 0 until pNodes.length) {
            val p = pNodes.item(i) as? Element ?: continue
            val tNodes = p.getElementsByTagNameNS("*", "t")
            val sb = StringBuilder()
            for (j in 0 until tNodes.length) sb.append(tNodes.item(j).textContent.orEmpty())
            if (sb.isNotEmpty()) lines += sb.toString()
        }
        return lines.joinToString("\n")
    }

    private fun findDirectSolidFillHex(parent: Element): String? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val c = children.item(i) as? Element ?: continue
            if (c.localName == "solidFill") {
                val srgb = c.getElementsByTagNameNS("*", "srgbClr").item(0) as? Element
                val hex = srgb?.getAttribute("val").orEmpty()
                if (hex.matches(Regex("^[0-9A-Fa-f]{6}$"))) return hex
            }
        }
        return null
    }

    private fun resolvePptTarget(target: String): String {
        val clean = target.removePrefix("/")
        return when {
            clean.startsWith("ppt/") -> clean
            clean.startsWith("../") -> "ppt/${clean.removePrefix("../")}"
            else -> "ppt/slides/$clean"
        }
    }

    private fun isDarkColor(argb: Long): Boolean {
        val r = ((argb shr 16) and 0xFF).toInt()
        val g = ((argb shr 8) and 0xFF).toInt()
        val b = (argb and 0xFF).toInt()
        return (0.299 * r + 0.587 * g + 0.114 * b) < 128.0
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
        val result = mutableListOf<String>()
        text.split("\n").forEach { para ->
            if (para.isEmpty()) {
                result += ""
            } else {
                var current = ""
                para.split(" ").forEach { w ->
                    val candidate = if (current.isEmpty()) w else "$current $w"
                    if (paint.measureText(candidate) <= maxWidth) current = candidate
                    else {
                        if (current.isNotEmpty()) result += current
                        current = w
                    }
                }
                if (current.isNotEmpty()) result += current
            }
        }
        return result
    }

    private fun argbToHex6(argb: Long): String = "%06X".format(argb and 0xFFFFFFL)

    private fun xmlEsc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
