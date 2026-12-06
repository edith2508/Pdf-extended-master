package com.example.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

data class PcmAudioBuffer(
    val sampleRate: Int,
    val channels: Int,
    val samples: ShortArray // interleaved 16-bit signed PCM
) {
    val frameCount: Int get() = if (channels > 0) samples.size / channels else 0
    val durationMs: Long get() = if (sampleRate > 0) (frameCount * 1000L) / sampleRate else 0L
}

data class AudioMetadataReport(
    val fileName: String,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val bitrateBps: Long,
    val sizeBytes: Long
)

class AudioStudioEngine {

    suspend fun inspectAudio(file: File): Result<AudioMetadataReport> = withContext(Dispatchers.IO) {
        runCatching {
            if (file.extension.equals("wav", ignoreCase = true)) {
                val pcm = readWavPcm(file)
                return@runCatching AudioMetadataReport(
                    fileName = file.name,
                    durationMs = pcm.durationMs,
                    sampleRate = pcm.sampleRate,
                    channels = pcm.channels,
                    bitrateBps = pcm.sampleRate.toLong() * pcm.channels * 16L,
                    sizeBytes = file.length()
                )
            }
            val retriever = MediaMetadataRetriever()
            val extractor = MediaExtractor()
            try {
                retriever.setDataSource(file.absolutePath)
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
                var sampleRate = 44100
                var channels = 1
                runCatching {
                    extractor.setDataSource(file.absolutePath)
                    for (i in 0 until extractor.trackCount) {
                        val fmt = extractor.getTrackFormat(i)
                        if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                            if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            break
                        }
                    }
                }
                AudioMetadataReport(
                    fileName = file.name,
                    durationMs = duration,
                    sampleRate = sampleRate,
                    channels = channels,
                    bitrateBps = bitrate,
                    sizeBytes = file.length()
                )
            } finally {
                runCatching { retriever.release() }
                runCatching { extractor.release() }
            }
        }
    }

    /**
     * Decodes WAV directly or decodes M4A/MP3/AAC/OGG via MediaExtractor + MediaCodec into 16-bit PCM.
     */
    suspend fun decodeToPcm16(file: File): Result<PcmAudioBuffer> = withContext(Dispatchers.IO) {
        runCatching {
            if (file.extension.equals("wav", ignoreCase = true)) {
                return@runCatching readWavPcm(file)
            }

            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                extractor.setDataSource(file.absolutePath)
                var audioTrack = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        audioTrack = i
                        format = fmt
                        break
                    }
                }
                require(audioTrack >= 0 && format != null) { "No decodable audio track found." }
                extractor.selectTrack(audioTrack)
                val mime = format.getString(MediaFormat.KEY_MIME)!!
                var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()

                val pcmOut = ByteArrayOutputStream()
                val info = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                val maxDecodedBytes = 64 * 1024 * 1024 // Safety cap ~6 min stereo 44.1kHz

                while (!sawOutputEos && pcmOut.size() < maxDecodedBytes) {
                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                val chunk = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.get(chunk)
                                pcmOut.write(chunk)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                sawOutputEos = true
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                }

                val bytes = pcmOut.toByteArray()
                val shortCount = bytes.size / 2
                val shorts = ShortArray(shortCount)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                PcmAudioBuffer(sampleRate = sampleRate, channels = channels, samples = shorts)
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor.release() }
            }
        }
    }

    suspend fun extractWaveformPeaks(file: File, barCount: Int = 72): Result<List<Float>> = withContext(Dispatchers.IO) {
        runCatching {
            val pcm = decodeToPcm16(file).getOrThrow()
            computeWaveformPeaks(pcm, barCount)
        }
    }

    suspend fun processAudioToWav(
        inputFile: File,
        outputWav: File,
        trimStartMs: Long = 0L,
        trimEndMs: Long = Long.MAX_VALUE,
        gainDb: Float = 0f,
        normalize: Boolean = false,
        trimSilence: Boolean = false,
        speedFactor: Float = 1.0f
    ): Result<AudioMetadataReport> = withContext(Dispatchers.IO) {
        runCatching {
            var pcm = decodeToPcm16(inputFile).getOrThrow()
            if (trimStartMs > 0L || trimEndMs < pcm.durationMs) {
                pcm = trimPcm(pcm, trimStartMs, trimEndMs.coerceAtMost(pcm.durationMs))
            }
            if (trimSilence) {
                pcm = trimSilencePcm(pcm)
            }
            if (abs(gainDb) > 0.1f) {
                pcm = applyGainPcm(pcm, gainDb)
            }
            if (normalize) {
                pcm = normalizePcm(pcm)
            }
            if (abs(speedFactor - 1.0f) > 0.02f) {
                pcm = changeSpeedPcm(pcm, speedFactor)
            }
            writeWavPcm(pcm, outputWav)
            AudioMetadataReport(
                fileName = outputWav.name,
                durationMs = pcm.durationMs,
                sampleRate = pcm.sampleRate,
                channels = pcm.channels,
                bitrateBps = pcm.sampleRate.toLong() * pcm.channels * 16L,
                sizeBytes = outputWav.length()
            )
        }
    }

    suspend fun splitAudioToWav(
        inputFile: File,
        outputPart1: File,
        outputPart2: File,
        splitMs: Long
    ): Result<Pair<File, File>> = withContext(Dispatchers.IO) {
        runCatching {
            val pcm = decodeToPcm16(inputFile).getOrThrow()
            val (a, b) = splitPcm(pcm, splitMs)
            writeWavPcm(a, outputPart1)
            writeWavPcm(b, outputPart2)
            outputPart1 to outputPart2
        }
    }

    suspend fun mergeAudioFilesToWav(
        inputs: List<File>,
        outputWav: File
    ): Result<AudioMetadataReport> = withContext(Dispatchers.IO) {
        runCatching {
            require(inputs.size >= 2) { "Select at least 2 audio files to merge." }
            val buffers = inputs.map { decodeToPcm16(it).getOrThrow() }
            val merged = mergePcm(buffers)
            writeWavPcm(merged, outputWav)
            AudioMetadataReport(
                fileName = outputWav.name,
                durationMs = merged.durationMs,
                sampleRate = merged.sampleRate,
                channels = merged.channels,
                bitrateBps = merged.sampleRate.toLong() * merged.channels * 16L,
                sizeBytes = outputWav.length()
            )
        }
    }

    // ---- Pure JVM-testable PCM DSP & WAV I/O ----

    fun computeWaveformPeaks(pcm: PcmAudioBuffer, barCount: Int = 72): List<Float> {
        if (pcm.samples.isEmpty() || barCount <= 0) return List(barCount.coerceAtLeast(1)) { 0.05f }
        val chunkSize = (pcm.samples.size / barCount).coerceAtLeast(1)
        return List(barCount) { idx ->
            val start = idx * chunkSize
            val end = min(start + chunkSize, pcm.samples.size)
            var peak = 0
            for (i in start until end) {
                val v = abs(pcm.samples[i].toInt())
                if (v > peak) peak = v
            }
            (peak / 32768f).coerceIn(0.04f, 1f)
        }
    }

    fun trimPcm(pcm: PcmAudioBuffer, startMs: Long, endMs: Long): PcmAudioBuffer {
        val totalFrames = pcm.frameCount
        val startFrame = ((startMs.coerceAtLeast(0L) * pcm.sampleRate) / 1000L).toInt().coerceIn(0, totalFrames)
        val endFrame = ((endMs.coerceAtLeast(startMs) * pcm.sampleRate) / 1000L).toInt().coerceIn(startFrame, totalFrames)
        val startIdx = startFrame * pcm.channels
        val endIdx = endFrame * pcm.channels
        require(endIdx > startIdx) { "Trimmed audio range is empty." }
        return pcm.copy(samples = pcm.samples.copyOfRange(startIdx, endIdx))
    }

    fun splitPcm(pcm: PcmAudioBuffer, splitMs: Long): Pair<PcmAudioBuffer, PcmAudioBuffer> {
        require(splitMs in 100L until (pcm.durationMs - 100L)) { "Split point must be within audio duration." }
        val part1 = trimPcm(pcm, 0L, splitMs)
        val part2 = trimPcm(pcm, splitMs, pcm.durationMs)
        return part1 to part2
    }

    fun mergePcm(buffers: List<PcmAudioBuffer>): PcmAudioBuffer {
        require(buffers.isNotEmpty()) { "No audio buffers to merge." }
        val targetRate = buffers.first().sampleRate
        val targetCh = buffers.first().channels
        val normalized = buffers.map { buf -> resampleAndRemix(buf, targetRate, targetCh) }
        val totalLen = normalized.sumOf { it.samples.size }
        val out = ShortArray(totalLen)
        var pos = 0
        normalized.forEach { buf ->
            buf.samples.copyInto(out, pos)
            pos += buf.samples.size
        }
        return PcmAudioBuffer(targetRate, targetCh, out)
    }

    fun applyGainPcm(pcm: PcmAudioBuffer, gainDb: Float): PcmAudioBuffer {
        val multiplier = 10.0.pow(gainDb / 20.0).toFloat()
        val out = ShortArray(pcm.samples.size) { i ->
            (pcm.samples[i] * multiplier).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return pcm.copy(samples = out)
    }

    fun normalizePcm(pcm: PcmAudioBuffer, targetPeak: Float = 0.92f): PcmAudioBuffer {
        var maxAmp = 0
        for (s in pcm.samples) {
            val a = abs(s.toInt())
            if (a > maxAmp) maxAmp = a
        }
        if (maxAmp < 10) return pcm
        val scale = (32767f * targetPeak) / maxAmp.toFloat()
        val out = ShortArray(pcm.samples.size) { i ->
            (pcm.samples[i] * scale).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return pcm.copy(samples = out)
    }

    fun trimSilencePcm(pcm: PcmAudioBuffer, thresholdRatio: Float = 0.02f): PcmAudioBuffer {
        val threshold = (32767f * thresholdRatio).toInt()
        val totalFrames = pcm.frameCount
        var firstActive = 0
        while (firstActive < totalFrames) {
            var loud = false
            for (c in 0 until pcm.channels) {
                if (abs(pcm.samples[firstActive * pcm.channels + c].toInt()) > threshold) {
                    loud = true; break
                }
            }
            if (loud) break
            firstActive++
        }
        var lastActive = totalFrames - 1
        while (lastActive > firstActive) {
            var loud = false
            for (c in 0 until pcm.channels) {
                if (abs(pcm.samples[lastActive * pcm.channels + c].toInt()) > threshold) {
                    loud = true; break
                }
            }
            if (loud) break
            lastActive--
        }
        if (firstActive >= lastActive) return pcm
        // Leave 50ms breathing padding
        val pad = (pcm.sampleRate / 20)
        val startF = (firstActive - pad).coerceAtLeast(0)
        val endF = (lastActive + pad + 1).coerceAtMost(totalFrames)
        return pcm.copy(samples = pcm.samples.copyOfRange(startF * pcm.channels, endF * pcm.channels))
    }

    fun changeSpeedPcm(pcm: PcmAudioBuffer, speedFactor: Float): PcmAudioBuffer {
        val clamped = speedFactor.coerceIn(0.5f, 2.0f)
        val srcFrames = pcm.frameCount
        val dstFrames = (srcFrames / clamped).roundToInt().coerceAtLeast(1)
        val out = ShortArray(dstFrames * pcm.channels)
        for (f in 0 until dstFrames) {
            val srcPos = f * clamped
            val i0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
            val i1 = (i0 + 1).coerceAtMost(srcFrames - 1)
            val frac = srcPos - i0
            for (c in 0 until pcm.channels) {
                val s0 = pcm.samples[i0 * pcm.channels + c].toFloat()
                val s1 = pcm.samples[i1 * pcm.channels + c].toFloat()
                out[f * pcm.channels + c] = (s0 + (s1 - s0) * frac).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return pcm.copy(samples = out)
    }

    private fun resampleAndRemix(buf: PcmAudioBuffer, targetRate: Int, targetCh: Int): PcmAudioBuffer {
        var cur = buf
        if (cur.channels != targetCh) {
            val frames = cur.frameCount
            val out = ShortArray(frames * targetCh)
            for (f in 0 until frames) {
                val mono = if (cur.channels == 1) {
                    cur.samples[f]
                } else {
                    var sum = 0
                    for (c in 0 until cur.channels) sum += cur.samples[f * cur.channels + c]
                    (sum / cur.channels).toShort()
                }
                for (c in 0 until targetCh) out[f * targetCh + c] = mono
            }
            cur = PcmAudioBuffer(cur.sampleRate, targetCh, out)
        }
        if (cur.sampleRate != targetRate && cur.sampleRate > 0) {
            val factor = cur.sampleRate.toFloat() / targetRate.toFloat()
            cur = changeSpeedPcm(cur, factor).copy(sampleRate = targetRate)
        }
        return cur
    }

    fun writeWavPcm(pcm: PcmAudioBuffer, outputFile: File) {
        val dataBytes = pcm.samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1) // PCM format
            putShort(pcm.channels.toShort())
            putInt(pcm.sampleRate)
            putInt(pcm.sampleRate * pcm.channels * 2) // byteRate
            putShort((pcm.channels * 2).toShort()) // blockAlign
            putShort(16) // bitsPerSample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }.array()

        val pcmBytes = ByteArray(dataBytes)
        ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm.samples)
        FileOutputStream(outputFile).use { out ->
            out.write(header)
            out.write(pcmBytes)
        }
    }

    fun readWavPcm(file: File): PcmAudioBuffer {
        val allBytes = FileInputStream(file).use { it.readBytes() }
        require(allBytes.size >= 44) { "Invalid WAV file (too short)." }
        val buf = ByteBuffer.wrap(allBytes).order(ByteOrder.LITTLE_ENDIAN)
        val channels = buf.getShort(22).toInt().coerceIn(1, 2)
        val sampleRate = buf.getInt(24).coerceIn(8000, 192000)

        // Locate 'data' chunk robustly
        var offset = 12
        var dataOffset = 44
        var dataSize = allBytes.size - 44
        while (offset + 8 <= allBytes.size) {
            val chunkId = String(allBytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = buf.getInt(offset + 4)
            if (chunkId == "data") {
                dataOffset = offset + 8
                dataSize = chunkSize.coerceAtMost(allBytes.size - dataOffset)
                break
            }
            offset += 8 + chunkSize.coerceAtLeast(0)
        }
        val shortCount = (dataSize / 2).coerceAtLeast(0)
        val shorts = ShortArray(shortCount)
        ByteBuffer.wrap(allBytes, dataOffset, shortCount * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        return PcmAudioBuffer(sampleRate = sampleRate, channels = channels, samples = shorts)
    }
}
