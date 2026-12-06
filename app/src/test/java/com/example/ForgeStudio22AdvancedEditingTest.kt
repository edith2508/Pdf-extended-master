package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.*
import com.example.engine.*
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ForgeStudio22AdvancedEditingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var validator: UniversalOutputValidator
    private lateinit var richDocEngine: RichDocumentEngine
    private lateinit var spreadsheetEngine: SpreadsheetStudioEngine
    private lateinit var presentationEngine: PresentationStudioEngine
    private lateinit var comparisonEngine: UniversalComparisonEngine
    private lateinit var templateStore: UniversalTemplateStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        validator = UniversalOutputValidator()
        richDocEngine = RichDocumentEngine(context)
        spreadsheetEngine = SpreadsheetStudioEngine()
        presentationEngine = PresentationStudioEngine(context)
        comparisonEngine = UniversalComparisonEngine(
            pdfCompareEngine = PdfConvertCompareBusinessEngine(ScannerAndOcrEngine()),
            richDocEngine = richDocEngine,
            spreadsheetEngine = spreadsheetEngine,
            presentationEngine = presentationEngine
        )
        templateStore = UniversalTemplateStore(context)
    }

    private fun createSolidPng(name: String, width: Int, height: Int, color: Int): File {
        val file = File(tempFolder.root, name)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(color)
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
        return file
    }

    // =========================================================================
    // 1. DOCUMENT STUDIO 2.2 — TYPOGRAPHY, TABLES, LAYOUT, IMAGES, TOC & NOTES
    // =========================================================================

    @Test
    fun documentStudio22_docxRoundTripRenderPdfAndCompare() = runBlocking {
        val sampleImg = createSolidPng("chart_sample.png", 160, 100, Color.rgb(37, 99, 235))

        val docV1 = RichDocumentModel(
            title = "Forge Studio 2.2 Technical Proposal",
            blocks = listOf(
                DocBlock.TableOfContents(title = "Contents", maxHeadingLevel = 2),
                DocBlock.Paragraph(
                    runs = listOf(DocTextRun("Executive Summary", bold = true, fontSizePt = 20f)),
                    headingLevel = 1,
                    spaceBeforePt = 6f,
                    spaceAfterPt = 10f
                ),
                DocBlock.Paragraph(
                    runs = listOf(
                        DocTextRun("Water formula H"),
                        DocTextRun("2", subscript = true),
                        DocTextRun("O and area m"),
                        DocTextRun("2", superscript = true),
                        DocTextRun(" with tracked kerning.", characterSpacingPt = 1.5f)
                    ),
                    spaceBeforePt = 4f,
                    spaceAfterPt = 8f
                ),
                DocBlock.Table(
                    rows = listOf(
                        listOf("Quarterly Summary", "", ""),
                        listOf("Region", "Units", "Revenue"),
                        listOf("North", "120", "$24,000")
                    ),
                    headerRow = true,
                    tableStyle = DocTableStyle.MODERN_BLUE,
                    mergedSpans = listOf(DocTableMergeSpan(row = 0, startCol = 0, span = 3))
                ),
                DocBlock.Image(
                    localFilePath = sampleImg.absolutePath,
                    caption = "Figure 1: Regional Growth",
                    altText = "Blue chart showing Q1 regional growth",
                    widthFraction = 0.72f,
                    alignment = DocAlignment.RIGHT,
                    cropLeftFraction = 0.05f,
                    cropTopFraction = 0.05f,
                    cropRightFraction = 0.05f,
                    cropBottomFraction = 0.05f
                ),
                DocBlock.PageBreak(),
                DocBlock.Paragraph(
                    runs = listOf(DocTextRun("Implementation Roadmap", bold = true, fontSizePt = 16f)),
                    headingLevel = 2
                )
            ),
            pageSettings = DocPageSettings(
                pageSize = DocPageSize.A4,
                landscape = false,
                headerText = "Forge Studio Proposal",
                footerText = "Confidential Offline Draft",
                showPageNumbers = true,
                differentFirstPage = true,
                firstPageHeaderText = "Cover Page Header",
                pageBorderEnabled = true,
                pageBorderColorArgb = 0xFF1E3A8AL
            ),
            footnotes = listOf(
                DocFootnote(number = 1, text = "Measured locally on device without cloud calls.")
            ),
            comments = listOf(
                DocComment(author = "Lead Editor", text = "Verify Q1 units before distribution.", resolved = false)
            )
        )

        val docxFile = File(tempFolder.root, "proposal_22.docx")
        richDocEngine.exportToDocx(docV1, docxFile).getOrThrow()

        val validation = validator.validateOutput(docxFile)
        assertEquals(ValidationOutcome.VERIFIED, validation.outcome)

        // Verify OOXML contains gridSpan, superscript/subscript, page size A4, and comments/footnotes
        ZipFile(docxFile).use { zip ->
            val docXml = zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader().readText()
            assertTrue("Expected gridSpan in DOCX table", docXml.contains("gridSpan"))
            assertTrue("Expected superscript vertAlign", docXml.contains("superscript"))
            assertTrue("Expected subscript vertAlign", docXml.contains("subscript"))
            assertTrue("Expected character spacing w:spacing", docXml.contains("w:spacing"))
            assertTrue("Expected page border w:pgBorders", docXml.contains("pgBorders"))
        }

        val reloaded = richDocEngine.loadDocument(docxFile).getOrThrow()
        assertEquals(DocPageSize.A4, reloaded.pageSettings.pageSize)
        assertTrue(reloaded.pageSettings.pageBorderEnabled)

        val allRuns = reloaded.blocks.filterIsInstance<DocBlock.Paragraph>().flatMap { it.runs }
        assertTrue("Expected superscript run after reload", allRuns.any { it.superscript && it.text == "2" })
        assertTrue("Expected subscript run after reload", allRuns.any { it.subscript && it.text == "2" })

        val reloadedTable = reloaded.blocks.filterIsInstance<DocBlock.Table>().firstOrNull()
        assertNotNull("Expected table block after reload", reloadedTable)
        assertTrue(
            "Expected merged span on row 0 after reload",
            reloadedTable!!.mergedSpans.any { it.row == 0 && it.startCol == 0 && it.span == 3 }
        )

        val reloadedImg = reloaded.blocks.filterIsInstance<DocBlock.Image>().firstOrNull()
        assertNotNull("Expected image block after reload", reloadedImg)
        assertEquals("Blue chart showing Q1 regional growth", reloadedImg!!.altText)

        // Paginated canvas render + PDF export
        val pages = richDocEngine.renderDocumentPages(docV1, targetWidthPx = 640, maxPages = 6)
        assertTrue("Expected at least 2 rendered pages", pages.size >= 2)
        pages.forEach { it.recycle() }

        val pdfOut = File(tempFolder.root, "proposal_22.pdf")
        richDocEngine.exportToPdf(docV1, pdfOut).getOrThrow()
        assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(pdfOut, expectedMinPages = 2).outcome)

        // Structural rich document comparison
        val docV2 = docV1.copy(
            blocks = docV1.blocks.map { block ->
                if (block is DocBlock.Paragraph && block.headingLevel == 1) {
                    block.copy(runs = listOf(DocTextRun("Executive Summary — Revised", bold = true, fontSizePt = 20f)))
                } else block
            } + DocBlock.Paragraph(runs = listOf(DocTextRun("Added budget appendix.")))
        )
        val cmp = comparisonEngine.compareRichDocuments(docV1, docV2, "v1.docx", "v2.docx")
        assertEquals(ComparisonStrategy.DOCX_RICH, cmp.strategy)
        assertTrue("Expected at least 2 document differences", cmp.totalDifferences >= 2)
        assertTrue(cmp.toPlainTextReport().contains("Executive Summary"))
    }

    // =========================================================================
    // 2. SPREADSHEET STUDIO 2.2 — FORMULAS, NAMED RANGES, DATA TOOLS & XLSX
    // =========================================================================

    @Test
    fun spreadsheetStudio22_expandedFormulasDataToolsValidationAndXlsxRoundTrip() = runBlocking {
        val lookupSheet = WorksheetModel(name = "Catalog", rowCount = 12, colCount = 6, frozenRows = 1)
            .withCell(0, 0, CellData("Code", style = CellStyle(bold = true, borderEnabled = true)))
            .withCell(0, 1, CellData("Price", style = CellStyle(bold = true, borderEnabled = true)))
            .withCell(1, 0, CellData("SKU-A"))
            .withCell(1, 1, CellData("150"))
            .withCell(2, 0, CellData("SKU-B"))
            .withCell(2, 1, CellData("275"))
            .withCell(3, 0, CellData("SKU-C"))
            .withCell(3, 1, CellData("90"))

        val calcSheet = WorksheetModel(name = "Calc", rowCount = 20, colCount = 6, frozenRows = 1, isProtected = true)
            .withCell(0, 0, CellData("Test", style = CellStyle(bold = true)))
            .withCell(0, 1, CellData("Formula", style = CellStyle(bold = true)))
            .withCell(1, 0, CellData("AND"))
            .withCell(1, 1, CellData("=AND(10>5, 2<4)"))
            .withCell(2, 0, CellData("OR"))
            .withCell(2, 1, CellData("=OR(1>5, 3=3)"))
            .withCell(3, 0, CellData("NOT"))
            .withCell(3, 1, CellData("=NOT(0)"))
            .withCell(4, 0, CellData("IFERROR"))
            .withCell(4, 1, CellData("=IFERROR(10/0, 99)"))
            .withCell(5, 0, CellData("LEFT/RIGHT/MID"))
            .withCell(5, 1, CellData("=LEFT(\"ForgeStudio\", 5)"))
            .withCell(5, 2, CellData("=RIGHT(\"ForgeStudio\", 6)"))
            .withCell(5, 3, CellData("=MID(\"ForgeStudio\", 6, 6)"))
            .withCell(6, 0, CellData("TRIM/UPPER/LOWER"))
            .withCell(6, 1, CellData("=UPPER(TRIM(\"  forge  \"))"))
            .withCell(6, 2, CellData("=LOWER(\"STUDIO\")"))
            .withCell(7, 0, CellData("VLOOKUP"))
            .withCell(7, 1, CellData("=VLOOKUP(\"SKU-B\", Catalog!A2:B4, 2, 0)"))
            .withCell(8, 0, CellData("MATCH/INDEX"))
            .withCell(8, 1, CellData("=MATCH(\"SKU-C\", Catalog!A2:A4, 0)"))
            .withCell(8, 2, CellData("=INDEX(Catalog!B2:B4, B9)"))
            .withCell(9, 0, CellData("DATE/Y/M/D"))
            .withCell(9, 1, CellData("=DATE(2026, 7, 19)", style = CellStyle(numberFormat = CellNumberFormat.DATE_ISO, borderEnabled = true)))
            .withCell(9, 2, CellData("=YEAR(B10)"))
            .withCell(9, 3, CellData("=MONTH(B10)"))
            .withCell(9, 4, CellData("=DAY(B10)"))
            .withCell(10, 0, CellData("NAMED_RANGE"))
            .withCell(10, 1, CellData("=SUM(Prices)"))
            .withCell(11, 0, CellData("UNSUPPORTED"))
            // XLOOKUP is now supported as of Forge Studio 2.8; use UNKNOWN_FX to verify #NAME? preservation
            .withCell(11, 1, CellData("=UNKNOWN_FX(\"SKU-A\", Catalog!A2:A4, Catalog!B2:B4)"))

        val wb = SpreadsheetFormulaEngine.recalculateWorkbook(
            SpreadsheetWorkbook(
                title = "Forge22_Formulas",
                sheets = listOf(lookupSheet, calcSheet),
                namedRanges = mapOf("Prices" to "Catalog!B2:B4")
            )
        )

        val evalCalc = wb.sheets[1]
        assertEquals("TRUE", evalCalc.cellAt(1, 1).computedValue)
        assertEquals("TRUE", evalCalc.cellAt(2, 1).computedValue)
        assertEquals("TRUE", evalCalc.cellAt(3, 1).computedValue)
        assertEquals(99.0, evalCalc.cellAt(4, 1).numericValue!!, 0.001)
        assertEquals("Forge", evalCalc.cellAt(5, 1).computedValue)
        assertEquals("Studio", evalCalc.cellAt(5, 2).computedValue)
        assertEquals("Studio", evalCalc.cellAt(5, 3).computedValue)
        assertEquals("FORGE", evalCalc.cellAt(6, 1).computedValue)
        assertEquals("studio", evalCalc.cellAt(6, 2).computedValue)
        assertEquals(275.0, evalCalc.cellAt(7, 1).numericValue!!, 0.001)
        assertEquals(3.0, evalCalc.cellAt(8, 1).numericValue!!, 0.001)
        assertEquals(90.0, evalCalc.cellAt(8, 2).numericValue!!, 0.001)
        assertEquals("2026-07-19", evalCalc.cellAt(9, 1).displayText)
        assertEquals(2026.0, evalCalc.cellAt(9, 2).numericValue!!, 0.001)
        assertEquals(7.0, evalCalc.cellAt(9, 3).numericValue!!, 0.001)
        assertEquals(19.0, evalCalc.cellAt(9, 4).numericValue!!, 0.001)
        assertEquals(515.0, evalCalc.cellAt(10, 1).numericValue!!, 0.001)
        assertEquals("#NAME?", evalCalc.cellAt(11, 1).errorCode)
        assertEquals("=UNKNOWN_FX(\"SKU-A\", Catalog!A2:A4, Catalog!B2:B4)", evalCalc.cellAt(11, 1).rawInput)

        // Conditional Formatting & Data Validation logic
        val cfRule = ConditionalFormatRule(
            columnIndex = 1,
            operator = ConditionalFormatOperator.GREATER_THAN,
            threshold = "200"
        )
        assertTrue(cfRule.matches(wb.sheets[0].cellAt(2, 1))) // 275 > 200
        assertFalse(cfRule.matches(wb.sheets[0].cellAt(1, 1))) // 150 <= 200

        val dropdownRule = DataValidationRule(
            columnIndex = 0,
            kind = DataValidationKind.DROPDOWN_LIST,
            allowedValues = listOf("Open", "Closed", "Pending")
        )
        assertNull(dropdownRule.validate("Open"))
        assertNotNull(dropdownRule.validate("InvalidStatus"))

        val rangeRule = DataValidationRule(
            columnIndex = 1,
            kind = DataValidationKind.NUMERIC_RANGE,
            minNumber = 0.0,
            maxNumber = 100.0
        )
        assertNull(rangeRule.validate("42.5"))
        assertNotNull(rangeRule.validate("150"))
        assertNotNull(rangeRule.validate("abc"))

        // XLSX Round-Trip: <definedNames>, <sheetProtection>, unsupported raw formula, date format
        val xlsxFile = File(tempFolder.root, "forge22_formulas.xlsx")
        spreadsheetEngine.exportToXlsx(wb, xlsxFile).getOrThrow()
        assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(xlsxFile).outcome)

        val reloadedWb = spreadsheetEngine.loadWorkbook(xlsxFile).getOrThrow()
        assertEquals("Catalog!B2:B4", reloadedWb.namedRanges["Prices"])
        assertTrue("Expected protected sheet state to round-trip", reloadedWb.sheets[1].isProtected)
        assertEquals(515.0, reloadedWb.sheets[1].cellAt(10, 1).numericValue!!, 0.001)
        assertEquals(
            "=UNKNOWN_FX(\"SKU-A\", Catalog!A2:A4, Catalog!B2:B4)",
            reloadedWb.sheets[1].cellAt(11, 1).rawInput
        )

        // Data management tools: multi-column sort, deduplication, split text-to-columns, sheet ops
        val rawDataSheet = WorksheetModel(name = "Leads", rowCount = 8, colCount = 4, frozenRows = 1)
            .withCell(0, 0, CellData("Dept"))
            .withCell(0, 1, CellData("Score"))
            .withCell(0, 2, CellData("Tag"))
            .withCell(1, 0, CellData("Sales"))
            .withCell(1, 1, CellData("50"))
            .withCell(1, 2, CellData("A;B"))
            .withCell(2, 0, CellData("Eng"))
            .withCell(2, 1, CellData("95"))
            .withCell(2, 2, CellData("C;D"))
            .withCell(3, 0, CellData("Sales"))
            .withCell(3, 1, CellData("90"))
            .withCell(3, 2, CellData("E;F"))
            .withCell(4, 0, CellData("Sales"))
            .withCell(4, 1, CellData("50"))
            .withCell(4, 2, CellData("A;B"))

        val (deduped, removedCount) = spreadsheetEngine.removeDuplicateRows(rawDataSheet)
        assertEquals(1, removedCount)
        assertEquals(4, deduped.usedBounds().first)

        val sorted = spreadsheetEngine.sortSheetMultiColumn(
            deduped,
            listOf(SortCriterion(0, ascending = true), SortCriterion(1, ascending = false))
        )
        assertEquals("Eng", sorted.cellAt(1, 0).rawInput)
        assertEquals("Sales", sorted.cellAt(2, 0).rawInput)
        assertEquals("90", sorted.cellAt(2, 1).rawInput)
        assertEquals("50", sorted.cellAt(3, 1).rawInput)

        val split = spreadsheetEngine.splitTextToColumns(sorted, colIndex = 2, delimiter = ";")
        assertEquals("C", split.cellAt(1, 2).rawInput)
        assertEquals("D", split.cellAt(1, 3).rawInput)

        val dupWb = spreadsheetEngine.duplicateSheet(wb, 0)
        assertEquals(3, dupWb.sheets.size)
        val movedWb = spreadsheetEngine.moveSheet(dupWb, 2, 0)
        assertEquals("Calc", movedWb.sheets[0].name)

        // Workbook comparison
        val wbModified = wb.copy(
            sheets = wb.sheets.mapIndexed { idx, s ->
                if (idx == 0) s.withCell(1, 1, CellData("199")) else s
            }
        )
        val cmp = comparisonEngine.compareWorkbooks(wb, wbModified, "orig.xlsx", "mod.xlsx")
        assertEquals(ComparisonStrategy.SPREADSHEET, cmp.strategy)
        assertTrue(cmp.totalDifferences >= 1)
    }

    // =========================================================================
    // 3. PRESENTATION STUDIO 2.2 — ALIGN, DISTRIBUTE, Z-ORDER, GROUP, THEMES
    // =========================================================================

    @Test
    fun presentationStudio22_alignmentGroupingThemesPptxRoundTripAndCompare() = runBlocking {
        val imgFile = createSolidPng("slide_visual.png", 200, 120, Color.rgb(16, 185, 129))
        val el1 = SlideElement.Shape(id = "s1", x = 0.10f, y = 0.20f, width = 0.15f, height = 0.15f)
        val el2 = SlideElement.Shape(id = "s2", x = 0.28f, y = 0.35f, width = 0.15f, height = 0.15f)
        val el3 = SlideElement.Shape(id = "s3", x = 0.70f, y = 0.50f, width = 0.15f, height = 0.15f)
        val imgEl = SlideElement.Image(
            id = "im1",
            x = 0.55f, y = 0.18f, width = 0.35f, height = 0.45f,
            localFilePath = imgFile.absolutePath,
            altText = "Product architecture visual",
            cropLeftFraction = 0.10f,
            cropTopFraction = 0.05f,
            cropRightFraction = 0.10f,
            cropBottomFraction = 0.05f
        )

        var slide = SlideModel(
            layoutPreset = SlideLayoutPreset.TITLE_BODY,
            elements = listOf(el1, el2, el3, imgEl),
            transition = SlideTransitionKind.WIPE,
            sectionTitle = "Overview",
            speakerNotes = "Walk through alignment and grouping."
        )

        // Align LEFT across s1, s2, s3 -> all share minX = 0.10f
        val alignedLeft = presentationEngine.alignElements(slide, setOf("s1", "s2", "s3"), SlideAlignMode.LEFT)
        assertEquals(0.10f, alignedLeft.elements.first { it.id == "s2" }.x, 0.001f)
        assertEquals(0.10f, alignedLeft.elements.first { it.id == "s3" }.x, 0.001f)

        // Distribute horizontally -> s2 centered evenly between s1 (0.10..0.25) and s3 (0.70..0.85)
        val distributed = presentationEngine.distributeElements(slide, setOf("s1", "s2", "s3"), horizontal = true)
        val d1 = distributed.elements.first { it.id == "s1" }
        val d2 = distributed.elements.first { it.id == "s2" }
        val d3 = distributed.elements.first { it.id == "s3" }
        val gap1 = d2.x - (d1.x + d1.width)
        val gap2 = d3.x - (d2.x + d2.width)
        assertEquals(gap1, gap2, 0.002f)

        // Z-order manipulation
        val broughtFront = presentationEngine.bringToFront(slide, "s1")
        assertEquals("s1", broughtFront.elements.last().id)
        val sentBack = presentationEngine.sendToBack(broughtFront, "s1")
        assertEquals("s1", sentBack.elements.first().id)
        val fwd = presentationEngine.bringForward(sentBack, "s1")
        assertEquals("s1", fwd.elements[1].id)
        val bwd = presentationEngine.sendBackward(fwd, "s1")
        assertEquals("s1", bwd.elements[0].id)

        // Group, ungroup, duplicate
        val grouped = presentationEngine.groupElements(slide, setOf("s1", "s2"))
        val g1 = grouped.elements.first { it.id == "s1" }.groupId
        val g2 = grouped.elements.first { it.id == "s2" }.groupId
        assertNotNull(g1)
        assertEquals(g1, g2)
        assertNull(grouped.elements.first { it.id == "s3" }.groupId)

        val ungrouped = presentationEngine.ungroupElements(grouped, setOf("s1"))
        assertNull(ungrouped.elements.first { it.id == "s1" }.groupId)
        assertNull(ungrouped.elements.first { it.id == "s2" }.groupId)

        val (withDup, dupEl) = presentationEngine.duplicateElement(slide, "s1")
        assertNotNull(dupEl)
        assertEquals(slide.elements.size + 1, withDup.elements.size)

        // Theme application + PPTX export/reload round-trip for transition, srcRect crop, and altText
        val rawDeck = PresentationDeck(
            title = "Forge22_Deck",
            slides = listOf(
                SlideModel.fromPreset(SlideLayoutPreset.TITLE, 1).copy(transition = SlideTransitionKind.FADE),
                slide
            ),
            showSlideNumbers = true,
            masterFooterText = "Forge Studio 2.2 Offline"
        )
        val themedDeck = presentationEngine.applyThemeToDeck(rawDeck, PresentationThemePresets.byId("executive_navy"))
        assertEquals("executive_navy", themedDeck.themeId)
        assertEquals(0xFF1E3A8AL, themedDeck.slides[0].backgroundColorArgb)

        val pptxFile = File(tempFolder.root, "deck_22.pptx")
        presentationEngine.exportToPptx(themedDeck, pptxFile).getOrThrow()
        assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(pptxFile).outcome)

        val reloadedDeck = presentationEngine.loadPresentation(pptxFile).getOrThrow()
        assertEquals(2, reloadedDeck.slides.size)
        assertEquals(SlideTransitionKind.FADE, reloadedDeck.slides[0].transition)
        assertEquals(SlideTransitionKind.WIPE, reloadedDeck.slides[1].transition)
        val reloadedPic = reloadedDeck.slides[1].elements.filterIsInstance<SlideElement.Image>().firstOrNull()
        assertNotNull("Expected image element after PPTX reload", reloadedPic)
        assertEquals("Product architecture visual", reloadedPic!!.altText)
        assertEquals(0.10f, reloadedPic.cropLeftFraction, 0.01f)

        // Render bitmap with slide numbers + master footer, and export PDF
        val bmp = presentationEngine.renderSlideBitmap(
            slide = reloadedDeck.slides[1],
            aspectRatio = reloadedDeck.aspectRatio,
            widthPx = 640,
            slideNumber = 2,
            totalSlides = 2,
            masterFooterText = themedDeck.masterFooterText
        )
        assertEquals(640, bmp.width)
        assertEquals(360, bmp.height)
        bmp.recycle()

        val deckPdf = File(tempFolder.root, "deck_22.pdf")
        presentationEngine.exportToPdf(themedDeck, deckPdf).getOrThrow()
        assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(deckPdf, expectedMinPages = 2).outcome)

        // Presentation structural comparison
        val deckV2 = themedDeck.copy(
            slides = themedDeck.slides + SlideModel.fromPreset(SlideLayoutPreset.TWO_COLUMN, 3)
        )
        val cmp = comparisonEngine.comparePresentations(themedDeck, deckV2, "deck_v1.pptx", "deck_v2.pptx")
        assertEquals(ComparisonStrategy.PRESENTATION, cmp.strategy)
        assertTrue(cmp.addedCount >= 1)
    }

    // =========================================================================
    // 4. UNIVERSAL TEMPLATES, AUTO-CHECKPOINT VERSION HISTORY & FILE COMPARE
    // =========================================================================

    @Test
    fun universalTemplatesVersionHistoryAndMultiFormatFileComparison() = runBlocking {
        // Built-in templates decode cleanly across all three studios
        val docTemplates = templateStore.allTemplatesFor(TemplateCategory.DOCUMENT)
        val sheetTemplates = templateStore.allTemplatesFor(TemplateCategory.SPREADSHEET)
        val presTemplates = templateStore.allTemplatesFor(TemplateCategory.PRESENTATION)
        assertTrue("Expected built-in document templates", docTemplates.size >= 3)
        assertTrue("Expected built-in spreadsheet templates", sheetTemplates.size >= 3)
        assertTrue("Expected built-in presentation templates", presTemplates.size >= 3)
        assertTrue(docTemplates.all { templateStore.decodeDocumentTemplate(it) != null })
        assertTrue(sheetTemplates.all { templateStore.decodeSpreadsheetTemplate(it) != null })
        assertTrue(presTemplates.all { templateStore.decodePresentationTemplate(it) != null })

        // User template lifecycle: save, duplicate, rename, persist across restart, delete
        val saved = templateStore.saveUserTemplate(
            name = "Custom Memo",
            category = TemplateCategory.DOCUMENT,
            description = "Internal offline memo",
            payloadJson = docTemplates.first().payloadJson
        )
        val dup = templateStore.duplicateTemplate(saved, "Custom Memo Copy")
        val renamed = templateStore.renameUserTemplate(dup.id, "Renamed Memo")
        assertEquals("Renamed Memo", renamed?.name)

        // Reload store from disk to verify persistence
        val reloadedStore = UniversalTemplateStore(context)
        assertTrue(reloadedStore.userTemplates.value.any { it.id == saved.id })
        assertTrue(reloadedStore.userTemplates.value.any { it.id == dup.id && it.name == "Renamed Memo" })

        assertTrue(reloadedStore.deleteUserTemplate(saved.id))
        assertTrue(reloadedStore.deleteUserTemplate(dup.id))

        // EditingSessionStore 2.2: auto-checkpoint throttling, rename, delete
        val sessionStore = EditingSessionStore(context)
        val session = sessionStore.saveWorkingDraft(
            studioKind = EditingStudioKind.SPREADSHEET,
            fileCategory = ExpandedFileCategory.SPREADSHEET,
            title = "Forecast 2026",
            formatExtension = "xlsx",
            sourceFilePath = null,
            workingPayloadJson = """{"v":1}""",
            hasUnsavedChanges = true
        )
        val cp1 = sessionStore.maybeAddAutoCheckpoint(
            sessionId = session.sessionId,
            summary = "Auto save 1",
            payloadJson = """{"v":1}""",
            minIntervalMs = 60_000L
        )
        assertNotNull(cp1)
        assertEquals(1, cp1!!.versionSnapshots.size)
        assertTrue(cp1.versionSnapshots.first().isAutoCheckpoint)

        // Immediate second auto-checkpoint within interval should be throttled (no duplicate added)
        val cpThrottled = sessionStore.maybeAddAutoCheckpoint(
            sessionId = session.sessionId,
            summary = "Auto save throttled",
            payloadJson = """{"v":2}""",
            minIntervalMs = 60_000L
        )
        assertEquals(1, cpThrottled!!.versionSnapshots.size)

        val snapId = cp1.versionSnapshots.first().snapshotId
        val renamedSnap = sessionStore.renameVersionSnapshot(session.sessionId, snapId, "Before Q2 Revision")
        assertEquals("Before Q2 Revision", renamedSnap!!.versionSnapshots.first().label)
        val afterDelete = sessionStore.deleteVersionSnapshot(session.sessionId, snapId)
        assertTrue(afterDelete!!.versionSnapshots.isEmpty())
        sessionStore.deleteSession(session.sessionId)

        // UniversalComparisonEngine.compareFiles across Images, Plain Text, and Unsupported pair
        val imgA = createSolidPng("img_a.png", 64, 64, Color.RED)
        val imgB = createSolidPng("img_b.png", 96, 48, Color.BLUE)
        val imgCmp = comparisonEngine.compareFiles(imgA, imgB).getOrThrow()
        assertEquals(ComparisonStrategy.IMAGE_VISUAL, imgCmp.strategy)
        assertTrue(imgCmp.totalDifferences >= 1)

        val txtA = tempFolder.newFile("notes_a.txt").apply { writeText("Line 1\nLine 2\nLine 3\n") }
        val txtB = tempFolder.newFile("notes_b.txt").apply { writeText("Line 1\nLine 2 updated\nLine 3\nLine 4\n") }
        val txtCmp = comparisonEngine.compareFiles(txtA, txtB).getOrThrow()
        assertEquals(ComparisonStrategy.PLAIN_TEXT, txtCmp.strategy)
        assertTrue(txtCmp.totalDifferences >= 2)

        // Mismatched / unsupported pair returns honest UNSUPPORTED disclosure
        val mismatchCmp = comparisonEngine.compareFiles(imgA, txtA).getOrThrow()
        assertEquals(ComparisonStrategy.UNSUPPORTED, mismatchCmp.strategy)
        assertTrue(mismatchCmp.isPartialComparison)

        // Export comparison report to verified PDF
        val cmpPdf = File(tempFolder.root, "text_comparison_report.pdf")
        comparisonEngine.exportReportToPdf(txtCmp, cmpPdf).getOrThrow()
        val cmpPdfReport = validator.validateOutput(cmpPdf, expectedMinPages = 1)
        assertEquals(ValidationOutcome.VERIFIED, cmpPdfReport.outcome)
    }

    // =========================================================================
    // 5. HARDENING: REPEATED DOCX RELS + XLSX RULES/ROW-HEIGHTS/STYLES ROUND-TRIP
    // =========================================================================

    @Test
    fun ooxmlHardening_docxRepeatedSaveNoDuplicateRelsAndXlsxRulesRoundTrip() = runBlocking {
        // 1. Repeated DOCX save with footnotes & comments must not duplicate relationships
        val doc = RichDocumentModel(
            title = "Footnote RoundTrip",
            blocks = listOf(DocBlock.Paragraph(runs = listOf(DocTextRun("Body paragraph.")))),
            footnotes = listOf(DocFootnote(number = 1, text = "Footnote one.")),
            comments = listOf(DocComment(author = "Auditor", text = "Looks good."))
        )
        val docx1 = File(tempFolder.root, "rel_check_1.docx")
        richDocEngine.exportToDocx(doc, docx1).getOrThrow()
        val reloaded1 = richDocEngine.loadDocument(docx1).getOrThrow()
        assertEquals(1, reloaded1.footnotes.size)
        assertEquals(1, reloaded1.comments.size)

        val docx2 = File(tempFolder.root, "rel_check_2.docx")
        richDocEngine.exportToDocx(reloaded1, docx2).getOrThrow()
        ZipFile(docx2).use { zf ->
            val relsXml = zf.getInputStream(zf.getEntry("word/_rels/document.xml.rels")).bufferedReader().readText()
            val footnoteRelCount = Regex("relationships/footnotes\"").findAll(relsXml).count()
            val commentRelCount = Regex("relationships/comments\"").findAll(relsXml).count()
            assertEquals("Expected single footnotes relationship after 2nd round-trip", 1, footnoteRelCount)
            assertEquals("Expected single comments relationship after 2nd round-trip", 1, commentRelCount)
        }

        // 2. XLSX round-trip of rowHeightsDp, conditionalRules, validationRules, and distinct styles
        val sheet = WorksheetModel(
            name = "Rules",
            rowCount = 10,
            colCount = 5,
            rowHeightsDp = mapOf(0 to 46f, 1 to 58f),
            conditionalRules = listOf(
                ConditionalFormatRule(columnIndex = 1, operator = ConditionalFormatOperator.GREATER_THAN, threshold = "100"),
                ConditionalFormatRule(columnIndex = 0, operator = ConditionalFormatOperator.CONTAINS_TEXT, threshold = "Priority")
            ),
            validationRules = listOf(
                DataValidationRule(columnIndex = 0, kind = DataValidationKind.DROPDOWN_LIST, allowedValues = listOf("Priority", "Normal", "Low")),
                DataValidationRule(columnIndex = 1, kind = DataValidationKind.NUMERIC_RANGE, minNumber = 10.0, maxNumber = 500.0)
            )
        )
            .withCell(0, 0, CellData("Priority", style = CellStyle(italic = true)))
            .withCell(1, 1, CellData("123.45", style = CellStyle(numberFormat = CellNumberFormat.DECIMAL_2)))
            .withCell(1, 2, CellData("42", style = CellStyle(numberFormat = CellNumberFormat.INTEGER)))
            .withCell(1, 3, CellData("46222", style = CellStyle(numberFormat = CellNumberFormat.DATE_US)))

        val xlsx = File(tempFolder.root, "rules_roundtrip.xlsx")
        spreadsheetEngine.exportToXlsx(SpreadsheetWorkbook(title = "RulesBook", sheets = listOf(sheet)), xlsx).getOrThrow()
        assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(xlsx).outcome)

        val reloadedWb = spreadsheetEngine.loadWorkbook(xlsx).getOrThrow()
        val rs = reloadedWb.sheets[0]
        assertEquals(2, rs.conditionalRules.size)
        assertTrue(rs.conditionalRules.any { it.operator == ConditionalFormatOperator.GREATER_THAN && it.threshold == "100" })
        assertTrue(rs.conditionalRules.any { it.operator == ConditionalFormatOperator.CONTAINS_TEXT && it.threshold == "Priority" })
        assertEquals(2, rs.validationRules.size)
        assertTrue(rs.validationRules.any { it.kind == DataValidationKind.DROPDOWN_LIST && it.allowedValues == listOf("Priority", "Normal", "Low") })
        assertTrue(rs.validationRules.any { it.kind == DataValidationKind.NUMERIC_RANGE && it.minNumber == 10.0 && it.maxNumber == 500.0 })
        assertTrue("Expected row 1 custom height preserved", (rs.rowHeightsDp[1] ?: 0f) > 50f)
        assertTrue(rs.cellAt(0, 0).style.italic)
        assertEquals(CellNumberFormat.DECIMAL_2, rs.cellAt(1, 1).style.numberFormat)
        assertEquals(CellNumberFormat.INTEGER, rs.cellAt(1, 2).style.numberFormat)
        assertEquals(CellNumberFormat.DATE_US, rs.cellAt(1, 3).style.numberFormat)
    }
}
