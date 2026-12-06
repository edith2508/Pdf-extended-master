package com.example.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.example.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

data class MixedPcmResult(
    val pcm: PcmAudioBuffer,
    val peakAmplitude: Float,
    val peakDbFs: Float,
    val clippedSampleCount: Int,
    val warnings: List<String> = emptyList(),
    val rmsDbFs: Float = -60f
)

/**
 * Genuine Multi-Track Audio Studio DAW & DSP Engine for Forge Studio 2.4.
 * - Multi-track timeline editing (add/remove tracks, import/trim/split/move/delete clips, mute/solo/volume/pan).
 * - Deterministic pure-Kotlin 16-bit PCM DSP chain (fades, noise gate, 3-band biquad EQ, dynamic range compressor, multi-tap reverb, sample rate & channel conversion).
 * - Multi-track stereo/mono mixing with clipping telemetry and WAV + M4A/AAC export.
 */
class AudioMultitrackEngine(
    private val baseAudioEngine: AudioStudioEngine = AudioStudioEngine(),
    private val resourceManager: MediaResourceManager? = null
) {

    // ---- Timeline Operations ----

    fun addTrack(project: AudioTimelineProject, name: String? = null): AudioTimelineProject {
        val nextNum = project.tracks.size + 1
        val track = AudioTrack(name = name?.ifBlank { "Track $nextNum" } ?: "Track $nextNum")
        return project.copy(tracks = project.tracks + track, selectedTrackId = track.id)
    }

    fun toggleAudioTrackGroupMute(project: AudioTimelineProject, groupName: String): AudioTimelineProject {
        val groupTracks = project.tracks.filter { it.groupName == groupName }
        if (groupTracks.isEmpty()) return project
        val nextMuted = groupTracks.any { !it.muted }
        return project.copy(
            tracks = project.tracks.map { if (it.groupName == groupName) it.copy(muted = nextMuted) else it }
        )
    }

    /**
     * Genuine 1st-order RC high-pass rumble filter (per-channel) for removing sub-bass hum and plosives.
     */
    fun applyHighPassPcm(pcm: PcmAudioBuffer, cutoffHz: Float): PcmAudioBuffer {
        if (cutoffHz < 15f || pcm.samples.isEmpty()) return pcm
        val dt = 1.0 / pcm.sampleRate.coerceAtLeast(8000)
        val rc = 1.0 / (2.0 * PI * cutoffHz.toDouble())
        val alpha = (rc / (rc + dt)).toFloat()
        val ch = pcm.channels.coerceAtLeast(1)
        val out = ShortArray(pcm.samples.size)
        val prevIn = FloatArray(ch)
        val prevOut = FloatArray(ch)
        for (frame in 0 until pcm.frameCount) {
            val base = frame * ch
            for (c in 0 until ch) {
                val x = pcm.samples[base + c] / 32768f
                val y = alpha * (prevOut[c] + x - prevIn[c])
                prevIn[c] = x
                prevOut[c] = y
                out[base + c] = (y.coerceIn(-1f, 1f) * 32767f).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return PcmAudioBuffer(pcm.sampleRate, pcm.channels, out)
    }

    /**
     * Smooth envelope brickwall peak limiter preventing digital clipping above ceilingDb.
     */
    fun applyPeakLimiterInPlace(
        mixBus: FloatArray,
        sampleRate: Int,
        channels: Int,
        ceilingDb: Float = -1.0f
    ) {
        if (mixBus.isEmpty()) return
        val ceiling = 10.0.pow(ceilingDb.coerceIn(-6f, -0.1f) / 20.0).toFloat()
        val ch = channels.coerceAtLeast(1)
        val frames = mixBus.size / ch
        val releaseCoeff = exp(-1.0 / (0.045 * sampleRate.coerceAtLeast(8000))).toFloat()
        var gain = 1.0f
        for (f in 0 until frames) {
            val base = f * ch
            var framePeak = 0f
            for (c in 0 until ch) {
                val a = abs(mixBus[base + c])
                if (a > framePeak) framePeak = a
            }
            val desiredGain = if (framePeak > ceiling) ceiling / framePeak else 1.0f
            gain = if (desiredGain < gain) {
                desiredGain
            } else {
                releaseCoeff * gain + (1f - releaseCoeff) * desiredGain
            }
            for (c in 0 until ch) {
                mixBus[base + c] = (mixBus[base + c] * gain).coerceIn(-ceiling, ceiling)
            }
        }
    }

    fun removeTrack(project: AudioTimelineProject, trackId: String): AudioTimelineProject {
        if (project.tracks.size <= 1) return project
        val remaining = project.tracks.filterNot { it.id == trackId }
        val nextTrackId = if (project.selectedTrackId == trackId) remaining.first().id else project.selectedTrackId
        val remainingClipIds = remaining.flatMap { it.clips }.map { it.id }.toSet()
        val nextClipId = project.selectedClipId?.takeIf { it in remainingClipIds }
        return project.copy(tracks = remaining, selectedTrackId = nextTrackId, selectedClipId = nextClipId)
    }

    fun addClipToTrack(
        project: AudioTimelineProject,
        trackId: String,
        sourceFilePath: String,
        displayName: String,
        durationMs: Long,
        timelineStartMs: Long? = null,
        waveformPeaks: List<Float> = emptyList()
    ): AudioTimelineProject {
        val target = project.tracks.firstOrNull { it.id == trackId } ?: project.tracks.first()
        val startMs = (timelineStartMs ?: (target.clips.maxOfOrNull { it.timelineEndMs } ?: 0L)).coerceAtLeast(0L)
        val dur = durationMs.coerceAtLeast(250L)
        val clip = AudioTimelineClip(
            sourceFilePath = sourceFilePath,
            displayName = displayName,
            sourceDurationMs = dur,
            sourceStartMs = 0L,
            sourceEndMs = dur,
            timelineStartMs = startMs,
            waveformPeaks = waveformPeaks
        )
        return project.copy(
            tracks = project.tracks.map { t ->
                if (t.id == target.id) t.copy(clips = (t.clips + clip).sortedBy { it.timelineStartMs }) else t
            },
            selectedTrackId = target.id,
            selectedClipId = clip.id
        )
    }

    fun updateTrack(project: AudioTimelineProject, trackId: String, transform: (AudioTrack) -> AudioTrack): AudioTimelineProject =
        project.copy(tracks = project.tracks.map { if (it.id == trackId) transform(it) else it })

    fun updateTrackEffects(
        project: AudioTimelineProject,
        trackId: String,
        transform: (AudioTrackEffects) -> AudioTrackEffects
    ): AudioTimelineProject = updateTrack(project, trackId) { it.copy(effects = transform(it.effects)) }

    fun updateClip(
        project: AudioTimelineProject,
        clipId: String,
        transform: (AudioTimelineClip) -> AudioTimelineClip
    ): AudioTimelineProject = project.copy(
        tracks = project.tracks.map { t ->
            t.copy(clips = t.clips.map { c -> if (c.id == clipId) transform(c) else c }.sortedBy { it.timelineStartMs })
        }
    )

    fun trimClip(
        project: AudioTimelineProject,
        clipId: String,
        newSourceStartMs: Long,
        newSourceEndMs: Long
    ): AudioTimelineProject = updateClip(project, clipId) { clip ->
        val s = newSourceStartMs.coerceIn(0L, (clip.sourceDurationMs - 150L).coerceAtLeast(0L))
        val e = newSourceEndMs.coerceIn((s + 150L).coerceAtMost(clip.sourceDurationMs), clip.sourceDurationMs)
        clip.copy(sourceStartMs = s, sourceEndMs = e)
    }

    fun moveClip(project: AudioTimelineProject, clipId: String, newTimelineStartMs: Long): AudioTimelineProject =
        updateClip(project, clipId) { it.copy(timelineStartMs = newTimelineStartMs.coerceAtLeast(0L)) }

    fun splitClipAt(project: AudioTimelineProject, clipId: String, playheadMs: Long): AudioTimelineProject {
        var newSecondId: String? = null
        val updatedTracks = project.tracks.map { track ->
            val idx = track.clips.indexOfFirst { it.id == clipId }
            if (idx < 0) return@map track
            val clip = track.clips[idx]
            val relMs = playheadMs - clip.timelineStartMs
            if (relMs <= 150L || relMs >= clip.trimmedDurationMs - 150L) return@map track

            val splitSrcMs = clip.sourceStartMs + relMs
            val ratio = relMs.toFloat() / clip.trimmedDurationMs.toFloat()
            val wfSplit = (clip.waveformPeaks.size * ratio).roundToInt().coerceIn(0, clip.waveformPeaks.size)

            val first = clip.copy(
                sourceEndMs = splitSrcMs,
                fadeOutMs = 0L,
                waveformPeaks = if (clip.waveformPeaks.isNotEmpty()) clip.waveformPeaks.take(wfSplit.coerceAtLeast(1)) else emptyList()
            )
            val second = clip.copy(
                id = "aclp_${System.nanoTime()}",
                sourceStartMs = splitSrcMs,
                timelineStartMs = playheadMs,
                fadeInMs = 0L,
                waveformPeaks = if (clip.waveformPeaks.isNotEmpty()) clip.waveformPeaks.drop(wfSplit).ifEmpty { listOf(0.1f) } else emptyList()
            )
            newSecondId = second.id
            val mutable = track.clips.toMutableList()
            mutable[idx] = first
            mutable.add(idx + 1, second)
            track.copy(clips = mutable)
        }
        return project.copy(tracks = updatedTracks, selectedClipId = newSecondId ?: project.selectedClipId)
    }

    fun deleteClip(project: AudioTimelineProject, clipId: String): AudioTimelineProject {
        val updated = project.tracks.map { t -> t.copy(clips = t.clips.filterNot { it.id == clipId }) }
        val nextClip = updated.flatMap { it.clips }.firstOrNull()?.id
        return project.copy(tracks = updated, selectedClipId = nextClip)
    }

    // ---- Pure JVM-Testable PCM DSP Processors ----

    fun applyFadesPcm(pcm: PcmAudioBuffer, fadeInMs: Long, fadeOutMs: Long): PcmAudioBuffer {
        if (fadeInMs <= 0L && fadeOutMs <= 0L) return pcm
        val frames = pcm.frameCount
        if (frames <= 0) return pcm
        val inFrames = ((fadeInMs.coerceAtLeast(0L) * pcm.sampleRate) / 1000L).toInt().coerceAtMost(frames)
        val outFrames = ((fadeOutMs.coerceAtLeast(0L) * pcm.sampleRate) / 1000L).toInt().coerceAtMost(frames)
        val out = pcm.samples.copyOf()
        for (f in 0 until frames) {
            var env = 1f
            if (inFrames > 0 && f < inFrames) {
                env *= f.toFloat() / inFrames.toFloat()
            }
            if (outFrames > 0 && f >= frames - outFrames) {
                env *= (frames - 1 - f).coerceAtLeast(0).toFloat() / outFrames.toFloat()
            }
            if (env < 0.999f) {
                for (c in 0 until pcm.channels) {
                    val idx = f * pcm.channels + c
                    out[idx] = (out[idx] * env).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
        }
        return pcm.copy(samples = out)
    }

    /**
     * Noise Reduction Gate with smooth attack/release envelope to attenuate background floor below threshold.
     */
    fun applyNoiseGatePcm(pcm: PcmAudioBuffer, thresholdRatio: Float): PcmAudioBuffer {
        val threshold = thresholdRatio.coerceIn(0f, 0.25f)
        if (threshold <= 0.001f || pcm.samples.isEmpty()) return pcm
        val frames = pcm.frameCount
        val out = ShortArray(pcm.samples.size)
        var env = 0f
        var gateGain = 1f
        val attackCoeff = 0.25f
        val releaseCoeff = 0.008f
        val floorGain = 0.08f // Attenuates background noise ~-22 dB instead of harsh digital clicks

        for (f in 0 until frames) {
            var framePeak = 0f
            for (c in 0 until pcm.channels) {
                val a = abs(pcm.samples[f * pcm.channels + c].toFloat()) / 32768f
                if (a > framePeak) framePeak = a
            }
            env = if (framePeak > env) env + (framePeak - env) * 0.3f else env * 0.995f
            val targetGain = if (env >= threshold) 1f else floorGain
            gateGain += (targetGain - gateGain) * (if (targetGain > gateGain) attackCoeff else releaseCoeff)
            for (c in 0 until pcm.channels) {
                val idx = f * pcm.channels + c
                out[idx] = (pcm.samples[idx] * gateGain).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return pcm.copy(samples = out)
    }

    /**
     * Real 3-Band Biquad Equalizer: Low Shelf (200Hz), Mid Peaking (1000Hz), High Shelf (4000Hz).
     */
    fun applyThreeBandEqPcm(pcm: PcmAudioBuffer, lowDb: Float, midDb: Float, highDb: Float): PcmAudioBuffer {
        if (abs(lowDb) < 0.2f && abs(midDb) < 0.2f && abs(highDb) < 0.2f) return pcm
        val sr = pcm.sampleRate.toDouble().coerceAtLeast(8000.0)
        val lowBiquad = if (abs(lowDb) >= 0.2f) createShelfBiquad(sr, 200.0, lowDb.toDouble(), isHighShelf = false) else null
        val midBiquad = if (abs(midDb) >= 0.2f) createPeakingBiquad(sr, 1000.0, 1.0, midDb.toDouble()) else null
        val highBiquad = if (abs(highDb) >= 0.2f) createShelfBiquad(sr, min(4000.0, sr * 0.4), highDb.toDouble(), isHighShelf = true) else null

        val frames = pcm.frameCount
        val ch = pcm.channels
        val out = ShortArray(pcm.samples.size)
        val filtersPerChannel = Array(ch) {
            listOfNotNull(lowBiquad?.copyState(), midBiquad?.copyState(), highBiquad?.copyState())
        }

        for (f in 0 until frames) {
            for (c in 0 until ch) {
                val idx = f * ch + c
                var x = pcm.samples[idx].toDouble() / 32768.0
                for (bq in filtersPerChannel[c]) {
                    x = bq.process(x)
                }
                out[idx] = (x * 32767.0).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return pcm.copy(samples = out)
    }

    /**
     * Real Dynamic Range Compressor with soft envelope follower and automatic makeup gain.
     */
    fun applyCompressorPcm(pcm: PcmAudioBuffer, thresholdDb: Float, ratio: Float): PcmAudioBuffer {
        if (thresholdDb >= -0.5f || ratio <= 1.05f) return pcm
        val threshLinear = 10.0.pow(thresholdDb / 20.0).toFloat().coerceIn(0.01f, 0.99f)
        val clampedRatio = ratio.coerceIn(1.2f, 10f)
        // Mild makeup gain to keep compressed signal lively
        val makeup = 10.0.pow((-thresholdDb * (1f - 1f / clampedRatio) * 0.35f) / 20.0).toFloat().coerceIn(1f, 3.0f)

        val frames = pcm.frameCount
        val ch = pcm.channels
        val out = ShortArray(pcm.samples.size)
        var env = 0f

        for (f in 0 until frames) {
            var peak = 0f
            for (c in 0 until ch) {
                val a = abs(pcm.samples[f * ch + c].toFloat()) / 32768f
                if (a > peak) peak = a
            }
            env = if (peak > env) env + (peak - env) * 0.2f else env * 0.996f
            val gain = if (env > threshLinear) {
                val overDb = (20.0 * log10((env / threshLinear).toDouble())).toFloat()
                val reducedDb = overDb * (1f - 1f / clampedRatio)
                10.0.pow((-reducedDb / 20.0).toDouble()).toFloat()
            } else 1f

            val totalGain = gain * makeup
            for (c in 0 until ch) {
                val idx = f * ch + c
                out[idx] = (pcm.samples[idx] * totalGain).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return pcm.copy(samples = out)
    }

    /**
     * Multi-tap Schroeder-inspired feedback delay reverb.
     */
    fun applyReverbPcm(pcm: PcmAudioBuffer, mix: Float): PcmAudioBuffer {
        val wet = mix.coerceIn(0f, 0.7f)
        if (wet <= 0.01f || pcm.samples.isEmpty()) return pcm
        val dry = 1f - wet * 0.45f
        val sr = pcm.sampleRate
        val tapMs = listOf(29, 37, 43, 53)
        val tapDelays = tapMs.map { ((it * sr) / 1000).coerceAtLeast(1) }
        val tapDecays = floatArrayOf(0.55f, 0.48f, 0.42f, 0.36f)
        val ch = pcm.channels
        val frames = pcm.frameCount
        val out = ShortArray(pcm.samples.size)

        for (c in 0 until ch) {
            val buffers = tapDelays.map { FloatArray(it) }
            val indices = IntArray(tapDelays.size)
            for (f in 0 until frames) {
                val idx = f * ch + c
                val input = pcm.samples[idx].toFloat() / 32768f
                var wetSum = 0f
                for (t in tapDelays.indices) {
                    val buf = buffers[t]
                    val pos = indices[t]
                    val delayed = buf[pos]
                    buf[pos] = input + delayed * tapDecays[t]
                    indices[t] = (pos + 1) % buf.size
                    wetSum += delayed
                }
                val combined = input * dry + (wetSum / tapDelays.size) * wet
                out[idx] = (combined * 32767f).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return pcm.copy(samples = out)
    }

    fun convertSampleRateAndChannels(pcm: PcmAudioBuffer, targetSampleRate: Int, targetChannels: Int): PcmAudioBuffer {
        val outRate = targetSampleRate.coerceIn(8000, 96000)
        val outCh = targetChannels.coerceIn(1, 2)
        var cur = pcm
        if (cur.channels != outCh) {
            val frames = cur.frameCount
            val out = ShortArray(frames * outCh)
            for (f in 0 until frames) {
                val mono = if (cur.channels == 1) {
                    cur.samples[f]
                } else {
                    var sum = 0
                    for (c in 0 until cur.channels) sum += cur.samples[f * cur.channels + c]
                    (sum / cur.channels).toShort()
                }
                for (c in 0 until outCh) out[f * outCh + c] = mono
            }
            cur = PcmAudioBuffer(cur.sampleRate, outCh, out)
        }
        if (cur.sampleRate != outRate && cur.sampleRate > 0) {
            val factor = cur.sampleRate.toFloat() / outRate.toFloat()
            val srcFrames = cur.frameCount
            val dstFrames = (srcFrames / factor).roundToInt().coerceAtLeast(1)
            val out = ShortArray(dstFrames * cur.channels)
            for (f in 0 until dstFrames) {
                val srcPos = f * factor
                val i0 = srcPos.toInt().coerceIn(0, (srcFrames - 1).coerceAtLeast(0))
                val i1 = (i0 + 1).coerceAtMost((srcFrames - 1).coerceAtLeast(0))
                val frac = srcPos - i0
                for (c in 0 until cur.channels) {
                    val s0 = cur.samples[i0 * cur.channels + c].toFloat()
                    val s1 = cur.samples[i1 * cur.channels + c].toFloat()
                    out[f * cur.channels + c] = (s0 + (s1 - s0) * frac).roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
            cur = PcmAudioBuffer(outRate, cur.channels, out)
        }
        return cur
    }

    /**
     * Resamples PCM audio to match [speed] (0.25x..4.0x), shortening duration for speed > 1.0
     * and lengthening duration for speed < 1.0 so audio stays synchronized with sped-up/slowed video clips.
     */
    fun applyPlaybackSpeedPcm(pcm: PcmAudioBuffer, speed: Float): PcmAudioBuffer {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        if (abs(clamped - 1.0f) <= 0.01f || pcm.frameCount <= 1) return pcm
        val srcFrames = pcm.frameCount
        val ch = pcm.channels.coerceAtLeast(1)
        val dstFrames = (srcFrames / clamped).roundToInt().coerceAtLeast(1)
        val out = ShortArray(dstFrames * ch)
        for (f in 0 until dstFrames) {
            val srcPos = f * clamped
            val i0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
            val i1 = (i0 + 1).coerceAtMost(srcFrames - 1)
            val frac = srcPos - i0
            for (c in 0 until ch) {
                val s0 = pcm.samples[i0 * ch + c].toFloat()
                val s1 = pcm.samples[i1 * ch + c].toFloat()
                out[f * ch + c] = (s0 + (s1 - s0) * frac).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return PcmAudioBuffer(pcm.sampleRate, ch, out)
    }

    // ---- Automation Keyframes (Volume & Pan Envelopes) ----

    fun addAutomationPoint(
        project: AudioTimelineProject,
        trackId: String,
        timeMs: Long,
        volumeMultiplier: Float,
        panOffset: Float = 0f
    ): AudioTimelineProject {
        val clampedTime = timeMs.coerceAtLeast(0L)
        val clampedVol = volumeMultiplier.coerceIn(0f, 2f)
        val clampedPan = panOffset.coerceIn(-1f, 1f)
        return updateTrack(project, trackId) { track ->
            val filtered = track.automationPoints.filterNot { abs(it.timeMs - clampedTime) < 100L }
            val updated = (filtered + AudioAutomationPoint(
                timeMs = clampedTime,
                volumeMultiplier = clampedVol,
                panOffset = clampedPan
            )).sortedBy { it.timeMs }
            track.copy(automationPoints = updated)
        }
    }

    fun clearTrackAutomation(project: AudioTimelineProject, trackId: String): AudioTimelineProject =
        updateTrack(project, trackId) { it.copy(automationPoints = emptyList()) }

    /**
     * Evaluates linearly interpolated (volumeMultiplier, panOffset) at [timeMs] for a sorted
     * list of [AudioAutomationPoint]s. Returns (1f, 0f) when no automation keyframes exist.
     */
    fun evaluateTrackAutomation(
        points: List<AudioAutomationPoint>,
        timeMs: Long
    ): Pair<Float, Float> {
        if (points.isEmpty()) return 1f to 0f
        val sorted = if (points.size <= 1) points else points.sortedBy { it.timeMs }
        if (timeMs <= sorted.first().timeMs) {
            return sorted.first().volumeMultiplier.coerceIn(0f, 2f) to sorted.first().panOffset.coerceIn(-1f, 1f)
        }
        if (timeMs >= sorted.last().timeMs) {
            return sorted.last().volumeMultiplier.coerceIn(0f, 2f) to sorted.last().panOffset.coerceIn(-1f, 1f)
        }
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (timeMs in a.timeMs..b.timeMs) {
                val span = (b.timeMs - a.timeMs).coerceAtLeast(1L).toFloat()
                val t = ((timeMs - a.timeMs).toFloat() / span).coerceIn(0f, 1f)
                val vol = (a.volumeMultiplier + (b.volumeMultiplier - a.volumeMultiplier) * t).coerceIn(0f, 2f)
                val pan = (a.panOffset + (b.panOffset - a.panOffset) * t).coerceIn(-1f, 1f)
                return vol to pan
            }
        }
        return 1f to 0f
    }

    // ---- Real Multi-Track Mixing & Export ----

    suspend fun mixProjectToPcm(
        project: AudioTimelineProject,
        targetSampleRate: Int = project.exportSettings.sampleRate,
        targetChannels: Int = project.exportSettings.channels,
        onProgress: (Float, String) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): Result<MixedPcmResult> = withContext(Dispatchers.IO) {
        runCatching {
            val outRate = targetSampleRate.coerceIn(16000, 48000)
            val outCh = targetChannels.coerceIn(1, 2)
            val anySolo = project.tracks.any { it.solo }
            val activeTracks = project.tracks.filter { track ->
                track.clips.isNotEmpty() && !track.muted && (!anySolo || track.solo)
            }
            require(activeTracks.isNotEmpty()) { "No unmuted audio tracks with clips to mix." }

            val totalDurationMs = activeTracks.flatMap { it.clips }.maxOfOrNull { it.timelineEndMs } ?: 0L
            require(totalDurationMs > 0L) { "Audio timeline is empty." }

            val totalFrames = ((totalDurationMs * outRate) / 1000L).toInt().coerceAtLeast(1)
            val mixBus = FloatArray(totalFrames * outCh)
            val warnings = mutableListOf<String>()

            activeTracks.forEachIndexed { tIdx, track ->
                if (isCancelled()) error("Audio mix cancelled by user.")
                onProgress(tIdx.toFloat() / activeTracks.size.toFloat() * 0.8f, "Mixing ${track.name}…")

                // Constant-power pan law for stereo
                val basePan = track.pan.coerceIn(-1f, 1f)
                val basePanAngle = ((basePan + 1f) * 0.25f * PI).toFloat()
                val baseLeftPan = if (outCh == 2) cos(basePanAngle) * SQRT2_F else 1f
                val baseRightPan = if (outCh == 2) sin(basePanAngle) * SQRT2_F else 1f
                val trackVol = track.volume.coerceIn(0f, 2f)
                val sortedAuto = track.automationPoints.sortedBy { it.timeMs }
                val hasAuto = sortedAuto.isNotEmpty()

                track.clips.forEach { clip ->
                    if (isCancelled()) error("Audio mix cancelled by user.")
                    val srcFile = File(clip.sourceFilePath)
                    if (!srcFile.exists()) {
                        warnings += "Skipped missing audio clip: ${clip.displayName}"
                        return@forEach
                    }
                    var pcm = baseAudioEngine.decodeToPcm16(srcFile).getOrThrow()
                    val endMs = clip.sourceEndMs.coerceAtMost(pcm.durationMs).coerceAtLeast(clip.sourceStartMs + 50L)
                    if (clip.sourceStartMs > 0L || endMs < pcm.durationMs) {
                        pcm = baseAudioEngine.trimPcm(pcm, clip.sourceStartMs, endMs)
                    }
                    if (abs(clip.playbackSpeed - 1.0f) > 0.01f) {
                        pcm = applyPlaybackSpeedPcm(pcm, clip.playbackSpeed)
                    }
                    if (abs(clip.gainDb) > 0.1f) pcm = baseAudioEngine.applyGainPcm(pcm, clip.gainDb)
                    if (clip.fadeInMs > 0L || clip.fadeOutMs > 0L) {
                        pcm = applyFadesPcm(pcm, clip.fadeInMs, clip.fadeOutMs)
                    }

                    // Per-track DSP chain
                    val fx = track.effects
                    if (fx.highPassHz >= 20f) pcm = applyHighPassPcm(pcm, fx.highPassHz)
                    if (fx.noiseGateThreshold > 0.002f) pcm = applyNoiseGatePcm(pcm, fx.noiseGateThreshold)
                    if (abs(fx.eqLowDb) >= 0.2f || abs(fx.eqMidDb) >= 0.2f || abs(fx.eqHighDb) >= 0.2f) {
                        pcm = applyThreeBandEqPcm(pcm, fx.eqLowDb, fx.eqMidDb, fx.eqHighDb)
                    }
                    if (fx.compressorThresholdDb < -0.5f) pcm = applyCompressorPcm(pcm, fx.compressorThresholdDb, fx.compressorRatio)
                    if (fx.reverbMix > 0.01f) pcm = applyReverbPcm(pcm, fx.reverbMix)
                    if (abs(fx.gainDb) > 0.1f) pcm = baseAudioEngine.applyGainPcm(pcm, fx.gainDb)
                    if (fx.normalize) pcm = baseAudioEngine.normalizePcm(pcm)

                    // Conform to master mix bus format
                    pcm = convertSampleRateAndChannels(pcm, outRate, outCh)

                    val startFrame = ((clip.timelineStartMs * outRate) / 1000L).toInt().coerceAtLeast(0)
                    val framesToMix = min(pcm.frameCount, (totalFrames - startFrame).coerceAtLeast(0))
                    var curVol = trackVol
                    var curLeftPan = baseLeftPan
                    var curRightPan = baseRightPan
                    for (f in 0 until framesToMix) {
                        if (hasAuto && (f and 63) == 0) {
                            val globalTimeMs = ((startFrame + f).toLong() * 1000L) / outRate.toLong()
                            val (autoVol, autoPan) = evaluateTrackAutomation(sortedAuto, globalTimeMs)
                            curVol = (trackVol * autoVol).coerceIn(0f, 3f)
                            if (outCh == 2) {
                                val effPan = (basePan + autoPan).coerceIn(-1f, 1f)
                                val angle = ((effPan + 1f) * 0.25f * PI).toFloat()
                                curLeftPan = cos(angle) * SQRT2_F
                                curRightPan = sin(angle) * SQRT2_F
                            }
                        }
                        val dstBase = (startFrame + f) * outCh
                        val srcBase = f * outCh
                        if (outCh == 1) {
                            mixBus[dstBase] += (pcm.samples[srcBase] / 32768f) * curVol
                        } else {
                            mixBus[dstBase] += (pcm.samples[srcBase] / 32768f) * curVol * curLeftPan
                            mixBus[dstBase + 1] += (pcm.samples[srcBase + 1] / 32768f) * curVol * curRightPan
                        }
                    }
                }
            }

            if (isCancelled()) error("Audio mix cancelled by user.")
            onProgress(0.85f, "Applying master bus & clipping analysis…")

            val masterMult = 10.0.pow(project.exportSettings.masterGainDb / 20.0).toFloat()
            var peak = 0f
            for (i in mixBus.indices) {
                mixBus[i] *= masterMult
                val a = abs(mixBus[i])
                if (a > peak) peak = a
            }

            if (project.exportSettings.masterNormalize && peak > 0.0005f) {
                val normScale = 0.94f / peak
                for (i in mixBus.indices) mixBus[i] *= normScale
                peak = 0.94f
            }

            if (project.exportSettings.masterLimiterEnabled) {
                applyPeakLimiterInPlace(
                    mixBus = mixBus,
                    sampleRate = outRate,
                    channels = outCh,
                    ceilingDb = project.exportSettings.masterLimiterCeilingDb
                )
                peak = 0f
                for (i in mixBus.indices) {
                    val a = abs(mixBus[i])
                    if (a > peak) peak = a
                }
            }

            var clippedCount = 0
            var sumSquares = 0.0
            val outSamples = ShortArray(mixBus.size) { i ->
                val v = mixBus[i]
                if (v > 1.0f || v < -1.0f) clippedCount++
                val clamped = v.coerceIn(-1f, 1f)
                sumSquares += clamped.toDouble() * clamped.toDouble()
                (clamped * 32767f).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            if (clippedCount > 0) {
                warnings += "Detected $clippedCount clipped sample(s). Reduce master gain or enable Master Normalize/Limiter."
            }
            val peakDb = if (peak > 1e-6f) (20.0 * log10(peak.toDouble())).toFloat() else -96f
            val rms = if (mixBus.isNotEmpty()) sqrt(sumSquares / mixBus.size.toDouble()) else 0.0
            val rmsDb = if (rms > 1e-6) (20.0 * log10(rms)).toFloat() else -96f

            MixedPcmResult(
                pcm = PcmAudioBuffer(outRate, outCh, outSamples),
                peakAmplitude = peak,
                peakDbFs = peakDb,
                clippedSampleCount = clippedCount,
                warnings = warnings,
                rmsDbFs = rmsDb
            )
        }
    }

    suspend fun exportProject(
        project: AudioTimelineProject,
        outputFile: File,
        settings: AudioExportSettings = project.exportSettings,
        onProgress: (Float, String) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): Result<AudioMixReport> = withContext(Dispatchers.IO) {
        runCatching {
            val estBytes = ((project.totalDurationMs / 1000L).coerceAtLeast(1L) * settings.sampleRate * settings.channels * 2L)
            val preflight = resourceManager?.checkStoragePreflight(outputFile.parentFile ?: outputFile, estBytes)
            if (preflight != null && !preflight.hasEnoughSpace) error(preflight.message)

            val mixed = mixProjectToPcm(
                project = project.copy(exportSettings = settings),
                targetSampleRate = settings.sampleRate,
                targetChannels = settings.channels,
                onProgress = onProgress,
                isCancelled = isCancelled
            ).getOrThrow()

            if (isCancelled()) error("Audio export cancelled by user.")
            onProgress(0.92f, "Writing ${settings.format.label}…")

            when (settings.format) {
                AudioExportFormat.WAV_16BIT -> {
                    baseAudioEngine.writeWavPcm(mixed.pcm, outputFile)
                }
                AudioExportFormat.M4A_AAC -> {
                    encodePcmToM4aAac(mixed.pcm, outputFile, isCancelled)
                }
            }
            onProgress(1f, "Completed")

            AudioMixReport(
                outputFile = outputFile,
                durationMs = mixed.pcm.durationMs,
                sampleRate = mixed.pcm.sampleRate,
                channels = mixed.pcm.channels,
                peakAmplitude = mixed.peakAmplitude,
                peakDbFs = mixed.peakDbFs,
                clippedSampleCount = mixed.clippedSampleCount,
                warnings = mixed.warnings,
                rmsDbFs = mixed.rmsDbFs
            )
        }.onFailure {
            runCatching { if (outputFile.exists()) outputFile.delete() }
        }
    }

    private fun encodePcmToM4aAac(pcm: PcmAudioBuffer, outputFile: File, isCancelled: () -> Boolean) {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, pcm.sampleRate, pcm.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, if (pcm.channels == 2) 192_000 else 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            codec = runCatching { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC) }
                .getOrElse { error("AAC hardware encoder is unavailable on this device. Export as WAV instead.") }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            var muxerStarted = false

            val pcmBytes = ByteArray(pcm.samples.size * 2)
            ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm.samples)

            val info = MediaCodec.BufferInfo()
            var readOffset = 0
            var inputDone = false
            var outputDone = false
            var totalFramesFed = 0L

            while (!outputDone) {
                if (isCancelled()) error("AAC export cancelled by user.")
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        val remaining = pcmBytes.size - readOffset
                        if (remaining <= 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, (totalFramesFed * 1_000_000L) / pcm.sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val chunk = min(remaining, inBuf.capacity())
                            inBuf.put(pcmBytes, readOffset, chunk)
                            val ptsUs = (totalFramesFed * 1_000_000L) / pcm.sampleRate
                            codec.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0)
                            readOffset += chunk
                            totalFramesFed += chunk / (pcm.channels * 2L)
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && muxerStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, outBuf, info)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                }
            }
            if (muxerStarted) muxer.stop()
        } finally {
            runCatching { codec?.stop(); codec?.release() }
            runCatching { muxer?.release() }
        }
    }

    // ---- Biquad Filter Helpers ----

    private class BiquadFilter(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun copyState() = BiquadFilter(b0, b1, b2, a1, a2)

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    private fun createPeakingBiquad(sampleRate: Double, freq: Double, q: Double, gainDb: Double): BiquadFilter {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW0
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha / a
        return BiquadFilter(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    private fun createShelfBiquad(sampleRate: Double, freq: Double, gainDb: Double, isHighShelf: Boolean): BiquadFilter {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / 2.0 * sqrt(2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        return if (!isHighShelf) {
            val b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
            val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
            val b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
            val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
            val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
            val a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
            BiquadFilter(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
        } else {
            val b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
            val b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
            val b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
            val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
            val a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
            val a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
            BiquadFilter(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
        }
    }

    companion object {
        private const val SQRT2_F = 1.4142135f
    }
}
