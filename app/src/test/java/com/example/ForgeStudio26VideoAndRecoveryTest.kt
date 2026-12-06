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
import kotlinx.serialization.encodeToString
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
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForgeStudio26VideoAndRecoveryTest {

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
        workDir = File(app.cacheDir, "fs26_test_${System.nanoTime()}").apply { mkdirs() }
        resourceManager = MediaResourceManager(app)
        audioEngine = AudioStudioEngine()
        audioMultitrackEngine = AudioMultitrackEngine(audioEngine, resourceManager)
        validator = UniversalOutputValidator(audioEngine = audioEngine)
    }

    /**
     * Timestamp-keyed synthetic sequential video source that returns distinct colors
     * per time bucket so automated JVM tests verify real frame progression, trim offsets,
     * playback speed scaling, and multi-track compositing deterministically.
     */
    private class TimestampColorVideoSource(
        override val filePath: String,
        override val width: Int = 160,
        override val height: Int = 90
    ) : VideoFrameSource {
        override val rotationDegrees: Int = 0
        override val durationUs: Long = 3_000_000L
        override val mimeType: String = "video/avc"
        override val decoderLabel: String = "TestSequentialTimestampSource"
        override val returnsOwnedBitmap: Boolean = true
        var closed: Boolean = false
            private set
        val requestedTimesUs = mutableListOf<Long>()

        override fun decodeFrameAtUs(targetTimeUs: Long, isCancelled: () -> Boolean): Bitmap? {
            if (isCancelled()) return null
            requestedTimesUs += targetTimeUs
            val ms = targetTimeUs / 1000L
            val color = when {
                ms < 1000L -> Color.rgb(220, 30, 30)   // 0..999ms: Red
                ms < 2000L -> Color.rgb(30, 200, 50)   // 1000..1999ms: Green
                else -> Color.rgb(30, 80, 230)         // >= 2000ms: Blue
            }
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(color)
            }
        }

        override fun close() {
            closed = true
        }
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
                    cs.showText("Forge Studio 2.6 Reliable Page ${idx + 1}")
                    cs.endText()
                }
            }
            doc.save(f)
        }
        return f
    }

    private fun createSineWav(name: String, durationMs: Long = 1000L, freqHz: Double = 440.0): File {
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
     * Generates a structurally valid binary ISO-BMFF MP4 container (`ftyp` + `moov` with `vide`
     * and optional `soun` tracks + `stsz` sample counts + `mdat`) for container/stream verification tests.
     */
    private fun writeSyntheticIsoBmffMp4(
        outFile: File,
        videoSampleCount: Int = 24,
        includeAudioTrack: Boolean = true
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
            dos.writeInt(0) // version + flags
            dos.writeInt(64) // constant sample size
            dos.writeInt(sampleCount)
            return box("stsz", baos.toByteArray())
        }

        fun hdlrBox(handlerType: String): ByteArray {
            val baos = ByteArrayOutputStream()
            val dos = DataOutputStream(baos)
            dos.writeInt(0) // version + flags
            dos.writeInt(0) // pre_defined
            dos.write(handlerType.toByteArray(Charsets.US_ASCII), 0, 4)
            dos.write(ByteArray(12)) // reserved
            dos.write("ForgeTrack\u0000".toByteArray(Charsets.US_ASCII))
            return box("hdlr", baos.toByteArray())
        }

        fun tkhdBox(width: Int, height: Int): ByteArray {
            val payload = ByteArray(84)
            val bb = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.BIG_ENDIAN)
            bb.putInt(0, 0x00000003) // version=0, flags=enabled|in_movie
            bb.putInt(12, 1)         // track_id
            bb.putInt(20, 2000)      // duration
            bb.putInt(76, width shl 16)
            bb.putInt(80, height shl 16)
            return box("tkhd", payload)
        }

        fun mdhdBox(timescale: Int = 1000, duration: Int = 2000): ByteArray {
            val payload = ByteArray(24)
            val bb = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.BIG_ENDIAN)
            bb.putInt(0, 0)          // version=0, flags=0
            bb.putInt(12, timescale)
            bb.putInt(16, duration)
            return box("mdhd", payload)
        }

        fun trakBox(handlerType: String, samples: Int): ByteArray {
            val stbl = box("stbl", stszBox(samples))
            val minf = box("minf", stbl)
            val mdia = box("mdia", mdhdBox() + hdlrBox(handlerType) + minf)
            val tkhd = if (handlerType == "vide") tkhdBox(1280, 720) else tkhdBox(0, 0)
            return box("trak", tkhd + mdia)
        }

        val ftypPayload = ByteArrayOutputStream().apply {
            val dos = DataOutputStream(this)
            dos.write("isom".toByteArray(Charsets.US_ASCII))
            dos.writeInt(512)
            dos.write("isommp42".toByteArray(Charsets.US_ASCII))
        }.toByteArray()

        val moovPayload = ByteArrayOutputStream().apply {
            write(trakBox("vide", videoSampleCount))
            if (includeAudioTrack) {
                write(trakBox("soun", (videoSampleCount * 2).coerceAtLeast(1)))
            }
        }.toByteArray()

        val mdatPayload = ByteArray(1024) { (it % 251).toByte() }

        FileOutputStream(outFile).use { fos ->
            fos.write(box("ftyp", ftypPayload))
            fos.write(box("moov", moovPayload))
            fos.write(box("mdat", mdatPayload))
        }
        return outFile
    }

    // ---- STAGE ONE: Sequential Video Frame Stepping, Preview/Export Parity & MP4 Verification ----

    @Test
    fun videoEngine_sequentialFrameSteppingTrimSpeedAndPreviewExportParity() = runBlocking {
        val fakeClipFile = File(workDir, "clip_a.mp4").apply { writeBytes(ByteArray(256) { 1 }) }
        val sourcesCreated = mutableListOf<TimestampColorVideoSource>()
        val factory = VideoFrameSourceFactory { file, _, _ ->
            TimestampColorVideoSource(file.absolutePath).also { sourcesCreated += it }
        }
        val engine = VideoTimelineEngine(
            baseVideoEngine = VideoStudioEngine(),
            resourceManager = resourceManager,
            audioMultitrackEngine = audioMultitrackEngine,
            frameSourceFactory = factory
        )

        // Trim clip to start at 500ms, end at 3000ms, playback speed 1.0x
        val clip = VideoClip(
            id = "c1",
            sourceFilePath = fakeClipFile.absolutePath,
            displayName = "Clip A",
            sourceDurationMs = 3000L,
            sourceStartMs = 500L,
            sourceEndMs = 3000L,
            timelineStartMs = 0L,
            playbackSpeed = 1.0f
        )
        val project = VideoTimelineProject(
            title = "Sequential Parity Test",
            videoTracks = listOf(VideoTrack(id = "v1", name = "Video 1", clips = listOf(clip))),
            overlayTracks = listOf(
                VideoOverlayTrack(
                    items = listOf(
                        VideoOverlayItem(
                            id = "ov1",
                            kind = VideoOverlayKind.SHAPE_OVERLAY,
                            text = "Banner",
                            startMs = 0L,
                            endMs = 2500L,
                            colorArgb = Color.rgb(255, 220, 0)
                        )
                    )
                )
            )
        )

        // Verify source timestamp resolution with trim-in and playback speed
        assertEquals(500L, engine.resolveClipSourceTimeMs(clip, 0L))
        assertEquals(1500L, engine.resolveClipSourceTimeMs(clip, 1000L))
        assertEquals(2500L, engine.resolveClipSourceTimeMs(clip, 2000L))

        val fastClip = clip.copy(playbackSpeed = 2.0f)
        assertEquals(1500L, engine.resolveClipSourceTimeMs(fastClip, 500L))

        // Render sequential 12fps frames over 2500ms and verify monotonic PTS + distinct color transitions:
        // t=0ms -> src=500ms (RED), t=1000ms (frame 12) -> src=1500ms (GREEN), t=2000ms (frame 24) -> src=2500ms (BLUE)
        val sampledByIndex = mutableMapOf<Int, Int>()
        val ptsList = mutableListOf<Long>()
        val (renderedCount, decoderUsed) = engine.renderCompositedFrameSequence(
            project = project,
            outWidth = 160,
            outHeight = 90,
            fps = 12,
            onFrameComposed = { idx, ptsUs, bmp ->
                ptsList += ptsUs
                if (idx == 0 || idx == 12 || idx == 24) {
                    sampledByIndex[idx] = bmp.getPixel(10, 10)
                }
            }
        )
        assertTrue("Must render at least 25 frames at 12fps over 2.5s", renderedCount >= 25)
        assertTrue("Decoder label should report our sequential source", decoderUsed.contains("TestSequentialTimestampSource"))
        // Strictly monotonic PTS across all frames
        for (i in 1 until ptsList.size) {
            assertTrue("PTS must be strictly monotonic", ptsList[i] > ptsList[i - 1])
        }

        val c0 = sampledByIndex[0]!!
        val c12 = sampledByIndex[12]!!
        val c24 = sampledByIndex[24]!!
        assertTrue("Frame 0 (src=500ms) must be red-dominant", Color.red(c0) > 180 && Color.green(c0) < 80)
        assertTrue("Frame 12 (src=1500ms) must be green-dominant", Color.green(c12) > 160 && Color.red(c12) < 80)
        assertTrue("Frame 24 (src=2500ms) must be blue-dominant", Color.blue(c24) > 180 && Color.red(c24) < 80)

        // Verify preview frame at t=1000ms matches export frame 12 exactly (shared compositing core)
        val previewBmp = engine.renderPreviewFrameAt(project, 1000L, targetWidth = 160, targetHeight = 90).getOrThrow()
        assertEquals("Preview and export frame at 1000ms must share identical pixel output", c12, previewBmp.getPixel(10, 10))
        previewBmp.recycle()

        // Verify every opened VideoFrameSource was properly closed (no decoder leaks)
        assertTrue("All video decoder sources must be closed after render", sourcesCreated.isNotEmpty() && sourcesCreated.all { it.closed })
    }

    @Test
    fun videoEngine_mp4BoxInspectorVerifiesValidAndRejectsCorruptContainers() {
        val validMp4 = writeSyntheticIsoBmffMp4(File(workDir, "valid_av.mp4"), videoSampleCount = 30, includeAudioTrack = true)
        val validReport = Mp4BoxInspector.verifyMp4Output(validMp4, requireAudioTrack = true)
        assertTrue("Valid MP4 with video + audio must pass verification: ${validReport.summary}", validReport.isValid)
        assertTrue("Must detect video track", validReport.hasVideoTrack)
        assertTrue("Must detect audio track", validReport.hasAudioTrack)
        assertTrue("Must report non-zero video frames", validReport.videoSampleCount >= 30)

        val videoOnlyMp4 = writeSyntheticIsoBmffMp4(File(workDir, "video_only.mp4"), videoSampleCount = 15, includeAudioTrack = false)
        val missingAudioReport = Mp4BoxInspector.verifyMp4Output(videoOnlyMp4, requireAudioTrack = true)
        assertFalse("Strict verification must reject video-only MP4 when audio was required", missingAudioReport.isValid)
        assertTrue(missingAudioReport.hasVideoTrack)
        assertFalse(missingAudioReport.hasAudioTrack)

        val mutedReport = Mp4BoxInspector.verifyMp4Output(videoOnlyMp4, requireAudioTrack = false)
        assertTrue("Video-only MP4 must pass when audio was explicitly muted", mutedReport.isValid)

        val corruptMp4 = File(workDir, "corrupt.mp4").apply { writeText("NOT_AN_MP4_CONTAINER") }
        val corruptReport = Mp4BoxInspector.verifyMp4Output(corruptMp4, requireAudioTrack = false)
        assertFalse("Corrupt container must fail verification", corruptReport.isValid)
    }

    @Test
    fun videoEngine_strictAudioPolicyDefaultsOffAndAudioMixSynchronizes() = runBlocking {
        val defaults = VideoExportSettings()
        assertFalse("allowVideoOnlyFallback must default to false so audio is never silently dropped", defaults.allowVideoOnlyFallback)

        val wavA = createSineWav("track_a.wav", durationMs = 600L, freqHz = 440.0)
        val wavB = createSineWav("track_b.wav", durationMs = 600L, freqHz = 660.0)
        val project = VideoTimelineProject(
            title = "Audio Sync Mix",
            videoTracks = listOf(VideoTrack(id = "v1", name = "V1")),
            audioTracks = listOf(
                VideoAudioTrack(
                    id = "a1",
                    name = "Music",
                    clips = listOf(
                        VideoAudioClip(sourceFilePath = wavA.absolutePath, displayName = "A", sourceDurationMs = 600L, sourceStartMs = 0L, sourceEndMs = 600L, timelineStartMs = 0L),
                        VideoAudioClip(sourceFilePath = wavB.absolutePath, displayName = "B", sourceDurationMs = 600L, sourceStartMs = 0L, sourceEndMs = 600L, timelineStartMs = 600L)
                    )
                )
            )
        )
        val engine = VideoTimelineEngine(VideoStudioEngine(), resourceManager, audioMultitrackEngine)
        val mixedWav = File(workDir, "mixed_sync.wav")
        val mixedResult = engine.mixProjectAudioToWav(project, mixedWav).getOrThrow()
        assertNotNull("Expected non-silent mixed WAV from external audio tracks", mixedResult)
        assertTrue(mixedWav.exists() && mixedWav.length() > 1000L)
    }

    // ---- STAGE TWO: Durable Workflow Checkpoint Process-Death Recovery & Integrity ----

    @Test
    fun durableWorkflowRecovery_survivesDatabaseCloseAndResumesWithoutRepeatingCompletedSteps() = runBlocking {
        val dbName = "durable_wf_${System.nanoTime()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        val sourcePdf = createTestPdf("source_contract.pdf", pages = 2)

        val workflowEngine = WorkflowEngine(
            pageEngine = PdfPageEngine(),
            optSecEngine = PdfOptimizeSecurityEngine(),
            signCleanEngine = PdfSignPersonalizeCleanupEngine(),
            imageEngine = ImageStudioEngine(),
            videoEngine = VideoStudioEngine(),
            audioEngine = audioEngine,
            docTextEngine = DocumentTextStudioEngine(),
            fileUtilsEngine = FileUtilitiesEngine()
        )

        val steps = listOf(
            WorkflowStepConfig("s1", WorkflowStepType.PDF_SCRUB_METADATA),
            WorkflowStepConfig("s2", WorkflowStepType.PDF_COMPRESS, param1 = "MEDIUM")
        )
        val defHash = workflowEngine.computeWorkflowDefinitionHash("PDF", steps)

        // Phase 1: Open DB #1, execute Step 1, persist durable intermediate + RUNNING checkpoint (simulating crash mid-step 2)
        val db1 = Room.databaseBuilder(app, PdfMasterDatabase::class.java, dbName)
            .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
            .allowMainThreadQueries()
            .build()
        val settings1 = SettingsStore(app)
        val repo1 = WorkspaceRepository(app, db1, settings1)
        val sourceShaBefore = repo1.computeSha256(sourcePdf)

        val step1Out = File(workDir, "step1_scrubbed.pdf")
        PdfSignPersonalizeCleanupEngine().cleanDocument(
            sourceFile = sourcePdf,
            outputFile = step1Out,
            removeMetadata = true,
            removeCommentsAndAnnotations = false
        )
        val durableIntermediate = repo1.copyToDurableCheckpointFile("exec_crash_1", 0, step1Out)
        val intermediateSha = repo1.computeSha256(durableIntermediate)
        val step1Log = WorkflowStepLog(stepIndex = 0, stepLabel = "Scrub Metadata", succeeded = true, detail = "Scrubbed metadata", durationMs = 12L)

        repo1.upsertWorkflowCheckpoint(
            WorkflowCheckpointEntity(
                executionId = "exec_crash_1",
                presetName = "Clean & Compress PDF",
                definitionVersionHash = defHash,
                immutableStepsJson = json.encodeToString(steps),
                inputCategory = "PDF",
                originalInputPath = sourcePdf.absolutePath,
                originalInputName = sourcePdf.name,
                originalInputSha256 = sourceShaBefore,
                currentCategory = "PDF",
                lastValidFilePath = durableIntermediate.absolutePath,
                lastValidFileSha256 = intermediateSha,
                nextStepIndex = 1,
                totalStepCount = 2,
                completedStepIndexesCsv = "0",
                stepLogsJson = json.encodeToString(listOf(step1Log)),
                completedSummariesJson = json.encodeToString(listOf("Scrubbed metadata")),
                status = "RUNNING"
            )
        )
        // Simulate process death by closing DB #1 completely
        db1.close()

        // Phase 2: Cold restart — open fresh DB #2 + fresh WorkspaceRepository + fresh WorkflowEngine
        val db2 = Room.databaseBuilder(app, PdfMasterDatabase::class.java, dbName)
            .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
            .allowMainThreadQueries()
            .build()
        try {
            val repo2 = WorkspaceRepository(app, db2, SettingsStore(app))
            repo2.markInterruptedWorkflowsOnStartup()

            val loaded = repo2.getWorkflowCheckpoint("exec_crash_1")
            assertNotNull(loaded)
            assertEquals("INTERRUPTED", loaded!!.status)

            val integrity = workflowEngine.verifyCheckpointIntegrity(loaded, validator, resourceManager)
            assertTrue("Integrity check must pass before resume: ${integrity.summary}", integrity.isResumable)

            val resumed = workflowEngine.resumeFromDurableCheckpoint(
                entity = loaded,
                workspaceRepo = repo2,
                validator = validator,
                resourceManager = resourceManager,
                tempFileProvider = { prefix, ext -> File(workDir, "${prefix}_${System.nanoTime()}.$ext") },
                finalOutputProvider = { base, ext -> File(workDir, "${base}_resumed.$ext") }
            ).getOrThrow()

            assertTrue("Resumed output file must exist", resumed.outputFile.exists())
            assertEquals("Total step logs must include Step 1 + Step 2 without duplicating Step 1", 2, resumed.stepLogs.size)
            assertEquals("Step 1 log must be preserved from checkpoint", 0, resumed.stepLogs[0].stepIndex)
            assertEquals("Step 2 must execute cleanly on resume", 1, resumed.stepLogs[1].stepIndex)
            assertTrue("Resumed output must pass UniversalOutputValidator", validator.validateOutput(resumed.outputFile, sourcePdf).isValid)

            val afterCheckpoint = repo2.getWorkflowCheckpoint("exec_crash_1")
            assertEquals("COMPLETED", afterCheckpoint?.status)
            assertEquals("Original source file must remain completely untouched", sourceShaBefore, repo2.computeSha256(sourcePdf))

            // Negative integrity checks: tampered intermediate, missing intermediate & stale definition hash
            val tamperedFile = File(workDir, "tampered.pdf").apply { writeText("TAMPERED_BYTES") }
            val tamperedCp = loaded.copy(lastValidFilePath = tamperedFile.absolutePath)
            val tamperedCheck = workflowEngine.verifyCheckpointIntegrity(tamperedCp, validator, resourceManager)
            assertFalse("Tampered intermediate SHA-256 mismatch must block resume", tamperedCheck.isResumable)

            val missingCp = loaded.copy(lastValidFilePath = File(workDir, "does_not_exist.pdf").absolutePath)
            val missingCheck = workflowEngine.verifyCheckpointIntegrity(missingCp, validator, resourceManager)
            assertFalse("Missing intermediate file must block resume", missingCheck.isResumable)

            val hashMismatchCp = loaded.copy(definitionVersionHash = "stale_hash_v0")
            val hashCheck = workflowEngine.verifyCheckpointIntegrity(hashMismatchCp, validator, resourceManager)
            assertFalse("Definition hash mismatch must block unsafe resume", hashCheck.isResumable)
        } finally {
            db2.close()
            dbFile.delete()
        }
    }

    // ---- STAGE FOUR: Project Asset Health Audit & Relink ----

    @Test
    fun projectAssetHealth_detectsHealthyModifiedEmptyMissingAndRelinksCleanly() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, PdfMasterDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = WorkspaceRepository(app, db, SettingsStore(app))
            val healthyPdf = createTestPdf("healthy.pdf", 1)
            val modifiedPdf = createTestPdf("modified.pdf", 1)
            val emptyPdf = createTestPdf("empty.pdf", 1)
            val missingPdf = createTestPdf("missing.pdf", 1)

            val dHealthy = repo.registerFileInWorkspace(healthyPdf, sourceTool = "TEST")
            val dModified = repo.registerFileInWorkspace(modifiedPdf, sourceTool = "TEST")
            val dEmpty = repo.registerFileInWorkspace(emptyPdf, sourceTool = "TEST")
            val dMissing = repo.registerFileInWorkspace(missingPdf, sourceTool = "TEST")

            // Mutate disk state after registration
            modifiedPdf.appendText("\n% external edit")
            emptyPdf.writeBytes(ByteArray(0))
            missingPdf.delete()

            val audit = repo.auditProjectAssetHealth(listOf(dHealthy, dModified, dEmpty, dMissing))
                .associateBy { it.document.id }

            assertEquals(ProjectAssetHealthStatus.HEALTHY, audit[dHealthy.id]?.status)
            assertEquals(ProjectAssetHealthStatus.MODIFIED_ON_DISK, audit[dModified.id]?.status)
            assertEquals(ProjectAssetHealthStatus.EMPTY_FILE, audit[dEmpty.id]?.status)
            assertEquals(ProjectAssetHealthStatus.MISSING_FILE, audit[dMissing.id]?.status)

            // Relink missing document to a valid replacement file
            val replacement = createTestPdf("restored.pdf", 2)
            val relinked = repo.relinkDocumentFile(dMissing.id, replacement).getOrThrow()
            val afterAudit = repo.auditProjectAssetHealth(listOf(relinked))
            assertEquals(ProjectAssetHealthStatus.HEALTHY, afterAudit.first().status)
        } finally {
            db.close()
        }
    }

    // ---- STAGE FIVE: Built-In Workflow Template Audit ----

    @Test
    fun builtInWorkflowTemplates_allEightValidateWithZeroPipelineErrors() {
        val workflowEngine = WorkflowEngine(
            pageEngine = PdfPageEngine(),
            optSecEngine = PdfOptimizeSecurityEngine(),
            signCleanEngine = PdfSignPersonalizeCleanupEngine(),
            imageEngine = ImageStudioEngine(),
            videoEngine = VideoStudioEngine(),
            audioEngine = audioEngine,
            docTextEngine = DocumentTextStudioEngine(),
            fileUtilsEngine = FileUtilitiesEngine()
        )
        assertEquals(8, BuiltInWorkflowTemplates.catalog.size)
        BuiltInWorkflowTemplates.catalog.forEach { tpl ->
            val validation = workflowEngine.validatePipeline(tpl.inputCategory, tpl.steps)
            assertTrue("Template '${tpl.name}' failed validation: ${validation.errorMessage}", validation.isValid)
        }
    }

    // ---- STAGE SIX: Resource-Aware Operation Scheduling ----

    @Test
    fun resourceManager_admitsNominalDefersBackgroundDuringInteractiveAndRejectsLowStorage() {
        val nominal = resourceManager.evaluateOperationAdmission(
            OperationWorkloadEstimate(estimatedOutputBytes = 1024L * 1024L, priority = OperationPriority.INTERACTIVE)
        )
        assertTrue(
            "Nominal interactive job should be admitted or safely degraded",
            nominal.outcome == OperationAdmissionOutcome.ADMITTED || nominal.outcome == OperationAdmissionOutcome.THROTTLED_DEGRADE
        )

        val hugeStorage = resourceManager.evaluateOperationAdmission(
            OperationWorkloadEstimate(estimatedOutputBytes = Long.MAX_VALUE / 4, priority = OperationPriority.INTERACTIVE)
        )
        assertEquals(OperationAdmissionOutcome.REJECTED_RESOURCE, hugeStorage.outcome)

        // Start an interactive operation — background work must be deferred with QUEUED_WAIT (no unsafe preemption)
        assertTrue(
            resourceManager.beginOperation(
                operationId = "export_interactive_1",
                studioLabel = "Video Studio",
                title = "Export MP4",
                phase = StudioWorkflowPhase.EXPORTING,
                priority = OperationPriority.INTERACTIVE
            )
        )
        assertFalse("Duplicate active operationId must be blocked", resourceManager.beginOperation("export_interactive_1", "Video Studio", "Dup"))
        val bgDecision = resourceManager.evaluateOperationAdmission(
            OperationWorkloadEstimate(estimatedOutputBytes = 512L * 1024L, priority = OperationPriority.BACKGROUND)
        )
        assertEquals(OperationAdmissionOutcome.QUEUED_WAIT, bgDecision.outcome)

        resourceManager.finishOperation("export_interactive_1", StudioWorkflowPhase.COMPLETED)
        val bgAfter = resourceManager.evaluateOperationAdmission(
            OperationWorkloadEstimate(estimatedOutputBytes = 512L * 1024L, priority = OperationPriority.BACKGROUND)
        )
        assertNotEquals(OperationAdmissionOutcome.QUEUED_WAIT, bgAfter.outcome)
    }

    // ---- STAGE SEVEN: Room Migrations 1 -> 4 and 3 -> 4 ----

    @Test
    fun roomMigration_v1ToV4_preservesLegacyDocumentsAndCreatesAllV4Tables() = runBlocking {
        val dbName = "mig_v1_v4_${System.nanoTime()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        raw.version = 1
        raw.execSQL("CREATE TABLE IF NOT EXISTS `workspace_documents` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `filePath` TEXT NOT NULL, `folderId` INTEGER, `mimeType` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `isFavorite` INTEGER NOT NULL, `isEncrypted` INTEGER NOT NULL, `isSigned` INTEGER NOT NULL, `lastOpenedAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `modifiedAt` INTEGER NOT NULL, `lastReadPage` INTEGER NOT NULL, `lastZoomScale` REAL NOT NULL, `bookmarkedPagesCsv` TEXT NOT NULL, `sourceTool` TEXT NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `workspace_folders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `colorHex` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `processing_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `toolId` TEXT NOT NULL, `toolTitle` TEXT NOT NULL, `inputFileName` TEXT NOT NULL, `outputFilePath` TEXT, `status` TEXT NOT NULL, `summary` TEXT NOT NULL, `timestamp` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `business_documents` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `docType` TEXT NOT NULL, `documentNumber` TEXT NOT NULL, `customerName` TEXT NOT NULL, `totalFormatted` TEXT NOT NULL, `jsonPayload` TEXT NOT NULL, `exportedPdfPath` TEXT, `updatedAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `saved_profiles` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `role` TEXT NOT NULL, `name` TEXT NOT NULL, `address` TEXT NOT NULL, `email` TEXT NOT NULL, `phone` TEXT NOT NULL, `taxId` TEXT NOT NULL, `logoPath` TEXT)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `saved_signatures` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `label` TEXT NOT NULL, `imagePath` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `favorite_tools` (`toolId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`toolId`))")
        raw.execSQL("INSERT INTO workspace_documents (id, name, filePath, mimeType, sizeBytes, pageCount, isFavorite, isEncrypted, isSigned, lastOpenedAt, createdAt, modifiedAt, lastReadPage, lastZoomScale, bookmarkedPagesCsv, sourceTool) VALUES (1, 'v1_legacy.pdf', '/tmp/v1_legacy.pdf', 'application/pdf', 2048, 3, 1, 0, 0, 100, 100, 100, 0, 1.0, '', 'LEGACY')")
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
            val docs = migrated.documentDao().observeAllDocuments().first()
            assertEquals(1, docs.size)
            assertEquals("v1_legacy.pdf", docs.first().name)
            assertEquals("PDF", docs.first().mediaCategory)

            // Verify v4 workflow_checkpoints table works cleanly
            migrated.workflowCheckpointDao().upsert(
                WorkflowCheckpointEntity(
                    executionId = "cp_v4_check",
                    presetName = "Migrated Pipeline",
                    definitionVersionHash = "abc",
                    immutableStepsJson = "[]",
                    inputCategory = "PDF",
                    originalInputPath = "/tmp/v1_legacy.pdf",
                    originalInputName = "v1_legacy.pdf",
                    currentCategory = "PDF",
                    lastValidFilePath = "/tmp/v1_legacy.pdf",
                    status = "INTERRUPTED"
                )
            )
            assertEquals(1, migrated.workflowCheckpointDao().getAllSnapshot().size)
        } finally {
            migrated.close()
            dbFile.delete()
        }
    }
}
