# Changelog

All notable releases of Forge Studio are documented here.

## [2.8.0] — Professional Capability Expansion, Advanced Creative Tools & Automated APK Delivery (`versionCode = 29`)

### Studio Professional Capabilities
- **Spreadsheet Studio (68 Formulas, Diagnostics, Cleanup & Chart PNG Export)**:
  - Expanded `SpreadsheetFormulaEngine` to 68 Excel-compatible functions including `SUMIF`, `COUNTIF`, `AVERAGEIF`, `SUMPRODUCT`, `XLOOKUP`, `IFS`, `SWITCH`, `MEDIAN`, `STDEV`, `VAR`, `LARGE`, `SMALL`, `PERCENTILE`, `DATEDIF`, `EOMONTH`, `WEEKDAY`, `TEXTJOIN`, `SUBSTITUTE`, `FIND`, `SEARCH`, `PROPER`, `REPT`, `VALUE`, `POWER`, `MOD`, `SQRT`, `SIGN`, `RAND`, `RANDBETWEEN`, and ISO `YYYY-MM-DD` date parsing across date functions.
  - Added `ColumnSummaryStats`/`computeColumnSummary`, `DuplicateRowsReport`/`findDuplicateRows`/`removeExactDuplicateRows`, `cleanSheetWhitespace`, and high-resolution `renderChartToBitmap` / `exportChartToPng` (`1280×720`) in `SpreadsheetStudioEngine`.
  - Wired Column Stats & Trim Spaces into `SpreadsheetObjectInspector`, Formula Diagnostics banner and staged Export Chart PNG into `SpreadsheetStudioScreen`.
- **Presentation Studio (Slide Layout Presets)**:
  - Added `PresentationStudioEngine.SlideArrangementPreset` (`TITLE_SLIDE`, `TITLE_CONTENT`, `TWO_COLUMN`, `CHART_TAKEAWAY`, `BLANK`) and `applySlideLayout()`, preserving existing text/image content when re-arranging slides; wired into `PresentationObjectInspector` and `PresentationStudioScreen`.
- **Document Studio (Reusable Paragraph Style Presets)**:
  - Added 1-tap `Title`, `Subtitle`, `Body`, `Quote`, and `Callout` style presets in `DocumentRichEditorPanel`.
- **Image Studio (Denoise, Radial Vignette, Canvas Alignment, Merge Down & Flatten)**:
  - Extended `LayerAdjustmentSpec` with `denoiseAmount` and `vignetteAmount`; implemented edge-preserving 3×3 denoise, radial optical vignette, `alignLayerToCanvas` (6 alignments), `mergeLayerDown`, and `flattenVisibleLayers` in `ImageLayerCompositor`, wired into `ImageWorkspacePanels`.
- **Video Studio (Color Grading Looks, Magnetic Snapping & Track Grouping)**:
  - Added `VideoColorFilter` (`NONE`, `VIVID`, `WARM`, `COOL`, `MONOCHROME`, `NOIR`) rendered in the shared Preview/Export compositor (`drawClipFrameOnCanvas`), `snapTimeToTimeline()`, and `toggleVideoTrackGroupVisibility()` in `VideoTimelineEngine`, wired into `VideoTimelineComponents`.
- **Audio Studio (High-Pass Rumble Filter, Brickwall Peak Limiter, RMS Telemetry & Track Groups)**:
  - Implemented 1st-order RC high-pass rumble filter (`applyHighPassPcm`, `60–160 Hz`), opt-in Master Brickwall Peak Limiter (`applyPeakLimiterInPlace`, configurable ceiling `-3.0` to `-0.1 dBFS`), RMS loudness telemetry (`rmsDbFs`), and `toggleAudioTrackGroupMute()` in `AudioMultitrackEngine`, wired into `AudioMultitrackComponents`.
- **Named Reusable Workspace Profiles & Project Deliverables Rollup**:
  - Added `ToolProfileStore.applyNamedProfile()` and full Save/Apply/Duplicate/Delete Named Profiles UI in `SettingsScreen` (strictly rejecting password/credential payloads).
  - Added Project Deliverables & Integrity Rollup Card (`Originals`, `Deliverables`, `Healthy`, `Tasks Done`) to `ProjectDetailScreen`.

