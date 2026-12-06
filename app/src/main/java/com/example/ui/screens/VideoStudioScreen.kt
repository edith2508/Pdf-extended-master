package com.example.ui.screens

import android.graphics.Bitmap
import android.media.MediaPlayer
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.ToolProfileKeys
import com.example.data.local.ToolProfilesSnapshot
import com.example.data.local.VideoExportProfile
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.*
import com.example.ui.components.*
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.StudioWindowWidthClass
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private enum class VideoStudioTab(val id: String, val label: String) {
    TIMELINE("TIMELINE", "Clip & Trim"),
    OVERLAYS("OVERLAYS", "Titles & Overlays"),
    AUDIO_TRACKS("AUDIO_TRACKS", "Audio Tracks"),
    EXPORT("EXPORT", "Render & Export"),
    EXTRACT_AUDIO("AUDIO", "Extract Audio"),
    FRAMES("FRAMES", "Extract Frames")
}

private val videoProjectJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Composable
fun VideoStudioScreen(
    initialDocId: Long,
    initialMode: String,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val windowClass = LocalStudioWindowClass.current
    val profiles by container.toolProfileStore.profilesFlow.collectAsStateWithLifecycle(ToolProfilesSnapshot())

    var selectedDoc by remember(initialDocId, workspaceDocs) {
        mutableStateOf(if (initialDocId > 0L) workspaceDocs.firstOrNull { it.id == initialDocId } else null)
    }
    LaunchedEffect(initialDocId) {
        if (initialDocId > 0L && selectedDoc == null) {
            selectedDoc = container.workspaceRepo.getDocumentById(initialDocId)
        } else if (initialDocId <= 0L && selectedDoc == null) {
            container.sessionManager.state.value.activeDocument
                ?.takeIf { StudioMediaCategory.fromId(it.mediaCategory) == StudioMediaCategory.VIDEO && File(it.filePath).exists() }
                ?.let { selectedDoc = it }
        }
    }

    var activeTab by remember(initialMode) {
        mutableStateOf(
            when (initialMode.uppercase()) {
                "AUDIO" -> VideoStudioTab.EXTRACT_AUDIO
                "FRAMES" -> VideoStudioTab.FRAMES
                "TRANSFORM", "EXPORT" -> VideoStudioTab.EXPORT
                else -> VideoStudioTab.TIMELINE
            }
        )
    }
    var inspectorOpen by remember(windowClass) { mutableStateOf(windowClass != StudioWindowWidthClass.COMPACT) }

    var metadata by remember(selectedDoc?.id) { mutableStateOf<VideoMetadataReport?>(null) }
    var project by remember(selectedDoc?.id) { mutableStateOf<VideoTimelineProject?>(null) }
    var undoStack by remember(selectedDoc?.id) { mutableStateOf<List<VideoTimelineProject>>(emptyList()) }
    var redoStack by remember(selectedDoc?.id) { mutableStateOf<List<VideoTimelineProject>>(emptyList()) }

    var playheadMs by remember(selectedDoc?.id) { mutableLongStateOf(0L) }
    var zoomDpPerSec by remember { mutableFloatStateOf(42f) }
    var isPlaying by remember { mutableStateOf(false) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var audioPreviewPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    // Preserved Extract Frames state
    var frameCount by remember { mutableIntStateOf(4) }
    var hydratedProfile by remember { mutableStateOf(false) }

    // Session & Render state
    var sessionId by remember(selectedDoc?.id) { mutableStateOf<String?>(null) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var versionSnapshots by remember { mutableStateOf<List<EditingVersionSnapshot>>(emptyList()) }

    var busy by remember { mutableStateOf(false) }
    var renderProgress by remember { mutableFloatStateOf(0f) }
    var renderStatus by remember { mutableStateOf("") }
    val cancelFlag = remember { AtomicBoolean(false) }

    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }
    var lastSavedFile by remember { mutableStateOf<File?>(null) }
    var lastSavedSummary by remember { mutableStateOf("") }

    fun pushProject(next: VideoTimelineProject) {
        val current = project
        if (current != null && current != next) {
            undoStack = (undoStack + current).takeLast(25)
            redoStack = emptyList()
        }
        project = next
        val sid = sessionId
        val doc = selectedDoc
        if (sid != null && doc != null) {
            scope.launch {
                val payload = videoProjectJson.encodeToString(next)
                container.editingSessionStore.saveWorkingDraft(
                    sessionId = sid,
                    studioKind = EditingStudioKind.VIDEO,
                    fileCategory = ExpandedFileCategory.VIDEO,
                    title = next.title,
                    formatExtension = "mp4",
                    sourceDocumentId = doc.id,
                    sourceFilePath = doc.filePath,
                    workingPayloadJson = payload,
                    hasUnsavedChanges = true
                )
            }
        }
    }

    LaunchedEffect(profiles.videoExport) {
        if (!hydratedProfile && ToolProfileKeys.VIDEO_EXPORT in profiles.savedKeys) {
            frameCount = profiles.videoExport.extractFrameCount
            hydratedProfile = true
        }
    }

    // Load initial video + restore/create EditingSession
    LaunchedEffect(selectedDoc?.filePath) {
        isPlaying = false
        runCatching { audioPreviewPlayer?.stop(); audioPreviewPlayer?.release(); audioPreviewPlayer = null }
        val doc = selectedDoc ?: return@LaunchedEffect
        container.sessionManager.setActiveDocument(doc)
        val file = File(doc.filePath)
        val rep = container.videoEngine.inspectVideo(file).getOrNull()
        metadata = rep
        val duration = (rep?.durationMs ?: 5000L).coerceAtLeast(1000L)
        val initial = VideoTimelineProject.fromInitialClip(file.absolutePath, doc.name, duration)

        val existingSession = container.editingSessionStore.findRecoverableSession(EditingStudioKind.VIDEO, file.absolutePath)
        val restored = existingSession?.workingPayloadJson?.let { raw ->
            runCatching { videoProjectJson.decodeFromString<VideoTimelineProject>(raw) }.getOrNull()
        }
        val activeProj = restored ?: initial
        project = activeProj
        playheadMs = 0L
        undoStack = emptyList()
        redoStack = emptyList()
        lastSavedFile = null

        val session = existingSession ?: container.editingSessionStore.saveWorkingDraft(
            studioKind = EditingStudioKind.VIDEO,
            fileCategory = ExpandedFileCategory.VIDEO,
            title = doc.name,
            formatExtension = "mp4",
            sourceDocumentId = doc.id,
            sourceFilePath = file.absolutePath,
            workingPayloadJson = videoProjectJson.encodeToString(activeProj),
            hasUnsavedChanges = false
        )
        sessionId = session.sessionId
    }

    // Timeline-driven frame preview compositor
    LaunchedEffect(project, playheadMs) {
        val current = project ?: return@LaunchedEffect
        val bmp = container.videoTimelineEngine.renderPreviewFrameAt(current, playheadMs, 640, 360).getOrNull()
        if (bmp != null) {
            previewBitmap?.recycle()
            previewBitmap = bmp
        }
    }

    // Smooth timeline playback loop
    LaunchedEffect(isPlaying, project?.projectId) {
        if (!isPlaying) {
            runCatching { audioPreviewPlayer?.pause() }
            return@LaunchedEffect
        }
        val proj = project ?: return@LaunchedEffect
        val totalMs = proj.totalDurationMs
        // Start active audio preview if available
        val activeAudio = container.videoTimelineEngine.resolveActiveAudioClipsAt(proj, playheadMs).firstOrNull()?.second
            ?: container.videoTimelineEngine.resolveActiveClipAt(proj, playheadMs)?.second?.takeIf { !it.muted && !proj.exportSettings.muteAllAudio }
        runCatching {
            audioPreviewPlayer?.release()
            audioPreviewPlayer = null
            val audioPath = when (activeAudio) {
                is VideoAudioClip -> activeAudio.sourceFilePath
                is VideoClip -> activeAudio.sourceFilePath
                else -> null
            }
            if (audioPath != null && File(audioPath).exists()) {
                audioPreviewPlayer = MediaPlayer().apply {
                    setDataSource(audioPath)
                    prepare()
                    seekTo(playheadMs.toInt().coerceAtLeast(0))
                    start()
                }
            }
        }
        while (isPlaying) {
            delay(160L)
            val next = playheadMs + 160L
            if (next >= totalMs) {
                playheadMs = 0L
                isPlaying = false
            } else {
                playheadMs = next
            }
        }
        runCatching { audioPreviewPlayer?.pause() }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { audioPreviewPlayer?.release() }
            runCatching { previewBitmap?.recycle() }
        }
    }

    val sessionState by container.sessionManager.state.collectAsStateWithLifecycle()
    val allProjectLinks by container.workspaceRepo.allProjectLinks.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeProjectDocIds = remember(allProjectLinks, sessionState.activeProjectId) {
        val pid = sessionState.activeProjectId ?: return@remember emptySet()
        allProjectLinks.filter { it.projectId == pid }.map { it.documentId }.toSet()
    }

    val workspaceVideos = remember(workspaceDocs, activeProjectDocIds) {
        workspaceDocs
            .filter { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.VIDEO && File(it.filePath).exists() }
            .sortedByDescending { it.id in activeProjectDocIds }
    }
    val workspaceImages = remember(workspaceDocs, activeProjectDocIds) {
        workspaceDocs
            .filter { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.IMAGE && File(it.filePath).exists() }
            .sortedByDescending { it.id in activeProjectDocIds }
    }
    val workspaceAudios = remember(workspaceDocs, activeProjectDocIds) {
        workspaceDocs
            .filter { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.AUDIO && File(it.filePath).exists() }
            .sortedByDescending { it.id in activeProjectDocIds }
    }

    val selectedVideoClip = project?.videoTracks?.flatMap { it.clips }?.firstOrNull { it.id == project?.selectedClipId }
    val videoInspectorTarget = InspectorTargetDescriptor(
        objectKindLabel = "Video · ${activeTab.label}",
        title = selectedVideoClip?.displayName ?: selectedDoc?.name ?: activeTab.label,
        subtitle = project?.let { "${it.videoTracks.size}V · ${it.audioTracks.size}A · ${formatDurationShort(it.totalDurationMs)}" } ?: "",
        icon = Icons.Outlined.MovieCreation
    )

    AdaptiveStudioWorkspace(
        title = "Video Studio",
        subtitle = selectedDoc?.name ?: "Multi-track timeline video workspace",
        onBack = onBack,
        inspectorTitle = activeTab.label,
        inspectorTarget = videoInspectorTarget,
        hasInspector = selectedDoc != null && project != null,
        inspectorOpen = inspectorOpen,
        onToggleInspector = { inspectorOpen = it },
        inspectorCanUndo = undoStack.isNotEmpty(),
        inspectorCanRedo = redoStack.isNotEmpty(),
        onInspectorUndo = {
            val prev = undoStack.lastOrNull() ?: return@AdaptiveStudioWorkspace
            project?.let { redoStack = redoStack + it }
            undoStack = undoStack.dropLast(1)
            project = prev
        },
        onInspectorRedo = {
            val next = redoStack.lastOrNull() ?: return@AdaptiveStudioWorkspace
            project?.let { undoStack = undoStack + it }
            redoStack = redoStack.dropLast(1)
            project = next
        },
        topBarActions = {
            if (project != null) {
                IconButton(
                    enabled = undoStack.isNotEmpty(),
                    onClick = {
                        val prev = undoStack.lastOrNull() ?: return@IconButton
                        project?.let { redoStack = redoStack + it }
                        undoStack = undoStack.dropLast(1)
                        project = prev
                    }
                ) { Icon(Icons.Outlined.Undo, contentDescription = "Undo timeline edit") }
                IconButton(
                    enabled = redoStack.isNotEmpty(),
                    onClick = {
                        val next = redoStack.lastOrNull() ?: return@IconButton
                        project?.let { undoStack = undoStack + it }
                        redoStack = redoStack.dropLast(1)
                        project = next
                    }
                ) { Icon(Icons.Outlined.Redo, contentDescription = "Redo timeline edit") }
                IconButton(
                    onClick = {
                        val sid = sessionId ?: return@IconButton
                        scope.launch {
                            versionSnapshots = container.editingSessionStore.getSessionById(sid)?.versionSnapshots.orEmpty()
                            showHistoryDialog = true
                        }
                    }
                ) { Icon(Icons.Outlined.History, contentDescription = "Timeline version history") }
            }
        },
        inspectorContent = {
            val currentProject = project ?: return@AdaptiveStudioWorkspace
            when (activeTab) {
                VideoStudioTab.TIMELINE -> {
                    VideoClipInspectorPanel(
                        project = currentProject,
                        playheadMs = playheadMs,
                        timelineEngine = container.videoTimelineEngine,
                        workspaceVideos = workspaceVideos,
                        onAppendVideoDoc = { doc ->
                            scope.launch {
                                val rep = container.videoEngine.inspectVideo(File(doc.filePath)).getOrNull()
                                val dur = (rep?.durationMs ?: 4000L).coerceAtLeast(1000L)
                                pushProject(container.videoTimelineEngine.addVideoClip(currentProject, doc.filePath, doc.name, dur))
                            }
                        },
                        onProjectChange = ::pushProject
                    )
                }

                VideoStudioTab.OVERLAYS -> {
                    VideoOverlayInspectorPanel(
                        project = currentProject,
                        playheadMs = playheadMs,
                        timelineEngine = container.videoTimelineEngine,
                        workspaceImages = workspaceImages,
                        onProjectChange = ::pushProject
                    )
                }

                VideoStudioTab.AUDIO_TRACKS -> {
                    VideoAudioTracksInspectorPanel(
                        project = currentProject,
                        playheadMs = playheadMs,
                        workspaceAudios = workspaceAudios,
                        onAttachAudioDoc = { doc, startAt ->
                            scope.launch {
                                val rep = container.audioEngine.inspectAudio(File(doc.filePath)).getOrNull()
                                val dur = (rep?.durationMs ?: 5000L).coerceAtLeast(1000L)
                                pushProject(container.videoTimelineEngine.addAudioClip(currentProject, doc.filePath, doc.name, dur, startAt))
                            }
                        },
                        onProjectChange = ::pushProject
                    )
                }

                VideoStudioTab.EXPORT -> {
                    val preflightReport = remember(currentProject) {
                        container.videoTimelineEngine.preflightRender(currentProject)
                    }
                    VideoExportInspectorPanel(
                        project = currentProject,
                        busy = busy,
                        renderProgress = renderProgress,
                        renderStatus = renderStatus,
                        preflightReport = preflightReport,
                        onProjectChange = ::pushProject,
                        onCancelRender = {
                            cancelFlag.set(true)
                            container.mediaResourceManager.requestCancelOperation("video_render")
                        },
                        onRender = {
                            val doc = selectedDoc ?: return@VideoExportInspectorPanel
                            val admission = container.mediaResourceManager.evaluateOperationAdmission(
                                estimate = OperationWorkloadEstimate(
                                    estimatedOutputBytes = preflightReport.estimatedOutputBytes.coerceAtLeast(2L * 1024L * 1024L),
                                    mediaDurationMs = currentProject.totalDurationMs,
                                    priority = OperationPriority.INTERACTIVE
                                ),
                                targetDir = container.workspaceRepo.exportsDir
                            )
                            if (admission.outcome == OperationAdmissionOutcome.REJECTED_RESOURCE) {
                                Toast.makeText(context, admission.reason, Toast.LENGTH_LONG).show()
                                return@VideoExportInspectorPanel
                            }
                            val effectiveProject = if (admission.outcome == OperationAdmissionOutcome.THROTTLED_DEGRADE &&
                                currentProject.exportSettings.frameRate > admission.recommendedVideoFps
                            ) {
                                Toast.makeText(context, admission.reason, Toast.LENGTH_SHORT).show()
                                currentProject.copy(
                                    exportSettings = currentProject.exportSettings.copy(frameRate = admission.recommendedVideoFps)
                                )
                            } else {
                                currentProject
                            }
                            if (!container.mediaResourceManager.beginOperation(
                                    operationId = "video_render",
                                    studioLabel = "Video Studio",
                                    title = "Rendering ${effectiveProject.title}",
                                    phase = StudioWorkflowPhase.EXPORTING,
                                    priority = OperationPriority.INTERACTIVE,
                                    onCancel = { cancelFlag.set(true) }
                                )
                            ) {
                                Toast.makeText(context, "A video render is already in progress.", Toast.LENGTH_SHORT).show()
                                return@VideoExportInspectorPanel
                            }
                            cancelFlag.set(false)
                            busy = true
                            renderProgress = 0f
                            renderStatus = "Preparing render…"
                            scope.launch {
                                try {
                                    container.toolProfileStore.update(ToolProfileKeys.VIDEO_EXPORT) { snap ->
                                        snap.copy(
                                            videoExport = VideoExportProfile(
                                                muteAudio = effectiveProject.exportSettings.muteAllAudio,
                                                extraRotationDeg = effectiveProject.videoTracks.firstOrNull()?.clips?.firstOrNull()?.rotationDeg ?: 0,
                                                extractFrameCount = frameCount
                                            )
                                        )
                                    }
                                    val src = File(doc.filePath)
                                    val staged = container.sessionManager.createStagedFile("${effectiveProject.title}_render", "mp4")
                                    val report = container.videoTimelineEngine.renderTimelineProject(
                                        project = effectiveProject,
                                        outputFile = staged,
                                        onProgress = { p, msg ->
                                            renderProgress = p
                                            renderStatus = msg
                                            container.mediaResourceManager.updateOperation("video_render", progress = p, detail = msg)
                                        },
                                        isCancelled = { cancelFlag.get() }
                                    ).getOrThrow()
                                    val validation = container.outputValidator.validateOutput(staged, src)
                                    val warnNote = report.warnings.firstOrNull()?.let { " · $it" }.orEmpty()
                                    pendingReview = StagedOutputResult(
                                        toolId = "VIDEO_TIMELINE_RENDER",
                                        toolTitle = "Video Timeline Render",
                                        summary = "${report.renderModeUsed.label}: ${report.clipCountRendered} clip(s), ${formatDurationShort(report.durationMs)}, ${PdfValidationAndIo.formatBytes(report.sizeBytes)}$warnNote",
                                        stagedFiles = listOf(staged),
                                        primaryFile = staged,
                                        originalFile = src,
                                        sourceDocId = doc.id,
                                        suggestedBaseName = "${currentProject.title}_render",
                                        extension = "mp4",
                                        mimeType = "video/mp4",
                                        destinationKind = OutputDestinationKind.MEDIA,
                                        validation = validation
                                    )
                                } catch (e: Exception) {
                                    Toast.makeText(context, e.message ?: "Video render failed", Toast.LENGTH_LONG).show()
                                } finally {
                                    container.mediaResourceManager.finishOperation("video_render", StudioWorkflowPhase.COMPLETED)
                                    busy = false
                                }
                            }
                        }
                    )
                }

                VideoStudioTab.EXTRACT_AUDIO -> {
                    Text("Extracts the source video's native audio stream into a standalone M4A file with zero re-encoding loss.", style = MaterialTheme.typography.bodySmall)
                    Button(
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("video_extract_audio_btn"),
                        onClick = {
                            val doc = selectedDoc ?: return@Button
                            busy = true
                            scope.launch {
                                runCatching {
                                    val src = File(doc.filePath)
                                    val staged = container.sessionManager.createStagedFile("${src.nameWithoutExtension}_audio", "m4a")
                                    container.videoEngine.extractAudioTrack(src, staged).getOrThrow()
                                    val validation = container.outputValidator.validateOutput(staged, src)
                                    StagedOutputResult(
                                        toolId = "VIDEO_AUDIO",
                                        toolTitle = "Extract Audio Track",
                                        summary = "Extracted lossless M4A audio track ready for Audio Studio",
                                        stagedFiles = listOf(staged),
                                        primaryFile = staged,
                                        originalFile = src,
                                        sourceDocId = doc.id,
                                        suggestedBaseName = "${src.nameWithoutExtension}_audio",
                                        extension = "m4a",
                                        mimeType = "audio/mp4",
                                        destinationKind = OutputDestinationKind.MEDIA,
                                        validation = validation
                                    )
                                }.onSuccess { pendingReview = it }
                                    .onFailure { Toast.makeText(context, it.message ?: "Audio extraction failed", Toast.LENGTH_LONG).show() }
                                busy = false
                            }
                        }
                    ) { Text("Extract & Review Audio (.m4a)") }
                }

                VideoStudioTab.FRAMES -> {
                    Text("Capture $frameCount evenly spaced still frames as high-resolution PNG images.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1, 4, 8, 12).forEach { count ->
                            FilterChip(
                                selected = frameCount == count,
                                onClick = { frameCount = count },
                                label = { Text("$count frame${if (count > 1) "s" else ""}") }
                            )
                        }
                    }
                    Button(
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("video_extract_frames_btn"),
                        onClick = {
                            val doc = selectedDoc ?: return@Button
                            busy = true
                            scope.launch {
                                runCatching {
                                    val src = File(doc.filePath)
                                    val dur = (metadata?.durationMs ?: 4000L).coerceAtLeast(1000L)
                                    val timestamps = if (frameCount == 1) listOf(dur / 2L)
                                    else List(frameCount) { i -> ((dur * i) / frameCount).coerceAtLeast(0L) }
                                    val stagingDir = File(container.workspaceRepo.tempDir, "staged_frames_${System.currentTimeMillis()}").apply { mkdirs() }
                                    val frames = container.videoEngine.extractFrames(
                                        inputFile = src,
                                        outputDir = stagingDir,
                                        baseName = src.nameWithoutExtension,
                                        timestampsMs = timestamps,
                                        format = ImageExportFormat.PNG
                                    ).getOrThrow()
                                    val validation = container.outputValidator.validateMultiFileOutputs(frames, src)
                                    StagedOutputResult(
                                        toolId = "VIDEO_FRAME",
                                        toolTitle = "Extract Video Frames",
                                        summary = "Captured ${frames.size} PNG frame(s) from ${doc.name}",
                                        stagedFiles = frames,
                                        primaryFile = frames.first(),
                                        originalFile = src,
                                        sourceDocId = doc.id,
                                        suggestedBaseName = "${src.nameWithoutExtension}_frame",
                                        extension = "png",
                                        mimeType = "image/png",
                                        destinationKind = OutputDestinationKind.MEDIA,
                                        validation = validation
                                    )
                                }.onSuccess { pendingReview = it }
                                    .onFailure { Toast.makeText(context, it.message ?: "Frame capture failed", Toast.LENGTH_LONG).show() }
                                busy = false
                            }
                        }
                    ) { Text("Extract & Review $frameCount PNG Frame(s)") }
                }
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 980.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CompactFileAttachmentBar(
                label = "Primary Video",
                selectedDoc = selectedDoc,
                allowedCategories = setOf(StudioMediaCategory.VIDEO),
                workspaceDocs = workspaceDocs,
                workspaceRepo = container.workspaceRepo,
                onSelected = { selectedDoc = it }
            )

            val currentProject = project
            if (selectedDoc == null || currentProject == null) {
                StudioEmptyState(
                    icon = Icons.Outlined.Movie,
                    title = "Select a video to open the timeline",
                    subtitle = "Assemble multi-track timelines, trim & split clips, add titles or image overlays, replace audio, or render MP4 offline."
                )
            } else {
                // Timeline-Driven Composited Preview Monitor
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = previewBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Timeline composited preview frame",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
                    }

                    // Transport Overlay Bar
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = Color.Black.copy(alpha = 0.65f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            IconButton(
                                onClick = { playheadMs = (playheadMs - 1000L).coerceAtLeast(0L) },
                                modifier = Modifier.size(34.dp)
                            ) { Icon(Icons.Outlined.Replay, contentDescription = "Back 1 second", tint = Color.White) }
                            IconButton(
                                onClick = { isPlaying = !isPlaying },
                                modifier = Modifier.size(36.dp).testTag("video_play_pause_btn")
                            ) {
                                Icon(
                                    if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                    contentDescription = "Play or pause timeline",
                                    tint = Color.White
                                )
                            }
                            IconButton(
                                onClick = { playheadMs = (playheadMs + 1000L).coerceAtMost(currentProject.totalDurationMs) },
                                modifier = Modifier.size(34.dp)
                            ) { Icon(Icons.Outlined.Forward10, contentDescription = "Forward 1 second", tint = Color.White) }
                            Text(
                                "${formatDurationShort(playheadMs)} / ${formatDurationShort(currentProject.totalDurationMs)}",
                                style = MonoLabelStyle,
                                color = Color.White
                            )
                        }
                    }
                }

                // Multi-Track Visual Timeline
                VideoMultiTrackTimeline(
                    project = currentProject,
                    playheadMs = playheadMs,
                    zoomDpPerSec = zoomDpPerSec,
                    onSeek = { isPlaying = false; playheadMs = it },
                    onZoomChange = { zoomDpPerSec = it },
                    onSelectClip = { id ->
                        project = currentProject.copy(selectedClipId = id)
                        activeTab = VideoStudioTab.TIMELINE
                    },
                    onSelectOverlay = { id ->
                        project = currentProject.copy(selectedOverlayId = id)
                        activeTab = VideoStudioTab.OVERLAYS
                    },
                    onToggleVideoTrackVisibility = { tid ->
                        pushProject(currentProject.copy(videoTracks = currentProject.videoTracks.map { if (it.id == tid) it.copy(visible = !it.visible) else it }))
                    },
                    onToggleVideoTrackMute = { tid ->
                        pushProject(currentProject.copy(videoTracks = currentProject.videoTracks.map { if (it.id == tid) it.copy(muted = !it.muted) else it }))
                    },
                    onToggleAudioTrackMute = { tid ->
                        pushProject(currentProject.copy(audioTracks = currentProject.audioTracks.map { if (it.id == tid) it.copy(muted = !it.muted) else it }))
                    },
                    onToggleOverlayTrackVisibility = { tid ->
                        pushProject(currentProject.copy(overlayTracks = currentProject.overlayTracks.map { if (it.id == tid) it.copy(visible = !it.visible) else it }))
                    },
                    onSplitSelectedAtPlayhead = {
                        val cid = currentProject.selectedClipId ?: return@VideoMultiTrackTimeline
                        pushProject(container.videoTimelineEngine.splitVideoClipAt(currentProject, cid, playheadMs))
                    },
                    onAddVideoTrack = { pushProject(container.videoTimelineEngine.addVideoTrack(currentProject)) },
                    onAddAudioTrack = { pushProject(container.videoTimelineEngine.addAudioTrack(currentProject)) }
                )

                // Tool Mode Chips
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(VideoStudioTab.entries) { tab ->
                        FilterChip(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab; inspectorOpen = true },
                            label = { Text(tab.label) },
                            modifier = Modifier.testTag("vid_tab_${tab.id.lowercase()}")
                        )
                    }
                }

                OutlinedButton(
                    onClick = { inspectorOpen = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open ${activeTab.label} Inspector")
                }

                if (busy) StudioProcessingBanner(renderStatus.ifBlank { "Processing video locally…" })

                lastSavedFile?.let { file ->
                    ToolResultActionCard(
                        title = "Saved Video Output",
                        summary = lastSavedSummary,
                        outputFile = file,
                        workspaceRepo = container.workspaceRepo
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showHistoryDialog && sessionId != null) {
        AlertDialog(
            onDismissRequest = { showHistoryDialog = false },
            title = { Text("Timeline Version History") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (versionSnapshots.isEmpty()) {
                        Text("Edits are autosaved automatically. Save a named checkpoint or restore a previous autosave below.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        versionSnapshots.take(8).forEach { snap ->
                            OutlinedCard(
                                onClick = {
                                    runCatching { videoProjectJson.decodeFromString<VideoTimelineProject>(snap.payloadJson) }
                                        .onSuccess {
                                            pushProject(it)
                                            showHistoryDialog = false
                                        }
                                }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(snap.label, style = MaterialTheme.typography.titleSmall)
                                    Text("Tap to restore snapshot", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val sid = sessionId ?: return@TextButton
                        val cur = project ?: return@TextButton
                        scope.launch {
                            container.editingSessionStore.addVersionSnapshot(
                                sessionId = sid,
                                label = "Checkpoint (${cur.videoTracks.sumOf { it.clips.size }} clips)",
                                summary = "${cur.videoTracks.size} video track(s), ${cur.overlayTracks.sumOf { it.items.size }} overlay(s)",
                                payloadJson = videoProjectJson.encodeToString(cur)
                            )
                            versionSnapshots = container.editingSessionStore.getSessionById(sid)?.versionSnapshots.orEmpty()
                        }
                    }
                ) { Text("Save Checkpoint") }
            },
            dismissButton = { TextButton(onClick = { showHistoryDialog = false }) { Text("Close") } }
        )
    }

    pendingReview?.let { staged ->
        UniversalOutputReviewDialog(
            staged = staged,
            container = container,
            onBackToEdit = {
                container.sessionManager.dismissReviewAndCleanup(staged)
                pendingReview = null
            },
            onOpenPdfReader = { file ->
                lastSavedFile = file
                lastSavedSummary = staged.summary
                pendingReview = null
            }
        )
    }
}
