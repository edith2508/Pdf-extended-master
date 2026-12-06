package com.example

import android.app.Application
import com.example.data.local.PdfMasterDatabase
import com.example.data.local.SettingsStore
import com.example.data.local.ToolProfileStore
import com.example.data.local.WorkspaceRepository
import com.example.engine.*
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(application: Application) {
    val database: PdfMasterDatabase = PdfMasterDatabase.getInstance(application)
    val settingsStore: SettingsStore = SettingsStore(application)
    val toolProfileStore: ToolProfileStore = ToolProfileStore(application)
    val workspaceRepo: WorkspaceRepository = WorkspaceRepository(application, database, settingsStore)

    // Forge Studio 2.4 / 2.5 Shared Resource, Memory, Operation & Recommendation Coordinators
    val mediaResourceManager: MediaResourceManager = MediaResourceManager(application)
    val recommendationEngine: StudioRecommendationEngine = StudioRecommendationEngine()

    // PDF Studio Engines
    val pageEngine: PdfPageEngine = PdfPageEngine()
    val editFormEngine: PdfEditAndFormEngine = PdfEditAndFormEngine()
    val optSecEngine: PdfOptimizeSecurityEngine = PdfOptimizeSecurityEngine()
    val signCleanEngine: PdfSignPersonalizeCleanupEngine = PdfSignPersonalizeCleanupEngine()
    val scannerOcrEngine: ScannerAndOcrEngine = ScannerAndOcrEngine()
    val convertCompareBusinessEngine: PdfConvertCompareBusinessEngine = PdfConvertCompareBusinessEngine(scannerOcrEngine)
    val pdfAdvancedEngine: PdfAdvancedStudioEngine = PdfAdvancedStudioEngine()

    // Multi-Media & Utility Studio Engines
    val imageEngine: ImageStudioEngine = ImageStudioEngine()
    val videoEngine: VideoStudioEngine = VideoStudioEngine()
    val audioEngine: AudioStudioEngine = AudioStudioEngine()
    val docTextEngine: DocumentTextStudioEngine = DocumentTextStudioEngine()
    val fileUtilsEngine: FileUtilitiesEngine = FileUtilitiesEngine()

    // Forge Studio 2.1 / 2.2 Universal Editing Session, Templates, Comparison & Multi-Format Engines
    val editingSessionStore: EditingSessionStore = EditingSessionStore(application)
    val templateStore: UniversalTemplateStore = UniversalTemplateStore(application)
    val richDocEngine: RichDocumentEngine = RichDocumentEngine(application)
    val spreadsheetEngine: SpreadsheetStudioEngine = SpreadsheetStudioEngine()
    val presentationEngine: PresentationStudioEngine = PresentationStudioEngine(application)
    val comparisonEngine: UniversalComparisonEngine = UniversalComparisonEngine(
        pdfCompareEngine = convertCompareBusinessEngine,
        richDocEngine = richDocEngine,
        spreadsheetEngine = spreadsheetEngine,
        presentationEngine = presentationEngine
    )

    // Forge Studio 2.1 Universal Validation & Session Coordinator
    val outputValidator: UniversalOutputValidator = UniversalOutputValidator(
        videoEngine = videoEngine,
        audioEngine = audioEngine,
        fileUtilsEngine = fileUtilsEngine
    )
    val sessionManager: StudioSessionManager = StudioSessionManager(
        workspaceRepo = workspaceRepo,
        toolProfileStore = toolProfileStore,
        validator = outputValidator,
        resourceManager = mediaResourceManager
    )

    // Forge Studio 2.4 Professional Creative Studio Engines
    val imageLayerCompositor: ImageLayerCompositor = ImageLayerCompositor(
        baseEngine = imageEngine,
        validator = outputValidator,
        resourceManager = mediaResourceManager
    )
    val audioMultitrackEngine: AudioMultitrackEngine = AudioMultitrackEngine(
        baseAudioEngine = audioEngine,
        resourceManager = mediaResourceManager
    )
    val videoTimelineEngine: VideoTimelineEngine = VideoTimelineEngine(
        baseVideoEngine = videoEngine,
        resourceManager = mediaResourceManager,
        audioMultitrackEngine = audioMultitrackEngine
    )

    val workflowEngine: WorkflowEngine = WorkflowEngine(
        pageEngine = pageEngine,
        optSecEngine = optSecEngine,
        signCleanEngine = signCleanEngine,
        imageEngine = imageEngine,
        videoEngine = videoEngine,
        audioEngine = audioEngine,
        docTextEngine = docTextEngine,
        fileUtilsEngine = fileUtilsEngine,
        richDocEngine = richDocEngine,
        spreadsheetEngine = spreadsheetEngine,
        presentationEngine = presentationEngine,
        editFormEngine = editFormEngine,
        audioMultitrackEngine = audioMultitrackEngine
    )

    val batchQueueManager: BatchQueueManager = BatchQueueManager(
        workspaceRepo = workspaceRepo,
        pageEngine = pageEngine,
        editEngine = editFormEngine,
        optSecEngine = optSecEngine,
        signCleanEngine = signCleanEngine,
        imageEngine = imageEngine,
        videoEngine = videoEngine,
        audioEngine = audioEngine,
        docTextEngine = docTextEngine,
        richDocEngine = richDocEngine,
        spreadsheetEngine = spreadsheetEngine,
        outputValidator = outputValidator,
        resourceManager = mediaResourceManager,
        workflowEngine = workflowEngine
    )
}

class PdfMasterApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        container = AppContainer(this)
        initScope.launch {
            container.workspaceRepo.ensureDefaultFavoriteTools()
            container.workspaceRepo.markInterruptedWorkflowsOnStartup()
            container.sessionManager.cleanupStaleStagedFiles()
            container.editingSessionStore.cleanupAbandonedTempFiles()
            container.mediaResourceManager.cleanupAbandonedTemps()
        }
    }
}
