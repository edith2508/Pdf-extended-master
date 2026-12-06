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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Forge Studio 2.6.1 Stabilization & Verification Regression Suite.
 *
 * Covers the concrete correctness, security, memory, scheduling, and database integrity fixes
 * shipped in 2.6.1 without fabricating hardware-codec claims.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForgeStudio261StabilizationTest {

    private lateinit var app: Application
    private lateinit var workDir: File
    private lateinit var resourceManager: MediaResourceManager
    private lateinit var audioEngine: AudioStudioEngine
    private lateinit var audioMultitrackEngine: AudioMultitrackEngine
    private lateinit var validator: UniversalOutputValidator
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
        workDir = File(app.cacheDir, "fs261_test_${System.nanoTime()}").apply { mkdirs() }
        resourceManager = MediaResourceManager(app)
        audioEngine = AudioStudioEngine()
        audioMultitrackEngine = AudioMultitrackEngine(audioEngine, resourceManager)
        validator = UniversalOutputValidator(audioEngine = audioEngine)
    }

    private fun createTestPdf(name: String, pages: Int = 2): File {
        val f = File(workDir, name)
        PDDocument().use { doc ->
            repeat(pages) { idx ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText("Forge Studio 2.6.1 Regression Page ${idx + 1}")
                    cs.endText()
                }
            }
            doc.save(f)
        }
        return f
    }

    private fun createTestPng(name: String, width: Int = 640, height: Int = 360): File {
        val f = File(workDir, name)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(40, 120, 210))
        FileOutputStream(f).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
        }
        bmp.recycle()
        return f
    }

    private fun createSineWav(name: String, durationMs: Long = 2000L, freqHz: Double = 440.0): File {
        val sr = 22050
        val ch = 2
        val frames = ((durationMs * sr) / 1000L).toInt().coerceAtLeast(100)
        val samples = ShortArray(frames * ch)
        for (f in 0 until frames) {
            val v = (sin(2.0 * PI * freqHz * f / sr) * 0.5 * 32767.0).toInt().toShort()
            samples[f * ch] = v
            samples[f * ch + 1] = v
        }
        val out = File(workDir, name)
        audioEngine.writeWavPcm(PcmAudioBuffer(sr, ch, samples), out)
        return out
    }

    /**
     * Writes an ISO-BMFF MP4 file with `ftyp`, a large `mdat` payload (e.g. 12 MB) placed BEFORE
     * `moov` (fast-start-off layout common in Android MediaMuxer), exercising streaming seeking.
     */
    private fun writeLargeTrailingMoovMp4(
        outFile: File,
        mdatSizeBytes: Int,
        width: Int = 1920,
        height: Int = 1080,
        videoSamples: Int = 48
    ): File {
        fun box(type: String, payload: ByteArray): ByteArray {
            val baos = ByteArrayOutputStream()
            val dos = DataOutputStream(baos)
            dos.writeInt(8 + payload.size)
            dos.write(type.toByteArray(Charsets.US_ASCII), 0, 4)
            dos.write(payload)
            return baos.toByteArray()
        }

        fun stszBox(sampleCount: Int): ByteArray {
            val baos = ByteArrayOutputStream()
            val dos = DataOutputStream(baos)
            dos.writeInt(0)
            dos.writeInt(128)
            dos.writeInt(sampleCount)
            return box("stsz", baos.toByteArray())
        }

        fun hdlrBox(handlerType: String): ByteArray {
            val baos = ByteArrayOutputStream()
            val dos = DataOutputStream(baos)
            dos.writeInt(0)
            dos.writeInt(0)
            dos.write(handlerType.toByteArray(Charsets.US_ASCII), 0, 4)
            dos.write(ByteArray(12))
            dos.write("Track\u0000".toByteArray(Charsets.US_ASCII))
            return box("hdlr", baos.toByteArray())
        }

        fun tkhdBox(w: Int, h: Int): ByteArray {
            val payload = ByteArray(84)
            val bb = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.BIG_ENDIAN)
            bb.putInt(0, 0x00000003)
            bb.putInt(12, 1)
            bb.putInt(20, 2000)
            bb.putInt(76, w shl 16)
            bb.putInt(80, h shl 16)
            return box("tkhd", payload)
        }

        fun mdhdBox(timescale: Int = 1000, duration: Int = 2000): ByteArray {
            val payload = ByteArray(24)
            val bb = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.BIG_ENDIAN)
            bb.putInt(0, 0)
            bb.putInt(12, timescale)
            bb.putInt(16, duration)
            return box("mdhd", payload)
        }

        fun trakBox(handlerType: String, samples: Int): ByteArray {
            val stbl = box("stbl", stszBox(samples))
            val minf = box("minf", stbl)
            val mdia = box("mdia", mdhdBox() + hdlrBox(handlerType) + minf)
            val tkhd = if (handlerType == "vide") tkhdBox(width, height) else tkhdBox(0, 0)
            return box("trak", tkhd + mdia)
        }

        val ftypPayload = ByteArrayOutputStream().apply {
            val dos = DataOutputStream(this)
            dos.write("isom".toByteArray(Charsets.US_ASCII))
            dos.writeInt(512)
            dos.write("isommp42".toByteArray(Charsets.US_ASCII))
        }.toByteArray()

        val mvhdPayload = ByteArray(100).also { arr ->
            val bb = java.nio.ByteBuffer.wrap(arr).order(java.nio.ByteOrder.BIG_ENDIAN)
            bb.putInt(0, 0)      // version=0, flags=0
            bb.putInt(12, 1000)  // timescale=1000
            bb.putInt(16, 2000)  // duration=2000ms
        }
        val moovPayload = ByteArrayOutputStream().apply {
            write(box("mvhd", mvhdPayload))
            write(trakBox("vide", videoSamples))
            write(trakBox("soun", videoSamples * 2))
        }.toByteArray()

        val ftypBox = box("ftyp", ftypPayload)
        val moovBox = box("moov", moovPayload)

        RandomAccessFile(outFile, "rw").use { raf ->
            raf.setLength(0L)
            raf.write(ftypBox)
            // Write mdat header and seek straight to end of mdat without allocating a 12MB array
            raf.writeInt(8 + mdatSizeBytes)
            raf.write("mdat".toByteArray(Charsets.US_ASCII))
            raf.seek(ftypBox.size.toLong() + 8L + mdatSizeBytes.toLong())
            raf.write(moovBox)
        }
        return outFile
    }

    // ---- 1. Streaming MP4 Box Inspector & UniversalOutputValidator ----

    @Test
    fun mp4BoxInspector_streamsLargeTrailingMoovAndValidatorVerifiesIt() = runBlocking {
        val mp4 = writeLargeTrailingMoovMp4(
            outFile = File(workDir, "large_trailing_moov.mp4"),
            mdatSizeBytes = 12 * 1024 * 1024, // 12 MB mdat before moov
            width = 1920,
            height = 1080,
            videoSamples = 60
        )
        assertTrue(mp4.length() > 12L * 1024L * 1024L)

        val inspection = Mp4BoxInspector.inspectMp4Boxes(mp4)
        assertNotNull("Streaming MP4 inspector should parse 12MB+ trailing-moov MP4", inspection)
        val parsed = inspection!!
        assertTrue(parsed.hasFtyp)
        assertTrue(parsed.hasMoov)
        assertTrue(parsed.hasMdat)
        val videoTrack = parsed.tracks.firstOrNull { it.handlerType == "vide" }
        val audioTrack = parsed.tracks.firstOrNull { it.handlerType == "soun" }
        assertNotNull(videoTrack)
        assertNotNull(audioTrack)
        assertEquals(1920, videoTrack!!.width)
        assertEquals(1080, videoTrack.height)
        assertEquals(60, videoTrack.sampleCount)
        assertEquals(120, audioTrack!!.sampleCount)
        assertEquals(2000L, parsed.movieDurationMs)

        val validationReport = validator.validateOutput(mp4)
        assertTrue("UniversalOutputValidator should verify valid MP4 via box inspector", validationReport.isValid)
        assertEquals(ValidationOutcome.VERIFIED, validationReport.outcome)
    }

    // ---- 2. Video PTS, Source Resolution Probing, Fail-on-Decode-Error & Audio Speed Sync ----

    @Test
    fun videoEngine_deterministicPtsSourceResolutionAndStrictDecodeFailure() = runBlocking {
        val engine = VideoTimelineEngine(
            baseVideoEngine = VideoStudioEngine(),
            resourceManager = resourceManager,
            audioMultitrackEngine = audioMultitrackEngine
        )

        // Monotonic deterministic PTS at 24 fps
        val step24 = 1_000_000L / 24L
        assertEquals(0L, engine.computeDeterministicFramePtsUs(0, step24))
        assertEquals(step24, engine.computeDeterministicFramePtsUs(1, step24))
        assertEquals(24L * step24, engine.computeDeterministicFramePtsUs(24, step24))

        // SOURCE preset probes actual clip dimensions from MP4 container instead of hardcoding 720p
        val clip1080 = writeLargeTrailingMoovMp4(
            outFile = File(workDir, "source_1080p.mp4"),
            mdatSizeBytes = 4096,
            width = 1920,
            height = 1080
        )
        val (resolvedW, resolvedH) = engine.resolveExportDimensions(
            preset = VideoResolutionPreset.SOURCE,
            firstClipFile = clip1080
        )
        assertEquals(1920, resolvedW)
        assertEquals(1080, resolvedH)

        // When failOnDecodeError = true and frame source fails to decode, export aborts cleanly
        // instead of burning placeholder text into the exported video.
        val failingSourceFactory = VideoFrameSourceFactory { file, _, _ ->
            object : VideoFrameSource {
                override val filePath: String = file.absolutePath
                override val width: Int = 320
                override val height: Int = 180
                override val rotationDegrees: Int = 0
                override val durationUs: Long = 1_000_000L
                override val mimeType: String = "video/avc"
                override val decoderLabel: String = "AlwaysNullDecoder"
                override val returnsOwnedBitmap: Boolean = true
                override fun decodeFrameAtUs(targetTimeUs: Long, isCancelled: () -> Boolean): Bitmap? = null
                override fun close() {}
            }
        }
        val strictEngine = VideoTimelineEngine(
            baseVideoEngine = VideoStudioEngine(),
            resourceManager = resourceManager,
            audioMultitrackEngine = audioMultitrackEngine,
            frameSourceFactory = failingSourceFactory
        )
        val dummyMp4 = File(workDir, "unreadable.mp4").apply { writeBytes(ByteArray(128)) }
        val project = VideoTimelineProject(
            title = "Strict Decode Check",
            videoTracks = listOf(
                VideoTrack(
                    id = "v1",
                    clips = listOf(
                        VideoClip(
                            id = "c1",
                            sourceFilePath = dummyMp4.absolutePath,
                            displayName = "Broken Clip",
                            sourceDurationMs = 1000L,
                            sourceStartMs = 0L,
                            sourceEndMs = 1000L
                        )
                    )
                )
            )
        )
        val strictRes = runCatching {
            strictEngine.renderCompositedFrameSequence(
                project = project,
                outWidth = 160,
                outHeight = 90,
                fps = 12,
                failOnDecodeError = true,
                onFrameComposed = { _, _, bmp -> bmp.recycle() }
            )
        }
        assertTrue("Expected failure when failOnDecodeError=true and decoder returns null", strictRes.isFailure)
        assertTrue(strictRes.exceptionOrNull()?.message?.contains("Unable to decode video frame", ignoreCase = true) == true)
    }

    @Test
    fun videoAudioSync_playbackSpeed2xHalvesMixedAudioDuration() = runBlocking {
        val wav2s = createSineWav("clip_audio_2s.wav", durationMs = 2000L, freqHz = 440.0)
        val engine = VideoTimelineEngine(
            baseVideoEngine = VideoStudioEngine(),
            resourceManager = resourceManager,
            audioMultitrackEngine = audioMultitrackEngine
        )
        val project = VideoTimelineProject(
            title = "2x Speed Sync Test",
            videoTracks = listOf(
                VideoTrack(
                    id = "v1",
                    clips = listOf(
                        VideoClip(
                            id = "vc1",
                            sourceFilePath = wav2s.absolutePath,
                            displayName = "2x Clip",
                            sourceDurationMs = 2000L,
                            sourceStartMs = 0L,
                            sourceEndMs = 2000L,
                            timelineStartMs = 0L,
                            playbackSpeed = 2.0f
                        )
                    )
                )
            )
        )

        val audioProject = engine.buildCombinedAudioTimeline(project)
        assertNotNull("Expected combined audio timeline for video clip", audioProject)
        val embeddedClip = audioProject!!.tracks.first().clips.first()
        assertEquals(2.0f, embeddedClip.playbackSpeed, 0.001f)
        assertEquals(1000L, embeddedClip.trimmedDurationMs)

        val mixed = audioMultitrackEngine.mixProjectToPcm(audioProject).getOrThrow()
        assertTrue(
            "Expected ~1000ms mixed audio at 2.0x speed, got ${mixed.pcm.durationMs}ms",
            abs(mixed.pcm.durationMs - 1000L) <= 100L
        )
    }

    // ---- 3. Workflow Security (Password Redaction) & Multi-Category Durable Resume ----

    @Test
    fun workflowSecurity_redactsPdfPasswordAndBlocksUnsafeAutoResume() = runBlocking {
        val wfEngine = WorkflowEngine(
            pageEngine = PdfPageEngine(),
            optSecEngine = PdfOptimizeSecurityEngine(),
            signCleanEngine = PdfSignPersonalizeCleanupEngine(),
            imageEngine = ImageStudioEngine()
        )
        val rawSteps = listOf(
            WorkflowStepConfig("s1", WorkflowStepType.PDF_COMPRESS, param1 = "MEDIUM"),
            WorkflowStepConfig("s2", WorkflowStepType.PDF_PROTECT, param1 = "TopSecret123", param2 = "OwnerPass456")
        )
        val sanitized = wfEngine.sanitizeStepsForPersistence(rawSteps)
        assertEquals("", sanitized[1].param1)
        assertEquals("", sanitized[1].param2)
        assertEquals("MEDIUM", sanitized[0].param1)

        // Build a durable checkpoint pointing to step 1 (PDF_PROTECT) with redacted password
        val pdfFile = createTestPdf("secret_target.pdf", pages = 2)
        val db = Room.inMemoryDatabaseBuilder(app, PdfMasterDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = WorkspaceRepository(app, db, SettingsStore(app))
            val stepsJson = json.encodeToString(ListSerializer(WorkflowStepConfig.serializer()), sanitized)
            val cp = WorkflowCheckpointEntity(
                executionId = "wf_sec_1",
                presetName = "Compress & Protect",
                definitionVersionHash = wfEngine.computeWorkflowDefinitionHash("PDF", sanitized),
                immutableStepsJson = stepsJson,
                inputCategory = "PDF",
                originalInputPath = pdfFile.absolutePath,
                originalInputName = pdfFile.name,
                currentCategory = "PDF",
                lastValidFilePath = pdfFile.absolutePath,
                lastValidFileSha256 = repo.computeSha256(pdfFile),
                nextStepIndex = 1,
                totalStepCount = 2,
                status = "INTERRUPTED"
            )
            val integrity = wfEngine.verifyCheckpointIntegrity(cp, validator, resourceManager)
            assertFalse("Checkpoint with redacted PDF_PROTECT password must not auto-resume", integrity.isResumable)
            assertTrue(integrity.issues.any { it.contains("password", ignoreCase = true) })
        } finally {
            db.close()
        }
    }

    @Test
    fun durableWorkflow_multiCategoryResumePreservesOriginalCategoryAndCheckpointsSkippedStep() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, PdfMasterDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = WorkspaceRepository(app, db, SettingsStore(app))
            val wfEngine = WorkflowEngine(
                pageEngine = PdfPageEngine(),
                optSecEngine = PdfOptimizeSecurityEngine(),
                signCleanEngine = PdfSignPersonalizeCleanupEngine(),
                imageEngine = ImageStudioEngine(),
                fileUtilsEngine = FileUtilitiesEngine()
            )
            val pngInput = createTestPng("diagram.png", width = 400, height = 300)
            // Multi-category pipeline: IMAGE -> PDF -> (conditionally skipped compress >5MB) -> ZIP
            val steps = listOf(
                WorkflowStepConfig("m1", WorkflowStepType.IMG_TO_PDF),
                WorkflowStepConfig("m2", WorkflowStepType.PDF_COMPRESS, param1 = "MEDIUM", condition = WorkflowCondition.IF_SIZE_OVER_5MB),
                WorkflowStepConfig("m3", WorkflowStepType.ANY_TO_ZIP, param1 = "bundle.zip")
            )
            val originalHash = wfEngine.computeWorkflowDefinitionHash("IMAGE", steps)

            // Cancel right as step index 2 (ANY_TO_ZIP) begins, after step 1 (PDF_COMPRESS) was conditionally skipped
            var cancelNow = false
            val firstRun = wfEngine.executeDurableWorkflow(
                workspaceRepo = repo,
                presetName = "Image to Archive",
                inputFile = pngInput,
                inputCategory = "IMAGE",
                steps = steps,
                tempFileProvider = { prefix, ext -> File(workDir, "${prefix}_${System.nanoTime()}.$ext") },
                finalOutputProvider = { base, ext -> File(workDir, "${base}_${System.nanoTime()}.$ext") },
                onStepProgress = { idx, _, _ ->
                    if (idx == 2) cancelNow = true
                },
                isCancelled = { cancelNow }
            )
            assertTrue("Expected first run to cancel before ANY_TO_ZIP", firstRun.isFailure)
            val ex = firstRun.exceptionOrNull() as? WorkflowExecutionException
            assertNotNull("Expected WorkflowExecutionException with checkpoint", ex)
            val executionId = ex!!.checkpoint.executionId

            val persistedBefore = repo.getWorkflowCheckpoint(executionId)
            assertNotNull(persistedBefore)
            assertEquals("IMAGE", persistedBefore!!.inputCategory)
            assertEquals("PDF", persistedBefore.currentCategory)
            assertEquals(2, persistedBefore.nextStepIndex)
            assertEquals(originalHash, persistedBefore.definitionVersionHash)

            // Resume from durable checkpoint — must preserve inputCategory="IMAGE" and originalHash
            val resumed = wfEngine.resumeFromDurableCheckpoint(
                entity = persistedBefore,
                workspaceRepo = repo,
                validator = validator,
                resourceManager = resourceManager,
                tempFileProvider = { prefix, ext -> File(workDir, "${prefix}_res_${System.nanoTime()}.$ext") },
                finalOutputProvider = { base, ext -> File(workDir, "${base}_res_${System.nanoTime()}.$ext") }
            )
            assertTrue("Expected multi-category resume to succeed: ${resumed.exceptionOrNull()}", resumed.isSuccess)
            val finalZip = resumed.getOrThrow().outputFile
            assertTrue(finalZip.exists() && finalZip.extension.equals("zip", true))

            val persistedAfter = repo.getWorkflowCheckpoint(executionId)!!
            assertEquals("COMPLETED", persistedAfter.status)
            assertEquals("IMAGE", persistedAfter.inputCategory)
            assertEquals(originalHash, persistedAfter.definitionVersionHash)
        } finally {
            db.close()
        }
    }

    // ---- 4. BatchQueueManager Per-Item Workflow Isolation ----

    @Test
    fun batchQueue_isolatesWorkflowStepsPerEnqueuedItem() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, PdfMasterDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = WorkspaceRepository(app, db, SettingsStore(app))
            val batch = BatchQueueManager(
                workspaceRepo = repo,
                pageEngine = PdfPageEngine(),
                editEngine = PdfEditAndFormEngine(),
                optSecEngine = PdfOptimizeSecurityEngine(),
                signCleanEngine = PdfSignPersonalizeCleanupEngine(),
                imageEngine = ImageStudioEngine(),
                resourceManager = resourceManager
            )
            val f1 = createTestPdf("batch_a.pdf", 1)
            val f2 = createTestPng("batch_b.png")
            val stepsA = listOf(WorkflowStepConfig("a1", WorkflowStepType.PDF_COMPRESS, param1 = "LOW"))
            val stepsB = listOf(WorkflowStepConfig("b1", WorkflowStepType.IMG_TO_PDF))

            batch.enqueueFiles(
                files = listOf(f1.absolutePath to f1.name),
                operation = BatchOperationType.RUN_WORKFLOW_PRESET,
                workflowInputCategory = "PDF",
                workflowSteps = stepsA
            )
            batch.enqueueFiles(
                files = listOf(f2.absolutePath to f2.name),
                operation = BatchOperationType.RUN_WORKFLOW_PRESET,
                workflowInputCategory = "IMAGE",
                workflowSteps = stepsB
            )

            val items = batch.state.value.items
            assertEquals(2, items.size)
            assertEquals("PDF", items[0].workflowInputCategory)
            assertEquals(WorkflowStepType.PDF_COMPRESS, items[0].workflowSteps.first().type)
            assertEquals("IMAGE", items[1].workflowInputCategory)
            assertEquals(WorkflowStepType.IMG_TO_PDF, items[1].workflowSteps.first().type)
        } finally {
            db.close()
        }
    }

    // ---- 5. MediaResourceManager Admission Scheduling ----

    @Test
    fun resourceManager_defersBackgroundDuringInteractiveAndRejectsImpossibleStorage() {
        val interactiveOpId = "test_interactive_export"
        assertTrue(
            resourceManager.beginOperation(
                operationId = interactiveOpId,
                studioLabel = "Video Studio",
                title = "Interactive Video Export",
                phase = StudioWorkflowPhase.EXPORTING,
                priority = OperationPriority.INTERACTIVE
            )
        )
        try {
            val bgDecision = resourceManager.evaluateOperationAdmission(
                estimate = OperationWorkloadEstimate(
                    estimatedOutputBytes = 1024L * 1024L,
                    priority = OperationPriority.BACKGROUND
                ),
                targetDir = workDir
            )
            assertEquals(OperationAdmissionOutcome.QUEUED_WAIT, bgDecision.outcome)

            val impossibleDecision = resourceManager.evaluateOperationAdmission(
                estimate = OperationWorkloadEstimate(
                    estimatedOutputBytes = Long.MAX_VALUE / 4L,
                    priority = OperationPriority.INTERACTIVE
                ),
                targetDir = workDir
            )
            assertEquals(OperationAdmissionOutcome.REJECTED_RESOURCE, impossibleDecision.outcome)
        } finally {
            resourceManager.finishOperation(interactiveOpId, StudioWorkflowPhase.COMPLETED)
        }
    }

    // ---- 6. Room v1 -> v5 Index Migration & Project Deletion Cleanup ----

    @Test
    fun roomMigration_v1ToV5CreatesAllSixIndicesAndProjectDeletionCleansOrphans() = runBlocking {
        val dbName = "fs261_v1_to_v5_${System.nanoTime()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        raw.version = 1
        raw.execSQL("CREATE TABLE IF NOT EXISTS `workspace_documents` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `filePath` TEXT NOT NULL, `folderId` INTEGER, `mimeType` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `isFavorite` INTEGER NOT NULL, `isEncrypted` INTEGER NOT NULL, `isSigned` INTEGER NOT NULL, `lastOpenedAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `modifiedAt` INTEGER NOT NULL, `lastReadPage` INTEGER NOT NULL, `lastZoomScale` REAL NOT NULL, `bookmarkedPagesCsv` TEXT NOT NULL, `sourceTool` TEXT NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `workspace_folders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `colorHex` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `processing_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `toolId` TEXT NOT NULL, `toolTitle` TEXT NOT NULL, `inputFileName` TEXT NOT NULL, `outputFilePath` TEXT, `status` TEXT NOT NULL, `summary` TEXT NOT NULL, `timestamp` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `business_documents` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `docType` TEXT NOT NULL, `documentNumber` TEXT NOT NULL, `customerName` TEXT NOT NULL, `totalFormatted` TEXT NOT NULL, `jsonPayload` TEXT NOT NULL, `exportedPdfPath` TEXT, `updatedAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `saved_profiles` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `role` TEXT NOT NULL, `name` TEXT NOT NULL, `address` TEXT NOT NULL, `email` TEXT NOT NULL, `phone` TEXT NOT NULL, `taxId` TEXT NOT NULL, `logoPath` TEXT)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `saved_signatures` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `label` TEXT NOT NULL, `imagePath` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `favorite_tools` (`toolId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`toolId`))")
        raw.close()

        val migrated = Room.databaseBuilder(app, PdfMasterDatabase::class.java, dbName)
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
            val indexNames = mutableSetOf<String>()
            migrated.openHelper.readableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type = 'index'"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    indexNames += cursor.getString(0)
                }
            }
            val expectedIndices = setOf(
                "index_project_asset_relations_projectId",
                "index_project_tasks_projectId",
                "index_workflow_runs_projectId",
                "index_workflow_checkpoints_status",
                "index_workflow_checkpoints_projectId",
                "index_workflow_checkpoints_updatedAt"
            )
            expectedIndices.forEach { expected ->
                assertTrue("Missing index $expected in $indexNames", expected in indexNames)
            }

            // Verify project deletion detaches checkpoints & workflow runs and clears lastActiveProjectId
            val settingsStore = SettingsStore(app)
            val repo = WorkspaceRepository(app, migrated, settingsStore)
            val projectId = repo.createProject("Temp Project", "For cleanup verification")
            settingsStore.setLastActiveProject(projectId, "Temp Project")

            repo.upsertWorkflowCheckpoint(
                WorkflowCheckpointEntity(
                    executionId = "cp_detach_test",
                    presetName = "Project Pipeline",
                    definitionVersionHash = "hash",
                    immutableStepsJson = "[]",
                    inputCategory = "PDF",
                    originalInputPath = "/tmp/a.pdf",
                    originalInputName = "a.pdf",
                    currentCategory = "PDF",
                    lastValidFilePath = "/tmp/a.pdf",
                    projectId = projectId,
                    status = "INTERRUPTED"
                )
            )
            repo.recordWorkflowRun(
                WorkflowRunHistoryEntity(
                    presetName = "Project Pipeline",
                    inputFilePath = "/tmp/a.pdf",
                    projectId = projectId,
                    status = "COMPLETED",
                    totalStepCount = 1,
                    completedStepCount = 1
                )
            )

            repo.deleteProjectPreservingFiles(projectId)

            val cpAfter = repo.getWorkflowCheckpoint("cp_detach_test")
            assertNotNull("Checkpoint row should be preserved after project deletion", cpAfter)
            assertNull("Checkpoint projectId must be detached (null)", cpAfter!!.projectId)

            val runsAfter = migrated.workflowRunDao().observeAllRuns().first()
            assertEquals(1, runsAfter.size)
            assertNull("WorkflowRun projectId must be detached (null)", runsAfter.first().projectId)

            val settingsAfter = settingsStore.settingsFlow.first()
            assertTrue(
                "lastActiveProjectId must be cleared when active project is deleted, got ${settingsAfter.lastActiveProjectId}",
                settingsAfter.lastActiveProjectId <= 0L
            )
        } finally {
            migrated.close()
            dbFile.delete()
        }
    }
}
