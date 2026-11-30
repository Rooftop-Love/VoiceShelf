# VOICESHELF.md

VoiceShelf is a personal GPLv3 fork of [PaulWoitaschek/Voice](https://github.com/PaulWoitaschek/Voice) focused on enhanced Audiobookshelf integration and power-user features while preserving Voice's native Material 3 Expressive design and craftsmanship.

## Identity

- **App name**: `VoiceShelf` (`VoiceShelf [Debug]` for debug builds)
- **Package name (`applicationId`)**: `io.github.rooftoplove.voiceshelf`
- **Launcher icon**: Upstream waveform with `#B5123B` background (overridden in `app/`)
- **License**: GNU GPLv3 ([LICENSE.md](LICENSE.md))

## Language & Communication

- Always reply to the user in **Chinese**.
- Maintain UI strings in **English** (`values/`) and **Simplified Chinese** (`values-zh-rCN/`).

## Git & Upstream Sync Strategy

- `main` tracks `upstream/main` cleanly with zero custom commits.
- `voiceshelf` is the default branch where all custom development lives.
- Sync upstream updates by merging `main` into `voiceshelf` (`git fetch upstream && git merge upstream/main` on `main`, then `git merge main` on `voiceshelf`). Never rebase or force-push `voiceshelf`.

## Anti-Conflict Iron Rules

1. **Never modify upstream `AppDb` schema or Room database version.** Store all VoiceShelf settings, server fallback configs, and download state in independent DataStore JSON files under a `voiceshelf/` directory.
2. **Never add custom strings to upstream `core/strings/src/main/res/values/strings.xml`.** Doing so creates merge conflicts and breaks `LocaleConfigTest` (which enforces all 40+ locales). Put all VoiceShelf strings in dedicated `voiceshelf_strings.xml` files (`values/` and `values-zh-rCN/`).
3. **Override app branding resources in `:app`**, leaving upstream `:core:ui` and `:core:common` resource files untouched.
4. **Keep new feature code isolated** in dedicated files/packages whenever possible. Keep hooks in upstream files minimal and clearly marked with `// VoiceShelf:`.
5. **Do not delete upstream `.github/workflows/*.yml` files.** Disable unwanted upstream workflows via GitHub settings/CLI instead so upstream merges stay conflict-free.

## Design, Architecture & Verification

- Follow [.agents/skills/design/SKILL.md](.agents/skills/design/SKILL.md) and [.agents/skills/architecture/SKILL.md](.agents/skills/architecture/SKILL.md) for all new UI and module changes.
- Verify changes before committing:
  `./gradlew voiceUnitTest spotlessCheck :app:assembleFossRelease`

## Versioning & Releases

- Use semantic version tags `vX.Y.Z` (e.g. `v0.1.0`) for GitHub Releases and Obtainium tracking.
- Automated builds run via [.github/workflows/voiceshelf-release.yml](.github/workflows/voiceshelf-release.yml) using repository signing secrets.
