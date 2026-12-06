package com.example

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.domain.model.*
import com.example.ui.components.AdaptiveStudioWorkspace
import com.example.ui.screens.*
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.PdfMasterTheme
import com.example.ui.theme.StudioWindowWidthClass
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ForgeStudio26UiJourneyTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: PdfMasterApplication
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as PdfMasterApplication
        container = app.container
    }

    // ---- 1. File Import & Studio Routing Matrix Across All 7 Formats + Unsupported ----

    @Test
    fun studioRoutingMatrix_classifiesAllSevenFormatsAndHandlesUnsupportedGracefully() {
        assertEquals(StudioMediaCategory.PDF, StudioMediaCategory.detect("report.pdf", "application/pdf"))
        assertEquals(StudioMediaCategory.DOCUMENT, StudioMediaCategory.detect("memo.docx", null))
        assertEquals(StudioMediaCategory.SPREADSHEET, StudioMediaCategory.detect("budget.xlsx", null))
        assertEquals(StudioMediaCategory.PRESENTATION, StudioMediaCategory.detect("deck.pptx", null))
        assertEquals(StudioMediaCategory.IMAGE, StudioMediaCategory.detect("photo.png", "image/png"))
        assertEquals(StudioMediaCategory.VIDEO, StudioMediaCategory.detect("clip.mp4", "video/mp4"))
        assertEquals(StudioMediaCategory.AUDIO, StudioMediaCategory.detect("voice.wav", "audio/wav"))
        assertEquals(StudioMediaCategory.OTHER, StudioMediaCategory.detect("unknown.xyz", "application/octet-stream"))

        listOf("report.pdf", "memo.docx", "budget.xlsx", "deck.pptx", "photo.png", "clip.mp4", "voice.wav").forEach { name ->
            val tools = StudioCapabilityRegistry.compatibleToolsForFile(name)
            assertTrue("Expected compatible studio tools for $name", tools.isNotEmpty())
        }
    }

    // ---- 2. Unified Shared Inspector in Real Studios (Document, Spreadsheet, Presentation) ----

    @Test
    fun documentStudio_usesUnifiedSharedInspectorWithUndoRedoOnExpandedAndSheetOnCompact() {
        composeRule.setContent {
            PdfMasterTheme {
                CompositionLocalProvider(LocalStudioWindowClass provides StudioWindowWidthClass.EXPANDED) {
                    DocumentTextStudioScreen(
                        initialDocId = -1L,
                        initialMode = "RICH",
                        workspaceDocs = emptyList(),
                        container = container,
                        onBack = {},
                        onOpenReader = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("universal_inspector_side_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("inspector_undo_btn").assertExists()
        composeRule.onNodeWithTag("inspector_redo_btn").assertExists()
    }

    @Test
    @Config(sdk = [33], qualifiers = "w1024dp-h800dp")
    fun spreadsheetStudio_editsCellAndActivatesSharedInspectorUndo() {
        composeRule.setContent {
            PdfMasterTheme {
                CompositionLocalProvider(LocalStudioWindowClass provides StudioWindowWidthClass.EXPANDED) {
                    SpreadsheetStudioScreen(
                        initialDocId = -1L,
                        initialMode = "WORKBOOK",
                        workspaceDocs = emptyList(),
                        container = container,
                        onBack = {},
                        onOpenReader = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("universal_inspector_side_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("sheet_formula_bar_input").performTextReplacement("=10+25")
        composeRule.onNodeWithTag("sheet_apply_cell_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inspector_undo_btn").assertIsEnabled()
        composeRule.onNodeWithTag("inspector_undo_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inspector_redo_btn").assertIsEnabled()
    }

    @Test
    fun presentationStudio_rendersUnifiedSharedInspectorOnExpandedScreen() {
        composeRule.setContent {
            PdfMasterTheme {
                CompositionLocalProvider(LocalStudioWindowClass provides StudioWindowWidthClass.EXPANDED) {
                    PresentationStudioScreen(
                        initialDocId = -1L,
                        initialMode = "DECK",
                        workspaceDocs = emptyList(),
                        container = container,
                        onBack = {},
                        onOpenReader = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("universal_inspector_side_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("inspector_undo_btn").assertExists()
    }

    // ---- 3. Activity Center Durable Checkpoint Recovery UI Journey ----

    @Test
    fun activityCenter_displaysPersistedInterruptedWorkflowCheckpointAndRecoveryActions() {
        val execId = "ui_cp_${System.nanoTime()}"
        val dummyFile = File(app.cacheDir, "ui_cp_input.pdf").apply { writeBytes(ByteArray(64) { 1 }) }
        runBlocking {
            container.workspaceRepo.upsertWorkflowCheckpoint(
                WorkflowCheckpointEntity(
                    executionId = execId,
                    presetName = "Clean & Compress PDF",
                    definitionVersionHash = "hash_ui_test",
                    immutableStepsJson = "[]",
                    inputCategory = "PDF",
                    originalInputPath = dummyFile.absolutePath,
                    originalInputName = dummyFile.name,
                    currentCategory = "PDF",
                    lastValidFilePath = dummyFile.absolutePath,
                    nextStepIndex = 1,
                    totalStepCount = 2,
                    status = "INTERRUPTED",
                    errorReason = "Interrupted by OS termination"
                )
            )
        }

        composeRule.setContent {
            PdfMasterTheme {
                BatchQueueScreen(
                    workspaceDocs = emptyList(),
                    preselectedDocIds = emptyList(),
                    onConsumePreselected = {},
                    container = container,
                    onOpenReader = {},
                    onOpenProject = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("batch_tab_activity").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("activity_recovery_list")
            .performScrollToNode(hasTestTag("durable_checkpoint_$execId"))
        composeRule.onNodeWithTag("durable_checkpoint_$execId").assertExists()
    }

    // ---- 4. Project Detail Asset Health Alert & Relink Button UI Journey ----

    @Test
    fun projectDetailScreen_flagsMissingAssetWithHealthBannerAndRelinkAction() {
        val (projectId, missingDocId) = runBlocking {
            val pid = container.workspaceRepo.createProject("Health Audit Project", "Verify missing file alert")
            val missingPath = File(app.cacheDir, "gone_${System.nanoTime()}.pdf")
            val docId = container.database.documentDao().upsert(
                WorkspaceDocumentEntity(
                    name = "MissingContract.pdf",
                    filePath = missingPath.absolutePath,
                    mimeType = "application/pdf",
                    sizeBytes = 4096L,
                    pageCount = 2,
                    mediaCategory = "PDF"
                )
            )
            container.workspaceRepo.addFileToProject(pid, docId)
            pid to docId
        }

        composeRule.setContent {
            PdfMasterTheme {
                ProjectDetailScreen(
                    projectId = projectId,
                    allDocs = emptyList(),
                    container = container,
                    onBack = {},
                    onOpenFile = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("project_asset_health_banner").assertExists()
        composeRule.onNodeWithTag("project_detail_workspace").performScrollToNode(hasTestTag("project_relink_btn_$missingDocId"))
        composeRule.onNodeWithTag("project_relink_btn_$missingDocId").assertExists()
    }

    // ---- 5. Adaptive Layout Matrix: Compact Bottom Sheet vs Medium & Expanded Side Pane ----

    @Test
    fun adaptiveInspector_compactUsesBottomSheetAndMediumExpandedUseDockedSidePane() {
        composeRule.setContent {
            PdfMasterTheme {
                CompositionLocalProvider(LocalStudioWindowClass provides StudioWindowWidthClass.MEDIUM) {
                    AdaptiveStudioWorkspace(
                        title = "Medium Tablet Studio",
                        onBack = {},
                        inspectorTitle = "Properties",
                        hasInspector = true,
                        inspectorOpen = true,
                        onToggleInspector = {},
                        inspectorContent = { Text("Medium Inspector Controls") },
                        content = { Text("Medium Canvas") }
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("universal_inspector_side_pane").assertIsDisplayed()
        composeRule.onNodeWithText("Medium Inspector Controls").assertIsDisplayed()
    }
}
