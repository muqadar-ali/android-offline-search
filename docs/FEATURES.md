# Features

Single source of truth for what Offline Search can do. **Every code change that adds, removes or
changes behaviour must update this file in the same commit** (see `AGENTS.md` → Docs sync contract).

- `Since` = app version where the feature first shipped (`v0.4.2` is the current build).
- `Status`: **stable** = tested on device, **beta** = works, untested on device, **planned** = not built.
- `Code` paths are relative to `app/src/main/java/io/github/muqadarali/offlinesearch/` unless noted; `tools/check-docs.sh`
  verifies every listed path exists.

## User-facing features (mirrored in README)

| ID | Feature | Since | Status | What it does | Code | Tests |
|----|---------|-------|--------|--------------|------|-------|
| F01 | Find text inside photos & screenshots (OCR) | v0.1.0 | stable | On-device ML Kit (bundled Latin model) reads text in images; results searchable offline | `index/TextExtract.kt` | `TextExtractInstrumentedTest`, `SearchIndexTest` |
| F02 | Find text inside PDFs | v0.1.0 | stable | Extracts the PDF text layer via PdfBox-Android (first 60 pages, ≤50 MB, 32k chars) | `index/TextExtract.kt` | `TextExtractInstrumentedTest` |
| F03 | Find text inside text files | v0.1.0 | stable | Reads `.txt .md .csv .log .json .xml .html .htm` (UTF-8/UTF-16, ≤512 KB); exact extension allowlist since v0.4.1 (see F22) | `index/TextExtract.kt` | `TextExtractInstrumentedTest`, `IndexFilterTest` |
| F04 | Search filenames, folders, types, size, dates | v0.1.0 | stable | Every visible, indexable MediaStore file (images, docs, videos, audio, other) indexed by metadata; hidden/temp/directory rows excluded since v0.4.1 (see F22) | `index/Sweeper.kt`, `data/Search.kt` | `SearchIndexTest` |
| F05 | Search camera / EXIF details | v0.1.0 | stable | Make, model, lens, aperture, exposure, ISO, focal length become searchable metadata; full EXIF row stored (incl. GPS, not yet searchable) | `index/TextExtract.kt`, `index/Indexer.kt` | `MetaTest` |
| F06 | Instant results for new files | v0.3.0 | stable | `ContentObserver` on MediaStore → row appears searchable immediately; text follows in ~1-2 s | `index/Indexer.kt`, `index/Sweeper.kt` | `IndexerRenameTest`, `SearchIndexTest` |
| F07 | Renames / moves / metadata edits reflect instantly | v0.3.0 | stable | Re-reads the row, updates index in place; text is reused, never re-extracted | `index/Indexer.kt`, `index/ContentKey.kt` | `IndexerRenameTest`, `SearchIndexTest.renameReflectsInstantlyAndKeepsText` |
| F08 | Deletes disappear immediately | v0.3.0 | stable | Item and collection-level changes diffed against live MediaStore ids | `index/Indexer.kt`, `index/Sweeper.kt` | `SearchIndexTest.deleteRemovesRowFromIndex` |
| F09 | Duplicate / copied files reuse extracted text | v0.3.0 | stable | Content key (size + hash of first 64 KB) keys `text_cache`; copies and renames cost zero OCR | `index/ContentKey.kt`, `index/Indexer.kt` | `IndexerRenameTest`, `ModelsTest` |
| F10 | Search-as-you-type with highlighted snippets | v0.1.0 | stable | 60 ms debounce, live refresh on every index change, matched words highlighted in name/text/meta | `ui/SearchViewModel.kt`, `ui/SearchScreen.kt`, `data/Highlight.kt` | `HighlightTest` |
| F11 | Query filters | v0.1.0 | stable | `type:image|doc|video|audio`, `ext:pdf`, `path:Download`, `after:2025-04`, `before:2025-06-01`, `size:>5mb`, `is:fav`, `has:text` | `data/Search.kt` | `QueryParserTest`, `SearchIndexTest.filtersNarrowResults` |
| F12 | Fuzzy filename fallback | v0.1.0 | stable | When token search finds nothing, matches names ignoring separators/diacritics (`myvacation` ↔ `My_Vacation`) | `data/Search.kt` | `SearchIndexTest.fuzzyNameFallbackFindsSeparatorVariants`, `ModelsTest` |
| F13 | Open / share results | v0.2.0 | stable | Open in any external viewer, share via chooser with URI grant (now offered from the in-app viewer) | `ui/SearchScreen.kt`, `ui/ViewerScreen.kt` | `ViewerInstrumentedTest` (viewer data path), external chooser manual |
| F14 | Permission & battery onboarding | v0.2.0 | stable | Photo/video + all-files access, permanent-denial → app settings, battery-optimisation shortcut, "Read text on battery" toggle | `ui/SearchScreen.kt`, `index/Perm.kt`, `data/Prefs.kt` | manual (device) |
| F15 | Indexing status & error surfacing | v0.3.0 | stable | Pending-text progress bar, pending/charge-needed hint (v0.4.2, see F24), database error banner instead of silent empty results | `ui/SearchScreen.kt`, `data/Search.kt` | manual (device) |
| F16 | 100% offline, no network capability | v0.2.0 | stable | Manifest strips INTERNET + ACCESS_NETWORK_STATE (incl. WorkManager merge); bundled OCR model | `app/src/main/AndroidManifest.xml`, `tools/verify-offline.sh` | `verify-offline.sh` in `tools/check.sh` |
| F17 | In-app file viewer when a result is tapped | v0.4.0 | beta | Tapping a result opens it inside Offline Search: photo preview, rendered PDF page with prev/next, extracted text for docs; cached text shown immediately while extraction runs asynchronously (never blocked by background indexing); Copy text, Open file and Share actions; unsupported types show an explicit fallback | `ui/ViewerScreen.kt`, `ui/PdfPreview.kt`, `ui/SearchScreen.kt` | `ViewerLogicTest`, `ViewerInstrumentedTest` |
| F18 | Highlight search matches in the viewer | v0.4.0 | beta | OCR line boxes overlaid on photos; PDF text layer measured per line and boxed on the rendered PDF page; viewer jumps to the first matching PDF page and scrolls text docs to the first match; every occurrence highlighted in full text with match count | `data/ViewerLogic.kt`, `ui/ViewerScreen.kt`, `data/Highlight.kt`, `index/TextExtract.kt` | `ViewerLogicTest`, `ViewerInstrumentedTest`, `TextExtractInstrumentedTest` |
| F19 | Copy / extract full text on open | v0.4.0 | beta | Viewer returns the complete cached text or extracts on demand for supported files; text is selectable and Copy text copies raw text (no markers); OCR/PDF box geometry persisted in `ocr_box` (DB v4 additive migrations, PDF page number in v4) | `data/ViewerStore.kt`, `index/Indexer.kt`, `data/Highlight.kt`, `data/Db.kt` | `ViewerLogicTest`, `ViewerInstrumentedTest` |
| F20 | Configurable highlight colour | v0.4.0 | beta | Settings offers highlight palette (Yellow default, Orange, Green, Cyan, Pink, White); applies to photo and rendered PDF match overlays | `ui/SearchScreen.kt`, `ui/ViewerScreen.kt`, `data/Prefs.kt`, `data/ViewerLogic.kt` | `ViewerLogicTest`, `ViewerInstrumentedTest` |
| F21 | Automatic first-run indexing + background continuation | v0.4.0 | beta | Starts indexing as soon as file access is granted; sweeping shows live progress; sweeps are serialized to prevent duplicate work; first sweep on an empty volume skips the redundant deletion-diff query; metadata + pending text continue in WorkManager after the app is backgrounded (text follows charging/battery setting) | `index/Indexer.kt`, `index/Workers.kt`, `ui/SearchViewModel.kt`, `ui/SearchScreen.kt` | `SearchIndexTest`, `IndexerRenameTest`, `ViewerInstrumentedTest` |
| F22 | Clean index scope | v0.4.1 | stable | Skips and prunes MediaStore directory rows, hidden folders/files (e.g. `.Shared`, `.wamocache`, `.Statuses`), temp/encrypted backup artifacts (`.tmp`, `.thumb`, `.crypt14`), and `Android/data` / `Android/obb`; plain-text extraction is limited to documented extensions (code/RTF/ICS not read) and stale unsupported text is cleared once | `index/IndexFilter.kt`, `index/Sweeper.kt`, `index/TextExtract.kt`, `index/Indexer.kt` | `IndexFilterTest` |
| F23 | Background text queue drains completely | v0.4.1 | stable | Text worker processes every pending 16-item extraction batch instead of stopping after the first batch; progress shows cumulative count; thermal pause retries | `index/Workers.kt`, `index/Indexer.kt` | manual device (29 pending → 0) |
| F24 | Pending text work follows battery setting | v0.4.2 | stable | Toggling "Read text on battery", pressing "Re-scan files now" or granting access replaces the unique `ll-text` worker (`ExistingWorkPolicy.REPLACE`) with the current charging constraint instead of keeping a stale charging-only request; status explains when remaining text needs charging or the toggle | `index/Workers.kt`, `ui/SearchViewModel.kt`, `ui/SearchScreen.kt` | manual (device) |

