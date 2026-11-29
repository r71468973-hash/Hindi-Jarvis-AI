# Hindi Jarvis AI

A native Android (Kotlin, Jetpack Compose) voice assistant with an Iron Man-inspired blue HUD.
It speaks Hindi and English, works offline for core commands, and uses an AI backend
when online.

- **Package:** `com.agentic91.hindijarvis`
- **Min Android:** 7.0 (API 24) · **Target:** API 35
- **Languages:** Hindi (default) and English

## Features

**Voice**
- Microphone button with start and stop listening
- Speech recognition, preferring on-device recognition when available
- Hindi and English spoken replies (Android TextToSpeech with installed device voices)
- Live partial transcript, clear error messages, and microphone permission handling

**Works offline**
- Current time and date, in Hindi or English
- Calculator: `12 + 8`, `5 * (3 - 1)`, `2^10`, `गुणा`, `बटा`, and similar words
- Open supported apps: "YouTube खोलो", "open WhatsApp"
  (YouTube, WhatsApp, Chrome, Google Maps, Gmail, Calculator, Settings)
- Greetings, help, and thanks
- A typed command box works when voice recognition is unavailable

**Online AI**
- Hindi conversational AI with the last 12 turns as context
- Talks to *your* backend over HTTPS using an OpenAI-compatible chat API
- Handles timeouts, auth errors, rate limits, and offline states with clear messages

**Interface**
- Animated circular voice visualizer with glow, listening and speaking states
- Online/offline indicator, chat history, clear-chat, and a Settings screen

## Project layout

```
hindi-jarvis-ai/
├── app/                         Android app (Kotlin + Compose)
│   └── src/main/java/com/agentic91/hindijarvis/
│       ├── MainActivity.kt
│       ├── AppLanguage.kt
│       ├── data/                Settings storage, chat model
│       ├── logic/               Calculator, offline command processor
│       ├── net/                 Backend client, online check
│       ├── voice/               Speech input, text-to-speech
│       ├── viewmodel/           App state and orchestration
│       └── ui/                  Screens, voice orb, theme
├── backend/                     Node.js OpenAI-compatible proxy (no npm deps)
├── .github/workflows/build-apk.yml   CI: builds the debug APK
├── BUILD_INSTRUCTIONS.md        Build, download, install
└── BACKEND_SETUP.md             Deploy the backend, configure the app
```

## Quick start

1. **Build the APK:** push to `main` and download **Hindi-Jarvis-APK** from the GitHub
   Actions run. See [BUILD_INSTRUCTIONS.md](BUILD_INSTRUCTIONS.md).
2. **Install it** on your Android phone and grant microphone permission.
3. **Use offline features right away**, for example "समय क्या है" or "12 + 8".
4. **Enable AI (optional):** deploy the backend and enter its HTTPS URL in Settings.
   See [BACKEND_SETUP.md](BACKEND_SETUP.md).

## Security and privacy

- **No provider API keys in the app.** Keys live only in the backend's environment.
- **Minimal permissions:** `RECORD_AUDIO`, `INTERNET`, `ACCESS_NETWORK_STATE`.
  No contacts, SMS, files, location, or storage.
- **No package-list access.** Only the apps listed in the manifest `<queries>` can be opened.
- **Audio is captured only while you press the mic.**
- **Cleartext HTTP is disabled.** The app only talks to HTTPS endpoints.
- Chat history lives in memory and is cleared when the app closes. Settings
  (backend URL, model, optional token) are stored in private app storage.

## Notes and limits

- Offline Hindi speech recognition depends on the offline speech pack on your device.
  If it is missing, use the text box.
- Hindi speech output needs a Hindi voice installed in the device's text-to-speech settings.
  Without one, the app speaks English and tells you so.
- Opening apps uses their package names. If an app has a different package name on your
  device, the app reports that it is not installed.
- This is a debug build. A Play Store release needs a signed release build.
