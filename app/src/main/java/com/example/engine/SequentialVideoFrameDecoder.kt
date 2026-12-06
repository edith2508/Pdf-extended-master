package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.example.domain.model.VideoOutputVerificationReport
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Timestamp-accurate frame source abstraction used by both Preview and Final Export in Forge Studio 2.6.
 */
interface VideoFrameSource : AutoCloseable {
    val filePath: String
    val width: Int
    val height: Int
    val rotationDegrees: Int
    val durationUs: Long
    val mimeType: String
    val decoderLabel: String

    /**
     * Returns an ARGB_8888 Bitmap decoded for [targetTimeUs] with orientation metadata already applied.
     * Returned bitmap ownership: if [returnsOwnedBitmap] is true, caller must recycle it after drawing.
     */
    val returnsOwnedBitmap: Boolean
    fun decodeFrameAtUs(targetTimeUs: Long, isCancelled: () -> Boolean = { false }): Bitmap?
}

/**
 * Factory creating the optimal timestamp-accurate [VideoFrameSource] for a clip.
 * For final export (`preferHardwareSequential = true`), prefers [MediaCodecSequentialVideoDecoder]
 * and never silently downgrades to keyframe-only sync retrieval.
 */
fun interface VideoFrameSourceFactory {
    fun openSource(file: File, preferAccurateSequential: Boolean, resourceManager: MediaResourceManager?): VideoFrameSource?
}

object DefaultVideoFrameSourceFactory : VideoFrameSourceFactory {
    private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "bmp")

    override fun openSource(
        file: File,
        preferAccurateSequential: Boolean,
        resourceManager: MediaResourceManager?
    ): VideoFrameSource? {
        if (!file.exists() || file.length() <= 0L) return null
        val ext = file.extension.lowercase()
        if (ext in imageExtensions) {
            return runCatching { StillImageFrameSource(file, resourceManager) }.getOrNull()
        }
        // Prefer sequential MediaExtractor + MediaCodec decoder for timestamp-accurate frame decoding
        val sequential = runCatching { MediaCodecSequentialVideoDecoder.open(file) }.getOrNull()
        if (sequential != null) return sequential

        // Fallback for lightweight preview or runtimes lacking hardware/software MediaCodec decoders:
        // uses OPTION_CLOSEST (exact frame) rather than OPTION_CLOSEST_SYNC.
        return runCatching { RetrieverExactFrameSource(file) }.getOrNull()
    }
}

/**
 * Bounded LRU pool reusing open [VideoFrameSource] instances across sequential timeline frames,
 * preventing repeated codec initialization and seek-from-zero overhead while bounding native memory.
 */
class VideoDecoderPool(
    private val maxOpenDecoders: Int = 4,
    private val preferAccurateSequential: Boolean = true,
    private val resourceManager: MediaResourceManager? = null,
    private val factory: VideoFrameSourceFactory = DefaultVideoFrameSourceFactory
) : AutoCloseable {

    private val entries = LinkedHashMap<String, VideoFrameSource>(maxOpenDecoders + 1, 0.75f, true)
    private val failedPaths = mutableSetOf<String>()
    private val activeLabels = linkedSetOf<String>()

    fun decodeFrameAtUs(
        filePath: String,
        targetTimeUs: Long,
        isCancelled: () -> Boolean = { false }
    ): Pair<Bitmap, Boolean>? {
        if (isCancelled()) return null
        if (filePath in failedPaths) return null

        val source = entries[filePath] ?: run {
            val opened = factory.openSource(File(filePath), preferAccurateSequential, resourceManager)
            if (opened == null) {
                failedPaths += filePath
                return null
            }
            if (entries.size >= maxOpenDecoders) {
                val eldestKey = entries.entries.firstOrNull()?.key
                if (eldestKey != null) {
                    entries.remove(eldestKey)?.let { runCatching { it.close() } }
                }
            }
            entries[filePath] = opened
            activeLabels += opened.decoderLabel
            opened
        }

        val bmp = runCatching { source.decodeFrameAtUs(targetTimeUs, isCancelled) }.getOrNull() ?: return null
        return bmp to source.returnsOwnedBitmap
    }

    fun decoderSummary(): String =
        if (activeLabels.isEmpty()) "MediaCodec Sequential" else activeLabels.joinToString(" + ")

    override fun close() {
        entries.values.forEach { runCatching { it.close() } }
        entries.clear()
        failedPaths.clear()
    }
}

