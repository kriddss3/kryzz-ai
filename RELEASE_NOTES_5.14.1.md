# Kryzz AI 5.14.1 · standalone preview

**Kryzz AI Preview 2** runs as `ai.daylight.assistant.preview2` on Android 9 or newer.
It has a separate icon label, storage and settings. Keep your existing Kryzz AI
installation. This build cannot overwrite it or import its private keys.

The new build type uses release code and resource shrinking and runs with
debugging off. A temporary Android debug certificate signs this preview only.
Its smaller standalone APK includes ARM64 and x86-64 so the same file can run
on phones and on the Android emulator. Build with `bash gradlew assemblePreview`.

Use **Tune → Voice → Gemini 4 Live** with your own eligible OpenRouter key.
See [voice setup and pricing](RELEASE_NOTES_5.14.0.md).

## Why a separate package?

Older debug builds and Preview 1 share a package ID but have different signing
certificates. Android rejects an update signed by a different key. A separate
package avoids this conflict. A generic installer parsing error alone cannot
identify the cause on a specific phone.

## Stable release

The normal release package remains `ai.daylight.assistant`. Only an APK signed
with the original production key can update v2.2. The preview certificate is
never used for stable builds.
