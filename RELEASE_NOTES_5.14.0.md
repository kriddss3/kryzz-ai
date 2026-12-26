# Kryzz AI 5.14.0 · build 111

## Gemini 4 Live voice preview

In **Tune → Voice**, enable **Gemini 4 Live · Alpha** and choose a preset.
Open **Voice** from Home or chat, allow microphone access and wait for Listening.
Pause to hear a spoken reply. Speak over a reply to interrupt. Tap the middle
button to mute or unmute. Close the session before changing voices. Turn Live
off to return to your previous voice configuration.

Kryzz uses your encrypted OpenRouter key for the model catalog and a direct
WebSocket to `google/gemini-4-live`. The picker favors 12 [Google Live
presets](https://docs.cloud.google.com/gemini/platform/models/live-api/configure-language-voice).
An enumerated catalog limits the choices to IDs available to your key. When
the catalog omits the list, the picker uses the documented Google presets.
A provider rejection ends the session. There is no automatic paid retry.

## Privacy and cost

- The microphone streams to Google through OpenRouter while unmuted, including
  during replies. Mute substitutes silence. Closing or leaving Voice disconnects.
- Each connection starts fresh. No saved chat, tools, web searches, audio files
  or generated assistant transcript. **Show my words** optionally displays your
  own temporary captions. Classic Voice, read-aloud and dictation stay separate.
- Requires an eligible global key, realtime access and enough credit for the
  session hold. EU in-region routing is unavailable. Quotas may apply.
  Approximate [rates](https://openrouter.ai/google/gemini-4-live) in USD per
  million tokens are $3 audio input, $12 audio output, $0.75 text input and
  $4.50 text output. Check current pricing before use. The Run cost cap
  does not apply to Voice.
- [OpenRouter realtime guide](https://openrouter.ai/docs/guides/overview/multimodal/realtime)

## Installation

The debug build installs separately as `ai.daylight.assistant.debug` and
has its own settings and keys. An existing debug build needs the same signing
certificate for an in-place update. Back up your data before changing installs.
An unsigned release APK requires the original release signing key before it can
upgrade the stable app. This source preview does not change the published v2.2 APK.