### Automated GitHub Actions APK Delivery Pipeline
- **CI Debug APK Workflow (`.github/workflows/build-apk.yml`)**: Runs `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug` on JDK 21 + Android SDK 36/36.1, verifies APK ZIP integrity (`unzip -tq`), generates SHA-256 checksums, uploads versioned artifacts & failure test reports, writes `$GITHUB_STEP_SUMMARY`, and never publishes releases on ordinary pushes.
- **Signed Release APK Workflow (`.github/workflows/release-apk.yml`)**: Supports `v*` tag pushes and manual `workflow_dispatch`, validates required GitHub Secrets (`RELEASE_KEYSTORE_BASE64`, `KEY_ALIAS`, `STORE_PASSWORD`, `KEY_PASSWORD`), aligns & signs via `zipalign` + `apksigner`, verifies signature via `apksigner verify --verbose`, deletes temporary keystore files in `if: always()`, uploads 90-day release artifacts, and optionally publishes GitHub Releases.
- **Repository Hygiene & Guide**: Hardened `.gitignore` to block all keystores (`*.jks`, `*.keystore`, `*.p12`, `my-upload-key.jks`) and local build artifacts while preserving Gradle Wrapper (`gradlew`, `gradle/wrapper/*`) and Room schemas (`app/schemas/*`); added comprehensive `docs/GITHUB_BUILD_GUIDE.md`.

### Forge Studio 2.7 Product Completion (Included in 2.8.0)
- **Home Command Center**: Added Live Active Operations & Recovery banner, Pending Project Deliverables card (backed by `ProjectDao.observePendingTasks()`), and Recent Verified Outputs strip.
- **Cross-Studio Continuity & Files Library**: Added `EXPORTS` and `PROJECT` filter tabs, auto-linking imports to the active project, bulk "Link to Project" & "Send to Batch" with compatible operation auto-selection in `BatchQueueScreen`, Project Quick-Create Studio Strip + asset role filters in `ProjectDetailScreen`, 1-tap "Extract & Edit in Document Studio" in `ReaderAnnotatorScreen`, Insert Image from Forge Studio Library / Active Project in Document & Presentation studios, and active-project-first media sorting in Video Studio.

### Verification
- Added `ForgeStudio27And28ProfessionalSuiteTest` (8 comprehensive JVM/Robolectric tests); verified **83/83 unit tests passing** across all 14 suites and verified local Debug APK (`gradle :app:assembleDebug`, 76 MB, `unzip -tq` passed).

## [2.6.1] — Stabilization & Verification Pass (`versionCode = 27`)

### Video Rendering, Audio Sync & Streaming MP4 Integrity
- **Deterministic Encoder PTS & Bounded EOS Drain (`VideoTimelineEngine`)**: Replaced wall-clock `System.nanoTime()` frame timestamps with monotonic `computeDeterministicFramePtsUs(frameIndex, frameStepUs)` and bounded EOS drain loops with cancellation checks.
- **Speed-Scaled Audio Sync (`AudioProjectModels` + `AudioMultitrackEngine`)**: Added `AudioTimelineClip.playbackSpeed` and PCM resampling (`applyPlaybackSpeedPcm`) so sped-up/slowed-down video clips (`0.5x–2.0x`) stay synchronized with their embedded audio during mixdown.
- **Strict Decode Failure & Real Source Probing**: Passed `failOnDecodeError = true` during MP4 export so unreadable frames abort cleanly instead of baking debug text into exported videos; implemented `resolveExportDimensions` to probe actual `SOURCE` clip resolution instead of hardcoding 720p.
- **Lossless Remux Hardening**: Verified multi-clip codec MIME and dimension compatibility before concatenation, preserved initial sync I-frames after `SEEK_TO_PREVIOUS_SYNC`, and corrected external audio trim-end clamping.
- **Streaming `Mp4BoxInspector` & Decoder Resource Safety (`SequentialVideoFrameDecoder`)**: Rewrote `inspectMp4Boxes` with `RandomAccessFile` to seek directly past large `mdat` payloads (buffering only `moov` up to 32 MB), wired ISO-BMFF verification into `UniversalOutputValidator.validateVideo()`, fixed `extractor.release()` leak on null MIME, cleared stale bitmap reuse on null `getOutputImage()`, and read U/V plane strides independently.

