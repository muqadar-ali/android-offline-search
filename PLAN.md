# Offline Search — Offline Universal Search for Xiaomi 14

Plan v1. Personal/sideload app (no Play policy constraints). Android, Kotlin.

---

## 1. Goals

| # | Goal | Target |
|---|------|--------|
| G1 | Search **text inside images** (OCR), **`.txt`** and **`.pdf`** text layer, offline | 100% on-device, no network |
| G2 | Search **filename, path, MIME, EXIF, MediaStore metadata** | all MediaStore columns + EXIF |
| G3 | **Instant** for new files/photos | filename/metadata searchable <100ms after MediaStore write; OCR text searchable <2s per photo |
| G4 | **Instant** for renames / metadata edits / moves / deletes | reflected <200ms, no re-OCR |
| G5 | **Tiny footprint** | APK <25MB, DB <25MB per 10k images, RAM <150MB |
| G6 | **Offline, private** | no `INTERNET` permission at all in manifest |
| G8 | **Battery friendly** | event-driven only, no polling, charge-only bulk OCR, thermal pause, single-flight extraction (§16) |
| G7 | Smooth UI | search-as-you-type p95 <50ms, 60fps list |

In scope v1 (expanded after review): images (OCR), `.txt/.md/.csv/.log/.json/.xml/.html`, `.pdf` text layer.
Non-goals v1: cloud sync, sharing index, semantic/CLIP search (P8), OCR of videos, Office docs, scanned-PDF OCR.

---

## 2. Device / OS assumptions

- Xiaomi 14 → HyperOS, Android 15/16 (API 35/36). Verify with `adb shell getprop ro.build.version.sdk`.
- `minSdk 33` (Android 13), `targetSdk` = device API. Verified target: Xiaomi 14, Android 17 (API 37), HyperOS 4.0.
- Search index is our own `lex`/`post` inverted index — Android 17's system SQLite has no FTS5 module.
- HyperOS kills background work → **do not design around a persistent service**. All work resumable + on-open catch-up.

---

## 3. Core design decision: identity by content, not path

Everything hangs off two keys:

1. **`mediaId`** = MediaStore `_ID`. Stable across rename & move within same volume. Primary key for instant updates.
2. **`contentKey`** = `size + xxhash64(head 64KB, tail 64KB, size)`. Survives copy/rename across volumes; used to **dedupe OCR work** (same image copied 5× → OCR once).

