package com.example

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.domain.model.*
import com.example.engine.RecoveryCandidateSource
import com.example.engine.RecoverableSessionCandidate
import com.example.ui.components.AdaptiveStudioWorkspace
import com.example.ui.components.SessionRecoveryDialog
import com.example.ui.screens.BatchQueueScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ProjectDetailScreen
import com.example.ui.screens.WorkflowBuilderScreen
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.PdfMasterTheme
import com.example.ui.theme.StudioWindowWidthClass
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ForgeStudio25UiJourneyTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: PdfMasterApplication
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as PdfMasterApplication
        container = app.container
    }

    @Test
    fun homeScreen_displaysContextualSuggestionsAndDismissesCleanly() {
        val largeDoc = WorkspaceDocumentEntity(
            id = 101L,
            name = "AnnualReport2026.pdf",
            filePath = "/tmp/AnnualReport2026.pdf",
            sizeBytes = 4L * 1024L * 1024L,
            pageCount = 18,
            mimeType = "application/pdf",
            mediaCategory = "PDF"
        )
        composeRule.setContent {
            PdfMasterTheme {
                HomeScreen(
                    allDocs = listOf(largeDoc),
                    recentDocs = listOf(largeDoc),
                    projects = emptyList(),
                    projectLinks = emptyList(),
                    favoriteToolIds = emptySet(),
                    workspaceRepo = container.workspaceRepo,
                    onOpenFile = {},
                    onOpenToolTarget = {},
                    onOpenProject = {},
                    onOpenScanner = {},
                    onOpenSettings = {},
                    onOpenWorkflows = {},
                    onOpenAllTools = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_contextual_suggestions").assertIsDisplayed()
        composeRule.onNodeWithTag("dismiss_suggestion_rec_compress_pdf_101").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("suggestion_card_rec_compress_pdf_101").assertDoesNotExist()
    }

    @Test
    fun projectDetailScreen_rendersIntelligenceControlsTasksAndLineage() {
        val projectId = runBlocking {
            container.workspaceRepo.createProject(
                name = "Product Launch Kit",
                description = "Slides, contracts, and promo video",
                projectType = "MEDIA",
                status = "ACTIVE"
            )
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
        composeRule.onNodeWithText("Product Launch Kit").assertIsDisplayed()
        composeRule.onNodeWithTag("project_status_active").assertExists()
        composeRule.onNodeWithTag("project_task_input").assertExists()
        composeRule.onNodeWithTag("project_task_add_btn").assertExists()
    }

    @Test
    fun workflowBuilderScreen_displaysBuiltInTemplatesCatalog() {
        composeRule.setContent {
            PdfMasterTheme {
                WorkflowBuilderScreen(
                    workspaceDocs = emptyList(),
                    container = container,
                    onBack = {},
                    onOpenReader = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("workflow_builtin_templates_row").assertExists()
        composeRule.onNodeWithTag("workflow_template_tpl_pdf_clean_compress").assertExists()
    }

    @Test
    fun activityAndBatchCenter_switchesToActivityRecoveryTab() {
        composeRule.setContent {
            PdfMasterTheme {
                BatchQueueScreen(
                    workspaceDocs = emptyList(),
                    preselectedDocIds = emptyList(),
                    onConsumePreselected = {},
                    container = container,
                    onOpenReader = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("batch_tab_activity").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("activity_recovery_list").assertIsDisplayed()
        composeRule.onNodeWithText("Device Processing Budget").assertIsDisplayed()
    }

    @Test
    fun adaptiveStudioWorkspace_expandedShowsSidePaneInspector() {
        composeRule.setContent {
            PdfMasterTheme {
                CompositionLocalProvider(LocalStudioWindowClass provides StudioWindowWidthClass.EXPANDED) {
                    AdaptiveStudioWorkspace(
                        title = "Test Studio",
                        subtitle = "Tablet layout",
                        onBack = {},
                        inspectorTitle = "Properties",
                        hasInspector = true,
                        inspectorOpen = true,
                        onToggleInspector = {},
                        inspectorContent = { Text("Inspector Body") },
                        content = { Text("Main Canvas") }
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_inspector_side_pane").assertIsDisplayed()
        composeRule.onNodeWithText("Inspector Body").assertIsDisplayed()
    }

    @Test
    fun sessionRecoveryDialog_invokesRestoreCallback() {
        var restored = false
        val candidate = RecoverableSessionCandidate(
            candidateId = "cand_rec_1",
            sessionId = "rec_1",
            title = "Recovered Draft",
            studioKind = EditingStudioKind.DOCUMENT,
            source = RecoveryCandidateSource.BACKUP_RECOVERY,
            timestampMs = System.currentTimeMillis(),
            summary = "Recovered from verified backup after interruption.",
            payloadJson = "{}",
            hasUnsavedChanges = true
        )
        composeRule.setContent {
            PdfMasterTheme {
                SessionRecoveryDialog(
                    candidates = listOf(candidate),
                    onRecover = { restored = true },
                    onDiscardSession = {},
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("session_recovery_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("recover_candidate_cand_rec_1").performClick()
        assertTrue(restored)
    }
}