### Workflow Security, Durable Resume & Batch Isolation
- **Password Redaction Before SQLite Persistence (`WorkflowEngine`)**: Added `sanitizeStepsForPersistence()` stripping `PDF_PROTECT` passwords before persisting `workflow_checkpoints` and blocking unsafe auto-resume when a remaining protection step has a blank password.
- **Multi-Category Resume & Conditional Checkpointing**: Preserved original `inputCategory` and `definitionVersionHash` across `resumeFromDurableCheckpoint()`, checkpointed skipped conditional steps, and propagated mid-step cancellation checkpoints cleanly.
- **Per-Item Batch Workflow Isolation (`BatchQueueManager`)**: Stored `workflowInputCategory` and `workflowSteps` directly on each `BatchQueueItem` and propagated coroutine cancellation into `executeDurableWorkflow()`.
- **Activity Center & Builder Recovery Polish**: Deduplicated legacy `workflow_runs` against durable checkpoints, exposed simultaneous `Resume` + `Restart` + live `Cancel` controls, inferred restart `OutputDestinationKind` dynamically, and closed durable checkpoints cleanly when resumed from `WorkflowBuilderScreen`.

### Production Resource Scheduling, Room v5 & UX Hardening
- **Production Admission Gate Enforcement**: Wired `MediaResourceManager.evaluateOperationAdmission()` into Video, Audio, Image, Workflow, Activity Center, and `BatchQueueManager` execution paths.
- **Room Schema `v5` (`MIGRATION_4_5`) & Project Cleanup**: Added 6 explicit `@Index` annotations across `project_asset_relations`, `project_tasks`, `workflow_runs`, and `workflow_checkpoints` (exporting KSP schema `5.json`); updated `deleteProjectPreservingFiles()` to detach project workflow history and clear stale `lastActiveProjectId`.
- **Intent Routing, Validated Relinking & Multi-State Recovery UI**: Added `VIEW`/`SEND` intent filters for DOCX/XLSX/PPTX in `AndroidManifest.xml`, validated relinked assets through `UniversalOutputValidator` with real picked extensions in `ProjectDetailScreen`, made project checkpoints navigate to Activity Center, and wired `SessionRecoveryDialog` into Document, Spreadsheet, and Presentation studios.

### Verification
- Added `ForgeStudio261StabilizationTest` (8 regression tests) and updated legacy migration suites to validate `v1 → v5` and `v2 → v5`; verified **75/75 JVM & Robolectric unit tests passing** across 13 suites alongside clean debug APK compilation.

## [2.6.0] — Reliability, Intelligence & Professional Completion (`versionCode = 26`)

### Video Rendering Engine 2.6
- **Timestamp-Accurate Sequential Decoding (`SequentialVideoFrameDecoder`)**: Introduced `VideoFrameSource`, `MediaCodecSequentialVideoDecoder`, and `VideoDecoderPool` using `MediaExtractor` + `MediaCodec` sequential stepping with bounded keyframe seekback and YUV420→ARGB conversion so playback speed, trims, and frame cadence advance accurately instead of snapping to keyframes.
- **Shared Preview/Export Compositing Core**: Unified multi-track video compositing across preview and export (`renderCompositedFrameSequence`) with monotonic presentation timestamps and clean resource teardown.
- **Strict Audio/Video Sync Policy**: Enforced synchronized audio mixdown and AAC muxing by default; removed silent video-only fallback when audio is expected unless muted or explicitly approved via `VideoExportSettings.allowVideoOnlyFallback`.
- **Post-Export MP4 Container Verification (`Mp4BoxInspector`)**: Added `verifyMp4Output` (inspecting via `MediaExtractor` with a pure-Kotlin ISO-BMFF `ftyp`/`moov`/`trak`/`tkhd`/`mdhd`/`hdlr`/`stsz`/`mdat` fallback) to confirm valid streams, dimensions, duration, and sample counts prior to commit.
- **Codec Preflight Visibility**: Surfaced device encoder max resolution/FPS diagnostics and the explicit video-only fallback toggle in `VideoTimelineComponents`.

