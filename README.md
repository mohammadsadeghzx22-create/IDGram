# IDGram

Android project built with Kotlin and Gradle.

## Upload the app source

Upload the contents of the extracted `IDGram` project folder to the repository root. The root should contain:

- `settings.gradle.kts`
- `build.gradle.kts`
- `gradle.properties`
- `app/`

Keep the repository's `.github/workflows/android.yml` workflow. If the uploaded archive contains another copy of that workflow, do not overwrite the one already in this repository.

## Build APK

1. Open the **Actions** tab.
2. Select **Build IDGram APK**.
3. Choose **Run workflow** (or push source files to `main`).
4. Open the completed run and download the `IDGram-debug` artifact.

The APK is a debug build for testing, not a Play Store release.

## Credentials

Keep this repository private while it contains Telegram API configuration. Do not publish API credentials in a public repository. Never commit Telegram login codes, passwords, session files, or signing keys.
