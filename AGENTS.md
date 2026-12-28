# AGENTS.md — contract for coding agents

Read this before touching code. It is the entry point; `docs/PLAN.md` holds design rationale.

## Project in one paragraph

**Offline Search** — Android app (sideload, no Play Store) for HyperOS devices (Android 15/16).
Offline universal search over on-device files: OCR text of images, text of `.txt` and `.pdf`, plus filename,
path, MIME, size, dates, EXIF. Own SQLite inverted index (`lex`/`post` plain tables — Android 17
system SQLite has no FTS5) maintained live from `MediaStore` observers so new files and
renames/metadata edits are searchable immediately. **No `INTERNET` permission, ever.**

## Repo map

```
AGENTS.md               this file (rules for agents, docs sync contract)
README.md               human setup + friendly feature list + device install (adb, HyperOS)
PLAN.md                 design, data model, perf budgets, phase list, open decisions
docs/FEATURES.md        feature catalogue — single source of truth, kept in sync with code
docs/CHANGELOG.md       release history + feature versioning (top section == app versionName)
docs/REVIEW.md          review findings, skills audit, device validation numbers
tools/                  dev scripts (env setup, install, device tests, offline + docs gates)
app/
  build.gradle.kts      module config (minSdk 33, compile/target 35)
  src/main/AndroidManifest.xml
  src/main/java/io/github/muqadarali/offlinesearch/
    App.kt              Application + manual DI graph (AppGraph)
    data/               Db.kt, Models.kt, Search.kt   (schema, DTOs, query parser + search repo)
    index/              ContentKey.kt, Indexer.kt, Sweeper.kt, TextExtract.kt, Observer.kt, Workers.kt
    ui/                 MainActivity.kt, SearchScreen.kt, SearchViewModel.kt, Theme.kt
  src/test/             JVM unit tests (query parser, FTS escaping, snippet, content key)
  src/androidTest/      device tests (instant-reflect contract, latency, DB size)
```

## Build / verify commands

Toolchain (no Homebrew): JDK 21 at `~/tools/jdk21`, Gradle 8.14.3 at `~/tools/gradle-8.14.3`,
Android SDK 35 at `~/tools/android-sdk` (`local.properties` points there). `./gradlew` works once
the wrapper distribution is cached. `tools/setup-env.sh` installs all of it with resumable
downloads (network here is slow/flaky — never depend on a single-shot download).

```bash
tools/check.sh                        # THE gate: debug+release build, 39 JVM tests, androidTest
                                      # compile, offline-permission check, APK size line
./gradlew :app:testDebugUnitTest      # 39 JVM tests, ~5s, no device
tools/run-device-tests.sh             # 27 instrumentation tests on the phone (adb install +
                                      # am instrument; HyperOS rejects gradle's install session)
tools/install.sh                      # release build + adb install + appops + battery whitelist
tools/verify-offline.sh [apk]         # fails if INTERNET/ACCESS_NETWORK_STATE merged back in
tools/gen-keystore.sh                 # once: personal release key (keystore/, git-ignored)
tools/setup-env.sh                    # only when ~/tools is missing
```

Device: Xiaomi 14 (`23116PN5BC`), Android 17 / **API 37**, HyperOS 4.0, arm64.

Run `tools/check.sh` before claiming done (includes `tools/check-docs.sh`: version/CHANGELOG match,
every feature code path exists, every user-facing feature is listed in README). If the device is
not connected, say so and stop at "JVM tests + build pass"; never claim on-device behaviour was
verified.

## Docs sync contract (MANDATORY — every session, every change)

Docs are part of the deliverable. **Docs drift is a bug.** Start of session: read this file and
`docs/FEATURES.md`. End of session: `tools/check.sh` must pass (it runs `tools/check-docs.sh`).

| If you change… | You MUST update |
|---|---|
| user-visible behaviour, or add/remove a feature | `docs/FEATURES.md` (row + `Since` version + code paths + tests) **and** `README.md` Features list (friendly wording + `[Fxx]`/`[Exx]` tag) |
| anything shipped | `docs/CHANGELOG.md` — add bullets under the new/top version |
| app version | `app/build.gradle.kts` `versionName` + `versionCode` **and** `docs/CHANGELOG.md` heading (must match, gate-enforced) |
| schema, pipeline, battery rules, permissions, budgets | `PLAN.md` (§5 schema, §8 search, §16 battery) + `docs/FEATURES.md` if user-visible |
| perf/footprint numbers measured on device | `docs/FEATURES.md` "Measured budgets" + `docs/REVIEW.md` |
| review findings resolved | `docs/REVIEW.md` (status column) |
| roadmap item built | move it from `FEATURES.md` "Planned" to the table with `Since` version |

### Versioning policy

- SemVer `0.x`: new feature or notable behaviour change → bump minor (`0.3.0 → 0.4.0`);
  fixes/docs-only → bump patch (`0.3.0 → 0.3.1`).
- Every bump: `versionCode + 1`, `versionName`, `docs/CHANGELOG.md` new top section with date and
  feature IDs, `git tag -a vX.Y.Z`.
- `docs/FEATURES.md` rows carry the version they first shipped (`Since vX.Y.Z`). Never rewrite
  history: a changed behaviour gets the new version in its own row/note, CHANGELOG records the change.
- Planned features live in `FEATURES.md` "Planned" table with a `Pxx` ID until built.

### Adding a feature (checklist)