### Durable Workflow Recovery & Room v4
- **Room Schema `v4` (`MIGRATION_3_4`)**: Added `WorkflowCheckpointEntity` (`workflow_checkpoints` table) and `WorkflowCheckpointDao`, exporting KSP schema snapshot `4.json` alongside `3.json`.
- **Crash-Resilient Durable Checkpoints**: `WorkflowEngine.executeDurableWorkflow` persists immutable step snapshots, definition version hashes, and SHA-256-verified durable intermediate files in `WorkspaceRepository`.
- **Startup Interruption Detection & Integrity-Gated Resume**: `PdfMasterApplication` invokes `markInterruptedWorkflowsOnStartup()` on launch; `verifyCheckpointIntegrity` rejects tampered, missing, or definition-mismatched checkpoints before `resumeFromDurableCheckpoint` executes remaining steps without repeating completed ones.
- **Activity Center Recovery UI**: Upgraded `BatchQueueScreen` Activity tab with durable checkpoint cards supporting verified Resume, Restart from original, Step Log inspection, Open Project, and Remove History (preserving user output files).

### Unified Shared Inspector Across All Studios
- **Single Shared Inspector Architecture**: Consolidated `AdaptiveStudioWorkspace` to delegate directly to `UniversalInspectorScaffold`, unifying Document, Spreadsheet, Presentation, Image, Video, Audio, and `ToolWorkspaceScreen` onto one inspector shell with docked side pane (`MEDIUM`/`EXPANDED`), contextual `ModalBottomSheet` (`COMPACT`), integrated Undo/Redo controls, reset actions, and validation banners.

### Project Intelligence, Workflow/Batch Unification & Resource Scheduling
- **Persisted Active Project Continuity**: Stored `lastActiveProjectId` / `lastActiveProjectName` in `SettingsStore` and restored active project context on startup in `MainActivity`.
- **Project Asset Health & Relink Recovery**: Added `WorkspaceRepository.auditProjectAssetHealth` (`HEALTHY`, `MODIFIED_ON_DISK`, `EMPTY_FILE`, `MISSING_FILE`) and `relinkDocumentFile`, surfaced in `ProjectDetailScreen` with health banners, Relink/Unlink controls, project durable workflow checkpoints, and lineage-preserving Cross-Studio Handoff.
- **Workflow + Batch Multi-File Unification**: Validated all 8 built-in workflow templates against `WorkflowEngine.validatePipeline` and added direct multi-file queueing from `WorkflowBuilderScreen` into `BatchQueueManager.enqueueFiles(BatchOperationType.RUN_WORKFLOW_PRESET)`.
- **Resource-Aware Operation Admission**: Added `OperationWorkloadEstimate`, `OperationAdmissionOutcome`, `OperationAdmissionDecision`, Power Save Mode detection, and `MediaResourceManager.evaluateOperationAdmission` to defer background jobs during interactive work and reject under-resourced runs without mid-write preemption.

### Verification & Documentation
- Added `ForgeStudio26VideoAndRecoveryTest` (8 tests) and `ForgeStudio26UiJourneyTest` (7 Compose/Robolectric UI journey tests); verified 67/67 JVM & Robolectric unit tests passing alongside debug APK compilation.
- Updated `README.md`, `docs/ARCHITECTURE.md`, `CHANGELOG.md`, and added `docs/FORGE_STUDIO_2_6_REPORT.md` with transparent verification status classifications.

## [2.5.0] — Professionalization, Intelligence & System-Wide Maturity (`versionCode = 25`)

