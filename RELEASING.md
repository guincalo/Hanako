# Releasing Hanako

A successful build makes a **candidate**, not a stable release. Use the same signed APK for testing and publication. Don’t promote a debug build or rebuild an APK after it passes the checks.

Before creating a new release tag, set `HANAKO_VERSION` in `gradle.properties` to an unused release version and commit it on `master`. The owner creates a matching annotated `v<version>` tag with release notes. Do not move or reuse published tags: `v2.06` identifies the earlier Classic 13.3.13 APK, not the repaired 13.3.22 tree.

Hanako APK build runs on manual dispatch or a version-tag push. The owner's manual build from `master` or the owner's build of a matching version tag can use the configured release key. Other branch builds use the unofficial key; a tag build without the owner and release key fails. Only an eligible owner-pushed annotated tag can produce the bot release draft.

1. Download the APK, checksum and `release-candidate.json` together from the successful GitHub Actions run for the intended tag and checkout commit. Verify the package, version, checkout commit and checksum. The record identifies the run attempt and the final APK bytes; verify the run independently. It is not a signed build attestation. The commit identifies the checkout before CI build preparation. If the record is missing or does not match, stable promotion remains blocked. Do not synthesize a record by hand. On an owner-pushed annotated version tag, Hanako APK build also creates a GitHub Actions bot draft with the signed APK, checksum, candidate record, source commit and signing certificate fingerprint. A draft is not a published release.
2. Test the final candidate on a fresh install at the minimum supported Android API and the current Android release. Use at least one actual arm64 phone. Also upgrade a throwaway install of the previous stable release without uninstalling. Check that the account and local settings survive; never use someone’s real chats or session backups as test fixtures.
3. Use a disposable test account or fixtures for the checks below. Keep the report with the release, without personal identifiers or content. Pass each check, record Android API levels and device type, and explain any limitation. A failed or skipped required check means **prerelease**, not stable.
4. Run the verifier before marking the GitHub release stable or latest. If a bot draft exists, verify its files against the candidate and keep those exact bytes. For a manual release, upload **the APK you verified**, its checksum and candidate record. Publish only after a maintainer reviews the result. Keep the device verification receipt with the release. The build workflow can create a draft but never publishes it; the verifier does not edit releases.

## What to verify on the device

| Check | What passes |
|---|---|
| Fresh install and launch | Verify first run, force-stop and relaunch, Settings and Back. Search in English and Russian at large font size. Selecting a result must open the right page and highlight the setting or its disabled prerequisite, not toggle anything. Check Ghost option dependencies, “Message Details” on by default and a saved off choice after restart, and Premium offers on/off in the chat list and Settings. If subscribed, check that subscription management stays available and a failed Show Ads save rolls back. |
| Upgrade from previous stable | Android accepts the in-place update with the expected signing key. The test account and settings survive. Legacy history tied only to login slots remains stored but hidden. For an upgrade with old custom rules, unconfigured types default to “Don’t save”. Choose a period per type, then test slot reuse without assuming who owned the old records. |
| Send, receive and notifications | Send and receive a test message and media. Check background delivery, tap-to-open, and offline/reconnect behavior. |
| Ghost Mode receipts | Check normal reads, per-chat exceptions, manual reads and turning the mode off from a second account. Read comments and reactions; force-stop and reopen. Old badges stay off and a new reaction on an old message still appears. |
| Local history and export | Save, reopen and export synthetic history. Reuse the slot with a different account: no old edits, media or vanished chats appear. Restore the original account in another slot. Clearing one account leaves the other intact. With synthetic timed media, check Never, an oversized file, failed copy and a logout during expiry: no new history entry, file or thumbnail. At the allowed limit, verify the existing copy path. With saving off, open Vanished chats and check Clear log removes only this account’s log and previews. Clearing saved history must not clear that log. |
| Hide sponsored ads | Pass the account-isolation and ad-surface checks below. Premium offer visibility and the server ad preference are separate checks. |
| Telemetry and feedback | Without opting in, verify there is no passive upload. Verify opting in, opting out, sending a deliberate note, and the behavior when offline or no endpoint is configured. Use an isolated test endpoint and synthetic notes. |

