package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.PdfMasterDatabase
import com.example.data.local.SettingsStore
import com.example.data.local.WorkspaceRepository
import com.example.domain.model.*
import com.example.engine.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ForgeStudio24CreativeAndProductivityTest {

    private lateinit var app: Application
    private lateinit var workDir: File
    private lateinit var resourceManager: MediaResourceManager
    private lateinit var imageEngine: ImageStudioEngine
    private lateinit var validator: UniversalOutputValidator
    private lateinit var imageCompositor: ImageLayerCompositor
    private lateinit var videoTimelineEngine: VideoTimelineEngine
    private lateinit var audioEngine: AudioStudioEngine
    private lateinit var audioMultitrackEngine: AudioMultitrackEngine

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
        workDir = File(app.cacheDir, "fs24_test_${System.nanoTime()}").apply { mkdirs() }
        resourceManager = MediaResourceManager(app)
        imageEngine = ImageStudioEngine()
        audioEngine = AudioStudioEngine()
        validator = UniversalOutputValidator(audioEngine = audioEngine)
        imageCompositor = ImageLayerCompositor(imageEngine, validator, resourceManager)
        videoTimelineEngine = VideoTimelineEngine(VideoStudioEngine(), resourceManager)
        audioMultitrackEngine = AudioMultitrackEngine(audioEngine, resourceManager)
    }

    private fun createSolidPng(name: String, width: Int, height: Int, color: Int): File {
        val f = File(workDir, name)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f
    }

    private fun createSineWav(
        name: String,
        durationMs: Long = 1000L,
        freqHz: Double = 440.0,
        amplitude: Float = 0.5f,
        sampleRate: Int = 22050,
        channels: Int = 1
    ): File {
        val frames = ((durationMs * sampleRate) / 1000L).toInt().coerceAtLeast(100)
        val samples = ShortArray(frames * channels)
        for (f in 0 until frames) {
            val v = (sin(2.0 * PI * freqHz * f / sampleRate) * amplitude * 32767.0).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            for (c in 0 until channels) samples[f * channels + c] = v
        }
        val out = File(workDir, name)
        audioEngine.writeWavPcm(PcmAudioBuffer(sampleRate, channels, samples), out)
        return out
    }

    // ---- 1. Professional Image Studio Tests ----

    @Test
    fun imageStudio_layersSelectionsMasksRetouchAndExport_succeedsAndValidates() = runBlocking {
        val basePng = createSolidPng("base_red.png", 160, 120, Color.rgb(220, 40, 40))
        val overlayPng = createSolidPng("overlay_blue.png", 160, 120, Color.rgb(30, 80, 230))

        var proj = ImageProjectModel.fromBaseImage(basePng.absolutePath, "StudioPhoto")
        assertEquals(1, proj.layers.size)

        // Add image layer, text layer, shape layer, duplicate, rename, group, reorder
        val blueLayer = ImageLayer(name = "Blue Overlay", kind = ImageLayerKind.RASTER_IMAGE, sourceFilePath = overlayPng.absolutePath)
        proj = imageCompositor.addLayer(proj, blueLayer)
        val blueId = proj.activeLayerId!!
        proj = imageCompositor.addLayer(proj, ImageLayer(name = "Title", kind = ImageLayerKind.TEXT, textContent = "FORGE 2.4"))
        proj = imageCompositor.addLayer(proj, ImageLayer(name = "Accent", kind = ImageLayerKind.SHAPE))
        proj = imageCompositor.duplicateLayer(proj, blueId)
        val dupId = proj.activeLayerId!!
        proj = imageCompositor.renameLayer(proj, dupId, "Blue Copy")
        proj = imageCompositor.updateLayer(proj, dupId) { it.copy(opacity = 0.5f, blendMode = ImageBlendMode.MULTIPLY) }
        proj = imageCompositor.groupLayers(proj, setOf(blueId, dupId), "Overlays")
        assertEquals(1, proj.groups.size)
        assertEquals(5, proj.layers.size)

        val beforeOrder = proj.layers.map { it.id }
        proj = imageCompositor.reorderLayer(proj, dupId, moveUp = false)
        assertNotEquals(beforeOrder, proj.layers.map { it.id })

        // Create selection, invert, expand, contract, apply as alpha mask to Blue Overlay
        val rectSel = ImageSelection(shape = SelectionShapeKind.RECTANGLE, rect = NormalizedRect(0.2f, 0.2f, 0.8f, 0.8f))
        proj = proj.copy(selection = rectSel)
        proj = imageCompositor.expandSelection(proj, 0.05f)
        val expandedSel = proj.selection!!
        assertTrue(expandedSel.rect.left < rectSel.rect.left && expandedSel.rect.right > rectSel.rect.right)
        proj = imageCompositor.expandSelection(proj, -0.05f)
        assertEquals(rectSel.rect.left, proj.selection!!.rect.left, 0.01f)
        proj = imageCompositor.invertSelection(proj)
        assertTrue(proj.selection!!.inverted)

        proj = imageCompositor.convertSelectionToMask(proj, blueId)
        assertTrue(proj.layers.first { it.id == blueId }.mask?.enabled == true)

        // Apply tonal adjustments (highlights/shadows/levels), perspective warp, and retouch spots
        val adjLayer = ImageLayer(
            name = "Tonal Grade",
            kind = ImageLayerKind.ADJUSTMENT,
            adjustments = LayerAdjustmentSpec(
                brightness = 8f,
                contrast = 1.1f,
                highlights = -12f,
                shadows = 15f,
                levelsBlack = 0.05f,
                levelsWhite = 0.95f,
                levelsGamma = 1.05f
            )
        )
        proj = imageCompositor.addLayer(proj, adjLayer).copy(
            perspective = PerspectiveWarpSpec(horizontalTilt = 0.05f, verticalTilt = 0.03f),
            retouchSpots = listOf(
                RetouchSpot(kind = RetouchKind.BLEMISH_HEAL, xRatio = 0.5f, yRatio = 0.5f, radiusRatio = 0.04f),
                RetouchSpot(kind = RetouchKind.RED_EYE, xRatio = 0.3f, yRatio = 0.3f, radiusRatio = 0.03f)
            )
        )

        // Render composite bitmap and verify valid dimensions
        val rendered = imageCompositor.renderComposite(proj, maxDimension = 160).getOrThrow()
        assertEquals(160, rendered.width)
        assertEquals(120, rendered.height)
        rendered.recycle()

        // Export to PNG, JPEG, and WebP and validate each with UniversalOutputValidator
        val pngOut = File(workDir, "layered_out.png")
        val jpgOut = File(workDir, "layered_out.jpg")
        val webpOut = File(workDir, "layered_out.webp")

        imageCompositor.exportLayeredProject(proj, pngOut, ImageExportOptions(ImageExportFormat.PNG, 100)).getOrThrow()
        imageCompositor.exportLayeredProject(proj, jpgOut, ImageExportOptions(ImageExportFormat.JPEG, 88)).getOrThrow()
        imageCompositor.exportLayeredProject(proj, webpOut, ImageExportOptions(ImageExportFormat.WEBP, 85)).getOrThrow()

        assertTrue(validator.validateOutput(pngOut, basePng).isValid)
        assertTrue(validator.validateOutput(jpgOut, basePng).isValid)
        assertTrue(validator.validateOutput(webpOut, basePng).isValid)
    }

    @Test
    fun imageStudio_batchProcessingWithCorruptFile_isolatesFailureAndPreservesValidOutputs() = runBlocking {
        val valid1 = createSolidPng("b1.png", 100, 80, Color.GREEN)
        val valid2 = createSolidPng("b2.png", 100, 80, Color.CYAN)
        val corrupt = File(workDir, "corrupt_img.png").apply { writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04)) }
        val outDir = File(workDir, "batch_img_out").apply { mkdirs() }

        val report = imageCompositor.batchProcessImages(
            sourceFiles = listOf(valid1, corrupt, valid2),
            outputDir = outDir,
            settings = BatchImageSettings(format = ImageExportFormat.JPEG, quality = 85, resizeMaxWidth = 80, watermarkText = "FORGE")
        )

        assertEquals(3, report.items.size)
        assertEquals(2, report.succeededCount)
        assertEquals(1, report.failedCount)
        assertFalse(report.allSucceededAndValidated)
        assertEquals(2, report.items.count { it.succeeded && it.validated && it.outputFile?.exists() == true })
        assertEquals(1, report.items.count { !it.succeeded })
    }

    // ---- 2. Professional Video Studio Timeline Tests ----

    @Test
    fun videoStudio_multiTrackTimelineOverlaysAndPreviewCompositor_workAccurately() = runBlocking {
        val dummyVidA = File(workDir, "clipA.mp4").apply { writeBytes(ByteArray(256) { 1 }) }
        val dummyVidB = File(workDir, "clipB.mp4").apply { writeBytes(ByteArray(256) { 2 }) }
        val logoPng = createSolidPng("logo.png", 40, 40, Color.YELLOW)

        var proj = VideoTimelineProject.fromInitialClip(dummyVidA.absolutePath, "Clip A", 6000L)
        proj = videoTimelineEngine.addVideoClip(proj, dummyVidB.absolutePath, "Clip B", 4000L)
        assertEquals(2, proj.videoTracks.first().clips.size)
        assertEquals(10_000L, proj.totalDurationMs)

        // Trim Clip A to 1000..5000 (4s) and split at playhead 2500ms
        val clipAId = proj.videoTracks.first().clips.first().id
        proj = videoTimelineEngine.trimVideoClip(proj, clipAId, 1000L, 5000L)
        proj = videoTimelineEngine.splitVideoClipAt(proj, clipAId, 2500L)
        assertEquals(3, proj.videoTracks.first().clips.size)

        // Reorder and add audio + text/image overlays
        val secondId = proj.videoTracks.first().clips[1].id
        proj = videoTimelineEngine.reorderVideoClip(proj, secondId, moveEarlier = true)
        assertEquals(secondId, proj.videoTracks.first().clips.first().id)

        proj = videoTimelineEngine.addTextOverlay(proj, "Opening Scene", startMs = 0L, durationMs = 3000L)
        proj = videoTimelineEngine.addImageOverlay(proj, logoPng.absolutePath, startMs = 500L, durationMs = 2500L)
        assertEquals(2, videoTimelineEngine.resolveActiveOverlaysAt(proj, 1000L).size)
        assertEquals(0, videoTimelineEngine.resolveActiveOverlaysAt(proj, 4000L).size)

        // Render preview frame at 1000ms (verifies compositor draws overlays cleanly even if codec frame unavailable in JVM)
        val preview = videoTimelineEngine.renderPreviewFrameAt(proj, 1000L, 320, 180).getOrThrow()
        assertEquals(320, preview.width)
        assertEquals(180, preview.height)
        preview.recycle()

        // Render on invalid/cancelled input fails cleanly and removes any partial output file
        val cancelledOut = File(workDir, "cancelled_render.mp4")
        val cancelRes = videoTimelineEngine.renderTimelineProject(proj, cancelledOut, isCancelled = { true })
        assertTrue(cancelRes.isFailure)
        assertFalse(cancelledOut.exists())
    }

    // ---- 3. Professional Multi-Track Audio Studio DAW Tests ----

    @Test
    fun audioStudio_multitrackDspMixingClippingDetectionAndWavExport_succeeds() = runBlocking {
        val toneLow = createSineWav("tone_220.wav", durationMs = 800L, freqHz = 220.0, amplitude = 0.45f)
        val toneHigh = createSineWav("tone_880.wav", durationMs = 800L, freqHz = 880.0, amplitude = 0.45f)

        var proj = AudioTimelineProject.fromInitialClip(toneLow.absolutePath, "Voice 1", 800L)
        proj = audioMultitrackEngine.addTrack(proj, "Harmony")
        val track2Id = proj.selectedTrackId
        proj = audioMultitrackEngine.addClipToTrack(proj, track2Id, toneHigh.absolutePath, "Harmony Clip", 800L, timelineStartMs = 200L)
        assertEquals(2, proj.tracks.size)
        assertEquals(1000L, proj.totalDurationMs)

        // Split clip on track 1 at 400ms
        val t1ClipId = proj.tracks[0].clips.first().id
        proj = audioMultitrackEngine.splitClipAt(proj, t1ClipId, 400L)
        assertEquals(2, proj.tracks[0].clips.size)

        // Apply real DSP chain on Track 1 (EQ + Noise Gate + Compressor + Reverb) and stereo pan on Track 2
        proj = audioMultitrackEngine.updateTrackEffects(proj, proj.tracks[0].id) {
            it.copy(noiseGateThreshold = 0.02f, eqLowDb = -3f, eqMidDb = 2f, eqHighDb = 3f, compressorThresholdDb = -14f, compressorRatio = 3f, reverbMix = 0.2f)
        }
        proj = audioMultitrackEngine.updateTrack(proj, track2Id) { it.copy(pan = 0.65f, volume = 0.85f) }

        // Verify fades modify edges smoothly
        val rawPcm = audioEngine.readWavPcm(toneLow)
        val faded = audioMultitrackEngine.applyFadesPcm(rawPcm, fadeInMs = 150L, fadeOutMs = 150L)
        assertTrue(abs(faded.samples.first().toInt()) < 50)
        assertTrue(abs(faded.samples.last().toInt()) < 50)

        // Mix and export stereo 44.1kHz WAV and validate
        val mixOut = File(workDir, "multitrack_mix.wav")
        val report = audioMultitrackEngine.exportProject(
            project = proj,
            outputFile = mixOut,
            settings = AudioExportSettings(format = AudioExportFormat.WAV_16BIT, sampleRate = 44100, channels = 2, masterNormalize = true)
        ).getOrThrow()

        assertTrue(mixOut.exists() && mixOut.length() > 44L)
        assertEquals(44100, report.sampleRate)
        assertEquals(2, report.channels)
        assertEquals(0, report.clippedSampleCount)
        assertTrue(validator.validateOutput(mixOut, toneLow).isValid)

        // Verify clipping detection flags clipping when master gain is pushed hard without normalize
        val clipOut = File(workDir, "clipped_mix.wav")
        val clipReport = audioMultitrackEngine.exportProject(
            project = proj,
            outputFile = clipOut,
            settings = AudioExportSettings(format = AudioExportFormat.WAV_16BIT, sampleRate = 22050, channels = 1, masterGainDb = 18f, masterNormalize = false)
        ).getOrThrow()
        assertTrue("Expected clipping telemetry > 0 samples", clipReport.clippedSampleCount > 0)
    }

    // ---- 4. Advanced File Management Tests ----

    @Test
    fun fileManagement_foldersFavoritesRenameDuplicateTrashAndOriginalProtection_workEndToEnd() = runBlocking {
        val db = PdfMasterDatabase.getInstance(app)
        val repo = WorkspaceRepository(app, db, SettingsStore(app))

        val src = File(repo.documentsDir, "file_mgmt_orig_${System.nanoTime()}.txt").apply {
            writeText("Forge Studio 2.4 File Management Verification")
        }
        val registered = repo.registerFileInWorkspace(src, sourceTool = "FILES_IMPORT")
        assertFalse(registered.isFavorite)

        // Create folder & move document into folder
        val folderId = repo.createFolder("Client Assets")
        repo.moveDocumentToFolder(registered.id, folderId)
        assertEquals(folderId, repo.getDocumentById(registered.id)?.folderId)

        // Toggle favorite
        repo.toggleDocumentFavorite(registered)
        assertTrue(repo.getDocumentById(registered.id)?.isFavorite == true)

        // Duplicate (original remains intact) & verify SHA-256 duplicate detection finds the pair
        val copy = repo.duplicateDocument(registered).getOrThrow()
        assertTrue(File(registered.filePath).exists())
        assertTrue(File(copy.filePath).exists())
        val dupGroups = repo.findDuplicateFiles()
        assertTrue(dupGroups.any { grp -> grp.files.any { it.id == registered.id } && grp.files.any { it.id == copy.id } })

        // Rename copy without touching original
        val renamedCopy = repo.renameDocument(copy, "Client_Asset_WorkingCopy").getOrThrow()
        assertTrue(renamedCopy.name.startsWith("Client_Asset_WorkingCopy"))
        assertTrue(File(registered.filePath).exists())

        // Trash & restore & permanent delete
        repo.moveDocumentToTrash(renamedCopy)
        assertTrue(repo.getDocumentById(renamedCopy.id)?.isTrashed == true)
        repo.restoreDocumentFromTrash(renamedCopy)
        assertFalse(repo.getDocumentById(renamedCopy.id)?.isTrashed == true)

        repo.deleteDocument(renamedCopy)
        assertNull(repo.getDocumentById(renamedCopy.id))
        repo.deleteDocument(registered)
        repo.deleteFolder(folderId)
    }

    // ---- 5. Workflow Automation & Strict Failure Stopping Tests ----

    @Test
    fun workflowAutomation_multiStepPipelinesAndStrictFailureStopping_workReliably() = runBlocking {
        val wfEngine = WorkflowEngine(
            pageEngine = PdfPageEngine(),
            optSecEngine = PdfOptimizeSecurityEngine(),
            signCleanEngine = PdfSignPersonalizeCleanupEngine(),
            imageEngine = imageEngine,
            audioEngine = audioEngine,
            docTextEngine = DocumentTextStudioEngine(),
            fileUtilsEngine = FileUtilitiesEngine(),
            richDocEngine = RichDocumentEngine(app),
            spreadsheetEngine = SpreadsheetStudioEngine(),
            presentationEngine = PresentationStudioEngine(app),
            editFormEngine = PdfEditAndFormEngine(),
            audioMultitrackEngine = audioMultitrackEngine
        )

        // A. Audio multi-step workflow: Trim -> Fade -> Voice EQ -> Normalize
        val wavIn = createSineWav("wf_voice.wav", durationMs = 1200L, freqHz = 350.0, amplitude = 0.25f)
        val audioSteps = listOf(
            WorkflowStepConfig("a1", WorkflowStepType.AUD_TRIM, "0.1", "1.0"),
            WorkflowStepConfig("a2", WorkflowStepType.AUD_FADE, "100", "100"),
            WorkflowStepConfig("a3", WorkflowStepType.AUD_EQ_VOICE),
            WorkflowStepConfig("a4", WorkflowStepType.AUD_NORMALIZE)
        )
        val audRes = wfEngine.executeWorkflow(
            inputFile = wavIn,
            inputCategory = "AUDIO",
            steps = audioSteps,
            tempFileProvider = { p, ext -> File(workDir, "${p}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { b, ext -> File(workDir, "${b}_audio_final.$ext") }
        ).getOrThrow()
        assertEquals(4, audRes.stepsExecuted)
        assertEquals(4, audRes.stepLogs.size)
        assertTrue(validator.validateOutput(audRes.outputFile, wavIn).isValid)

        // B. Spreadsheet workflow: Deduplicate Rows -> XLSX -> PDF
        val csvIn = File(workDir, "dup_data.csv").apply {
            writeText("Item,Qty\nApples,5\nApples,5\nOranges,3\n")
        }
        val sheetSteps = listOf(
            WorkflowStepConfig("s1", WorkflowStepType.SHEET_FILTER_DEDUP),
            WorkflowStepConfig("s2", WorkflowStepType.SHEET_CSV_TO_XLSX),
            WorkflowStepConfig("s3", WorkflowStepType.SHEET_TO_PDF)
        )
        val sheetRes = wfEngine.executeWorkflow(
            inputFile = csvIn,
            inputCategory = "SPREADSHEET",
            steps = sheetSteps,
            tempFileProvider = { p, ext -> File(workDir, "${p}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { b, ext -> File(workDir, "${b}_sheet_final.$ext") }
        ).getOrThrow()
        assertEquals("PDF", sheetRes.outputCategory)
        assertTrue(validator.validateOutput(sheetRes.outputFile, csvIn).isValid)

        // C. Strict failure stopping: failing step MUST abort workflow and NOT produce final output
        val corruptImg = File(workDir, "broken.jpg").apply { writeText("not an image") }
        val failingOut = File(workDir, "should_not_exist.pdf")
        val failRes = wfEngine.executeWorkflow(
            inputFile = corruptImg,
            inputCategory = "IMAGE",
            steps = listOf(
                WorkflowStepConfig("f1", WorkflowStepType.IMG_CONVERT, "PNG"),
                WorkflowStepConfig("f2", WorkflowStepType.IMG_TO_PDF)
            ),
            tempFileProvider = { p, ext -> File(workDir, "${p}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { _, _ -> failingOut }
        )
        assertTrue("Workflow must fail when step 1 fails", failRes.isFailure)
        assertFalse("Partial output must not survive failed workflow", failingOut.exists())
    }

    // ---- 6. Unified Batch Queue Validation + Resource & Session Recovery Tests ----

    @Test
    fun batchQueueAndResourceManager_independentValidationAndBackupSessionRecovery_succeed() = runBlocking {
        val db = PdfMasterDatabase.getInstance(app)
        val repo = WorkspaceRepository(app, db, SettingsStore(app))
        val batchMgr = BatchQueueManager(
            workspaceRepo = repo,
            pageEngine = PdfPageEngine(),
            editEngine = PdfEditAndFormEngine(),
            optSecEngine = PdfOptimizeSecurityEngine(),
            signCleanEngine = PdfSignPersonalizeCleanupEngine(),
            imageEngine = imageEngine,
            audioEngine = audioEngine,
            docTextEngine = DocumentTextStudioEngine(),
            richDocEngine = RichDocumentEngine(app),
            spreadsheetEngine = SpreadsheetStudioEngine(),
            outputValidator = validator,
            resourceManager = resourceManager
        )

        // Mixed valid + corrupt batch -> independent per-file validation isolates failure
        val okImg = createSolidPng("ok_batch.png", 90, 90, Color.MAGENTA)
        val badImg = File(workDir, "bad_batch.png").apply { writeText("corrupt") }
        val summary = batchMgr.processBatchNow(
            files = listOf(okImg.absolutePath to okImg.name, badImg.absolutePath to badImg.name),
            operation = BatchOperationType.IMAGE_CONVERT_PNG,
            outputSubfolder = "TestBatch24"
        )
        assertEquals(2, summary.totalCount)
        assertEquals(1, summary.succeededValidatedCount)
        assertEquals(1, summary.failedCount)
        assertFalse("Batch must NOT report allSucceeded when any item failed", summary.allSucceeded)

        // ResourceManager duplicate-op guard & storage preflight
        assertTrue(resourceManager.beginOperation("op_lock_test", "Test Studio", "Testing Lock"))
        assertFalse("Duplicate operation ID must be blocked while active", resourceManager.beginOperation("op_lock_test", "Test Studio", "Duplicate"))
        resourceManager.finishOperation("op_lock_test", StudioWorkflowPhase.COMPLETED)
        assertTrue(resourceManager.checkStoragePreflight(workDir, 1024L).hasEnoughSpace)

        // EditingSessionStore backup-safe recovery from persisted working draft
        val sessionStore = EditingSessionStore(app)
        val srcFile = File(workDir, "session_doc.txt").apply { writeText("hello") }
        val sess = sessionStore.saveWorkingDraft(
            studioKind = EditingStudioKind.IMAGE,
            fileCategory = ExpandedFileCategory.IMAGE,
            title = "Session Test",
            formatExtension = "png",
            sourceFilePath = srcFile.absolutePath,
            workingPayloadJson = "{\"v\":1}",
            hasUnsavedChanges = true
        )
        sessionStore.saveWorkingDraft(
            sessionId = sess.sessionId,
            studioKind = EditingStudioKind.IMAGE,
            fileCategory = ExpandedFileCategory.IMAGE,
            title = "Session Test",
            formatExtension = "png",
            sourceFilePath = srcFile.absolutePath,
            workingPayloadJson = "{\"v\":2}",
            hasUnsavedChanges = true
        )
        val loaded = sessionStore.getSessionById(sess.sessionId)
        assertNotNull(loaded)
        assertEquals("{\"v\":2}", loaded?.workingPayloadJson)
    }
}