### Stabilized & Hardened
- **Multi-Track Video Compositor & Synchronized Audio Muxing**: Upgraded `VideoTimelineEngine` with bottom-to-top multi-track compositing (per-track opacity, `VideoBlendMode`, lock; per-clip opacity and playback speed `0.5x–2.0x`), shape banner overlays, real multi-track audio mixdown & AAC muxing, and device codec/duration `preflightRender()` diagnostics. Removed the silent 2-minute duration truncation cap.
- **Shared Inspector & Recovery Hardening**: Extended `UniversalObjectInspector` and `AdaptiveStudioWorkspace` with shared expandable sections, numeric steppers, reset rows, and validation banners; hardened `EditingSessionStore` with per-session `Mutex` concurrency guards, monotonic timestamp protection, structured recovery candidates (`SessionRecoveryDialog`), and abandoned temp-file cleanup.
- **Output & Project Transaction Safety**: Added storage preflight checks, independent multi-file validation prior to commit, rollback protection, and automatic `Source → Derived` asset lineage recording in `StudioSessionManager`.
- **Room Schema Export & Migration `v2 → v3`**: Added `exportSchema = true` with KSP schema export, `MIGRATION_2_3`, `ProjectEntity` classification (`projectType`, `status`), `ProjectAssetRelationEntity`, `ProjectTaskEntity`, and `WorkflowRunHistoryEntity`.

### Added
- **Project Intelligence Workspace**: Upgraded `ProjectDetailScreen` with project status/type controls, Deliverables & Tasks checklist, connected editing drafts with 1-tap continuation, `Source → Derived` asset lineage graph, and workflow run history.
- **Visual Workflows & Unified Batch Execution**: Added 8 built-in executable workflow templates (`BuiltInWorkflowTemplates`), conditional step branching (`WorkflowCondition`), checkpointed failure recovery (`resumeWorkflowFromCheckpoint`), and `BatchOperationType.RUN_WORKFLOW_PRESET` execution in `BatchQueueManager`.
- **Creative Studio Polish**: Added interpolated audio volume/pan automation keyframes (`AudioAutomationPoint`) applied during real PCM mixdown, quick export presets for Audio Studio and Image Studio, and video codec/preflight banners.
- **Productivity Infrastructure**: Added deterministic offline `StudioRecommendationEngine` (Home & post-export review), priority-aware scheduling + thermal/memory monitoring in `MediaResourceManager`, and the upgraded **Activity & Batch Center** (`BatchQueueScreen`).
- **Verification & Documentation**: Added comprehensive stabilization, Room migration, fault-injection, performance, and Robolectric Compose UI journey test suites plus `README.md`, `docs/ARCHITECTURE.md`, and `CHANGELOG.md`.

## [2.4.0] — Professional Creative & Productivity Expansion
- Introduced layered non-destructive `ImageLayerCompositor` with blend modes, masks, retouching, and per-file validated batch processing.
- Built multi-track `VideoTimelineEngine` and `AudioMultitrackEngine` with real PCM DSP (noise gate, 3-band EQ, compressor, reverb).
- Added `MediaResourceManager` for memory budgets, storage preflights, and operation tracking.

## [2.3.0] — Universal Foundation & Workspace Redesign
- Unified adaptive Material 3 studio workspaces (`AdaptiveStudioWorkspace`) across compact and expanded window classes.
- Consolidated navigation, Home universal search, and cross-tool continuation flows.

## [2.2.0] — Advanced Productivity Depth
- Added multi-sheet spreadsheet formulas, named ranges, data validation, charts, and XLSX round-trip.
- Added presentation alignment, distribution, grouping, slide themes, transitions, and PPTX/PDF/PNG export.
- Added universal comparison engine and template/version-history dialogs.

## [2.1.0] — Multi-Format Editing Studio
- Hardened `UniversalOutputValidator` with format-specific structural verification and explicit `UNSUPPORTED` / `FAILED` states.
- Introduced `RichDocumentEngine`, `SpreadsheetStudioEngine`, `PresentationStudioEngine`, and `EditingSessionStore`.

## [2.0.0] — Offline PDF & Multi-Media Productivity Foundation
- Established offline-first PDF processing suite, File Library, Projects, Batch Queue, and local Room + DataStore persistence.
