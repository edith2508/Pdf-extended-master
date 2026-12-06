package com.example.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.toolProfilesDataStore by preferencesDataStore(name = "forge_tool_profiles_v2")

/**
 * Reusable one-time input and tool configuration profiles ("Enter once, reuse everywhere").
 * Strictly excludes sensitive security credentials (passwords, encryption keys, private certificates).
 */
@Serializable
data class WatermarkToolProfile(
    val text: String = "CONFIDENTIAL",
    val opacity: Float = 0.25f,
    val rotationDeg: Float = 45f,
    val fontSizePt: Float = 36f,
    val position: String = "DIAGONAL",
    val colorArgb: Long = 0xFF6B7280L,
    val placeInBackground: Boolean = false
)

@Serializable
data class HeaderFooterToolProfile(
    val headerText: String = "",
    val footerText: String = "Page {page} of {total}",
    val alignment: Int = 1,
    val fontSizePt: Float = 9.5f,
    val marginPt: Float = 26f,
    val skipFirstPage: Boolean = false
)

@Serializable
data class PageNumbersToolProfile(
    val prefix: String = "Page ",
    val suffix: String = " of {total}",
    val style: String = "ARABIC",
    val position: String = "BOTTOM_CENTER",
    val fontSizePt: Float = 10f,
    val colorArgb: Long = 0xFF1F2937L,
    val skipFirstPage: Boolean = false
)

@Serializable
data class MetadataDefaultsProfile(
    val defaultAuthor: String = "",
    val defaultCreator: String = "Forge Studio",
    val defaultKeywords: String = ""
)

@Serializable
data class PdfCompressProfile(
    val level: String = "MEDIUM",
    val jpegQuality: Int = 72,
    val maxImageDpi: Int = 150,
    val stripMetadata: Boolean = false
)

@Serializable
data class PdfCreateProfile(
    val pageSize: String = "A4",
    val landscape: Boolean = false,
    val marginPt: Float = 36f,
    val jpegQuality: Int = 84
)

@Serializable
data class PdfToImagesProfile(
    val format: String = "PNG",
    val dpi: Int = 150,
    val quality: Int = 90
)

@Serializable
data class PdfNUpProfile(
    val pagesPerSheet: Int = 2,
    val drawBorders: Boolean = true
)

@Serializable
data class PdfRedactionProfile(
    val labelText: String = "REDACTED",
    val burnLabel: Boolean = true
)

@Serializable
data class ImageExportProfile(
    val format: String = "JPEG",
    val quality: Int = 88,
    val targetMaxKb: String = "",
    val resizeMaxWidth: String = "",
    val watermarkText: String = "",
    val watermarkOpacity: Float = 0.45f
)

@Serializable
data class VideoExportProfile(
    val muteAudio: Boolean = false,
    val extraRotationDeg: Int = 0,
    val extractFrameCount: Int = 4
)

@Serializable
data class AudioExportProfile(
    val gainDb: Float = 0f,
    val normalize: Boolean = false,
    val trimSilence: Boolean = false,
    val speedFactor: Float = 1.0f
)

@Serializable
data class DocumentEditorProfile(
    val defaultFontFamily: String = "Sans",
    val defaultFontSizePt: Float = 11.5f,
    val defaultLineSpacing: Float = 1.25f,
    val defaultMarginPt: Float = 54f,
    val landscape: Boolean = false,
    val defaultHeaderText: String = "",
    val defaultFooterText: String = "",
    val showPageNumbers: Boolean = true
)

@Serializable
data class SpreadsheetEditorProfile(
    val defaultDelimiter: String = ",",
    val defaultEncoding: String = "UTF-8",
    val freezeHeaderRow: Boolean = true,
    val defaultColumnWidthDp: Int = 124,
    val autoRecalculateFormulas: Boolean = true
)

@Serializable
data class PresentationEditorProfile(
    val aspectRatio: String = "16:9",
    val defaultBackgroundArgb: Long = 0xFFFFFFFFL,
    val defaultAccentArgb: Long = 0xFF1D4ED8L,
    val defaultFontFamily: String = "Sans"
)

@Serializable
data class NamingConventionProfile(
    val defaultPrefix: String = "",
    val defaultSuffix: String = "",
    val appendTimestamp: Boolean = false
)

/**
 * Named reusable preset saved by the user for any compatible tool or studio.
 */
