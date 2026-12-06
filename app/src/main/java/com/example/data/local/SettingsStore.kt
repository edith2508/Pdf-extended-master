package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.CompressionLevel
import com.example.domain.model.PageSizePreset
import com.example.domain.model.ScannerFilter
import com.example.ui.theme.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import java.io.IOException

private val Context.pdfMasterDataStore: DataStore<Preferences> by preferencesDataStore(name = "pdf_master_settings")

@Serializable
data class AppSettings(
    val themeMode: String = ThemePreference.SYSTEM.name,
    val defaultPageSize: String = PageSizePreset.A4.name,
    val defaultImageQuality: Int = 85,
    val defaultCompression: String = CompressionLevel.MEDIUM.name,
    val defaultImageExportDpi: Int = 150,
    val defaultScannerFilter: String = ScannerFilter.ENHANCED_COLOR.name,
    val ocrAutoSuggestOnScan: Boolean = true,
    val ocrLanguageLabel: String = "Latin (On-Device Bundled)",
    val stripMetadataByDefault: Boolean = false,
    val warnOnSignedModification: Boolean = true,
    val preserveOriginalsAlways: Boolean = true,
    val defaultSaveSubfolder: String = "Documents",
    val lastActiveProjectId: Long = -1L,
    val lastActiveProjectName: String = ""
) {
    fun themePreference(): ThemePreference =
        ThemePreference.entries.firstOrNull { it.name == themeMode } ?: ThemePreference.SYSTEM

    fun pageSizePreset(): PageSizePreset =
        PageSizePreset.entries.firstOrNull { it.name == defaultPageSize } ?: PageSizePreset.A4

    fun compressionLevel(): CompressionLevel =
        CompressionLevel.entries.firstOrNull { it.name == defaultCompression } ?: CompressionLevel.MEDIUM

    fun scannerFilter(): ScannerFilter =
        ScannerFilter.entries.firstOrNull { it.name == defaultScannerFilter } ?: ScannerFilter.ENHANCED_COLOR
}

class SettingsStore(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DEFAULT_PAGE_SIZE = stringPreferencesKey("default_page_size")
        val DEFAULT_IMAGE_QUALITY = intPreferencesKey("default_image_quality")
        val DEFAULT_COMPRESSION = stringPreferencesKey("default_compression")
        val DEFAULT_EXPORT_DPI = intPreferencesKey("default_export_dpi")
        val DEFAULT_SCANNER_FILTER = stringPreferencesKey("default_scanner_filter")
        val OCR_AUTO_SUGGEST = booleanPreferencesKey("ocr_auto_suggest")
        val STRIP_METADATA = booleanPreferencesKey("strip_metadata")
        val WARN_SIGNED = booleanPreferencesKey("warn_signed")
        val PRESERVE_ORIGINALS = booleanPreferencesKey("preserve_originals")
        val SAVE_SUBFOLDER = stringPreferencesKey("save_subfolder")
        val LAST_ACTIVE_PROJECT_ID = longPreferencesKey("last_active_project_id")
        val LAST_ACTIVE_PROJECT_NAME = stringPreferencesKey("last_active_project_name")
    }

    val settingsFlow: Flow<AppSettings> = context.pdfMasterDataStore.data
        .catch { ex ->
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { prefs ->
            AppSettings(
                themeMode = prefs[Keys.THEME_MODE] ?: ThemePreference.SYSTEM.name,
                defaultPageSize = prefs[Keys.DEFAULT_PAGE_SIZE] ?: PageSizePreset.A4.name,
                defaultImageQuality = prefs[Keys.DEFAULT_IMAGE_QUALITY] ?: 85,
                defaultCompression = prefs[Keys.DEFAULT_COMPRESSION] ?: CompressionLevel.MEDIUM.name,
                defaultImageExportDpi = prefs[Keys.DEFAULT_EXPORT_DPI] ?: 150,
                defaultScannerFilter = prefs[Keys.DEFAULT_SCANNER_FILTER] ?: ScannerFilter.ENHANCED_COLOR.name,
                ocrAutoSuggestOnScan = prefs[Keys.OCR_AUTO_SUGGEST] ?: true,
                stripMetadataByDefault = prefs[Keys.STRIP_METADATA] ?: false,
                warnOnSignedModification = prefs[Keys.WARN_SIGNED] ?: true,
                preserveOriginalsAlways = prefs[Keys.PRESERVE_ORIGINALS] ?: true,
                defaultSaveSubfolder = prefs[Keys.SAVE_SUBFOLDER] ?: "Documents",
                lastActiveProjectId = prefs[Keys.LAST_ACTIVE_PROJECT_ID] ?: -1L,
                lastActiveProjectName = prefs[Keys.LAST_ACTIVE_PROJECT_NAME] ?: ""
            )
        }

    suspend fun snapshot(): AppSettings = settingsFlow.first()

    suspend fun setLastActiveProject(projectId: Long?, projectName: String?) {
        context.pdfMasterDataStore.edit { prefs ->
            prefs[Keys.LAST_ACTIVE_PROJECT_ID] = projectId ?: -1L
            prefs[Keys.LAST_ACTIVE_PROJECT_NAME] = projectName.orEmpty()
        }
    }

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val current = snapshot()
        val updated = transform(current)
        context.pdfMasterDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = updated.themeMode
            prefs[Keys.DEFAULT_PAGE_SIZE] = updated.defaultPageSize
            prefs[Keys.DEFAULT_IMAGE_QUALITY] = updated.defaultImageQuality
            prefs[Keys.DEFAULT_COMPRESSION] = updated.defaultCompression
            prefs[Keys.DEFAULT_EXPORT_DPI] = updated.defaultImageExportDpi
            prefs[Keys.DEFAULT_SCANNER_FILTER] = updated.defaultScannerFilter
            prefs[Keys.OCR_AUTO_SUGGEST] = updated.ocrAutoSuggestOnScan
            prefs[Keys.STRIP_METADATA] = updated.stripMetadataByDefault
            prefs[Keys.WARN_SIGNED] = updated.warnOnSignedModification
            prefs[Keys.PRESERVE_ORIGINALS] = updated.preserveOriginalsAlways
            prefs[Keys.SAVE_SUBFOLDER] = updated.defaultSaveSubfolder
            prefs[Keys.LAST_ACTIVE_PROJECT_ID] = updated.lastActiveProjectId
            prefs[Keys.LAST_ACTIVE_PROJECT_NAME] = updated.lastActiveProjectName
        }
    }
}
