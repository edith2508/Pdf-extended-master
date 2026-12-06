package com.example

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.data.local.AppSettings
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.ui.components.LocalContinueInTool
import com.example.ui.components.LocalStudioSessionManager
import com.example.ui.components.LocalToolProfileStore
import com.example.ui.navigation.AppRoute
import com.example.ui.screens.*
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.PdfMasterTheme
import com.example.ui.theme.StudioWindowWidthClass
import kotlinx.coroutines.launch
import java.io.File

private data class TopLevelDestination(
    val route: AppRoute,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
)

// Compact mobile: 5-tab M3 NavigationBar (Settings & Workflows accessible from Home top bar & Tools)
private val CompactNavDestinations = listOf(
    TopLevelDestination(AppRoute.Home, "Home", Icons.Filled.Home, Icons.Outlined.Home, "nav_home"),
    TopLevelDestination(AppRoute.Tools, "Tools", Icons.Filled.GridView, Icons.Outlined.GridView, "nav_tools"),
    TopLevelDestination(AppRoute.Files, "Files", Icons.Filled.Folder, Icons.Outlined.Folder, "nav_files"),
    TopLevelDestination(AppRoute.Projects, "Projects", Icons.Filled.Workspaces, Icons.Outlined.Workspaces, "nav_projects"),
    TopLevelDestination(AppRoute.Queue, "Activity", Icons.Filled.Layers, Icons.Outlined.Layers, "nav_activity")
)

// Tablet / Wide screen: full 7-item NavigationRail
private val ExpandedNavDestinations = listOf(
    TopLevelDestination(AppRoute.Home, "Home", Icons.Filled.Home, Icons.Outlined.Home, "nav_home"),
    TopLevelDestination(AppRoute.Tools, "Tools", Icons.Filled.GridView, Icons.Outlined.GridView, "nav_tools"),
    TopLevelDestination(AppRoute.Files, "Files", Icons.Filled.Folder, Icons.Outlined.Folder, "nav_files"),
    TopLevelDestination(AppRoute.Projects, "Projects", Icons.Filled.Workspaces, Icons.Outlined.Workspaces, "nav_projects"),
    TopLevelDestination(AppRoute.Workflows, "Workflows", Icons.Filled.AccountTree, Icons.Outlined.AccountTree, "nav_workflows"),
    TopLevelDestination(AppRoute.Queue, "Activity", Icons.Filled.Layers, Icons.Outlined.Layers, "nav_activity"),
    TopLevelDestination(AppRoute.Settings, "Settings", Icons.Filled.Settings, Icons.Outlined.Settings, "nav_settings")
)

class MainActivity : ComponentActivity() {

    private val incomingUriState = mutableStateOf<Uri?>(null)

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        captureIncomingIntent(intent)

        val container = (application as PdfMasterApplication).container

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val studioWindowClass = when (windowSizeClass.widthSizeClass) {
                WindowWidthSizeClass.Expanded -> StudioWindowWidthClass.EXPANDED
                WindowWidthSizeClass.Medium -> StudioWindowWidthClass.MEDIUM
                else -> StudioWindowWidthClass.COMPACT
            }
            val isWideScreen = studioWindowClass != StudioWindowWidthClass.COMPACT
            val settings by container.settingsStore.settingsFlow.collectAsStateWithLifecycle(initialValue = AppSettings())

