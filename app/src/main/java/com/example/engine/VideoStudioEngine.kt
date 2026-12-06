package com.example.engine

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import com.example.domain.model.ImageExportFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

data class VideoMetadataReport(
    val fileName: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val bitrateBps: Long,
    val mimeType: String,
    val hasVideoTrack: Boolean,
    val hasAudioTrack: Boolean,
    val sizeBytes: Long
)

class VideoStudioEngine {

    suspend fun inspectVideo(file: File): Result<VideoMetadataReport> = withContext(Dispatchers.IO) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
                val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: "video/mp4"
                val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
                val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"

                VideoMetadataReport(
                    fileName = file.name,
                    durationMs = duration,
                    width = width,
                    height = height,
                    rotationDegrees = rotation,
                    bitrateBps = bitrate,
                    mimeType = mime,
                    hasVideoTrack = hasVideo,
                    hasAudioTrack = hasAudio,
                    sizeBytes = file.length()
                )
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    /**
     * Lossless remux trim / mute / rotate using MediaExtractor + MediaMuxer.
     * Snaps start cleanly to nearest sync frame so playback is artifact-free.
     */
    suspend fun processVideoLossless(
        inputFile: File,
        outputFile: File,
        startMs: Long = 0L,
        endMs: Long = Long.MAX_VALUE,
        muteAudio: Boolean = false,
        extraRotationDegrees: Int = 0
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val meta = inspectVideo(inputFile).getOrThrow()
            val startUs = (startMs.coerceAtLeast(0L)) * 1000L
            val endUs = if (endMs == Long.MAX_VALUE) Long.MAX_VALUE else endMs * 1000L
            require(endUs > startUs) { "End time must be after start time." }

            val extractor = MediaExtractor()
            var muxer: MediaMuxer? = null
            try {
                extractor.setDataSource(inputFile.absolutePath)
                muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                val trackMap = mutableMapOf<Int, Int>()
                var maxInputSize = 1024 * 1024
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    val include = when {
                        mime.startsWith("video/") -> true
                        mime.startsWith("audio/") -> !muteAudio
                        else -> false
                    }
                    if (include) {
                        extractor.selectTrack(i)
                        val dstTrack = muxer.addTrack(format)
                        trackMap[i] = dstTrack
                        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                        }
                    }
                }
                require(trackMap.isNotEmpty()) { "No compatible MP4 video/audio tracks found in this file." }

                val totalRotation = ((meta.rotationDegrees + extraRotationDegrees) % 360 + 360) % 360
                muxer.setOrientationHint(totalRotation)
                muxer.start()

                if (startUs > 0) {
                    extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                }

                val buffer = ByteBuffer.allocate(maxInputSize.coerceAtMost(4 * 1024 * 1024))
                val info = MediaCodec.BufferInfo()
                var basePtsUs = -1L

                while (true) {
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    val trackIdx = extractor.sampleTrackIndex
                    val sampleTime = extractor.sampleTime
                    if (endUs != Long.MAX_VALUE && sampleTime > endUs) break

                    val dstTrack = trackMap[trackIdx]
                    if (dstTrack != null && sampleTime >= startUs - 500_000L) {
                        if (basePtsUs < 0L) basePtsUs = sampleTime
                        info.offset = 0
                        info.size = sampleSize
                        info.presentationTimeUs = (sampleTime - basePtsUs).coerceAtLeast(0L)
                        info.flags = mapExtractorFlagsToCodecFlags(extractor.sampleFlags)
                        muxer.writeSampleData(dstTrack, buffer, info)
                    }
                    extractor.advance()
                }
                muxer.stop()
                outputFile
            } finally {
                runCatching { muxer?.release() }
                runCatching { extractor.release() }
            }
        }
    }

    suspend fun splitVideoLossless(
        inputFile: File,
        outputPart1: File,
        outputPart2: File,
        splitMs: Long
    ): Result<Pair<File, File>> = withContext(Dispatchers.IO) {
        runCatching {
            val meta = inspectVideo(inputFile).getOrThrow()
            require(splitMs in 500L until (meta.durationMs - 500L)) {
                "Split point must be inside the video duration."
            }
            val p1 = processVideoLossless(inputFile, outputPart1, startMs = 0L, endMs = splitMs).getOrThrow()
            val p2 = processVideoLossless(inputFile, outputPart2, startMs = splitMs, endMs = meta.durationMs).getOrThrow()
            p1 to p2
        }
    }

    suspend fun extractAudioTrack(
        inputFile: File,
        outputM4a: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val extractor = MediaExtractor()
            var muxer: MediaMuxer? = null
            try {
                extractor.setDataSource(inputFile.absolutePath)
                var audioTrack = -1
                var maxSize = 512 * 1024
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        audioTrack = i
                        if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            maxSize = maxOf(maxSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                        }
                        break
                    }
                }
                require(audioTrack >= 0) { "This video does not contain an audio track." }

                extractor.selectTrack(audioTrack)
                muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val dstTrack = muxer.addTrack(extractor.getTrackFormat(audioTrack))
                muxer.start()

                val buffer = ByteBuffer.allocate(maxSize)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                    info.flags = mapExtractorFlagsToCodecFlags(extractor.sampleFlags)
                    muxer.writeSampleData(dstTrack, buffer, info)
                    extractor.advance()
                }
                muxer.stop()
                outputM4a
            } finally {
                runCatching { muxer?.release() }
                runCatching { extractor.release() }
            }
        }
    }

    suspend fun extractFrames(
        inputFile: File,
        outputDir: File,
        baseName: String,
        timestampsMs: List<Long>,
        format: ImageExportFormat = ImageExportFormat.PNG
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runCatching {
            require(timestampsMs.isNotEmpty()) { "Select at least one frame timestamp." }
            outputDir.mkdirs()
            val retriever = MediaMetadataRetriever()
            val outputs = mutableListOf<File>()
            try {
                retriever.setDataSource(inputFile.absolutePath)
                timestampsMs.forEachIndexed { idx, tsMs ->
                    val frame = retriever.getFrameAtTime(tsMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(tsMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                    if (frame != null) {
                        val file = File(outputDir, "${baseName}_frame_${idx + 1}_${tsMs}ms.${format.ext}")
                        val fmt = if (format == ImageExportFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                        FileOutputStream(file).use { out ->
                            frame.compress(fmt, 92, out)
                        }
                        frame.recycle()
                        outputs += file
                    }
                }
                require(outputs.isNotEmpty()) { "No frames could be decoded from this video." }
                outputs
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    private fun mapExtractorFlagsToCodecFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        return flags
    }
}
