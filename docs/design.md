# Design

## Purpose

Record a TikTok live to the phone, unattended, so a live that would otherwise
disappear is kept. Paste an account link, press RECORD LIVE, put the phone away.

## Goals

- Keep trying until the user presses STOP: account not live yet, first
  connection failing, stream dropping, network changing.
- Run with the screen off and TikTok closed.
- Save the original video feed without re-encoding (low CPU, no TikTok interface).
- Work logged out where TikTok allows it. Accounts are optional.
- Fit phones and tablets, light and dark.

## Non-goals

- Removing anything the streamer draws into their own video.
- Recovering moments missed while disconnected.
- Getting round private, age-restricted or subscriber-only access.

## Approaches considered

1. **Browser finds the stream, app downloads the feed (chosen).** An in-app
   browser opens the live page as a normal visitor. The app takes the stream
   address from it, closes the browser and saves the feed directly.
2. **Plain web requests only.** Lightest, but TikTok refuses them.
3. **Screen recording.** Always possible, but captures the interface, needs
   TikTok open and uses far more battery.

## Recording

- Runs in a foreground service with a notification that has a Stop button.
- Waits between attempts grow from a few seconds to a cap, and reset once
  video arrives or the network returns.
- Data is written as it arrives, so a crash loses only the last moments.
- Pieces from each connection are joined into one MP4. Repeated seconds are removed
  and gaps closed up. A change of resolution, or 2 GB, starts a new file.
- Stops cleanly, keeping the footage, when storage runs low.

## Accounts

- Login happens on TikTok's own page inside the app, so puzzles and codes work.
- The app checks the login worked, then stores the encrypted session. It never
  sees or stores the password.
- Several accounts can be added, switched between, logged out or forgotten.

## Testing

- Unit tests for link parsing, retry timing, stream selection and file handling.
- A local fake live server that drops, stalls and ends streams.
- The app on an emulator, including against a real live.
