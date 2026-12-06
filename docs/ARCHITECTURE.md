# Forge Studio 2.8 — Architecture & Compatibility Reference

## 1. Layered Architecture

Forge Studio follows an offline-first, single-module MVVM/Engine architecture wired through `AppContainer` (`PdfMasterApplication.kt`):

- **`domain/model/`**: Pure Kotlin `@Serializable` models for PDF, Document, Spreadsheet, Presentation, Image, Video (`VideoColorFilter`, `VideoTrack.groupName`), Audio (`highPassHz`, `groupName`, `masterLimiterEnabled`, `rmsDbFs`), Workflows, Batch Queue, Resource Scheduling, Named Tool Profiles, and Validation reports.
- **`data/local/`**:
  - `PdfMasterDatabase` (Room SQLite, filename `pdf_master_local.db`, schema version **5**, `exportSchema = true`).
  - `WorkspaceRepository` — coordinates local files, projects, pending deliverables (`observePendingTasks()`), asset health auditing & relinking, asset lineage relations, tasks, durable workflow checkpoints, workflow presets/runs, and history.
  - `SettingsStore` & `ToolProfileStore` — Jetpack DataStore preferences (including active project continuity) & named reusable workspace profiles (with sensitive-credential rejection).
- **`engine/`**: Self-contained local processing engines:
  - PDF: `PdfPageEngine`, `PdfEditAndFormEngine`, `PdfOptimizeSecurityEngine`, `PdfSignPersonalizeCleanupEngine`, `ScannerAndOcrEngine`, `PdfConvertCompareBusinessEngine`, `PdfAdvancedStudioEngine`.
  - Productivity: `RichDocumentEngine`, `SpreadsheetStudioEngine` (column stats, duplicate detection/removal, whitespace cleanup, high-res chart PNG export), `SpreadsheetFormulaEngine` (68 functions), `PresentationStudioEngine` (`SlideArrangementPreset` layouts + PPTX/PDF/PNG export), `UniversalComparisonEngine`.
  - Creative: `ImageStudioEngine`, `ImageLayerCompositor` (edge-preserving denoise, radial vignette, canvas alignment, merge down, flatten visible), `VideoStudioEngine`, `SequentialVideoFrameDecoder`, `VideoTimelineEngine` (`VideoColorFilter`, magnetic snapping, track group visibility, sequential H.264/AAC composite), `AudioStudioEngine`, `AudioMultitrackEngine` (RC high-pass rumble filter, opt-in brickwall peak limiter, RMS loudness telemetry, track group mute).
  - System & Safety: `UniversalOutputValidator`, `StudioSessionManager`, `EditingSessionStore`, `MediaResourceManager`, `WorkflowEngine`, `BatchQueueManager`, `StudioRecommendationEngine`.
- **`ui/`**: Jetpack Compose Material 3 adaptive workspaces unified on `UniversalInspectorScaffold` (via `AdaptiveStudioWorkspace`), `UniversalOutputReviewDialog`, and `SessionRecoveryDialog`.

## 2. Database Schema & Migrations (Room v1 → v2 → v3 → v4 → v5)

| Version | Migration | Tables / Columns Added |
| --- | --- | --- |
| `v1` | Initial | `documents`, `history`, `favorite_tools`, `projects`, `project_files`, `workflow_presets` |
| `v2` | `MIGRATION_1_2` | Expanded workspace metadata & media categorization columns |
| `v3` | `MIGRATION_2_3` | Added `projectType` and `status` to `projects`; added `project_asset_relations` (lineage), `project_tasks` (checklist), and `workflow_runs` (run history) |
| `v4` | `MIGRATION_3_4` | Added `workflow_checkpoints` (`WorkflowCheckpointEntity`) for crash-resilient multi-step workflow recovery |
| `v5` | `MIGRATION_4_5` | Added 6 explicit `@Index` SQLite indices (`project_asset_relations.projectId`, `project_tasks.projectId`, `workflow_runs.projectId`, `workflow_checkpoints.status`, `workflow_checkpoints.projectId`, `workflow_checkpoints.updatedAt`) |

Forge Studio 2.7 and 2.8 preserve Room schema **v5** without breaking schema changes, reusing `project_tasks` via `ProjectDao.observePendingTasks()` for cross-project Home deliverables visibility. KSP exports authoritative schema snapshots to `app/schemas/com.example.data.local.PdfMasterDatabase/` (`3.json`, `4.json`, `5.json`).

## 3. Multi-Track Media & Creative Pipelines

### Video Compositing, Color Looks & Container Verification (`SequentialVideoFrameDecoder` + `VideoTimelineEngine`)
1. **Preflight (`preflightRender`)**: Inspects device `MediaCodecList` for H.264/AVC and AAC encoders, reports maximum supported encoder resolution and FPS, estimates output size, checks active tracks/overlays/audio, and emits non-blocking warnings for long renders — **never** truncating timeline duration silently.
2. **Timestamp-Accurate Sequential Decoding (`VideoDecoderPool` / `MediaCodecSequentialVideoDecoder`)**: Decodes source video frames sequentially via `MediaExtractor` + `MediaCodec` with YUV420→ARGB conversion and bounded keyframe seekback.
3. **Shared Multi-Track Compositing Core (`drawClipFrameOnCanvas` / `renderCompositedFrameSequence`)**: Iterates visible video tracks bottom-to-top for both Preview and Export, applying per-clip speed, trim, crop, rotation, scale, transitions, opacity, **6 `VideoColorFilter` grading matrices**, per-track opacity + `VideoBlendMode` + group visibility, magnetic clip/playhead snapping (`snapTimeToTimeline`), and timed text/image/shape overlays with deterministic frame-stepped presentation timestamps (`computeDeterministicFramePtsUs`), real `SOURCE` resolution probing, and `failOnDecodeError = true` during exports.
4. **Strict Audio/Video Sync Policy**: Builds a synchronized `AudioTimelineProject` from unmuted video clips (preserving per-clip `playbackSpeed` via PCM resampling) + timeline audio tracks, mixes via `AudioMultitrackEngine` to WAV PCM, encodes AAC, and muxes audio + video.
5. **Streaming Post-Export MP4 Verification (`Mp4BoxInspector.verifyMp4Output` + `UniversalOutputValidator`)**: Verifies exported MP4s before commit using `MediaExtractor` cross-checked with a streaming `RandomAccessFile` ISO-BMFF box parser.

