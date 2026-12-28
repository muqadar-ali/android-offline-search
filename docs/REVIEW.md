# Review log — v0.1.0 → v0.2.0

Two reviews were required before calling this production-ready:

1. **General code review** (bugs, concurrency, SQL/FTS, offline, instant-reflect).
2. **Android skills audit** against Google's official skills repo
   (`https://github.com/android/skills`, cloned locally at `/tmp/android-skills`).

> Note: subagent-based reviews could not complete from this machine — every run failed with
> inference-endpoint connect timeouts / socket resets. Both reviews were therefore done
> in-process by the main agent, reading the skills repo directly. Re-run with subagents when
> the network allows; nothing in the repo depends on them.

---

## 1. General review — findings and status

| # | Severity | Finding | Status |
|---|---|---|---|
| 1 | **P0** | `SearchRepo.searchFts` bound `recent` before the `WHERE` filter args, so any filter (`type:`, `after:`, `size:`…) shifted every subsequent bind value. | **Fixed** — filters bound first, then `recent`; instrumentation tests cover filters. |
| 2 | **P0** | `Fts.prefixToken` quoted punctuation-only tokens (`(`, `*`, `!!!`). FTS5 rejects a phrase with zero tokens → `SQLiteException` on e.g. typing `(`. | **Fixed** — tokens without a letter/digit are dropped; `searchFts` wrapped in `runCatching` as a second line of defence; unit + instrumented tests cover hostile queries. |
| 3 | **P0** | `QueryParser.parse` dropped every free-text token (`consumed` defaulted to `true`). | **Fixed** — `consumed` defaults to `false`, set only on successful filter parse. Caught by `QueryParserTest`. |
| 4 | P1 | `snippet()` markers via SQL `char(1)/char(2)` are non-portable; markers also leaked into parsing if text contained control chars. | **Fixed** — literal `«`/`»` markers end to end (`Search.kt` + `SearchScreen.kt`). |
| 5 | P1 | `Sweeper` cursor callback had to be suspendable (Indexer upserts inside it); `let(onRow)` cannot take a suspend function. | **Fixed** — `suspend` callback + explicit null check; compile-verified. |
| 6 | P1 | `WORK_MANAGER` merged `android.permission.INTERNET` and `ACCESS_NETWORK_STATE` into the manifest, silently breaking the offline invariant. | **Fixed** — explicit `tools:node="remove"`; `tools/verify-offline.sh` fails the build if either returns (APK verified clean). |
| 7 | P1 | Release APK 51.8 MB (4 ABIs of ML Kit `.so` + 7 MB BouncyCastle pqc tables from PdfBox). | **Fixed** — `abiFilters arm64-v8a`, exclude `org/bouncycastle/**` resources → **20.1 MB** release APK. |
| 8 | P1 | Release build was unsigned → could not be sideloaded. | **Fixed** — optional `keystore.properties` (git-ignored); falls back to the local debug key so `adb install` works out of the box. |
| 9 | P1 | Share intent had no `ClipData` (URI grant unreliable on API 33+) and no handler check before `startActivity`. | **Fixed** — `ClipData.newRawUri`, `resolveActivity` guard, chooser flags. |
| 10 | P2 | Exposure-time EXIF formatting expression was fragile (`1/${1/it}`). | **Fixed** — explicit branch for `0 < r < 1`. |
| 11 | P2 | Hardcoded `android:windowLightStatusBar=false` fought `enableEdgeToEdge()`. | **Fixed** — removed from theme. |
| 12 | P1 (open) | Rename/no-re-extract, delete, thermal pause, observer behaviour on HyperOS are only covered by DB-level instrumentation tests — **no phone was connected**, so `connectedDebugAndroidTest` has not run. | **Open** — run `tools/check.sh` + `connectedDebugAndroidTest` on the phone (P6). |
| 13 | P1 (open) | Release R8 build has not been smoke-tested on-device with PdfBox/ML Kit (keep rules are broad on purpose). | **Open** — install release APK, open one photo + one PDF. |
| 14 | P2 (open) | No baseline profiles yet → slower first search/scroll after install. | **Backlog** (P6). |
| 15 | P2 (open) | PDF text extraction loads the whole document into memory (capped at 50 MB / 60 pages, single-flight). Large scanned PDFs are skipped by size. | Accepted for v1; page-streaming is P7. |

Verification actually executed on this machine:

