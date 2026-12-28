# Offline Search

<img src="design/icon-preview.png" alt="Offline Search icon" width="96" align="right" />

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-13%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![No network](https://img.shields.io/badge/network-none-0F766E)](app/src/main/AndroidManifest.xml)
[![PRs welcome](https://img.shields.io/badge/PRs-welcome-1E3A8A)](CONTRIBUTING.md)

Offline full-text search for your Android phone — private, on-device, nothing ever leaves your phone.
Search the **text inside your images (OCR), `.txt` files and `.pdf` text**, plus filename, folder,
MIME type, size, dates and camera EXIF. Everything is indexed on-device and stays on-device:
the app has **no `INTERNET` permission**.

## Features

Everything below is `v0.4.2`; core search was verified on a Xiaomi 14 (Android 17 / HyperOS 4). Viewer features F17–F21 are **beta**: device data path is tested, UI tap automation is still pending.
Full catalogue with code pointers, tests and plans: [`docs/FEATURES.md`](docs/FEATURES.md).

### Find things by what is *in* them

- **Text in photos & screenshots** — on-device OCR (bundled ML Kit model, works offline) · [F01]
- **Text in PDFs** — extracts the PDF text layer (first 60 pages, ≤50 MB) · [F02]
- **Text in plain files** — `.txt`, `.md`, `.csv`, `.log`, `.json`, `.xml`, `.html`, `.htm` · [F03]

### Find things by what they *are*

- **Name, folder, type, size, date** — every visible photo, video, audio file and document · [F04]
- **Camera details** — make, model, lens, aperture, shutter, ISO, focal length · [F05]
- **Filters in the search box** — `type:image`, `type:doc`, `ext:pdf`, `path:DCIM`,
  `after:2025-04`, `before:2025-06-01`, `size:>5mb`, `is:fav`, `has:text` · [F11]
- **Fuzzy names** — `myvacation` finds `My_Vacation-2025.jpg` · [F12]

### Instant and always in sync

- **New file = instantly searchable** — live MediaStore observer, no waiting for a scan · [F06]
- **Rename, move, edit metadata → reflected immediately** — and text is reused, never re-OCR'd · [F07]
- **Delete → gone from results immediately** · [F08]
- **Copies share one OCR result** — same bytes, same cached text · [F09]
- **Search-as-you-type** with highlighted matches in names and text snippets · [F10]

### Made to be nice to your phone and your privacy

- **Battery friendly** — event-driven (no polling), bulk OCR only while charging by default,
  one extraction at a time, pauses when the phone gets warm · [E06]
- **100% offline** — the app has *no* `INTERNET` permission at all; enforced by a build gate · [F16]
- **Tiny footprint** — ~10 MB index per 10k files, 20 MB APK, arm64 only · [E08]
- **Fast** — 100k rows: search median 8 ms, p95 ~35 ms · [E01]
- **Open / share results**, detail view with metadata, permission + battery onboarding · [F13] [F14]
- **In-app viewer** — tap a result to open photos, rendered PDF pages and text right inside the app · [F17]
- **Search hits highlighted in place** — OCR boxes drawn on photos, every match highlighted in the full text, with a match count · [F18]
- **Full text, copy/extract** — selectable extracted text and one-tap Copy text (raw text, no markers) · [F19]
- **Configurable highlight colour** — Yellow default plus palette choices in Settings · [F20]
- **First-run index builds itself** — starts on permission grant, shows progress, keeps working in the background via WorkManager · [F21]
- **Clear status** — indexing progress, and real errors instead of silent "no results" · [F15]
- **Clean index only** — skips hidden app folders (e.g. WhatsApp `.Shared`), temp/encrypted backup junk, MediaStore directory rows and code/RTF files · [F22]
- **Background text indexing finishes** — drains every pending batch; the pending count clears instead of sticking · [F23]
- **Text backlog follows the battery setting** — toggling "Read text on battery" or pressing "Re-scan files now" replaces stale waiting work; status tells you when text is waiting for a charge · [F24]

## Screenshots

<p align="center">
  <img src="docs/screenshots/search-highlight.jpeg" alt="Viewer showing highlighted OCR matches on a screenshot" width="320" />
  <img src="docs/screenshots/extracted-text.jpeg" alt="Extracted text with match count, Copy text, Open file and Share actions" width="320" />
</p>

## Download & install (Android)

Get the signed APK from [GitHub Releases](https://github.com/muqadar-ali/android-offline-search/releases/latest).
No source build is needed.

- **Requirements** — Android 13+, arm64 phone, ~20 MB APK.
- **Install** — open the downloaded APK on the phone, allow "Install unknown apps" for your browser or
  files app if Android asks, then tap **Install**.
- **First launch** — grant Photos & videos (or All files) when prompted. Metadata search works
  immediately; OCR/PDF text indexes in the background. Bulk text extraction waits for charging by
  default (see [First-run indexing and low battery](#first-run-indexing-and-low-battery)).
- **No network** — the APK has no `INTERNET` or `ACCESS_NETWORK_STATE` permission. Everything stays
  on the phone.

### Verify the download

Every release is signed with the same certificate. Certificate SHA-256 fingerprint:

```text
50:98:BC:61:04:15:04:D2:27:61:8E:A5:53:2B:5E:2B:BB:8B:75:2C:03:29:4C:0A:C0:E3:0F:0B:86:D2:13:EC
```

Each release attaches `SHA256SUMS` for the APK. Download both files into one folder and run
`shasum -a 256 -c SHA256SUMS` (macOS/Linux) or `sha256sum -c SHA256SUMS`. The command must end with
`OK`. You can also inspect the signer yourself with
`apksigner verify --verbose --print-certs <apk>`.

## Docs map

| File | What |
|---|---|
| [`docs/FEATURES.md`](docs/FEATURES.md) | every feature: what it does, since which version, code paths, tests, budgets, planned items |
| [`docs/CHANGELOG.md`](docs/CHANGELOG.md) | release history mapped to feature IDs |
| [`docs/REVIEW.md`](docs/REVIEW.md) | review findings, Android-skills audit, device validation results |
| [`docs/RELEASING.md`](docs/RELEASING.md) | public release assets, verification, and private signing-key rules |
| [`PLAN.md`](PLAN.md) | design: data model, pipeline, battery contract, phases |
| [`AGENTS.md`](AGENTS.md) | rules for agents: invariants, budgets, **docs sync contract** |

## Repo layout

```
AGENTS.md               rules for coding agents (invariants, budgets, docs sync contract)
PLAN.md                 design doc: data model, pipeline, perf budgets, phases, battery contract
docs/FEATURES.md        feature catalogue (single source of truth, kept in sync with code)
docs/CHANGELOG.md       release history / feature versioning
docs/REVIEW.md          review + device-validation log
app/                    Android app (Kotlin, Compose, SQLite, WorkManager, ML Kit, PdfBox)
tools/setup-env.sh      install JDK 21 + Gradle + Android SDK 35 (resumable downloads)
tools/check.sh          gate: builds, JVM tests, androidTest compile, offline + docs checks
tools/run-device-tests.sh  27 instrumentation tests on the phone (HyperOS-safe install path)
tools/install.sh        signed release build + adb install + appops + battery whitelist
tools/check-docs.sh     docs-sync gate (version, feature code refs, README coverage)
tools/verify-offline.sh fails if the APK asks for INTERNET / network state
tools/gen-keystore.sh   creates the personal release key (git-ignored)
```

## Setup (first time)

```bash
tools/setup-env.sh                    # JDK 21 + Gradle 8.14.3 + Android SDK 35 (resumable downloads)
tools/check.sh                        # build debug+release, JVM tests, androidTest compile,
                                      # offline check, APK size
```

`local.properties` (git-ignored) is created by `setup-env.sh` with `sdk.dir=...`.
Toolchain lives in `~/tools/{jdk21,gradle-8.14.3,android-sdk}` (no Homebrew needed).

## Tests

| Layer | Command | What it proves |
|---|---|---|
| JVM unit tests (41) | `./gradlew :app:testDebugUnitTest` | query parser, tokenizer (diacritics/CJK), highlight/snippet/all-match markers, viewer token/box/copy logic, content-key stability, metadata blob, index filter/plain-text scope |
| Instrumented tests (27) | `tools/run-device-tests.sh` | real device: OCR of a generated PNG, PDF text, txt, inverted-index hits, ranking, filters, rename without re-extraction, delete, hostile queries, fuzzy fallback, 100k-row latency budget, viewer full text/copy, OCR box persistence/matching, PDF multi-page match mapping, PDF preview render, highlight prefs, async viewer refresh, DB v2→v4/v3→v4 migrations |
| Offline gate | `tools/verify-offline.sh` | built APK has **no** INTERNET / ACCESS_NETWORK_STATE permission |
| Build | `tools/check.sh` | debug + release (R8) + androidTest all compile |

Note: `./gradlew connectedDebugAndroidTest` fails on HyperOS with `INSTALL_FAILED_USER_RESTRICTED`
(it rejects Gradle's install session); `run-device-tests.sh` installs the APKs with plain
`adb install` and invokes the runner directly.

## Install from source (dev)

For contributors and device testers. Normal users should use **Download & install** above.

Plug the phone in with USB debugging on, then:

```bash
tools/install.sh
```

That installs the APK and grants (via `adb`): all-files access (`MANAGE_EXTERNAL_STORAGE`),
photo/video read, notifications, and doze whitelist. Then do once in HyperOS UI:

- Settings → Apps → Offline Search → **Autostart = ON**
- Settings → Apps → Offline Search → **Battery saver = No restrictions**

See `docs` in `PLAN.md` §9 for why each permission is needed.

### First-run indexing and low battery

A new install starts with an **empty index** and rebuilds it on the phone. Metadata (names,
folders, dates, size) is indexed first, then text inside PDFs, photos/screenshots and plain files:

- The app in the foreground reads the **12 newest** text files immediately (live path).
- The rest is queued to a battery-friendly WorkManager job. By default it runs **only while
  charging**, and always requires the battery to be **not low** (and the phone not thermally
  throttled). If the battery is low, both the initial sweep and text extraction wait until the
  phone is charged — search still matches filenames/metadata meanwhile.
- On a fresh install at low battery you may see nothing for a text-only search until the phone is
  charged and the pending-text counter in the app drains. The app shows
  “Text indexing pending — N files waiting. Charge the phone or turn on "Read text on battery" in
  settings to read them.” You can also enable **Settings → Read text on battery**, which replaces
  the pending work immediately with on-battery extraction (still subject to low-battery/thermal
  guards).

Reinstalling does **not** create duplicate storage: the app keeps one private SQLite database
(`offlinesearch.db`) inside its app data directory, with no copies in shared storage and
`allowBackup=false`. `adb install -r` with the same key keeps that database; an uninstall or a
signature change wipes it, so the next install starts from an empty index again and must rebuild
text extraction (which is why a freshly installed app can seem to “miss” words the old install
found). Repeated sweeps upsert by MediaStore id and never duplicate rows.

## How it works (short version)

1. `Sweeper` reads visible `MediaStore.Files` rows (all volumes) → `Indexer` upserts metadata into SQLite.
2. `ContentObserver` on `MediaStore.Files` fires on new/renamed/edited/deleted files → the changed
   row is re-read and upserted → FTS index updated in the same transaction.
3. Text extraction (OCR / PDF / txt) runs right after the metadata row exists, single-flight, and
   the result is cached by `content_key` (size + hash of first 64KB) so copies and renames reuse it.
4. `SearchRepo` scans the `lex`/`post` inverted index (own plain-table index; Android 17 SQLite
   has no FTS5), ranks name 3.0 / text 1.0 / meta 1.5 + recency 0.15 + favourite 0.05, and
   `Highlight` builds the marked snippets shown in the list.

## Known limitations (v1)

- Office files (`.docx`, `.xlsx`) are searchable by name/metadata only (text extraction later).
- Scanned PDFs (no text layer) are not OCR'd yet.
- OCR model is Latin script only (CJK model adds ~15–20 MB APK if needed).
- Videos are indexed by name/metadata only.

## Status

- **Verified on device** (Xiaomi 14, Android 17 / API 37, HyperOS 4.0):
  - 41 JVM tests pass (v0.4.1); 27 instrumentation tests passed at v0.4.0 (v0.4.1 androidTest compiles; full device suite re-run was blocked by the locked phone screen).
  - 100k synthetic rows: DB 97.5 MB (~9.8 MB / 10k), search p50 8 ms, p95 34–36 ms.
  - Real library (820 visible files; 1,924 raw MediaStore rows before v0.4.1 cleanup):
    384 OCR and 48 PDF texts extracted (no plain TXT in this library); hidden/temp/directory and raw RTF/ICS text removed, pending 0.
  - Release APK (R8, personal key): 20.1 MB at v0.3.0, arm64, no INTERNET/ACCESS_NETWORK_STATE,
    cold start 316 ms, 0 crashes, thermal status 0 while charging OCR ran.
- **Key device finding**: Android 17 system SQLite has **no FTS5**. Search now uses our own
  plain-table inverted index (works on any SQLite).
- Reviews recorded in [`docs/REVIEW.md`](docs/REVIEW.md) (general + Android-skills audit,
  both in-process because subagent API calls timed out).

## Contributing

Bug reports and pull requests are welcome — see [`CONTRIBUTING.md`](CONTRIBUTING.md).
`main` is protected: every change goes through a pull request. The app must stay fully offline
(no `INTERNET` permission, no analytics) — that will not change.

## License

[MIT](LICENSE) © 2026 muqadar-ali
