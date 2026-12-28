# Changelog

Versions follow the app's `versionName` in `app/build.gradle.kts` (SemVer `0.x`).
Feature IDs refer to [`docs/FEATURES.md`](FEATURES.md).
`tools/check-docs.sh` fails if the top version here differs from the Gradle version.

## v0.4.2 — 2026-12-28 (current)

**Distribution**
- Published the signed release APK plus `SHA256SUMS` on GitHub Releases; added screenshots,
  end-user install/verification steps, the signing certificate fingerprint, and
  [`docs/RELEASING.md`](RELEASING.md).

**Fixes**
- F24 pending text work follows the battery setting: toggling "Read text on battery" now cancels and
  replaces the unique `ll-text` worker with the matching charging constraint (`ExistingWorkPolicy.REPLACE`)
  instead of keeping a stale charging-only request (`KEEP`). Manual "Re-scan files now" and permission
  grant also re-enqueue with the current setting; toggling off restores the charging-only constraint.
- F15 pending-text status no longer claims "Search works now" while text is still unindexed: when files
  are waiting and on-battery extraction is off it says how many are pending and that charging or the
  "Read text on battery" toggle is required.
- README documents first-run indexing on low battery (why text search looks empty until charging
  or the on-battery toggle) and that reinstalling keeps one private DB with no duplicate storage.

**Tests**
- `tools/check.sh` (debug + release build, 41 JVM tests, androidTest compile, offline gate, docs gate).
- Device validation blocked: phone battery was 3% during investigation, which is exactly why
  `SweepWorker`/`TextWorker` constraints were unsatisfied.

## v0.4.1 — 2026-12-28

**Fixes**
- F22 clean index scope: skip and prune hidden folders/files (e.g. WhatsApp `.Shared`,
  `.wamocache`, `.Statuses`), temp/encrypted backup artifacts (`.tmp`, `.thumb`, `.crypt14`),
  `Android/data`/`Android/obb`, and MediaStore directory rows (null MIME). Plain-text extraction
  is limited to the documented extensions (`.txt .md .csv .log .json .xml .html .htm` plus
  extensionless `text/plain`), so code/RTF/ICS files are no longer read as text. Existing stale
  raw-text entries for unsupported rows are cleared once via the `cleanup_rules_ver` state key.
- F23 background text worker no longer stops after its first 16-item batch. The progress
  callback reported batch-local counts, which the worker accumulated as triangular numbers and
  exited early (e.g. 45 pending left at 61). It now drains every pending batch, reports accurate
  cumulative progress, and retries only on thermal pause.
- `Sweeper.volumes()` maps `external_primary` to `external` and deduplicates, so primary storage
  is swept/observed once instead of twice.

**Tests**
- 2 new JVM tests (`IndexFilterTest`) → 41 total.
- Device validation on Xiaomi 14 (API 37): pending text 29 → 0; index 1,924 → 820
  visible files after cleanup; hidden/temp/directory rows 0 remaining; no RTF/ICS text left.
- Release APK measured 20.2 MB (arm64, R8), offline gate clean. Existing 27 device tests
  compile; full suite re-run was blocked by the locked phone screen on device.

## v0.4.0 — 2026-12-27 (current)

**Features**
- F17 in-app viewer on result tap: photo preview, rendered PDF pages with prev/next, text viewer;
  Copy text / Open file / Share actions; clear fallback for types without a preview.
- F18 search-match highlighting in the viewer: OCR line boxes overlaid on photos; PDF text-layer
  lines captured per page with normalized boxes and drawn on the rendered PDF page; viewer jumps to
  the first matching PDF page (any page) and scrolls text docs to the first match; all occurrences
  highlighted in the full extracted text, match count. Boxes persisted in `ocr_box` (DB v3→v4 adds
  PDF `page`).
- F19 full text on open: cached or on-demand extraction, selectable text, raw Copy text without
  highlight markers; text extraction cache may be refreshed (`ENGINE_VER` 3).
- F20 Settings highlight palette default Yellow + Orange/Green/Cyan/Pink/White; applied to
  photo/PDF match overlays (solid colour-matched border, no style toggle).