- `tools/check.sh` → `assembleDebug`, `testDebugUnitTest` (**19 tests, 0 failures**),
  `assembleRelease` (R8 + resource shrink), `assembleDebugAndroidTest` (compiles),
  `verify-offline.sh` (**no INTERNET / ACCESS_NETWORK_STATE in the APK**).
- Not executed: anything requiring the phone (unit tests run on JVM; FTS tests are
  instrumentation tests waiting for a device).

---

## 2. Android skills audit

Skills read from `/tmp/android-skills` (repo snapshot). Only items that apply to this app.

| Skill | Requirement | State in repo |
|---|---|---|
| `jetpack-compose-performance` | Primitive `key` + `contentType` on lazy items | **Done** — `items(hits, key = { it.id }, contentType = { "hit" })` |
| | No `CompositionLocal` reads inside lazy items | **Done** — `MaterialTheme.colorScheme.primary` hoisted in `SearchScreen`, passed as `accent` to `HitRow`/`highlightText` |
| | `remember` must key on all inputs | **Done** — `remember(raw, accent)` |
| | `collectAsStateWithLifecycle` for UI flows | **Done** — query, results, index state |
| | No side-effects / `LaunchedEffect` per item; no `onGloballyPositioned` | **Done** — none present |
| | No unnecessary `@Immutable`/`ImmutableList` on collection models | **Done** — none added; plain data classes |
| | Baseline profiles for cold start / scroll | **Open** — backlog (P6) |
| `system/edge-to-edge` | `enableEdgeToEdge()` before `setContent` | **Done** — `MainActivity` |
| | `windowSoftInputMode="adjustResize"` | **Done** — manifest |
| | Apply system insets on content | **Done** — `Modifier.safeDrawingPadding()` on the root column, `Scaffold`-free single screen |
| | Don't hardcode light/dark system bar flags | **Done** — removed from `themes.xml` |
| `security/android-permissions-security` | Re-check permission state at use/resume, never cache | **Done** — re-checked on `ON_RESUME` via `LifecycleEventObserver` |
| | Permanent-denial recovery (settings redirect) | **Done** — "App settings" button → `ACTION_APPLICATION_DETAILS_SETTINGS` when media permission missing; all-files uses `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` with fallback |
| | Least privilege for media selection | **Deviation (documented)** — `READ_MEDIA_IMAGES` + `MANAGE_EXTERNAL_STORAGE` are the product: universal *file* search cannot work through the Photo Picker. Personal sideload only, no Play policy. |
| | Private components `exported="false"` | **Done** — `BootReceiver` exported=false; only launcher activity is exported |
| `security/android-intent-security` | No nested-intent launching / redirection | **Done** — app issues its own intents; never forwards received intents |
| | `ClipData` + grant flag for content URI sharing | **Done** — `shareFile` |
| | Verify handler before `startActivity` | **Done** — `resolveActivity` check + `runCatching` |
| | PendingIntents immutable | N/A — none created (notifications are non-clickable progress) |
| `testing/testing-setup` | JUnit4 local + instrumented tests | **Done** — `app/src/test` (19 JVM tests) + `app/src/androidTest` (`SearchIndexTest`, 10 DB/FTS cases) |
| | DI framework (Hilt) for fakes | **Deviation** — AGENTS.md mandates manual DI (no Hilt, no KSP, tiny app); tests target pure logic + real SQLite instead of mocks |
| | Robolectric / screenshot tests / JaCoCo | **Deferred** — not added; adds build weight and network downloads for little value on a single-screen personal app |
| `performance/bitmap-memory-analyzer` | Downscale before OCR, recycle bitmaps, low-RAM decode | **Done** — `ImageDecoder` target long edge 1600, `ALLOCATOR_SOFTWARE`, `MEMORY_POLICY_LOW_RAM`, `recycle()` in `finally`, single-flight extraction |
| | Bound PDF/file memory | **Done** — 50 MB / 60 page caps, 512 KB text-file cap, 32k char text cap |
| `performance/anr-audit-and-fix` | No blocking work on main thread | **Done** — DB, cursors, hashing, OCR, PDF on `ll-write` / `ll-extract` / `Dispatchers.IO`; `App.onCreate` only constructs the graph and enqueues WorkManager work |
| `performance/r8-analyzer` | R8 enabled for release | **Done** — `isMinifyEnabled = true`, `isShrinkResources = true` |
| | Keep rules narrow, no `-keep class **` | **Mostly** — rules cover `com.google.mlkit.**` + `com.tom_roush.**` deliberately (both untested under R8 on-device); retest on P6, then narrow. `-dontwarn` only for those two packages. |