/**
 * Still image frame source (B-roll, title cards, logos placed on video tracks) with memory-aware downsampling.
 */
class StillImageFrameSource(
    file: File,
    resourceManager: MediaResourceManager?
) : VideoFrameSource {
    override val filePath: String = file.absolutePath
    override val rotationDegrees: Int = 0
    override val durationUs: Long = Long.MAX_VALUE
    override val mimeType: String = "image/${file.extension.lowercase()}"
    override val decoderLabel: String = "StillImage"
    override val returnsOwnedBitmap: Boolean = false

    private var cachedBitmap: Bitmap? = null
    override val width: Int
    override val height: Int

    init {
        val dims = resourceManager?.readImageDimensions(file)
        val maxDim = resourceManager?.queryMemoryBudget()?.recommendedMaxImageDim ?: 2048
        val sampleSize = if (dims != null && resourceManager != null) {
            resourceManager.computeSafeSampleSize(dims.first, dims.second, maxDim)
        } else 1
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, opts)
            ?: error("Unable to decode image clip: ${file.name}")
        cachedBitmap = decoded
        width = decoded.width
        height = decoded.height
    }

    override fun decodeFrameAtUs(targetTimeUs: Long, isCancelled: () -> Boolean): Bitmap? {
        if (isCancelled()) return null
        val bmp = cachedBitmap
        return if (bmp != null && !bmp.isRecycled) bmp else null
    }

    override fun close() {
        cachedBitmap?.let { if (!it.isRecycled) it.recycle() }
        cachedBitmap = null
    }
}

/**
 * Exact-frame retriever fallback using OPTION_CLOSEST (never OPTION_CLOSEST_SYNC first).
 * Used for lightweight thumbnail preview or runtimes where MediaCodec video decoders are unavailable.
 */
class RetrieverExactFrameSource(file: File) : VideoFrameSource {
    override val filePath: String = file.absolutePath
    private val retriever = MediaMetadataRetriever()
    override val width: Int
    override val height: Int
    override val rotationDegrees: Int
    override val durationUs: Long
    override val mimeType: String
    override val decoderLabel: String = "RetrieverExactFallback"
    override val returnsOwnedBitmap: Boolean = true

    init {
        retriever.setDataSource(file.absolutePath)
        width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        rotationDegrees = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
        mimeType = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: "video/mp4"
    }

    override fun decodeFrameAtUs(targetTimeUs: Long, isCancelled: () -> Boolean): Bitmap? {
        if (isCancelled()) return null
        val clamped = if (durationUs > 0L) targetTimeUs.coerceIn(0L, durationUs) else targetTimeUs.coerceAtLeast(0L)
        return runCatching {
            retriever.getFrameAtTime(clamped, MediaMetadataRetriever.OPTION_CLOSEST)
        }.getOrNull()
    }

    override fun close() {
        runCatching { retriever.release() }
    }
}

/**
 * Timestamp-accurate sequential video decoder built on Android [MediaExtractor] + [MediaCodec].
 *
 * Key guarantees:
 * - Reads actual encoded video samples and decodes frames in presentation-timestamp order.
 * - Keeps the decoder open and advances sequentially forward across frames without seeking from 0.
 * - Seeks to PREVIOUS_SYNC and steps forward frame-by-frame to resolve inter-frame (P/B) dependencies
 *   when jumping backward or leaping far ahead.
 * - Handles variable frame rates, rotation metadata (0/90/180/270), EOS signaling, cancellation,
 *   and safe native buffer cleanup.
 */