## Platform & engineering features

| ID | Feature | Since | Status | What it does | Code | Tests |
|----|---------|-------|--------|--------------|------|-------|
| E01 | Own inverted index (no FTS5) | v0.3.0 | stable | `lex` term dictionary + `post(term_id,col,media_id)` postings; prefix range scan; works on Android 17 SQLite (no FTS5) | `data/Search.kt`, `data/Token.kt` | `SearchLatencyTest`, `SearchIndexTest`, `TokenizerTest` |
| E02 | Ranking | v0.3.0 | stable | Name 3.0 / text 1.0 / meta 1.5 per matched term, +0.15 recent, +0.05 favourite; candidate cap 500 | `data/Search.kt` | `SearchIndexTest.rankingPrefersNameOverOcr` |
| E03 | Tokenizer | v0.3.0 | stable | NFKD, diacritic strip, lowercase, punctuation split, per-character CJK tokens, 64-char cap | `data/Token.kt` | `TokenizerTest` |
| E04 | Snippet / highlight engine | v0.3.0 | stable | Pure Kotlin, non-printing markers, strips control chars, preserves literal `«»` | `data/Highlight.kt` | `HighlightTest` |
| E05 | SQLite schema & migrations | v0.1.0 | stable | WAL, `synchronous=NORMAL` via `rawQuery` PRAGMAs (API 37 rule), additive migrations policy, version 4 (`ocr_box` v3, PDF `page` column v4) | `data/Db.kt` | `SearchIndexTest`, `ViewerInstrumentedTest` migration tests |
| E06 | Battery contract | v0.1.0 | stable | Event-driven only; bulk text charging-only by default; thermal pause; single-flight extraction; 12 newest items live; sweep throttles (15 min open, 6 h periodic) | `index/Indexer.kt`, `index/Workers.kt`, `index/Thermal.kt` | manual (device) |
| E07 | HyperOS / Android 17 compatibility | v0.3.0 | stable | Handles no-FTS5 SQLite, TEXT-bound params (`CAST`), no `resolveActivity`, `pm grant` + ddmlib install restrictions | `data/Search.kt`, `ui/SearchScreen.kt`, `tools/install.sh`, `tools/run-device-tests.sh` | device run on Xiaomi 14 (API 37) |
| E08 | Release hardening | v0.3.0 | stable | R8 + resource shrink, arm64-only, personal release key (`keystore/`, git-ignored), no network permissions | `app/build.gradle.kts`, `tools/gen-keystore.sh` | `tools/check.sh`, device smoke |
| E09 | Verification toolchain | v0.3.0 | stable | 41 JVM tests, 27 device tests (incl. 100k-row latency, DB size, viewer OCR/PDF boxes, multi-page match, PDF preview, migrations, highlight prefs, async viewer refresh), offline gate, docs-sync gate | `tools/check.sh`, `tools/run-device-tests.sh`, `tools/verify-offline.sh`, `tools/check-docs.sh` | itself |

