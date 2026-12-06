package com.example.domain.model

import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
enum class VideoTransitionKind(val label: String) {
    NONE("None"),
    FADE_BLACK("Fade In"),
    CROSS_DISSOLVE("Dissolve")
}

@Serializable
enum class VideoBlendMode(val label: String) {
    NORMAL("Normal"),
    MULTIPLY("Multiply"),
    SCREEN("Screen"),
    OVERLAY("Overlay"),
    DARKEN("Darken"),
    LIGHTEN("Lighten")
}

@Serializable
enum class VideoColorFilter(val label: String) {
    NONE("Original"),
    CINEMATIC_WARM("Cinematic Warm"),
    COOL_SLATE("Cool Slate"),
    MONOCHROME("Monochrome"),
    HIGH_CONTRAST("High Contrast"),
    VIVID("Vivid")
}

@Serializable
enum class VideoOverlayKind(val label: String) {
    TEXT_TITLE("Title Text"),
    IMAGE_OVERLAY("Image Overlay"),
    SHAPE_OVERLAY("Shape Banner")
}

@Serializable
enum class VideoResolutionPreset(val label: String, val width: Int, val height: Int) {
    SOURCE("Match Source", 0, 0),
    HD_720P("720p HD", 1280, 720),
    FULL_HD_1080P("1080p Full HD", 1920, 1080),
    SD_480P("480p Compact", 854, 480)
}

@Serializable
enum class VideoRenderMode(val label: String) {
    LOSSLESS_MULTI_CLIP_REMUX("Lossless Multi-Clip Remux (Fast)"),
    COMPOSITED_TRANSCODE("Composited Render (Multi-Track + Audio Mix)")
}

@Serializable
data class VideoClip(
    val id: String = "vclip_${UUID.randomUUID().toString().take(8)}",
    val sourceFilePath: String,
    val displayName: String,
    val sourceDurationMs: Long,
    val sourceStartMs: Long = 0L,
    val sourceEndMs: Long = sourceDurationMs,
    val timelineStartMs: Long = 0L,
    val rotationDeg: Int = 0,
    val scale: Float = 1f,
    val offsetXRatio: Float = 0f,
    val offsetYRatio: Float = 0f,
    val cropInsetRatio: Float = 0f, // 0..0.35 uniform crop zoom
    val opacity: Float = 1f,        // 0..1
    val blendMode: VideoBlendMode = VideoBlendMode.NORMAL,
    val playbackSpeed: Float = 1f,  // 0.25..4.0
    val muted: Boolean = false,
    val audioLevel: Float = 1f,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val transitionIn: VideoTransitionKind = VideoTransitionKind.NONE,
    val transitionDurationMs: Long = 500L,
    val colorFilter: VideoColorFilter = VideoColorFilter.NONE
) {
    val trimmedDurationMs: Long
        get() {
            val rawSpan = (sourceEndMs - sourceStartMs).coerceAtLeast(100L)
            val spd = playbackSpeed.coerceIn(0.25f, 4.0f)
            return (rawSpan / spd).toLong().coerceAtLeast(100L)
        }

    val timelineEndMs: Long get() = timelineStartMs + trimmedDurationMs
}

@Serializable
data class VideoTrack(
    val id: String = "vtrk_${UUID.randomUUID().toString().take(6)}",
    val name: String = "Video 1",
    val visible: Boolean = true,
    val muted: Boolean = false,
    val locked: Boolean = false,
    val opacity: Float = 1f,
    val blendMode: VideoBlendMode = VideoBlendMode.NORMAL,
    val groupName: String? = null,
    val clips: List<VideoClip> = emptyList()
)

@Serializable
data class VideoAudioClip(
    val id: String = "aclip_${UUID.randomUUID().toString().take(8)}",
    val sourceFilePath: String,
    val displayName: String,
    val sourceDurationMs: Long,
    val sourceStartMs: Long = 0L,
    val sourceEndMs: Long = sourceDurationMs,
    val timelineStartMs: Long = 0L,
    val volume: Float = 1f,
    val pan: Float = 0f,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val muted: Boolean = false
) {
    val trimmedDurationMs: Long get() = (sourceEndMs - sourceStartMs).coerceAtLeast(100L)
    val timelineEndMs: Long get() = timelineStartMs + trimmedDurationMs
}

@Serializable
data class VideoAudioTrack(
    val id: String = "atrk_${UUID.randomUUID().toString().take(6)}",
    val name: String = "Audio 1",
    val muted: Boolean = false,
    val locked: Boolean = false,
    val volume: Float = 1f,
    val pan: Float = 0f,
    val clips: List<VideoAudioClip> = emptyList()
)

@Serializable
data class VideoOverlayItem(
    val id: String = "ovl_${UUID.randomUUID().toString().take(8)}",
    val kind: VideoOverlayKind = VideoOverlayKind.TEXT_TITLE,
    val startMs: Long = 0L,
    val endMs: Long = 3000L,
    val text: String = "Title",
    val imagePath: String? = null,
    val xRatio: Float = 0.5f,
    val yRatio: Float = 0.82f,
    val widthRatio: Float = 0.36f,
    val heightRatio: Float = 0.14f,
    val isEllipse: Boolean = false,
    val scale: Float = 1f,
    val opacity: Float = 1f,
    val colorArgb: Int = 0xFFFFFFFF.toInt()
)

