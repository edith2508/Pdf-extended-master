package com.example

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.domain.model.*
import com.example.engine.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.system.measureTimeMillis

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForgeStudio25StabilizationAndMediaTest {

    private lateinit var app: Application
    private lateinit var workDir: File
    private lateinit var resourceManager: MediaResourceManager
    private lateinit var audioEngine: AudioStudioEngine
    private lateinit var audioMultitrackEngine: AudioMultitrackEngine
    private lateinit var videoTimelineEngine: VideoTimelineEngine
    private lateinit var validator: UniversalOutputValidator
    private lateinit var editingStore: EditingSessionStore
    private lateinit var spreadsheetEngine: SpreadsheetStudioEngine
    private lateinit var presentationEngine: PresentationStudioEngine
    private lateinit var richDocEngine: RichDocumentEngine

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
        workDir = File(app.cacheDir, "fs25_test_${System.nanoTime()}").apply { mkdirs() }
        resourceManager = MediaResourceManager(app)
        audioEngine = AudioStudioEngine()
        audioMultitrackEngine = AudioMultitrackEngine(audioEngine, resourceManager)
        videoTimelineEngine = VideoTimelineEngine(VideoStudioEngine(), resourceManager, audioMultitrackEngine)
        validator = UniversalOutputValidator(audioEngine = audioEngine)
        editingStore = EditingSessionStore(app)
        spreadsheetEngine = SpreadsheetStudioEngine()
        presentationEngine = PresentationStudioEngine(app)
        richDocEngine = RichDocumentEngine(app)
    }

    private fun createSolidPng(name: String, width: Int, height: Int, color: Int): File {
        val f = File(workDir, name)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f
    }

    private fun createTestPdf(name: String, pages: Int = 2): File {
        val f = File(workDir, name)
        PDDocument().use { doc ->
            repeat(pages) { idx ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText("Forge Studio 2.5 Test Page ${idx + 1}")
                    cs.endText()
                }
            }
            doc.save(f)
        }
        return f
    }

    private fun createSineWav(
        name: String,
        durationMs: Long = 1000L,
        freqHz: Double = 440.0,
        amplitude: Float = 0.5f,
        sampleRate: Int = 22050,
        channels: Int = 2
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

    // ---- 1. Video Multi-Track Compositing, Preflight & Synchronized Audio Mixdown ----

    @Test
    fun videoCompositor_multiTrackBlendShapeOverlayAndNoSilent2MinTruncation() = runBlocking {
        val redPng = createSolidPng("track1_red.png", 160, 90, Color.rgb(240, 20, 20))
        val bluePng = createSolidPng("track2_blue.png", 160, 90, Color.rgb(20, 40, 240))
        val track1 = VideoTrack(
            id = "v1",
            name = "Base",
            opacity = 1f,
            clips = listOf(
                VideoClip(
                    id = "c1",
                    sourceFilePath = redPng.absolutePath,
                    displayName = "Clip A",
                    sourceDurationMs = 180_000L, // 3 minutes (> old 2-min cap!)
                    sourceStartMs = 0L,
                    sourceEndMs = 180_000L,
                    timelineStartMs = 0L,
                    playbackSpeed = 1.0f
                )
            )
        )
        val track2 = VideoTrack(
            id = "v2",
            name = "Overlay",
            opacity = 0.5f,
            blendMode = VideoBlendMode.NORMAL,
            clips = listOf(
                VideoClip(
                    id = "c2",
                    sourceFilePath = bluePng.absolutePath,
                    displayName = "Clip B",
                    sourceDurationMs = 5_000L,
                    sourceStartMs = 0L,
                    sourceEndMs = 5_000L,
                    timelineStartMs = 0L,
                    opacity = 1.0f
                )
            )
        )
        var project = VideoTimelineProject(
            title = "MultiTrackDemo",
            videoTracks = listOf(track1, track2),
            exportSettings = VideoExportSettings(renderMode = VideoRenderMode.COMPOSITED_TRANSCODE)
        )
        project = videoTimelineEngine.addShapeOverlay(
            project = project,
            label = "LOWER THIRD",
            startMs = 0L,
            durationMs = 4000L,
            colorArgb = Color.rgb(37, 99, 235)
        )

        // Verify preflight preserves FULL 180,000 ms duration (zero silent 2-min truncation!)
        val preflight = videoTimelineEngine.preflightRender(project, File(workDir, "out.mp4"))
        assertEquals(180_000L, preflight.fullDurationMs)
        assertTrue(
            "Expected long-timeline warning or explicit codec capability diagnostic",
            preflight.warnings.any { it.contains("truncation", ignoreCase = true) || it.contains("Long timeline", ignoreCase = true) } ||
                preflight.blockingReason?.contains("H.264", ignoreCase = true) == true
        )

        // Verify multi-track visual compositor blends both tracks bottom-to-top accurately
        val composed = videoTimelineEngine.renderPreviewFrameAt(
            project = project,
            playheadMs = 1000L,
            targetWidth = 160,
            targetHeight = 90
        ).getOrThrow()
        val center = composed.getPixel(80, 45)
        assertTrue("Expected red channel from base track (got ${Color.red(center)})", Color.red(center) > 60)
        assertTrue("Expected blue channel from upper overlay track (got ${Color.blue(center)})", Color.blue(center) > 60)
        composed.recycle()

        // Verify external WAV track audio mixdown produces a valid WAV file
        val bgmWav = createSineWav("bgm.wav", durationMs = 1500L, freqHz = 330.0)
        val projectWithAudio = videoTimelineEngine.addAudioClip(project, bgmWav.absolutePath, "BGM", 1500L, 0L)
        val mixedWav = File(workDir, "video_mix.wav")
        val mixRes = videoTimelineEngine.mixProjectAudioToWav(projectWithAudio, mixedWav).getOrThrow()
        assertNotNull(mixRes)
        assertTrue(mixedWav.exists() && mixedWav.length() > 1000L)
    }

    // ---- 2. Audio Automation Keyframes & Real PCM Mixdown ----

    @Test
    fun audioAutomation_linearInterpolationAndRealPcmDucking() = runBlocking {
        val toneWav = createSineWav("voice_tone.wav", durationMs = 2000L, freqHz = 440.0, amplitude = 0.8f, sampleRate = 22050, channels = 2)
        var project = AudioTimelineProject.fromInitialClip(toneWav.absolutePath, "Voice", 2000L)
        val trackId = project.tracks.first().id
        project = audioMultitrackEngine.addAutomationPoint(project, trackId, timeMs = 0L, volumeMultiplier = 1.0f, panOffset = 0f)
        project = audioMultitrackEngine.addAutomationPoint(project, trackId, timeMs = 1500L, volumeMultiplier = 0.1f, panOffset = 0f)

        val (midVol, _) = audioMultitrackEngine.evaluateTrackAutomation(project.tracks.first().automationPoints, 750L)
        assertEquals(0.55f, midVol, 0.02f)

        val mixed = audioMultitrackEngine.mixProjectToPcm(project, targetSampleRate = 22050, targetChannels = 2).getOrThrow()
        val samples = mixed.pcm.samples
        val sr = mixed.pcm.sampleRate
        val earlyStart = (sr * 0.10).toInt() * 2
        val lateStart = (sr * 1.60).toInt() * 2
        val window = 1000
        val earlyAvg = (0 until window).map { abs(samples[earlyStart + it].toInt()) }.average()
        val lateAvg = (0 until window).map { abs(samples[lateStart + it].toInt()) }.average()
        assertTrue("Expected ducked audio at 1.6s ($lateAvg) to be quieter than 0.1s ($earlyAvg)", lateAvg < earlyAvg * 0.35)
    }

    // ---- 3. Editing Session Concurrency, Corrupt JSON Backup Recovery & Cleanup ----

    @Test
    fun editingSessionStore_concurrentSavesCorruptRecoveryAndCleanup() = runBlocking {
        val sid = "sess_25_${System.nanoTime()}"
        // Fire 10 concurrent working-draft writes to test per-session Mutex serialization
        val jobs = (1..10).map { idx ->
            async {
                editingStore.saveWorkingDraft(
                    sessionId = sid,
                    studioKind = EditingStudioKind.DOCUMENT,
                    fileCategory = ExpandedFileCategory.WORD_DOC,
                    title = "Quarterly Report",
                    formatExtension = "docx",
                    workingPayloadJson = """{"v":$idx}""",
                    hasUnsavedChanges = true
                )
            }
        }
        jobs.awaitAll()

        val loaded = editingStore.getSessionById(sid)
        assertNotNull(loaded)
        assertEquals("Quarterly Report", loaded!!.title)

        // Add a manual snapshot so backup/snapshot recovery is verified even if primary JSON corrupts
        editingStore.addVersionSnapshot(sid, "Before Crash", """{"v":99}""", "Manual checkpoint")

        // Corrupt primary JSON on disk and verify backup fallback still loads cleanly
        val dir = File(app.filesDir, "editing_sessions")
        val primary = File(dir, "$sid.json")
        primary.writeText("{CORRUPT_JSON_TRUNCATED")
        val reloaded = editingStore.reloadFromDisk()
        val recoveredRecord = reloaded.firstOrNull { it.sessionId == sid }
        assertNotNull("Backup recovery should succeed when primary JSON is corrupted", recoveredRecord)

        val candidates = editingStore.listRecoverableCandidates(EditingStudioKind.DOCUMENT)
        assertTrue(candidates.any { it.sessionId == sid })

        // Abandoned temp cleanup
        val staleTmp = File(dir, "abandoned_${System.nanoTime()}.tmp").apply {
            writeText("partial")
            setLastModified(System.currentTimeMillis() - 60_000L)
        }
        val cleaned = editingStore.cleanupAbandonedTempFiles(maxAgeMs = 10_000L)
        assertTrue(cleaned >= 1)
        assertFalse(staleTmp.exists())

        editingStore.deleteSession(sid)
    }

    // ---- 4. Transaction Safety Fault-Injection & Automatic Lineage ----

    @Test
    fun transactionSafety_storagePreflightMultiFileRollbackAndLineage() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, PdfMasterDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val settings = SettingsStore(app)
            val profiles = ToolProfileStore(app)
            val repo = WorkspaceRepository(app, db, settings)
            val sessionMgr = StudioSessionManager(repo, profiles, validator, resourceManager)

            val srcPdf = createTestPdf("contract_source.pdf", pages = 2)
            val srcDoc = repo.registerFileInWorkspace(srcPdf, sourceTool = "TEST")
            val projectId = repo.createProject("Client Launch", "Q4 deliverables", projectType = "DOCUMENT")
            repo.addFileToProject(projectId, srcDoc.id)

            // Fault 1: Insufficient storage must reject commit before moving staged file
            val stagedGood = sessionMgr.createStagedFile("contract_out", "pdf")
            srcPdf.copyTo(stagedGood, overwrite = true)
            val goodVal = validator.validateOutput(stagedGood, srcPdf)
            val stagedResult = StagedOutputResult(
                toolId = "COMPRESS_PDF",
                toolTitle = "Compress PDF",
                summary = "Compressed",
                stagedFiles = listOf(stagedGood),
                primaryFile = stagedGood,
                originalFile = srcPdf,
                sourceDocId = srcDoc.id,
                suggestedBaseName = "contract_compressed",
                extension = "pdf",
                mimeType = "application/pdf",
                destinationKind = OutputDestinationKind.DOCUMENTS,
                validation = goodVal
            )
            val lowSpaceRes = sessionMgr.commitStagedOutput(
                staged = stagedResult,
                linkToProjectId = projectId,
                minRequiredStorageBytesForTest = Long.MAX_VALUE / 2
            )
            assertTrue("Commit must fail when storage preflight fails", lowSpaceRes.isFailure)
            assertTrue("Original file must remain intact", srcPdf.exists())

            // Fault 2: Multi-file output where 1 file is corrupt must fail validation and commit ZERO files
            val corruptPdf = sessionMgr.createStagedFile("bad_part", "pdf").apply { writeText("NOT A PDF") }
            val multiStaged = stagedResult.copy(stagedFiles = listOf(stagedGood, corruptPdf))
            val multiFail = sessionMgr.commitStagedOutput(multiStaged, linkToProjectId = projectId)
            assertTrue("Corrupt file in multi-file batch must abort commit", multiFail.isFailure)

            // Happy path: valid single-file commit records Source -> Derived asset lineage automatically
            val committed = sessionMgr.commitStagedOutput(stagedResult, linkToProjectId = projectId).getOrThrow()
            assertEquals(1, committed.savedFiles.size)
            assertTrue(committed.savedFiles.first().exists())
            val relations = repo.observeProjectAssetRelations(projectId).first()
            assertTrue(
                "Expected Source -> Derived lineage edge in project_asset_relations",
                relations.any { it.sourceDocumentId == srcDoc.id && it.targetDocumentId == committed.registeredDocs.first().id }
            )
        } finally {
            db.close()
        }
    }

    // ---- 5. Real SQLite Room v2 -> v3 Migration Verification ----

    @Test
    fun roomMigration_v2ToV3_preservesExistingDataAndUnlocksNewTables() = runBlocking {
        val dbName = "migration_test_${System.nanoTime()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create a real SQLite v2 database matching exact Forge Studio 2.4 schema
        val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        raw.version = 2
        raw.execSQL("CREATE TABLE IF NOT EXISTS `workspace_documents` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `filePath` TEXT NOT NULL, `folderId` INTEGER, `mimeType` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `isFavorite` INTEGER NOT NULL, `isEncrypted` INTEGER NOT NULL, `isSigned` INTEGER NOT NULL, `lastOpenedAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `modifiedAt` INTEGER NOT NULL, `lastReadPage` INTEGER NOT NULL, `lastZoomScale` REAL NOT NULL, `bookmarkedPagesCsv` TEXT NOT NULL, `sourceTool` TEXT NOT NULL, `mediaCategory` TEXT NOT NULL, `tagsCsv` TEXT NOT NULL, `sha256` TEXT NOT NULL, `isTrashed` INTEGER NOT NULL, `trashedAt` INTEGER, `durationMs` INTEGER NOT NULL, `widthPx` INTEGER NOT NULL, `heightPx` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `workspace_folders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `colorHex` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `processing_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `toolId` TEXT NOT NULL, `toolTitle` TEXT NOT NULL, `inputFileName` TEXT NOT NULL, `outputFilePath` TEXT, `status` TEXT NOT NULL, `summary` TEXT NOT NULL, `timestamp` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `business_documents` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `docType` TEXT NOT NULL, `documentNumber` TEXT NOT NULL, `customerName` TEXT NOT NULL, `totalFormatted` TEXT NOT NULL, `jsonPayload` TEXT NOT NULL, `exportedPdfPath` TEXT, `updatedAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `saved_profiles` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `role` TEXT NOT NULL, `name` TEXT NOT NULL, `address` TEXT NOT NULL, `email` TEXT NOT NULL, `phone` TEXT NOT NULL, `taxId` TEXT NOT NULL, `logoPath` TEXT)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `saved_signatures` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `label` TEXT NOT NULL, `imagePath` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `favorite_tools` (`toolId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`toolId`))")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `projects` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `notes` TEXT NOT NULL, `colorHex` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `project_files` (`projectId` INTEGER NOT NULL, `documentId` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`projectId`, `documentId`))")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `workflow_presets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `inputCategory` TEXT NOT NULL, `stepsJson` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)")
        raw.execSQL(
            "INSERT INTO projects (id, name, description, notes, colorHex, createdAt, updatedAt) VALUES (1, 'Legacy 2.4 Project', 'Pre-upgrade', 'Keep me', '#1A56DB', 1000, 2000)"
        )
        raw.close()

        val migratedDb = Room.databaseBuilder(app, PdfMasterDatabase::class.java, dbName)
            .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
            .addMigrations(
                PdfMasterDatabase.MIGRATION_1_2,
                PdfMasterDatabase.MIGRATION_2_3,
                PdfMasterDatabase.MIGRATION_3_4,
                PdfMasterDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        try {
            val projects = migratedDb.projectDao().observeAllProjects().first()
            assertEquals(1, projects.size)
            assertEquals("Legacy 2.4 Project", projects.first().name)
            assertEquals("GENERAL", projects.first().projectType)
            assertEquals("ACTIVE", projects.first().status)

            val taskId = migratedDb.projectDao().upsertTask(
                ProjectTaskEntity(projectId = 1L, title = "Verify Q4 Export")
            )
            assertTrue(taskId > 0L)
            migratedDb.projectDao().insertAssetRelation(
                ProjectAssetRelationEntity(projectId = 1L, sourceDocumentId = 10L, targetDocumentId = 20L, relationType = "EXPORTED_FROM")
            )
            val runId = migratedDb.workflowRunDao().upsert(
                WorkflowRunHistoryEntity(presetName = "Archive Pack", inputFilePath = "/tmp/a.pdf", status = "COMPLETED", totalStepCount = 2, completedStepCount = 2)
            )
            assertTrue(runId > 0L)
            assertEquals(1, migratedDb.projectDao().observeProjectTasks(1L).first().size)
            assertEquals(1, migratedDb.projectDao().observeProjectAssetRelations(1L).first().size)
            assertEquals(1, migratedDb.workflowRunDao().observeAllRuns().first().size)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    // ---- 6. Workflows: 8 Built-In Templates, Conditional Branching, Checkpoint Resume & Batch Preset ----

    @Test
    fun workflowEngine_templatesBranchingCheckpointResumeAndUnifiedBatchPreset() = runBlocking {
        assertEquals(8, BuiltInWorkflowTemplates.catalog.size)
        BuiltInWorkflowTemplates.catalog.forEach { tpl ->
            assertTrue("Template ${tpl.name} must have steps", tpl.steps.isNotEmpty())
        }

        val optSec = PdfOptimizeSecurityEngine()
        val signClean = PdfSignPersonalizeCleanupEngine()
        val workflowEngine = WorkflowEngine(
            pageEngine = PdfPageEngine(),
            optSecEngine = optSec,
            signCleanEngine = signClean,
            imageEngine = ImageStudioEngine(),
            videoEngine = VideoStudioEngine(),
            audioEngine = audioEngine,
            docTextEngine = DocumentTextStudioEngine(),
            fileUtilsEngine = FileUtilitiesEngine(),
            richDocEngine = richDocEngine,
            spreadsheetEngine = spreadsheetEngine,
            presentationEngine = presentationEngine,
            editFormEngine = PdfEditAndFormEngine(),
            audioMultitrackEngine = audioMultitrackEngine
        )

        val smallPdf = createTestPdf("small_branch.pdf", pages = 2)
        val outDir = File(workDir, "wf_branch_out").apply { mkdirs() }
        val conditionalSteps = listOf(
            WorkflowStepConfig("s1", WorkflowStepType.PDF_COMPRESS, param1 = "MEDIUM", condition = WorkflowCondition.IF_SIZE_OVER_1MB),
            WorkflowStepConfig("s2", WorkflowStepType.PDF_WATERMARK, param1 = "FORGE 2.5", condition = WorkflowCondition.ALWAYS)
        )
        val branchRes = workflowEngine.executeWorkflow(
            inputFile = smallPdf,
            inputCategory = "PDF",
            steps = conditionalSteps,
            tempFileProvider = { prefix, ext -> File(outDir, "${prefix}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { base, ext -> File(outDir, "${base}_final_${System.nanoTime()}.$ext") }
        ).getOrThrow()
        assertEquals(2, branchRes.stepLogs.size)
        assertTrue("Step 1 should be skipped for <1MB PDF", branchRes.stepLogs[0].skipped)
        assertFalse("Step 2 should execute", branchRes.stepLogs[1].skipped)
        assertTrue(branchRes.outputFile.exists())

        // Checkpoint failure & recovery: Step 1 succeeds (Compress), Step 2 fails (Protect with empty password)
        val failingSteps = listOf(
            WorkflowStepConfig("f1", WorkflowStepType.PDF_COMPRESS, param1 = "LOW"),
            WorkflowStepConfig("f2", WorkflowStepType.PDF_PROTECT, param1 = "")
        )
        val failDir = File(workDir, "wf_resume_out").apply { mkdirs() }
        val failResult = workflowEngine.executeWorkflow(
            inputFile = smallPdf,
            inputCategory = "PDF",
            steps = failingSteps,
            tempFileProvider = { prefix, ext -> File(failDir, "${prefix}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { base, ext -> File(failDir, "${base}_final_${System.nanoTime()}.$ext") }
        )
        assertTrue(failResult.isFailure)
        val wfEx = failResult.exceptionOrNull() as WorkflowExecutionException
        assertEquals(1, wfEx.checkpoint.nextStepIndex)
        assertTrue(File(wfEx.checkpoint.lastValidFilePath).exists())

        // Fix step 2 and resume FROM CHECKPOINT (step 1 is NOT re-run; only step 2 executes)
        val fixedSteps = listOf(
            WorkflowStepConfig("f1", WorkflowStepType.PDF_COMPRESS, param1 = "LOW"),
            WorkflowStepConfig("f2", WorkflowStepType.PDF_WATERMARK, param1 = "RECOVERED")
        )
        val resumed = workflowEngine.resumeWorkflowFromCheckpoint(
            checkpoint = wfEx.checkpoint,
            updatedSteps = fixedSteps,
            tempFileProvider = { prefix, ext -> File(failDir, "${prefix}_${System.nanoTime()}.$ext") },
            finalOutputProvider = { base, ext -> File(failDir, "${base}_resumed_${System.nanoTime()}.$ext") }
        ).getOrThrow()
        assertEquals(2, resumed.stepLogs.size)
        assertTrue(resumed.outputFile.exists())

        // Unified Batch Queue running BatchOperationType.RUN_WORKFLOW_PRESET
        val db = Room.inMemoryDatabaseBuilder(app, PdfMasterDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = WorkspaceRepository(app, db, SettingsStore(app))
            val batchMgr = BatchQueueManager(
                workspaceRepo = repo,
                pageEngine = PdfPageEngine(),
                editEngine = PdfEditAndFormEngine(),
                optSecEngine = optSec,
                signCleanEngine = signClean,
                imageEngine = ImageStudioEngine(),
                videoEngine = VideoStudioEngine(),
                audioEngine = audioEngine,
                docTextEngine = DocumentTextStudioEngine(),
                richDocEngine = richDocEngine,
                spreadsheetEngine = spreadsheetEngine,
                outputValidator = validator,
                resourceManager = resourceManager,
                workflowEngine = workflowEngine
            )
            val pdf2 = createTestPdf("batch_wf_2.pdf", pages = 1)
            val summary = batchMgr.processBatchNow(
                files = listOf(smallPdf.absolutePath to smallPdf.name, pdf2.absolutePath to pdf2.name),
                operation = BatchOperationType.RUN_WORKFLOW_PRESET,
                workflowInputCategory = "PDF",
                workflowSteps = listOf(WorkflowStepConfig("bw1", WorkflowStepType.PDF_WATERMARK, param1 = "BATCH WF"))
            )
            assertEquals(2, summary.succeededValidatedCount)
            assertEquals(0, summary.failedCount)
        } finally {
            db.close()
        }
    }

    // ---- 7. Productivity Depth, Contextual Assistant & Resource Priority ----

    @Test
    fun productivityAndSystemInfra_recommendationsPriorityAndOfficeDepth() = runBlocking {
        val e1 = SlideElement.TextBox(id = "t1", x = 0.05f, y = 0.2f, width = 0.2f, height = 0.1f, text = "A")
        val e2 = SlideElement.TextBox(id = "t2", x = 0.30f, y = 0.4f, width = 0.2f, height = 0.1f, text = "B")
        val e3 = SlideElement.TextBox(id = "t3", x = 0.75f, y = 0.6f, width = 0.2f, height = 0.1f, text = "C")
        var slide = SlideModel(elements = listOf(e1, e2, e3))
        slide = presentationEngine.alignElements(slide, setOf("t1", "t2", "t3"), SlideAlignMode.TOP)
        assertTrue(slide.elements.all { abs(it.y - 0.2f) < 0.001f })
        slide = presentationEngine.distributeElements(slide, setOf("t1", "t2", "t3"), horizontal = true)
        assertEquals(0.40f, slide.elements.first { it.id == "t2" }.x, 0.01f)
        slide = presentationEngine.groupElements(slide, setOf("t1", "t2"))
        val grpId = slide.elements.first { it.id == "t1" }.groupId
        assertNotNull(grpId)
        assertEquals(grpId, slide.elements.first { it.id == "t2" }.groupId)
        slide = presentationEngine.ungroupElements(slide, setOf("t1"))
        assertNull(slide.elements.first { it.id == "t1" }.groupId)

        val recEngine = StudioRecommendationEngine()
        val bigPdfDoc = WorkspaceDocumentEntity(
            id = 42L,
            name = "BoardDeck.pdf",
            filePath = "/tmp/BoardDeck.pdf",
            sizeBytes = 5L * 1024L * 1024L,
            pageCount = 12,
            mimeType = "application/pdf",
            mediaCategory = "PDF"
        )
        val recs = recEngine.recommendForWorkspace(listOf(bigPdfDoc), activeDoc = bigPdfDoc)
        assertTrue(recs.any { it.id == "rec_compress_pdf_42" })
        recEngine.dismiss("rec_compress_pdf_42")
        assertTrue(recEngine.recommendForWorkspace(listOf(bigPdfDoc), activeDoc = bigPdfDoc).none { it.id == "rec_compress_pdf_42" })

        val caps = resourceManager.inspectDeviceCapabilities()
        assertTrue(caps.maxRecommendedVideoFps in 24..30)
        assertTrue(resourceManager.beginOperation("interactive_op", "Video Studio", "Rendering", priority = OperationPriority.INTERACTIVE))
        assertFalse("Background task must defer while interactive operation is busy", resourceManager.canStartBackgroundOperation())
        assertFalse(resourceManager.beginOperation("bg_op", "Batch", "Background", priority = OperationPriority.BACKGROUND))
        resourceManager.finishOperation("interactive_op", StudioWorkflowPhase.COMPLETED)
        assertTrue(resourceManager.canStartBackgroundOperation())
    }

    // ---- 8. Realistic Performance Benchmarks ----

    @Test
    fun performanceBenchmarks_largePdfAnd500RowSheet() = runBlocking {
        val pdfMs = measureTimeMillis {
            val largePdf = createTestPdf("bench_25p.pdf", pages = 25)
            val v = validator.validateOutput(largePdf)
            assertEquals(ValidationOutcome.VERIFIED, v.outcome)
            assertEquals(25, v.pageCount)
        }
        assertTrue("25-page PDF gen + validation should finish under 10s (took ${pdfMs}ms)", pdfMs < 10_000L)

        val sheetMs = measureTimeMillis {
            val cells = mutableMapOf<String, CellData>()
            for (r in 0 until 500) {
                cells["$r:0"] = CellData(rawInput = "Item ${r + 1}")
                cells["$r:1"] = CellData(rawInput = ((r + 1) * 2).toString())
            }
            cells["0:2"] = CellData(rawInput = "=SUM(B1:B500)")
            cells["1:2"] = CellData(rawInput = "=AVERAGE(B1:B500)")
            val wb = SpreadsheetWorkbook(
                title = "Bench500",
                sheets = listOf(WorksheetModel(name = "Data", rowCount = 505, colCount = 4, cells = cells))
            )
            val evaluatedWb = SpreadsheetFormulaEngine.recalculateWorkbook(wb)
            val evaluated = evaluatedWb.activeSheet.cells
            assertEquals(250500.0, evaluated["0:2"]!!.numericValue!!, 0.01)
            assertEquals(501.0, evaluated["1:2"]!!.numericValue!!, 0.01)
            val xlsxOut = File(workDir, "bench500.xlsx")
            spreadsheetEngine.exportToXlsx(evaluatedWb, xlsxOut).getOrThrow()
            assertEquals(ValidationOutcome.VERIFIED, validator.validateOutput(xlsxOut).outcome)
        }
        assertTrue("500-row sheet eval + XLSX export should finish under 10s (took ${sheetMs}ms)", sheetMs < 10_000L)
    }
}
