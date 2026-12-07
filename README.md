# Hanako

fork of [forkgram classic](https://github.com/forkgram/forkgram-classic) (13.3.5) with a few vibecoded patches on top.

nothing super serious and updates will probably be rare, so don't expect quick fixes. Hanako keeps Forkgram's pre-Liquid-Glass UI and puts everything she adds under **Settings -> Hanako**, separate from upstream Forkgram switches.

## what got added

- ghost mode to hide online state, reads, typing, and story views, plus a chat-list toggle, per-chat exceptions, quick read-allow, and story guards
- inline anti-delete and edit diffs, deleted media retention with its own gallery and size/type/chat rules, frozen reactions, plus offline reading and HTML/JSON export for deleted or banned chats
- local pins and local folders past Telegram's server limits, cross-account forwarding, bulk deletes over 100 messages, and editing while sending
- send confirmations before voice notes, round videos, GIFs, stickers, or calls, alongside regex and user message filters
- Rin (dark) and Hanako (light) themes with OLED pitch-black, slim message shots, profile DC and rough registration estimates, passive last-seen hints, encrypted session backups, and opt-in self-hosted telemetry with a feedback note box

GPLv2, Google Play stripped in CI. build instructions are in [BUILDING.md](BUILDING.md).
