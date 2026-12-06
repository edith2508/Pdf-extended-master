package com.example.engine

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import kotlin.math.max

/**
 * Shared workflow lifecycle state machine for Forge Studio 2.3 / 2.4 / 2.5.
 */
enum class StudioWorkflowPhase(val label: String, val isBusy: Boolean = false) {
    IDLE("Ready"),
    FILE_SELECTION("Selecting File"),
    FILE_LOADING("Loading…", isBusy = true),
    CONFIGURATION("Configuring"),
    EDITING("Editing"),
    PROCESSING("Processing…", isBusy = true),
    PREVIEW_GENERATION("Rendering Preview…", isBusy = true),
    VALIDATION("Validating…", isBusy = true),
    AWAITING_APPROVAL("Review Output"),
    SAVING("Saving…", isBusy = true),
    EXPORTING("Exporting…", isBusy = true),
    COMPLETED("Saved"),
    FAILED("Failed"),
    CANCELLED("Cancelled"),
    RECOVERABLE_INTERRUPTION("Recovery Available")
}

enum class OperationPriority(val label: String) {
    INTERACTIVE("Interactive"),
    BACKGROUND("Background")
}

data class DeviceMediaCapabilities(
    val thermalStatusLabel: String,
    val isThermalThrottled: Boolean,
    val isPowerSaveMode: Boolean = false,
    val availableHeapMb: Long,
    val isLowMemory: Boolean,
    val maxRecommendedVideoFps: Int,
    val recommendedMaxImageDim: Int
)

/**
 * Workload estimate submitted before heavy local media/document processing (Forge Studio 2.6).
 */
data class OperationWorkloadEstimate(
    val estimatedOutputBytes: Long = 2L * 1024L * 1024L,
    val mediaDurationMs: Long = 0L,
    val imagePixels: Long = 0L,
    val workbookCells: Int = 0,
    val priority: OperationPriority = OperationPriority.INTERACTIVE
)

enum class OperationAdmissionOutcome {
    ADMITTED,
    QUEUED_WAIT,
    THROTTLED_DEGRADE,
    REJECTED_RESOURCE
}

data class OperationAdmissionDecision(
    val outcome: OperationAdmissionOutcome,
    val reason: String,
    val recommendedMaxImageDim: Int,
    val recommendedVideoFps: Int,
    val storagePreflight: StoragePreflightResult
)

data class ActiveOperationEntry(
    val operationId: String,
    val studioLabel: String,
    val title: String,
    val phase: StudioWorkflowPhase,
    val progress: Float = 0f,
    val detail: String = "",
    val cancellable: Boolean = false,
    val priority: OperationPriority = OperationPriority.INTERACTIVE,
    val startedAtMs: Long = System.currentTimeMillis()
)

data class StoragePreflightResult(
    val availableBytes: Long,
    val requiredBytes: Long,
    val hasEnoughSpace: Boolean,
    val message: String
)

data class MemoryBudgetStatus(
    val usedHeapMb: Long,
    val maxHeapMb: Long,
    val freeRatio: Float,
    val recommendedMaxImageDim: Int
)

/**
 * Guards large media operations across Image, Video, Audio, Workflows, and Batch Processing:
 * - Enforces safe bitmap downsampling bounds based on live JVM heap budget.
 * - Preflights device storage availability before large renders/exports.
 * - Evaluates thermal, battery-saver, heap, and concurrency constraints via [evaluateOperationAdmission].
 * - Tracks active foreground operations & prevents duplicate conflicting submissions without
 *   corrupting in-flight file writes.
 * - Cleans abandoned preview/render temp caches safely.
 */