---

## 3. Remaining work before "done" (P6 on-device)

1. Connect the phone → `tools/check.sh`, then `./gradlew :app:connectedDebugAndroidTest`.
2. Install release APK (`app/build/outputs/apk/release/app-release.apk`), grant permissions via
   `tools/install.sh` (uses debug APK) or `adb install` + appops.
3. Manual pass of `PLAN.md` §14 acceptance tests (new photo → OCR searchable, rename instant,
   copy no re-OCR, delete gone, duplicate storage, airplane mode, reboot, kill during backfill).
4. Measure: search p95 latency at real library size, DB MB, backfill time/thermals, battery
   drain over 24 h.
5. Generate baseline profiles; narrow R8 keep rules once release build is proven.


---

## 4. External review of v0.2.0 (`review-v0.2.0.md`) — fixes in v0.3.0

| # | Review item | Fix |
|---|---|---|
| 1 | Instrumentation tests deleted the production DB (`Db.NAME`) | `Db(context, name = NAME)`; tests use `offlinesearch_test.db` / `offlinesearch_indexer_test.db` / `offlinesearch_perf.db` and delete only those files. |
| 2 | `resolveActivity` pre-check blocked by Android 11+ package visibility | Removed the pre-check; `openFile` catches `ActivityNotFoundException` / `SecurityException` instead. |
| 3 | `setup-env.sh` could print `ok` after failed installs | `set -euo pipefail`; `dl` returns non-zero after retries; explicit sdk retry with success flag; verifies java, gradle, sdkmanager, adb, platform-35, build-tools 35 before writing `local.properties`. |
| 4 | Blanket `runCatching` hid DB failures and leaked into fuzzy results | `SearchRepo.search` returns `SearchOutcome(hits, error)`; only `SQLiteException` is caught, logged with `Log.e`, surfaced as a UI error banner; no silent fuzzy fallback. |
| 5 | `«»` markers corrupted literal guillemets | Markers are non-printing control chars again (`Highlight.MARK_START/END`); source text is sanitised before highlighting; test `literalGuillemetsInNameAndTextArePreserved`. |
| 6 | Rename test did not exercise the production path | New `IndexerRenameTest` drives `Indexer.upsertRow` with a real file + seeded `text_cache`: rename returns `needsText=false`, old name disappears, text stays searchable; edited bytes return `needsText=true`. |
| 7 | Release signing tied to the build machine's debug key | `tools/gen-keystore.sh` creates a persistent personal key (`keystore/`, `keystore.properties`, both git-ignored); release tasks fail fast if it is missing. |
| 8 | Tag 0.2.0 vs APK 0.1.0 mismatch | `versionCode = 2`, `versionName = "0.3.0"`, tag `v0.3.0`. |

JDK: stayed on JDK 21 (Gradle 8.14.3 does not support JVM 25), as the review recommended.

## 5. Device validation (Xiaomi 14, Android 17 / API 37, HyperOS 4.0)

New issues found only by running on the device:

1. **No FTS5 in Android 17 system SQLite** (`no such module: fts5`). Replaced FTS5 with a
   plain-table inverted index (`lex`, `post`) + Kotlin ranking/snippets. No native deps added.
2. **API 37 rejects `execSQL` for row-returning statements** — all `PRAGMA`s in `Db.onConfigure`
   moved to `rawQuery` (`PRAGMA`s return a row).
3. **`rawQuery` binds strings** → `COALESCE(date_taken, date_modified) >= ?` compared INTEGER with
   TEXT (SQLite sorts numbers before text → always false). All numeric filters now
   `CAST(? AS INTEGER)`.
4. **`post` token lookup** cached in-memory (`SearchIndex.lexCache`); seeding 100k rows dropped
   from minutes to ~50 s.
5. **Broad-prefix latency**: first measurement p95 = 2.6 s because every match was hydrated and
   snippet-built. Fixed with candidate cap (500), postings cap (6k), snippets only for the final
   page, and allocation-free `Highlight` (no per-call `Regex`). Result: **p50 8 ms, p95 34–36 ms**.
6. **Battery**: a sweep used to enqueue every pending item for in-app OCR. Now only the 12 newest
   items run immediately; the rest goes to the charging-only worker.
