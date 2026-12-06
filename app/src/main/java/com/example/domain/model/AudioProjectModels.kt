package com.example.domain.model

import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
enum class AudioExportFormat(val label: String, val extension: String, val mimeType: String) {
    WAV_16BIT("WAV (Lossless PCM)", "wav", "audio/wav"),
    M4A_AAC("M4A (AAC Compressed)", "m4a", "audio/mp4")
}

@Serializable
data class AudioTrackEffects(
    val gainDb: Float = 0f,
    val normalize: Boolean = false,
    val noiseGateThreshold: Float = 0f, // 0..0.15
    val eqLowDb: Float = 0f,            // -12..+12 dB @ 200Hz
    val eqMidDb: Float = 0f,            // -12..+12 dB @ 1000Hz
    val eqHighDb: Float = 0f,           // -12..+12 dB @ 4000Hz
    val compressorThresholdDb: Float = 0f, // 0 = off, -30..-3 active
    val compressorRatio: Float = 3.0f,     // 1.5..8.0
    val reverbMix: Float = 0f,             // 0..0.6
    val highPassHz: Float = 0f             // 0 = off, 80Hz / 120Hz rumble filter
)

@Serializable
data class AudioTimelineClip(
    val id: String = "aclp_${UUID.randomUUID().toString().take(8)}",
    val sourceFilePath: String,
    val displayName: String,
    val sourceDurationMs: Long,
    val sourceStartMs: Long = 0L,
    val sourceEndMs: Long = sourceDurationMs,
    val timelineStartMs: Long = 0L,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val gainDb: Float = 0f,
    val playbackSpeed: Float = 1.0f,
    val waveformPeaks: List<Float> = emptyList()
) {
    val trimmedDurationMs: Long
        get() = ((sourceEndMs - sourceStartMs).coerceAtLeast(100L) / playbackSpeed.coerceIn(0.25f, 4.0f))
            .toLong()
            .coerceAtLeast(100L)
    val timelineEndMs: Long get() = timelineStartMs + trimmedDurationMs
}

@Serializable
data class AudioAutomationPoint(
    val id: String = "aauto_${UUID.randomUUID().toString().take(6)}",
    val timeMs: Long,
    val volumeMultiplier: Float = 1.0f, // 0..2.0 multiplied with base track volume
    val panOffset: Float = 0.0f         // -1..+1 added to base track pan
)

@Serializable
enum class AudioExportPreset(
    val label: String,
    val format: AudioExportFormat,
    val sampleRate: Int,
    val channels: Int,
    val normalize: Boolean
) {
    STUDIO_LOSSLESS("Studio WAV 48k", AudioExportFormat.WAV_16BIT, 48000, 2, false),
    PODCAST_VOICE("Podcast M4A", AudioExportFormat.M4A_AAC, 44100, 2, true),
    COMPACT_SHARE("Compact Mono", AudioExportFormat.M4A_AAC, 22050, 1, true)
}

@Serializable
data class AudioTrack(
    val id: String = "atrk_${UUID.randomUUID().toString().take(6)}",
    val name: String = "Track 1",
    val volume: Float = 1.0f, // 0..1.5
    val pan: Float = 0.0f,    // -1 (L) .. +1 (R)
    val muted: Boolean = false,
    val solo: Boolean = false,
    val effects: AudioTrackEffects = AudioTrackEffects(),
    val clips: List<AudioTimelineClip> = emptyList(),
    val automationPoints: List<AudioAutomationPoint> = emptyList(),
    val groupName: String? = null
)

@Serializable
data class AudioExportSettings(
    val format: AudioExportFormat = AudioExportFormat.WAV_16BIT,
    val sampleRate: Int = 44100,
    val channels: Int = 2,
    val masterGainDb: Float = 0f,
    val masterNormalize: Boolean = false,
    val masterLimiterEnabled: Boolean = false,
    val masterLimiterCeilingDb: Float = -1.0f
)

@Serializable
data class AudioTimelineProject(
    val projectId: String = "audproj_${UUID.randomUUID().toString().take(8)}",
    val title: String = "Untitled Audio Mix",
    val tracks: List<AudioTrack> = listOf(AudioTrack(id = "t1", name = "Track 1")),
    val selectedTrackId: String = "t1",
    val selectedClipId: String? = null,
    val exportSettings: AudioExportSettings = AudioExportSettings()
) {
    val totalDurationMs: Long
        get() = (tracks.flatMap { it.clips }.maxOfOrNull { it.timelineEndMs } ?: 0L).coerceAtLeast(1000L)

    val selectedTrack: AudioTrack?
        get() = tracks.firstOrNull { it.id == selectedTrackId } ?: tracks.firstOrNull()

    val selectedClip: AudioTimelineClip?
        get() = tracks.flatMap { it.clips }.firstOrNull { it.id == selectedClipId }

    companion object {
        fun fromInitialClip(
            filePath: String,
            displayName: String,
            durationMs: Long,
            waveform: List<Float> = emptyList()
        ): AudioTimelineProject {
            val dur = durationMs.coerceAtLeast(500L)
            val clip = AudioTimelineClip(
                sourceFilePath = filePath,
                displayName = displayName,
                sourceDurationMs = dur,
                sourceStartMs = 0L,
                sourceEndMs = dur,
                timelineStartMs = 0L,
                waveformPeaks = waveform
            )
            return AudioTimelineProject(
                title = File(filePath).nameWithoutExtension,
                tracks = listOf(AudioTrack(id = "t1", name = "Track 1", clips = listOf(clip))),
                selectedTrackId = "t1",
                selectedClipId = clip.id
            )
        }
    }
}

data class AudioMixReport(
    val outputFile: File,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val peakAmplitude: Float,
    val peakDbFs: Float,
    val clippedSampleCount: Int,
    val warnings: List<String> = emptyList(),
    val rmsDbFs: Float = -60f
)