class MediaResourceManager(
    private val context: Context
) {
    private val _activeOperations = MutableStateFlow<List<ActiveOperationEntry>>(emptyList())
    val activeOperations: StateFlow<List<ActiveOperationEntry>> = _activeOperations.asStateFlow()

    private val cancelCallbacks = mutableMapOf<String, () -> Unit>()

    val previewCacheDir: File
        get() = File(context.cacheDir, "studio_previews").apply { mkdirs() }

    val renderTempDir: File
        get() = File(context.cacheDir, "studio_renders").apply { mkdirs() }

    fun queryMemoryBudget(): MemoryBudgetStatus {
        val rt = Runtime.getRuntime()
        val maxMem = rt.maxMemory().coerceAtLeast(64L * 1024L * 1024L)
        val usedMem = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val freeRatio = ((maxMem - usedMem).toFloat() / maxMem.toFloat()).coerceIn(0f, 1f)
        val recommendedDim = when {
            freeRatio < 0.20f -> 1280
            freeRatio < 0.35f -> 1920
            else -> 3072
        }
        return MemoryBudgetStatus(
            usedHeapMb = usedMem / (1024L * 1024L),
            maxHeapMb = maxMem / (1024L * 1024L),
            freeRatio = freeRatio,
            recommendedMaxImageDim = recommendedDim
        )
    }

    fun computeSafeSampleSize(width: Int, height: Int, maxDim: Int): Int {
        if (width <= 0 || height <= 0 || maxDim <= 0) return 1
        var sample = 1
        while (max(width, height) / sample > maxDim) {
            sample *= 2
        }
        return sample
    }

    fun readImageDimensions(file: File): Pair<Int, Int>? {
        if (!file.exists()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
    }

    fun checkStoragePreflight(
        targetDir: File = context.filesDir,
        estimatedOutputBytes: Long
    ): StoragePreflightResult {
        val required = (estimatedOutputBytes * 1.25).toLong().coerceAtLeast(512L * 1024L)
        val avail = runCatching {
            val dir = targetDir.apply { mkdirs() }
            val statBytes = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(0L)
            if (statBytes > 0L) statBytes else dir.usableSpace.takeIf { it > 0L } ?: Long.MAX_VALUE
        }.getOrElse { Long.MAX_VALUE }

        val ok = avail >= required
        val msg = if (ok) {
            "Storage OK (${PdfValidationAndIo.formatBytes(avail)} free)"
        } else {
            "Insufficient local storage: needs ~${PdfValidationAndIo.formatBytes(required)}, only ${PdfValidationAndIo.formatBytes(avail)} available."
        }
        return StoragePreflightResult(
            availableBytes = avail,
            requiredBytes = required,
            hasEnoughSpace = ok,
            message = msg
        )
    }

    fun inspectDeviceCapabilities(): DeviceMediaCapabilities {
        val mem = queryMemoryBudget()
        val availHeapMb = (mem.maxHeapMb - mem.usedHeapMb).coerceAtLeast(0L)
        val isLowMem = mem.freeRatio < 0.18f
        val pm = runCatching { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }.getOrNull()
        val powerSave = runCatching { pm?.isPowerSaveMode == true }.getOrDefault(false)
        val (thermalLabel, throttled) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                when (pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) {
                    PowerManager.THERMAL_STATUS_NONE -> "Nominal" to false
                    PowerManager.THERMAL_STATUS_LIGHT -> "Warm (Light)" to false
                    PowerManager.THERMAL_STATUS_MODERATE -> "Moderate Load" to false
                    PowerManager.THERMAL_STATUS_SEVERE -> "High Thermal Load" to true
                    PowerManager.THERMAL_STATUS_CRITICAL,
                    PowerManager.THERMAL_STATUS_EMERGENCY,
                    PowerManager.THERMAL_STATUS_SHUTDOWN -> "Critical Thermal Throttle" to true
                    else -> "Nominal" to false
                }
            }.getOrDefault("Nominal" to false)
        } else {
            "Nominal" to false
        }
        val maxFps = when {
            throttled || isLowMem || powerSave -> 24
            else -> 30
        }
        val maxImgDim = if (powerSave || throttled) minOf(mem.recommendedMaxImageDim, 1920) else mem.recommendedMaxImageDim
        return DeviceMediaCapabilities(
            thermalStatusLabel = thermalLabel,
            isThermalThrottled = throttled,
            isPowerSaveMode = powerSave,
            availableHeapMb = availHeapMb,
            isLowMemory = isLowMem,
            maxRecommendedVideoFps = maxFps,
            recommendedMaxImageDim = maxImgDim
        )
    }

    /**
     * Controlled resource-aware scheduling decision (Forge Studio 2.6 Stage Six):
     * - Rejects workloads that would exhaust local storage before touching files.
     * - Defers background work cleanly ([OperationAdmissionOutcome.QUEUED_WAIT]) while interactive
     *   work is writing/rendering so no in-flight file write is ever unsafely preempted.
     * - Recommends bounded degradation ([OperationAdmissionOutcome.THROTTLED_DEGRADE]) under
     *   thermal pressure, battery saver, or low heap headroom.
     */
    fun evaluateOperationAdmission(
        estimate: OperationWorkloadEstimate,
        targetDir: File = context.filesDir
    ): OperationAdmissionDecision {
        val storage = checkStoragePreflight(targetDir, estimate.estimatedOutputBytes)
        val caps = inspectDeviceCapabilities()

        if (!storage.hasEnoughSpace) {
            return OperationAdmissionDecision(
                outcome = OperationAdmissionOutcome.REJECTED_RESOURCE,
                reason = storage.message,
                recommendedMaxImageDim = caps.recommendedMaxImageDim,
                recommendedVideoFps = caps.maxRecommendedVideoFps,
                storagePreflight = storage
            )
        }

        val estimatedPixelBytes = estimate.imagePixels * 4L
        if (estimatedPixelBytes > 0L && caps.isLowMemory && estimatedPixelBytes > (caps.availableHeapMb.coerceAtLeast(16L) * 1024L * 1024L * 2L)) {
            return OperationAdmissionDecision(
                outcome = OperationAdmissionOutcome.THROTTLED_DEGRADE,
                reason = "Large image workload under low heap (${caps.availableHeapMb} MB free): downsampling preview/working pass to ${caps.recommendedMaxImageDim}px.",
                recommendedMaxImageDim = minOf(caps.recommendedMaxImageDim, 1280),
                recommendedVideoFps = 24,
                storagePreflight = storage
            )
        }

        val busyInteractive = _activeOperations.value.any {
            it.phase.isBusy && it.priority == OperationPriority.INTERACTIVE
        }
        if (estimate.priority == OperationPriority.BACKGROUND && busyInteractive) {
            return OperationAdmissionDecision(
                outcome = OperationAdmissionOutcome.QUEUED_WAIT,
                reason = "Deferred safely while an active interactive studio operation completes.",
                recommendedMaxImageDim = caps.recommendedMaxImageDim,
                recommendedVideoFps = caps.maxRecommendedVideoFps,
                storagePreflight = storage
            )
        }

        if (caps.isThermalThrottled || caps.isPowerSaveMode) {
            val detail = buildString {
                if (caps.isThermalThrottled) append("Thermal status: ${caps.thermalStatusLabel}. ")
                if (caps.isPowerSaveMode) append("Battery Saver active. ")
                append("Running in bounded resource mode (max ${caps.maxRecommendedVideoFps} fps, ${caps.recommendedMaxImageDim}px working canvas).")
            }
            return OperationAdmissionDecision(
                outcome = if (estimate.priority == OperationPriority.BACKGROUND && caps.isThermalThrottled) {
                    OperationAdmissionOutcome.QUEUED_WAIT
                } else {
                    OperationAdmissionOutcome.THROTTLED_DEGRADE
                },
                reason = detail,
                recommendedMaxImageDim = caps.recommendedMaxImageDim,
                recommendedVideoFps = caps.maxRecommendedVideoFps,
                storagePreflight = storage
            )
        }

        return OperationAdmissionDecision(
            outcome = OperationAdmissionOutcome.ADMITTED,
            reason = "Resources nominal (${caps.availableHeapMb} MB heap headroom, ${storage.message}).",
            recommendedMaxImageDim = caps.recommendedMaxImageDim,
            recommendedVideoFps = caps.maxRecommendedVideoFps,
            storagePreflight = storage
        )
    }

    /**
     * Interactive foreground tasks preempt background work: returns false when an interactive
     * operation is currently busy or device is thermally throttled.
     */
    fun canStartBackgroundOperation(): Boolean {
        val busyInteractive = _activeOperations.value.any {
            it.phase.isBusy && it.priority == OperationPriority.INTERACTIVE
        }
        if (busyInteractive) return false
        return !inspectDeviceCapabilities().isThermalThrottled
    }

    /**
     * Registers an active operation. Returns false if an identical operationId is already running
     * (duplicate-submission guard) or if a background operation is deferred while interactive work runs.
     */
    @Synchronized
    fun beginOperation(
        operationId: String,
        studioLabel: String,
        title: String,
        phase: StudioWorkflowPhase = StudioWorkflowPhase.PROCESSING,
        detail: String = "",
        priority: OperationPriority = OperationPriority.INTERACTIVE,
        onCancel: (() -> Unit)? = null
    ): Boolean {
        if (_activeOperations.value.any { it.operationId == operationId && it.phase.isBusy }) {
            return false
        }
        if (priority == OperationPriority.BACKGROUND &&
            _activeOperations.value.any { it.phase.isBusy && it.priority == OperationPriority.INTERACTIVE }
        ) {
            return false
        }
        if (onCancel != null) {
            cancelCallbacks[operationId] = onCancel
        }
        val entry = ActiveOperationEntry(
            operationId = operationId,
            studioLabel = studioLabel,
            title = title,
            phase = phase,
            progress = 0f,
            detail = detail,
            cancellable = onCancel != null,
            priority = priority
        )
        _activeOperations.update { listOf(entry) + it.filterNot { op -> op.operationId == operationId } }
        return true
    }

    fun updateOperation(
        operationId: String,
        phase: StudioWorkflowPhase? = null,
        progress: Float? = null,
        detail: String? = null
    ) {
        _activeOperations.update { list ->
            list.map { op ->
                if (op.operationId == operationId) {
                    op.copy(
                        phase = phase ?: op.phase,
                        progress = progress?.coerceIn(0f, 1f) ?: op.progress,
                        detail = detail ?: op.detail
                    )
                } else op
            }
        }
    }

    @Synchronized
    fun finishOperation(operationId: String, finalPhase: StudioWorkflowPhase, detail: String = "") {
        cancelCallbacks.remove(operationId)
        _activeOperations.update { list ->
            list.map { op ->
                if (op.operationId == operationId) {
                    op.copy(
                        phase = finalPhase,
                        progress = if (finalPhase == StudioWorkflowPhase.COMPLETED) 1f else op.progress,
                        detail = detail.ifBlank { op.detail },
                        cancellable = false
                    )
                } else op
            }.take(20)
        }
    }

    fun requestCancelOperation(operationId: String): Boolean {
        val cb = synchronized(this) { cancelCallbacks[operationId] } ?: return false
        cb.invoke()
        updateOperation(operationId, phase = StudioWorkflowPhase.CANCELLED, detail = "Cancelling safely…")
        return true
    }

    fun createRenderTempFile(prefix: String, ext: String): File {
        val safe = prefix.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "render" }
        return File(renderTempDir, "${safe}_${System.nanoTime()}.${ext.trimStart('.')}")
    }

    fun cleanupAbandonedTemps(maxAgeMs: Long = 2L * 60L * 60L * 1000L, forceAll: Boolean = false): Long {
        val now = System.currentTimeMillis()
        var freed = 0L
        listOf(previewCacheDir, renderTempDir).forEach { dir ->
            dir.listFiles()?.forEach { f ->
                if (forceAll || (now - f.lastModified()) >= maxAgeMs) {
                    freed += if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                    f.deleteRecursively()
                }
            }
        }
        return freed
    }

    fun creativeCacheBytes(): Long =
        listOf(previewCacheDir, renderTempDir).sumOf { dir ->
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
}