1. Implement code + tests (JVM for pure logic, device test for DB/index/UI behaviour).
2. `docs/FEATURES.md`: add row (ID, title, `Since`, status, what, code paths, tests) — or promote `Pxx`.
3. `README.md`: add one friendly bullet with the `[Fxx]` tag.
4. `docs/CHANGELOG.md`: bullets under the new version; bump `versionName`/`versionCode`.
5. Update `PLAN.md` if the design/data model/battery contract changed; `docs/REVIEW.md` for review items.
6. `tools/check.sh` (runs docs gate + build + tests + offline gate), then commit + tag.

## Non-negotiable invariants

1. **No `INTERNET` permission.** Adding it breaks the offline guarantee. If a library needs it (e.g. unbundled
   ML Kit), replace the library. WorkManager merges `INTERNET` + `ACCESS_NETWORK_STATE` into the
   manifest — they are stripped with `tools:node="remove"`; `tools/verify-offline.sh` fails the
   build if they come back.
   **No SQLite FTS modules:** Android 17's system SQLite has no FTS5 (`no such module: fts5`).
   Search uses our own `lex`/`post` inverted index written in plain SQL (`Tokenizer`,
   `SearchIndex`, `SearchRepo`). Do not reintroduce FTS.
   **SQLite + API 37:** PRAGMAs return rows, so run them with `rawQuery` (see `Db.pragma`).
   `rawQuery` binds parameters as TEXT: cast numeric params with `CAST(? AS INTEGER)` in SQL.
2. **Changes must be transactional.** Any write to `media` / `search_fts` / `exif` happens inside one SQLite
   transaction. `search_fts.rowid == media.id`; an FTS row must never exist without its `media` row.
3. **Identity rules.** `media.id` = MediaStore `_ID` (stable across rename/move). `content_key` = xxhash64 of
   first 64KB + file size (stable across copy/rename). Renames/moves must **never** trigger re-extraction of text;
   copies must reuse `text_cache` by `content_key`.
4. **Metadata first, text later.** A new item must be searchable by name/metadata within the same app-foreground
   pass, before text extraction runs. Never block search on OCR/PDF parsing.
5. **Single writer.** All writes go through `Indexer`'s single-threaded actor. Do not open write transactions from
   UI/observer/worker code directly.
6. **Battery budget.** No polling loops, no `AlarmManager` repeats, no wakelocks. Work is event-driven
   (`ContentObserver`) or `WorkManager` with constraints. Bulk text extraction: `requiresCharging` unless the user
   enabled the on-battery toggle; always `requiresBatteryNotLow`; stop when
   `PowerManager.currentThermalStatus >= THERMAL_STATUS_MODERATE`. Text extraction concurrency = 1.
7. **All SQL is parameterized.** Every user query goes through `Fts.escapeTerm` + quoted-prefix terms. Filters
   (`type:`, `after:`, …) map to fixed SQL fragments with bound args — never string-concatenated user input.
8. **Bounded memory.** Decode bitmaps with `ImageDecoder` + `setTargetSize(longEdge ≤ 1600)` +
   `ALLOCATOR_SOFTWARE` (ML Kit crashes on hardware bitmaps). Cap extracted text at 32k chars. Close streams.
9. **No blocking on main thread.** Any DB/file/cursor work runs on `Dispatchers.IO`; UI reacts via `StateFlow`.
10. **Migrations are additive.** Bump `Db.VERSION` and add a migration branch; never drop user data in
    `onUpgrade`. Bumping `TextExtract.ENGINE_VER` triggers lazy re-extraction (rows whose `engine_ver` differs).

## Code conventions

- Kotlin only, 4-space indent, no wildcard imports, `internal` by default, no reflection, no DI framework.
- No new dependencies without checking APK size impact (target ≤25MB) and offline behaviour. Increment
  `docs/PLAN.md` §7 if the budget changes.
- Compose UI: Material3, no XML layouts. One screen.
- Coroutines: `SupervisorJob` app scope in `AppGraph`; workers use `CoroutineWorker`.
- Logging: `android.util.Log` with tag `Offline Search`; never log file paths at info level in release.
- Comments: only for non-obvious invariants or SQLite quirks. No commented-out code.

## Agent guardrails continued (docs)

- Treat `docs/FEATURES.md` as code: an unreferenced feature (no row, wrong `Since`, dead code path)
  fails `tools/check-docs.sh`.
- Docs-only changes still need `tools/check-docs.sh` to pass; commit type `docs:`.
- Never hand-edit the measured numbers in `FEATURES.md` without re-running
  `tools/run-device-tests.sh` / measuring on device; cite the version and date in `CHANGELOG.md`.
- When in doubt which doc to touch: grep for the class name across `docs/`, `PLAN.md`, `README.md`.

## Performance budgets (do not regress)

| Metric | Budget |
|---|---|
| Search end-to-end, 100k rows | p95 ≤ 50 ms (measured on device: p50 8ms, p95 34-36ms) |
| Rename/metadata change reflected | ≤ 200 ms |
| New photo name searchable | ≤ 300 ms |
| New photo OCR searchable | ≤ 2 s (app foreground) |
| DB size per 10k images | ≤ 28 MB (measured 100k synthetic rows: 97.5MB ≈ 9.8MB/10k) |
| APK size | ≤ 25 MB |
| Text extraction concurrency | 1 (charge-only bulk) |

## Agent guardrails

- Commits: conventional (`feat:`, `fix:`, `chore:`, `docs:`, `test:`), one logical change per commit.
- Do not commit `local.properties`, keystores, APKs, `*.db`, screenshots with personal data, or device paths.
- Do not rewrite `docs/PLAN.md` decisions silently — record changes in its changelog at the bottom.
- Never print/commit the user's file listings, photo names, EXIF, or GPS data from device tests.
- If the phone is not connected, say so and stop at "compiles + unit tests pass".
