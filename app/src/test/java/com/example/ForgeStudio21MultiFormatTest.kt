package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.domain.model.*
import com.example.engine.*
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ForgeStudio21MultiFormatTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: PdfMasterDatabase
    private lateinit var settingsStore: SettingsStore
    private lateinit var toolProfileStore: ToolProfileStore
    private lateinit var workspaceRepo: WorkspaceRepository
    private lateinit var validator: UniversalOutputValidator
    private lateinit var sessionManager: StudioSessionManager
    private lateinit var richDocEngine: RichDocumentEngine
    private lateinit var spreadsheetEngine: SpreadsheetStudioEngine
    private lateinit var presentationEngine: PresentationStudioEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        db = Room.inMemoryDatabaseBuilder(context, PdfMasterDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsStore = SettingsStore(context)
        toolProfileStore = ToolProfileStore(context)
        workspaceRepo = WorkspaceRepository(context, db, settingsStore)
        validator = UniversalOutputValidator()
        sessionManager = StudioSessionManager(workspaceRepo, toolProfileStore, validator)
        richDocEngine = RichDocumentEngine(context)
        spreadsheetEngine = SpreadsheetStudioEngine()
        presentationEngine = PresentationStudioEngine(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun createSamplePdf(name: String, text: String): File {
        val file = File(tempFolder.root, name)
        PDDocument().use { doc ->
            val page = PDPage()
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(50f, 700f)
                cs.showText(text)
                cs.endText()
            }
            doc.save(file)
        }
        return file
    }

    private fun injectExtraZipEntry(sourceZip: File, outZip: File, entryName: String, content: String) {
        ZipOutputStream(FileOutputStream(outZip)).use { zos ->
            ZipInputStream(FileInputStream(sourceZip)).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    zos.putNextEntry(ZipEntry(e.name))
                    zis.copyTo(zos)
                    zos.closeEntry()
                    zis.closeEntry()
                    e = zis.nextEntry
                }
            }
            zos.putNextEntry(ZipEntry(entryName))
            zos.write(content.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
    }

    // =========================================================================
    // 1. PHASE 1.1: STRICT FORMAT-SPECIFIC UNIVERSAL OUTPUT VALIDATOR
    // =========================================================================

    @Test
    fun validator_enforcesStrictFormatSpecificValidationAndRejectsUnknownOrCorrupt() = runBlocking {
        // Unknown extension must NEVER be granted VERIFIED status
        val unknownFile = tempFolder.newFile("mystery.xyz").apply { writeText("hello world") }
        val unknownReport = validator.validateOutput(unknownFile)
        assertEquals(ValidationOutcome.UNSUPPORTED, unknownReport.outcome)
        assertFalse(unknownReport.isValid)
        assertEquals(PreviewAdapterKind.UNSUPPORTED, unknownReport.previewKind)

        // Legacy binary .doc (OLE2 magic) must NOT be treated as DOCX and returns INCOMPLETE
        val oleDoc = File(tempFolder.root, "legacy.doc").apply {
            writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte(), 0, 0, 0, 0))
        }
        val docReport = validator.validateOutput(oleDoc)
        assertEquals(ValidationOutcome.INCOMPLETE, docReport.outcome)
        assertFalse(docReport.isValid)

        // Valid RTF returns INCOMPLETE (not VERIFIED); malformed RTF returns FAILED
        val goodRtf = tempFolder.newFile("memo.rtf").apply { writeText("{\\rtf1\\ansi Hello Forge Studio}") }
        val goodRtfReport = validator.validateOutput(goodRtf)
        assertEquals(ValidationOutcome.INCOMPLETE, goodRtfReport.outcome)

        val badRtf = tempFolder.newFile("broken.rtf").apply { writeText("NOT_RTF_CONTENT") }
        val badRtfReport = validator.validateOutput(badRtf)
        assertEquals(ValidationOutcome.FAILED, badRtfReport.outcome)
        assertFalse(badRtfReport.isValid)

        // Valid ODT (distinct OpenDocument format) returns VERIFIED_WITH_WARNINGS
        val odtFile = File(tempFolder.root, "sample.odt")
        ZipOutputStream(FileOutputStream(odtFile)).use { zos ->
            zos.putNextEntry(ZipEntry("mimetype"))
            zos.write("application/vnd.oasis.opendocument.text".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("content.xml"))
            zos.write("""<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"/>""".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/manifest.xml"))
            zos.write("""<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0"/>""".toByteArray())
            zos.closeEntry()
        }
        val odtReport = validator.validateOutput(odtFile)
        assertEquals(ValidationOutcome.VERIFIED_WITH_WARNINGS, odtReport.outcome)
        assertTrue(odtReport.isValid)

        // Corrupt XLSX / PPTX / DOCX must FAIL
        val badXlsx = tempFolder.newFile("corrupt.xlsx").apply { writeText("not a zip") }
        assertEquals(ValidationOutcome.FAILED, validator.validateOutput(badXlsx).outcome)

        val badPptx = tempFolder.newFile("corrupt.pptx").apply { writeText("not a zip") }
        assertEquals(ValidationOutcome.FAILED, validator.validateOutput(badPptx).outcome)

        val badDocx = tempFolder.newFile("corrupt.docx").apply { writeText("not a zip") }
        assertEquals(ValidationOutcome.FAILED, validator.validateOutput(badDocx).outcome)

        // Separate archive validators: GZIP & TAR
        val goodGz = File(tempFolder.root, "payload.txt.gz")
        GZIPOutputStream(FileOutputStream(goodGz)).use { it.write("Compressed offline data".toByteArray()) }
        val goodGzReport = validator.validateOutput(goodGz)
        assertEquals(ValidationOutcome.VERIFIED, goodGzReport.outcome)
        assertTrue(goodGzReport.isValid)

        val badGz = tempFolder.newFile("broken.gz").apply { writeText("not gzip bytes") }
        assertEquals(ValidationOutcome.FAILED, validator.validateOutput(badGz).outcome)

        // Valid POSIX USTAR TAR (512-byte header with valid octal checksum + 1024 zero trailer)
        val goodTar = File(tempFolder.root, "archive.tar").apply {
            val header = ByteArray(512)
            "hello.txt".toByteArray().copyInto(header, 0)
            "0000644\u0000".toByteArray().copyInto(header, 100)
            "00000000005\u0000".toByteArray().copyInto(header, 124)
            "ustar\u000000".toByteArray().copyInto(header, 257)
            var sum = 0
            for (i in 0 until 512) {
                sum += if (i in 148..155) 32 else (header[i].toInt() and 0xFF)
            }
            val checksumStr = String.format("%06o\u0000 ", sum)
            checksumStr.toByteArray(Charsets.US_ASCII).copyInto(header, 148)
            val dataBlock = ByteArray(512)
            "hello".toByteArray().copyInto(dataBlock, 0)
            val trailer = ByteArray(1024)
            writeBytes(header + dataBlock + trailer)
        }
        val goodTarReport = validator.validateOutput(goodTar)
        assertEquals(ValidationOutcome.VERIFIED, goodTarReport.outcome)
        assertTrue(goodTarReport.isValid)

        val badTar = tempFolder.newFile("broken.tar").apply { writeText("short garbage") }
        assertEquals(ValidationOutcome.FAILED, validator.validateOutput(badTar).outcome)
    }

    // =========================================================================
    // 2. PHASE 1.2: INDEPENDENT MULTI-FILE BATCH VALIDATION
    // =========================================================================

    @Test
    fun validator_validateMultiFileOutputs_independentlyChecksEveryFile() = runBlocking {
        val pdf1 = createSamplePdf("batch_1.pdf", "Valid Page 1")
        val pdf2 = createSamplePdf("batch_2.pdf", "Valid Page 2")
        val corruptPdf = tempFolder.newFile("batch_bad.pdf").apply { writeText("CORRUPT_PDF") }

        val goodBatch = validator.validateMultiFileOutputs(listOf(pdf1, pdf2))
        assertEquals(ValidationOutcome.VERIFIED, goodBatch.outcome)
        assertTrue(goodBatch.isValid)
        assertEquals(2, goodBatch.perFileResults.size)
        assertTrue(goodBatch.perFileResults.all { it.outcome == ValidationOutcome.VERIFIED })

        // Critical regression test: valid first file + corrupt second file MUST fail overall
        val mixedBatch = validator.validateMultiFileOutputs(listOf(pdf1, corruptPdf))
        assertEquals(ValidationOutcome.FAILED, mixedBatch.outcome)
        assertFalse(mixedBatch.isValid)
        assertEquals(2, mixedBatch.perFileResults.size)
        assertEquals(ValidationOutcome.VERIFIED, mixedBatch.perFileResults[0].outcome)
        assertEquals(ValidationOutcome.FAILED, mixedBatch.perFileResults[1].outcome)
    }

    // =========================================================================
    // 3. PHASE 1.3: TRANSACTIONAL MULTI-FILE COMMIT WITH ROLLBACK
    // =========================================================================

    @Test
    fun sessionManager_transactionalCommit_rollsBackPartialWritesAndPreservesOriginalsOnFault() = runBlocking {
        val origPdf = createSamplePdf("original_source.pdf", "Keep Original Intact")
        val origBytesBefore = origPdf.readBytes()
        val origDoc = workspaceRepo.registerFileInWorkspace(origPdf, sourceTool = "IMPORT")

        val staged1 = sessionManager.createStagedFile("batch_part_1", "pdf")
        val staged2 = sessionManager.createStagedFile("batch_part_2", "pdf")
        createSamplePdf("tmp_p1.pdf", "Part 1").copyTo(staged1, overwrite = true)
        createSamplePdf("tmp_p2.pdf", "Part 2").copyTo(staged2, overwrite = true)

        val batchReport = validator.validateMultiFileOutputs(listOf(staged1, staged2))
        assertTrue(batchReport.isValid)

        val staged = StagedOutputResult(
            toolId = "SPLIT_PDF",
            toolTitle = "Split PDF",
            summary = "Split into 2 parts",
            stagedFiles = listOf(staged1, staged2),
            originalFile = origPdf,
            sourceDocId = origDoc.id,
            suggestedBaseName = "atomic_split_test",
            extension = "pdf",
            mimeType = "application/pdf",
            destinationKind = OutputDestinationKind.DOCUMENTS,
            validation = batchReport
        )

        var firstDestinationPath: File? = null
        val failedCommit = sessionManager.commitStagedOutput(
            staged = staged,
            preCommitFaultHookForTest = { idx, finalFile ->
                if (idx == 0) firstDestinationPath = finalFile
                if (idx == 1) throw IllegalStateException("Simulated disk fault on file #2")
            }
        )

        assertTrue("Expected transactional commit to fail on simulated fault", failedCommit.isFailure)
        assertNotNull(firstDestinationPath)
        assertFalse("First written destination file MUST be rolled back", firstDestinationPath!!.exists())
        assertTrue("Staged files should remain intact after failed commit for retry", staged1.exists() && staged2.exists())
        assertArrayEquals("Original source file must remain untouched", origBytesBefore, origPdf.readBytes())

        // Retry without fault: atomic commit succeeds for both files
        val retryCommit = sessionManager.commitStagedOutput(staged).getOrThrow()
        assertEquals(2, retryCommit.savedFiles.size)
        assertEquals(2, retryCommit.registeredDocs.size)
        assertTrue(retryCommit.savedFiles.all { it.exists() && it.length() > 0L })
        assertFalse("Staged files cleaned up after atomic commit", staged1.exists() || staged2.exists())
        assertArrayEquals(origBytesBefore, origPdf.readBytes())
    }

    // =========================================================================
    // 4. PHASE 1.6: NAMED TOOL PROFILES & STRICT CREDENTIAL REJECTION
    // =========================================================================

    @Test
    fun toolProfileStore_namedProfilesAndCredentialRejection() = runBlocking {
        toolProfileStore.resetAll()
        val created = toolProfileStore.saveNamedProfile(
            toolKey = ToolProfileKeys.WATERMARK,
            name = "Legal Draft Stamp",
            payloadJson = """{"text":"LEGAL DRAFT","opacity":0.25}"""
        )
        assertEquals("Legal Draft Stamp", created.name)

        val dup = toolProfileStore.duplicateNamedProfile(created.id, "Client Copy Stamp")
        assertNotNull(dup)
        assertEquals("Client Copy Stamp", dup?.name)
        assertEquals(2, toolProfileStore.snapshot().namedProfiles.size)

        toolProfileStore.deleteNamedProfile(created.id)
        assertEquals(1, toolProfileStore.snapshot().namedProfiles.size)

        // Reject sensitive credential payload even under an allowed tool key
        var threwPayload = false
        try {
            toolProfileStore.saveNamedProfile(
                toolKey = ToolProfileKeys.WATERMARK,
                name = "Leaky",
                payloadJson = """{"userPassword":"top-secret"}"""
            )
        } catch (_: IllegalArgumentException) {
            threwPayload = true
        }
        assertTrue("Expected sensitive payload rejection", threwPayload)
    }

    // =========================================================================
    // 5. PHASE 2: UNIVERSAL EDITING SESSION & CRASH RECOVERY
    // =========================================================================

    @Test
    fun editingSessionStore_persistsDraftsSnapshotsAndCrashRecovery() = runBlocking {
        val store1 = EditingSessionStore(context)
        val draft = store1.saveWorkingDraft(
            studioKind = EditingStudioKind.DOCUMENT,
            fileCategory = ExpandedFileCategory.WORD_DOC,
            title = "Annual Report Draft",
            formatExtension = "docx",
            sourceFilePath = "/tmp/report.docx",
            workingPayloadJson = """{"title":"Annual Report Draft","v":1}""",
            hasUnsavedChanges = true
        )
        val withSnap = store1.addVersionSnapshot(
            sessionId = draft.sessionId,
            label = "Milestone 1",
            summary = "120 words",
            payloadJson = """{"title":"Annual Report Draft","v":1}"""
        )
        assertNotNull(withSnap)
        assertEquals(1, withSnap?.versionSnapshots?.size)

        store1.recordExportOutput(draft.sessionId, "/tmp/report_v1.docx", isFinalCommit = false)

        // Simulate app restart by instantiating a fresh EditingSessionStore reading from disk
        val store2 = EditingSessionStore(context)
        val recovered = store2.getSessionById(draft.sessionId)
        assertNotNull(recovered)
        assertEquals("Annual Report Draft", recovered?.title)
        assertEquals(1, recovered?.versionSnapshots?.size)
        assertEquals("Milestone 1", recovered?.versionSnapshots?.first()?.label)
        assertTrue(recovered?.intermediateOutputPaths?.contains("/tmp/report_v1.docx") == true)

        store2.deleteSession(draft.sessionId)
    }

    // =========================================================================
    // 6. PHASE 3: DOCUMENT STUDIO — DOCX ROUND-TRIP, PRESERVATION & PDF EXPORT
    // =========================================================================

    @Test
    fun richDocumentEngine_docxRoundTripPreservesPackageAndExportsPdfAndMarkdown() = runBlocking {
        val model = RichDocumentModel(
            title = "Forge Studio Architecture Spec",
            blocks = listOf(
                DocBlock.Paragraph(
                    runs = listOf(DocTextRun("Architecture Specification", bold = true, fontSizePt = 20f)),
                    headingLevel = 1
                ),
                DocBlock.Paragraph(
                    runs = listOf(
                        DocTextRun("Offline processing with "),
                        DocTextRun("non-destructive saving", bold = true, italic = true),
                        DocTextRun(" and full validation.")
                    )
                ),
                DocBlock.Table(
                    rows = listOf(
                        listOf("Module", "Status"),
                        listOf("Document Studio", "Active"),
                        listOf("Spreadsheet Studio", "Active")
                    ),
                    headerRow = true
                ),
                DocBlock.PageBreak(),
                DocBlock.Paragraph(
                    runs = listOf(DocTextRun("Appendix on Page Two")),
                    headingLevel = 2
                )
            ),
            pageSettings = DocPageSettings(headerText = "Forge Studio 2.1", footerText = "Offline Spec", showPageNumbers = true)
        )

        val docx1 = File(tempFolder.root, "spec_v1.docx")
        richDocEngine.exportToDocx(model, docx1).getOrThrow()

        val report1 = validator.validateOutput(docx1)
        assertEquals(ValidationOutcome.VERIFIED, report1.outcome)
        assertEquals(PreviewAdapterKind.RICH_DOCUMENT, report1.previewKind)

        // Inject an untouched custom OOXML entry to verify package preservation on edit + re-export
        val docxWithCustom = File(tempFolder.root, "spec_with_custom.docx")
        injectExtraZipEntry(docx1, docxWithCustom, "customXml/item1.xml", "<custom><author>Forge</author></custom>")

        val reloaded = richDocEngine.loadDocument(docxWithCustom).getOrThrow()
        assertTrue("Should track untouched preserved package entry", reloaded.preservedZipEntryNames.contains("customXml/item1.xml"))
        assertTrue(reloaded.blocks.any { it is DocBlock.Table })
        assertTrue(reloaded.blocks.any { it is DocBlock.PageBreak })
        assertTrue(reloaded.toPlainText().contains("Architecture Specification"))

        // Modify and re-export DOCX
        val edited = reloaded.copy(
            blocks = reloaded.blocks + DocBlock.Paragraph(runs = listOf(DocTextRun("Edited offline paragraph")))
        )
        val docx2 = File(tempFolder.root, "spec_v2.docx")
        richDocEngine.exportToDocx(edited, docx2).getOrThrow()

        ZipFile(docx2).use { zf ->
            assertNotNull("Untouched customXml/item1.xml must be preserved!", zf.getEntry("customXml/item1.xml"))
            assertNotNull(zf.getEntry("word/document.xml"))
        }
        val reloaded2 = richDocEngine.loadDocument(docx2).getOrThrow()
        assertTrue(reloaded2.toPlainText().contains("Edited offline paragraph"))

        // Real paginated visual rendering
        val pageBitmaps = richDocEngine.renderDocumentPages(edited, targetWidthPx = 640, maxPages = 6)
        assertTrue("Expected at least 2 rendered pages due to PageBreak", pageBitmaps.size >= 2)
        assertTrue(pageBitmaps.all { it.width == 640 && it.height > 200 })

        // Export to PDF & validate
        val exportedPdf = File(tempFolder.root, "spec_v2.pdf")
        richDocEngine.exportToPdf(edited, exportedPdf).getOrThrow()
        val pdfReport = validator.validateOutput(exportedPdf, expectedMinPages = 2)
        assertEquals(ValidationOutcome.VERIFIED, pdfReport.outcome)

        // Export to Markdown & reload
        val exportedMd = File(tempFolder.root, "spec_v2.md")
        richDocEngine.exportToMarkdown(edited, exportedMd).getOrThrow()
        val mdReloaded = richDocEngine.loadDocument(exportedMd).getOrThrow()
        assertTrue(mdReloaded.toPlainText().contains("Architecture Specification"))
    }

    // =========================================================================
    // 7. PHASE 4: SPREADSHEET STUDIO — FORMULAS, CSV, XLSX ROUND-TRIP & PDF
    // =========================================================================

    @Test
    fun spreadsheetStudioEngine_formulaEvaluationCsvAndXlsxRoundTripAndPdfExport() = runBlocking {
        var sheet = WorksheetModel(name = "Q1_Budget", rowCount = 12, colCount = 6)
            .withCell(0, 0, CellData("Category", style = CellStyle(bold = true)))
            .withCell(0, 1, CellData("Amount", style = CellStyle(bold = true)))
            .withCell(0, 2, CellData("Tier", style = CellStyle(bold = true)))
            .withCell(1, 0, CellData("Hardware"))
            .withCell(1, 1, CellData("120"))
            .withCell(1, 2, CellData("=IF(B2>100,\"High\",\"Low\")"))
            .withCell(2, 0, CellData("Software"))
            .withCell(2, 1, CellData("80"))
            .withCell(2, 2, CellData("=IF(B3>100,\"High\",\"Low\")"))
            .withCell(3, 0, CellData("Cloud"))
            .withCell(3, 1, CellData("40"))
            .withCell(3, 2, CellData("=CONCAT(A4,\"-\",\"OK\")"))
            .withCell(4, 0, CellData("Total"))
            .withCell(4, 1, CellData("=SUM(B2:B4)"))
            .withCell(5, 0, CellData("Average"))
            .withCell(5, 1, CellData("=AVERAGE(B2:B4)"))
            .withCell(6, 0, CellData("Min/Max/Count"))
            .withCell(6, 1, CellData("=MIN(B2:B4)"))
            .withCell(6, 2, CellData("=MAX(B2:B4)"))
            .withCell(6, 3, CellData("=COUNT(B2:B4)"))
            .withCell(7, 0, CellData("Round/Abs"))
            .withCell(7, 1, CellData("=ROUND(B2/7,2)"))
            .withCell(7, 2, CellData("=ABS(-42)"))
            .withCell(8, 0, CellData("DivZero"))
            .withCell(8, 1, CellData("=10/0"))
            .withCell(9, 0, CellData("CycleA"))
            .withCell(9, 1, CellData("=C10"))
            .withCell(9, 2, CellData("=B10"))
            .copy(mergedRanges = listOf(MergedCellRange(0, 3, 0, 4)))

        val sheet2 = WorksheetModel(name = "Notes", rowCount = 4, colCount = 3)
            .withCell(0, 0, CellData("Prepared Offline, \"Verified\""))

        val wb = SpreadsheetFormulaEngine.recalculateWorkbook(
            SpreadsheetWorkbook(title = "Budget2026", sheets = listOf(sheet, sheet2))
        )
        val evalSheet = wb.sheets[0]
        assertEquals(240.0, evalSheet.cellAt(4, 1).numericValue!!, 0.001)
        assertEquals(80.0, evalSheet.cellAt(5, 1).numericValue!!, 0.001)
        assertEquals(40.0, evalSheet.cellAt(6, 1).numericValue!!, 0.001)
        assertEquals(120.0, evalSheet.cellAt(6, 2).numericValue!!, 0.001)
        assertEquals(3.0, evalSheet.cellAt(6, 3).numericValue!!, 0.001)
        assertEquals("High", evalSheet.cellAt(1, 2).computedValue)
        assertEquals("Low", evalSheet.cellAt(2, 2).computedValue)
        assertEquals("Cloud-OK", evalSheet.cellAt(3, 2).computedValue)
        assertEquals(17.14, evalSheet.cellAt(7, 1).numericValue!!, 0.001)
        assertEquals(42.0, evalSheet.cellAt(7, 2).numericValue!!, 0.001)
        assertEquals("#DIV/0!", evalSheet.cellAt(8, 1).errorCode)
        assertEquals("#CYCLE!", evalSheet.cellAt(9, 1).errorCode)

        // Export multi-sheet XLSX & validate
        val xlsx1 = File(tempFolder.root, "budget.xlsx")
        spreadsheetEngine.exportToXlsx(wb, xlsx1).getOrThrow()
        val xlsxReport = validator.validateOutput(xlsx1)
        assertEquals(ValidationOutcome.VERIFIED, xlsxReport.outcome)
        assertEquals(PreviewAdapterKind.SPREADSHEET, xlsxReport.previewKind)

        // Package preservation test
        val xlsxWithCustom = File(tempFolder.root, "budget_custom.xlsx")
        injectExtraZipEntry(xlsx1, xlsxWithCustom, "xl/theme/customTheme.xml", "<a:theme name=\"Forge\"/>")
        val reloadedWb = spreadsheetEngine.loadWorkbook(xlsxWithCustom).getOrThrow()
        assertEquals(2, reloadedWb.sheets.size)
        assertEquals("Q1_Budget", reloadedWb.sheets[0].name)
        assertEquals("Notes", reloadedWb.sheets[1].name)
        assertEquals("=SUM(B2:B4)", reloadedWb.sheets[0].cellAt(4, 1).rawInput)
        assertEquals(240.0, reloadedWb.sheets[0].cellAt(4, 1).numericValue!!, 0.001)
        assertTrue(reloadedWb.preservedZipEntryNames.contains("xl/theme/customTheme.xml"))

        val xlsx2 = File(tempFolder.root, "budget_reexported.xlsx")
        spreadsheetEngine.exportToXlsx(reloadedWb, xlsx2).getOrThrow()
        ZipFile(xlsx2).use { zf ->
            assertNotNull("Untouched xl/theme/customTheme.xml must be preserved", zf.getEntry("xl/theme/customTheme.xml"))
        }

        // CSV quoting/comma round-trip on Sheet 2 ("Notes")
        val csvFile = File(tempFolder.root, "notes.csv")
        spreadsheetEngine.exportToCsv(wb, csvFile, sheetIndex = 1).getOrThrow()
        val reloadedCsv = spreadsheetEngine.loadWorkbook(csvFile).getOrThrow()
        assertEquals("Prepared Offline, \"Verified\"", reloadedCsv.activeSheet.cellAt(0, 0).rawInput)

        // PDF report export & validate
        val pdfFile = File(tempFolder.root, "budget.pdf")
        spreadsheetEngine.exportToPdf(wb, pdfFile).getOrThrow()
        val pdfReport = validator.validateOutput(pdfFile, expectedMinPages = 1)
        assertEquals(ValidationOutcome.VERIFIED, pdfReport.outcome)
    }

    // =========================================================================
    // 8. PHASE 5: PRESENTATION STUDIO — PPTX ROUND-TRIP, BITMAP, PDF & PNG
    // =========================================================================

    @Test
    fun presentationStudioEngine_pptxRoundTripSlideRenderPdfAndPngExport() = runBlocking {
        val deck = PresentationDeck(
            title = "Forge Studio 2.1 Launch",
            aspectRatio = SlideAspectRatio.WIDESCREEN_16_9,
            slides = listOf(
                SlideModel(
                    layoutPreset = SlideLayoutPreset.TITLE,
                    backgroundColorArgb = 0xFF0F172AL,
                    elements = listOf(
                        SlideElement.TextBox(
                            x = 0.08f, y = 0.25f, width = 0.84f, height = 0.22f,
                            text = "Forge Studio 2.1",
                            fontSizePt = 36f, bold = true, textColorArgb = 0xFFFFFFFFL
                        ),
                        SlideElement.Shape(
                            x = 0.08f, y = 0.55f, width = 0.28f, height = 0.14f,
                            kind = SlideShapeKind.ROUNDED_RECT,
                            fillColorArgb = 0xFF2563EBL,
                            labelText = "Offline Native"
                        )
                    ),
                    speakerNotes = "Welcome attendees to the offline multi-format demo."
                ),
                SlideModel(
                    layoutPreset = SlideLayoutPreset.TITLE_BODY,
                    backgroundColorArgb = 0xFFFFFFFFL,
                    elements = listOf(
                        SlideElement.TextBox(
                            x = 0.08f, y = 0.10f, width = 0.84f, height = 0.16f,
                            text = "Key Capabilities",
                            fontSizePt = 28f, bold = true
                        ),
                        SlideElement.TextBox(
                            x = 0.08f, y = 0.30f, width = 0.84f, height = 0.50f,
                            text = "• Word DOCX\n• Excel XLSX & CSV\n• PowerPoint PPTX",
                            fontSizePt = 18f
                        )
                    ),
                    speakerNotes = "Highlight formula evaluation and non-destructive validation."
                )
            )
        )

        val pptx1 = File(tempFolder.root, "launch_v1.pptx")
        presentationEngine.exportToPptx(deck, pptx1).getOrThrow()
        val pptxReport = validator.validateOutput(pptx1)
        assertEquals(ValidationOutcome.VERIFIED, pptxReport.outcome)
        assertEquals(PreviewAdapterKind.PRESENTATION, pptxReport.previewKind)

        // Preserve untouched package part on reload + edit + re-export
        val pptxWithCustom = File(tempFolder.root, "launch_custom.pptx")
        injectExtraZipEntry(pptx1, pptxWithCustom, "ppt/theme/customTheme.xml", "<a:theme name=\"DeckTheme\"/>")

        val reloadedDeck = presentationEngine.loadPresentation(pptxWithCustom).getOrThrow()
        assertEquals(2, reloadedDeck.slides.size)
        assertTrue(reloadedDeck.preservedZipEntryNames.contains("ppt/theme/customTheme.xml"))
        assertTrue(reloadedDeck.slides[0].speakerNotes.contains("offline multi-format demo"))

        val pptx2 = File(tempFolder.root, "launch_v2.pptx")
        presentationEngine.exportToPptx(reloadedDeck, pptx2).getOrThrow()
        ZipFile(pptx2).use { zf ->
            assertNotNull("Untouched ppt/theme/customTheme.xml must be preserved", zf.getEntry("ppt/theme/customTheme.xml"))
        }

        // Visual bitmap render
        val slideBmp = presentationEngine.renderSlideBitmap(reloadedDeck.slides[0], reloadedDeck.aspectRatio, widthPx = 640)
        assertEquals(640, slideBmp.width)
        assertEquals(360, slideBmp.height)

        // PDF deck export & validate
        val deckPdf = File(tempFolder.root, "launch_deck.pdf")
        presentationEngine.exportToPdf(reloadedDeck, deckPdf).getOrThrow()
        val deckPdfReport = validator.validateOutput(deckPdf, expectedMinPages = 2)
        assertEquals(ValidationOutcome.VERIFIED, deckPdfReport.outcome)
        assertEquals(2, deckPdfReport.pageCount)

        // Multi-PNG export + multi-file validation
        val pngDir = tempFolder.newFolder("slide_pngs")
        val pngFiles = presentationEngine.exportSlidesToPngs(reloadedDeck, pngDir, "launch").getOrThrow()
        assertEquals(2, pngFiles.size)
        val pngBatchReport = validator.validateMultiFileOutputs(pngFiles)
        assertEquals(ValidationOutcome.VERIFIED, pngBatchReport.outcome)
        assertEquals(2, pngBatchReport.perFileResults.size)
    }

    // =========================================================================
    // 9. PHASE 6: CROSS-FORMAT WORKFLOWS (CSV->XLSX->PDF, DOCX->PDF, PPTX->PDF, PDF->CSV)
    // =========================================================================

    @Test
    fun workflowEngine_executesMultiFormatOfficeCrossStudioPipelines() = runBlocking {
        val workflowEngine = WorkflowEngine(
            pageEngine = PdfPageEngine(),
            optSecEngine = PdfOptimizeSecurityEngine(),
            signCleanEngine = PdfSignPersonalizeCleanupEngine(),
            imageEngine = ImageStudioEngine(),
            videoEngine = VideoStudioEngine(),
            audioEngine = AudioStudioEngine(),
            docTextEngine = DocumentTextStudioEngine(),
            fileUtilsEngine = FileUtilitiesEngine(),
            richDocEngine = richDocEngine,
            spreadsheetEngine = spreadsheetEngine,
            presentationEngine = presentationEngine,
            editFormEngine = PdfEditAndFormEngine()
        )

        // 1. Spreadsheet pipeline: CSV -> XLSX -> PDF
        val csvInput = tempFolder.newFile("sales.csv").apply {
            writeText("Item,Qty,Price\nNotebook,4,12.5\nPen,10,1.5\n")
        }
        val sheetSteps = listOf(
            WorkflowStepConfig("s1", WorkflowStepType.SHEET_CSV_TO_XLSX),
            WorkflowStepConfig("s2", WorkflowStepType.SHEET_TO_PDF)
        )
        assertTrue(workflowEngine.validatePipeline("SPREADSHEET", sheetSteps).isValid)
        val sheetRes = workflowEngine.executeWorkflow(
            inputFile = csvInput,
            inputCategory = "SPREADSHEET",
            steps = sheetSteps,
            tempFileProvider = { p, ext -> File(tempFolder.root, "${p}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { b, ext -> File(tempFolder.root, "${b}_sheet.$ext") }
        ).getOrThrow()
        assertEquals("pdf", sheetRes.outputFile.extension)
        assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(sheetRes.outputFile).outcome)

        // 2. Document pipeline: DOCX -> PDF -> Watermark
        val docxInput = File(tempFolder.root, "brief.docx")
        richDocEngine.exportToDocx(RichDocumentModel(title = "Client Brief"), docxInput).getOrThrow()
        val docSteps = listOf(
            WorkflowStepConfig("d1", WorkflowStepType.DOC_TO_PDF),
            WorkflowStepConfig("d2", WorkflowStepType.PDF_WATERMARK, param1 = "APPROVED")
        )
        val docRes = workflowEngine.executeWorkflow(
            inputFile = docxInput,
            inputCategory = "DOCUMENT",
            steps = docSteps,
            tempFileProvider = { p, ext -> File(tempFolder.root, "${p}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { b, ext -> File(tempFolder.root, "${b}_doc.$ext") }
        ).getOrThrow()
        assertEquals("pdf", docRes.outputFile.extension)
        assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(docRes.outputFile).outcome)

        // 3. Presentation pipeline: PPTX -> PDF
        val pptxInput = File(tempFolder.root, "summary.pptx")
        presentationEngine.exportToPptx(PresentationDeck(title = "Summary Deck"), pptxInput).getOrThrow()
        val slideSteps = listOf(WorkflowStepConfig("p1", WorkflowStepType.SLIDE_PPTX_TO_PDF))
        val slideRes = workflowEngine.executeWorkflow(
            inputFile = pptxInput,
            inputCategory = "PRESENTATION",
            steps = slideSteps,
            tempFileProvider = { p, ext -> File(tempFolder.root, "${p}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { b, ext -> File(tempFolder.root, "${b}_deck.$ext") }
        ).getOrThrow()
        assertEquals("pdf", slideRes.outputFile.extension)
        assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(slideRes.outputFile).outcome)

        // 4. PDF -> CSV pipeline
        val tabularPdf = createSamplePdf("table.pdf", "Product  Units  Revenue")
        val pdfToCsvSteps = listOf(WorkflowStepConfig("c1", WorkflowStepType.PDF_TO_CSV))
        val csvRes = workflowEngine.executeWorkflow(
            inputFile = tabularPdf,
            inputCategory = "PDF",
            steps = pdfToCsvSteps,
            tempFileProvider = { p, ext -> File(tempFolder.root, "${p}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { b, ext -> File(tempFolder.root, "${b}_extract.$ext") }
        ).getOrThrow()
        assertEquals("csv", csvRes.outputFile.extension)
        assertTrue(csvRes.outputFile.readText().contains("Product"))
        assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(csvRes.outputFile).outcome)
    }
}
