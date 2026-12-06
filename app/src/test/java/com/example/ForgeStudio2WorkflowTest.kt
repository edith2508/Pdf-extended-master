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
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ForgeStudio2WorkflowTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: PdfMasterDatabase
    private lateinit var settingsStore: SettingsStore
    private lateinit var toolProfileStore: ToolProfileStore
    private lateinit var workspaceRepo: WorkspaceRepository
    private lateinit var validator: UniversalOutputValidator
    private lateinit var sessionManager: StudioSessionManager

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

    @Test
    fun outputValidator_validatesPdfDocxZipAndRejectsCorruptAndZipSlip() = runBlocking {
        // 1. Valid PDF
        val origPdf = createSamplePdf("source.pdf", "Quarterly Budget 2026")
        val outPdf = createSamplePdf("output.pdf", "Quarterly Budget 2026 Revised")
        val pdfReport = validator.validateOutput(outPdf, originalFile = origPdf, expectedMinPages = 1)
        assertTrue(pdfReport.isValid)
        assertEquals(PreviewAdapterKind.PDF, pdfReport.previewKind)
        assertEquals(1, pdfReport.pageCount)

        // 2. Redaction zero-text verification fails when selectable text still exists on page 0
        val unredactedCheck = validator.validateOutput(
            outPdf,
            verifyRedactionRasterizedPages = setOf(0)
        )
        assertEquals(false, unredactedCheck.redactionTextRemovedVerified)
        assertFalse(unredactedCheck.isValid)

        // 3. Corrupt / empty file rejected
        val emptyPdf = tempFolder.newFile("empty.pdf")
        val emptyReport = validator.validateOutput(emptyPdf)
        assertFalse(emptyReport.isValid)

        val garbagePdf = tempFolder.newFile("garbage.pdf").apply { writeText("NOT_A_PDF") }
        val garbageReport = validator.validateOutput(garbagePdf)
        assertFalse(garbageReport.isValid)

        // 4. Valid DOCX via DocumentTextStudioEngine
        val docEngine = DocumentTextStudioEngine()
        val docxFile = File(tempFolder.root, "memo.docx")
        docEngine.exportTextToDocx("Forge Studio 2.0 Memo\nOffline verified.", docxFile, "Memo").getOrThrow()
        val docxReport = validator.validateOutput(docxFile)
        assertTrue(docxReport.isValid)
        assertEquals(PreviewAdapterKind.RICH_DOCUMENT, docxReport.previewKind)

        // 5. Valid ZIP vs malicious Zip Slip archive
        val fileUtils = FileUtilitiesEngine()
        val goodZip = File(tempFolder.root, "good.zip")
        fileUtils.createZipArchive(listOf(origPdf), goodZip).getOrThrow()
        val goodZipReport = validator.validateOutput(goodZip)
        assertTrue(goodZipReport.isValid)
        assertEquals(PreviewAdapterKind.ARCHIVE, goodZipReport.previewKind)

        val evilZip = File(tempFolder.root, "zipslip.zip")
        ZipOutputStream(FileOutputStream(evilZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../../escaped.txt"))
            zos.write("malicious".toByteArray())
            zos.closeEntry()
        }
        val evilZipReport = validator.validateOutput(evilZip)
        assertFalse(evilZipReport.isValid)
    }

    @Test
    fun toolProfileStore_persistsResetsAppliesNamingAndRejectsSensitiveCredentials() = runBlocking {
        toolProfileStore.resetAll()

        // Update reusable non-sensitive profiles
        toolProfileStore.update(ToolProfileKeys.WATERMARK) { snap ->
            snap.copy(watermark = snap.watermark.copy(text = "INTERNAL REVIEW", opacity = 0.35f))
        }
        toolProfileStore.update(ToolProfileKeys.NAMING) { snap ->
            snap.copy(naming = NamingConventionProfile(defaultPrefix = "Acme", defaultSuffix = "v2"))
        }

        val snap = toolProfileStore.snapshot()
        assertEquals("INTERNAL REVIEW", snap.watermark.text)
        assertTrue(ToolProfileKeys.WATERMARK in snap.savedKeys)
        assertTrue(ToolProfileKeys.NAMING in snap.savedKeys)
        assertEquals("Acme_Contract_v2", toolProfileStore.applyNamingConvention("Contract", snap.naming))

        // Reset a single profile while keeping others intact
        toolProfileStore.resetProfile(ToolProfileKeys.WATERMARK)
        val afterPartialReset = toolProfileStore.snapshot()
        assertEquals("CONFIDENTIAL", afterPartialReset.watermark.text)
        assertFalse(ToolProfileKeys.WATERMARK in afterPartialReset.savedKeys)
        assertTrue(ToolProfileKeys.NAMING in afterPartialReset.savedKeys)

        // Security invariant: sensitive credential keys must NEVER be cached
        for (forbiddenKey in listOf("PROTECT_PDF", "UNLOCK_PDF", "SIGN_PDF", "password")) {
            var threw = false
            try {
                toolProfileStore.update(forbiddenKey) { it }
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException for sensitive key $forbiddenKey", threw)
        }

        toolProfileStore.resetAll()
        assertTrue(toolProfileStore.snapshot().savedKeys.isEmpty())
    }

    @Test
    fun sessionManager_stagesValidatesCommitsNonDestructivelyAndTracksLineage() = runBlocking {
        toolProfileStore.resetAll()
        val originalPdf = createSamplePdf("original_contract.pdf", "Original Contract Body")
        val originalBytesBefore = originalPdf.readBytes()
        val registeredOrig = workspaceRepo.registerFileInWorkspace(originalPdf, sourceTool = "IMPORT")
        sessionManager.setActiveDocument(registeredOrig)

        // Compatible active file lookup
        assertNotNull(sessionManager.compatibleActiveDocumentFor(setOf(ExpandedFileCategory.PDF)))
        assertNull(sessionManager.compatibleActiveDocumentFor(setOf(ExpandedFileCategory.IMAGE)))

        // Stage a processed copy in temp storage
        val stagedFile = sessionManager.createStagedFile("contract_stamped", "pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.save(stagedFile)
        }
        val report = validator.validateOutput(stagedFile, originalFile = originalPdf, expectedMinPages = 1)
        assertTrue(report.isValid)

        val staged = StagedOutputResult(
            toolId = PdfToolId.WATERMARK_PDF.name,
            toolTitle = "Watermark PDF",
            summary = "Stamped watermark on 1 page",
            stagedFiles = listOf(stagedFile),
            originalFile = originalPdf,
            sourceDocId = registeredOrig.id,
            suggestedBaseName = "original_contract_watermarked",
            extension = "pdf",
            mimeType = "application/pdf",
            destinationKind = OutputDestinationKind.DOCUMENTS,
            validation = report
        )

        val committed = sessionManager.commitStagedOutput(staged).getOrThrow()
        assertEquals(1, committed.savedFiles.size)
        val savedFinal = committed.savedFiles.first()
        assertTrue(savedFinal.exists() && savedFinal.length() > 0L)
        assertNotEquals(originalPdf.canonicalPath, savedFinal.canonicalPath)
        assertArrayEquals(originalBytesBefore, originalPdf.readBytes()) // Original untouched
        assertFalse("Staged temp file should be cleaned up after commit", stagedFile.exists())

        val primaryDoc = committed.registeredDocs.first()
        val state = sessionManager.state.value
        assertEquals(primaryDoc.id, state.activeDocument?.id)
        val lineage = state.lineageByOutputDocId[primaryDoc.id]
        assertNotNull(lineage)
        assertEquals(registeredOrig.id, lineage?.parentDocId)
        assertEquals("Watermark PDF", lineage?.toolTitle)

        // Dismiss cleanup deletes abandoned staged file
        val abandoned = sessionManager.createStagedFile("abandoned", "txt").apply { writeText("temp") }
        val dummyInvalid = OutputValidationReport(
            isValid = false,
            formatLabel = "TXT",
            previewKind = PreviewAdapterKind.DOCUMENT_TEXT,
            checks = listOf(ValidationCheckItem("Test", "Intentional fail", ValidationCheckStatus.FAIL))
        )
        val failedStaged = StagedOutputResult(
            toolId = "TEST",
            toolTitle = "Test",
            summary = "Invalid",
            stagedFiles = listOf(abandoned),
            suggestedBaseName = "bad",
            extension = "txt",
            mimeType = "text/plain",
            validation = dummyInvalid
        )
        assertTrue(sessionManager.commitStagedOutput(failedStaged).isFailure)
        sessionManager.dismissReviewAndCleanup(failedStaged)
        assertFalse(abandoned.exists())
    }

    @Test
    fun workflowEngine_validatesAndExecutesExpandedCrossStudioPipelines() = runBlocking {
        val workflowEngine = WorkflowEngine(
            pageEngine = PdfPageEngine(),
            optSecEngine = PdfOptimizeSecurityEngine(),
            signCleanEngine = PdfSignPersonalizeCleanupEngine(),
            imageEngine = ImageStudioEngine(),
            videoEngine = VideoStudioEngine(),
            audioEngine = AudioStudioEngine(),
            docTextEngine = DocumentTextStudioEngine(),
            fileUtilsEngine = FileUtilitiesEngine()
        )

        // 1. Validate incompatible pipeline rejected
        val invalid = workflowEngine.validatePipeline(
            inputCategory = "AUDIO",
            steps = listOf(WorkflowStepConfig("s1", WorkflowStepType.PDF_COMPRESS))
        )
        assertFalse(invalid.isValid)

        // 2. End-to-end cross-studio pipeline: Document (TXT) -> Clean Text -> Export PDF -> Watermark -> Pack ZIP
        val inputTxt = tempFolder.newFile("draft.txt").apply {
            writeText("Line One  \nLine One\n\nForge Studio 2.0 offline workflow test.")
        }
        val docSteps = listOf(
            WorkflowStepConfig("1", WorkflowStepType.DOC_CLEAN_TEXT),
            WorkflowStepConfig("2", WorkflowStepType.DOC_TO_PDF),
            WorkflowStepConfig("3", WorkflowStepType.PDF_WATERMARK, param1 = "VERIFIED"),
            WorkflowStepConfig("4", WorkflowStepType.ANY_TO_ZIP)
        )
        val docValidation = workflowEngine.validatePipeline("DOCUMENT", docSteps)
        assertTrue(docValidation.isValid)
        assertEquals("ARCHIVE", docValidation.outputCategory)

        val docResult = workflowEngine.executeWorkflow(
            inputFile = inputTxt,
            inputCategory = "DOCUMENT",
            steps = docSteps,
            tempFileProvider = { prefix, ext -> File(tempFolder.root, "${prefix}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { base, ext -> File(tempFolder.root, "${base}_final.$ext") }
        ).getOrThrow()

        assertEquals(4, docResult.stepsExecuted)
        assertTrue(docResult.outputFile.exists() && docResult.outputFile.extension == "zip")
        assertTrue(validator.validateOutput(docResult.outputFile).isValid)

        // 3. Audio pipeline: WAV -> Trim Silence -> Normalize -> Pack ZIP
        val audioEngine = AudioStudioEngine()
        val sampleRate = 16000
        val pcm = ShortArray(sampleRate) { i ->
            if (i < 2000 || i > sampleRate - 2000) 0
            else (sin(2.0 * PI * 440.0 * i / sampleRate) * 10000.0).toInt().toShort()
        }
        val wavIn = File(tempFolder.root, "voice.wav")
        audioEngine.writeWavPcm(PcmAudioBuffer(sampleRate = sampleRate, channels = 1, samples = pcm), wavIn)

        val audioSteps = listOf(
            WorkflowStepConfig("a1", WorkflowStepType.AUD_TRIM_SILENCE),
            WorkflowStepConfig("a2", WorkflowStepType.AUD_NORMALIZE),
            WorkflowStepConfig("a3", WorkflowStepType.ANY_TO_ZIP)
        )
        val audioResult = workflowEngine.executeWorkflow(
            inputFile = wavIn,
            inputCategory = "AUDIO",
            steps = audioSteps,
            tempFileProvider = { prefix, ext -> File(tempFolder.root, "${prefix}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { base, ext -> File(tempFolder.root, "${base}_final.$ext") }
        ).getOrThrow()

        assertEquals(3, audioResult.stepsExecuted)
        assertTrue(audioResult.outputFile.exists() && audioResult.outputFile.length() > 100L)
        assertTrue(validator.validateOutput(audioResult.outputFile).isValid)
    }

    @Test
    fun capabilityRegistry_enforcesSensitiveFlagsAndCompatibleDiscovery() {
        val protectReg = StudioCapabilityRegistry.registrationFor(PdfToolId.PROTECT_PDF.name)
        assertNotNull(protectReg)
        assertTrue(protectReg!!.storesSensitiveCredentials)
        assertFalse(protectReg.supportsReusableProfile)

        val watermarkReg = StudioCapabilityRegistry.registrationFor(PdfToolId.WATERMARK_PDF.name)
        assertNotNull(watermarkReg)
        assertFalse(watermarkReg!!.storesSensitiveCredentials)
        assertTrue(watermarkReg.supportsReusableProfile)

        val pdfTools = StudioCapabilityRegistry.compatibleToolsForFile("agreement.pdf")
        assertTrue(pdfTools.any { it.id == "pdf_${PdfToolId.COMPRESS_PDF.name}" })
        assertTrue(pdfTools.any { it.id == "util_zip" })

        assertTrue(StudioCapabilityRegistry.futureStudios.isNotEmpty())
        assertTrue(StudioCapabilityRegistry.compatibleToolsForFile("budget.xlsx").any { it.id == "sheet_workbook" })
        assertTrue(StudioCapabilityRegistry.compatibleToolsForFile("pitch.pptx").any { it.id == "slide_deck" })
    }
}