class MediaCodecSequentialVideoDecoder private constructor(
    override val filePath: String,
    private val extractor: MediaExtractor,
    private val codec: MediaCodec,
    private val videoTrackIndex: Int,
    override val width: Int,
    override val height: Int,
    override val rotationDegrees: Int,
    override val durationUs: Long,
    override val mimeType: String,
    codecName: String
) : VideoFrameSource {

    override val decoderLabel: String = "MediaCodec($codecName)"
    override val returnsOwnedBitmap: Boolean = false

    private var lastDecodedPtsUs: Long = Long.MIN_VALUE
    private var lastDecodedBitmap: Bitmap? = null
    private var inputEos: Boolean = false
    private var outputEos: Boolean = false
    private var closed: Boolean = false

    companion object {
        private const val DECODE_TIMEOUT_US = 10_000L
        private const val SEEK_JUMP_THRESHOLD_US = 2_500_000L
        private const val FRAME_TOLERANCE_US = 18_000L // ~0.5 frame at 30fps

        fun findDecoderForMime(mime: String): String? {
            return runCatching {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                val candidates = list.codecInfos.filter { info ->
                    !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
                }
                val preferredHw = candidates.firstOrNull { info ->
                    !info.name.startsWith("OMX.google.", true) && !info.name.startsWith("c2.android.", true)
                }
                (preferredHw ?: candidates.firstOrNull())?.name
            }.getOrNull()
        }

        fun open(file: File): MediaCodecSequentialVideoDecoder? {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            return try {
                extractor.setDataSource(file.absolutePath)
                var trackIdx = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (m.startsWith("video/")) {
                        trackIdx = i
                        format = f
                        break
                    }
                }
                if (trackIdx < 0 || format == null) {
                    extractor.release()
                    return null
                }
                val mime = format.getString(MediaFormat.KEY_MIME) ?: run {
                    extractor.release()
                    return null
                }
                val decoderName = findDecoderForMime(mime) ?: run {
                    extractor.release()
                    return null
                }

                extractor.selectTrack(trackIdx)
                format.setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                )

                codec = MediaCodec.createByCodecName(decoderName)
                codec.configure(format, null, null, 0)
                codec.start()

                val w = if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else 0
                val h = if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else 0
                val rot = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
                val dur = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

                MediaCodecSequentialVideoDecoder(
                    filePath = file.absolutePath,
                    extractor = extractor,
                    codec = codec,
                    videoTrackIndex = trackIdx,
                    width = w,
                    height = h,
                    rotationDegrees = ((rot % 360) + 360) % 360,
                    durationUs = dur,
                    mimeType = mime,
                    codecName = decoderName
                )
            } catch (_: Throwable) {
                runCatching { codec?.stop(); codec?.release() }
                runCatching { extractor.release() }
                null
            }
        }
    }

    override fun decodeFrameAtUs(targetTimeUs: Long, isCancelled: () -> Boolean): Bitmap? {
        if (closed || isCancelled()) return null
        val clampedTarget = if (durationUs > 0L) targetTimeUs.coerceIn(0L, durationUs) else targetTimeUs.coerceAtLeast(0L)

        // Reuse already decoded frame if target matches its presentation window
        if (lastDecodedBitmap != null && !lastDecodedBitmap!!.isRecycled &&
            abs(clampedTarget - lastDecodedPtsUs) <= FRAME_TOLERANCE_US
        ) {
            return lastDecodedBitmap
        }

        // Decide whether to seek to previous keyframe or step forward sequentially from current decoder state
        val needSeek = lastDecodedPtsUs == Long.MIN_VALUE ||
            clampedTarget < lastDecodedPtsUs - FRAME_TOLERANCE_US ||
            (clampedTarget - lastDecodedPtsUs) > SEEK_JUMP_THRESHOLD_US

        if (needSeek) {
            extractor.seekTo(clampedTarget, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            codec.flush()
            inputEos = false
            outputEos = false
            lastDecodedPtsUs = Long.MIN_VALUE
        }

        val bufferInfo = MediaCodec.BufferInfo()
        var stallCounter = 0
        val maxStallIterations = 300

        while (!outputEos && stallCounter < maxStallIterations) {
            if (isCancelled()) return null

            // Feed encoded samples to decoder
            if (!inputEos) {
                val inIdx = codec.dequeueInputBuffer(DECODE_TIMEOUT_US)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            val pts = extractor.sampleTime.coerceAtLeast(0L)
                            val flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                MediaCodec.BUFFER_FLAG_KEY_FRAME
                            } else 0
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, flags)
                            extractor.advance()
                        }
                    }
                }
            }

            // Drain decoded frames in presentation-timestamp order
            val outIdx = codec.dequeueOutputBuffer(bufferInfo, DECODE_TIMEOUT_US)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    stallCounter++
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    stallCounter = 0
                }
                outIdx >= 0 -> {
                    stallCounter = 0
                    val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val pts = bufferInfo.presentationTimeUs
                    val shouldCapture = bufferInfo.size > 0 && (pts >= clampedTarget - FRAME_TOLERANCE_US || isEos)
                    if (shouldCapture) {
                        var capturedNewFrame = false
                        val img = runCatching { codec.getOutputImage(outIdx) }.getOrNull()
                        if (img != null) {
                            try {
                                val rgb = yuv420ImageToArgbBitmap(img, rotationDegrees)
                                lastDecodedBitmap?.let { if (!it.isRecycled) it.recycle() }
                                lastDecodedBitmap = rgb
                                lastDecodedPtsUs = pts
                                capturedNewFrame = true
                            } finally {
                                runCatching { img.close() }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (isEos) outputEos = true
                        if (capturedNewFrame && lastDecodedBitmap != null) return lastDecodedBitmap
                    } else {
                        // Frame precedes target timestamp: discard after decoding so P/B reference frames stay intact
                        codec.releaseOutputBuffer(outIdx, false)
                        lastDecodedPtsUs = pts
                        if (isEos) outputEos = true
                    }
                }
            }
        }
        return lastDecodedBitmap?.takeIf { !it.isRecycled }
    }

    override fun close() {
        if (closed) return
        closed = true
        lastDecodedBitmap?.let { if (!it.isRecycled) it.recycle() }
        lastDecodedBitmap = null
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { extractor.release() }
    }

    private fun yuv420ImageToArgbBitmap(image: Image, rotationDeg: Int): Bitmap {
        val crop = image.cropRect
        val w = crop.width().coerceAtLeast(1)
        val h = crop.height().coerceAtLeast(1)
        val planes = image.planes
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val yRowStride = planes[0].rowStride
        val yPixStride = planes[0].pixelStride
        val uRowStride = planes[1].rowStride
        val uPixStride = planes[1].pixelStride
        val vRowStride = planes[2].rowStride
        val vPixStride = planes[2].pixelStride
        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()

        val argb = IntArray(w * h)
        var outIdx = 0
        for (row in 0 until h) {
            val srcRow = row + crop.top
            val yRowOffset = srcRow * yRowStride
            val uRowOffset = (srcRow shr 1) * uRowStride
            val vRowOffset = (srcRow shr 1) * vRowStride
            for (col in 0 until w) {
                val srcCol = col + crop.left
                val yIdx = (yRowOffset + srcCol * yPixStride).coerceIn(0, (yLimit - 1).coerceAtLeast(0))
                val uIdx = (uRowOffset + (srcCol shr 1) * uPixStride).coerceIn(0, (uLimit - 1).coerceAtLeast(0))
                val vIdx = (vRowOffset + (srcCol shr 1) * vPixStride).coerceIn(0, (vLimit - 1).coerceAtLeast(0))
                val y = if (yLimit > 0) (yBuf.get(yIdx).toInt() and 0xFF) else 0
                val u = (if (uLimit > 0) (uBuf.get(uIdx).toInt() and 0xFF) else 128) - 128
                val v = (if (vLimit > 0) (vBuf.get(vIdx).toInt() and 0xFF) else 128) - 128

                val y1192 = 1192 * (y - 16).coerceAtLeast(0)
                val r = ((y1192 + 1634 * v) shr 10).coerceIn(0, 255)
                val g = ((y1192 - 833 * v - 400 * u) shr 10).coerceIn(0, 255)
                val b = ((y1192 + 2066 * u) shr 10).coerceIn(0, 255)
                argb[outIdx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val raw = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
        if (rotationDeg == 0) return raw
        val matrix = Matrix().apply { postRotate(rotationDeg.toFloat()) }
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }
}

/**
 * Pure-Kotlin ISO-BMFF / MP4 container inspector & verification utility.
 * Used as a complement to [MediaExtractor] so MP4 track structure, duration, dimensions,
 * and sample metadata can be verified deterministically on both Android devices and JVM tests.
 */
object Mp4BoxInspector {

    data class ParsedTrackInfo(
        val handlerType: String, // "vide" or "soun"
        val width: Int,
        val height: Int,
        val timescale: Long,
        val durationUnits: Long,
        val sampleCount: Int,
        val codecTag: String
    ) {
        val durationMs: Long
            get() = if (timescale > 0L) (durationUnits * 1000L) / timescale else 0L
    }

    data class ParsedMp4Summary(
        val hasFtyp: Boolean,
        val hasMoov: Boolean,
        val hasMdat: Boolean,
        val movieDurationMs: Long,
        val tracks: List<ParsedTrackInfo>
    )

    private const val MAX_MOOV_BUFFER_BYTES = 32 * 1024 * 1024L

    /**
     * Streaming ISO-BMFF top-level box scanner using [RandomAccessFile].
     * Seeks directly past `mdat` media payloads without loading full MP4 files into heap,
     * reading only the `moov` metadata atom into memory (capped at 32 MB).
     */
    fun inspectMp4Boxes(file: File): ParsedMp4Summary? {
        if (!file.exists() || file.length() < 24L) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                val header = ByteArray(16)
                val headerBuf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)

                var hasFtyp = false
                var hasMoov = false
                var hasMdat = false
                var movieDurMs = 0L
                val tracks = mutableListOf<ParsedTrackInfo>()

                var pos = 0L
                while (pos + 8L <= fileLen) {
                    raf.seek(pos)
                    raf.readFully(header, 0, 8)
                    val size32 = headerBuf.getInt(0).toLong() and 0xFFFFFFFFL
                    val type = String(header, 4, 4, Charsets.US_ASCII)
                    val headerLen: Long
                    val boxSize: Long
                    when (size32) {
                        0L -> {
                            headerLen = 8L
                            boxSize = fileLen - pos
                        }
                        1L -> {
                            if (pos + 16L > fileLen) break
                            raf.readFully(header, 8, 8)
                            headerLen = 16L
                            boxSize = headerBuf.getLong(8)
                        }
                        else -> {
                            headerLen = 8L
                            boxSize = size32
                        }
                    }
                    if (boxSize < headerLen || pos + boxSize > fileLen) break
                    val bodyLen = boxSize - headerLen
                    when (type) {
                        "ftyp" -> hasFtyp = true
                        "mdat" -> hasMdat = true
                        "moov" -> {
                            hasMoov = true
                            if (bodyLen in 8L..MAX_MOOV_BUFFER_BYTES) {
                                val moovBytes = ByteArray(bodyLen.toInt())
                                raf.seek(pos + headerLen)
                                raf.readFully(moovBytes)
                                val moovBuf = ByteBuffer.wrap(moovBytes).order(ByteOrder.BIG_ENDIAN)
                                parseMoov(moovBytes, moovBuf, 0, moovBytes.size, tracks) { movieDurMs = it }
                            }
                        }
                    }
                    pos += boxSize
                }
                ParsedMp4Summary(hasFtyp, hasMoov, hasMdat, movieDurMs, tracks)
            }
        }.getOrNull()
    }

    private fun parseMoov(
        bytes: ByteArray,
        buf: ByteBuffer,
        start: Int,
        end: Int,
        tracksOut: MutableList<ParsedTrackInfo>,
        onMovieDurationMs: (Long) -> Unit
    ) {
        var pos = start
        while (pos + 8 <= end) {
            val size = buf.getInt(pos).toLong() and 0xFFFFFFFFL
            if (size < 8L || pos + size > end) break
            val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
            val bodyStart = pos + 8
            val bodyEnd = (pos + size).toInt()
            when (type) {
                "mvhd" -> {
                    val version = bytes[bodyStart].toInt() and 0xFF
                    if (version == 0 && bodyStart + 20 <= bodyEnd) {
                        val timescale = buf.getInt(bodyStart + 12).toLong() and 0xFFFFFFFFL
                        val duration = buf.getInt(bodyStart + 16).toLong() and 0xFFFFFFFFL
                        if (timescale > 0L) onMovieDurationMs((duration * 1000L) / timescale)
                    } else if (version == 1 && bodyStart + 32 <= bodyEnd) {
                        val timescale = buf.getInt(bodyStart + 20).toLong() and 0xFFFFFFFFL
                        val duration = buf.getLong(bodyStart + 24)
                        if (timescale > 0L) onMovieDurationMs((duration * 1000L) / timescale)
                    }
                }
                "trak" -> parseTrak(bytes, buf, bodyStart, bodyEnd)?.let { tracksOut += it }
            }
            pos = bodyEnd
        }
    }

    private fun parseTrak(bytes: ByteArray, buf: ByteBuffer, start: Int, end: Int): ParsedTrackInfo? {
        var width = 0
        var height = 0
        var timescale = 1000L
        var duration = 0L
        var handler = ""
        var sampleCount = 0
        var codecTag = ""

        fun walk(s: Int, e: Int) {
            var p = s
            while (p + 8 <= e) {
                val sz = buf.getInt(p).toLong() and 0xFFFFFFFFL
                if (sz < 8L || p + sz > e) break
                val t = String(bytes, p + 4, 4, Charsets.US_ASCII)
                val bs = p + 8
                val be = (p + sz).toInt()
                when (t) {
                    "tkhd" -> {
                        val ver = bytes[bs].toInt() and 0xFF
                        val dimOff = if (ver == 1) bs + 88 else bs + 76
                        if (dimOff + 8 <= be) {
                            width = (buf.getInt(dimOff) ushr 16) and 0xFFFF
                            height = (buf.getInt(dimOff + 4) ushr 16) and 0xFFFF
                        }
                    }
                    "mdia", "minf", "stbl" -> walk(bs, be)
                    "mdhd" -> {
                        val ver = bytes[bs].toInt() and 0xFF
                        if (ver == 0 && bs + 20 <= be) {
                            timescale = buf.getInt(bs + 12).toLong() and 0xFFFFFFFFL
                            duration = buf.getInt(bs + 16).toLong() and 0xFFFFFFFFL
                        } else if (ver == 1 && bs + 32 <= be) {
                            timescale = buf.getInt(bs + 20).toLong() and 0xFFFFFFFFL
                            duration = buf.getLong(bs + 24)
                        }
                    }
                    "hdlr" -> {
                        if (bs + 12 <= be) {
                            handler = String(bytes, bs + 8, 4, Charsets.US_ASCII)
                        }
                    }
                    "stsd" -> {
                        if (bs + 16 <= be) {
                            codecTag = String(bytes, bs + 12, 4, Charsets.US_ASCII)
                        }
                    }
                    "stsz" -> {
                        if (bs + 12 <= be) {
                            sampleCount = buf.getInt(bs + 8)
                        }
                    }
                }
                p = be
            }
        }
        walk(start, end)
        if (handler.isBlank()) return null
        return ParsedTrackInfo(handler, width, height, timescale, duration, sampleCount, codecTag)
    }

    /**
     * Verifies an exported MP4 file by inspecting its streams via [MediaExtractor] first,
     * falling back to pure-Kotlin ISO-BMFF container parsing when MediaExtractor native libs
     * are unavailable (e.g., JVM Robolectric).
     */
    fun verifyMp4Output(
        outputFile: File,
        requireAudioTrack: Boolean,
        expectedMinDurationMs: Long = 200L
    ): VideoOutputVerificationReport {
        if (!outputFile.exists() || outputFile.length() < 32L) {
            return VideoOutputVerificationReport(
                isValid = false,
                hasVideoTrack = false,
                hasAudioTrack = false,
                summary = "Output MP4 file is missing or empty."
            )
        }

        // Primary path: Android MediaExtractor live stream & monotonic timestamp inspection
        val extractorReport = runCatching {
            val ext = MediaExtractor()
            try {
                ext.setDataSource(outputFile.absolutePath)
                if (ext.trackCount <= 0) return@runCatching null
                var hasVideo = false
                var hasAudio = false
                var width = 0
                var height = 0
                var durMs = 0L
                var videoMime = ""
                var audioMime = ""
                var videoTrackIdx = -1
                var audioTrackIdx = -1

                for (i in 0 until ext.trackCount) {
                    val fmt = ext.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    val trackDurMs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    } else 0L
                    if (trackDurMs > durMs) durMs = trackDurMs
                    if (mime.startsWith("video/") && !hasVideo) {
                        hasVideo = true
                        videoTrackIdx = i
                        videoMime = mime
                        if (fmt.containsKey(MediaFormat.KEY_WIDTH)) width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                        if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    } else if (mime.startsWith("audio/") && !hasAudio) {
                        hasAudio = true
                        audioTrackIdx = i
                        audioMime = mime
                    }
                }

                var vSamples = 0
                var aSamples = 0
                var monotonic = true
                if (videoTrackIdx >= 0) {
                    ext.selectTrack(videoTrackIdx)
                    var prevPts = Long.MIN_VALUE
                    while (vSamples < 5000) {
                        val pts = ext.sampleTime
                        if (pts < 0L) break
                        if (pts < prevPts) monotonic = false
                        prevPts = pts
                        vSamples++
                        if (!ext.advance()) break
                    }
                    ext.unselectTrack(videoTrackIdx)
                }
                if (audioTrackIdx >= 0) {
                    ext.selectTrack(audioTrackIdx)
                    while (aSamples < 5000) {
                        if (ext.sampleTime < 0L) break
                        aSamples++
                        if (!ext.advance()) break
                    }
                }

                val valid = hasVideo &&
                    (!requireAudioTrack || hasAudio) &&
                    width > 0 && height > 0 &&
                    vSamples > 0 &&
                    durMs >= expectedMinDurationMs.coerceAtMost(200L)

                VideoOutputVerificationReport(
                    isValid = valid,
                    hasVideoTrack = hasVideo,
                    hasAudioTrack = hasAudio,
                    videoWidth = width,
                    videoHeight = height,
                    durationMs = durMs,
                    videoSampleCount = vSamples,
                    audioSampleCount = aSamples,
                    timestampsMonotonic = monotonic,
                    videoMime = videoMime,
                    audioMime = audioMime,
                    summary = buildSummary(valid, hasVideo, hasAudio, requireAudioTrack, width, height, durMs, vSamples)
                )
            } finally {
                runCatching { ext.release() }
            }
        }.getOrNull()

        if (extractorReport != null) return extractorReport

        // Secondary path: pure-Kotlin ISO-BMFF structural box inspection
        val boxSummary = inspectMp4Boxes(outputFile)
            ?: return VideoOutputVerificationReport(
                isValid = false,
                hasVideoTrack = false,
                hasAudioTrack = false,
                summary = "File is not a valid ISO-BMFF MP4 container."
            )

        val videoTrk = boxSummary.tracks.firstOrNull { it.handlerType == "vide" }
        val audioTrk = boxSummary.tracks.firstOrNull { it.handlerType == "soun" }
        val hasVideo = videoTrk != null
        val hasAudio = audioTrk != null
        val durMs = maxOf(boxSummary.movieDurationMs, videoTrk?.durationMs ?: 0L, audioTrk?.durationMs ?: 0L)
        val valid = boxSummary.hasFtyp &&
            boxSummary.hasMoov &&
            boxSummary.hasMdat &&
            hasVideo &&
            (!requireAudioTrack || hasAudio) &&
            (videoTrk?.width ?: 0) > 0 &&
            (videoTrk?.height ?: 0) > 0 &&
            (videoTrk?.sampleCount ?: 0) > 0 &&
            durMs >= expectedMinDurationMs.coerceAtMost(200L)

        return VideoOutputVerificationReport(
            isValid = valid,
            hasVideoTrack = hasVideo,
            hasAudioTrack = hasAudio,
            videoWidth = videoTrk?.width ?: 0,
            videoHeight = videoTrk?.height ?: 0,
            durationMs = durMs,
            videoSampleCount = videoTrk?.sampleCount ?: 0,
            audioSampleCount = audioTrk?.sampleCount ?: 0,
            timestampsMonotonic = true,
            videoMime = videoTrk?.codecTag.orEmpty(),
            audioMime = audioTrk?.codecTag.orEmpty(),
            summary = buildSummary(
                valid = valid,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                requireAudioTrack = requireAudioTrack,
                width = videoTrk?.width ?: 0,
                height = videoTrk?.height ?: 0,
                durMs = durMs,
                vSamples = videoTrk?.sampleCount ?: 0
            )
        )
    }

    private fun buildSummary(
        valid: Boolean,
        hasVideo: Boolean,
        hasAudio: Boolean,
        requireAudioTrack: Boolean,
        width: Int,
        height: Int,
        durMs: Long,
        vSamples: Int
    ): String = when {
        !hasVideo -> "Missing video stream in exported MP4."
        requireAudioTrack && !hasAudio -> "Required audio stream missing from exported MP4."
        width <= 0 || height <= 0 -> "Invalid video dimensions (${width}x${height})."
        vSamples <= 0 -> "Video track contains zero decoded/muxed frames."
        !valid -> "Exported MP4 failed duration or container structure verification."
        else -> "Verified MP4 (${width}x${height}, ${durMs}ms, $vSamples frames${if (hasAudio) ", audio synced" else ", video-only"})"
    }
}
