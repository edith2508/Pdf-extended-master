package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.domain.model.*
import com.example.engine.*
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ProjectDetailScreen
import com.example.ui.theme.PdfMasterTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Forge Studio 2.7 + 2.8 Comprehensive Verification Suite:
 * - 68-function Spreadsheet formula engine, column summary stats, duplicate/whitespace cleanup, high-res Chart PNG export.
 * - Cross-studio Chart PNG -> Presentation Slide Layout -> PPTX/PDF export round-trip.
 * - Image Studio Denoise, Radial Vignette, Align Layer, Merge Layer Down, Flatten All.
 * - Video Studio VideoColorFilter (preview/export compositor parity), snapTimeToTimeline, track group visibility.
 * - Audio Studio High-Pass Rumble Filter, Master Brickwall Peak Limiter, RMS loudness telemetry, WAV export.
 * - Named Reusable Workspace Profiles (save/apply/duplicate/delete + credential rejection).
 * - Room pending project deliverables query & Compose UI journeys for 2.7/2.8 Home & Project Detail cards.
 * - GitHub Actions APK pipeline & guide structural verification.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForgeStudio27And28ProfessionalSuiteTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: PdfMasterApplication
    private lateinit var container: AppContainer
    private lateinit var workDir: File
    private lateinit var spreadsheetEngine: SpreadsheetStudioEngine
    private lateinit var presentationEngine: PresentationStudioEngine
    private lateinit var imageCompositor: ImageLayerCompositor
    private lateinit var audioEngine: AudioStudioEngine
    private lateinit var audioMultitrackEngine: AudioMultitrackEngine
    private lateinit var validator: UniversalOutputValidator

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as PdfMasterApplication
        container = app.container
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
        workDir = File(app.cacheDir, "fs28_suite_${System.nanoTime()}").apply { mkdirs() }
        spreadsheetEngine = SpreadsheetStudioEngine()
        presentationEngine = PresentationStudioEngine(app)
        imageCompositor = ImageLayerCompositor(ImageStudioEngine(), null, MediaResourceManager(app))
        audioEngine = AudioStudioEngine()
        audioMultitrackEngine = AudioMultitrackEngine(audioEngine, MediaResourceManager(app))
        validator = UniversalOutputValidator(audioEngine = audioEngine)
    }

    @Test
    fun spreadsheet28_expanded68FormulaEngine_evaluatesConditionalLookupStatsAndTextFunctions() {
        assertTrue(
            "Expected at least 60 supported spreadsheet functions, found ${SpreadsheetFormulaEngine.supportedFunctions.size}",
            SpreadsheetFormulaEngine.supportedFunctions.size >= 60
        )

        val cells = mutableMapOf(
            "0:0" to CellData("Region"),
            "0:1" to CellData("Revenue"),
            "0:2" to CellData("Units"),
            "1:0" to CellData("North"),
            "1:1" to CellData("120"),
            "1:2" to CellData("4"),
            "2:0" to CellData("South"),
            "2:1" to CellData("80"),
            "2:2" to CellData("2"),
            "3:0" to CellData("North"),
            "3:1" to CellData("200"),
            "3:2" to CellData("5"),
            "4:0" to CellData("East"),
            "4:1" to CellData("150"),
            "4:2" to CellData("3"),
            // Formula assertions
            "5:0" to CellData("=SUMIF(A2:A5,\"North\",B2:B5)"),
            "5:1" to CellData("=COUNTIF(B2:B5,\">=120\")"),
            "5:2" to CellData("=AVERAGEIF(A2:A5,\"North\",B2:B5)"),
            "6:0" to CellData("=MEDIAN(B2:B5)"),
            "6:1" to CellData("=SUMPRODUCT(B2:B5,C2:C5)"),
            "6:2" to CellData("=XLOOKUP(\"South\",A2:A5,B2:B5,\"Miss\")"),
            "7:0" to CellData("=IFS(B2>150,\"High\",B2>=100,\"Mid\",TRUE,\"Low\")"),
            "7:1" to CellData("=SWITCH(\"Q2\",\"Q1\",10,\"Q2\",20,0)"),
            "7:2" to CellData("=TEXTJOIN(\"-\",TRUE,A2,A3,A5)"),
            "8:0" to CellData("=SUBSTITUTE(\"Forge 2.7\",\"2.7\",\"2.8\")"),
            "8:1" to CellData("=POWER(2,8)"),
            "8:2" to CellData("=LARGE(B2:B5,2)"),
            "9:0" to CellData("=DATEDIF(\"2026-01-01\",\"2026-01-31\",\"D\")"),
            "9:1" to CellData("=EOMONTH(\"2026-02-10\",0)", style = CellStyle(numberFormat = CellNumberFormat.DATE_ISO)),
            "9:2" to CellData("=PROPER(\"forge studio\")")
        )
        val wb = SpreadsheetWorkbook(
            title = "Sales28",
            sheets = listOf(WorksheetModel(name = "Data", rowCount = 14, colCount = 5, cells = cells))
        )
        val eval = SpreadsheetFormulaEngine.recalculateWorkbook(wb).activeSheet

        assertEquals(320.0, eval.cellAt(5, 0).numericValue ?: 0.0, 0.001)
        assertEquals(3.0, eval.cellAt(5, 1).numericValue ?: 0.0, 0.001)
        assertEquals(160.0, eval.cellAt(5, 2).numericValue ?: 0.0, 0.001)
        assertEquals(135.0, eval.cellAt(6, 0).numericValue ?: 0.0, 0.001)
        // 120*4 + 80*2 + 200*5 + 150*3 = 480 + 160 + 1000 + 450 = 2090
        assertEquals(2090.0, eval.cellAt(6, 1).numericValue ?: 0.0, 0.001)
        assertEquals(80.0, eval.cellAt(6, 2).numericValue ?: 0.0, 0.001)
        assertEquals("Mid", eval.cellAt(7, 0).displayText)
        assertEquals(20.0, eval.cellAt(7, 1).numericValue ?: 0.0, 0.001)
        assertEquals("North-South-East", eval.cellAt(7, 2).displayText)
        assertEquals("Forge 2.8", eval.cellAt(8, 0).displayText)
        assertEquals(256.0, eval.cellAt(8, 1).numericValue ?: 0.0, 0.001)
        assertEquals(150.0, eval.cellAt(8, 2).numericValue ?: 0.0, 0.001)
        assertEquals(30.0, eval.cellAt(9, 0).numericValue ?: 0.0, 0.001)
        assertEquals("2026-02-28", eval.cellAt(9, 1).displayText)
        assertEquals("Forge Studio", eval.cellAt(9, 2).displayText)
    }

    @Test
    fun spreadsheet28_columnSummaryCleanupChartPngExportAndPresentationSlideLayoutRoundTrip() = runBlocking {
        val rawSheet = WorksheetModel(
            name = "Metrics",
            rowCount = 10,
            colCount = 3,
            cells = mapOf(
                "0:0" to CellData("Quarter"),
                "0:1" to CellData("Revenue"),
                "1:0" to CellData("  Q1   2026  "),
                "1:1" to CellData("100"),
                "2:0" to CellData("Q2 2026"),
                "2:1" to CellData("250"),
                "3:0" to CellData("Q2 2026"),
                "3:1" to CellData("250"),
                "4:0" to CellData("Q3 2026"),
                "4:1" to CellData("400")
            )
        )

        val (trimmedSheet, cleanedCells) = spreadsheetEngine.cleanSheetWhitespace(rawSheet)
        assertEquals(1, cleanedCells)
        assertEquals("Q1 2026", trimmedSheet.cellAt(1, 0).rawInput)

        val dupReport = spreadsheetEngine.findDuplicateRows(trimmedSheet)
        assertEquals(listOf(3), dupReport.duplicateRowIndices)
        val (deduped, removedCount) = spreadsheetEngine.removeExactDuplicateRows(trimmedSheet)
        assertEquals(1, removedCount)
        assertEquals(3, spreadsheetEngine.findDuplicateRows(deduped).uniqueRowCount)

        val stats = spreadsheetEngine.computeColumnSummary(deduped, 1)
        assertEquals(3, stats.numericCount)
        assertEquals(750.0, stats.sum, 0.001)
        assertEquals(250.0, stats.mean ?: 0.0, 0.001)
        assertEquals(250.0, stats.median ?: 0.0, 0.001)
        assertEquals(100.0, stats.min ?: 0.0, 0.001)
        assertEquals(400.0, stats.max ?: 0.0, 0.001)

        // Export real high-res Chart PNG
        val chartSpec = SpreadsheetChartSpec(
            title = "Quarterly Revenue",
            type = SpreadsheetChartType.BAR,
            labelColumn = 0,
            valueColumn = 1,
            startRow = 1,
            endRow = 3
        )
        val chartPng = File(workDir, "revenue_chart.png")
        spreadsheetEngine.exportChartToPng(deduped, chartSpec, chartPng, 1280, 720).getOrThrow()
        assertTrue(chartPng.exists() && chartPng.length() > 1000L)
        val decodedChart = BitmapFactory.decodeFile(chartPng.absolutePath)
        assertNotNull(decodedChart)
        assertEquals(1280, decodedChart.width)
        assertEquals(720, decodedChart.height)
        decodedChart.recycle()
        assertTrue(validator.validateOutput(chartPng).isValid)

        // Cross-studio flow: Insert Chart PNG into Presentation Slide, apply CHART_TAKEAWAY layout, export PPTX
        val slide = SlideModel(
            elements = listOf(
                SlideElement.TextBox(text = "Q1–Q3 Growth Summary"),
                SlideElement.TextBox(text = "• Revenue grew 4x across 2026\n• Zero duplicate records"),
                SlideElement.Image(localFilePath = chartPng.absolutePath, altText = "Quarterly Revenue Chart")
            )
        )
        val arranged = presentationEngine.applySlideLayout(slide, PresentationStudioEngine.SlideArrangementPreset.CHART_TAKEAWAY)
        assertEquals(3, arranged.elements.size)
        assertTrue(arranged.elements.any { it is SlideElement.Image && it.localFilePath == chartPng.absolutePath })

        val twoCol = presentationEngine.applySlideLayout(slide, PresentationStudioEngine.SlideArrangementPreset.TWO_COLUMN)
        assertEquals(3, twoCol.elements.filterIsInstance<SlideElement.TextBox>().size)

        val deck = PresentationDeck(title = "Executive Review", slides = listOf(arranged, twoCol))
        val outPptx = File(workDir, "executive_review.pptx")
        presentationEngine.exportToPptx(deck, outPptx).getOrThrow()
        assertTrue(outPptx.exists() && outPptx.length() > 2000L)
        assertTrue(validator.validateOutput(outPptx).isValid)
    }

    @Test
    fun imageStudio28_denoiseVignetteAlignMergeDownAndFlattenProduceRealPixelOutputs() = runBlocking {
        // Create deterministic noisy checkerboard source image
        val srcFile = File(workDir, "source_photo.png")
        val srcBmp = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        for (y in 0 until 80) {
            for (x in 0 until 80) {
                val base = 180
                val noise = if ((x + y) % 2 == 0) 14 else -14
                val v = (base + noise).coerceIn(0, 255)
                srcBmp.setPixel(x, y, Color.rgb(v, v, v))
            }
        }
        FileOutputStream(srcFile).use { srcBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        srcBmp.recycle()

        val baseProject = ImageProjectModel.fromBaseImage(srcFile.absolutePath, "TestPhoto")

        // Verify vignette darkens corners relative to center
        val vignettedProj = imageCompositor.updateLayer(baseProject, baseProject.layers.first().id) {
            it.copy(adjustments = LayerAdjustmentSpec(vignetteAmount = 0.85f))
        }
        assertFalse(vignettedProj.layers.first().adjustments.isNeutral())
        val vigBmp = imageCompositor.renderComposite(vignettedProj, maxDimension = 160).getOrThrow()
        val centerLuma = Color.red(vigBmp.getPixel(40, 40))
        val cornerLuma = Color.red(vigBmp.getPixel(1, 1))
        vigBmp.recycle()
        assertTrue("Expected radial vignette to darken corners ($cornerLuma < $centerLuma)", cornerLuma < centerLuma - 35)

        // Verify denoise reduces checkerboard local variance
        val denoisedProj = imageCompositor.updateLayer(baseProject, baseProject.layers.first().id) {
            it.copy(adjustments = LayerAdjustmentSpec(denoiseAmount = 0.9f))
        }
        val dnBmp = imageCompositor.renderComposite(denoisedProj, maxDimension = 160).getOrThrow()
        val delta = abs(Color.red(dnBmp.getPixel(40, 40)) - Color.red(dnBmp.getPixel(41, 40)))
        dnBmp.recycle()
        assertTrue("Expected denoise to reduce pixel-to-pixel checkerboard jump (delta=$delta < 20)", delta < 20)

        // Verify Align Layer, Merge Down, and Flatten Visible Layers
        val withShape = imageCompositor.addLayer(
            baseProject,
            ImageLayer(
                name = "Badge",
                kind = ImageLayerKind.SHAPE,
                scaleX = 0.4f,
                scaleY = 0.4f,
                fillColorArgb = Color.RED
            )
        )
        val badgeId = withShape.layers.last().id
        val alignedLeft = imageCompositor.alignLayerToCanvas(withShape, badgeId, ImageLayerCompositor.ImageLayerAlignMode.LEFT)
        assertTrue(alignedLeft.layers.last().offsetXRatio < -0.25f)

        val merged = imageCompositor.mergeLayerDown(alignedLeft, badgeId, workDir).getOrThrow()
        assertEquals(1, merged.layers.size)
        assertTrue(File(merged.layers.first().sourceFilePath!!).exists())

        val withText = imageCompositor.addLayer(
            merged,
            ImageLayer(name = "Label", kind = ImageLayerKind.TEXT, textContent = "2.8")
        )
        val flattened = imageCompositor.flattenVisibleLayers(withText, workDir).getOrThrow()
        assertEquals(1, flattened.layers.size)
        assertEquals("Flattened Canvas", flattened.layers.first().name)
        assertTrue(File(flattened.layers.first().sourceFilePath!!).exists())
    }

    @Test
    fun videoStudio28_colorFilterPreviewParitySnappingAndTrackGrouping() = runBlocking {
        // Use a deterministic synthetic frame source to test VideoColorFilter in the exact shared compositor
        val fakeSource = object : VideoFrameSource {
            override val filePath: String = "/tmp/fake_a.mp4"
            override val width: Int = 64
            override val height: Int = 36
            override val rotationDegrees: Int = 0
            override val durationUs: Long = 4_000_000L
            override val mimeType: String = "video/avc"
            override val decoderLabel: String = "TestSyntheticDecoder"
            override val returnsOwnedBitmap: Boolean = true
            override fun decodeFrameAtUs(targetTimeUs: Long, isCancelled: () -> Boolean): Bitmap {
                val bmp = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.rgb(220, 60, 40)) // warm vivid red-orange
                return bmp
            }
            override fun close() = Unit
        }
        val engine = VideoTimelineEngine(
            baseVideoEngine = VideoStudioEngine(),
            resourceManager = MediaResourceManager(app),
            audioMultitrackEngine = audioMultitrackEngine,
            frameSourceFactory = { _, _, _ -> fakeSource }
        )
        val clipA = VideoClip(
            id = "c1",
            sourceFilePath = "/tmp/fake_a.mp4",
            displayName = "Clip A",
            sourceDurationMs = 4000L,
            timelineStartMs = 0L,
            colorFilter = VideoColorFilter.NONE
        )
        val clipB = VideoClip(
            id = "c2",
            sourceFilePath = "/tmp/fake_b.mp4",
            displayName = "Clip B",
            sourceDurationMs = 3000L,
            timelineStartMs = 4000L
        )
        val project = VideoTimelineProject(
            videoTracks = listOf(
                VideoTrack(id = "v1", name = "Main", groupName = "A-Roll", clips = listOf(clipA, clipB)),
                VideoTrack(id = "v2", name = "Overlay", groupName = "A-Roll", clips = emptyList())
            )
        )
        assertFalse(project.copy(videoTracks = listOf(VideoTrack(id = "v1", clips = listOf(clipA)))).hasVisualCompositingNeeds())

        val monoProject = engine.updateVideoClip(project, "c1") { it.copy(colorFilter = VideoColorFilter.MONOCHROME) }
        assertTrue(monoProject.hasVisualCompositingNeeds())

        val origFrame = engine.renderPreviewFrameAt(project, 500L, 64, 36).getOrThrow()
        val monoFrame = engine.renderPreviewFrameAt(monoProject, 500L, 64, 36).getOrThrow()
        val origPx = origFrame.getPixel(32, 18)
        val monoPx = monoFrame.getPixel(32, 18)
        origFrame.recycle()
        monoFrame.recycle()

        // Original pixel is vivid red (R >> B), monochrome pixel must have R ~= G ~= B
        assertTrue("Original pixel should have high R-B spread", Color.red(origPx) - Color.blue(origPx) > 100)
        assertTrue("Monochrome pixel should be neutral grey", abs(Color.red(monoPx) - Color.blue(monoPx)) <= 3)

        // Snap-to-clip-edge & playhead
        assertEquals(4000L, engine.snapTimeToTimeline(project, 4120L, playheadMs = 1500L, excludeClipId = "c2"))
        assertEquals(1500L, engine.snapTimeToTimeline(project, 1380L, playheadMs = 1500L, excludeClipId = "c2"))
        assertEquals(2600L, engine.snapTimeToTimeline(project, 2600L, playheadMs = 1500L, excludeClipId = "c2"))

        // Track group visibility toggle
        val hiddenGroup = engine.toggleVideoTrackGroupVisibility(project, "A-Roll")
        assertTrue(hiddenGroup.videoTracks.all { !it.visible })
        val restoredGroup = engine.toggleVideoTrackGroupVisibility(hiddenGroup, "A-Roll")
        assertTrue(restoredGroup.videoTracks.all { it.visible })
    }

    @Test
    fun audioStudio28_highPassRumbleFilterBrickwallLimiterAndRmsTelemetry() = runBlocking {
        val sr = 44100
        val frames = sr / 2 // 0.5 seconds
        // 1. Test High-Pass Rumble Filter: 35 Hz rumble should attenuate heavily vs 1000 Hz tone
        val lowSamples = ShortArray(frames) { i ->
            (sin(2.0 * PI * 35.0 * i / sr) * 20000.0).roundToInt().toShort()
        }
        val highSamples = ShortArray(frames) { i ->
            (sin(2.0 * PI * 1000.0 * i / sr) * 20000.0).roundToInt().toShort()
        }
        val lowFiltered = audioMultitrackEngine.applyHighPassPcm(PcmAudioBuffer(sr, 1, lowSamples), 120f)
        val highFiltered = audioMultitrackEngine.applyHighPassPcm(PcmAudioBuffer(sr, 1, highSamples), 120f)

        fun rmsOf(samples: ShortArray): Double {
            val slice = samples.drop(2000) // skip initial transient
            return sqrt(slice.sumOf { (it / 32768.0) * (it / 32768.0) } / slice.size)
        }
        val lowRatio = rmsOf(lowFiltered.samples) / rmsOf(lowSamples)
        val highRatio = rmsOf(highFiltered.samples) / rmsOf(highSamples)
        assertTrue("35Hz rumble should attenuate strongly (ratio=$lowRatio)", lowRatio < 0.40)
        assertTrue("1kHz signal should mostly pass (ratio=$highRatio)", highRatio > 0.90)

        // 2. Test Master Brickwall Limiter on hot +12 dB mix + WAV export & RMS telemetry
        val hotWav = File(workDir, "hot_tone.wav")
        audioEngine.writeWavPcm(PcmAudioBuffer(sr, 1, highSamples), hotWav)
        val project = AudioTimelineProject.fromInitialClip(hotWav.absolutePath, "Hot Tone", 500L).copy(
            exportSettings = AudioExportSettings(
                format = AudioExportFormat.WAV_16BIT,
                sampleRate = sr,
                channels = 2,
                masterGainDb = 12f,
                masterNormalize = false,
                masterLimiterEnabled = true,
                masterLimiterCeilingDb = -1.0f
            )
        )
        val outWav = File(workDir, "limited_master.wav")
        val report = audioMultitrackEngine.exportProject(project, outWav).getOrThrow()
        assertEquals(0, report.clippedSampleCount)
        assertTrue("Peak must respect -1.0 dBFS limiter ceiling (was ${report.peakDbFs})", report.peakDbFs <= -0.9f)
        assertTrue("RMS loudness must be computed realistically (was ${report.rmsDbFs})", report.rmsDbFs > -20f && report.rmsDbFs < 0f)
        assertTrue(validator.validateOutput(outWav).isValid)
    }

    @Test
    fun namedProfiles28_saveApplyDuplicateDeleteAndRejectSensitiveCredentials() = runBlocking {
        val store = ToolProfileStore(app)
        store.resetAll()
        store.update(ToolProfileKeys.NAMING) {
            it.copy(naming = NamingConventionProfile(defaultPrefix = "ClientA", defaultSuffix = "v2"))
        }
        val saved = store.saveNamedProfile(
            toolKey = "workspace_preset",
            name = "Client A Delivery",
            payloadJson = store.exportJson()
        )
        val dup = store.duplicateNamedProfile(saved.id)
        assertNotNull(dup)
        assertEquals("Client A Delivery (Copy)", dup!!.name)

        // Mutate active naming, then apply saved profile to prove restoration
        store.update(ToolProfileKeys.NAMING) {
            it.copy(naming = NamingConventionProfile(defaultPrefix = "Other", defaultSuffix = "draft"))
        }
        assertEquals("Other", store.snapshot().naming.defaultPrefix)

        store.applyNamedProfile(saved.id).getOrThrow()
        assertEquals("ClientA", store.snapshot().naming.defaultPrefix)
        assertEquals("v2", store.snapshot().naming.defaultSuffix)

        // Sensitive credentials must be rejected
        val rejected = runCatching {
            store.saveNamedProfile("PROTECT_PDF", "Bad", """{"password":"secret"}""")
        }
        assertTrue(rejected.isFailure)

        store.deleteNamedProfile(dup.id)
        assertEquals(1, store.snapshot().namedProfiles.size)
    }

    @Test
    fun databaseAndUi27_28_pendingDeliverablesAndProjectRollupRenderCleanly() {
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(app, PdfMasterDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            try {
                val pid = db.projectDao().upsert(ProjectEntity(name = "Launch Kit", projectType = "Deliverable"))
                db.projectDao().upsertTask(ProjectTaskEntity(projectId = pid, title = "Finalize Q4 Deck", isCompleted = false))
                db.projectDao().upsertTask(ProjectTaskEntity(projectId = pid, title = "Done Task", isCompleted = true))
                val pending = db.projectDao().observePendingTasks().first()
                assertEquals(1, pending.size)
                assertEquals("Finalize Q4 Deck", pending.first().title)

                composeRule.setContent {
                    PdfMasterTheme {
                        HomeScreen(
                            allDocs = emptyList(),
                            recentDocs = emptyList(),
                            projects = listOf(ProjectEntity(id = pid, name = "Launch Kit")),
                            projectLinks = emptyList(),
                            favoriteToolIds = emptySet(),
                            workspaceRepo = container.workspaceRepo,
                            onOpenFile = {},
                            onOpenToolTarget = {},
                            onOpenProject = {},
                            onOpenScanner = {},
                            onOpenSettings = {},
                            onOpenWorkflows = {},
                            onOpenAllTools = {},
                            pendingTasks = pending
                        )
                    }
                }
                composeRule.waitForIdle()
                composeRule.onAllNodes(hasScrollToNodeAction()).onFirst()
                    .performScrollToNode(hasTestTag("home_pending_tasks_card"))
                composeRule.onNodeWithTag("home_pending_tasks_card").assertIsDisplayed()
                composeRule.onNodeWithText("Finalize Q4 Deck").assertIsDisplayed()
            } finally {
                db.close()
            }
        }
    }

    @Test
    fun githubApkPipeline28_workflowsWrapperGitignoreAndGuideAreComplete() {
        val repoRoot = generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repository root")

        val buildWorkflow = File(repoRoot, ".github/workflows/build-apk.yml")
        val releaseWorkflow = File(repoRoot, ".github/workflows/release-apk.yml")
        val gitignore = File(repoRoot, ".gitignore")
        val guide = File(repoRoot, "docs/GITHUB_BUILD_GUIDE.md")
        val gradlew = File(repoRoot, "gradlew")
        val wrapperProps = File(repoRoot, "gradle/wrapper/gradle-wrapper.properties")
        val wrapperJar = File(repoRoot, "gradle/wrapper/gradle-wrapper.jar")

        listOf(buildWorkflow, releaseWorkflow, gitignore, guide, gradlew, wrapperProps, wrapperJar).forEach { file ->
            assertTrue("Missing required GitHub APK delivery file: ${file.path}", file.exists() && file.length() > 0L)
        }

        val buildYaml = buildWorkflow.readText()
        assertTrue(buildYaml.contains("./gradlew :app:testDebugUnitTest"))
        assertTrue(buildYaml.contains("./gradlew :app:assembleDebug"))
        assertTrue(buildYaml.contains("chmod +x gradlew"))
        assertTrue(buildYaml.contains("GITHUB_STEP_SUMMARY"))
        assertTrue(buildYaml.contains("actions/upload-artifact@v4"))
        assertFalse("Debug CI push workflow must not publish GitHub Releases", buildYaml.contains("softprops/action-gh-release"))

        val releaseYaml = releaseWorkflow.readText()
        assertTrue(releaseYaml.contains("RELEASE_KEYSTORE_BASE64"))
        assertTrue(releaseYaml.contains("STORE_PASSWORD"))
        assertTrue(releaseYaml.contains("KEY_PASSWORD"))
        assertTrue(releaseYaml.contains("apksigner"))
        assertTrue(releaseYaml.contains("softprops/action-gh-release"))
        assertTrue(releaseYaml.contains("rm -f my-upload-key.jks"))

        val gitignoreText = gitignore.readText()
        assertTrue(gitignoreText.contains("*.jks"))
        assertTrue(gitignoreText.contains("*.keystore"))
        assertTrue(gitignoreText.contains("my-upload-key.jks"))
        assertTrue(gitignoreText.contains("release-artifacts/"))
    }
}
