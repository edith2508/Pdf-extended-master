package com.example.engine

import android.content.Context
import com.example.domain.model.EditingSessionRecord
import com.example.domain.model.EditingStudioKind
import com.example.domain.model.EditingVersionSnapshot
import com.example.domain.model.ExpandedFileCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class RecoveryCandidateSource(val label: String) {
    WORKING_DRAFT("Latest Draft"),
    BACKUP_RECOVERY("Backup Recovery"),
    MANUAL_SNAPSHOT("Named Checkpoint"),
    AUTO_CHECKPOINT("Auto Checkpoint")
}

/**
 * Represents a single recoverable editing state candidate presented when multiple
 * drafts, backup files, or checkpoints exist for a document/studio.
 */
data class RecoverableSessionCandidate(
    val candidateId: String,
    val sessionId: String,
    val title: String,
    val studioKind: EditingStudioKind,
    val source: RecoveryCandidateSource,
    val timestampMs: Long,
    val summary: String,
    val payloadJson: String,
    val hasUnsavedChanges: Boolean,
    val isNewest: Boolean = false
)

/**
 * Local disk-backed session store for Forge Studio universal editing sessions.
 * Uses per-session mutex serialization, atomic temp-file writes with parse verification,
 * backup recovery fallback, multi-state candidate listing, and abandoned temp cleanup.
 */
