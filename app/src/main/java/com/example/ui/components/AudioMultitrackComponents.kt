package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.AudioMultitrackEngine
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.MonoLabelStyle
import kotlin.math.roundToLong

@Composable
fun AudioMultitrackTimeline(
    project: AudioTimelineProject,
    playheadMs: Long,
    zoomDpPerSec: Float,
    onSeek: (Long) -> Unit,
    onZoomChange: (Float) -> Unit,
    onSelectTrack: (String) -> Unit,
    onSelectClip: (String, String) -> Unit,
    onToggleMute: (String) -> Unit,
    onToggleSolo: (String) -> Unit,
    onAddTrack: () -> Unit,
    onRemoveTrack: (String) -> Unit,
    onSplitSelectedAtPlayhead: () -> Unit,
    modifier: Modifier = Modifier
) {
    val totalMs = project.totalDurationMs.coerceAtLeast(1000L)
    val totalSec = (totalMs / 1000f).coerceAtLeast(1f)
    val laneWidthDp = (totalSec * zoomDpPerSec).coerceIn(280f, 3400f).dp
    val hScroll = rememberScrollState()
    val primaryColor = MaterialTheme.colorScheme.primary
    val mutedColor = MaterialTheme.colorScheme.outline

    StudioTonalPanel(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "${formatDurationShort(playheadMs)} / ${formatDurationShort(totalMs)}",
                style = MonoLabelStyle,
                color = MaterialTheme.colorScheme.primary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { onZoomChange((zoomDpPerSec * 0.75f).coerceIn(20f, 160f)) },
                    modifier = Modifier.size(34.dp)
                ) { Icon(Icons.Outlined.ZoomOut, contentDescription = "Zoom out audio timeline", modifier = Modifier.size(18.dp)) }
                IconButton(
                    onClick = { onZoomChange((zoomDpPerSec * 1.3f).coerceIn(20f, 160f)) },
                    modifier = Modifier.size(34.dp)
                ) { Icon(Icons.Outlined.ZoomIn, contentDescription = "Zoom in audio timeline", modifier = Modifier.size(18.dp)) }
                FilledTonalButton(
                    onClick = onSplitSelectedAtPlayhead,
                    enabled = project.selectedClipId != null,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp).testTag("audio_timeline_split_btn")
                ) {
                    Icon(Icons.Outlined.ContentCut, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Split", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        Slider(
            value = playheadMs.toFloat().coerceIn(0f, totalMs.toFloat()),
            onValueChange = { onSeek(it.roundToLong()) },
            valueRange = 0f..totalMs.toFloat(),
            modifier = Modifier.fillMaxWidth().testTag("audio_playhead_slider")
        )

        Box(modifier = Modifier.fillMaxWidth().horizontalScroll(hScroll)) {
            val playheadFraction = (playheadMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
            Column(
                modifier = Modifier.width(laneWidthDp + 116.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                project.tracks.forEach { track ->
                    val isSelectedTrack = track.id == project.selectedTrackId
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Track Header (Name + Mute / Solo / Delete)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelectedTrack) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                1.dp,
                                if (isSelectedTrack) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .width(110.dp)
                                .height(64.dp)
                                .padding(end = 6.dp)
                                .clickable { onSelectTrack(track.id) }
                        ) {
                            Column(
                                modifier = Modifier.padding(6.dp),
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        track.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (project.tracks.size > 1) {
                                        Icon(
                                            Icons.Outlined.Close,
                                            contentDescription = "Remove track",
                                            modifier = Modifier.size(14.dp).clickable { onRemoveTrack(track.id) }
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (track.muted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.surfaceContainerHighest,
                                        modifier = Modifier.clickable { onToggleMute(track.id) }.testTag("track_mute_${track.id}")
                                    ) {
                                        Text(
                                            "M",
                                            style = MonoLabelStyle,
                                            color = if (track.muted) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (track.solo) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.surfaceContainerHighest,
                                        modifier = Modifier.clickable { onToggleSolo(track.id) }.testTag("track_solo_${track.id}")
                                    ) {
                                        Text(
                                            "S",
                                            style = MonoLabelStyle,
                                            color = if (track.solo) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Text(
                                        "${(track.volume * 100).toInt()}%",
                                        style = MonoLabelStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        // Track Waveform Clip Lane
                        Box(
                            modifier = Modifier
                                .width(laneWidthDp)
                                .height(64.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        ) {
                            track.clips.forEach { clip ->
                                val startDp = (clip.timelineStartMs / 1000f * zoomDpPerSec).coerceAtLeast(0f).dp
                                val widthDp = (clip.trimmedDurationMs / 1000f * zoomDpPerSec).coerceAtLeast(52f).dp
                                val selected = project.selectedClipId == clip.id
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                                    border = BorderStroke(
                                        if (selected) 2.dp else 1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                    ),
                                    modifier = Modifier
                                        .offset(x = startDp)
                                        .width(widthDp)
                                        .fillMaxHeight()
                                        .padding(2.dp)
                                        .clickable { onSelectClip(track.id, clip.id) }
                                        .testTag("audio_clip_${clip.id}")
                                ) {
                                    Box(modifier = Modifier.fillMaxSize().padding(4.dp)) {
                                        val waveColor = if (track.muted) mutedColor else primaryColor
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            val peaks = if (clip.waveformPeaks.isEmpty()) List(24) { 0.25f } else clip.waveformPeaks
                                            val step = size.width / peaks.size.coerceAtLeast(1)
                                            val barW = (step * 0.65f).coerceAtLeast(1.5f)
                                            peaks.forEachIndexed { idx, amp ->
                                                val h = (amp * size.height * 0.85f).coerceAtLeast(4f)
                                                drawRoundRect(
                                                    color = waveColor.copy(alpha = 0.65f),
                                                    topLeft = Offset(idx * step, (size.height - h) / 2f),
                                                    size = Size(barW, h),
                                                    cornerRadius = CornerRadius(2f, 2f)
                                                )
                                            }
                                        }
                                        Text(
                                            clip.displayName,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.align(Alignment.TopStart)
                                        )
                                    }
                                }
                            }
                            // Playhead vertical line
                            Box(
                                modifier = Modifier
                                    .offset(x = laneWidthDp * playheadFraction)
                                    .width(2.dp)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.error)
                            )
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onAddTrack,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("audio_add_track_btn")
            ) {
                Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add Track (${project.tracks.size})", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
fun AudioClipAndTrackInspector(
    project: AudioTimelineProject,
    playheadMs: Long,
    engine: AudioMultitrackEngine,
    workspaceAudios: List<WorkspaceDocumentEntity>,
    onImportAudioIntoSelectedTrack: (WorkspaceDocumentEntity) -> Unit,
    onProjectChange: (AudioTimelineProject) -> Unit
) {
    val selectedTrack = project.selectedTrack
    val selectedClip = project.selectedClip

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Import Clip into ${selectedTrack?.name ?: "Track"}", style = MaterialTheme.typography.titleSmall)
        if (workspaceAudios.isEmpty()) {
            Text("Record or import audio files in your library to layer multiple tracks.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(workspaceAudios, key = { it.id }) { doc ->
                    AssistChip(
                        onClick = { onImportAudioIntoSelectedTrack(doc) },
                        leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(16.dp)) },
                        label = { Text(doc.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }

        if (selectedTrack != null) {
            HorizontalDivider()
            Text("Track Mixer: ${selectedTrack.name}", style = MaterialTheme.typography.titleSmall)
            ImageLabeledSlider(
                label = "Track Volume",
                value = selectedTrack.volume,
                range = 0f..1.5f,
                valueLabel = "${(selectedTrack.volume * 100).toInt()}%",
                onValueChange = { v ->
                    onProjectChange(engine.updateTrack(project, selectedTrack.id) { it.copy(volume = v) })
                }
            )
            ImageLabeledSlider(
                label = "Stereo Pan",
                value = selectedTrack.pan,
                range = -1f..1f,
                valueLabel = when {
                    selectedTrack.pan < -0.08f -> "L ${(-selectedTrack.pan * 100).toInt()}%"
                    selectedTrack.pan > 0.08f -> "R ${(selectedTrack.pan * 100).toInt()}%"
                    else -> "Center"
                },
                onValueChange = { p ->
                    onProjectChange(engine.updateTrack(project, selectedTrack.id) { it.copy(pan = p) })
                }
            )
            // 2.5 Volume/Pan Automation Envelope Keyframes
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Automation Keyframes (${selectedTrack.automationPoints.size})",
                    style = MaterialTheme.typography.labelLarge
                )
                if (selectedTrack.automationPoints.isNotEmpty()) {
                    TextButton(
                        onClick = { onProjectChange(engine.clearTrackAutomation(project, selectedTrack.id)) },
                        modifier = Modifier.testTag("audio_clear_automation_btn")
                    ) { Text("Clear") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    onClick = {
                        onProjectChange(
                            engine.addAutomationPoint(
                                project = project,
                                trackId = selectedTrack.id,
                                timeMs = playheadMs,
                                volumeMultiplier = selectedTrack.volume.coerceIn(0f, 2f),
                                panOffset = 0f
                            )
                        )
                    },
                    modifier = Modifier.weight(1f).testTag("audio_add_keyframe_btn")
                ) { Text("Key @ ${formatDurationShort(playheadMs)}") }
                OutlinedButton(
                    onClick = {
                        onProjectChange(
                            engine.addAutomationPoint(
                                project = project,
                                trackId = selectedTrack.id,
                                timeMs = playheadMs,
                                volumeMultiplier = 0.25f,
                                panOffset = 0f
                            )
                        )
                    },
                    modifier = Modifier.testTag("audio_duck_keyframe_btn")
                ) { Text("Duck 25%") }
            }
        }

        if (selectedClip != null) {
            HorizontalDivider()
            Text("Selected Clip: ${selectedClip.displayName}", style = MaterialTheme.typography.titleSmall)
            Text(
                "Source Trim: ${formatDurationShort(selectedClip.sourceStartMs)} → ${formatDurationShort(selectedClip.sourceEndMs)}",
                style = MonoLabelStyle,
                color = MaterialTheme.colorScheme.primary
            )
            val maxDur = selectedClip.sourceDurationMs.coerceAtLeast(300L).toFloat()
            ImageLabeledSlider(
                label = "Trim In",
                value = selectedClip.sourceStartMs.toFloat().coerceIn(0f, maxDur),
                range = 0f..maxDur,
                valueLabel = formatDurationShort(selectedClip.sourceStartMs),
                onValueChange = { s ->
                    onProjectChange(engine.trimClip(project, selectedClip.id, s.roundToLong(), selectedClip.sourceEndMs))
                }
            )
            ImageLabeledSlider(
                label = "Trim Out",
                value = selectedClip.sourceEndMs.toFloat().coerceIn(0f, maxDur),
                range = 0f..maxDur,
                valueLabel = formatDurationShort(selectedClip.sourceEndMs),
                onValueChange = { e ->
                    onProjectChange(engine.trimClip(project, selectedClip.id, selectedClip.sourceStartMs, e.roundToLong()))
                }
            )
            ImageLabeledSlider(
                label = "Timeline Start Position",
                value = selectedClip.timelineStartMs.toFloat(),
                range = 0f..(project.totalDurationMs + 5000L).toFloat(),
                valueLabel = formatDurationShort(selectedClip.timelineStartMs),
                onValueChange = { pos ->
                    onProjectChange(engine.moveClip(project, selectedClip.id, pos.roundToLong()))
                }
            )
            ImageLabeledSlider(
                label = "Clip Gain",
                value = selectedClip.gainDb,
                range = -12f..12f,
                valueLabel = "%+.1f dB".format(selectedClip.gainDb),
                onValueChange = { db ->
                    onProjectChange(engine.updateClip(project, selectedClip.id) { it.copy(gainDb = db) })
                }
            )
            ImageLabeledSlider(
                label = "Fade In",
                value = selectedClip.fadeInMs.toFloat(),
                range = 0f..3000f,
                valueLabel = "${selectedClip.fadeInMs} ms",
                onValueChange = { ms ->
                    onProjectChange(engine.updateClip(project, selectedClip.id) { it.copy(fadeInMs = ms.roundToLong()) })
                }
            )
            ImageLabeledSlider(
                label = "Fade Out",
                value = selectedClip.fadeOutMs.toFloat(),
                range = 0f..3000f,
                valueLabel = "${selectedClip.fadeOutMs} ms",
                onValueChange = { ms ->
                    onProjectChange(engine.updateClip(project, selectedClip.id) { it.copy(fadeOutMs = ms.roundToLong()) })
                }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { onProjectChange(engine.splitClipAt(project, selectedClip.id, playheadMs)) },
                    modifier = Modifier.weight(1f)
                ) { Text("Split @ Playhead") }
                OutlinedButton(
                    onClick = { onProjectChange(engine.deleteClip(project, selectedClip.id)) },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Icon(Icons.Outlined.Delete, contentDescription = "Delete clip", modifier = Modifier.size(18.dp)) }
            }
        }
    }
}

@Composable
fun AudioTrackEffectsInspector(
    project: AudioTimelineProject,
    engine: AudioMultitrackEngine,
    onProjectChange: (AudioTimelineProject) -> Unit
) {
    val track = project.selectedTrack ?: return
    val fx = track.effects

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("DSP Chain: ${track.name}", style = MaterialTheme.typography.titleSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                AssistChip(
                    onClick = {
                        onProjectChange(
                            engine.updateTrackEffects(project, track.id) {
                                AudioTrackEffects(
                                    highPassHz = 80f,
                                    noiseGateThreshold = 0.025f,
                                    eqLowDb = -2.5f,
                                    eqMidDb = 2.5f,
                                    eqHighDb = 3.0f,
                                    compressorThresholdDb = -16f,
                                    compressorRatio = 3.5f,
                                    normalize = true
                                )
                            }
                        )
                    },
                    label = { Text("Voice Clarity") }
                )
            }
            item {
                AssistChip(
                    onClick = {
                        onProjectChange(
                            engine.updateTrackEffects(project, track.id) {
                                AudioTrackEffects(eqLowDb = 3.5f, eqMidDb = 1.0f, eqHighDb = -1.0f, compressorThresholdDb = -14f, compressorRatio = 2.5f, reverbMix = 0.14f)
                            }
                        )
                    },
                    label = { Text("Warm Podcast") }
                )
            }
            item {
                AssistChip(
                    onClick = { onProjectChange(engine.updateTrackEffects(project, track.id) { AudioTrackEffects() }) },
                    label = { Text("Reset FX") }
                )
            }
        }

        ImageLabeledSlider("Track Gain", fx.gainDb, -12f..15f, "%+.1f dB".format(fx.gainDb)) { v ->
            onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(gainDb = v) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = fx.normalize,
                onCheckedChange = { n -> onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(normalize = n) }) }
            )
            Text("Normalize Track Peak", style = MaterialTheme.typography.bodyMedium)
        }
        ImageLabeledSlider("Noise Reduction Gate", fx.noiseGateThreshold, 0f..0.15f, "${(fx.noiseGateThreshold * 100).toInt()}%") { v ->
            onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(noiseGateThreshold = v) })
        }
        Text("High-Pass Rumble Filter", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0f to "Off", 80f to "80 Hz", 120f to "120 Hz").forEach { (hz, label) ->
                FilterChip(
                    selected = kotlin.math.abs(fx.highPassHz - hz) < 1f,
                    onClick = { onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(highPassHz = hz) }) },
                    label = { Text(label) },
                    modifier = Modifier.testTag("audio_hpf_${hz.toInt()}")
                )
            }
        }

        HorizontalDivider()
        Text("3-Band Equalizer", style = MaterialTheme.typography.labelLarge)
        ImageLabeledSlider("Low Shelf (200 Hz)", fx.eqLowDb, -12f..12f, "%+.1f dB".format(fx.eqLowDb)) { v ->
            onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(eqLowDb = v) })
        }
        ImageLabeledSlider("Mid Peak (1 kHz)", fx.eqMidDb, -12f..12f, "%+.1f dB".format(fx.eqMidDb)) { v ->
            onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(eqMidDb = v) })
        }
        ImageLabeledSlider("High Shelf (4 kHz)", fx.eqHighDb, -12f..12f, "%+.1f dB".format(fx.eqHighDb)) { v ->
            onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(eqHighDb = v) })
        }

        HorizontalDivider()
        Text("Dynamics & Space", style = MaterialTheme.typography.labelLarge)
        ImageLabeledSlider(
            label = "Compressor Threshold",
            value = fx.compressorThresholdDb,
            range = -30f..0f,
            valueLabel = if (fx.compressorThresholdDb > -0.5f) "Off" else "%.0f dB".format(fx.compressorThresholdDb)
        ) { v ->
            onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(compressorThresholdDb = v) })
        }
        ImageLabeledSlider(
            label = "Compressor Ratio",
            value = fx.compressorRatio,
            range = 1.5f..8.0f,
            valueLabel = "%.1f:1".format(fx.compressorRatio)
        ) { v ->
            onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(compressorRatio = v) })
        }
        ImageLabeledSlider(
            label = "Reverb Mix",
            value = fx.reverbMix,
            range = 0f..0.6f,
            valueLabel = "${(fx.reverbMix * 100).toInt()}%"
        ) { v ->
            onProjectChange(engine.updateTrackEffects(project, track.id) { it.copy(reverbMix = v) })
        }
    }
}

