# Forge Studio 2.6.1 — Release & Transparent Verification Report

- **Release**: Forge Studio `2.6.1` (`versionCode = 27`) — Stabilization & Verification Pass following the Forge Studio 2.6 read-only audit
- **Database Schema**: Room SQLite `pdf_master_local.db`, version `5` (`exportSchema = true`, `3.json`, `4.json`, & `5.json` exported)
- **Execution Environment**: Cloud Linux Android Build Container (Gradle + KSP + JVM/Robolectric unit tests; **no Android emulator or ADB available**)

## Verification Legend

- **Implemented in source**: Code written and wired into the application.
- **Build verified**: Compiled cleanly via `compile_applet`.
- **Automated-test verified (JVM/Robolectric)**: Executed and passed under `gradle :app:testDebugUnitTest --console=plain` (**75/75 passing across 13 test suites**).
- **Not yet verified on physical Android device**: Requires real Android hardware/emulator execution (e.g., OEM hardware `MediaCodec` pipelines, live thermal throttling, SAF storage pickers, physical multi-window foldables).

## Deliverable Matrix (2.6 + 2.6.1 Stabilization)

| Area | Implemented Capability | Build Verified | Automated-Test Verified (JVM/Robolectric) | Physical Device Verification |
| --- | --- | --- | --- | --- |
| **A. Video Rendering Engine & Streaming MP4 Verification** | `SequentialVideoFrameDecoder` (leak fix on null MIME, null-image safety, independent U/V strides), deterministic monotonic PTS (`computeDeterministicFramePtsUs`), bounded EOS drain, speed-scaled audio mixdown (`AudioTimelineClip.playbackSpeed`), strict `failOnDecodeError = true` on export, real `SOURCE` resolution probing, lossless remux codec/dimension compatibility & sync-frame preservation, streaming `RandomAccessFile` `Mp4BoxInspector` wired into `UniversalOutputValidator` | Yes | Yes (12 MB+ trailing-`moov` streaming MP4 parsing & validator pass, deterministic PTS, `SOURCE` 1080p probing, strict decode error abort, 2.0x audio sync duration halving, sequential frame stepping & preview/export parity in `ForgeStudio26VideoAndRecoveryTest` and `ForgeStudio261StabilizationTest`) | **Not yet verified on physical Android device** (hardware `MediaCodec` YUV420→ARGB decode, H.264/AAC hardware muxing, and lip-sync playback on physical OEM chipsets) |
| **B. Durable Workflow Recovery & Secret Security** | `PDF_PROTECT` password redaction (`sanitizeStepsForPersistence`) + unsafe auto-resume block, multi-category `inputCategory` & `definitionVersionHash` preservation across resume, conditional skipped-step checkpointing, mid-step cancellation checkpoints, Activity Center deduplication + simultaneous `Resume`/`Restart`/`Cancel` + dynamic restart `OutputDestinationKind`, clean completion from `WorkflowBuilderScreen` | Yes | Yes (DB close/reopen crash simulation, startup `INTERRUPTED` sweep, password redaction + resume rejection, multi-category `IMAGE → PDF → ZIP` skipped-step cancel & resume preserving original category/hash, SHA-256 tamper/missing/hash-mismatch rejection) | **Not yet verified on physical Android device** (OS `SIGKILL` process death on device) |
| **C. Unified Shared Inspector & Multi-State Recovery** | Single `UniversalInspectorScaffold` backing `AdaptiveStudioWorkspace` across all 6 studios + `ToolWorkspaceScreen`; `SessionRecoveryDialog` wired into Document, Spreadsheet, and Presentation studios when multiple local drafts/backups/checkpoints exist | Yes | Yes (Document, Spreadsheet edit→Undo→Redo, Presentation, Medium & Expanded side-pane UI journeys in `ForgeStudio25UiJourneyTest` and `ForgeStudio26UiJourneyTest`) | **Not yet verified on physical Android device** (live foldable posture transitions & TalkBack focus traversal) |
| **D. Project Intelligence, Relink Validation & Cleanup** | Persisted active project (`SettingsStore`), `auditProjectAssetHealth`, `UniversalOutputValidator`-validated relinking with real picked extensions, clickable project checkpoint rows navigating to Activity Center, orphan cleanup on project deletion (detaching `workflow_checkpoints` & `workflow_runs`, clearing `lastActiveProjectId`) | Yes | Yes (all 4 health states + relink recovery, project deletion detaching checkpoints/runs & clearing `lastActiveProjectId`, Compose UI test for missing-asset banner & Relink button) | **Not yet verified on physical Android device** (SAF document picker relink across Android storage volumes) |
| **E. Workflow & Batch Isolation** | Per-item `workflowInputCategory` & `workflowSteps` snapshots on `BatchQueueItem`, coroutine cancellation propagation into `executeDurableWorkflow()`, all 8 built-in templates pipeline-validated | Yes | Yes (all 8 built-in templates validated; per-item batch workflow isolation verified in `ForgeStudio261StabilizationTest`) | **Not yet verified on physical Android device** |
| **F. Production Resource-Aware Scheduling** | `MediaResourceManager.evaluateOperationAdmission` wired into Video, Audio, Image, Workflow, Activity Center, and `BatchQueueManager` entry points (interactive priority deferral, resource rejection, resolution/FPS degradation) | Yes | Yes (nominal admission, deferring background work during interactive jobs, rejecting impossible storage requests) | **Not yet verified on physical Android device** (Android `PowerManager` thermal callbacks & real low-memory pressure) |
| **G. Room v5 Migrations, Manifest Intents & Preservation** | `MIGRATION_1_2` → `MIGRATION_4_5` adding 6 explicit `@Index` indices (`5.json` exported alongside `3.json` & `4.json`); DOCX/XLSX/PPTX `VIEW`/`SEND` intent filters in `AndroidManifest.xml`; preserved `applicationId`, `namespace`, `signingConfigs`, and `pdf_master_local.db` | Yes | Yes (`v1 → v5` and `v2 → v5` migration tests verifying all 6 indices in `sqlite_master`, legacy data preservation, and new table operability) | **Not yet verified on physical Android device** (in-place APK upgrade & external OS file-open intents) |