- Viewer loads cached text immediately and schedules refresh asynchronously; search re-runs on
  app resume so background indexing cannot leave the UI stuck on a stale result/file.
- F21 first-run indexing starts automatically when access is granted, shows live sweep progress,
  serializes sweeps (no duplicate concurrent scans), skips the deletion-diff query on an empty
  volume, and hands remaining work to WorkManager so backgrounding does not stop the build.
- Planned P09 documented: Android system-search integration via Jetpack AppSearch/launcher
  shortcuts (no Android Spotlight API; offline-safe, not built yet).

**Tests**
- 11 new JVM tests (`ViewerLogicTest`) → 39 total.
- 10 new device tests (`ViewerInstrumentedTest`: full text/copy, OCR box store/match, PDF text +
  multi-page box mapping, PDF preview render, stale-engine refresh, highlight color prefs,
  async scheduled refresh, DB v2→v4 and v3→v4 migrations) → 27 total; `TextExtractInstrumentedTest` additionally asserts
  normalized OCR/PDF boxes.
- `tools/run-device-tests.sh` includes the new viewer test class.

Release APK measured: 20.2 MB (arm64, R8), offline gate clean.

**Migration**
- DB version 2 → 3: additive `ocr_box` table; v3 → 4 adds `page` column default 0; existing
  media/text cache and OCR boxes retained.

## v0.3.0 — 2026-12-27

Device-validated on Xiaomi 14, Android 17 (API 37), HyperOS 4.0.

**Features**
- F06/F07/F08 instant live updates verified on device: new files, renames, deletes.
- F09 content-key reuse verified (rename keeps text, edited bytes re-extract).
- E01 own inverted index replaces FTS5 (not present in Android 17 SQLite).
- E03 `Tokenizer`, E04 `Highlight` (snippet engine) extracted as pure, unit-tested modules.
- E07 HyperOS/API 37 compatibility fixes.
- E09 latency/size test (`SearchLatencyTest`) + `tools/check-docs.sh`.

**Fixes**
- `Db.onConfigure` PRAGMAs run via `rawQuery` (API 37 rejects row-returning `execSQL`).
- Numeric search filters cast with `CAST(? AS INTEGER)` (TEXT bind broke date/size filters).
- Deletions via collection-level notifications pruned on every sweep.
- Broad-prefix search latency 2.6 s → 34–36 ms p95 (lex cache, candidate cap, snippets last page only).
- Foreground sweep extracts only 12 newest items; rest goes to charging-only worker.
- External review items 1–8 (test DB isolation, no `resolveActivity` pre-check, strict
  `setup-env.sh`, `SearchOutcome` error surfacing, control-char markers, `IndexerRenameTest`,
  persistent release key, version alignment).

**Measured**
- 28 JVM tests, 17 device tests green.
- 100k rows: search p50 8 ms / p95 34–36 ms, DB 9.8 MB per 10k.
- Release APK 20.1 MB (arm64, R8), no INTERNET/ACCESS_NETWORK_STATE, cold start 316 ms.

## v0.2.0 — 2026-12-27

**Features**
- F13 detail dialog + open/share with URI grant.
- F14 permission & battery onboarding (app-settings fallback, battery shortcut, on-battery toggle).
- F16 stripped `INTERNET` + `ACCESS_NETWORK_STATE` merged in by WorkManager; `tools/verify-offline.sh`.
- E08 R8 + resource shrink, arm64-only, release signing with personal key.

**Fixes**
- SQL bind order in search, punctuation-only FTS tokens, query parser dropping free-text terms.
- Share `ClipData`, `resolveActivity` guard (later removed in v0.3.0), edge-to-edge theme cleanup.
- API size 51.8 MB → 20.1 MB (arm64 only, BouncyCastle resources trimmed).

## v0.1.0 — 2026-12-27

Initial scaffold, JVM-tested only.

**Features**
- F01 image OCR (ML Kit bundled), F02 PDF text layer (PdfBox), F03 text files.
- F04 metadata search, F05 EXIF metadata, F10 search-as-you-type + snippets, F11 filters, F12 fuzzy names.
- E05 SQLite schema (WAL, PRAGMAs), E06 battery contract.

**Known at release**
- FTS5 assumed available — removed in v0.3.0 after device test.