### Audio Multi-Track DSP, Mastering Limiter & Telemetry (`AudioMultitrackEngine`)
- Decodes clips to 16-bit PCM, applies clip trim, playback speed resampling (`applyPlaybackSpeedPcm`), gain, and fades.
- Applies per-track DSP chain: noise gate → **1st-order RC high-pass rumble filter (`60–160 Hz`)** → 3-band EQ → compressor → reverb → gain → normalize, plus group mute (`toggleAudioTrackGroupMute`) and linearly interpolated volume/pan automation keyframes.
- Applies optional **Master Brickwall Peak Limiter** (`applyPeakLimiterInPlace`, configurable ceiling `-3.0` to `-0.1 dBFS`) and computes peak amplitude, peak dBFS, **RMS dBFS loudness**, and clipped sample counts prior to commit.

### Image Non-Destructive Layer Compositor (`ImageLayerCompositor`)
- Renders bottom-to-top layers with blend modes, masks, tonal adjustments, **edge-preserving 3×3 denoise** (`denoiseAmount`), and **radial optical vignette** (`vignetteAmount`).
- Supports precision canvas alignment (`alignLayerToCanvas`), destructive-into-new-asset layer merging (`mergeLayerDown`), and full flatten (`flattenVisibleLayers`) without altering original imported source files.

## 4. Automated GitHub Actions APK Delivery Architecture

- **CI Debug Build (`.github/workflows/build-apk.yml`)**: Runs on `push`, `pull_request`, and `workflow_dispatch`. Uses JDK 21, Android SDK 36/36.1, Gradle caching, runs `./gradlew :app:testDebugUnitTest` (uploading HTML/XML reports on failure) and `./gradlew :app:assembleDebug`, verifies APK archive integrity (`unzip -tq`), writes SHA-256 checksums and `$GITHUB_STEP_SUMMARY`, and uploads a versioned Debug APK artifact (`retention-days: 14`).
- **Signed Release APK (`.github/workflows/release-apk.yml`)**: Triggered by `v*` tags or manual `workflow_dispatch`. Validates all signing secrets before building, compiles release APK, runs `zipalign -p 4` and `apksigner sign` with the decoded keystore (`RELEASE_KEYSTORE_BASE64`, `KEY_ALIAS`, `STORE_PASSWORD`, `KEY_PASSWORD`), verifies the signature via `apksigner verify --verbose`, removes temporary keystore files in an `if: always()` step, uploads 90-day release artifacts, and conditionally creates a GitHub Release.
- See [docs/GITHUB_BUILD_GUIDE.md](GITHUB_BUILD_GUIDE.md) for full repository setup instructions.

## 5. Format Compatibility Matrix

| Format | Read / Inspect | Native Structured Edit | Export / Generate | Structural Validation |
| --- | --- | --- | --- | --- |
| PDF | Yes | Yes (pages, annotations, forms, redaction, sign, security, extract to Document Studio) | Yes | PDFBox header + page-load verification |
| DOCX | Yes (with preservation warnings) | Yes (rich blocks, tables, reusable paragraph presets, library image insertion) | Yes (OOXML DOCX, PDF, HTML, MD) | ZIP + `[Content_Types].xml` + `word/document.xml` |
| XLSX | Yes | Yes (multi-sheet, **68 formulas**, named ranges, validation, stats, dedup, whitespace cleanup, charts) | Yes (OOXML XLSX, CSV, PDF, **Chart PNG**) | ZIP + `xl/workbook.xml` + sheet XML |
| PPTX | Yes | Yes (slides, **5 layout presets**, shapes, library images, align/distribute/group, transitions) | Yes (OOXML PPTX, PDF, PNG) | ZIP + `ppt/presentation.xml` + slides |
| PNG / JPEG / WebP | Yes | Yes (layered compositor: denoise, vignette, align, merge down, flatten, masks, retouch) | Yes | `BitmapFactory` decode & dimension check |
| MP4 | Yes | Yes (multi-track timeline, 6 color looks, snapping, track groups, overlays, audio mux) | Yes (Lossless remux & sequential H.264/AAC composite) | `MediaExtractor` / ISO-BMFF `Mp4BoxInspector` stream & dimension check |
| WAV / M4A | Yes | Yes (multi-track PCM mixer, HPF, 3-band EQ, compressor, reverb, automation, brickwall limiter) | Yes | RIFF/PCM header or container verification |
| ZIP / TAR / GZIP | Yes | Create / extract / verify | Yes | Format-specific stream/magic-byte validator |
| DOC / ODT / RTF / Unknown | Inspect / text extract where supported | Explicit read-only / fidelity notice | Export via DOCX/PDF/TXT | Explicit `UNSUPPORTED` or format-specific check (never fake pass) |
