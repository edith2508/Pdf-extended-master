# Forge Studio 2.8

**Offline-First Multi-Format File Editing, Creative Production & Productivity Studio for Android** (`versionName = 2.8.0`, `versionCode = 29`)

Forge Studio 2.8 is a local-only Android application built with Kotlin, Jetpack Compose, Material 3, and Room (`v5`). Every document, spreadsheet, presentation, PDF, image, video, audio track, and archive is processed directly on-device with zero mandatory accounts, cloud uploads, subscriptions, or remote AI dependencies — paired with an automated GitHub Actions Android APK build & signed release pipeline.

## Studios & Core Capabilities

| Studio | Core Capabilities | Formats |
| --- | --- | --- |
| **PDF Studio** | Reader, merge, split, reorder, rotate, compress, watermark, sign, redact, forms, headers/footers, compare, OCR scanner, protect/unlock, 1-tap Extract & Edit in Document Studio | PDF |
| **Document Studio** | Rich structured block editor (headings, tables, lists, callouts, images from Photo Picker or Forge Studio Library/Active Project), Reusable Paragraph Style Presets (`Title`, `Subtitle`, `Body`, `Quote`, `Callout`), DOCX round-trip preservation warnings, unified shared inspector with Undo/Redo, PDF/HTML/Markdown/TXT export | DOCX, MD, TXT, HTML, RTF (read/export) |
| **Spreadsheet Studio** | Multi-sheet grid, **68 Excel-compatible formulas** (`SUMIF`/`COUNTIF`/`AVERAGEIF`/`SUMPRODUCT`/`XLOOKUP`/`IFS`/`SWITCH`/`MEDIAN`/`STDEV`/`LARGE`/`SMALL`/`DATEDIF`/`EOMONTH`/`TEXTJOIN`/`SUBSTITUTE`/`PROPER`/etc.), Named Ranges, Data Validation, conditional formatting, Column Summary Statistics, Duplicate Row detection & removal, Whitespace Cleanup, Formula Error Diagnostics banner, High-Res Chart PNG export (`1280×720`) with staged review, XLSX/CSV/PDF export | XLSX, CSV, PNG (charts) |
| **Presentation Studio** | Multi-slide visual canvas, text/shape/image objects (from Photo Picker or Forge Studio Library/Active Project), **Slide Layout Presets** (`Title Slide`, `Title + Content`, `Two Columns`, `Chart + Takeaway`, `Blank`), alignment, distribution, grouping/ungrouping, transitions, themes, unified shared inspector, PPTX/PDF/PNG export | PPTX, PDF, PNG |
| **Image Studio** | Non-destructive layer compositor, blend modes, masks, tonal adjustments, **Edge-Preserving Denoise**, **Radial Optical Vignette**, **Canvas Layer Alignment** (`Left`/`Center`/`Right`/`Top`/`Middle`/`Bottom`), **Merge Layer Down**, **Flatten Visible Layers**, crop/straighten/perspective, local retouching, edge-seeded background removal, quick export presets, per-file validated batch | PNG, JPEG, WebP |
| **Video Studio** | Multi-track timeline, timestamp-accurate sequential `MediaExtractor` + `MediaCodec` decoder pool (`SequentialVideoFrameDecoder`), shared Preview/Export multi-track compositing, **6 Color Grading Looks** (`None`, `Vivid`, `Warm`, `Cool`, `Monochrome`, `Noir`), **Magnetic Snap-to-Edge/Playhead**, **Track Group Visibility**, strict synchronized audio mixdown & AAC muxing, post-export MP4 container/stream verification (`Mp4BoxInspector`), lossless remux, active-project-first media picker | MP4, M4A (extract), PNG (frames) |
| **Audio Studio** | Multi-track PCM mixer, trim/split/fade, per-track DSP (noise gate, **High-Pass Rumble Filter** `60–160 Hz`, 3-band EQ, compressor, reverb, normalize), **Track Group Mute**, interpolated volume/pan automation keyframes, **Master Brickwall Peak Limiter** (`-3.0` to `-0.1 dBFS`), peak & **RMS Loudness Telemetry**, clipping/headroom analysis, quick export presets | WAV (16-bit PCM), M4A (AAC) |
| **File & Archive Studio** | ZIP/TAR/GZIP inspection & creation, SHA-256 verification, duplicate detection, metadata inspection, `EXPORTS` & `PROJECT` library filters, auto-link imports to active project, bulk Link-to-Project & Send-to-Batch | ZIP, TAR, GZ |

## Product Continuity, Automation & Delivery (2.7 + 2.8)

- **Unified Home Command Center**: Live Active Operations & Recovery banner, Pending Project Deliverables checklist (driven by Room `observePendingTasks()`), Recent Verified Outputs strip, and universal studio routing across every file format.
- **Project Hub & Deliverables Rollup**: Quick-Create studio strip (`New Doc`, `New Sheet`, `New Slides`, `Batch Files`, `Workflows`), `Originals` vs `Deliverables` vs `Healthy` vs `Tasks Done` integrity rollup card, asset role filters, asset health auditing & validated relinking, and `Source → Derived` lineage tracking.
- **Named Reusable Workspace Profiles**: Save, apply, duplicate, and delete named tool/export profiles in `SettingsScreen` (strictly rejecting sensitive credentials like passwords).
- **Durable Workflow Recovery & Resource Admission (Room v5)**: Crash-resilient `WorkflowCheckpointEntity` snapshots with password redaction, integrity-gated resume, and `MediaResourceManager.evaluateOperationAdmission` enforced across interactive and background queues.
- **Automated GitHub APK Build & Release Pipeline**:
  - `.github/workflows/build-apk.yml` — Runs unit tests, builds & integrity-checks (`unzip -tq`) the Debug APK on pushes/PRs/manual dispatch, computes SHA-256 checksums, and uploads versioned artifacts (no release published on ordinary pushes).
  - `.github/workflows/release-apk.yml` — Builds, aligns (`zipalign`), signs (`apksigner` using GitHub Secrets), verifies (`apksigner verify --verbose`), cleans up keystore files (`if: always()`), uploads artifacts, and optionally publishes GitHub Releases on `v*` tags or manual dispatch.
  - Full step-by-step setup & troubleshooting documentation in [docs/GITHUB_BUILD_GUIDE.md](docs/GITHUB_BUILD_GUIDE.md).

## Building & Testing Locally

```bash
gradle :app:testDebugUnitTest --console=plain
gradle :app:assembleDebug --console=plain
```

## Documentation

- [docs/GITHUB_BUILD_GUIDE.md](docs/GITHUB_BUILD_GUIDE.md) — Complete GitHub Actions Debug & Signed Release APK build guide.
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — Architecture, Room schema migrations (`v1 → v5`), media pipelines, and format compatibility matrix.
- [docs/FORGE_STUDIO_2_8_REPORT.md](docs/FORGE_STUDIO_2_8_REPORT.md) — Transparent Forge Studio 2.7 + 2.8 implementation, APK pipeline, and verification report.
- [CHANGELOG.md](CHANGELOG.md) — Release history from `2.0.0` through `2.8.0`.
