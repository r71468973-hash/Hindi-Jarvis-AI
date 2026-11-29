# Build and Install Instructions

This guide covers building the APK on GitHub (no Android SDK needed on your phone),
downloading it, and installing it. It also covers building locally if you prefer.

## Option A: Build on GitHub Actions (recommended)

The workflow `.github/workflows/build-apk.yml` builds a **debug APK** on an Ubuntu runner
with Java 21, the Android SDK (platform 35), and Gradle 8.9.

1. Push the project to a GitHub repository, with the code on the `main` branch.
2. Open the repository on GitHub and go to **Actions**.
3. Pick **Build Debug APK** in the left sidebar.
   - It runs automatically on every push to `main`.
   - To run it manually, click **Run workflow**, choose `main`, and click the green button.
4. Wait for the run to finish. A green check means the build succeeded.
5. Open the finished run, scroll to **Artifacts**, and download **Hindi-Jarvis-APK**.
   It is a ZIP file containing `app-debug.apk`.

> If the run is red, open the failed step and read the error. Check
> "Build debug APK" first. It shows Kotlin or Gradle errors with file names and line numbers.

## Option B: Download from your phone

You can also open the repository's Actions run in the phone's browser and download the
artifact. GitHub requires you to be signed in to download artifacts.

## Installing the APK on Android

1. Copy `app-debug.apk` to your phone, or download it there.
2. Open the file. Android will ask you to allow installs from this source. Allow it for
   your browser or file manager, then go back and tap **Install**.
   - Android 8+: Settings > Apps > Special app access > Install unknown apps.
3. Open **Hindi Jarvis AI** from the app drawer.
4. Grant the **Microphone** permission when asked. Voice is used only while you press the mic.

Debug builds are signed with the Android debug key. This is fine for personal use.
Play Store distribution needs a release-signed build, which is outside this guide.

## Option C: Build locally (optional)

Requirements:
- Android Studio (Koala or newer), or the command-line Android SDK
- JDK 21 (Android Studio's bundled JBR works)
- Android SDK Platform 35 and Build-Tools 35.0.0

Steps:

```bash
# 1. In the project root, create local.properties (not committed):
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 2. If gradlew is missing, generate the wrapper once (needs Gradle 8.9 installed):
gradle wrapper --gradle-version 8.9

# 3. Build the debug APK:
./gradlew assembleDebug            # Windows: gradlew.bat assembleDebug

# Output:
#   app/build/outputs/apk/debug/app-debug.apk
```

Or open the project folder in Android Studio and press **Run**.

## Versions used

| Component | Version |
|---|---|
| Android Gradle Plugin | 8.5.2 |
| Gradle | 8.9 |
| Kotlin | 2.0.21 (with Compose compiler plugin) |
| Compose BOM | 2024.10.01 |
| compileSdk / targetSdk | 35 |
| minSdk | 24 (Android 7.0) |
| Java (toolchain in CI) | 21 (bytecode target 17) |

## Troubleshooting

| Symptom | Fix |
|---|---|
| `SDK location not found` | Create `local.properties` with `sdk.dir=...` (local builds only; CI sets it up). |
| `Could not resolve ...` in CI | Re-run the job. This is usually a temporary network or repository issue. |
| `Unsupported class file major version` | Use JDK 21 for Gradle. |
| App says "Hindi voice not installed" | Install a Hindi voice: Settings > System > Languages/Text-to-speech > Google Text-to-speech engine > Install voice data. |
| App says offline speech unavailable | Download the offline speech pack for Hindi/English in the Google app's voice settings, or type commands. |