## Automated Test Summary

Command executed:
```bash
gradle :app:testDebugUnitTest --console=plain
```
Result: **75 tests executed, 75 passed, 0 failed, 0 skipped** across 13 test suites:
- `ForgeStudio261StabilizationTest` (8 tests)
- `ForgeStudio26VideoAndRecoveryTest` (8 tests)
- `ForgeStudio26UiJourneyTest` (7 tests)
- `ForgeStudio25StabilizationAndMediaTest` (8 tests)
- `ForgeStudio25UiJourneyTest` (6 tests)
- `ForgeStudio24CreativeAndProductivityTest` (7 tests)
- `ForgeStudio22AdvancedEditingTest` (5 tests)
- `ForgeStudio21MultiFormatTest` (9 tests)
- `ForgeStudio2WorkflowTest` (5 tests)
- `ForgeStudioEngineTest` (5 tests)
- `PdfMasterEngineTest` (5 tests)
- `ExampleRobolectricTest` (1 test)
- `ExampleUnitTest` (1 test)

## Platform & Environment Disclosures

1. **Offline-First Operation vs. `metadata.json`**: Forge Studio 2.6.1 performs 100% local, offline processing with zero cloud accounts, remote storage, or network AI calls. The root `/metadata.json` file retains `"MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API"` solely because the AI Studio platform requires preserving that entry in platform metadata; no Android source file invokes Gemini or remote AI services.
2. **Physical Hardware Verification Pending**: Because this build container does not provide an Android emulator or ADB, real-device verification of hardware `MediaCodec` decoding/encoding, live audio/video lip-sync playback, SAF storage relinking, external Office `VIEW`/`SEND` intents, and physical tablet/foldable ergonomics remains to be run on a physical Android device or emulator after export.
