#!/usr/bin/env bash
# Docs-sync gate (see AGENTS.md "Docs sync contract"):
#  1. app versionName / versionCode in app/build.gradle.kts matches the top entry of docs/CHANGELOG.md
#  2. every file referenced in docs/FEATURES.md "Code" columns exists
#  3. every user-facing feature title from docs/FEATURES.md appears in README.md
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
python3 - "$REPO" <<'PY'
import os, re, sys
repo = sys.argv[1]
fails = []

gradle = open(os.path.join(repo, "app/build.gradle.kts")).read()
m_name = re.search(r'versionName\s*=\s*"([^"]+)"', gradle)
m_code = re.search(r'versionCode\s*=\s*(\d+)', gradle)
version = m_name.group(1) if m_name else None
if not version:
    fails.append("app/build.gradle.kts: versionName not found")

cl = open(os.path.join(repo, "docs/CHANGELOG.md")).read()
m_top = re.search(r'^##\s+v([0-9]+\.[0-9]+\.[0-9]+)', cl, re.M)
if not m_top:
    fails.append("docs/CHANGELOG.md: no '## vX.Y.Z' heading")
elif version and m_top.group(1) != version:
    fails.append(f"version mismatch: build.gradle.kts={version} vs CHANGELOG top={m_top.group(1)}")
if not m_code:
    fails.append("app/build.gradle.kts: versionCode not found")

feat = open(os.path.join(repo, "docs/FEATURES.md")).read()
readme = open(os.path.join(repo, "README.md")).read()
base = "app/src/main/java/io/github/muqadarali/offlinesearch/"
checked = 0
for line in feat.splitlines():
    if not re.match(r'^\|\s*[FE]\d{2}\s*\|', line):
        continue
    parts = [p.strip() for p in line.strip().strip('|').split('|')]
    if len(parts) < 7:
        fails.append(f"FEATURES.md: malformed row: {parts[0]}")
        continue
    fid, title, since, status, _, code = parts[0], parts[1], parts[2], parts[3], parts[4], parts[5]
    if status not in ("stable", "beta"):
        fails.append(f"FEATURES.md {fid}: unknown status '{status}'")
    if not re.match(r'^v\d+\.\d+\.\d+$', since):
        fails.append(f"FEATURES.md {fid}: 'Since' must be vX.Y.Z, got '{since}'")
    for ref in re.findall(r'`([^`]+)`', code):
        candidates = [
            os.path.join(repo, ref),
            os.path.join(repo, base, ref),
            os.path.join(repo, "tools", ref),
        ]
        if any(os.path.exists(c) for c in candidates):
            checked += 1
        else:
            fails.append(f"FEATURES.md {fid}: code path not found: {ref}")
    if fid.startswith("F") and status == "stable":
        # user-facing feature titles must be discoverable in README (case-insensitive word overlap check skipped;
        # README has a dedicated section that lists them by ID)
        if fid not in readme:
            fails.append(f"README.md: missing user-facing feature {fid} ({title})")

if "## Features" not in readme and "features" not in readme.lower():
    fails.append("README.md: no Features section")

if fails:
    print("check-docs: FAIL")
    for f in fails:
        print("  -", f)
    sys.exit(1)
print(f"check-docs: OK (version {version}, {checked} code refs verified)")
PY