@Serializable
data class VideoOverlayTrack(
    val id: String = "otrk_${UUID.randomUUID().toString().take(6)}",
    val name: String = "Titles & Overlays",
    val visible: Boolean = true,
    val locked: Boolean = false,
    val items: List<VideoOverlayItem> = emptyList()
)

@Serializable
data class VideoExportSettings(
    val resolution: VideoResolutionPreset = VideoResolutionPreset.SOURCE,
    val frameRate: Int = 24,
    val bitrateMbps: Float = 5.0f,
    val muteAllAudio: Boolean = false,
    val allowVideoOnlyFallback: Boolean = false,
    val renderMode: VideoRenderMode = VideoRenderMode.LOSSLESS_MULTI_CLIP_REMUX
)

@Serializable
data class VideoTimelineProject(
    val projectId: String = "vidproj_${UUID.randomUUID().toString().take(8)}",
    val title: String = "Untitled Video Project",
    val videoTracks: List<VideoTrack> = listOf(VideoTrack(id = "v1", name = "Video 1")),
    val audioTracks: List<VideoAudioTrack> = listOf(VideoAudioTrack(id = "a1", name = "Audio 1")),
    val overlayTracks: List<VideoOverlayTrack> = listOf(VideoOverlayTrack(id = "o1", name = "Titles")),
    val selectedClipId: String? = null,
    val selectedOverlayId: String? = null,
    val exportSettings: VideoExportSettings = VideoExportSettings()
) {
    val totalDurationMs: Long
        get() {
            val vMax = videoTracks.flatMap { it.clips }.maxOfOrNull { it.timelineEndMs } ?: 0L
            val aMax = audioTracks.flatMap { it.clips }.maxOfOrNull { it.timelineEndMs } ?: 0L
            val oMax = overlayTracks.flatMap { it.items }.maxOfOrNull { it.endMs } ?: 0L
            return maxOf(vMax, aMax, oMax).coerceAtLeast(1000L)
        }

    fun hasVisualCompositingNeeds(): Boolean {
        val visibleTracksWithClips = videoTracks.count { it.visible && it.clips.isNotEmpty() }
        val hasOverlays = overlayTracks.any { it.visible && it.items.isNotEmpty() }
        val hasTrackComposite = videoTracks.any { t ->
            t.visible && (t.opacity < 0.99f || t.blendMode != VideoBlendMode.NORMAL)
        }
        val hasTransforms = videoTracks.any { t ->
            t.visible && t.clips.any {
                it.cropInsetRatio > 0.01f ||
                    kotlin.math.abs(it.scale - 1f) > 0.02f ||
                    it.opacity < 0.99f ||
                    it.blendMode != VideoBlendMode.NORMAL ||
                    kotlin.math.abs(it.playbackSpeed - 1f) > 0.02f ||
                    it.transitionIn != VideoTransitionKind.NONE ||
                    it.colorFilter != VideoColorFilter.NONE
            }
        }
        return visibleTracksWithClips > 1 ||
            hasOverlays ||
            hasTrackComposite ||
            hasTransforms ||
            exportSettings.resolution != VideoResolutionPreset.SOURCE
    }

    companion object {
        fun fromInitialClip(filePath: String, displayName: String, durationMs: Long): VideoTimelineProject {
            val dur = durationMs.coerceAtLeast(1000L)
            val clip = VideoClip(
                sourceFilePath = filePath,
                displayName = displayName,
                sourceDurationMs = dur,
                sourceStartMs = 0L,
                sourceEndMs = dur,
                timelineStartMs = 0L
            )
            return VideoTimelineProject(
                title = File(filePath).nameWithoutExtension,
                videoTracks = listOf(VideoTrack(id = "v1", name = "Video 1", clips = listOf(clip))),
                selectedClipId = clip.id
            )
        }
    }
}

data class DeviceVideoCodecCapabilities(
    val hasHardwareAvcEncoder: Boolean,
    val hasSoftwareAvcEncoder: Boolean,
    val hasAacEncoder: Boolean,
    val preferredAvcEncoderName: String?,
    val preferredAacEncoderName: String?,
    val maxSupportedWidth: Int = 1920,
    val maxSupportedHeight: Int = 1080,
    val maxSupportedFps: Int = 30
) {
    val canEncodeAvc: Boolean get() = hasHardwareAvcEncoder || hasSoftwareAvcEncoder
}

data class VideoOutputVerificationReport(
    val isValid: Boolean,
    val hasVideoTrack: Boolean,
    val hasAudioTrack: Boolean,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val durationMs: Long = 0L,
    val videoSampleCount: Int = 0,
    val audioSampleCount: Int = 0,
    val timestampsMonotonic: Boolean = true,
    val videoMime: String = "",
    val audioMime: String = "",
    val summary: String = ""
)

data class VideoRenderPreflightReport(
    val canProceed: Boolean,
    val estimatedFrames: Int,
    val fullDurationMs: Long,
    val estimatedOutputBytes: Long,
    val codecs: DeviceVideoCodecCapabilities,
    val blockingReason: String? = null,
    val recommendedResolution: String? = null,
    val warnings: List<String> = emptyList()
)

data class VideoRenderReport(
    val outputFile: File,
    val renderModeUsed: VideoRenderMode,
    val clipCountRendered: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val audioTrackIncluded: Boolean = false,
    val audioMixSummary: String = "",
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val frameRate: Int = 0,
    val layersComposited: Int = 1,
    val decoderEngineUsed: String = "MediaCodec Sequential",
    val verification: VideoOutputVerificationReport? = null,
    val warnings: List<String> = emptyList()
)
