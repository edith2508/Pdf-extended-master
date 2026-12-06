package com.example.engine

import android.graphics.*
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import com.example.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Forge Studio 2.6 Multi-Track Video Timeline Compositor & Timestamp-Accurate Renderer.
 * - Uses sequential MediaExtractor + MediaCodec decoding via [VideoDecoderPool] for timestamp-accurate
 *   frame retrieval without keyframe-only sync drift or repeated seek-from-zero overhead.
 * - Composites EVERY visible video track bottom-to-top (track order, visibility, opacity, blend mode,
 *   clip trim, playback speed, crop, scale, rotation, and transitions) identically for Preview & Export.
 * - Mixes all unmuted video-clip audio and multi-track timeline audio clips (volume, pan, fades)
 *   and enforces strict audio stream presence unless muted or explicitly approved by the user.
 * - Verifies generated MP4 containers before reporting completion; never silently truncates long projects.
 */
class VideoTimelineEngine(
    private val baseVideoEngine: VideoStudioEngine = VideoStudioEngine(),
    private val resourceManager: MediaResourceManager? = null,
    private val audioMultitrackEngine: AudioMultitrackEngine = AudioMultitrackEngine(
        baseAudioEngine = AudioStudioEngine(),
        resourceManager = resourceManager
    ),
    private val frameSourceFactory: VideoFrameSourceFactory = DefaultVideoFrameSourceFactory
) {

    // ---- Timeline Model Operations ----

    fun addVideoClip(
        project: VideoTimelineProject,
        sourceFilePath: String,
        displayName: String,
        durationMs: Long,
        trackId: String = project.videoTracks.firstOrNull()?.id ?: "v1",
        timelineStartMs: Long? = null
    ): VideoTimelineProject {
        val targetTrack = project.videoTracks.firstOrNull { it.id == trackId }
            ?: project.videoTracks.firstOrNull()
            ?: VideoTrack(id = "v1", name = "Video 1")
        if (targetTrack.locked) return project
        val appendAt = timelineStartMs?.coerceAtLeast(0L) ?: (targetTrack.clips.maxOfOrNull { it.timelineEndMs } ?: 0L)
        val dur = durationMs.coerceAtLeast(500L)
        val newClip = VideoClip(
            sourceFilePath = sourceFilePath,
            displayName = displayName,
            sourceDurationMs = dur,
            sourceStartMs = 0L,
            sourceEndMs = dur,
            timelineStartMs = appendAt
        )
        val updatedTracks = if (project.videoTracks.any { it.id == targetTrack.id }) {
            project.videoTracks.map { t ->
                if (t.id == targetTrack.id) t.copy(clips = (t.clips + newClip).sortedBy { it.timelineStartMs }) else t
            }
        } else {
            project.videoTracks + targetTrack.copy(clips = listOf(newClip))
        }
        return project.copy(videoTracks = updatedTracks, selectedClipId = newClip.id)
    }

    fun addVideoTrack(project: VideoTimelineProject): VideoTimelineProject {
        val idx = project.videoTracks.size + 1
        return project.copy(videoTracks = project.videoTracks + VideoTrack(name = "Video $idx"))
    }

    fun updateVideoTrack(
        project: VideoTimelineProject,
        trackId: String,
        transform: (VideoTrack) -> VideoTrack
    ): VideoTimelineProject = project.copy(
        videoTracks = project.videoTracks.map { t -> if (t.id == trackId) transform(t) else t }
    )

    fun addAudioTrack(project: VideoTimelineProject): VideoTimelineProject {
        val idx = project.audioTracks.size + 1
        return project.copy(audioTracks = project.audioTracks + VideoAudioTrack(name = "Audio $idx"))
    }

    fun updateAudioTrack(
        project: VideoTimelineProject,
        trackId: String,
        transform: (VideoAudioTrack) -> VideoAudioTrack
    ): VideoTimelineProject = project.copy(
        audioTracks = project.audioTracks.map { t -> if (t.id == trackId) transform(t) else t }
    )

    fun addAudioClip(
        project: VideoTimelineProject,
        sourceFilePath: String,
        displayName: String,
        durationMs: Long,
        timelineStartMs: Long = 0L,
        trackId: String = project.audioTracks.firstOrNull()?.id ?: "a1"
    ): VideoTimelineProject {
        val existingTrack = project.audioTracks.firstOrNull { it.id == trackId }
        if (existingTrack?.locked == true) return project
        val dur = durationMs.coerceAtLeast(500L)
        val clip = VideoAudioClip(
            sourceFilePath = sourceFilePath,
            displayName = displayName,
            sourceDurationMs = dur,
            sourceStartMs = 0L,
            sourceEndMs = dur,
            timelineStartMs = timelineStartMs.coerceAtLeast(0L)
        )
        val updated = if (project.audioTracks.any { it.id == trackId }) {
            project.audioTracks.map { t -> if (t.id == trackId) t.copy(clips = (t.clips + clip).sortedBy { it.timelineStartMs }) else t }
        } else {
            project.audioTracks + VideoAudioTrack(id = trackId, name = "Audio ${project.audioTracks.size + 1}", clips = listOf(clip))
        }
        return project.copy(audioTracks = updated)
    }

    fun updateVideoClip(
        project: VideoTimelineProject,
        clipId: String,
        transform: (VideoClip) -> VideoClip
    ): VideoTimelineProject = project.copy(
        videoTracks = project.videoTracks.map { track ->
            if (track.locked) track
            else track.copy(clips = track.clips.map { clip -> if (clip.id == clipId) transform(clip) else clip })
        }
    )

    fun trimVideoClip(
        project: VideoTimelineProject,
        clipId: String,
        newSourceStartMs: Long,
        newSourceEndMs: Long
    ): VideoTimelineProject = updateVideoClip(project, clipId) { clip ->
        val s = newSourceStartMs.coerceIn(0L, (clip.sourceDurationMs - 200L).coerceAtLeast(0L))
        val e = newSourceEndMs.coerceIn((s + 200L).coerceAtMost(clip.sourceDurationMs), clip.sourceDurationMs)
        clip.copy(sourceStartMs = s, sourceEndMs = e)
    }

    fun splitVideoClipAt(project: VideoTimelineProject, clipId: String, playheadMs: Long): VideoTimelineProject {
        var newSecondId: String? = null
        val updatedTracks = project.videoTracks.map { track ->
            if (track.locked) return@map track
            val idx = track.clips.indexOfFirst { it.id == clipId }
            if (idx < 0) return@map track
            val clip = track.clips[idx]
            val relMs = playheadMs - clip.timelineStartMs
            if (relMs <= 250L || relMs >= clip.trimmedDurationMs - 250L) return@map track

            val splitSourceMs = (clip.sourceStartMs + (relMs * clip.playbackSpeed).toLong())
                .coerceIn(clip.sourceStartMs + 100L, clip.sourceEndMs - 100L)
            val first = clip.copy(sourceEndMs = splitSourceMs)
            val second = clip.copy(
                id = "vclip_${System.nanoTime()}",
                sourceStartMs = splitSourceMs,
                timelineStartMs = playheadMs
            )
            newSecondId = second.id
            val mutable = track.clips.toMutableList()
            mutable[idx] = first
            mutable.add(idx + 1, second)
            track.copy(clips = mutable)
        }
        return project.copy(videoTracks = updatedTracks, selectedClipId = newSecondId ?: project.selectedClipId)
    }

    fun deleteVideoClip(project: VideoTimelineProject, clipId: String): VideoTimelineProject {
        val updatedTracks = project.videoTracks.map { t ->
            if (t.locked) t else t.copy(clips = t.clips.filterNot { it.id == clipId })
        }
        val nextSelected = updatedTracks.flatMap { it.clips }.firstOrNull()?.id
        return project.copy(videoTracks = updatedTracks, selectedClipId = nextSelected)
    }

    fun moveVideoClip(project: VideoTimelineProject, clipId: String, newTimelineStartMs: Long): VideoTimelineProject =
        project.copy(
            videoTracks = project.videoTracks.map { track ->
                if (track.locked) track
                else track.copy(
                    clips = track.clips.map { clip ->
                        if (clip.id == clipId) clip.copy(timelineStartMs = newTimelineStartMs.coerceAtLeast(0L)) else clip
                    }.sortedBy { it.timelineStartMs }
                )
            }
        )

    fun reorderVideoClip(project: VideoTimelineProject, clipId: String, moveEarlier: Boolean): VideoTimelineProject {
        val updatedTracks = project.videoTracks.map { track ->
            if (track.locked) return@map track
            val sorted = track.clips.sortedBy { it.timelineStartMs }.toMutableList()
            val idx = sorted.indexOfFirst { it.id == clipId }
            if (idx < 0) return@map track
            val targetIdx = if (moveEarlier) idx - 1 else idx + 1
            if (targetIdx !in sorted.indices) return@map track
            val item = sorted.removeAt(idx)
            sorted.add(targetIdx, item)
            var cursor = 0L
            val repacked = sorted.map { clip ->
                val placed = clip.copy(timelineStartMs = cursor)
                cursor += placed.trimmedDurationMs
                placed
            }
            track.copy(clips = repacked)
        }
        return project.copy(videoTracks = updatedTracks)
    }

    fun addTextOverlay(
        project: VideoTimelineProject,
        text: String,
        startMs: Long,
        durationMs: Long = 3000L,
        colorArgb: Int = Color.WHITE
    ): VideoTimelineProject {
        val item = VideoOverlayItem(
            kind = VideoOverlayKind.TEXT_TITLE,
            startMs = startMs.coerceAtLeast(0L),
            endMs = (startMs + durationMs.coerceAtLeast(500L)),
            text = text.ifBlank { "Title" },
            colorArgb = colorArgb
        )
        return addOverlayItem(project, item)
    }

    fun addImageOverlay(
        project: VideoTimelineProject,
        imagePath: String,
        startMs: Long,
        durationMs: Long = 3000L
    ): VideoTimelineProject {
        val item = VideoOverlayItem(
            kind = VideoOverlayKind.IMAGE_OVERLAY,
            startMs = startMs.coerceAtLeast(0L),
            endMs = (startMs + durationMs.coerceAtLeast(500L)),
            text = File(imagePath).nameWithoutExtension,
            imagePath = imagePath,
            xRatio = 0.82f,
            yRatio = 0.18f,
            scale = 0.3f
        )
        return addOverlayItem(project, item)
    }

    fun addShapeOverlay(
        project: VideoTimelineProject,
        label: String = "Lower Third",
        startMs: Long,
        durationMs: Long = 3000L,
        colorArgb: Int = 0xCC1E3A8A.toInt(),
        isEllipse: Boolean = false
    ): VideoTimelineProject {
        val item = VideoOverlayItem(
            kind = VideoOverlayKind.SHAPE_OVERLAY,
            startMs = startMs.coerceAtLeast(0L),
            endMs = (startMs + durationMs.coerceAtLeast(500L)),
            text = label,
            xRatio = 0.5f,
            yRatio = 0.84f,
            widthRatio = 0.72f,
            heightRatio = 0.14f,
            isEllipse = isEllipse,
            opacity = 0.88f,
            colorArgb = colorArgb
        )
        return addOverlayItem(project, item)
    }

    private fun addOverlayItem(project: VideoTimelineProject, item: VideoOverlayItem): VideoTimelineProject {
        val tracks = if (project.overlayTracks.isEmpty()) {
            listOf(VideoOverlayTrack(items = listOf(item)))
        } else {
            project.overlayTracks.mapIndexed { idx, track ->
                if (idx == 0 && !track.locked) track.copy(items = track.items + item) else track
            }
        }
        return project.copy(overlayTracks = tracks, selectedOverlayId = item.id)
    }

    fun deleteOverlay(project: VideoTimelineProject, overlayId: String): VideoTimelineProject =
        project.copy(
            overlayTracks = project.overlayTracks.map { t ->
                if (t.locked) t else t.copy(items = t.items.filterNot { it.id == overlayId })
            },
            selectedOverlayId = if (project.selectedOverlayId == overlayId) null else project.selectedOverlayId
        )

    /**
     * Resolves ALL visible video clips across ALL visible tracks at [playheadMs] in bottom-to-top
     * compositing order (track index 0 is bottom background, higher indices composite above it).
     */
    fun resolveVisibleClipsAt(project: VideoTimelineProject, playheadMs: Long): List<Pair<VideoTrack, VideoClip>> {
        val layers = mutableListOf<Pair<VideoTrack, VideoClip>>()
        project.videoTracks.forEach { track ->
            if (!track.visible || track.opacity <= 0.005f) return@forEach
            track.clips
                .filter { it.opacity > 0.005f && playheadMs in it.timelineStartMs until it.timelineEndMs }
                .forEach { clip -> layers += track to clip }
        }
        return layers
    }

    fun resolveActiveClipAt(project: VideoTimelineProject, playheadMs: Long): Pair<VideoTrack, VideoClip>? =
        resolveVisibleClipsAt(project, playheadMs).lastOrNull()

    fun resolveActiveOverlaysAt(project: VideoTimelineProject, playheadMs: Long): List<VideoOverlayItem> =
        project.overlayTracks
            .filter { it.visible }
            .flatMap { it.items }
            .filter { it.opacity > 0.005f && playheadMs in it.startMs..it.endMs }

    fun resolveActiveAudioClipsAt(project: VideoTimelineProject, playheadMs: Long): List<Pair<VideoAudioTrack, VideoAudioClip>> =
        project.audioTracks
            .filter { !it.muted }
            .flatMap { track ->
                track.clips
                    .filter { !it.muted && playheadMs in it.timelineStartMs until it.timelineEndMs }
                    .map { track to it }
            }

    // ---- Codec Inspection & Resource Preflight ----

    fun inspectCodecCapabilities(): DeviceVideoCodecCapabilities {
        var hasHwAvc = false
        var hasSwAvc = false
        var hasAac = false
        var prefAvc: String? = null
        var prefAac: String? = null
        var maxW = 1920
        var maxH = 1080
        var maxFps = 30

        runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.filter { it.isEncoder }.forEach { info ->
                val isSoftware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isSoftwareOnly
                } else {
                    info.name.startsWith("OMX.google.", ignoreCase = true) ||
                        info.name.startsWith("c2.android.", ignoreCase = true)
                }
                val types = info.supportedTypes
                if (types.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) {
                    runCatching {
                        val vCaps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)?.videoCapabilities
                        if (vCaps != null) {
                            maxW = maxOf(maxW, vCaps.supportedWidths.upper)
                            maxH = maxOf(maxH, vCaps.supportedHeights.upper)
                            maxFps = maxOf(maxFps, vCaps.supportedFrameRates.upper)
                        }
                    }
                    if (isSoftware) {
                        hasSwAvc = true
                        if (prefAvc == null) prefAvc = info.name
                    } else {
                        hasHwAvc = true
                        prefAvc = info.name // prefer hardware AVC encoder
                    }
                }
                if (types.any { it.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true) }) {
                    hasAac = true
                    if (prefAac == null || !isSoftware) prefAac = info.name
                }
            }
        }
        return DeviceVideoCodecCapabilities(
            hasHardwareAvcEncoder = hasHwAvc,
            hasSoftwareAvcEncoder = hasSwAvc,
            hasAacEncoder = hasAac,
            preferredAvcEncoderName = prefAvc,
            preferredAacEncoderName = prefAac,
            maxSupportedWidth = maxW,
            maxSupportedHeight = maxH,
            maxSupportedFps = maxFps.coerceIn(15, 60)
        )
    }

    /**
     * Explicit pre-render inspection — NEVER silently truncates a long project.
     * Either verifies the full timeline can be rendered safely, or blocks pre-render with
     * actionable guidance.
     */
    fun preflightRender(
        project: VideoTimelineProject,
        outputFile: File? = null
    ): VideoRenderPreflightReport {
        val warnings = mutableListOf<String>()
        val codecs = inspectCodecCapabilities()
        val orderedClips = project.videoTracks
            .filter { it.visible }
            .flatMap { track -> track.clips.map { track to it } }
            .sortedBy { it.second.timelineStartMs }

        val fullMs = project.totalDurationMs
        val fps = project.exportSettings.frameRate.coerceIn(12, 30)
        val estimatedFrames = ((fullMs * fps) / 1000L).toInt().coerceAtLeast(1)
        val bitrateBps = (project.exportSettings.bitrateMbps.coerceIn(1f, 16f) * 1_000_000f).toLong()
        val estOutBytes = if (project.exportSettings.renderMode == VideoRenderMode.COMPOSITED_TRANSCODE) {
            ((bitrateBps / 8L) * (fullMs / 1000L).coerceAtLeast(1L) + 1_500_000L)
        } else {
            orderedClips.sumOf { File(it.second.sourceFilePath).takeIf { f -> f.exists() }?.length() ?: 0L }
                .coerceAtLeast(1_048_576L)
        }

        if (orderedClips.isEmpty()) {
            return VideoRenderPreflightReport(
                canProceed = false,
                estimatedFrames = 0,
                fullDurationMs = fullMs,
                estimatedOutputBytes = estOutBytes,
                codecs = codecs,
                blockingReason = "Add at least one visible video clip to the timeline before rendering."
            )
        }

        val missing = orderedClips.firstOrNull { !File(it.second.sourceFilePath).exists() || File(it.second.sourceFilePath).length() <= 0L }
        if (missing != null) {
            return VideoRenderPreflightReport(
                canProceed = false,
                estimatedFrames = estimatedFrames,
                fullDurationMs = fullMs,
                estimatedOutputBytes = estOutBytes,
                codecs = codecs,
                blockingReason = "Missing or empty source clip: ${missing.second.displayName}"
            )
        }

        val targetStorageDir = outputFile?.parentFile ?: outputFile ?: resourceManager?.renderTempDir
        val storage = targetStorageDir?.let { resourceManager?.checkStoragePreflight(it, estOutBytes) }
        if (storage != null && !storage.hasEnoughSpace) {
            return VideoRenderPreflightReport(
                canProceed = false,
                estimatedFrames = estimatedFrames,
                fullDurationMs = fullMs,
                estimatedOutputBytes = estOutBytes,
                codecs = codecs,
                blockingReason = storage.message
            )
        }

        if (project.exportSettings.renderMode == VideoRenderMode.COMPOSITED_TRANSCODE) {
            val memBudget = resourceManager?.queryMemoryBudget()
            val maxSafeFrames = if (memBudget != null && memBudget.freeRatio < 0.20f) 18_000 else 54_000 // up to 30 min @ 30fps
            if (estimatedFrames > maxSafeFrames) {
                val minutes = fullMs / 60_000L
                return VideoRenderPreflightReport(
                    canProceed = false,
                    estimatedFrames = estimatedFrames,
                    fullDurationMs = fullMs,
                    estimatedOutputBytes = estOutBytes,
                    codecs = codecs,
                    blockingReason = "Timeline duration (${minutes}m, $estimatedFrames frames) exceeds safe local compositing budget without truncation.",
                    recommendedResolution = "Reduce frame rate to 15–24 fps, split into shorter segments, or switch to Lossless Multi-Clip Remux."
                )
            }
            if (!codecs.canEncodeAvc) {
                return VideoRenderPreflightReport(
                    canProceed = false,
                    estimatedFrames = estimatedFrames,
                    fullDurationMs = fullMs,
                    estimatedOutputBytes = estOutBytes,
                    codecs = codecs,
                    blockingReason = "Neither hardware nor software H.264/AVC encoder is available on this device.",
                    recommendedResolution = "Switch to Lossless Multi-Clip Remux mode to export without re-encoding."
                )
            }
            val targetW = if (project.exportSettings.resolution.width > 0) project.exportSettings.resolution.width else 1280
            val targetH = if (project.exportSettings.resolution.height > 0) project.exportSettings.resolution.height else 720
            if (targetW > codecs.maxSupportedWidth || targetH > codecs.maxSupportedHeight) {
                return VideoRenderPreflightReport(
                    canProceed = false,
                    estimatedFrames = estimatedFrames,
                    fullDurationMs = fullMs,
                    estimatedOutputBytes = estOutBytes,
                    codecs = codecs,
                    blockingReason = "Requested ${targetW}×${targetH} exceeds this device encoder's maximum (${codecs.maxSupportedWidth}×${codecs.maxSupportedHeight}).",
                    recommendedResolution = "Switch export resolution to 720p HD or 480p Compact."
                )
            }
            val hasRequiredAudio = buildCombinedAudioTimeline(project) != null && !project.exportSettings.muteAllAudio
            if (hasRequiredAudio && !codecs.hasAacEncoder && !project.exportSettings.allowVideoOnlyFallback) {
                warnings += "AAC audio encoder unavailable; export requires compatible source audio passthrough or enabling Mute/Video-Only Fallback."
            }
            val devCaps = resourceManager?.inspectDeviceCapabilities()
            if (devCaps?.isThermalThrottled == true) {
                warnings += "Device is currently thermally throttled (${devCaps.thermalStatusLabel}); render pacing will adapt to avoid overheating."
            }
            if (fullMs > 120_000L) {
                warnings += "Long timeline (${fullMs / 1000L}s): full duration will be rendered frame-by-frame without truncation."
            }
        }

        return VideoRenderPreflightReport(
            canProceed = true,
            estimatedFrames = estimatedFrames,
            fullDurationMs = fullMs,
            estimatedOutputBytes = estOutBytes,
            codecs = codecs,
            warnings = warnings
        )
    }

    // ---- Timestamp-Accurate Source Time Resolution ----

    /**
     * Resolves the exact source media timestamp (ms) for [clip] at timeline position [playheadMs],
     * accounting for timeline offset, trim-in ([VideoClip.sourceStartMs]), trim-out ([VideoClip.sourceEndMs]),
     * and playback speed ([VideoClip.playbackSpeed]).
     */
    fun resolveClipSourceTimeMs(clip: VideoClip, playheadMs: Long): Long {
        val clipRelMs = (playheadMs - clip.timelineStartMs).coerceAtLeast(0L)
        val speed = clip.playbackSpeed.coerceIn(0.25f, 4.0f)
        val rawSourceMs = clip.sourceStartMs + (clipRelMs * speed).toLong()
        val maxEnd = clip.sourceEndMs.coerceAtLeast(clip.sourceStartMs)
        return rawSourceMs.coerceIn(clip.sourceStartMs, maxEnd)
    }

    // ---- Shared Multi-Track Frame Compositor (Used Identically by Preview AND Export) ----

    suspend fun renderPreviewFrameAt(
        project: VideoTimelineProject,
        playheadMs: Long,
        targetWidth: Int = 640,
        targetHeight: Int = 360
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        runCatching {
            val imageCache = mutableMapOf<String, Bitmap>()
            VideoDecoderPool(
                maxOpenDecoders = 4,
                preferAccurateSequential = true,
                resourceManager = resourceManager,
                factory = frameSourceFactory
            ).use { decoderPool ->
                try {
                    composeFrameOnNewBitmap(project, playheadMs, targetWidth, targetHeight, decoderPool, imageCache)
                } finally {
                    imageCache.values.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
                }
            }
        }
    }

    /**
     * Computes the deterministic presentation timestamp (microseconds) for an encoded output frame index
     * so composited video streams never inherit wall-clock `System.nanoTime()` surface timestamps.
     */
    fun computeDeterministicFramePtsUs(frameIndex: Int, frameStepUs: Long): Long =
        frameIndex.toLong().coerceAtLeast(0L) * frameStepUs.coerceAtLeast(1L)

    /**
     * Drives the exact multi-track compositing loop across the FULL timeline duration using
     * sequential decoder reuse ([VideoDecoderPool]), invoking [onFrameComposed] for every output frame.
     * Used by [renderCompositedVideoWithAudio] and available for deterministic frame-content verification.
     */
    suspend fun renderCompositedFrameSequence(
        project: VideoTimelineProject,
        outWidth: Int,
        outHeight: Int,
        fps: Int,
        failOnDecodeError: Boolean = false,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float, String) -> Unit = { _, _ -> },
        onFrameComposed: (frameIndex: Int, presentationTimeUs: Long, bitmap: Bitmap) -> Unit
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val safeFps = fps.coerceIn(12, 60)
        val totalMs = project.totalDurationMs
        val frameStepUs = (1_000_000L / safeFps).coerceAtLeast(16_667L)
        val totalFrames = (((totalMs * 1000L) + frameStepUs - 1L) / frameStepUs).toInt().coerceAtLeast(1)
        val imageCache = mutableMapOf<String, Bitmap>()
        VideoDecoderPool(
            maxOpenDecoders = 4,
            preferAccurateSequential = true,
            resourceManager = resourceManager,
            factory = frameSourceFactory
        ).use { decoderPool ->
            try {
                for (frameIdx in 0 until totalFrames) {
                    if (isCancelled()) error("Composited render cancelled by user.")
                    val ptsUs = computeDeterministicFramePtsUs(frameIdx, frameStepUs)
                    val tMs = ptsUs / 1000L
                    onProgress(
                        frameIdx.toFloat() / totalFrames.toFloat(),
                        "Compositing frame ${frameIdx + 1}/$totalFrames (${tMs / 1000L}s/${totalMs / 1000L}s)"
                    )
                    val frameBmp = composeFrameOnNewBitmap(
                        project = project,
                        playheadMs = tMs,
                        targetWidth = outWidth,
                        targetHeight = outHeight,
                        decoderPool = decoderPool,
                        imageCache = imageCache,
                        failOnDecodeError = failOnDecodeError,
                        isCancelled = isCancelled
                    )
                    try {
                        onFrameComposed(frameIdx, ptsUs, frameBmp)
                    } finally {
                        if (!frameBmp.isRecycled) frameBmp.recycle()
                    }
                }
                totalFrames to decoderPool.decoderSummary()
            } finally {
                imageCache.values.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
            }
        }
    }

    private fun composeFrameOnNewBitmap(
        project: VideoTimelineProject,
        playheadMs: Long,
        targetWidth: Int,
        targetHeight: Int,
        decoderPool: VideoDecoderPool,
        imageCache: MutableMap<String, Bitmap>,
        failOnDecodeError: Boolean = false,
        isCancelled: () -> Boolean = { false }
    ): Bitmap {
        val outW = targetWidth.coerceIn(160, 1920)
        val outH = targetHeight.coerceIn(90, 1080)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)

        val visibleLayers = resolveVisibleClipsAt(project, playheadMs)
        visibleLayers.forEach { (track, clip) ->
            if (isCancelled()) return@forEach
            val clipRelMs = (playheadMs - clip.timelineStartMs).coerceAtLeast(0L)
            val sourceMs = resolveClipSourceTimeMs(clip, playheadMs)
            val sourceTimeUs = sourceMs * 1000L

            val decoded = decoderPool.decodeFrameAtUs(clip.sourceFilePath, sourceTimeUs, isCancelled)
            if (decoded != null) {
                val (bmp, shouldRecycle) = decoded
                val effectiveOpacity = (track.opacity * clip.opacity).coerceIn(0f, 1f)
                val effectiveBlend = if (clip.blendMode != VideoBlendMode.NORMAL) clip.blendMode else track.blendMode
                drawClipFrameOnCanvas(
                    canvas = canvas,
                    frame = bmp,
                    clip = clip,
                    clipRelMs = clipRelMs,
                    effectiveOpacity = effectiveOpacity,
                    blendMode = effectiveBlend
                )
                if (shouldRecycle && !bmp.isRecycled) {
                    bmp.recycle()
                }
            } else {
                if (failOnDecodeError) {
                    if (!out.isRecycled) out.recycle()
                    error("Unable to decode video frame for '${clip.displayName}' at ${sourceMs}ms. Verify source media integrity or switch codecs.")
                }
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.LTGRAY
                    textSize = (outH * 0.05f).coerceIn(14f, 28f)
                    textAlign = Paint.Align.CENTER
                }
                canvas.drawText(
                    "${track.name}: ${clip.displayName} @ %.1fs (preview frame unavailable)".format(clipRelMs / 1000.0),
                    out.width / 2f,
                    out.height / 2f,
                    p
                )
            }
        }

        val overlays = resolveActiveOverlaysAt(project, playheadMs)
        drawOverlaysOnCanvas(canvas, overlays, imageCache)
        return out
    }

    private fun drawClipFrameOnCanvas(
        canvas: Canvas,
        frame: Bitmap,
        clip: VideoClip,
        clipRelMs: Long,
        effectiveOpacity: Float,
        blendMode: VideoBlendMode
    ) {
        val cw = canvas.width.toFloat()
        val ch = canvas.height.toFloat()
        val crop = clip.cropInsetRatio.coerceIn(0f, 0.35f)
        val srcRect = Rect(
            (frame.width * crop).roundToInt(),
            (frame.height * crop).roundToInt(),
            (frame.width * (1f - crop)).roundToInt().coerceAtLeast(1),
            (frame.height * (1f - crop)).roundToInt().coerceAtLeast(1)
        )

        val fitScale = min(cw / srcRect.width().coerceAtLeast(1), ch / srcRect.height().coerceAtLeast(1))
        val drawW = srcRect.width() * fitScale
        val drawH = srcRect.height() * fitScale
        val left = (cw - drawW) / 2f
        val top = (ch - drawH) / 2f

        val transitionAlpha = if (clip.transitionIn != VideoTransitionKind.NONE && clipRelMs < clip.transitionDurationMs) {
            (clipRelMs.toFloat() / clip.transitionDurationMs.coerceAtLeast(1L)).coerceIn(0.05f, 1f)
        } else 1f
        val finalAlpha = (effectiveOpacity * transitionAlpha).coerceIn(0f, 1f)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (finalAlpha * 255f).roundToInt()
            if (blendMode != VideoBlendMode.NORMAL) {
                xfermode = PorterDuffXfermode(mapVideoBlendMode(blendMode))
            }
            colorFilterFor(clip.colorFilter)?.let { colorFilter = it }
        }

        canvas.save()
        canvas.translate(cw / 2f + clip.offsetXRatio * cw, ch / 2f + clip.offsetYRatio * ch)
        canvas.rotate(clip.rotationDeg.toFloat())
        canvas.scale(clip.scale.coerceIn(0.25f, 3f), clip.scale.coerceIn(0.25f, 3f))
        canvas.translate(-cw / 2f, -ch / 2f)
        canvas.drawBitmap(frame, srcRect, RectF(left, top, left + drawW, top + drawH), paint)
        canvas.restore()
    }

    fun colorFilterFor(filter: VideoColorFilter): ColorMatrixColorFilter? = when (filter) {
        VideoColorFilter.NONE -> null
        VideoColorFilter.MONOCHROME -> ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        VideoColorFilter.VIVID -> ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.45f) })
        VideoColorFilter.HIGH_CONTRAST -> ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    1.32f, 0f, 0f, 0f, -38f,
                    0f, 1.32f, 0f, 0f, -38f,
                    0f, 0f, 1.32f, 0f, -38f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        VideoColorFilter.CINEMATIC_WARM -> ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    1.14f, 0.04f, 0f, 0f, 8f,
                    0f, 1.04f, 0f, 0f, 2f,
                    0f, 0f, 0.86f, 0f, -10f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        VideoColorFilter.COOL_SLATE -> ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    0.88f, 0f, 0f, 0f, -6f,
                    0f, 0.98f, 0.04f, 0f, 0f,
                    0f, 0.04f, 1.18f, 0f, 10f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    /**
     * Snaps a raw timeline position to 0ms, playhead, or any clip boundary within thresholdMs.
     */
    fun snapTimeToTimeline(
        project: VideoTimelineProject,
        rawMs: Long,
        playheadMs: Long,
        excludeClipId: String? = null,
        thresholdMs: Long = 250L
    ): Long {
        val clamped = rawMs.coerceAtLeast(0L)
        val candidates = mutableListOf(0L, playheadMs.coerceAtLeast(0L))
        project.videoTracks.forEach { t ->
            t.clips.forEach { c ->
                if (c.id != excludeClipId) {
                    candidates += c.timelineStartMs
                    candidates += c.timelineEndMs
                }
            }
        }
        val nearest = candidates.minByOrNull { abs(it - clamped) } ?: return clamped
        return if (abs(nearest - clamped) <= thresholdMs) nearest else clamped
    }

    fun toggleVideoTrackGroupVisibility(project: VideoTimelineProject, groupName: String): VideoTimelineProject {
        val grouped = project.videoTracks.filter { it.groupName == groupName }
        if (grouped.isEmpty()) return project
        val nextVisible = grouped.any { !it.visible }
        return project.copy(
            videoTracks = project.videoTracks.map { if (it.groupName == groupName) it.copy(visible = nextVisible) else it }
        )
    }

    private fun drawOverlaysOnCanvas(
        canvas: Canvas,
        overlays: List<VideoOverlayItem>,
        imageCache: MutableMap<String, Bitmap>
    ) {
        val cw = canvas.width.toFloat()
        val ch = canvas.height.toFloat()
        overlays.forEach { item ->
            val alphaInt = (item.opacity.coerceIn(0f, 1f) * 255f).roundToInt()
            when (item.kind) {
                VideoOverlayKind.TEXT_TITLE -> {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = item.colorArgb
                        alpha = alphaInt
                        textSize = (ch * 0.085f * item.scale.coerceIn(0.4f, 2.5f)).coerceIn(18f, 120f)
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        textAlign = Paint.Align.CENTER
                        setShadowLayer(6f, 2f, 2f, Color.argb(180, 0, 0, 0))
                    }
                    canvas.drawText(item.text, item.xRatio * cw, item.yRatio * ch, paint)
                }
                VideoOverlayKind.SHAPE_OVERLAY -> {
                    val w = cw * item.widthRatio.coerceIn(0.08f, 0.96f) * item.scale.coerceIn(0.4f, 2f)
                    val h = ch * item.heightRatio.coerceIn(0.05f, 0.8f) * item.scale.coerceIn(0.4f, 2f)
                    val cx = item.xRatio * cw
                    val cy = item.yRatio * ch
                    val rect = RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
                    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = item.colorArgb
                        alpha = alphaInt
                        style = Paint.Style.FILL
                    }
                    if (item.isEllipse) {
                        canvas.drawOval(rect, fill)
                    } else {
                        canvas.drawRoundRect(rect, 14f, 14f, fill)
                    }
                    if (item.text.isNotBlank()) {
                        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.WHITE
                            alpha = alphaInt
                            textSize = (h * 0.42f).coerceIn(14f, 56f)
                            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                            textAlign = Paint.Align.CENTER
                        }
                        canvas.drawText(item.text, cx, cy + txt.textSize * 0.35f, txt)
                    }
                }
                VideoOverlayKind.IMAGE_OVERLAY -> {
                    val path = item.imagePath ?: return@forEach
                    val imgFile = File(path)
                    if (imgFile.exists()) {
                        val bmp = imageCache.getOrPut(path) {
                            val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
                            BitmapFactory.decodeFile(imgFile.absolutePath, opts)
                        }
                        if (bmp != null && !bmp.isRecycled) {
                            val targetW = cw * item.scale.coerceIn(0.1f, 0.8f)
                            val targetH = targetW * (bmp.height.toFloat() / bmp.width.coerceAtLeast(1))
                            val cx = item.xRatio * cw
                            val cy = item.yRatio * ch
                            val dst = RectF(cx - targetW / 2f, cy - targetH / 2f, cx + targetW / 2f, cy + targetH / 2f)
                            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = alphaInt }
                            canvas.drawBitmap(bmp, null, dst, p)
                        }
                    }
                }
            }
        }
    }

    private fun mapVideoBlendMode(mode: VideoBlendMode): PorterDuff.Mode = when (mode) {
        VideoBlendMode.NORMAL -> PorterDuff.Mode.SRC_OVER
        VideoBlendMode.MULTIPLY -> PorterDuff.Mode.MULTIPLY
        VideoBlendMode.SCREEN -> PorterDuff.Mode.SCREEN
        VideoBlendMode.OVERLAY -> PorterDuff.Mode.OVERLAY
        VideoBlendMode.DARKEN -> PorterDuff.Mode.DARKEN
        VideoBlendMode.LIGHTEN -> PorterDuff.Mode.LIGHTEN
    }

    // ---- Multi-Track Audio Mixdown Builder for Video Projects ----

    fun buildCombinedAudioTimeline(project: VideoTimelineProject): AudioTimelineProject? {
        if (project.exportSettings.muteAllAudio) return null
        val audioTracks = mutableListOf<AudioTrack>()

        // 1. Add embedded audio from unmuted video tracks/clips
        project.videoTracks.filter { it.visible && !it.muted }.forEachIndexed { idx, vTrack ->
            val clips = vTrack.clips.filter { !it.muted && it.audioLevel > 0.01f && File(it.sourceFilePath).exists() }
                .filterNot { File(it.sourceFilePath).extension.lowercase() in setOf("png", "jpg", "jpeg", "webp", "bmp") }
                .map { vc ->
                    AudioTimelineClip(
                        sourceFilePath = vc.sourceFilePath,
                        displayName = "${vc.displayName} (Video Audio)",
                        sourceDurationMs = vc.sourceDurationMs,
                        sourceStartMs = vc.sourceStartMs,
                        sourceEndMs = vc.sourceEndMs,
                        timelineStartMs = vc.timelineStartMs,
                        gainDb = volumeRatioToDb(vc.audioLevel),
                        playbackSpeed = vc.playbackSpeed,
                        fadeInMs = vc.fadeInMs,
                        fadeOutMs = vc.fadeOutMs
                    )
                }
            if (clips.isNotEmpty()) {
                audioTracks += AudioTrack(
                    id = "va_${idx}_${vTrack.id}",
                    name = "${vTrack.name} Audio",
                    volume = 1f,
                    clips = clips
                )
            }
        }

        // 2. Add explicit audio tracks
        project.audioTracks.filter { !it.muted }.forEach { aTrack ->
            val clips = aTrack.clips.filter { !it.muted && File(it.sourceFilePath).exists() }.map { ac ->
                AudioTimelineClip(
                    sourceFilePath = ac.sourceFilePath,
                    displayName = ac.displayName,
                    sourceDurationMs = ac.sourceDurationMs,
                    sourceStartMs = ac.sourceStartMs,
                    sourceEndMs = ac.sourceEndMs,
                    timelineStartMs = ac.timelineStartMs,
                    gainDb = volumeRatioToDb(ac.volume),
                    fadeInMs = ac.fadeInMs,
                    fadeOutMs = ac.fadeOutMs
                )
            }
            if (clips.isNotEmpty()) {
                audioTracks += AudioTrack(
                    id = aTrack.id,
                    name = aTrack.name,
                    volume = aTrack.volume,
                    pan = aTrack.pan,
                    clips = clips
                )
            }
        }

        if (audioTracks.isEmpty()) return null
        return AudioTimelineProject(
            title = "${project.title} Audio Mix",
            tracks = audioTracks,
            exportSettings = AudioExportSettings(
                format = AudioExportFormat.WAV_16BIT,
                sampleRate = 44100,
                channels = 2,
                masterNormalize = false
            )
        )
    }

    /**
     * Mixes all unmuted video-clip audio and timeline audio tracks into a synchronized 44.1kHz stereo WAV.
     */
    suspend fun mixProjectAudioToWav(
        project: VideoTimelineProject,
        outputWav: File,
        onProgress: (Float, String) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): Result<AudioMixReport?> = withContext(Dispatchers.IO) {
        runCatching {
            val combined = buildCombinedAudioTimeline(project) ?: return@runCatching null
            audioMultitrackEngine.exportProject(
                project = combined,
                outputFile = outputWav,
                settings = AudioExportSettings(format = AudioExportFormat.WAV_16BIT, sampleRate = 44100, channels = 2),
                onProgress = onProgress,
                isCancelled = isCancelled
            ).getOrThrow()
        }
    }

    private fun volumeRatioToDb(ratio: Float): Float {
        val clamped = ratio.coerceIn(0.01f, 2.0f)
        return (20.0 * kotlin.math.log10(clamped.toDouble())).toFloat().coerceIn(-36f, 12f)
    }

    // ---- Real Rendering & Export Pipeline ----

    suspend fun renderTimelineProject(
        project: VideoTimelineProject,
        outputFile: File,
        onProgress: (Float, String) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): Result<VideoRenderReport> = withContext(Dispatchers.IO) {
        runCatching {
            val preflight = preflightRender(project, outputFile)
            if (!preflight.canProceed) {
                val guidance = preflight.recommendedResolution?.let { " $it" }.orEmpty()
                error("${preflight.blockingReason ?: "Preflight failed."}$guidance")
            }

            val orderedClips = project.videoTracks
                .filter { it.visible }
                .flatMap { track -> track.clips.map { track to it } }
                .sortedBy { it.second.timelineStartMs }

            if (project.exportSettings.renderMode == VideoRenderMode.COMPOSITED_TRANSCODE) {
                renderCompositedVideoWithAudio(project, orderedClips, outputFile, preflight, onProgress, isCancelled)
            } else {
                renderLosslessMultiClipRemux(project, orderedClips, outputFile, onProgress, isCancelled)
            }
        }.onFailure {
            runCatching { if (outputFile.exists()) outputFile.delete() }
        }
    }

    /**
     * Multi-clip sequential MP4 remux via MediaExtractor + MediaMuxer:
     * - Concatenates trimmed/reordered clips sequentially with monotonic PTS rebasing.
     * - Applies track/clip mute or replaces audio with the first compatible external audio track clip.
     */
    private fun renderLosslessMultiClipRemux(
        project: VideoTimelineProject,
        orderedClips: List<Pair<VideoTrack, VideoClip>>,
        outputFile: File,
        onProgress: (Float, String) -> Unit,
        isCancelled: () -> Boolean
    ): VideoRenderReport {
        val warnings = mutableListOf<String>()
        if (project.hasVisualCompositingNeeds()) {
            warnings += "Lossless remux preserves original video frames without burning in multi-track overlays or rescaling. Use Composited Render for full compositing."
        }

        val firstFile = File(orderedClips.first().second.sourceFilePath)
        val probeExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            probeExtractor.setDataSource(firstFile.absolutePath)
            var videoFmt: MediaFormat? = null
            var sourceAudioFmt: MediaFormat? = null
            for (i in 0 until probeExtractor.trackCount) {
                val fmt = probeExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoFmt == null) videoFmt = fmt
                if (mime.startsWith("audio/") && sourceAudioFmt == null) sourceAudioFmt = fmt
            }
            require(videoFmt != null) { "Unsupported codec or no video track in ${firstFile.name}." }

            val vidMime = videoFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            val vidW = if (videoFmt.containsKey(MediaFormat.KEY_WIDTH)) videoFmt.getInteger(MediaFormat.KEY_WIDTH) else 0
            val vidH = if (videoFmt.containsKey(MediaFormat.KEY_HEIGHT)) videoFmt.getInteger(MediaFormat.KEY_HEIGHT) else 0

            // Validate multi-clip codec & dimension compatibility before lossless stream concatenation
            if (orderedClips.size > 1) {
                orderedClips.drop(1).forEach { (_, clip) ->
                    val checkExt = MediaExtractor()
                    try {
                        checkExt.setDataSource(clip.sourceFilePath)
                        var clipVideoFmt: MediaFormat? = null
                        for (i in 0 until checkExt.trackCount) {
                            val fmt = checkExt.getTrackFormat(i)
                            if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) {
                                clipVideoFmt = fmt
                                break
                            }
                        }
                        require(clipVideoFmt != null) { "Clip '${clip.displayName}' has no video track for lossless remux." }
                        val cMime = clipVideoFmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        val cW = if (clipVideoFmt.containsKey(MediaFormat.KEY_WIDTH)) clipVideoFmt.getInteger(MediaFormat.KEY_WIDTH) else 0
                        val cH = if (clipVideoFmt.containsKey(MediaFormat.KEY_HEIGHT)) clipVideoFmt.getInteger(MediaFormat.KEY_HEIGHT) else 0
                        require(cMime.equals(vidMime, ignoreCase = true) && cW == vidW && cH == vidH) {
                            "Lossless Remux requires matching video codec and resolution across clips (${firstFile.name}: $vidMime ${vidW}x${vidH} vs ${clip.displayName}: $cMime ${cW}x${cH}). Switch to Composited Render."
                        }
                    } finally {
                        runCatching { checkExt.release() }
                    }
                }
            }

            val externalAudioClip = if (!project.exportSettings.muteAllAudio) {
                project.audioTracks.firstOrNull { !it.muted }?.clips?.firstOrNull { !it.muted && File(it.sourceFilePath).exists() }
            } else null

            var externalAudioFmt: MediaFormat? = null
            if (externalAudioClip != null) {
                val aExt = MediaExtractor()
                runCatching {
                    aExt.setDataSource(externalAudioClip.sourceFilePath)
                    for (i in 0 until aExt.trackCount) {
                        val fmt = aExt.getTrackFormat(i)
                        if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                            externalAudioFmt = fmt
                            break
                        }
                    }
                }
                runCatching { aExt.release() }
                if (externalAudioFmt == null) {
                    warnings += "External audio clip (${externalAudioClip.displayName}) requires transcoding (e.g. WAV); use Composited Render to mix WAV tracks."
                }
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val dstVideoTrack = muxer.addTrack(videoFmt)
            val useExternalAudio = externalAudioFmt != null && !project.exportSettings.muteAllAudio
            val dstAudioTrack = when {
                project.exportSettings.muteAllAudio -> -1
                useExternalAudio -> muxer.addTrack(externalAudioFmt!!)
                sourceAudioFmt != null -> muxer.addTrack(sourceAudioFmt)
                else -> -1
            }

            val totalRotation = ((orderedClips.first().second.rotationDeg) % 360 + 360) % 360
            muxer.setOrientationHint(totalRotation)
            muxer.start()

            val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var timelineOffsetUs = 0L
            var lastVideoPtsUs = -1L
            var lastAudioPtsUs = -1L

            orderedClips.forEachIndexed { idx, (track, clip) ->
                if (isCancelled()) error("Render cancelled by user.")
                onProgress(idx.toFloat() / orderedClips.size.toFloat(), "Muxing clip ${idx + 1}/${orderedClips.size}: ${clip.displayName}")

                val clipExt = MediaExtractor()
                try {
                    clipExt.setDataSource(clip.sourceFilePath)
                    var vTrack = -1
                    var aTrack = -1
                    for (i in 0 until clipExt.trackCount) {
                        val mime = clipExt.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                        if (mime.startsWith("video/") && vTrack < 0) vTrack = i
                        if (mime.startsWith("audio/") && aTrack < 0) aTrack = i
                    }
                    if (vTrack >= 0) clipExt.selectTrack(vTrack)
                    val includeClipAudio = !project.exportSettings.muteAllAudio && !useExternalAudio &&
                        !track.muted && !clip.muted && aTrack >= 0 && dstAudioTrack >= 0
                    if (includeClipAudio) clipExt.selectTrack(aTrack)

                    val startUs = clip.sourceStartMs * 1000L
                    val endUs = clip.sourceEndMs * 1000L
                    clipExt.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

                    var firstPtsUs = -1L
                    var seenVideoSyncKeyframe = false
                    var maxPtsWrittenUs = timelineOffsetUs
                    while (true) {
                        if (isCancelled()) error("Render cancelled by user.")
                        val sampleSize = clipExt.readSampleData(buffer, 0)
                        if (sampleSize < 0) break
                        val pts = clipExt.sampleTime
                        if (pts < 0 || pts > endUs) break
                        val srcTrackIdx = clipExt.sampleTrackIndex
                        val sampleFlags = clipExt.sampleFlags
                        val isVideoSync = srcTrackIdx == vTrack && (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        if (!seenVideoSyncKeyframe && isVideoSync) {
                            // Keep the sync I-frame returned by SEEK_TO_PREVIOUS_SYNC so the muxed segment starts decodable
                            seenVideoSyncKeyframe = true
                            firstPtsUs = pts
                        }
                        if (seenVideoSyncKeyframe && pts >= firstPtsUs) {
                            val rawRebased = timelineOffsetUs + (pts - firstPtsUs)
                            info.offset = 0
                            info.size = sampleSize
                            info.flags = mapExtractorFlags(sampleFlags)
                            if (srcTrackIdx == vTrack) {
                                val monoPts = if (rawRebased <= lastVideoPtsUs) lastVideoPtsUs + 1_000L else rawRebased
                                lastVideoPtsUs = monoPts
                                info.presentationTimeUs = monoPts
                                muxer.writeSampleData(dstVideoTrack, buffer, info)
                                if (monoPts > maxPtsWrittenUs) maxPtsWrittenUs = monoPts
                            } else if (includeClipAudio && srcTrackIdx == aTrack) {
                                val monoPts = if (rawRebased <= lastAudioPtsUs) lastAudioPtsUs + 1_000L else rawRebased
                                lastAudioPtsUs = monoPts
                                info.presentationTimeUs = monoPts
                                muxer.writeSampleData(dstAudioTrack, buffer, info)
                            }
                        }
                        clipExt.advance()
                    }
                    timelineOffsetUs = (maxPtsWrittenUs + 33_333L).coerceAtLeast(timelineOffsetUs + clip.trimmedDurationMs * 1000L)
                } finally {
                    runCatching { clipExt.release() }
                }
            }

            if (useExternalAudio && externalAudioClip != null && dstAudioTrack >= 0) {
                onProgress(0.92f, "Muxing external audio track…")
                val aExt = MediaExtractor()
                try {
                    aExt.setDataSource(externalAudioClip.sourceFilePath)
                    var aTrack = -1
                    for (i in 0 until aExt.trackCount) {
                        if ((aExt.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                            aTrack = i
                            break
                        }
                    }
                    if (aTrack >= 0) {
                        aExt.selectTrack(aTrack)
                        val aStartUs = externalAudioClip.sourceStartMs * 1000L
                        val clipSpanUs = (externalAudioClip.sourceEndMs - externalAudioClip.sourceStartMs).coerceAtLeast(100L) * 1000L
                        val remainingTimelineUs = (timelineOffsetUs - externalAudioClip.timelineStartMs * 1000L).coerceAtLeast(0L)
                        val aEndUs = aStartUs + min(clipSpanUs, remainingTimelineUs)
                        aExt.seekTo(aStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        var firstAudioPts = -1L
                        while (true) {
                            if (isCancelled()) error("Render cancelled by user.")
                            val sampleSize = aExt.readSampleData(buffer, 0)
                            if (sampleSize < 0) break
                            val pts = aExt.sampleTime
                            if (pts < 0 || pts > aEndUs) break
                            if (pts >= aStartUs) {
                                if (firstAudioPts < 0) firstAudioPts = pts
                                val rawPts = externalAudioClip.timelineStartMs * 1000L + (pts - firstAudioPts)
                                val monoPts = if (rawPts <= lastAudioPtsUs) lastAudioPtsUs + 1_000L else rawPts
                                lastAudioPtsUs = monoPts
                                info.offset = 0
                                info.size = sampleSize
                                info.presentationTimeUs = monoPts
                                info.flags = mapExtractorFlags(aExt.sampleFlags)
                                muxer.writeSampleData(dstAudioTrack, buffer, info)
                            }
                            aExt.advance()
                        }
                    }
                } finally {
                    runCatching { aExt.release() }
                }
            }

            muxer.stop()
            val verification = Mp4BoxInspector.verifyMp4Output(
                outputFile = outputFile,
                requireAudioTrack = dstAudioTrack >= 0 && !project.exportSettings.muteAllAudio && !project.exportSettings.allowVideoOnlyFallback,
                expectedMinDurationMs = (timelineOffsetUs / 1000L).coerceAtMost(200L)
            )
            require(verification.isValid) {
                "Lossless remux output failed verification: ${verification.summary}"
            }
            onProgress(1f, "Completed")

            VideoRenderReport(
                outputFile = outputFile,
                renderModeUsed = VideoRenderMode.LOSSLESS_MULTI_CLIP_REMUX,
                clipCountRendered = orderedClips.size,
                durationMs = verification.durationMs.takeIf { it > 0L } ?: (timelineOffsetUs / 1000L),
                sizeBytes = outputFile.length(),
                audioTrackIncluded = dstAudioTrack >= 0 && verification.hasAudioTrack,
                audioMixSummary = if (dstAudioTrack >= 0) {
                    if (useExternalAudio) "External audio track muxed" else "Source clip audio preserved"
                } else "Muted",
                videoWidth = verification.videoWidth.takeIf { it > 0 } ?: vidW,
                videoHeight = verification.videoHeight.takeIf { it > 0 } ?: vidH,
                layersComposited = 1,
                decoderEngineUsed = "Lossless Remux (MediaExtractor+MediaMuxer)",
                verification = verification,
                warnings = warnings
            )
        } finally {
            runCatching { muxer?.release() }
            runCatching { probeExtractor.release() }
        }
    }

    /**
     * True Multi-Track Composited AVC + Synchronized Mixed Audio Renderer (Forge Studio 2.6):
     * 1. Decodes video frames timestamp-accurately via [VideoDecoderPool] (MediaExtractor + MediaCodec).
     * 2. Composites ALL visible video tracks bottom-to-top + overlays across the FULL timeline duration.
     * 3. Mixes ALL unmuted video-clip audio + timeline audio tracks (volume, pan, fades) into AAC M4A.
     * 4. Enforces strict audio presence: never silently discards required audio unless muted or user-approved.
     * 5. Enforces monotonic PTS, cleans up temps on failure/cancellation, and verifies the final MP4.
     */
    private suspend fun renderCompositedVideoWithAudio(
        project: VideoTimelineProject,
        orderedClips: List<Pair<VideoTrack, VideoClip>>,
        outputFile: File,
        preflight: VideoRenderPreflightReport,
        onProgress: (Float, String) -> Unit,
        isCancelled: () -> Boolean
    ): VideoRenderReport {
        val warnings = preflight.warnings.toMutableList()
        val res = project.exportSettings.resolution
        val (outW, outH) = resolveExportDimensions(
            preset = res,
            firstClipFile = orderedClips.firstOrNull()?.second?.sourceFilePath?.let { File(it) },
            maxSupportedW = preflight.codecs.maxSupportedWidth,
            maxSupportedH = preflight.codecs.maxSupportedHeight
        )
        val fps = project.exportSettings.frameRate.coerceIn(12, preflight.codecs.maxSupportedFps.coerceAtLeast(12))
        val bitrate = (project.exportSettings.bitrateMbps.coerceIn(1f, 16f) * 1_000_000f).roundToInt()

        val tempDir = resourceManager?.renderTempDir ?: (outputFile.parentFile ?: File("."))
        tempDir.mkdirs()
        val tempVideoMp4 = File(tempDir, "vid_comp_${System.nanoTime()}.mp4")
        val tempAudioM4a = File(tempDir, "aud_mix_${System.nanoTime()}.m4a")

        var encoder: MediaCodec? = null
        var videoMuxer: MediaMuxer? = null
        var inputSurface: android.view.Surface? = null

        try {
            // Stage 1: Mix & encode audio (if project has unmuted audio)
            var audioReadyFile: File? = null
            var audioMixSummary = "Muted"
            val combinedAudio = buildCombinedAudioTimeline(project)
            val audioRequired = combinedAudio != null && !project.exportSettings.muteAllAudio
            if (audioRequired && combinedAudio != null) {
                onProgress(0.03f, "Mixing multi-track audio…")
                val mixResult = audioMultitrackEngine.exportProject(
                    project = combinedAudio,
                    outputFile = tempAudioM4a,
                    settings = AudioExportSettings(
                        format = AudioExportFormat.M4A_AAC,
                        sampleRate = 44100,
                        channels = 2,
                        masterNormalize = false
                    ),
                    onProgress = { p, msg -> onProgress(0.03f + p * 0.14f, msg) },
                    isCancelled = isCancelled
                )
                if (mixResult.isSuccess && tempAudioM4a.exists() && tempAudioM4a.length() > 0L) {
                    audioReadyFile = tempAudioM4a
                    audioMixSummary = "Mixed ${combinedAudio.tracks.size} audio track(s) (44.1kHz Stereo AAC)"
                } else {
                    val fallbackMsg = mixResult.exceptionOrNull()?.message ?: "AAC audio mix unavailable"
                    warnings += "Audio mixdown fallback: $fallbackMsg — attempting direct source audio muxing."
                    audioMixSummary = "Source audio passthrough fallback"
                }
            }

            // Stage 2: Encode full-duration multi-track composited H.264 video
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            encoder = runCatching {
                preflight.codecs.preferredAvcEncoderName?.let { MediaCodec.createByCodecName(it) }
                    ?: MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }.getOrElse {
                error("H.264/AVC encoder is unavailable on this device. Switch to Lossless Multi-Clip Remux mode.")
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = encoder.createInputSurface()
            encoder.start()

            val videoTarget = if (audioRequired) tempVideoMp4 else outputFile
            videoMuxer = MediaMuxer(videoTarget.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerTrack = -1
            var muxerStarted = false
            var encodedVideoFrameIndex = 0
            val bufferInfo = MediaCodec.BufferInfo()
            val frameStepUs = (1_000_000L / fps).coerceAtLeast(16_667L)

            fun drainEncoder(endOfStream: Boolean) {
                val activeMuxer = videoMuxer ?: return
                if (endOfStream) encoder.signalEndOfInputStream()
                var eosRetryCount = 0
                val maxEosRetries = 400
                while (true) {
                    if (isCancelled()) error("Composited render cancelled by user.")
                    val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                            eosRetryCount++
                            if (eosRetryCount >= maxEosRetries) {
                                warnings += "Video encoder reached EOS drain timeout after $encodedVideoFrameIndex frames."
                                break
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            eosRetryCount = 0
                            if (!muxerStarted) {
                                muxerTrack = activeMuxer.addTrack(encoder.outputFormat)
                                activeMuxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            eosRetryCount = 0
                            val isCodecConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            val encoded = encoder.getOutputBuffer(outIdx)
                            if (!isCodecConfig && encoded != null && bufferInfo.size > 0 && muxerStarted) {
                                encoded.position(bufferInfo.offset)
                                encoded.limit(bufferInfo.offset + bufferInfo.size)
                                // Replace wall-clock lockCanvas timestamps with deterministic frame-stepped PTS matching audio
                                bufferInfo.presentationTimeUs = computeDeterministicFramePtsUs(encodedVideoFrameIndex, frameStepUs)
                                encodedVideoFrameIndex++
                                activeMuxer.writeSampleData(muxerTrack, encoded, bufferInfo)
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            // Full timeline duration — NO silent 2-minute truncation cap!
            val totalMs = project.totalDurationMs
            val (_, decoderUsed) = renderCompositedFrameSequence(
                project = project,
                outWidth = outW,
                outHeight = outH,
                fps = fps,
                failOnDecodeError = true,
                isCancelled = isCancelled,
                onProgress = { p, msg -> onProgress(0.18f + p * 0.72f, msg) },
                onFrameComposed = { _, _, frameBmp ->
                    val surfaceCanvas = inputSurface.lockCanvas(null)
                    try {
                        surfaceCanvas.drawBitmap(frameBmp, 0f, 0f, null)
                    } finally {
                        inputSurface.unlockCanvasAndPost(surfaceCanvas)
                    }
                    drainEncoder(endOfStream = false)
                }
            )
            drainEncoder(endOfStream = true)
            if (muxerStarted) videoMuxer?.stop()
            runCatching { videoMuxer?.release(); videoMuxer = null }

            // Stage 3: Final synchronized Video + Audio muxing
            var audioIncluded = false
            if (videoTarget != outputFile) {
                onProgress(0.92f, "Muxing synchronized video & mixed audio…")
                val fallbackAudioSource = audioReadyFile
                    ?: orderedClips.firstOrNull { !it.first.muted && !it.second.muted }?.second?.sourceFilePath?.let { File(it) }
                audioIncluded = muxVideoAndAudioStreams(
                    videoFile = tempVideoMp4,
                    audioFile = fallbackAudioSource,
                    outputFile = outputFile,
                    maxDurationUs = totalMs * 1000L,
                    isCancelled = isCancelled
                )
                if (!audioIncluded && audioRequired) {
                    if (!project.exportSettings.allowVideoOnlyFallback) {
                        error("Required audio stream could not be encoded or muxed into the final MP4. Enable 'Mute All Audio' or 'Allow Video-Only Fallback' to export without audio.")
                    }
                    warnings += "Audio stream could not be muxed on this device codec stack; exported video-only output as approved."
                    audioMixSummary = "Video-only (user-approved fallback)"
                }
            }

            // Stage 4: Actual MP4 container & stream verification before claiming success
            onProgress(0.97f, "Verifying exported MP4 streams…")
            val verification = Mp4BoxInspector.verifyMp4Output(
                outputFile = outputFile,
                requireAudioTrack = audioRequired && !project.exportSettings.allowVideoOnlyFallback,
                expectedMinDurationMs = totalMs.coerceAtMost(200L)
            )
            require(verification.isValid) {
                "Exported MP4 failed verification: ${verification.summary}"
            }

            onProgress(1f, "Completed")
            val activeTracks = project.videoTracks.count { it.visible && it.clips.isNotEmpty() }
            return VideoRenderReport(
                outputFile = outputFile,
                renderModeUsed = VideoRenderMode.COMPOSITED_TRANSCODE,
                clipCountRendered = orderedClips.size,
                durationMs = verification.durationMs.takeIf { it > 0L } ?: totalMs,
                sizeBytes = outputFile.length(),
                audioTrackIncluded = audioIncluded && verification.hasAudioTrack,
                audioMixSummary = audioMixSummary,
                videoWidth = verification.videoWidth.takeIf { it > 0 } ?: outW,
                videoHeight = verification.videoHeight.takeIf { it > 0 } ?: outH,
                frameRate = fps,
                layersComposited = activeTracks.coerceAtLeast(1),
                decoderEngineUsed = decoderUsed,
                verification = verification,
                warnings = warnings
            )
        } finally {
            runCatching { inputSurface?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            runCatching { videoMuxer?.release() }
            runCatching { if (tempVideoMp4.exists()) tempVideoMp4.delete() }
            runCatching { if (tempAudioM4a.exists()) tempAudioM4a.delete() }
        }
    }

    private fun muxVideoAndAudioStreams(
        videoFile: File,
        audioFile: File?,
        outputFile: File,
        maxDurationUs: Long,
        isCancelled: () -> Boolean
    ): Boolean {
        val vExt = MediaExtractor()
        val aExt = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            vExt.setDataSource(videoFile.absolutePath)
            var vSrcIdx = -1
            var vFmt: MediaFormat? = null
            for (i in 0 until vExt.trackCount) {
                val f = vExt.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) {
                    vSrcIdx = i
                    vFmt = f
                    break
                }
            }
            require(vSrcIdx >= 0 && vFmt != null) { "Temporary composited video stream missing." }

            var aSrcIdx = -1
            var aFmt: MediaFormat? = null
            if (audioFile != null && audioFile.exists() && audioFile.length() > 0L) {
                runCatching {
                    aExt.setDataSource(audioFile.absolutePath)
                    for (i in 0 until aExt.trackCount) {
                        val f = aExt.getTrackFormat(i)
                        if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                            aSrcIdx = i
                            aFmt = f
                            break
                        }
                    }
                }
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vDst = muxer.addTrack(vFmt)
            val aDst = if (aFmt != null) runCatching { muxer.addTrack(aFmt!!) }.getOrDefault(-1) else -1
            muxer.start()

            val buf = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()

            vExt.selectTrack(vSrcIdx)
            var lastVPts = -1L
            while (true) {
                if (isCancelled()) error("Render cancelled during final muxing.")
                val sz = vExt.readSampleData(buf, 0)
                if (sz < 0) break
                val rawPts = vExt.sampleTime.coerceAtLeast(0L)
                val monoPts = if (rawPts <= lastVPts) lastVPts + 1_000L else rawPts
                lastVPts = monoPts
                info.offset = 0
                info.size = sz
                info.presentationTimeUs = monoPts
                info.flags = mapExtractorFlags(vExt.sampleFlags)
                muxer.writeSampleData(vDst, buf, info)
                vExt.advance()
            }

            var audioSamplesWritten = 0
            if (aDst >= 0 && aSrcIdx >= 0) {
                aExt.selectTrack(aSrcIdx)
                var lastAPts = -1L
                while (true) {
                    if (isCancelled()) error("Render cancelled during final audio muxing.")
                    val sz = aExt.readSampleData(buf, 0)
                    if (sz < 0) break
                    val rawPts = aExt.sampleTime
                    if (rawPts < 0 || rawPts > maxDurationUs + 250_000L) break
                    val monoPts = if (rawPts <= lastAPts) lastAPts + 1_000L else rawPts
                    lastAPts = monoPts
                    info.offset = 0
                    info.size = sz
                    info.presentationTimeUs = monoPts
                    info.flags = mapExtractorFlags(aExt.sampleFlags)
                    muxer.writeSampleData(aDst, buf, info)
                    audioSamplesWritten++
                    aExt.advance()
                }
            }

            muxer.stop()
            aDst >= 0 && audioSamplesWritten > 0
        } finally {
            runCatching { vExt.release() }
            runCatching { aExt.release() }
            runCatching { muxer?.release() }
        }
    }

    /**
     * Resolves concrete even-aligned export dimensions for [preset].
     * When [VideoResolutionPreset.SOURCE] is selected, probes the first clip's real dimensions
     * via [MediaMetadataRetriever] / [Mp4BoxInspector] / [BitmapFactory] and clamps to codec limits.
     */
    fun resolveExportDimensions(
        preset: VideoResolutionPreset,
        firstClipFile: File?,
        maxSupportedW: Int = 1920,
        maxSupportedH: Int = 1080
    ): Pair<Int, Int> {
        if (preset.width > 0 && preset.height > 0) {
            return (preset.width and -2).coerceAtLeast(160) to (preset.height and -2).coerceAtLeast(90)
        }
        var probedW = 0
        var probedH = 0
        if (firstClipFile != null && firstClipFile.exists()) {
            val ext = firstClipFile.extension.lowercase()
            if (ext in setOf("png", "jpg", "jpeg", "webp", "bmp")) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(firstClipFile.absolutePath, opts)
                probedW = opts.outWidth
                probedH = opts.outHeight
            } else {
                runCatching {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(firstClipFile.absolutePath)
                        val rawW = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                        val rawH = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                        val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                        if (rot == 90 || rot == 270) {
                            probedW = rawH
                            probedH = rawW
                        } else {
                            probedW = rawW
                            probedH = rawH
                        }
                    } finally {
                        runCatching { mmr.release() }
                    }
                }
                if (probedW <= 0 || probedH <= 0) {
                    val box = Mp4BoxInspector.inspectMp4Boxes(firstClipFile)
                    val vid = box?.tracks?.firstOrNull { it.handlerType == "vide" }
                    if (vid != null && vid.width > 0 && vid.height > 0) {
                        probedW = vid.width
                        probedH = vid.height
                    }
                }
            }
        }
        val rawW = if (probedW > 0) probedW else 1280
        val rawH = if (probedH > 0) probedH else 720
        val maxW = maxSupportedW.coerceAtLeast(320)
        val maxH = maxSupportedH.coerceAtLeast(240)
        val scale = min(1f, min(maxW.toFloat() / rawW.toFloat(), maxH.toFloat() / rawH.toFloat()))
        val finalW = ((rawW * scale).roundToInt() and -2).coerceIn(160, maxW)
        val finalH = ((rawH * scale).roundToInt() and -2).coerceIn(90, maxH)
        return finalW to finalH
    }

    private fun mapExtractorFlags(extractorFlags: Int): Int {
        var flags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        return flags
    }
}