@Composable
fun AudioMixExportInspector(
    project: AudioTimelineProject,
    busy: Boolean,
    exportProgress: Float,
    exportStatus: String,
    lastPeakDbFs: Float?,
    lastClippedSamples: Int,
    onProjectChange: (AudioTimelineProject) -> Unit,
    onExport: () -> Unit,
    onCancelExport: () -> Unit
) {
    val semantic = LocalStudioSemanticColors.current
    val settings = project.exportSettings

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Quick Export Presets", style = MaterialTheme.typography.titleSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(AudioExportPreset.entries) { preset ->
                AssistChip(
                    onClick = {
                        onProjectChange(
                            project.copy(
                                exportSettings = settings.copy(
                                    format = preset.format,
                                    sampleRate = preset.sampleRate,
                                    channels = preset.channels,
                                    masterNormalize = preset.normalize
                                )
                            )
                        )
                    },
                    label = { Text(preset.label) },
                    modifier = Modifier.testTag("audio_preset_${preset.name.lowercase()}")
                )
            }
        }

        Text("Master Output Format", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AudioExportFormat.entries.forEach { fmt ->
                FilterChip(
                    selected = settings.format == fmt,
                    onClick = { onProjectChange(project.copy(exportSettings = settings.copy(format = fmt))) },
                    label = { Text(fmt.label) }
                )
            }
        }

        Text("Sample Rate", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(22050, 44100, 48000).forEach { sr ->
                FilterChip(
                    selected = settings.sampleRate == sr,
                    onClick = { onProjectChange(project.copy(exportSettings = settings.copy(sampleRate = sr))) },
                    label = { Text("${sr / 1000f} kHz") }
                )
            }
        }

        Text("Channel Configuration", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = settings.channels == 1,
                onClick = { onProjectChange(project.copy(exportSettings = settings.copy(channels = 1))) },
                label = { Text("Mono") }
            )
            FilterChip(
                selected = settings.channels == 2,
                onClick = { onProjectChange(project.copy(exportSettings = settings.copy(channels = 2))) },
                label = { Text("Stereo") }
            )
        }

        ImageLabeledSlider(
            label = "Master Bus Gain",
            value = settings.masterGainDb,
            range = -12f..12f,
            valueLabel = "%+.1f dB".format(settings.masterGainDb)
        ) { db ->
            onProjectChange(project.copy(exportSettings = settings.copy(masterGainDb = db)))
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = settings.masterNormalize,
                onCheckedChange = { n -> onProjectChange(project.copy(exportSettings = settings.copy(masterNormalize = n))) }
            )
            Text("Master Peak Normalize (-0.5 dBFS)", style = MaterialTheme.typography.bodyMedium)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = settings.masterLimiterEnabled,
                onCheckedChange = { lim -> onProjectChange(project.copy(exportSettings = settings.copy(masterLimiterEnabled = lim))) },
                modifier = Modifier.testTag("audio_master_limiter_toggle")
            )
            Text("Brickwall Peak Limiter (${"%.1f".format(settings.masterLimiterCeilingDb)} dBFS)", style = MaterialTheme.typography.bodyMedium)
        }

        if (lastPeakDbFs != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (lastClippedSamples > 0) semantic.warningContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, if (lastClippedSamples > 0) semantic.warning else MaterialTheme.colorScheme.outlineVariant)
            ) {
                Text(
                    if (lastClippedSamples > 0) "Clipping Warning: Peak %.1f dBFS · %d clipped samples. Enable Master Normalize or reduce gain.".format(lastPeakDbFs, lastClippedSamples)
                    else "Last Mix Headroom: Peak %.1f dBFS · Clean (0 clipped samples)".format(lastPeakDbFs),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (busy) {
            LinearProgressIndicator(progress = { exportProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text(exportStatus.ifBlank { "Mixing audio tracks…" }, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = onCancelExport,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Cancel Export") }
        } else {
            Button(
                onClick = onExport,
                modifier = Modifier.fillMaxWidth().testTag("audio_mix_export_btn")
            ) {
                Icon(Icons.Outlined.GraphicEq, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Mix & Review ${settings.format.extension.uppercase()}")
            }
        }
    }
}