## Measured budgets (device: Xiaomi 14, Android 17 / API 37)

| Metric | Budget | Measured |
|---|---|---|
| Search at 100k rows | p95 ≤ 50 ms | p50 8 ms, p95 34–36 ms (max 68–103 ms adversarial prefix) |
| Index size | ≤ 28 MB / 10k | 9.8 MB / 10k (97.5 MB for 100k) |
| Release APK | ≤ 25 MB | 20.1 MB (v0.3.0), 20.2 MB (v0.4.0) |
| Cold start (release) | — | 316 ms |
| Idle memory | — | ~163 MB PSS (ML Kit native model) |
| New file → name searchable | ≤ 300 ms (app open) | observed within one observer debounce (~1 s incl. scan) |
| Rename / metadata edit → reflected | ≤ 200 ms | single row UPDATE, no re-extraction (verified by test) |

## Planned / not built

| ID | Feature | Notes |
|----|---------|-------|
| P01 | Scanned-PDF OCR (page render → OCR) | P7 in `PLAN.md`; needs `PdfRenderer` pipeline |
| P02 | Office docs text (`.docx`, `.xlsx`) | name/metadata search works today; text extraction not implemented |
| P03 | CJK OCR model | +15–20 MB APK; decision pending (Latin-only today) |
| P04 | Semantic search (CLIP embeddings) | P8; opt-in, large download footprint |
| P05 | Video frame OCR / audio transcript | not planned |
| P06 | Favourite toggling in UI | `fav` column and `is:fav` filter exist, no UI to set it yet |
| P07 | GPS/location search + offline reverse geocode | EXIF GPS stored in `exif` table, not indexed/searchable |
| P08 | Baseline profiles | cold-start/scroll JIT warmup, see `docs/REVIEW.md` §5 |
| P09 | System search integration (AppSearch / launcher) | Android has no Spotlight; Jetpack AppSearch can publish indexed documents to system search/assistant, plus launcher shortcuts/share-target. Needs `androidx.appsearch` dependency, vendor support on HyperOS unverified; offline-safe (no network permission). Not built yet. |

## Deliberate non-goals

- Cloud sync, accounts, sharing the index — offline personal app.
- Play Store distribution — sideload only, `MANAGE_EXTERNAL_STORAGE` is core to universal file search.
- Network permission — never added; enforced by `tools/verify-offline.sh`.