**Ghost reaction badges: device verification required.** The local jump fix skips reactions identified as already seen. The server’s total can still include old reactions and cannot tell us which are new. Keep `ghost_mode_receipts` unpassed until old badges stay off and the exact APK passes these checks on a device.

1. With read receipts hidden, view a reaction on message A. Force-stop, relaunch and refresh. Reproduce with a cached unread row and again with only the server badge. Tapping the badge must not jump back to an event already seen.
2. Add a new reaction to A, then repeat with a fresh reaction on B behind the seen one. Include an older, already-read reaction from before Ghost was enabled. Jump to the fresh reaction, including across page boundaries. Cancel before display: it must stay unread. Repeat in General and another topic.
3. Repeat taps during lookup. Simulate a timeout, a partial response, an account switch and a new reaction that replaces another without changing the total. No stale jump, read-all or badge reset. Only a confirmed empty result may dismiss the counter. Repeat with Ghost off and check poll votes separately.

**Hanako → Appearance & chats → Hide sponsored ads** starts on for accounts without a saved choice. Turn it off on one of two free test accounts. Check both after relaunch and upgrade. A different user in a reused slot must start with it on. Use fixtures for channel posts, bot banners, video overlays, search and both News tabs. Toggle during a request and with an ad visible. Ordinary posts and organic search matches must stay. Switch off and reopen to restore normal behavior. Check Premium offers and the server ad preference separately.

Any crash, ANR, broken login/upgrade, unexpected retention or disclosure, incompatible signing key, or provenance mismatch blocks stable release.

## Verification receipt

Save a receipt like this as `release-receipt.json`. Fill it after testing; replace every placeholder and use `pass` only for checks that actually passed.

```json
{
  "sha256": "<exact APK digest>",
  "evidence": "<link or reference to the test report>",
  "devices": {
    "minimum_api": "<device class and API>",
    "current_api": "<device class and API>",
    "physical_arm64": "<model and API, no serial>"
  },
  "checks": {
    "fresh_install_and_launch": "not tested",
    "upgrade_from_previous_stable": "not tested",
    "send_receive_and_notifications": "not tested",
    "ghost_mode_receipts": "not tested",
    "local_history_and_export": "not tested",
    "hide_sponsored_ads": "not tested",
    "telemetry_and_feedback": "not tested"
  }
}
```

Run the verifier from a clean checkout of the intended source revision and pass the paths to the candidate files. Set `EXPECTED_CERT` to the independently pinned fingerprint, not a fingerprint copied from the candidate itself. Use Android SDK Build Tools’ `apksigner`.

```sh
python3 scripts/release_gate.py verify-stable \
  --apk path/to/Hanako-vX.Y-arm64-v8a.apk \
  --candidate path/to/release-candidate.json \
  --receipt path/to/release-receipt.json \
  --commit "$(git rev-parse 'vX.Y^{commit}')" --tag vX.Y \
  --expected-cert "$EXPECTED_CERT"
```

The verifier checks the APK digest, tag, source commit, signing fingerprint and completeness of the receipt. It cannot run device tests or establish that a handwritten receipt is true. Do not copy a previous APK’s receipt.

## Release notes

- Label the channel: **prerelease** or **stable**.
- State the Android/ABI support you checked, whether an in-place upgrade passed, and the previous version tested.
- List three or fewer important changes first, then any removals, known problems, and test gaps.
- Include the exact file and checksum. Explain how to report a problem without sharing private data.

If a release already marked stable lacks evidence, keep the tag and binary intact, mark it prerelease, and explain the gap rather than swapping binaries under the same tag. Only point to a previous stable download if its status is supported by evidence.
