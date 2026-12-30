# Live Recorder

An Android app that records TikTok lives to your phone.

Paste a link to an account, press **RECORD LIVE** and put the phone away. If the account isn't live yet, the app waits. If the connection drops, it reconnects. It only stops when you tell it to, or when the phone is almost full.

## Install

1. Download the APK from [Releases](../../releases/latest).
2. Open it on your phone. Android will ask you to allow installs from your browser or file manager.

Needs Android 10 or newer.

## What it does

- Accepts profile links, live links, short `vm.tiktok.com` links and plain usernames. You can also share a live to it from TikTok.
- Saves the original video, without comments, gifts or buttons. Anything the streamer adds to their own picture stays.
- Records with the screen off and TikTok closed.
- Joins the footage back together after a dropout and removes repeated seconds.
- Saves when a live ends, then waits for the next one until you press **STOP RECORDING**.
- Keeps what it has if the app or phone crashes, and finishes the file next time it runs.

Recordings are MP4 files in `Movies/Live Recorder`, so they also appear in your gallery. Long lives are split into parts of about 2 GB. A new file also starts if the picture size changes during the live, for example when a guest joins.

## Accounts

Most lives record without logging in. For restricted ones, add an account under **Accounts**. You log in on TikTok's own page, and the app checks the login works before saving it. The session is stored encrypted on the phone. Your password is never seen or stored by the app.

You can add several accounts, switch between them, log out or remove them.

## Good to know

- If you uninstall the app, your recordings stay in the gallery, but a new install will not list them.
- Moments missed while disconnected can't be recovered.
- Some lives are H.265. Phones play these fine, but an older computer may need VLC.
- Some phones close background apps aggressively. Allow the battery prompt the first time you record.
- TikTok can change its site at any time, which may break recording until the app is updated.
- Ask before recording or sharing someone else's live, and follow the law where you live.

This project is not connected to TikTok.

## Build

Needs JDK 17 and the Android SDK (platform 35).

```
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

How it works is described in [docs/design.md](docs/design.md).

## Licence

[MIT](LICENSE)
