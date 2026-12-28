# Contributing

Thanks for helping improve **Offline Search**. This is a small, privacy-first project, so the
rules are simple.

## How to contribute

1. **Discuss first** for anything bigger than a typo fix — open an issue describing the problem
   and your proposed change. This avoids wasted work.
2. **Fork and branch** off `main` (`fix/…`, `feat/…`, `docs/…`).
3. **Follow the contract in [`AGENTS.md`](AGENTS.md)** — it applies to humans too: keep the
   docs (`README.md`, `docs/FEATURES.md`, `docs/CHANGELOG.md`) in sync with the code, and run
   `tools/check.sh` (JVM tests + build + docs gate) before you open a pull request.
4. **Open a pull request** against `main` and fill in the template.

## Ground rules

- `main` is protected: **all changes go through pull requests**. Direct pushes, force pushes and
  history rewriting are rejected.
- One topic per pull request; keep the diff reviewable.
- New behaviour needs a test (JVM test in `app/src/test`, instrumented test in `app/src/androidTest`
  only if it genuinely needs a device).
- **Privacy is non-negotiable**: the app must never gain the `INTERNET` permission, must never send
  data off the device, and must not add analytics or tracking SDKs.
- Never commit keystores, `keystore.properties`, `local.properties`, APKs, databases or
  screenshots containing personal data.
- By contributing you agree that your contributions are licensed under the project's
  [MIT License](LICENSE).

## Reporting bugs

Open an issue and include: device model, Android version, app version, steps to reproduce, and
expected vs. actual behaviour. **Do not attach personal files or screenshots showing private
content.**

## Releases

Releases and version tags are cut by the maintainer only. Version numbers follow
`docs/CHANGELOG.md` (top section must match `versionName` in `app/build.gradle.kts`).
