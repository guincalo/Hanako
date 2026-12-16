# Hanako 🌸

Hanako is an unofficial Telegram client for Android. It keeps Forkgram Classic’s familiar interface and adds a few ways to make chats feel more like yours.

## What’s different

- **Classic look:** Hanako light and Rin dark themes, with an optional OLED-black look.
- **More control over chats:** Ghost Mode, per-chat exceptions, and confirmation before sending selected media or starting a call.
- **Local tools:** Keep selected deleted or edited messages, open saved chats offline, and export saved history as HTML or JSON.

Open **Settings** and search for **Hanako** to find the options. Ghost Mode isn’t an anonymity guarantee: check which actions the toggles cover before relying on them.

**In development, not in 2.05:** Telegram sponsored ads are hidden by default. Change this for each account in **Hanako → Appearance & chats → Hide sponsored ads**. Ordinary posts and Telegram’s own ad preference are unchanged.

## Download

**Treat [Hanako 2.05](https://github.com/guincalo/Hanako/releases/tag/v2.05) as a preview.** The APK is for arm64-v8a. A build passed CI, but device testing and upgrades for the distributed APK have not been verified. Keep a working client available and back up your session securely before upgrading. Keep session backups private.

Download the APK and its matching `.sha256` file from the same release. The checksum verifies file integrity; it doesn’t tell you whether the APK has been tested. If Android rejects an upgrade, don’t uninstall just to get past the warning: first confirm the app and signing certificate match and that you can recover your account.

## Feedback and diagnostics

Passive diagnostics are **off by default**. If you opt in, Hanako can send feature counts, feature settings, error details, app and Android versions, device model, and a random installation ID. Sending a feedback note is a separate action and can send it even with passive diagnostics off. Don’t include phone numbers, private chats, or backups in feedback.

When reporting a problem, include your Hanako version, Android version, what you expected, and the shortest steps that reproduce it.

## Build from source

See [BUILDING.md](BUILDING.md) and [RELEASING.md](RELEASING.md).

Hanako is based on [Forkgram Classic](https://github.com/forkgram/forkgram-classic), itself based on Telegram for Android. Source is available under [GPL-2.0](LICENSE).