@Serializable
data class NamedToolProfile(
    val id: String,
    val toolKey: String,
    val name: String,
    val payloadJson: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class ToolProfilesSnapshot(
    val watermark: WatermarkToolProfile = WatermarkToolProfile(),
    val headerFooter: HeaderFooterToolProfile = HeaderFooterToolProfile(),
    val pageNumbers: PageNumbersToolProfile = PageNumbersToolProfile(),
    val metadataDefaults: MetadataDefaultsProfile = MetadataDefaultsProfile(),
    val pdfCompress: PdfCompressProfile = PdfCompressProfile(),
    val pdfCreate: PdfCreateProfile = PdfCreateProfile(),
    val pdfToImages: PdfToImagesProfile = PdfToImagesProfile(),
    val pdfNUp: PdfNUpProfile = PdfNUpProfile(),
    val pdfRedaction: PdfRedactionProfile = PdfRedactionProfile(),
    val imageExport: ImageExportProfile = ImageExportProfile(),
    val videoExport: VideoExportProfile = VideoExportProfile(),
    val audioExport: AudioExportProfile = AudioExportProfile(),
    val documentEditor: DocumentEditorProfile = DocumentEditorProfile(),
    val spreadsheetEditor: SpreadsheetEditorProfile = SpreadsheetEditorProfile(),
    val presentationEditor: PresentationEditorProfile = PresentationEditorProfile(),
    val naming: NamingConventionProfile = NamingConventionProfile(),
    val savedKeys: Set<String> = emptySet(),
    val namedProfiles: List<NamedToolProfile> = emptyList()
)

object ToolProfileKeys {
    const val WATERMARK = "watermark"
    const val HEADER_FOOTER = "header_footer"
    const val PAGE_NUMBERS = "page_numbers"
    const val METADATA_DEFAULTS = "metadata_defaults"
    const val PDF_COMPRESS = "pdf_compress"
    const val PDF_CREATE = "pdf_create"
    const val PDF_TO_IMAGES = "pdf_to_images"
    const val PDF_NUP = "pdf_nup"
    const val PDF_REDACTION = "pdf_redaction"
    const val IMAGE_EXPORT = "image_export"
    const val VIDEO_EXPORT = "video_export"
    const val AUDIO_EXPORT = "audio_export"
    const val DOCUMENT_EDITOR = "document_editor"
    const val SPREADSHEET_EDITOR = "spreadsheet_editor"
    const val PRESENTATION_EDITOR = "presentation_editor"
    const val NAMING = "naming"

    /**
     * Sensitive tool keys whose credentials/passwords must NEVER be cached as reusable profiles.
     */
    val SENSITIVE_NEVER_CACHE: Set<String> = setOf(
        "PROTECT_PDF",
        "UNLOCK_PDF",
        "SIGN_PDF",
        "password",
        "userPassword",
        "ownerPassword",
        "keystorePassword",
        "passphrase",
        "privateKey"
    )

    val allManagedProfiles: List<Pair<String, String>> = listOf(
        DOCUMENT_EDITOR to "Document Studio Page & Font Defaults",
        SPREADSHEET_EDITOR to "Spreadsheet Studio Grid & CSV Defaults",
        PRESENTATION_EDITOR to "Presentation Studio Slide Theme Defaults",
        WATERMARK to "Watermark Appearance & Text",
        HEADER_FOOTER to "Header & Footer Templates",
        PAGE_NUMBERS to "Page Numbering Style",
        METADATA_DEFAULTS to "Document Properties Defaults",
        PDF_COMPRESS to "PDF Compression Preset",
        PDF_CREATE to "PDF Page Layout & Margins",
        PDF_TO_IMAGES to "PDF-to-Image Export Settings",
        PDF_NUP to "N-Up Sheet Layout",
        PDF_REDACTION to "Redaction Label Settings",
        IMAGE_EXPORT to "Image Export & Watermark Defaults",
        VIDEO_EXPORT to "Video Export & Frame Capture",
        AUDIO_EXPORT to "Audio DSP Preset",
        NAMING to "Output File Naming Convention"
    )
}

class ToolProfileStore(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val snapshotKey = stringPreferencesKey("tool_profiles_json_v2")

    val profilesFlow: Flow<ToolProfilesSnapshot> = context.toolProfilesDataStore.data.map { prefs ->
        val raw = prefs[snapshotKey]
        if (raw.isNullOrBlank()) ToolProfilesSnapshot()
        else runCatching { json.decodeFromString<ToolProfilesSnapshot>(raw) }.getOrDefault(ToolProfilesSnapshot())
    }

    suspend fun snapshot(): ToolProfilesSnapshot = profilesFlow.first()

    suspend fun update(profileKey: String, transform: (ToolProfilesSnapshot) -> ToolProfilesSnapshot) {
        assertKeyNotSensitive(profileKey)
        context.toolProfilesDataStore.edit { prefs ->
            val current = readSnapshot(prefs[snapshotKey])
            val updated = transform(current).let { it.copy(savedKeys = it.savedKeys + profileKey) }
            prefs[snapshotKey] = json.encodeToString(updated)
        }
    }

    suspend fun saveNamedProfile(toolKey: String, name: String, payloadJson: String): NamedToolProfile {
        assertKeyNotSensitive(toolKey)
        require(name.isNotBlank()) { "Profile name cannot be blank." }
        assertPayloadNotSensitive(payloadJson)
        val entry = NamedToolProfile(
            id = "prof_${System.nanoTime()}",
            toolKey = toolKey,
            name = name.trim(),
            payloadJson = payloadJson,
            updatedAt = System.currentTimeMillis()
        )
        context.toolProfilesDataStore.edit { prefs ->
            val current = readSnapshot(prefs[snapshotKey])
            val next = current.namedProfiles.filterNot { it.toolKey == toolKey && it.name.equals(entry.name, true) } + entry
            prefs[snapshotKey] = json.encodeToString(current.copy(namedProfiles = next))
        }
        return entry
    }

    suspend fun duplicateNamedProfile(profileId: String, newName: String? = null): NamedToolProfile? {
        var created: NamedToolProfile? = null
        context.toolProfilesDataStore.edit { prefs ->
            val current = readSnapshot(prefs[snapshotKey])
            val source = current.namedProfiles.firstOrNull { it.id == profileId } ?: return@edit
            val copy = source.copy(
                id = "prof_${System.nanoTime()}",
                name = newName?.takeIf { it.isNotBlank() }?.trim() ?: "${source.name} (Copy)",
                updatedAt = System.currentTimeMillis()
            )
            created = copy
            prefs[snapshotKey] = json.encodeToString(current.copy(namedProfiles = current.namedProfiles + copy))
        }
        return created
    }

    suspend fun deleteNamedProfile(profileId: String) {
        context.toolProfilesDataStore.edit { prefs ->
            val current = readSnapshot(prefs[snapshotKey])
            val next = current.namedProfiles.filterNot { it.id == profileId }
            prefs[snapshotKey] = json.encodeToString(current.copy(namedProfiles = next))
        }
    }

    /**
     * Applies a saved named profile back to the active non-sensitive tool defaults.
     */
    suspend fun applyNamedProfile(profileId: String): Result<String> = runCatching {
        var appliedName = ""
        context.toolProfilesDataStore.edit { prefs ->
            val current = readSnapshot(prefs[snapshotKey])
            val target = current.namedProfiles.firstOrNull { it.id == profileId }
                ?: error("Named profile not found.")
            assertPayloadNotSensitive(target.payloadJson)
            appliedName = target.name
            val next = when (target.toolKey) {
                "workspace_preset" -> {
                    val parsed = json.decodeFromString<ToolProfilesSnapshot>(target.payloadJson)
                    parsed.copy(namedProfiles = current.namedProfiles)
                }
                ToolProfileKeys.NAMING -> {
                    val parsed = json.decodeFromString<NamingConventionProfile>(target.payloadJson)
                    current.copy(naming = parsed, savedKeys = current.savedKeys + ToolProfileKeys.NAMING)
                }
                ToolProfileKeys.PDF_COMPRESS -> {
                    val parsed = json.decodeFromString<PdfCompressProfile>(target.payloadJson)
                    current.copy(pdfCompress = parsed, savedKeys = current.savedKeys + ToolProfileKeys.PDF_COMPRESS)
                }
                ToolProfileKeys.IMAGE_EXPORT -> {
                    val parsed = json.decodeFromString<ImageExportProfile>(target.payloadJson)
                    current.copy(imageExport = parsed, savedKeys = current.savedKeys + ToolProfileKeys.IMAGE_EXPORT)
                }
                ToolProfileKeys.AUDIO_EXPORT -> {
                    val parsed = json.decodeFromString<AudioExportProfile>(target.payloadJson)
                    current.copy(audioExport = parsed, savedKeys = current.savedKeys + ToolProfileKeys.AUDIO_EXPORT)
                }
                else -> current
            }
            prefs[snapshotKey] = json.encodeToString(next)
        }
        appliedName
    }

    suspend fun resetProfile(profileKey: String) {
        context.toolProfilesDataStore.edit { prefs ->
            val current = readSnapshot(prefs[snapshotKey])
            val reset = when (profileKey) {
                ToolProfileKeys.WATERMARK -> current.copy(watermark = WatermarkToolProfile())
                ToolProfileKeys.HEADER_FOOTER -> current.copy(headerFooter = HeaderFooterToolProfile())
                ToolProfileKeys.PAGE_NUMBERS -> current.copy(pageNumbers = PageNumbersToolProfile())
                ToolProfileKeys.METADATA_DEFAULTS -> current.copy(metadataDefaults = MetadataDefaultsProfile())
                ToolProfileKeys.PDF_COMPRESS -> current.copy(pdfCompress = PdfCompressProfile())
                ToolProfileKeys.PDF_CREATE -> current.copy(pdfCreate = PdfCreateProfile())
                ToolProfileKeys.PDF_TO_IMAGES -> current.copy(pdfToImages = PdfToImagesProfile())
                ToolProfileKeys.PDF_NUP -> current.copy(pdfNUp = PdfNUpProfile())
                ToolProfileKeys.PDF_REDACTION -> current.copy(pdfRedaction = PdfRedactionProfile())
                ToolProfileKeys.IMAGE_EXPORT -> current.copy(imageExport = ImageExportProfile())
                ToolProfileKeys.VIDEO_EXPORT -> current.copy(videoExport = VideoExportProfile())
                ToolProfileKeys.AUDIO_EXPORT -> current.copy(audioExport = AudioExportProfile())
                ToolProfileKeys.DOCUMENT_EDITOR -> current.copy(documentEditor = DocumentEditorProfile())
                ToolProfileKeys.SPREADSHEET_EDITOR -> current.copy(spreadsheetEditor = SpreadsheetEditorProfile())
                ToolProfileKeys.PRESENTATION_EDITOR -> current.copy(presentationEditor = PresentationEditorProfile())
                ToolProfileKeys.NAMING -> current.copy(naming = NamingConventionProfile())
                else -> current
            }.copy(savedKeys = current.savedKeys - profileKey)
            prefs[snapshotKey] = json.encodeToString(reset)
        }
    }

    suspend fun resetAll() {
        context.toolProfilesDataStore.edit { prefs ->
            prefs[snapshotKey] = json.encodeToString(ToolProfilesSnapshot())
        }
    }

    suspend fun exportJson(): String = json.encodeToString(snapshot())

    suspend fun importJson(rawJson: String): Result<Unit> = runCatching {
        assertPayloadNotSensitive(rawJson)
        val parsed = json.decodeFromString<ToolProfilesSnapshot>(rawJson)
        val sanitizedNamed = parsed.namedProfiles.filter {
            it.toolKey !in ToolProfileKeys.SENSITIVE_NEVER_CACHE
        }
        context.toolProfilesDataStore.edit { prefs ->
            prefs[snapshotKey] = json.encodeToString(parsed.copy(namedProfiles = sanitizedNamed))
        }
    }

    fun applyNamingConvention(baseName: String, naming: NamingConventionProfile): String {
        val cleanBase = baseName.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").trim().ifBlank { "ForgeOutput" }
        val prefix = naming.defaultPrefix.trim()
        val suffix = naming.defaultSuffix.trim()
        return buildString {
            if (prefix.isNotEmpty()) append("${prefix}_")
            append(cleanBase)
            if (suffix.isNotEmpty()) append("_$suffix")
        }
    }

    private fun readSnapshot(raw: String?): ToolProfilesSnapshot =
        if (raw.isNullOrBlank()) ToolProfilesSnapshot()
        else runCatching { json.decodeFromString<ToolProfilesSnapshot>(raw) }.getOrDefault(ToolProfilesSnapshot())

    private fun assertKeyNotSensitive(key: String) {
        val lower = key.lowercase()
        require(
            key !in ToolProfileKeys.SENSITIVE_NEVER_CACHE &&
                !lower.contains("password") &&
                !lower.contains("passphrase") &&
                !lower.contains("privatekey")
        ) {
            "Security credentials cannot be stored in reusable tool profiles."
        }
    }

    private fun assertPayloadNotSensitive(payload: String) {
        val forbidden = Regex("\"(?:password|userPassword|ownerPassword|keystorePassword|passphrase|privateKey)\"\\s*:", RegexOption.IGNORE_CASE)
        require(!forbidden.containsMatchIn(payload)) {
            "Refused to persist sensitive credential fields inside reusable tool profiles."
        }
    }
}