Rules:
- Rename → `mediaId` same → single `UPDATE`, **zero** re-OCR.
- Copy to another folder → new `mediaId`, **same `contentKey`** → OCR result copied instantly from `ocr_text`.
- Content-edit / re-save → `contentKey` changes → re-queue OCR.
- Delete → row deleted (artifact may be GC'd later, see §7).

---

## 4. Architecture

```
                    ┌────────────────────────────┐
 MediaStore.Files ──┤ ContentObserver (debounced)│──┐
 MediaStore.Images  └────────────────────────────┘  │
 External volumes / SAF tree (DocumentsProvider) ───┤
 Periodic catch-up (WorkManager, 6h + on app open) ─┤
                                                    ▼
                                          ┌───────────────────┐
                                          │  Indexer (single  │
                                          │  writer queue)    │
                                          └───────────────────┘
                                            │      │       │
                                     metadata│  EXIF │ OCR (ML Kit bundled)
                                            ▼      ▼       ▼
                                     ┌──────────────────────────┐
                                     │ SQLite (WAL) + lex/post  │
                                     │  media, ocr_text,        │
                                     │  exif, search_fts        │
                                     └──────────────────────────┘
                                                    ▲
                                              ┌─────┴─────┐
                                              │ Search UI │  (Compose)
                                              └───────────┘
```

- **No Room.** Raw `android.database.sqlite` + hand-written SQL. Reason: we need full control over the
  custom inverted index and PRAGMAs, and no ORM/annotation processing overhead.
- **Single writer** (`Mutex`/actor coroutine) → no SQLite lock contention, predictable IO.
- **One process**, no DI framework (manual wiring), no reflection.

---

## 5. Data model (SQLite, WAL, `synchronous=NORMAL`, `cache_size=-8000`, `journal_size_limit=4MB`)

> **v0.3.0 update:** FTS5 is not available in Android 17's system SQLite; the index is now
> `lex(id, term UNIQUE)` + `post(term_id, col, media_id)` (plain tables). See §5b.

### 5b. Final schema (source of truth: `data/Db.kt`, `data/Search.kt`)

**Source of truth: `app/src/main/java/io/github/muqadarali/offlinesearch/data/Db.kt`.** Summary:

```sql
media(id PK, volume, uri UNIQUE, rel_path, name, name_norm, mime, size, date_added,
      date_modified, date_taken, width, height, duration, kind, content_key, meta,
      has_text, fav)                       -- has_text: 0 pending, 1 done, -1 failed/n.a.
text_cache(key PK, text, source, engine_ver, bytes, created)  -- key = content_key; source: ocr|pdf|txt
ocr_box(key, idx, text, left_n, top_n, right_n, bottom_n, page, PK(key, idx))  -- normalized OCR/PDF line boxes (v4)
exif(media_id PK, make, model, lens, f_number, exposure, iso, focal, taken, lat, lon, orient)
state(k PK, v)                             -- sweep cursors, last app-open sweep
search_fts USING fts5(name, ocr, meta, tokenize='unicode61 remove_diacritics 2')
```

Decisions taken during implementation (differ from the earlier draft in this file):

- `search_fts` is a **plain FTS5 table** (content stored, default detail), `rowid = media.id`.
  Chosen over contentless + `detail=none` because plain FTS gives `DELETE ... WHERE rowid = ?`
  and `snippet()` / `bm25()` for free. Cost: one extra copy of text capped at 32k chars
  (a few MB per 10k items). Revisit only if the §7 budget is breached.
- `media.meta` is the pre-built searchable metadata blob: `rel_path words mime ext kind date size`
  plus `screenshot` and EXIF (`Canon EOS R6 f/1.8 1/125s iso100 35mm`). One FTS column → one query.
- `text_cache` dedupes extraction across copies: key = `content_key`; `engine_ver` mismatch = stale
  = re-extract. Renames never touch it.
- Every change is one transaction: `INSERT OR REPLACE media` + `DELETE search_fts` + `INSERT search_fts`
  (+ optional `text_cache`/`exif` writes). Batches of 200 rows for sweeps, 1 row for live events.
- Kind: `0 image`, `1 doc (txt/pdf)`, `2 video`, `3 audio`, `4 other`.
- v0.4.0 / DB v4: additive `ocr_box` table stores ML Kit/PDF line boxes (normalized 0..1) per
  `content_key`; v2→v3 creates it, v3→v4 adds `page` (0 = image, 1-based PDF page). No data is
  dropped. `ENGINE_VER = 3` lazily re-extracts old OCR/PDF rows to backfill boxes. Viewer
  auto-jumps to the first matching PDF page and scrolls text docs to the first match; highlight
  colour comes from Settings (default yellow). Viewer loads cached text immediately and refreshes
  asynchronously so background indexing never blocks it; search re-runs on app resume. First-run
  indexing starts on permission grant, serializes sweeps, skips the empty-volume deletion diff,
  shows live sweep progress, and continues through WorkManager when backgrounded.

---



---

## 6. Indexing pipeline

### 6.1 Discovery — 3 sources, one dedup queue

| Source | Covers | Latency |
|--------|--------|---------|
| `ContentObserver` on `MediaStore.Files.getContentUri("external")` + each external volume URI | new/updated/deleted media (photos, videos, downloads, docs that MediaStore knows) | **~immediate** |
| `ContentObserver` on `MediaStore.Images`/`Video` | extra safety if Files URI is quiet on HyperOS | immediate |
| Full sweep: `MediaStore.Files` query + SAF tree (`DocumentsContract`) for non-media docs | backfill, missed events, SD card | on install, on app open (throttled 15min), 6h periodic, on volume mount |

Observer callback is **not** a data source: it only tells us "something changed". We re-query the changed collection with `_ID > ? AND date_modified > ?` (`onChange(selfChange)`), or for a specific URI re-query that row. Debounce 150ms, coalesce.

Deletion detection: on every batch, diff DB ids vs MediaStore ids for that volume (cheap single query) → remove gone rows. Also `onChange` with no row = deleted.
v0.4.1 index scope: `IndexFilter` keeps only visible real files (non-empty MIME, no hidden
path segment/name, no `.tmp`/`.thumb`/`.crypt14`, no `Android/data`/`Android/obb`); filtered rows
are also pruned from existing indexes by the deletion diff. `Sweeper.volumes()` maps
`external_primary` to `external` and dedupes. Plain-text extraction is extension-allowlisted
(`.txt .md .csv .log .json .xml .html .htm` plus extensionless `text/plain`); unsupported rows
get `has_text = -1` and old cached raw text is cleared once via `cleanup_rules_ver`. The
background text worker drains all pending 16-item batches per run (not just the first).

### 6.2 Backfill order (speed + perceived value)
1. `rel_path` bucket priority: DCIM, Pictures, Screenshots, WhatsApp/Telegram images, DCIM/Camera, Download, Documents.
2. Within bucket: `date_modified DESC` (newest first — matches user mental model).
3. Resumable cursor: `media.date_modified` + `id`; state row in `meta_state` table. Survives kills.

### 6.3 Per-item work (cheap → expensive, so search is useful before OCR finishes)

1. **Metadata upsert** (~0.2ms) → searchable by name/path/date immediately.
2. **EXIF read** via `ExifInterface(InputStream)` from MediaStore (no full-file copy) — only for `image/*`, images <50MB. ~1-3ms.
3. **OCR** (only if `kind==image` and not skipped):
   - skip: size <16KB, width/height <200px, `rel_path` contains `/.thumbnails/`, `mime` in (image/gif anim? no—OCR first frame ok), or `name` matches `*_processed.*`.
   - skip if `ocr_text.engine_ver == CURRENT` for `content_key`.
   - decode: `ImageDecoder.createSource(contentResolver, uri)` + `setTargetSize(longEdge=1600)` (or 1280 if memory pressure) + `allocator = SOFTWARE` (ML Kit requires CPU-accessible bitmap; hardware bitmaps crash).
   - EXIF orientation handled by `ImageDecoder` (default) → no manual rotate.
   - run: ML Kit `TextRecognition.getClient(TextRecognizerOptions.Builder().build())` — **bundled Latin model** (downloads nothing, works offline). Add `text-recognition-chinese` (bundled) only if user needs CJK — adds ~15-20MB APK; decide at build time (see §12 open decision).
   - normalize: collapse whitespace, strip spaces inside CJK, lowercase copy for index (keep original for snippet).
   - require: keep text if `len>=2` or contains ≥1 letter/digit. Store `score = blocks.size()`.
   - write `ocr_text` keyed by `content_key`, then update `media.ocr_key` + `search_fts`.
4. **Rename/copy inheritance**: if `content_key` already in `ocr_text` → copy pointer, **0ms OCR**.

### 6.4 Scheduling
- **Live path** (event-driven): `Indexer` invoked directly from a scoped coroutine in the observer (app in foreground) — no WorkManager delay. This gives the "<100ms" promise.
- **App backgrounded / process dead**: `WorkManager` `OneTimeWorkRequest` (expedited, `ExistingWorkPolicy.APPEND_OR_REPLACE`) → resumes.
- **Backfill**: `WorkManager` long-running `CoroutineWorker` with `setForeground` (progress notification "Indexing 2,140 / 8,900") + `SET_EXPEDITED` only for first 20 items. Constraints: none for backfill of metadata; OCR on `requiresBatteryNotLow`. Pause when `ThermalStatus >= MODERATE` (API 29+) — HyperOS throttles hard.
- Chunk: 8 images OCR per 1s budget slice, then yield → UI never janky. OCR runs on `Dispatchers.Default` with parallelism = `min(2, cores/2)` (ML Kit is native, ~40-120ms/photo at 1600px, ~2GB RAM device → keep 2 concurrent max).

---

## 7. Footprint budget

| Item | Estimate |
|---|---|
| APK (Kotlin, Compose, ML Kit Latn bundled) | 14–22MB |
| `media` row | ~250B → 10k images ≈ 2.5MB |
| `text_cache` (one row per unique content_key) | avg 300B text + ~1KB row overhead → 10k ≈ 10MB |
| `search_fts` (plain FTS5, text stored) | ~1.5–2× text bytes → 10k ≈ 8MB |
| `exif` | 10k ≈ 1.5MB |
| SQLite overhead (WAL, free pages) | 4–8MB, reclaimed by `PRAGMA incremental_vacuum` monthly |
| **Total 10k images** | **~25–32MB** (budget in §budgets is 28MB → measure on device, P6) |
| 100k images | ~200–250MB |

Controls:
- Cap `ocr_text.text` at 32k chars (photos don't have more; screenshots rarely).
- Periodic `PRAGMA optimize` + `incremental_vacuum(200)` in idle work.
- `cache_size=-8000` (8MB page cache) — not the default 2MB (too many syscalls) and not 64MB (RAM).
- No thumbnails stored — read from MediaStore (`ContentResolver.loadThumbnail`) + Coil memory/disk cache.
- No embeddings v1 (see Phase 4 — that's the only thing that would blow up footprint).

---

## 8. Search

> **v0.3.0 update:** no FTS5 MATCH/bm25/snippet. `SearchRepo` scans `lex` prefix ranges
> (`term >= t AND term < t+\uFFFF`), intersects tokens per media, scores name 3.0 / text 1.0 /
> meta 1.5 + recency 0.15 + fav 0.05, caps candidates at 500, and builds snippets in Kotlin
> (`Highlight`) with non-printing markers.

### 8.1 Query compilation
Input `q`, debounce 60ms, tokenize on whitespace → terms `t1..tn`.

```
MATCH:  name: (t1* AND t2*)   OR   ocr: (t1* AND t2*)   OR   meta: (...)
```
Build as: `search_fts MATCH 'name : ("t1"* "t2"*) OR ocr : ("t1"* "t2"*) OR meta : ("t1"* "t2"*)'`
- Escape `"` and FTS operators; wrap each term in double quotes, append `*` → prevents syntax errors on `-`, `:`, `AND`, `(`.
- Prefix `*` on the **last** term only when user is still typing? Simpler: `*` on all terms; latency fine at 100k rows (<20ms).
- Order: `ORDER BY rank` (bm25) with weights: `bm25(search_fts, 3.0, 1.0, 1.5)` → name > ocr > meta. Then tiebreak `date_modified DESC`.
- Filters parsed from query before FTS: `type:image`, `type:doc`, `after:2025-01`, `before:`, `is:fav`, `path:DCIM`, `ext:pdf`, `has:text`, `size:>5MB`. Anything not recognized → search term. (iPhone-like, but superset.)
- Empty OCR case: `has:text` = `ocr_key IS NOT NULL`.
- Filename-only fast path: if user disabled OCR search or `type:image` + short query, `media_name` index LIKE prefix also fine; FTS covers it.

### 8.2 Ranking & result assembly
```
score = bm25 + 0.15 * recency(7d) + 0.1 * is_fav + 0.05 * kind_weight
```
- Single SQL: join `media` to get display fields; `LIMIT 200` then UI paginates locally (results already in memory, zero re-query on scroll).
- **Snippet**: computed in Kotlin from `ocr_text.text` (or `name`) — find first term hit, take ±60 chars, bold matches via `AnnotatedString`. ~µs.
- **Grouping in UI**: `Best match` (top 3 by score) → `Photos` / `Files` chips → `Text found in images` (only rows where term matched `ocr` column, not name). Determine matched column from bm25 or by re-checking terms in name/meta/ocr.
- **Zero-result fallback**: fuzzy name scan `LIKE '%' || ? || '%'` on `name_norm` with separators stripped (catches `myvacation` ↔ `my_vacation`), plus `edit distance ≤1` on tokens <8 chars. Cap 50.
- **Search latency target**: p95 <50ms end-to-end at 100k rows (FTS5 + bm25 on 100k short docs ≈ 5-15ms; rest is Compose recomposition + IO). Verify with `sqlite3` stress script.

### 8.3 Result actions
Open (default app by MIME), open in Gallery, share, copy OCR text, reveal path, rename/move (via `MediaStore`/SAF), delete (send to trash = `MediaStore.createTrashRequest` on API 30+). Rename/delete from app must write through MediaStore → observer fires → DB updates → consistent.

---

## 9. Permissions (sideload = no Play review)

| Permission | Why |
|---|---|
| `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO` (33+) | MediaStore access |
| `MANAGE_EXTERNAL_STORAGE` (via `Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`) | true universal file search incl. non-media docs |
| `POST_NOTIFICATIONS` (33+) | foreground indexing progress |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | backfill worker foreground |
| `RECEIVE_BOOT_COMPLETED` | reschedule workers after reboot |
| **NOT** `INTERNET` | hard offline guarantee; ML Kit must be bundled variant, else it breaks — that's the point |

Grants for personal install:
```bash
adb install -r app-release.apk
adb shell appops set <pkg> MANAGE_EXTERNAL_STORAGE allow
adb shell cmd appops set <pkg> GET_USAGE_STATS allow   # only if needed
# HyperOS: Settings > Apps > <app> > Autostart ON, Battery saver > No restrictions
```
Also: `Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` prompt on first run.
`requestLegacyExternalStorage` irrelevant at target 35+.

SD card: `MediaStore.getExternalVolumeNames(context)` → one observer per volume, store `volume` column, rescan on `ACTION_MEDIA_MOUNTED`.

---

## 10. Change → reflect (the "instant" contract)

| Event | Detection | Latency | Cost |
|---|---|---|---|
| New photo from camera | MediaStore insert → `onChange` | insert <50ms; OCR text <1–2s | 1 OCR run |
| Screenshot saved | same | same | 1 OCR run |
| Download .pdf/.docx | MediaStore.Files insert (or SAF sweep) | <100ms for name; text N/A v1 | 0 |
| Rename | `onChange` → single row UPDATE | <50ms | 0, **no OCR** |
| Move folder | `onChange` → rel_path UPDATE | <50ms | 0 |
| Edit/crop/save | new `content_key` | <100ms metadata; 1–2s OCR | 1 OCR run |
| Copy duplicate | new id, existing `content_key` | <50ms | 0 |
| Trash/delete | `onChange` + row gone | <50ms | 0 |
| Metadata tag edit (MediaStore values) | `onChange` → re-read columns | <50ms | 0 |
| Non-media file add (SAF, no observer) | app-open sweep + 6h periodic | ≤ on-open | 0 for name |
| EXIF date change | MediaStore `DATE_TAKEN`/EXIF re-read on `date_modified` bump | <100ms | ~2ms |

Failure modes to handle explicitly:
- `onChange` fires with `uri == null` (batch change) → run incremental sweep `date_modified > lastSweepTs`.
- Observer flooded (1000-photo import) → coalesce; first 20 items handled inline (instant UX), rest to worker.
- Process death mid-batch → resume from cursor; transaction per batch = no partial rows.
- HyperOS "phantom" duplicate writes → `INSERT OR REPLACE` idempotent.

---

## 11. UI (Compose, Material3 Expressive)

- **Single screen**: search field autofocus + optional always-visible. Below: filter chips (All / Photos / Files / Text-in-images / Screenshots / Documents), results grid for images + dense list for files.
- Results: image → square thumb (Coil, MediaStore thumbnails, 128dp) + snippet line under thumb when matched by OCR; file → icon + name + path + snippet.
- Highlight matched term in name + snippet.
- Tap a result → full in-app viewer (`ui/ViewerScreen.kt`): image preview with OCR match boxes,
  rendered PDF page (platform `PdfRenderer`), full extracted text with all matches highlighted,
  match count, Copy text / Open file / Share. v0.4.0.
- Indexing state: subtle progress bar under search bar ("Indexing 1,204 — search works now").
- First run: 3-step onboarding → permissions → "Live" demo while backfill runs.
- **Never block search on indexing**; `media` rows appear before OCR completes. Use `Flow` from SQLite (`InvalidationTracker`-less: emit from Indexer actor) to auto-refresh current query when DB changes (debounced 150ms).
- Dark mode, dynamic color, no splash ADS.

---

## 12. Stack & module layout

```
app/
  build.gradle.kts                 minSdk 33, targetSdk device, R8 full, resource shrink
  src/main/
    AndroidManifest.xml            (no INTERNET)
    java/.../
      Offline SearchApp.kt              manual DI (AppGraph)
      data/
        Db.kt                      SQLiteOpenHelper, PRAGMAs, schema, migrations
        MediaDao.kt                upsert/search/queries (raw SQL)
        Fts.kt                     MATCH builder, escaping, snippet, rank
        Observer.kt                ContentObserver -> Channel<ChangeEvent>
        Sweeper.kt                 MediaStore + SAF incremental sweep
        ExifReader.kt
      index/
        Indexer.kt                 actor: single writer, batching, coalescing
        OcrEngine.kt               ML Kit wrapper, decode+downscale, skip rules
        ContentKey.kt              xxhash64 head/tail/size
        BackfillWorker.kt          CoroutineWorker + foreground info
      search/
        QueryParser.kt             filters + terms
        SearchRepo.kt              run query -> List<Hit>
      ui/                          Compose: SearchScreen, ResultCard, DetailSheet, Onboarding
deps:
  compose-bom, activity-compose, lifecycle-viewmodel-compose, coil-compose (3),
  mlkit text-recognition (bundled), androidx.exifinterface, androidx.work, androidx.sqlite,
  kotlinx-coroutines-android, xxhash (or 20-line own impl)
```
Dependency count ~10. No Hilt, no Room, no Navigation library (2 screens), no Retrofit (no net).

### Phases (status as of v0.1.0 scaffold)

| Phase | Deliverable | Status |
|---|---|---|
| **P0** | Db.kt + PRAGMAs + schema; search SQL | done (schema + queries written, bench pending) |
| **P1** | Sweeper + full scan → `media`; search UI | done |
| **P2** | Observer → live create/rename/delete/update | done (tests pending device) |
| **P3** | OCR (image) + txt + pdf extraction, content_key dedupe, workers, progress | done |
| **P4** | Search polish: filters, bm25 weights, snippets, fuzzy fallback | done |
| **P5** | Detail dialog, open/share, permission flow, battery guards | done |
| **P6** | On-device validation on the phone: latency, footprint, thermals, HyperOS survival | **next** |
| **P7** | PDF text for scanned PDFs (render page → OCR), docx/xlsx | later |
| **P8** | Semantic search (int8 CLIP via ONNX Runtime Mobile), opt-in | later |

Open decisions still standing: CJK OCR model (adds 15–20MB APK; default Latin-only), whether scanned
PDFs get page-render OCR, backfill aggressiveness (default: charge-only bulk).

---

## 16. Battery contract (user requirement, enforced in code)

| Rule | Where |
|---|---|
| No polling, no `AlarmManager` repeats, no wakelocks | observer + WorkManager only |
| SQLite `synchronous=NORMAL` + WAL + 200-row batches | `Db.onConfigure`, `Indexer` |
| Bulk extraction runs only while charging by default (`Prefs.ocrOnBattery = false`), always `requiresBatteryNotLow`; user setting/refresh replaces the unique worker so constraints cannot go stale | `Scheduler.enqueueText`, `TextWorker` |
| One extraction at a time (single thread + mutex) | `Indexer.extractLock` |
| Downscale to 1600px long edge before OCR; recycle bitmap immediately | `TextExtract.decode` |
| Content hash from first 64KB only (no full-file hashing) | `ContentKey` |
| Text extraction skipped for tiny/huge/unsupported files | `TextExtract.supports` |
| Pause when `currentThermalStatus >= MODERATE`, retry with exponential backoff | `Thermal.problem`, `TextWorker` |
| Live path (app in foreground) extracts immediately so UX stays instant; falls back to charging-only worker when app is closed | `Indexer.handleChange` vs `Scheduler.enqueueText` |
| App-open sweep throttled to once / 15 min; periodic sweep every 6h | `Indexer.onAppOpen`, `Scheduler.ensurePeriodic` |

---
## 13. Risks & mitigations

| Risk | Mitigation |
|---|---|
| HyperOS silently drops observer / kills process | Foreground service during backfill; periodic catch-up on app open with `date_modified > last_sweep`; boot receiver; test with `adb shell am kill` |
| ML Kit bundled model size surprises | Measure `apkanalyzer apk file-size` in P3; Latin bundled ~4MB extra is acceptable |
| ML Kit hardware-bitmap crash | Always `ImageDecoder` with `setAllocator(ALLOCATOR_SOFTWARE)` |
| 1000-photo import = thermal throttle | 2 workers max, yield 1s per 8 images, pause at `ThermalStatus.MODERATE`, resume on `LIGHT` |
| FTS5 not present on old SQLite | minSdk 33 guarantees SQLite ≥3.32; assert `fts5` in `Db.kt` on open (fail fast) |
| `search_fts` desync with `media` | FTS writes always inside same transaction as `media`; add `verify_fts` integrity check in idle job (`INSERT INTO search_fts(search_fts) VALUES('integrity-check')`; mismatch → rebuild from `media`+`ocr_text`) |
| 100k rows → search slow | measure in P0; if >50ms, add `detail=none` (already), drop `meta` col, or shard FTS by kind. Fallback: `contentless_delete` if device SQLite ≥3.43 |
| Screenshot OCR high volume | prioritize `Screenshots` bucket in backfill |
| Storage bloat from OCR text | 32k cap, zlib >2k, `incremental_vacuum` idle job |

---

## 14. Acceptance tests (run on device)

1. Take screenshot → appears in search by filename in <300ms (UI refresh), OCR text searchable <2s.
2. `adb shell mv`/rename via Files app → old name returns 0 hits, new name hits, **no re-OCR** (check `ocr_text` row count unchanged).
3. Copy image to `Download/` → 2 hits, `ocr_text` count +0.
4. Edit image in Gallery (crop+save) → OCR re-runs, new text searchable.
5. Trash image → gone from results <300ms.
6. 10k-image library: DB on disk ≤28MB, cold search p95 ≤50ms, backfill ≤15min while charging, no thermal pause at battery temp <40°C.
7. Airplane mode + no `INTERNET` permission → everything works.
8. Reboot → index intact, worker rescheduled, no full re-scan.
9. Kill app during backfill → resumes at cursor, no duplicate rows.

---

## 15. Definition of done

- `PLAN.md` phases P0–P6 shipped, tests §14 passing.
- Manifest has **no** INTERNET permission.
- APK ≤25MB, 10k-image index ≤28MB.
- Everything in §10 table verified with an automated instrumentation test + one manual pass.


---

## Changelog

Full release history and feature versioning: [`docs/CHANGELOG.md`](docs/CHANGELOG.md).
Feature catalogue with code/test pointers: [`docs/FEATURES.md`](docs/FEATURES.md).

- **v0.4.0** — in-app viewer (F17), OCR/PDF/text match highlighting with auto-jump to first match
  page/line (F18), full text + Copy text (F19), configurable highlight colour (F20), automatic first-run/background indexing (F21);
  additive DB v4 `ocr_box` with PDF `page`; `TextExtract.ENGINE_VER = 3`; device tests 26, JVM 39.
  Added P09 (Android system-search via AppSearch/launcher, no Spotlight API) as planned.
- **v0.3.0** — device validation on Xiaomi 14 (Android 17 / API 37 / HyperOS 4).
  - **FTS5 removed**: system SQLite on API 37 has no FTS5 module. Replaced by a plain-table
    inverted index (`lex` term dictionary + `post(term_id, col, media_id)` postings) with
    Kotlin ranking and snippet highlighting (`Tokenizer`, `Highlight`, `SearchIndex`, `SearchRepo`).
  - `Db.onConfigure` PRAGMAs via `rawQuery` (API 37 rejects row-returning statements in `execSQL`).
  - Numeric filters cast in SQL: `rawQuery` binds strings, and SQLite orders INTEGER < TEXT.
  - Incremental sweeps now diff live MediaStore ids every sweep so collection-level delete
    notifications are handled.
  - Foreground sweep only enqueues the 12 newest items for immediate extraction; the rest goes
    to the charging-only worker (battery contract §16).
  - Measured on device: 100k synthetic rows → DB 97.5 MB (~9.8 MB/10k), search p50 8 ms /
    p95 34–36 ms; real library 1,927 rows → OCR 395, PDF 47, TXT 18; release APK 20.1 MB,
    R8 smoke: cold start 316 ms, 0 crashes, thermal status 0.
- **v0.2.0** — first verified build (JVM tests 19/19, release APK 20.1 MB after arm64-only +
  BouncyCastle resource trim, no INTERNET permission in the merged manifest). Fixes from review:
  SQL bind order, FTS punctuation tokens, query parser dropping terms, `«»` snippet markers,
  ClipData share grant, resolveActivity guard. R8 + resource shrinking enabled for release
  (signed with debug key unless `keystore.properties` exists). Added androidTest
  (`SearchIndexTest`) and `tools/check.sh` + `tools/verify-offline.sh`. Android-skills audit
  recorded in `docs/REVIEW.md`.
- **v0.1.0** — implementation start. Scope expanded to `.txt` + `.pdf` + images. FTS table switched from
  contentless to plain FTS5 for correct DELETE/snippet support (§5). Added §16 battery contract.
  App renamed to Offline Search, package `io.github.muqadarali.offlinesearch`. Repo initialised with AGENTS.md contract.
