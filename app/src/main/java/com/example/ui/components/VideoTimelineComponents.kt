package com.example.ui.components

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.WorkspaceDocumentEntity
import com.example.domain.model.*
import com.example.engine.PdfValidationAndIo
import com.example.engine.VideoTimelineEngine
import com.example.ui.theme.LocalStudioSemanticColors
import com.example.ui.theme.MonoLabelStyle
import kotlin.math.roundToLong

@Composable
fun VideoMultiTrackTimeline(
    project: VideoTimelineProject,
    playheadMs: Long,
    zoomDpPerSec: Float,
    onSeek: (Long) -> Unit,
    onZoomChange: (Float) -> Unit,
    onSelectClip: (String) -> Unit,
    onSelectOverlay: (String) -> Unit,
    onToggleVideoTrackVisibility: (String) -> Unit,
    onToggleVideoTrackMute: (String) -> Unit,
    onToggleAudioTrackMute: (String) -> Unit,
    onToggleOverlayTrackVisibility: (String) -> Unit,
    onSplitSelectedAtPlayhead: () -> Unit,
    onAddVideoTrack: () -> Unit,
    onAddAudioTrack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val totalMs = project.totalDurationMs.coerceAtLeast(1000L)
    val totalSec = (totalMs / 1000f).coerceAtLeast(1f)
    val timelineWidthDp = (totalSec * zoomDpPerSec).coerceIn(280f, 3200f).dp
    val hScroll = rememberScrollState()

    StudioTonalPanel(modifier = modifier) {
        // Timeline Toolbar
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
                    onClick = { onZoomChange((zoomDpPerSec * 0.75f).coerceIn(18f, 140f)) },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Outlined.ZoomOut, contentDescription = "Zoom out timeline", modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = { onZoomChange((zoomDpPerSec * 1.3f).coerceIn(18f, 140f)) },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Outlined.ZoomIn, contentDescription = "Zoom in timeline", modifier = Modifier.size(18.dp))
                }
                FilledTonalButton(
                    onClick = onSplitSelectedAtPlayhead,
                    enabled = project.selectedClipId != null,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp).testTag("video_timeline_split_btn")
                ) {
                    Icon(Icons.Outlined.ContentCut, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Split", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // Playhead Scrubber
        Slider(
            value = playheadMs.toFloat().coerceIn(0f, totalMs.toFloat()),
            onValueChange = { onSeek(it.roundToLong()) },
            valueRange = 0f..totalMs.toFloat(),
            modifier = Modifier.fillMaxWidth().testTag("video_playhead_slider")
        )

        // Scrollable Multi-Track Lane Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(hScroll)
        ) {
            val playheadFraction = (playheadMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
            Column(
                modifier = Modifier.width(timelineWidthDp + 96.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Video Tracks
                project.videoTracks.forEach { track ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            modifier = Modifier.width(92.dp).padding(end = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(track.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                IconButton(onClick = { onToggleVideoTrackVisibility(track.id) }, modifier = Modifier.size(28.dp)) {
                                    Icon(
                                        if (track.visible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                                        contentDescription = "Toggle track visibility",
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                                IconButton(onClick = { onToggleVideoTrackMute(track.id) }, modifier = Modifier.size(28.dp)) {
                                    Icon(
                                        if (track.muted) Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp,
                                        contentDescription = "Toggle track mute",
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .width(timelineWidthDp)
                                .height(46.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        ) {
                            track.clips.forEach { clip ->
                                val startDp = (clip.timelineStartMs / 1000f * zoomDpPerSec).coerceAtLeast(0f).dp
                                val widthDp = (clip.trimmedDurationMs / 1000f * zoomDpPerSec).coerceAtLeast(44f).dp
                                val selected = project.selectedClipId == clip.id
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                                    border = BorderStroke(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                    ),
                                    modifier = Modifier
                                        .offset(x = startDp)
                                        .width(widthDp)
                                        .fillMaxHeight()
                                        .padding(2.dp)
                                        .clickable { onSelectClip(clip.id) }
                                        .testTag("video_clip_${clip.id}")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            clip.displayName,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            formatDurationShort(clip.trimmedDurationMs),
                                            style = MonoLabelStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                            // Playhead vertical line
                            Box(
                                modifier = Modifier
                                    .offset(x = timelineWidthDp * playheadFraction)
                                    .width(2.dp)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.error)
                            )
                        }
                    }
                }

                // Overlay Tracks
                project.overlayTracks.forEach { track ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier.width(92.dp).padding(end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(track.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, modifier = Modifier.weight(1f))
                            IconButton(onClick = { onToggleOverlayTrackVisibility(track.id) }, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    if (track.visible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                                    contentDescription = "Toggle overlays visibility",
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .width(timelineWidthDp)
                                .height(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        ) {
                            track.items.forEach { item ->
                                val startDp = (item.startMs / 1000f * zoomDpPerSec).coerceAtLeast(0f).dp
                                val widthDp = (((item.endMs - item.startMs).coerceAtLeast(500L)) / 1000f * zoomDpPerSec).coerceAtLeast(48f).dp
                                val selected = project.selectedOverlayId == item.id
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (selected) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
                                    border = BorderStroke(if (selected) 2.dp else 1.dp, MaterialTheme.colorScheme.tertiary),
                                    modifier = Modifier
                                        .offset(x = startDp)
                                        .width(widthDp)
                                        .fillMaxHeight()
                                        .padding(2.dp)
                                        .clickable { onSelectOverlay(item.id) }
                                ) {
                                    Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.padding(horizontal = 6.dp)) {
                                        Text(
                                            item.text,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .offset(x = timelineWidthDp * playheadFraction)
                                    .width(2.dp)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.error)
                            )
                        }
                    }
                }

                // Audio Tracks
                project.audioTracks.forEach { track ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier.width(92.dp).padding(end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(track.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, modifier = Modifier.weight(1f))
                            IconButton(onClick = { onToggleAudioTrackMute(track.id) }, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    if (track.muted) Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp,
                                    contentDescription = "Toggle audio track mute",
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .width(timelineWidthDp)
                                .height(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        ) {
                            track.clips.forEach { clip ->
                                val startDp = (clip.timelineStartMs / 1000f * zoomDpPerSec).coerceAtLeast(0f).dp
                                val widthDp = (clip.trimmedDurationMs / 1000f * zoomDpPerSec).coerceAtLeast(48f).dp
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .offset(x = startDp)
                                        .width(widthDp)
                                        .fillMaxHeight()
                                        .padding(2.dp)
                                ) {
                                    Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.padding(horizontal = 6.dp)) {
                                        Text(
                                            clip.displayName,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .offset(x = timelineWidthDp * playheadFraction)
                                    .width(2.dp)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.error)
                            )
                        }
                    }
                }
            }
        }

        // Track Addition Row
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onAddVideoTrack, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Video Track", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(onClick = onAddAudioTrack, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Icon(Icons.Outlined.LibraryMusic, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Audio Track", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
fun VideoClipInspectorPanel(
    project: VideoTimelineProject,
    playheadMs: Long,
    timelineEngine: VideoTimelineEngine,
    workspaceVideos: List<WorkspaceDocumentEntity>,
    onAppendVideoDoc: (WorkspaceDocumentEntity) -> Unit,
    onProjectChange: (VideoTimelineProject) -> Unit
) {
    val selectedClip = project.videoTracks.flatMap { it.clips }.firstOrNull { it.id == project.selectedClipId }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Append Video Clip to Timeline", style = MaterialTheme.typography.titleSmall)
        if (workspaceVideos.isEmpty()) {
            Text("Import additional MP4 clips in your library to assemble multi-clip timelines.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(workspaceVideos, key = { it.id }) { doc ->
                    AssistChip(
                        onClick = { onAppendVideoDoc(doc) },
                        leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(16.dp)) },
                        label = { Text(doc.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }

        HorizontalDivider()

        if (selectedClip == null) {
            Text("Tap any clip on the timeline to trim, split, transform, reorder, or delete it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return
        }

        Text("Selected Clip: ${selectedClip.displayName}", style = MaterialTheme.typography.titleSmall)
        Text(
            "Source Trim: ${formatDurationShort(selectedClip.sourceStartMs)} → ${formatDurationShort(selectedClip.sourceEndMs)} (${formatDurationShort(selectedClip.trimmedDurationMs)})",
            style = MonoLabelStyle,
            color = MaterialTheme.colorScheme.primary
        )

        val maxDur = selectedClip.sourceDurationMs.coerceAtLeast(500L).toFloat()
        Text("Trim In", style = MaterialTheme.typography.labelSmall)
        Slider(
            value = selectedClip.sourceStartMs.toFloat().coerceIn(0f, maxDur),
            onValueChange = { v ->
                onProjectChange(timelineEngine.trimVideoClip(project, selectedClip.id, v.roundToLong(), selectedClip.sourceEndMs))
            },
            valueRange = 0f..maxDur
        )
        Text("Trim Out", style = MaterialTheme.typography.labelSmall)
        Slider(
            value = selectedClip.sourceEndMs.toFloat().coerceIn(0f, maxDur),
            onValueChange = { v ->
                onProjectChange(timelineEngine.trimVideoClip(project, selectedClip.id, selectedClip.sourceStartMs, v.roundToLong()))
            },
            valueRange = 0f..maxDur
        )

        Text("Timeline Start (Snaps to Playhead & Clip Edges): ${formatDurationShort(selectedClip.timelineStartMs)}", style = MaterialTheme.typography.labelSmall)
        Slider(
            value = selectedClip.timelineStartMs.toFloat(),
            onValueChange = { v ->
                val snapped = timelineEngine.snapTimeToTimeline(
                    project = project,
                    rawMs = v.roundToLong(),
                    playheadMs = playheadMs,
                    excludeClipId = selectedClip.id
                )
                onProjectChange(timelineEngine.moveVideoClip(project, selectedClip.id, snapped))
            },
            valueRange = 0f..(project.totalDurationMs + 5000L).toFloat()
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = { onProjectChange(timelineEngine.splitVideoClipAt(project, selectedClip.id, playheadMs)) },
                modifier = Modifier.weight(1f)
            ) { Text("Split @ Playhead") }
            OutlinedButton(
                onClick = { onProjectChange(timelineEngine.reorderVideoClip(project, selectedClip.id, moveEarlier = true)) }
            ) { Icon(Icons.Outlined.ArrowBack, contentDescription = "Move clip earlier", modifier = Modifier.size(16.dp)) }
            OutlinedButton(
                onClick = { onProjectChange(timelineEngine.reorderVideoClip(project, selectedClip.id, moveEarlier = false)) }
            ) { Icon(Icons.Outlined.ArrowForward, contentDescription = "Move clip later", modifier = Modifier.size(16.dp)) }
        }

        HorizontalDivider()
        Text("Transform, Crop & Transition", style = MaterialTheme.typography.titleSmall)

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0, 90, 180, 270).forEach { deg ->
                FilterChip(
                    selected = selectedClip.rotationDeg == deg,
                    onClick = { onProjectChange(timelineEngine.updateVideoClip(project, selectedClip.id) { it.copy(rotationDeg = deg) }) },
                    label = { Text("${deg}°") }
                )
            }
        }

        ImageLabeledSlider(
            label = "Crop Zoom Inset",
            value = selectedClip.cropInsetRatio,
            range = 0f..0.35f,
            valueLabel = "${(selectedClip.cropInsetRatio * 100).toInt()}%",
            onValueChange = { v ->
                onProjectChange(timelineEngine.updateVideoClip(project, selectedClip.id) { it.copy(cropInsetRatio = v) })
            }
        )
        ImageLabeledSlider(
            label = "Scale",
            value = selectedClip.scale,
            range = 0.5f..2.0f,
            valueLabel = "%.2fx".format(selectedClip.scale),
            onValueChange = { v ->
                onProjectChange(timelineEngine.updateVideoClip(project, selectedClip.id) { it.copy(scale = v) })
            }
        )

        ImageLabeledSlider(
            label = "Clip Opacity",
            value = selectedClip.opacity,
            range = 0.05f..1f,
            valueLabel = "${(selectedClip.opacity * 100).toInt()}%",
            onValueChange = { v ->
                onProjectChange(timelineEngine.updateVideoClip(project, selectedClip.id) { it.copy(opacity = v) })
            }
        )
        Text("Playback Speed", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)) { spd ->
                FilterChip(
                    selected = kotlin.math.abs(selectedClip.playbackSpeed - spd) < 0.01f,
                    onClick = { onProjectChange(timelineEngine.updateVideoClip(project, selectedClip.id) { it.copy(playbackSpeed = spd) }) },
                    label = { Text("${spd}x") }
                )
            }
        }
        Text("Color Grade (Preview & Composited Export)", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(VideoColorFilter.entries) { filter ->
                FilterChip(
                    selected = selectedClip.colorFilter == filter,
                    onClick = { onProjectChange(timelineEngine.updateVideoClip(project, selectedClip.id) { it.copy(colorFilter = filter) }) },
                    label = { Text(filter.label) },
                    modifier = Modifier.testTag("video_color_filter_${filter.name.lowercase()}")
                )
            }
        }

        val parentTrack = project.videoTracks.firstOrNull { t -> t.clips.any { it.id == selectedClip.id } }
        if (parentTrack != null) {
            HorizontalDivider()
            Text("Track Compositing: ${parentTrack.name}", style = MaterialTheme.typography.titleSmall)
            ImageLabeledSlider(
                label = "Track Opacity",
                value = parentTrack.opacity,
                range = 0.05f..1f,
                valueLabel = "${(parentTrack.opacity * 100).toInt()}%",
                onValueChange = { op ->
                    onProjectChange(
                        project.copy(
                            videoTracks = project.videoTracks.map {
                                if (it.id == parentTrack.id) it.copy(opacity = op) else it
                            }
                        )
                    )
                }
            )
            Text("Track Blend Mode", style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(VideoBlendMode.entries) { mode ->
                    FilterChip(
                        selected = parentTrack.blendMode == mode,
                        onClick = {
                            onProjectChange(
                                project.copy(
                                    videoTracks = project.videoTracks.map {
                                        if (it.id == parentTrack.id) it.copy(blendMode = mode) else it
                                    }
                                )
                            )
                        },
                        label = { Text(mode.label) }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Lock Track", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = parentTrack.locked,
                    onCheckedChange = { lk ->
                        onProjectChange(
                            project.copy(
                                videoTracks = project.videoTracks.map {
                                    if (it.id == parentTrack.id) it.copy(locked = lk) else it
                                }
                            )
                        )
                    }
                )
            }
        }

        Text("Transition In", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VideoTransitionKind.entries.forEach { tr ->
                FilterChip(
                    selected = selectedClip.transitionIn == tr,
                    onClick = { onProjectChange(timelineEngine.updateVideoClip(project, selectedClip.id) { it.copy(transitionIn = tr) }) },
                    label = { Text(tr.label) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Mute Clip Audio", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = selectedClip.muted,
                onCheckedChange = { m -> onProjectChange(timelineEngine.updateVideoClip(project, selectedClip.id) { it.copy(muted = m) }) }
            )
        }

        OutlinedButton(
            onClick = { onProjectChange(timelineEngine.deleteVideoClip(project, selectedClip.id)) },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Outlined.Delete, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Remove Clip from Timeline")
        }
    }
}

@Composable
fun VideoOverlayInspectorPanel(
    project: VideoTimelineProject,
    playheadMs: Long,
    timelineEngine: VideoTimelineEngine,
    workspaceImages: List<WorkspaceDocumentEntity>,
    onProjectChange: (VideoTimelineProject) -> Unit
) {
    var titleText by remember { mutableStateOf("Scene Title") }
    var durationSec by remember { mutableFloatStateOf(3f) }
    var colorArgb by remember { mutableIntStateOf(AndroidColor.WHITE) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Add Text Title at Playhead (${formatDurationShort(playheadMs)})", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = titleText,
            onValueChange = { titleText = it },
            label = { Text("Title Text") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        ImageLabeledSlider(
            label = "Title Duration",
            value = durationSec,
            range = 1f..10f,
            valueLabel = "${durationSec.toInt()}s",
            onValueChange = { durationSec = it }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "White" to AndroidColor.WHITE,
                "Amber" to AndroidColor.rgb(255, 213, 79),
                "Cyan" to AndroidColor.rgb(77, 208, 225),
                "Coral" to AndroidColor.rgb(255, 138, 101)
            ).forEach { (label, argb) ->
                FilterChip(
                    selected = colorArgb == argb,
                    onClick = { colorArgb = argb },
                    label = { Text(label) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    onProjectChange(
                        timelineEngine.addTextOverlay(
                            project = project,
                            text = titleText,
                            startMs = playheadMs,
                            durationMs = (durationSec * 1000L).roundToLong(),
                            colorArgb = colorArgb
                        )
                    )
                },
                modifier = Modifier.weight(1f).testTag("video_add_title_btn")
            ) {
                Icon(Icons.Outlined.Title, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add Title")
            }
            FilledTonalButton(
                onClick = {
                    onProjectChange(
                        timelineEngine.addShapeOverlay(
                            project = project,
                            label = titleText.ifBlank { "Lower Third" },
                            startMs = playheadMs,
                            durationMs = (durationSec * 1000L).roundToLong(),
                            colorArgb = colorArgb
                        )
                    )
                },
                modifier = Modifier.testTag("video_add_shape_btn")
            ) {
                Icon(Icons.Outlined.Rectangle, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Shape")
            }
        }

        HorizontalDivider()
        Text("Add Image Overlay / Logo", style = MaterialTheme.typography.titleSmall)
        if (workspaceImages.isEmpty()) {
            Text("Import PNG/JPEG images in your library to place watermarks or graphics on video.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(workspaceImages.take(8), key = { it.id }) { img ->
                    AssistChip(
                        onClick = {
                            onProjectChange(
                                timelineEngine.addImageOverlay(
                                    project = project,
                                    imagePath = img.filePath,
                                    startMs = playheadMs,
                                    durationMs = (durationSec * 1000L).roundToLong()
                                )
                            )
                        },
                        leadingIcon = { Icon(Icons.Outlined.Image, null, Modifier.size(16.dp)) },
                        label = { Text(img.name, maxLines = 1) }
                    )
                }
            }
        }

        val allOverlays = project.overlayTracks.flatMap { it.items }
        if (allOverlays.isNotEmpty()) {
            HorizontalDivider()
            Text("Timeline Overlays (${allOverlays.size})", style = MaterialTheme.typography.titleSmall)
            allOverlays.forEach { ov ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(ov.text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${ov.kind.label} · ${formatDurationShort(ov.startMs)}–${formatDurationShort(ov.endMs)}",
                            style = MonoLabelStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onProjectChange(timelineEngine.deleteOverlay(project, ov.id)) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Delete overlay")
                    }
                }
            }
        }
    }
}

@Composable
fun VideoAudioTracksInspectorPanel(
    project: VideoTimelineProject,
    playheadMs: Long,
    workspaceAudios: List<WorkspaceDocumentEntity>,
    onAttachAudioDoc: (WorkspaceDocumentEntity, Long) -> Unit,
    onProjectChange: (VideoTimelineProject) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("External Audio Tracks & Synchronized Mix", style = MaterialTheme.typography.titleSmall)
        Text(
            "Attach WAV or M4A audio tracks. Composited Render mixes all unmuted video clip audio + external tracks into synchronized AAC audio in the MP4.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (workspaceAudios.isEmpty()) {
            Text("No audio files in library yet. Record or import audio first.", style = MaterialTheme.typography.bodySmall)
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(workspaceAudios.take(8), key = { it.id }) { doc ->
                    AssistChip(
                        onClick = { onAttachAudioDoc(doc, playheadMs) },
                        leadingIcon = { Icon(Icons.Outlined.MusicNote, null, Modifier.size(16.dp)) },
                        label = { Text(doc.name, maxLines = 1) }
                    )
                }
            }
        }

        project.audioTracks.forEach { track ->
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${track.name} (${track.clips.size} clip${if (track.clips.size == 1) "" else "s"})", style = MaterialTheme.typography.titleSmall)
                Switch(
                    checked = !track.muted,
                    onCheckedChange = { enabled ->
                        onProjectChange(
                            project.copy(
                                audioTracks = project.audioTracks.map {
                                    if (it.id == track.id) it.copy(muted = !enabled) else it
                                }
                            )
                        )
                    }
                )
            }
            track.clips.forEach { clip ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${clip.displayName} @ ${formatDurationShort(clip.timelineStartMs)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    IconButton(
                        onClick = {
                            onProjectChange(
                                project.copy(
                                    audioTracks = project.audioTracks.map { t ->
                                        if (t.id == track.id) t.copy(clips = t.clips.filterNot { it.id == clip.id }) else t
                                    }
                                )
                            )
                        }
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = "Remove audio clip")
                    }
                }
            }
        }
    }
}

@Composable
fun VideoExportInspectorPanel(
    project: VideoTimelineProject,
    busy: Boolean,
    renderProgress: Float,
    renderStatus: String,
    preflightReport: VideoRenderPreflightReport? = null,
    onProjectChange: (VideoTimelineProject) -> Unit,
    onRender: () -> Unit,
    onCancelRender: () -> Unit
) {
    val semantic = LocalStudioSemanticColors.current
    val settings = project.exportSettings

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Render Mode", style = MaterialTheme.typography.titleSmall)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            VideoRenderMode.entries.forEach { mode ->
                FilterChip(
                    selected = settings.renderMode == mode,
                    onClick = { onProjectChange(project.copy(exportSettings = settings.copy(renderMode = mode))) },
                    label = { Text(mode.label) }
                )
            }
        }

        if (preflightReport != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (preflightReport.warnings.isNotEmpty() || !preflightReport.canProceed) semantic.warningContainer
                else MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    1.dp,
                    if (preflightReport.warnings.isNotEmpty() || !preflightReport.canProceed) semantic.warning.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier.fillMaxWidth().testTag("video_preflight_banner")
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Preflight · ${formatDurationShort(preflightReport.fullDurationMs)} · Est. ${PdfValidationAndIo.formatBytes(preflightReport.estimatedOutputBytes)}",
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        "Codecs: H.264 ${if (preflightReport.codecs.canEncodeAvc) "✓" else "✗"} (max ${preflightReport.codecs.maxSupportedWidth}×${preflightReport.codecs.maxSupportedHeight}@${preflightReport.codecs.maxSupportedFps}fps) · AAC ${if (preflightReport.codecs.hasAacEncoder) "✓" else "✗"} · Audio Mix ${if (!settings.muteAllAudio) "On" else "Muted"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    preflightReport.blockingReason?.let { block ->
                        Text(block, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    preflightReport.warnings.forEach { warn ->
                        Text("• $warn", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        } else if (settings.renderMode == VideoRenderMode.LOSSLESS_MULTI_CLIP_REMUX && project.hasVisualCompositingNeeds()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = semantic.warningContainer,
                border = BorderStroke(1.dp, semantic.warning.copy(alpha = 0.35f))
            ) {
                Text(
                    "Timeline has titles, multi-track overlays, crop, scale, speed, or transitions. Switch to Composited Render to burn them into video frames, or keep Lossless Remux for fast stream-copy trims & joins.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (settings.renderMode == VideoRenderMode.COMPOSITED_TRANSCODE) {
            Text("Target Resolution", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(VideoResolutionPreset.entries) { res ->
                    FilterChip(
                        selected = settings.resolution == res,
                        onClick = { onProjectChange(project.copy(exportSettings = settings.copy(resolution = res))) },
                        label = { Text(res.label) }
                    )
                }
            }
            Text("Frame Rate", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(15, 24, 30).forEach { fps ->
                    FilterChip(
                        selected = settings.frameRate == fps,
                        onClick = { onProjectChange(project.copy(exportSettings = settings.copy(frameRate = fps))) },
                        label = { Text("$fps fps") }
                    )
                }
            }
            ImageLabeledSlider(
                label = "Video Bitrate",
                value = settings.bitrateMbps,
                range = 2f..12f,
                valueLabel = "%.1f Mbps".format(settings.bitrateMbps),
                onValueChange = { mbps ->
                    onProjectChange(project.copy(exportSettings = settings.copy(bitrateMbps = mbps)))
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Mute All Audio in Output", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = settings.muteAllAudio,
                onCheckedChange = { m -> onProjectChange(project.copy(exportSettings = settings.copy(muteAllAudio = m))) }
            )
        }

        if (!settings.muteAllAudio && settings.renderMode == VideoRenderMode.COMPOSITED_TRANSCODE) {
            InspectorToggleRow(
                label = "Allow Video-Only Fallback",
                subtitle = "Strict audio sync is enabled by default. Enable only if you approve exporting video without audio when an AAC mux error occurs.",
                checked = settings.allowVideoOnlyFallback,
                onCheckedChange = { allow ->
                    onProjectChange(project.copy(exportSettings = settings.copy(allowVideoOnlyFallback = allow)))
                }
            )
        }

        if (busy) {
            LinearProgressIndicator(progress = { renderProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text(renderStatus.ifBlank { "Rendering MP4 locally…" }, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = onCancelRender,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().testTag("video_cancel_render_btn")
            ) {
                Icon(Icons.Outlined.Cancel, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Cancel Render")
            }
        } else {
            Button(
                onClick = onRender,
                modifier = Modifier.fillMaxWidth().testTag("video_render_export_btn")
            ) {
                Icon(Icons.Outlined.MovieCreation, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Render & Review MP4")
            }
        }
    }
}