class EditingSessionStore(
    private val context: Context
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val sessionLocks = ConcurrentHashMap<String, Mutex>()
    private val storeLock = Mutex()

    private val sessionsDir: File
        get() = File(context.filesDir, "editing_sessions").apply { mkdirs() }

    private val _sessions = MutableStateFlow<List<EditingSessionRecord>>(loadAllFromDiskSync())
    val sessions: StateFlow<List<EditingSessionRecord>> = _sessions.asStateFlow()

    private fun lockFor(sessionId: String): Mutex =
        sessionLocks.computeIfAbsent(sessionId) { Mutex() }

    private fun sessionFile(sessionId: String): File {
        val safeId = sessionId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(sessionsDir, "$safeId.json")
    }

    private fun backupFile(target: File): File = File(sessionsDir, "${target.name}.bak")

    private fun parseSafe(file: File): EditingSessionRecord? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching { json.decodeFromString<EditingSessionRecord>(file.readText()) }.getOrNull()
    }

    private fun loadAllFromDiskSync(): List<EditingSessionRecord> {
        val primaryFiles = sessionsDir.listFiles { f -> f.isFile && f.extension == "json" }.orEmpty()
        val byId = LinkedHashMap<String, EditingSessionRecord>()

        primaryFiles.forEach { f ->
            val primary = parseSafe(f)
            val backup = parseSafe(backupFile(f))
            // Never silently replace a newer valid state with an older backup
            val winner = when {
                primary != null && backup != null -> if (primary.updatedAt >= backup.updatedAt) primary else backup
                primary != null -> primary
                backup != null -> backup
                else -> null
            }
            if (winner != null) {
                val prev = byId[winner.sessionId]
                if (prev == null || winner.updatedAt >= prev.updatedAt) {
                    byId[winner.sessionId] = winner
                }
            }
        }
        // Recover orphan .bak files if primary was lost mid-write
        sessionsDir.listFiles { f -> f.isFile && f.name.endsWith(".json.bak") }.orEmpty().forEach { bak ->
            val rec = parseSafe(bak)
            if (rec != null) {
                val prev = byId[rec.sessionId]
                if (prev == null || rec.updatedAt > prev.updatedAt) {
                    byId[rec.sessionId] = rec
                }
            }
        }
        return byId.values.sortedByDescending { it.updatedAt }
    }

    private fun persistAtomic(record: EditingSessionRecord) {
        val target = sessionFile(record.sessionId)
        val tmp = File(sessionsDir, "${target.name}.${System.nanoTime()}.tmp")
        val bak = backupFile(target)
        val serialized = json.encodeToString(record)
        try {
            tmp.writeText(serialized)
            // Verify written JSON is parseable before touching existing target
            json.decodeFromString<EditingSessionRecord>(tmp.readText())

            if (target.exists() && target.length() > 0L) {
                val existingPrimary = parseSafe(target)
                if (existingPrimary != null) {
                    // Retain last known-good primary as .bak before swap
                    target.copyTo(bak, overwrite = true)
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } finally {
            if (tmp.exists()) {
                runCatching { tmp.delete() }
            }
        }
    }

    suspend fun reloadFromDisk(): List<EditingSessionRecord> = withContext(Dispatchers.IO) {
        storeLock.withLock {
            val loaded = loadAllFromDiskSync()
            _sessions.value = loaded
            loaded
        }
    }

    suspend fun saveWorkingDraft(
        sessionId: String? = null,
        studioKind: EditingStudioKind,
        fileCategory: ExpandedFileCategory,
        title: String,
        formatExtension: String,
        sourceDocumentId: Long? = null,
        sourceFilePath: String? = null,
        workingPayloadJson: String,
        hasUnsavedChanges: Boolean
    ): EditingSessionRecord = withContext(Dispatchers.IO) {
        val id = sessionId?.takeIf { it.isNotBlank() } ?: "sess_${UUID.randomUUID().toString().take(12)}"
        lockFor(id).withLock {
            val existing = _sessions.value.firstOrNull { it.sessionId == id }
                ?: parseSafe(sessionFile(id))
            val now = maxOf(System.currentTimeMillis(), (existing?.updatedAt ?: 0L) + 1L)
            val updated = (existing ?: EditingSessionRecord(
                sessionId = id,
                studioKind = studioKind,
                fileCategory = fileCategory,
                title = title,
                formatExtension = formatExtension,
                sourceDocumentId = sourceDocumentId,
                sourceFilePath = sourceFilePath,
                workingPayloadJson = workingPayloadJson,
                hasUnsavedChanges = hasUnsavedChanges,
                createdAt = now,
                updatedAt = now
            )).copy(
                title = title,
                formatExtension = formatExtension,
                sourceDocumentId = sourceDocumentId ?: existing?.sourceDocumentId,
                sourceFilePath = sourceFilePath ?: existing?.sourceFilePath,
                workingPayloadJson = workingPayloadJson,
                hasUnsavedChanges = hasUnsavedChanges,
                updatedAt = now
            )
            persistAtomic(updated)
            refreshStateWith(updated)
            updated
        }
    }

    suspend fun addVersionSnapshot(
        sessionId: String,
        label: String,
        summary: String,
        payloadJson: String,
        maxSnapshots: Int = 25,
        isAutoCheckpoint: Boolean = false
    ): EditingSessionRecord? = withContext(Dispatchers.IO) {
        lockFor(sessionId).withLock {
            val existing = _sessions.value.firstOrNull { it.sessionId == sessionId }
                ?: parseSafe(sessionFile(sessionId))
                ?: return@withLock null
            val now = maxOf(System.currentTimeMillis(), existing.updatedAt + 1L)
            val snapshot = EditingVersionSnapshot(
                snapshotId = "snap_${UUID.randomUUID().toString().take(8)}",
                label = label.ifBlank { if (isAutoCheckpoint) "Auto Checkpoint" else "Snapshot" },
                timestampMs = now,
                summary = summary,
                payloadJson = payloadJson,
                isAutoCheckpoint = isAutoCheckpoint
            )
            val combined = listOf(snapshot) + existing.versionSnapshots
            val manual = combined.filterNot { it.isAutoCheckpoint }
            val autos = combined.filter { it.isAutoCheckpoint }.take((maxSnapshots - manual.size).coerceAtLeast(5))
            val updatedSnapshots = (manual + autos).sortedByDescending { it.timestampMs }.take(maxSnapshots)
            val updated = existing.copy(
                versionSnapshots = updatedSnapshots,
                updatedAt = now
            )
            persistAtomic(updated)
            refreshStateWith(updated)
            updated
        }
    }

    /**
     * Creates an automatic recovery checkpoint only when content has materially changed and at least
     * [minIntervalMs] elapsed since the previous checkpoint, avoiding excessive snapshot bloat.
     */
    suspend fun maybeAddAutoCheckpoint(
        sessionId: String,
        summary: String,
        payloadJson: String,
        minIntervalMs: Long = 35_000L
    ): EditingSessionRecord? = withContext(Dispatchers.IO) {
        val existing = _sessions.value.firstOrNull { it.sessionId == sessionId } ?: return@withContext null
        val latest = existing.versionSnapshots.firstOrNull()
        val now = System.currentTimeMillis()
        if (latest != null && latest.payloadJson == payloadJson) return@withContext existing
        if (latest != null && latest.isAutoCheckpoint && (now - latest.timestampMs) < minIntervalMs) {
            return@withContext existing
        }
        addVersionSnapshot(
            sessionId = sessionId,
            label = "Auto Checkpoint",
            summary = summary,
            payloadJson = payloadJson,
            isAutoCheckpoint = true
        )
    }

    suspend fun renameVersionSnapshot(
        sessionId: String,
        snapshotId: String,
        newLabel: String
    ): EditingSessionRecord? = withContext(Dispatchers.IO) {
        lockFor(sessionId).withLock {
            val existing = _sessions.value.firstOrNull { it.sessionId == sessionId } ?: return@withLock null
            val clean = newLabel.trim()
            if (clean.isEmpty()) return@withLock existing
            val updatedSnapshots = existing.versionSnapshots.map { snap ->
                if (snap.snapshotId == snapshotId) snap.copy(label = clean, isAutoCheckpoint = false) else snap
            }
            val updated = existing.copy(
                versionSnapshots = updatedSnapshots,
                updatedAt = maxOf(System.currentTimeMillis(), existing.updatedAt + 1L)
            )
            persistAtomic(updated)
            refreshStateWith(updated)
            updated
        }
    }

    suspend fun deleteVersionSnapshot(
        sessionId: String,
        snapshotId: String
    ): EditingSessionRecord? = withContext(Dispatchers.IO) {
        lockFor(sessionId).withLock {
            val existing = _sessions.value.firstOrNull { it.sessionId == sessionId } ?: return@withLock null
            val updated = existing.copy(
                versionSnapshots = existing.versionSnapshots.filterNot { it.snapshotId == snapshotId },
                updatedAt = maxOf(System.currentTimeMillis(), existing.updatedAt + 1L)
            )
            persistAtomic(updated)
            refreshStateWith(updated)
            updated
        }
    }

    suspend fun recordExportOutput(
        sessionId: String,
        outputPath: String,
        isFinalCommit: Boolean
    ): EditingSessionRecord? = withContext(Dispatchers.IO) {
        lockFor(sessionId).withLock {
            val existing = _sessions.value.firstOrNull { it.sessionId == sessionId } ?: return@withLock null
            val now = maxOf(System.currentTimeMillis(), existing.updatedAt + 1L)
            val updated = if (isFinalCommit) {
                existing.copy(
                    finalOutputPaths = (listOf(outputPath) + existing.finalOutputPaths).distinct().take(15),
                    hasUnsavedChanges = false,
                    updatedAt = now
                )
            } else {
                existing.copy(
                    intermediateOutputPaths = (listOf(outputPath) + existing.intermediateOutputPaths).distinct().take(15),
                    updatedAt = now
                )
            }
            persistAtomic(updated)
            refreshStateWith(updated)
            updated
        }
    }

    suspend fun findRecoverableSession(
        studioKind: EditingStudioKind,
        sourceFilePath: String? = null
    ): EditingSessionRecord? = withContext(Dispatchers.IO) {
        val all = _sessions.value
        if (!sourceFilePath.isNullOrBlank()) {
            all.filter { it.studioKind == studioKind && it.sourceFilePath == sourceFilePath }
                .maxByOrNull { it.updatedAt }
        } else {
            all.filter { it.studioKind == studioKind && it.hasUnsavedChanges }.maxByOrNull { it.updatedAt }
                ?: all.filter { it.studioKind == studioKind }.maxByOrNull { it.updatedAt }
        }
    }

    /**
     * Lists all recoverable state candidates (working drafts, backup recovery files if distinct,
     * and recent checkpoints) ordered newest-first so users can safely choose when multiple
     * recoverable states exist without ever silently overwriting newer work with older state.
     */
    suspend fun listRecoverableCandidates(
        studioKind: EditingStudioKind? = null,
        sourceFilePath: String? = null
    ): List<RecoverableSessionCandidate> = withContext(Dispatchers.IO) {
        val matchingSessions = _sessions.value.filter { rec ->
            (studioKind == null || rec.studioKind == studioKind) &&
                (sourceFilePath.isNullOrBlank() || rec.sourceFilePath == sourceFilePath)
        }
        val candidates = mutableListOf<RecoverableSessionCandidate>()

        matchingSessions.forEach { rec ->
            if (rec.workingPayloadJson.isNotBlank()) {
                candidates += RecoverableSessionCandidate(
                    candidateId = "${rec.sessionId}_draft",
                    sessionId = rec.sessionId,
                    title = rec.title,
                    studioKind = rec.studioKind,
                    source = RecoveryCandidateSource.WORKING_DRAFT,
                    timestampMs = rec.updatedAt,
                    summary = if (rec.hasUnsavedChanges) "Unsaved working draft" else "Last saved draft",
                    payloadJson = rec.workingPayloadJson,
                    hasUnsavedChanges = rec.hasUnsavedChanges
                )
            }
            val bakRec = parseSafe(backupFile(sessionFile(rec.sessionId)))
            if (bakRec != null && bakRec.workingPayloadJson != rec.workingPayloadJson) {
                candidates += RecoverableSessionCandidate(
                    candidateId = "${rec.sessionId}_bak_${bakRec.updatedAt}",
                    sessionId = rec.sessionId,
                    title = bakRec.title,
                    studioKind = bakRec.studioKind,
                    source = RecoveryCandidateSource.BACKUP_RECOVERY,
                    timestampMs = bakRec.updatedAt,
                    summary = "Previous atomic backup state",
                    payloadJson = bakRec.workingPayloadJson,
                    hasUnsavedChanges = bakRec.hasUnsavedChanges
                )
            }
            rec.versionSnapshots.take(4).forEach { snap ->
                candidates += RecoverableSessionCandidate(
                    candidateId = "${rec.sessionId}_${snap.snapshotId}",
                    sessionId = rec.sessionId,
                    title = "${rec.title} · ${snap.label}",
                    studioKind = rec.studioKind,
                    source = if (snap.isAutoCheckpoint) RecoveryCandidateSource.AUTO_CHECKPOINT else RecoveryCandidateSource.MANUAL_SNAPSHOT,
                    timestampMs = snap.timestampMs,
                    summary = snap.summary.ifBlank { snap.label },
                    payloadJson = snap.payloadJson,
                    hasUnsavedChanges = rec.hasUnsavedChanges
                )
            }
        }

        val sorted = candidates.sortedByDescending { it.timestampMs }
        sorted.mapIndexed { idx, c -> c.copy(isNewest = idx == 0) }
    }

    /**
     * Removes abandoned `.tmp` files left behind by interrupted writes without touching
     * live `.json` drafts or valid `.bak` recovery files.
     */
    suspend fun cleanupAbandonedTempFiles(maxAgeMs: Long = 30L * 60L * 1000L, forceAll: Boolean = false): Int =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            var removed = 0
            sessionsDir.listFiles { f -> f.isFile && f.name.endsWith(".tmp") }.orEmpty().forEach { tmp ->
                if (forceAll || (now - tmp.lastModified()) >= maxAgeMs) {
                    if (tmp.delete()) removed++
                }
            }
            removed
        }

    suspend fun getSessionById(sessionId: String): EditingSessionRecord? = withContext(Dispatchers.IO) {
        _sessions.value.firstOrNull { it.sessionId == sessionId }
            ?: parseSafe(sessionFile(sessionId))
            ?: parseSafe(backupFile(sessionFile(sessionId)))
    }

    suspend fun deleteSession(sessionId: String) = withContext(Dispatchers.IO) {
        lockFor(sessionId).withLock {
            val f = sessionFile(sessionId)
            f.delete()
            backupFile(f).delete()
            storeLock.withLock {
                _sessions.value = _sessions.value.filterNot { it.sessionId == sessionId }
            }
        }
    }

    private suspend fun refreshStateWith(record: EditingSessionRecord) {
        storeLock.withLock {
            val others = _sessions.value.filterNot { it.sessionId == record.sessionId }
            _sessions.value = (listOf(record) + others).sortedByDescending { it.updatedAt }
        }
    }
}