            PdfMasterTheme(themePreference = settings.themePreference()) {
                CompositionLocalProvider(
                    LocalStudioWindowClass provides studioWindowClass,
                    LocalStudioSessionManager provides container.sessionManager,
                    LocalToolProfileStore provides container.toolProfileStore
                ) {
                    ForgeStudioRoot(
                        container = container,
                        isWideScreen = isWideScreen,
                        incomingUri = incomingUriState.value,
                        onConsumeIncomingUri = { incomingUriState.value = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        captureIncomingIntent(intent)
    }

    private fun captureIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { incomingUriState.value = it }
            Intent.ACTION_SEND -> {
                val extraUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                extraUri?.let { incomingUriState.value = it }
            }
        }
    }
}

@Composable
private fun ForgeStudioRoot(
    container: AppContainer,
    isWideScreen: Boolean,
    incomingUri: Uri?,
    onConsumeIncomingUri: () -> Unit
) {
    val navController = rememberNavController()
    val scope = rememberCoroutineScope()

    val allDocuments by container.workspaceRepo.allDocuments.collectAsStateWithLifecycle(initialValue = emptyList())
    val trashedDocuments by container.workspaceRepo.trashedDocuments.collectAsStateWithLifecycle(initialValue = emptyList())
    val recentDocuments by container.workspaceRepo.recentDocuments.collectAsStateWithLifecycle(initialValue = emptyList())
    val folders by container.workspaceRepo.folders.collectAsStateWithLifecycle(initialValue = emptyList())
    val projects by container.workspaceRepo.allProjects.collectAsStateWithLifecycle(initialValue = emptyList())
    val projectLinks by container.workspaceRepo.allProjectLinks.collectAsStateWithLifecycle(initialValue = emptyList())
    val pendingProjectTasks by container.workspaceRepo.pendingProjectTasks.collectAsStateWithLifecycle(initialValue = emptyList())
    val processingHistory by container.workspaceRepo.history.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeOperations by container.mediaResourceManager.activeOperations.collectAsStateWithLifecycle()
    val recoverableCheckpoints by container.workspaceRepo.recoverableWorkflowCheckpoints.collectAsStateWithLifecycle(initialValue = emptyList())
    val favoriteToolIds by container.workspaceRepo.favoriteToolIds.collectAsStateWithLifecycle(initialValue = emptyList())

    var preselectedBatchDocIds by remember { mutableStateOf<List<Long>>(emptyList()) }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination

    val activeNavItems = if (isWideScreen) ExpandedNavDestinations else CompactNavDestinations

    val isTopLevelRoute = remember(currentDest, isWideScreen) {
        currentDest == null || activeNavItems.any { dest ->
            when (dest.route) {
                AppRoute.Home -> currentDest.hasRoute<AppRoute.Home>()
                AppRoute.Tools -> currentDest.hasRoute<AppRoute.Tools>()
                AppRoute.Files -> currentDest.hasRoute<AppRoute.Files>()
                AppRoute.Projects -> currentDest.hasRoute<AppRoute.Projects>()
                AppRoute.Workflows -> currentDest.hasRoute<AppRoute.Workflows>()
                AppRoute.Queue -> currentDest.hasRoute<AppRoute.Queue>()
                AppRoute.Settings -> currentDest.hasRoute<AppRoute.Settings>()
                else -> false
            }
        }
    }

    fun navigateTopLevel(route: AppRoute) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun openFileInMatchingStudio(doc: WorkspaceDocumentEntity) {
        container.sessionManager.setActiveDocument(doc)
        scope.launch { container.workspaceRepo.touchDocumentOpened(doc.id) }
        val category = StudioMediaCategory.fromId(doc.mediaCategory).let {
            if (it == StudioMediaCategory.OTHER) StudioMediaCategory.detect(doc.name, doc.mimeType) else it
        }
        when (category) {
            StudioMediaCategory.PDF -> navController.navigate(AppRoute.Reader(docId = doc.id, filePath = doc.filePath))
            StudioMediaCategory.IMAGE -> navController.navigate(AppRoute.ImageStudio(docId = doc.id, initialMode = "ADJUST"))
            StudioMediaCategory.VIDEO -> navController.navigate(AppRoute.VideoStudio(docId = doc.id, initialMode = "TRIM"))
            StudioMediaCategory.AUDIO -> navController.navigate(AppRoute.AudioStudio(docId = doc.id, initialMode = "EDIT"))
            StudioMediaCategory.DOCUMENT -> navController.navigate(AppRoute.DocumentStudio(docId = doc.id, initialMode = "RICH"))
            StudioMediaCategory.SPREADSHEET -> navController.navigate(AppRoute.SpreadsheetStudio(docId = doc.id, initialMode = "WORKBOOK"))
            StudioMediaCategory.PRESENTATION -> navController.navigate(AppRoute.PresentationStudio(docId = doc.id, initialMode = "DECK"))
            StudioMediaCategory.ARCHIVE -> navController.navigate(AppRoute.FileUtilities(initialMode = "ZIP", docId = doc.id))
            StudioMediaCategory.OTHER -> navController.navigate(AppRoute.FileUtilities(initialMode = "CHECKSUM", docId = doc.id))
        }
    }

    fun openFileInReader(file: File) {
        scope.launch {
            val existing = allDocuments.firstOrNull { it.filePath == file.absolutePath }
            val registered = existing ?: container.workspaceRepo.registerFileInWorkspace(file, sourceTool = "STUDIO_OPEN")
            openFileInMatchingStudio(registered)
        }
    }



    fun launchPdfTool(toolId: PdfToolId, docId: Long = -1L) {
        if (docId > 0L) {
            allDocuments.firstOrNull { it.id == docId }?.let { container.sessionManager.setActiveDocument(it) }
        }
        when (toolId) {
            PdfToolId.READ_PDF -> {
                val targetId = if (docId > 0L) docId else recentDocuments.firstOrNull { it.filePath.endsWith(".pdf", true) }?.id ?: -1L
                if (targetId > 0L) {
                    val doc = allDocuments.firstOrNull { it.id == targetId }
                    navController.navigate(AppRoute.Reader(docId = targetId, filePath = doc?.filePath ?: ""))
                } else {
                    navController.navigate(AppRoute.ToolWorkspace(toolId = PdfToolId.CREATE_PDF.name))
                }
            }
            PdfToolId.EDIT_PDF -> navController.navigate(AppRoute.Editor(docId = docId))
            PdfToolId.BATCH_PROCESSING -> navigateTopLevel(AppRoute.Queue)
            PdfToolId.COMPARE_SUMMARY -> navController.navigate(AppRoute.Compare(docAId = docId))
            PdfToolId.INVOICE -> navController.navigate(AppRoute.BusinessEditor(docType = BusinessDocType.INVOICE.name))
            PdfToolId.RECEIPT -> navController.navigate(AppRoute.BusinessEditor(docType = BusinessDocType.RECEIPT.name))
            PdfToolId.QUOTE -> navController.navigate(AppRoute.BusinessEditor(docType = BusinessDocType.QUOTE.name))
            else -> navController.navigate(AppRoute.ToolWorkspace(toolId = toolId.name, docId = docId))
        }
    }

    fun launchStudioTarget(target: StudioToolTarget, docId: Long = -1L) {
        if (docId > 0L) {
            allDocuments.firstOrNull { it.id == docId }?.let { container.sessionManager.setActiveDocument(it) }
        }
        when (target) {
            is StudioToolTarget.PdfTool -> launchPdfTool(target.toolId, docId)
            is StudioToolTarget.ImageStudio -> navController.navigate(AppRoute.ImageStudio(docId = docId, initialMode = target.mode))
            is StudioToolTarget.VideoStudio -> navController.navigate(AppRoute.VideoStudio(docId = docId, initialMode = target.mode))
            is StudioToolTarget.AudioStudio -> navController.navigate(AppRoute.AudioStudio(docId = docId, initialMode = target.mode))
            is StudioToolTarget.DocumentStudio -> navController.navigate(AppRoute.DocumentStudio(docId = docId, initialMode = target.mode))
            is StudioToolTarget.SpreadsheetStudio -> navController.navigate(AppRoute.SpreadsheetStudio(docId = docId, initialMode = target.mode))
            is StudioToolTarget.PresentationStudio -> navController.navigate(AppRoute.PresentationStudio(docId = docId, initialMode = target.mode))
            is StudioToolTarget.FileUtilities -> navController.navigate(AppRoute.FileUtilities(initialMode = target.mode, docId = docId))
            StudioToolTarget.WorkflowBuilder -> navController.navigate(AppRoute.Workflows)
        }
    }

    LaunchedEffect(projects) {
        val persisted = container.settingsStore.snapshot()
        val savedId = persisted.lastActiveProjectId
        if (savedId > 0L && container.sessionManager.state.value.activeProjectId == null) {
            val match = projects.firstOrNull { it.id == savedId }
            if (match != null) {
                container.sessionManager.setActiveProject(match.id, match.name)
            }
        }
    }

    LaunchedEffect(incomingUri) {
        if (incomingUri != null) {
            container.workspaceRepo.importUriToWorkspace(incomingUri, sourceTool = "EXTERNAL_INTENT")
                .onSuccess { doc -> openFileInMatchingStudio(doc) }
            onConsumeIncomingUri()
        }
    }

    CompositionLocalProvider(
        LocalContinueInTool provides { target, docId -> launchStudioTarget(target, docId) }
    ) {
        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!isWideScreen && isTopLevelRoute) {
                    NavigationBar {
                        CompactNavDestinations.forEach { dest ->
                            val selected = when (dest.route) {
                                AppRoute.Home -> currentDest?.hasRoute<AppRoute.Home>() == true
                                AppRoute.Tools -> currentDest?.hasRoute<AppRoute.Tools>() == true
                                AppRoute.Files -> currentDest?.hasRoute<AppRoute.Files>() == true
                                AppRoute.Projects -> currentDest?.hasRoute<AppRoute.Projects>() == true
                                AppRoute.Queue -> currentDest?.hasRoute<AppRoute.Queue>() == true
                                else -> false
                            }
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTopLevel(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isWideScreen && isTopLevelRoute) {
                    NavigationRail(
                        header = {
                            FloatingActionButton(
                                onClick = { navController.navigate(AppRoute.Scanner(autoOcr = false)) },
                                modifier = Modifier.testTag("rail_scan_fab")
                            ) {
                                Icon(Icons.Outlined.DocumentScanner, contentDescription = "Scan Document")
                            }
                        }
                    ) {
                        ExpandedNavDestinations.forEach { dest ->
                            val selected = when (dest.route) {
                                AppRoute.Home -> currentDest?.hasRoute<AppRoute.Home>() == true
                                AppRoute.Tools -> currentDest?.hasRoute<AppRoute.Tools>() == true
                                AppRoute.Files -> currentDest?.hasRoute<AppRoute.Files>() == true
                                AppRoute.Projects -> currentDest?.hasRoute<AppRoute.Projects>() == true
                                AppRoute.Workflows -> currentDest?.hasRoute<AppRoute.Workflows>() == true
                                AppRoute.Queue -> currentDest?.hasRoute<AppRoute.Queue>() == true
                                AppRoute.Settings -> currentDest?.hasRoute<AppRoute.Settings>() == true
                                else -> false
                            }
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTopLevel(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = AppRoute.Home,
                    modifier = Modifier.weight(1f)
                ) {
                    composable<AppRoute.Home> {
                        HomeScreen(
                            allDocs = allDocuments,
                            recentDocs = recentDocuments,
                            projects = projects,
                            projectLinks = projectLinks,
                            favoriteToolIds = favoriteToolIds.toSet(),
                            workspaceRepo = container.workspaceRepo,
                            onOpenFile = ::openFileInMatchingStudio,
                            onOpenToolTarget = { launchStudioTarget(it) },
                            onOpenProject = { pid -> navController.navigate(AppRoute.ProjectDetail(pid)) },
                            onOpenScanner = { navController.navigate(AppRoute.Scanner(autoOcr = false)) },
                            onOpenSettings = { navController.navigate(AppRoute.Settings) },
                            onOpenWorkflows = { navController.navigate(AppRoute.Workflows) },
                            onOpenAllTools = { navigateTopLevel(AppRoute.Tools) },
                            activeOperations = activeOperations,
                            recoverableCheckpointCount = recoverableCheckpoints.size,
                            pendingTasks = pendingProjectTasks,
                            recentOutputs = processingHistory,
                            onOpenActivity = { navigateTopLevel(AppRoute.Queue) },
                            onOpenFileByPath = ::openFileInReader
                        )
                    }

                    composable<AppRoute.Tools> {
                        ToolsDirectoryScreen(
                            favoriteToolIds = favoriteToolIds.toSet(),
                            onToggleFavorite = { tool ->
                                scope.launch { container.workspaceRepo.toggleFavoriteTool(tool) }
                            },
                            onOpenToolTarget = { launchStudioTarget(it) }
                        )
                    }

                    composable<AppRoute.Files> {
                        FilesWorkspaceScreen(
                            allDocs = allDocuments,
                            trashedDocs = trashedDocuments,
                            folders = folders,
                            projects = projects,
                            container = container,
                            onOpenFile = ::openFileInMatchingStudio,
                            onOpenBatchQueue = { navigateTopLevel(AppRoute.Queue) },
                            onCompareFiles = { idA, idB ->
                                navController.navigate(AppRoute.Compare(docAId = idA, docBId = idB))
                            },
                            onSendToBatchQueue = { ids ->
                                preselectedBatchDocIds = ids
                                navigateTopLevel(AppRoute.Queue)
                            }
                        )
                    }

                    composable<AppRoute.Projects> {
                        ProjectsScreen(
                            projects = projects,
                            projectLinks = projectLinks,
                            container = container,
                            onOpenProject = { pid -> navController.navigate(AppRoute.ProjectDetail(pid)) }
                        )
                    }

                    composable<AppRoute.ProjectDetail> { entry ->
                        val route = entry.toRoute<AppRoute.ProjectDetail>()
                        ProjectDetailScreen(
                            projectId = route.projectId,
                            allDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenFile = ::openFileInMatchingStudio,
                            onOpenActivity = { navigateTopLevel(AppRoute.Queue) },
                            onSendToBatchQueue = { ids ->
                                preselectedBatchDocIds = ids
                                navigateTopLevel(AppRoute.Queue)
                            }
                        )
                    }

                    composable<AppRoute.Workflows> {
                        WorkflowBuilderScreen(
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenReader = ::openFileInReader,
                            onOpenBatchQueue = { navigateTopLevel(AppRoute.Queue) }
                        )
                    }

                    composable<AppRoute.Queue> {
                        BatchQueueScreen(
                            workspaceDocs = allDocuments,
                            preselectedDocIds = preselectedBatchDocIds,
                            onConsumePreselected = { preselectedBatchDocIds = emptyList() },
                            container = container,
                            onOpenReader = ::openFileInReader,
                            onOpenProject = { pid -> navController.navigate(AppRoute.ProjectDetail(pid)) }
                        )
                    }

                    composable<AppRoute.Settings> {
                        SettingsScreen(
                            container = container,
                            onBack = if (isWideScreen) null else ({ navController.popBackStack() })
                        )
                    }

                    // New Specialized Studios
                    composable<AppRoute.ImageStudio> { entry ->
                        val route = entry.toRoute<AppRoute.ImageStudio>()
                        ImageStudioScreen(
                            initialDocId = route.docId,
                            initialMode = route.initialMode,
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<AppRoute.VideoStudio> { entry ->
                        val route = entry.toRoute<AppRoute.VideoStudio>()
                        VideoStudioScreen(
                            initialDocId = route.docId,
                            initialMode = route.initialMode,
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<AppRoute.AudioStudio> { entry ->
                        val route = entry.toRoute<AppRoute.AudioStudio>()
                        AudioStudioScreen(
                            initialDocId = route.docId,
                            initialMode = route.initialMode,
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<AppRoute.DocumentStudio> { entry ->
                        val route = entry.toRoute<AppRoute.DocumentStudio>()
                        DocumentTextStudioScreen(
                            initialDocId = route.docId,
                            initialMode = route.initialMode,
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenReader = ::openFileInReader
                        )
                    }

                    composable<AppRoute.SpreadsheetStudio> { entry ->
                        val route = entry.toRoute<AppRoute.SpreadsheetStudio>()
                        SpreadsheetStudioScreen(
                            initialDocId = route.docId,
                            initialMode = route.initialMode,
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenReader = ::openFileInReader
                        )
                    }

                    composable<AppRoute.PresentationStudio> { entry ->
                        val route = entry.toRoute<AppRoute.PresentationStudio>()
                        PresentationStudioScreen(
                            initialDocId = route.docId,
                            initialMode = route.initialMode,
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenReader = ::openFileInReader
                        )
                    }

                    composable<AppRoute.FileUtilities> { entry ->
                        val route = entry.toRoute<AppRoute.FileUtilities>()
                        FileUtilitiesScreen(
                            initialMode = route.initialMode,
                            initialDocId = route.docId,
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    // Existing Specialized PDF Screens
                    composable<AppRoute.Reader> { entry ->
                        val route = entry.toRoute<AppRoute.Reader>()
                        ReaderAnnotatorScreen(
                            docId = route.docId,
                            filePath = route.filePath,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenEditor = { doc ->
                                navController.navigate(AppRoute.Editor(docId = doc.id, filePath = doc.filePath))
                            },
                            onOpenTool = { toolId, docId -> launchPdfTool(toolId, docId) }
                        )
                    }

                    composable<AppRoute.Editor> { entry ->
                        val route = entry.toRoute<AppRoute.Editor>()
                        EditorScreen(
                            initialDocId = route.docId,
                            initialFilePath = route.filePath,
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenReader = ::openFileInReader
                        )
                    }

                    composable<AppRoute.Scanner> { entry ->
                        val route = entry.toRoute<AppRoute.Scanner>()
                        ScannerOcrScreen(
                            autoOcr = route.autoOcr,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenReader = ::openFileInReader
                        )
                    }

                    composable<AppRoute.Compare> { entry ->
                        val route = entry.toRoute<AppRoute.Compare>()
                        CompareScreen(
                            initialDocAId = route.docAId,
                            initialDocBId = route.docBId,
                            workspaceDocs = allDocuments,
                            container = container,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<AppRoute.BusinessEditor> { entry ->
                        val route = entry.toRoute<AppRoute.BusinessEditor>()
                        BusinessDocScreen(
                            docTypeArg = route.docType,
                            draftId = route.draftId,
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenReader = ::openFileInReader
                        )
                    }

                    composable<AppRoute.ToolWorkspace> { entry ->
                        val route = entry.toRoute<AppRoute.ToolWorkspace>()
                        ToolWorkspaceScreen(
                            toolIdStr = route.toolId,
                            initialDocId = route.docId,
                            workspaceDocs = allDocuments,
                            favoriteToolIds = favoriteToolIds.toSet(),
                            container = container,
                            onBack = { navController.popBackStack() },
                            onOpenReader = ::openFileInReader,
                            onOpenScanner = { navController.navigate(AppRoute.Scanner(autoOcr = false)) }
                        )
                    }
                }
            }
        }
    }
}
