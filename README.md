# Hanako

[Download Hanako 2.06](https://github.com/guincalo/Hanako/releases/tag/v2.06) · Android 6.0+ · arm64-v8a

Hanako is an unofficial Telegram client for Android based on [Forkgram Classic](https://github.com/forkgram/forkgram-classic). This candidate uses Classic 13.3.22 (`d2c237e6`).

You can change read receipts per chat, keep deleted messages and earlier edits, or switch between Hanako (light) and Rin (dark). Read saved chats offline and export them as HTML or JSON.

**Usage statistics** are off by default. If enabled, Hanako can send feature counts and settings, error reports, app and device details, and a random installation ID. Feedback is separate. The map may request tiles directly from OpenStreetMap.

## Hanako Beta

`hanako-debug` builds Hanako Beta (`moe.hanako.chan.test`). It installs alongside stable Hanako (`moe.hanako.chan`). APKs downloaded directly from GitHub Actions use a new signing key each run, so they can’t update each other.

**First run:** Hanako Beta has no API ID selected by default. Before signing in or restoring a backup, tap **Set up API ID**. Choose **Custom**, enter [your Telegram API ID and hash](https://core.telegram.org/api/obtaining_api_id), then tap **Save → Restart now**.

To change it later, tap **API ID** on the phone number screen or open **Hanako Settings → App API ID** under **Connection**. This setting applies to all accounts on this device.

The beta hides sponsored ads by default. Change this per account in **Hanako Settings → Appearance & chats → Hide sponsored ads**.

[Debug build](.github/workflows/hanako-debug.yml) · [GPLv2](LICENSE)
