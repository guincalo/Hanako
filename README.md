# Hanako

A cozy Android fork of [Forkgram Classic](https://github.com/forkgram/TelegramAndroid) (`13.3.5`) with a few vibecoded patches taped neatly on top.

Upstream Forkgram keeps Telegram's classic pre-Liquid Glass interface. Hanako keeps that intact and adds the comfort features I kept wanting anyway, tucked under a separate **Hanako** button in settings so you can always tell what came from Forkgram and what was patched in here.

## What's inside

- Ghost mode that lets you lurk (hiding online state, read receipts, typing, and story views) with a quick header toggle, per-chat exceptions, and a short "okay, read this chat" timer.
- Inline anti-delete and edit history, plus an offline reader and exporter for chats that got deleted or banned, so someone pulling the rug doesn't wipe your copy.
- Local pins and local folders that ignore Telegram's server caps (auto-promoting when a server slot opens up), plus cross-account forwarding and bulk deletes past 100 messages.
- Guardrails for clumsy thumbs, including send prompts before voice notes, round videos, GIFs, stickers, and accidental calls, story tap confirmation, and regex/per-user message filters.
- Built-in Rin (dark crimson) and Hanako (warm pastel) themes with an OLED pitch-black toggle, slim message screenshots, profile DC and rough registration estimates, and passive last-seen hints.
- Encrypted multi-account session backup and restore (including from the login screen) and opt-in self-hosted telemetry with a feedback note box.

## Source and building

Hanako removes Play Services in the `afatFd` CI build and stays under the upstream GPLv2 license. See [BUILDING.md](BUILDING.md) if you want to compile it yourself.
