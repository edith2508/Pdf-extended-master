package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.AppContainer
import com.example.data.local.AudioExportProfile
import com.example.data.local.ToolProfileKeys
import com.example.data.local.ToolProfilesSnapshot
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.*
import com.example.ui.components.*
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.LocalStudioWindowClass
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.StudioWindowWidthClass
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private enum class AudioStudioTab(val id: String, val label: String) {
    MULTITRACK("EDIT", "Tracks & Clips"),
    EFFECTS("ENHANCE", "Track DSP FX"),
    EXPORT("EXPORT", "Mix & Export"),
    RECORD("RECORD", "Recorder"),
    DICTATE("DICTATE", "Dictation")
}

private val audioProjectJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Composable
fun AudioStudioScreen(
    initialDocId: Long,
    initialMode: String,
    workspaceDocs: List<WorkspaceDocumentEntity>,
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val semantic = LocalStudioSemanticColors.current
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
                ?.takeIf { StudioMediaCategory.fromId(it.mediaCategory) == StudioMediaCategory.AUDIO && File(it.filePath).exists() }
                ?.let { selectedDoc = it }
        }
    }

    var activeTab by remember(initialMode) {
        mutableStateOf(AudioStudioTab.entries.firstOrNull { it.id.equals(initialMode, true) } ?: AudioStudioTab.MULTITRACK)
    }
    var inspectorOpen by remember(windowClass) { mutableStateOf(windowClass != StudioWindowWidthClass.COMPACT) }

    // Multi-track DAW Project State
    var project by remember(selectedDoc?.id) { mutableStateOf<AudioTimelineProject?>(null) }
    var undoStack by remember(selectedDoc?.id) { mutableStateOf<List<AudioTimelineProject>>(emptyList()) }
    var redoStack by remember(selectedDoc?.id) { mutableStateOf<List<AudioTimelineProject>>(emptyList()) }
    var playheadMs by remember(selectedDoc?.id) { mutableLongStateOf(0L) }
    var zoomDpPerSec by remember { mutableFloatStateOf(46f) }

    var sessionId by remember(selectedDoc?.id) { mutableStateOf<String?>(null) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var versionSnapshots by remember { mutableStateOf<List<EditingVersionSnapshot>>(emptyList()) }

    // Playback state
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var playSpeed by remember { mutableFloatStateOf(1.0f) }
    var lastPeakDbFs by remember { mutableStateOf<Float?>(null) }
    var lastClippedSamples by remember { mutableIntStateOf(0) }

    // Enhanced Local Recorder State (Start / Pause / Resume / Stop + Amplitude Meter + Recovery)
    var isRecording by remember { mutableStateOf(false) }
    var isRecordingPaused by remember { mutableStateOf(false) }
    var recordingSeconds by remember { mutableIntStateOf(0) }
    var liveMicLevel by remember { mutableFloatStateOf(0f) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingFile by remember { mutableStateOf<File?>(null) }
    var hasMicPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val hasMicHardware = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) }

    // Dictation state
    var dictatedText by remember { mutableStateOf("") }
    var isDictating by remember { mutableStateOf(false) }
    var speechRecognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    var busy by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportStatus by remember { mutableStateOf("") }
    val cancelFlag = remember { AtomicBoolean(false) }

    var pendingReview by remember { mutableStateOf<StagedOutputResult?>(null) }
    var lastSavedFile by remember { mutableStateOf<File?>(null) }
    var lastSavedSummary by remember { mutableStateOf("") }

    fun pushProject(next: AudioTimelineProject) {
        val current = project
        if (current != null && current != next) {
            undoStack = (undoStack + current).takeLast(25)
            redoStack = emptyList()
        }
        project = next
        val sid = sessionId
        val doc = selectedDoc
        if (sid != null) {
            scope.launch {
                val json = audioProjectJson.encodeToString(next)
                container.editingSessionStore.saveWorkingDraft(
                    sessionId = sid,
                    studioKind = EditingStudioKind.AUDIO,
                    fileCategory = ExpandedFileCategory.AUDIO,
                    title = next.title,
                    formatExtension = next.exportSettings.format.extension,
                    sourceDocumentId = doc?.id,
                    sourceFilePath = doc?.filePath,
                    workingPayloadJson = json,
                    hasUnsavedChanges = true
                )
            }
        }
    }

    // Live recorder timer & amplitude meter
    LaunchedEffect(isRecording, isRecordingPaused) {
        if (isRecording && !isRecordingPaused) {
            var tick = 0
            while (isRecording && !isRecordingPaused) {
                delay(125L)
                tick++
                if (tick % 8 == 0) recordingSeconds++
                val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                liveMicLevel = (amp / 32767f).coerceIn(0.02f, 1f)
            }
        } else if (!isRecording) {
            liveMicLevel = 0f
        }
    }

    // Playhead sync while playing mix preview
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            delay(100L)
            val mp = player
            if (mp != null && runCatching { mp.isPlaying }.getOrDefault(false)) {
                playheadMs = runCatching { mp.currentPosition.toLong() }.getOrDefault(playheadMs)
            }
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasMicPermission = granted
        if (!granted) Toast.makeText(context, "Microphone permission is required for recording/dictation.", Toast.LENGTH_LONG).show()
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { player?.release() }
            runCatching { recorder?.release() }
            runCatching { speechRecognizer?.destroy() }
        }
    }

    // Initialize or restore multi-track project when source audio changes
    LaunchedEffect(selectedDoc?.filePath) {
        runCatching { player?.stop(); player?.release(); player = null; isPlaying = false }
        val doc = selectedDoc ?: return@LaunchedEffect
        container.sessionManager.setActiveDocument(doc)
        val file = File(doc.filePath)
        val rep = container.audioEngine.inspectAudio(file).getOrNull()
        val peaks = container.audioEngine.extractWaveformPeaks(file, 48).getOrDefault(emptyList())
        val dur = (rep?.durationMs ?: 5000L).coerceAtLeast(500L)
        val initial = AudioTimelineProject.fromInitialClip(file.absolutePath, doc.name, dur, peaks)

        val existingSession = container.editingSessionStore.findRecoverableSession(EditingStudioKind.AUDIO, file.absolutePath)
        val restored = existingSession?.workingPayloadJson?.let { raw ->
            runCatching { audioProjectJson.decodeFromString<AudioTimelineProject>(raw) }.getOrNull()
        }
        val activeProj = restored ?: initial
        project = activeProj
        playheadMs = 0L
        undoStack = emptyList()
        redoStack = emptyList()
        lastSavedFile = null

        val session = existingSession ?: container.editingSessionStore.saveWorkingDraft(
            studioKind = EditingStudioKind.AUDIO,
            fileCategory = ExpandedFileCategory.AUDIO,
            title = doc.name,
            formatExtension = file.extension.ifBlank { "wav" },
            sourceDocumentId = doc.id,
            sourceFilePath = file.absolutePath,
            workingPayloadJson = audioProjectJson.encodeToString(activeProj),
            hasUnsavedChanges = false
        )
        sessionId = session.sessionId
    }

    val workspaceAudios = remember(workspaceDocs) {
        workspaceDocs.filter { StudioMediaCategory.detect(it.name, it.mimeType) == StudioMediaCategory.AUDIO && File(it.filePath).exists() }
    }
    val needsInspector = (activeTab == AudioStudioTab.MULTITRACK || activeTab == AudioStudioTab.EFFECTS || activeTab == AudioStudioTab.EXPORT) && project != null

    val selectedAudioTrack = project?.tracks?.firstOrNull { it.id == project?.selectedTrackId }
    val audioInspectorTarget = InspectorTargetDescriptor(
        objectKindLabel = "Audio · ${activeTab.label}",
        title = selectedAudioTrack?.name ?: project?.title ?: activeTab.label,
        subtitle = project?.let { "${it.tracks.size} track(s) · ${formatDurationShort(it.totalDurationMs)}" } ?: "",
        icon = Icons.Outlined.GraphicEq
    )

    AdaptiveStudioWorkspace(
        title = "Audio Studio",
        subtitle = project?.title ?: selectedDoc?.name ?: "Multi-track DAW, PCM DSP, recording & dictation",
        onBack = onBack,
        inspectorTitle = activeTab.label,
        inspectorTarget = audioInspectorTarget,
        hasInspector = needsInspector,
        inspectorOpen = inspectorOpen && needsInspector,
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
                ) { Icon(Icons.Outlined.Undo, contentDescription = "Undo audio edit") }
                IconButton(
                    enabled = redoStack.isNotEmpty(),
                    onClick = {
                        val next = redoStack.lastOrNull() ?: return@IconButton
                        project?.let { undoStack = undoStack + it }
                        redoStack = redoStack.dropLast(1)
                        project = next
                    }
                ) { Icon(Icons.Outlined.Redo, contentDescription = "Redo audio edit") }
                IconButton(
                    onClick = {
                        val sid = sessionId ?: return@IconButton
                        scope.launch {
                            versionSnapshots = container.editingSessionStore.getSessionById(sid)?.versionSnapshots.orEmpty()
                            showHistoryDialog = true
                        }
                    }
                ) { Icon(Icons.Outlined.History, contentDescription = "Audio project version history") }
            }
        },
        inspectorContent = {
            val currentProject = project ?: return@AdaptiveStudioWorkspace
            when (activeTab) {
                AudioStudioTab.MULTITRACK -> {
                    AudioClipAndTrackInspector(
                        project = currentProject,
                        playheadMs = playheadMs,
                        engine = container.audioMultitrackEngine,
                        workspaceAudios = workspaceAudios,
                        onImportAudioIntoSelectedTrack = { doc ->
                            scope.launch {
                                val f = File(doc.filePath)
                                val rep = container.audioEngine.inspectAudio(f).getOrNull()
                                val peaks = container.audioEngine.extractWaveformPeaks(f, 40).getOrDefault(emptyList())
                                val dur = (rep?.durationMs ?: 4000L).coerceAtLeast(300L)
                                pushProject(
                                    container.audioMultitrackEngine.addClipToTrack(
                                        project = currentProject,
                                        trackId = currentProject.selectedTrackId,
                                        sourceFilePath = f.absolutePath,
                                        displayName = doc.name,
                                        durationMs = dur,
                                        waveformPeaks = peaks
                                    )
                                )
                            }
                        },
                        onProjectChange = ::pushProject
                    )
                }

                AudioStudioTab.EFFECTS -> {
                    AudioTrackEffectsInspector(
                        project = currentProject,
                        engine = container.audioMultitrackEngine,
                        onProjectChange = ::pushProject
                    )
                }

                AudioStudioTab.EXPORT -> {
                    AudioMixExportInspector(
                        project = currentProject,
                        busy = busy,
                        exportProgress = exportProgress,
                        exportStatus = exportStatus,
                        lastPeakDbFs = lastPeakDbFs,
                        lastClippedSamples = lastClippedSamples,
                        onProjectChange = ::pushProject,
                        onCancelExport = {
                            cancelFlag.set(true)
                            container.mediaResourceManager.requestCancelOperation("audio_mix")
                        },
                        onExport = {
                            val estAudioBytes = ((currentProject.totalDurationMs / 1000L).coerceAtLeast(1L) *
                                currentProject.exportSettings.sampleRate.toLong() *
                                currentProject.exportSettings.channels.toLong() * 2L).coerceAtLeast(1024L * 1024L)
                            val admission = container.mediaResourceManager.evaluateOperationAdmission(
                                estimate = OperationWorkloadEstimate(
                                    estimatedOutputBytes = estAudioBytes,
                                    mediaDurationMs = currentProject.totalDurationMs,
                                    priority = OperationPriority.INTERACTIVE
                                ),
                                targetDir = container.workspaceRepo.exportsDir
                            )
                            if (admission.outcome == OperationAdmissionOutcome.REJECTED_RESOURCE) {
                                Toast.makeText(context, admission.reason, Toast.LENGTH_LONG).show()
                                return@AudioMixExportInspector
                            }
                            if (!container.mediaResourceManager.beginOperation(
                                    operationId = "audio_mix",
                                    studioLabel = "Audio Studio",
                                    title = "Mixing ${currentProject.title}",
                                    phase = StudioWorkflowPhase.EXPORTING,
                                    priority = OperationPriority.INTERACTIVE,
                                    onCancel = { cancelFlag.set(true) }
                                )
                            ) {
                                Toast.makeText(context, "An audio export is already running.", Toast.LENGTH_SHORT).show()
                                return@AudioMixExportInspector
                            }
                            cancelFlag.set(false)
                            busy = true
                            exportProgress = 0f
                            exportStatus = "Mixing tracks…"
                            scope.launch {
                                try {
                                    container.toolProfileStore.update(ToolProfileKeys.AUDIO_EXPORT) { snap ->
                                        snap.copy(
                                            audioExport = AudioExportProfile(
                                                gainDb = currentProject.exportSettings.masterGainDb,
                                                normalize = currentProject.exportSettings.masterNormalize,
                                                trimSilence = false,
                                                speedFactor = 1.0f
                                            )
                                        )
                                    }
                                    val fmt = currentProject.exportSettings.format
                                    val staged = container.sessionManager.createStagedFile("${currentProject.title}_mix", fmt.extension)
                                    val report = container.audioMultitrackEngine.exportProject(
                                        project = currentProject,
                                        outputFile = staged,
                                        settings = currentProject.exportSettings,
                                        onProgress = { p, msg ->
                                            exportProgress = p
                                            exportStatus = msg
                                            container.mediaResourceManager.updateOperation("audio_mix", progress = p, detail = msg)
                                        },
                                        isCancelled = { cancelFlag.get() }
                                    ).getOrThrow()
                                    lastPeakDbFs = report.peakDbFs
                                    lastClippedSamples = report.clippedSampleCount
                                    val srcFile = selectedDoc?.filePath?.let { File(it) }
                                    val validation = container.outputValidator.validateOutput(staged, srcFile)
                                    val clipWarn = if (report.clippedSampleCount > 0) " · ⚠ ${report.clippedSampleCount} clipped samples" else " · Peak %.1f dBFS".format(report.peakDbFs)
                                    pendingReview = StagedOutputResult(
                                        toolId = "AUDIO_MULTITRACK_MIX",
                                        toolTitle = "Multi-Track Audio Mixdown",
                                        summary = "${fmt.label}: ${formatDurationShort(report.durationMs)}, ${report.sampleRate}Hz ${if (report.channels == 2) "Stereo" else "Mono"}$clipWarn",
                                        stagedFiles = listOf(staged),
                                        primaryFile = staged,
                                        originalFile = srcFile,
                                        sourceDocId = selectedDoc?.id,
                                        suggestedBaseName = "${currentProject.title}_mix",
                                        extension = fmt.extension,
                                        mimeType = fmt.mimeType,
                                        destinationKind = OutputDestinationKind.MEDIA,
                                        validation = validation
                                    )
                                } catch (e: Exception) {
                                    Toast.makeText(context, e.message ?: "Mixdown failed", Toast.LENGTH_LONG).show()
                                } finally {
                                    container.mediaResourceManager.finishOperation("audio_mix", StudioWorkflowPhase.COMPLETED)
                                    busy = false
                                }
                            }
                        }
                    )
                }

                else -> Unit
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
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AudioStudioTab.entries) { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = {
                            activeTab = tab
                            if (tab in setOf(AudioStudioTab.MULTITRACK, AudioStudioTab.EFFECTS, AudioStudioTab.EXPORT) && project != null) {
                                inspectorOpen = true
                            }
                        },
                        label = { Text(tab.label) },
                        modifier = Modifier.testTag("aud_tab_${tab.id.lowercase()}")
                    )
                }
            }

            if (activeTab == AudioStudioTab.MULTITRACK || activeTab == AudioStudioTab.EFFECTS || activeTab == AudioStudioTab.EXPORT) {
                CompactFileAttachmentBar(
                    label = "Primary Audio Track",
                    selectedDoc = selectedDoc,
                    allowedCategories = setOf(StudioMediaCategory.AUDIO),
                    workspaceDocs = workspaceDocs,
                    workspaceRepo = container.workspaceRepo,
                    onSelected = { selectedDoc = it }
                )

                val currentProject = project
                if (currentProject == null) {
                    StudioEmptyState(
                        icon = Icons.Outlined.GraphicEq,
                        title = "Select or record an audio clip",
                        subtitle = "Edit multi-track audio timelines with waveforms, 3-band EQ, noise gate, compressor, reverb, stereo panning, and lossless WAV/M4A export."
                    )
                } else {
                    // Multi-track DAW Timeline
                    AudioMultitrackTimeline(
                        project = currentProject,
                        playheadMs = playheadMs,
                        zoomDpPerSec = zoomDpPerSec,
                        onSeek = { ms ->
                            playheadMs = ms
                            runCatching { if (isPlaying) player?.seekTo(ms.toInt()) }
                        },
                        onZoomChange = { zoomDpPerSec = it },
                        onSelectTrack = { tid -> project = currentProject.copy(selectedTrackId = tid) },
                        onSelectClip = { tid, cid ->
                            project = currentProject.copy(selectedTrackId = tid, selectedClipId = cid)
                            activeTab = AudioStudioTab.MULTITRACK
                        },
                        onToggleMute = { tid ->
                            pushProject(container.audioMultitrackEngine.updateTrack(currentProject, tid) { it.copy(muted = !it.muted) })
                        },
                        onToggleSolo = { tid ->
                            pushProject(container.audioMultitrackEngine.updateTrack(currentProject, tid) { it.copy(solo = !it.solo) })
                        },
                        onAddTrack = { pushProject(container.audioMultitrackEngine.addTrack(currentProject)) },
                        onRemoveTrack = { tid -> pushProject(container.audioMultitrackEngine.removeTrack(currentProject, tid)) },
                        onSplitSelectedAtPlayhead = {
                            val cid = currentProject.selectedClipId ?: return@AudioMultitrackTimeline
                            pushProject(container.audioMultitrackEngine.splitClipAt(currentProject, cid, playheadMs))
                        }
                    )

                    // Live Mix Preview Transport Controls
                    StudioTonalPanel {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                FilledTonalButton(
                                    enabled = !busy,
                                    modifier = Modifier.testTag("audio_play_mix_btn"),
                                    onClick = {
                                        if (isPlaying) {
                                            runCatching { player?.pause() }
                                            isPlaying = false
                                        } else {
                                            busy = true
                                            scope.launch {
                                                runCatching {
                                                    val previewWav = container.mediaResourceManager.createRenderTempFile("mix_preview", "wav")
                                                    val rep = container.audioMultitrackEngine.exportProject(
                                                        project = currentProject,
                                                        outputFile = previewWav,
                                                        settings = currentProject.exportSettings.copy(format = AudioExportFormat.WAV_16BIT)
                                                    ).getOrThrow()
                                                    lastPeakDbFs = rep.peakDbFs
                                                    lastClippedSamples = rep.clippedSampleCount
                                                    player?.release()
                                                    player = MediaPlayer().apply {
                                                        setDataSource(previewWav.absolutePath)
                                                        prepare()
                                                        seekTo(playheadMs.toInt().coerceIn(0, duration.coerceAtLeast(0)))
                                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                                            playbackParams = PlaybackParams().setSpeed(playSpeed)
                                                        }
                                                        setOnCompletionListener { isPlaying = false }
                                                        start()
                                                    }
                                                    isPlaying = true
                                                }.onFailure { Toast.makeText(context, it.message ?: "Preview error", Toast.LENGTH_SHORT).show() }
                                                busy = false
                                            }
                                        }
                                    }
                                ) {
                                    Icon(if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isPlaying) "Pause Mix" else "Play Mix")
                                }
                                Text(
                                    "${currentProject.tracks.size} track(s) · ${currentProject.exportSettings.sampleRate}Hz",
                                    style = MonoLabelStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            AssistChip(
                                onClick = {
                                    playSpeed = when {
                                        playSpeed < 1.0f -> 1.0f
                                        playSpeed < 1.5f -> 1.5f
                                        playSpeed < 2.0f -> 2.0f
                                        else -> 0.75f
                                    }
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && isPlaying) {
                                        runCatching { player?.playbackParams = PlaybackParams().setSpeed(playSpeed) }
                                    }
                                },
                                label = { Text("${playSpeed}x") }
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = { inspectorOpen = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open ${activeTab.label} Panel")
                    }

                    if (busy) StudioProcessingBanner(exportStatus.ifBlank { "Mixing multi-track PCM audio locally…" })
                }
            } else if (activeTab == AudioStudioTab.RECORD) {
                StudioTonalPanel {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (!hasMicHardware) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = semantic.warningContainer,
                                border = BorderStroke(1.dp, semantic.warning)
                            ) {
                                Text("No microphone hardware was reported on this device.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                            }
                        }
                        Icon(
                            if (isRecording) Icons.Outlined.GraphicEq else Icons.Outlined.Mic,
                            contentDescription = "Recorder status",
                            modifier = Modifier.size(48.dp),
                            tint = if (isRecording && !isRecordingPaused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                        Text(
                            when {
                                isRecording && isRecordingPaused -> "Paused · %02d:%02d".format(recordingSeconds / 60, recordingSeconds % 60)
                                isRecording -> "Recording · %02d:%02d".format(recordingSeconds / 60, recordingSeconds % 60)
                                else -> "Offline Voice & Multi-Track Recorder"
                            },
                            style = MaterialTheme.typography.titleMedium
                        )
                        // Live Amplitude Meter
                        LinearProgressIndicator(
                            progress = { liveMicLevel },
                            modifier = Modifier.fillMaxWidth().height(10.dp),
                            color = if (liveMicLevel > 0.88f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "Records locally to M4A/AAC (44.1 kHz) with zero network transmission. Stopped recordings are saved to your library and added directly to your Audio Studio project.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            if (isRecording && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                                FilledTonalButton(
                                    modifier = Modifier.weight(1f).testTag("audio_record_pause_btn"),
                                    onClick = {
                                        runCatching {
                                            if (isRecordingPaused) {
                                                recorder?.resume()
                                                isRecordingPaused = false
                                            } else {
                                                recorder?.pause()
                                                isRecordingPaused = true
                                            }
                                        }.onFailure { Toast.makeText(context, it.message ?: "Pause/Resume unsupported", Toast.LENGTH_SHORT).show() }
                                    }
                                ) {
                                    Icon(if (isRecordingPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isRecordingPaused) "Resume" else "Pause")
                                }
                            }
                            Button(
                                modifier = Modifier.weight(1f).testTag("audio_record_toggle_btn"),
                                colors = if (isRecording) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
                                onClick = {
                                    if (!hasMicPermission) {
                                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        return@Button
                                    }
                                    if (!isRecording) {
                                        runCatching {
                                            val outFile = container.workspaceRepo.uniqueOutputFile("Recording_${System.currentTimeMillis() % 100000}", "m4a", container.workspaceRepo.mediaDir)
                                            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                                MediaRecorder(context)
                                            } else {
                                                @Suppress("DEPRECATION") MediaRecorder()
                                            }
                                            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
                                            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                                            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                                            mr.setAudioSamplingRate(44100)
                                            mr.setAudioEncodingBitRate(128000)
                                            mr.setOutputFile(outFile.absolutePath)
                                            mr.prepare()
                                            mr.start()
                                            recorder = mr
                                            recordingFile = outFile
                                            recordingSeconds = 0
                                            isRecordingPaused = false
                                            isRecording = true
                                        }.onFailure { Toast.makeText(context, it.message ?: "Recorder start failed", Toast.LENGTH_LONG).show() }
                                    } else {
                                        runCatching {
                                            recorder?.stop()
                                            recorder?.release()
                                            recorder = null
                                            isRecording = false
                                            isRecordingPaused = false
                                            val saved = recordingFile
                                            if (saved != null && saved.exists() && saved.length() > 0L) {
                                                scope.launch {
                                                    val entity = container.workspaceRepo.registerFileInWorkspace(saved, sourceTool = "AUDIO_RECORDER")
                                                    container.sessionManager.setActiveDocument(entity)
                                                    val existingProj = project
                                                    if (existingProj != null) {
                                                        val rep = container.audioEngine.inspectAudio(saved).getOrNull()
                                                        val peaks = container.audioEngine.extractWaveformPeaks(saved, 40).getOrDefault(emptyList())
                                                        pushProject(
                                                            container.audioMultitrackEngine.addClipToTrack(
                                                                project = existingProj,
                                                                trackId = existingProj.selectedTrackId,
                                                                sourceFilePath = saved.absolutePath,
                                                                displayName = entity.name,
                                                                durationMs = (rep?.durationMs ?: (recordingSeconds * 1000L)).coerceAtLeast(500L),
                                                                waveformPeaks = peaks
                                                            )
                                                        )
                                                    } else {
                                                        selectedDoc = entity
                                                    }
                                                    lastSavedFile = saved
                                                    lastSavedSummary = "Saved local recording (${PdfValidationAndIo.formatBytes(saved.length())}) and added to timeline."
                                                    activeTab = AudioStudioTab.MULTITRACK
                                                }
                                            }
                                        }.onFailure {
                                            isRecording = false
                                            isRecordingPaused = false
                                            Toast.makeText(context, it.message ?: "Stop failed", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            ) {
                                Icon(if (isRecording) Icons.Outlined.Stop else Icons.Outlined.FiberManualRecord, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (isRecording) "Stop & Save" else "Start Recording")
                            }
                        }
                    }
                }
            } else {
                // Preserved Offline Dictation tab
                StudioTonalPanel {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = semantic.warningContainer,
                        border = BorderStroke(1.dp, semantic.warning.copy(alpha = 0.35f))
                    ) {
                        Text(
                            "Uses Android's built-in SpeechRecognizer with EXTRA_PREFER_OFFLINE=true. Availability depends on your device's installed offline speech pack.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    OutlinedTextField(
                        value = dictatedText,
                        onValueChange = { dictatedText = it },
                        label = { Text("Transcribed / Dictated Text") },
                        minLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (!hasMicPermission) {
                                    micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    return@Button
                                }
                                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                                    Toast.makeText(context, "Speech recognition service is not installed on this device.", Toast.LENGTH_LONG).show()
                                    return@Button
                                }
                                if (isDictating) {
                                    speechRecognizer?.stopListening()
                                    isDictating = false
                                } else {
                                    val sr = speechRecognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { speechRecognizer = it }
                                    sr.setRecognitionListener(object : RecognitionListener {
                                        override fun onReadyForSpeech(params: Bundle?) { isDictating = true }
                                        override fun onBeginningOfSpeech() {}
                                        override fun onRmsChanged(rmsdB: Float) {}
                                        override fun onBufferReceived(buffer: ByteArray?) {}
                                        override fun onEndOfSpeech() { isDictating = false }
                                        override fun onError(error: Int) {
                                            isDictating = false
                                            Toast.makeText(context, "Dictation stopped (code $error). Check device offline speech pack.", Toast.LENGTH_SHORT).show()
                                        }
                                        override fun onResults(results: Bundle?) {
                                            isDictating = false
                                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                            val spoken = matches?.firstOrNull().orEmpty()
                                            if (spoken.isNotBlank()) {
                                                dictatedText = if (dictatedText.isBlank()) spoken else "$dictatedText $spoken"
                                            }
                                        }
                                        override fun onPartialResults(partialResults: Bundle?) {}
                                        override fun onEvent(eventType: Int, params: Bundle?) {}
                                    })
                                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                                    }
                                    sr.startListening(intent)
                                }
                            }
                        ) {
                            Icon(if (isDictating) Icons.Outlined.Stop else Icons.Outlined.RecordVoiceOver, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isDictating) "Listening…" else "Dictate")
                        }
                        FilledTonalButton(
                            enabled = dictatedText.isNotBlank(),
                            onClick = {
                                scope.launch {
                                    val staged = container.sessionManager.createStagedFile("Dictation", "txt")
                                    staged.writeText(dictatedText, Charsets.UTF_8)
                                    val validation = container.outputValidator.validateOutput(staged)
                                    pendingReview = StagedOutputResult(
                                        toolId = "AUDIO_DICTATE",
                                        toolTitle = "Speech Dictation",
                                        summary = "Transcript (${dictatedText.split(Regex("\\s+")).count { it.isNotBlank() }} words)",
                                        stagedFiles = listOf(staged),
                                        primaryFile = staged,
                                        suggestedBaseName = "Dictation",
                                        extension = "txt",
                                        mimeType = "text/plain",
                                        destinationKind = OutputDestinationKind.DOCUMENTS,
                                        validation = validation
                                    )
                                }
                            }
                        ) { Text("Review .txt") }
                    }
                }
            }

            lastSavedFile?.let { file ->
                ToolResultActionCard(
                    title = "Saved Audio Output",
                    summary = lastSavedSummary,
                    outputFile = file,
                    workspaceRepo = container.workspaceRepo
                )
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showHistoryDialog && sessionId != null) {
        AlertDialog(
            onDismissRequest = { showHistoryDialog = false },
            title = { Text("Audio Mix Version History") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (versionSnapshots.isEmpty()) {
                        Text("Edits are autosaved locally. Create a checkpoint to snapshot this multi-track mix.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        versionSnapshots.take(8).forEach { snap ->
                            OutlinedCard(
                                onClick = {
                                    runCatching { audioProjectJson.decodeFromString<AudioTimelineProject>(snap.payloadJson) }
                                        .onSuccess {
                                            pushProject(it)
                                            showHistoryDialog = false
                                        }
                                }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(snap.label, style = MaterialTheme.typography.titleSmall)
                                    Text("Tap to restore", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                label = "Mix Snapshot (${cur.tracks.size} tracks)",
                                summary = "${cur.tracks.size} track(s), ${cur.tracks.sumOf { it.clips.size }} clip(s)",
                                payloadJson = audioProjectJson.encodeToString(cur)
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
