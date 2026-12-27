# IDGram

Android project built with Kotlin, Gradle and TDLib 1.8.73.

## Telegram numeric-ID links

IDGram registers the Android deep link format:

```text
tg://openmessage?user_id=8956635406
```

When Android routes this link to IDGram, the app extracts the numeric ID and checks it against the currently signed-in account's TDLib peer database. A full link can also be pasted into the search field.

**Important limitation:** this is not a global Telegram ID search. For regular user accounts, TDLib's `getUser` reads locally known user data. Telegram requires a valid account-specific peer access hash to interact with a user; a numeric ID alone cannot be used to discover any arbitrary account. The profile may therefore resolve only when Telegram has already made that peer known to the signed-in account (for example through existing chats, contacts, groups or other legitimate interactions). Installing an older TDLib build does not remove this server-side restriction.

References:
- [TDLib getUser](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1get__user.html)
- [Telegram peer database and access hashes](https://core.telegram.org/api/peers)

## Build APK

1. Open the **Actions** tab.
2. Select **Build IDGram with TDLib 1.8.73**.
3. Choose **Run workflow** (or push source files to `main`).
4. Open the completed run and download the `IDGram-debug` artifact.

The APK is a debug build for testing, not a Play Store release.

## Source archive

The source archive is kept in the repository. The build workflow extracts it, upgrades the TDLib engine to 1.8.73 for current Telegram authorization/protocol compatibility, keeps the existing app UI and legacy search implementation, applies the Android compatibility patch, and compiles the APK.

## Credentials

Do not publish Telegram API configuration without understanding Telegram's API terms. Never commit Telegram login codes, passwords, session files, or signing keys.