7. **Deletion via collection-level change** was not pruned on incremental sweeps; sweeps now diff
   against live MediaStore ids every time.
8. **HyperOS quirks**: `pm grant` is refused for the shell user (use the in-app prompt or the
   `MANAGE_EXTERNAL_STORAGE` appop); Gradle/ddmlib install sessions get
   `INSTALL_FAILED_USER_RESTRICTED` → `tools/run-device-tests.sh` uses `adb install` +
   `am instrument`.

Measured on device (v0.3.0):

- JVM tests: **28/28**. Device tests: **17/17** (`SearchIndexTest` 11, `SearchLatencyTest` 1,
  `IndexerRenameTest` 1, `TextExtractInstrumentedTest` 4).
- 100k synthetic rows: seed 47–53 s, DB 97.5 MB (**9.8 MB / 10k rows**), search p50 8–9 ms,
  p95 34–36 ms, max 68–103 ms (adversarial broad prefix).
- Real library (1,927 MediaStore rows): OCR 395, PDF 47, TXT 18; new `.txt` pushed while app was
  open became searchable; deleted file disappeared from the index.
- Release APK (R8): 20.1 MB, arm64, no INTERNET/ACCESS_NETWORK_STATE; cold start 316 ms; 0
  fatal exceptions over several minutes; total PSS ~163 MB while idle (ML Kit native model);
  thermal status 0 during charging OCR.

Still open: in-app manual acceptance pass on the phone (typing queries in the UI, opening
results), baseline profiles, narrowing R8 keep rules, CJK OCR model decision, scanned-PDF OCR.


## 6. Viewer update validation (v0.4.0, same device)

- JVM tests: **39/39**. Device instrumentation: **27/27** (10 new `ViewerInstrumentedTest` cases:
  full text/copy for txt, OCR box storage + match selection, PDF text + per-page boxes, multi-page
  first-match mapping, PDF page preview render, stale-engine cache refresh, highlight color/style
  preferences, async scheduled refresh, DB v2→v4 and v3→v4 additive migrations). `TextExtractInstrumentedTest` now also
  checks normalized OCR/PDF boxes.
- DB schema v4 adds `ocr_box` (v3) and PDF `page` (v4); migrations preserve existing rows.
  `ENGINE_VER` bumped 1→3 so old OCR/PDF text rows are lazily re-extracted with line boxes.
- Viewer UI (F17–F19) is marked **beta** in FEATURES: the data/DB/render path is device-tested,
  but there is no Compose UI tap automation yet (adding `ui-test-junit4` was deferred to keep
  build dependencies offline-friendly). This is the remaining test gap before marking stable.
- Android Spotlight equivalent: no public OS-wide search API; P09 records AppSearch / launcher
  shortcut integration as the realistic route (not built).

## 7. Indexing fix validation (v0.4.1, same device)

- **Root cause of stuck pending count**: `TextWorker` treated the batch-local progress callback
  (`1..16`) as a cumulative count and added it to `done` (triangular numbers), so after the first
  16-item batch `done` exceeded `total` and the worker exited, leaving the rest pending until
  another app re-scan. Fixed; worker now drains all batches and retries only on thermal pause.
- **Weird files**: `MediaStore.Files` on this phone returned 1,924 rows including 754 in WhatsApp
  `.Shared/` (`.tmp` artifacts), 228 directory rows with null MIME, and hidden/cache/backup
  folders (`.wamocache`, `.Statuses`, `Databases`, `Backups`, `.trash-storage`). `IndexFilter`
  + cleanup left **820 visible files**; hidden/temp/directory rows = 0, pending = 0.
- Text extraction allowlist removed raw `.rtf` / `.ics` extraction; active extracted texts:
  **384 OCR, 48 PDF** (the 16 old TXT entries were raw RTF/ICS text and are now cleared).
  JVM tests **41/41**; release APK **20.2 MB**, offline gate clean.
- Device `/system` probe also showed `volumes()` registered 2 observers for one primary volume
  (`external_primary` + `external`); now mapped to one.
- Full 27-test instrumentation suite was not re-run in v0.4.1: the phone was dozing/locked and
  HyperOS rejected the test APK install (`INSTALL_FAILED_USER_RESTRICTED`). The androidTest APK
  compiles; new pure logic is covered by `IndexFilterTest`; main app changes were validated on
  the real database above.
