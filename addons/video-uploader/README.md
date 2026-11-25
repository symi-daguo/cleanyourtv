# Video Uploader（手机传片）

Standalone add-on for this fork. It runs a small HTTP page on the TV's LAN so a phone can push a video into the
launcher's clips folder without a cable, an ADB session or a USB stick.

The launcher itself may not hold the network permission — upstream keeps a test that holds it to no INTERNET — so
the one network-facing piece of the video wallpaper lives here, in an app of its own. Nothing leaves the room:
the page is a local HTML string, uploads are written straight to a file, there is no account and no cloud.

Build with JDK 17 and Android SDK 34, from this folder:

```bash
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Open 手机传片 on the TV: it prints the address to type into a phone browser, e.g. `http://192.168.1.20:8790`.
The phone and the TV must be on the same Wi-Fi. Pick a clip, upload, then go back to Home — the launcher reads
its folder on every rotation, so the new clip plays without a restart.

## Where a clip lands

`/sdcard/Android/data/com.gathin.tvhome/files/videos/`, the folder the launcher already scans. Up to Android 9 a
process holding `WRITE_EXTERNAL_STORAGE` may write there even though the folder belongs to another package, and
that is exactly the range of sets this add-on is for. A set whose card is cut away (a VIDAA that points `/sdcard`
at a mount which is not there) cannot take uploads; the app falls back to `/sdcard/Movies/CleanYourTV/` and says
so on screen.

## Memory

A 400 MB clip is never held in memory. The multipart body is copied to disk through one 8 KB buffer, with the
last few bytes held back so a boundary spanning two reads is still found — peak heap is the buffer plus one
boundary, whatever the file weighs. One connection is served at a time on purpose: a second thread per request
would let a stalled phone pin heap on a 1 GB set. A clip over 400 MB is refused, the same cap the launcher uses.

## Permissions

`INTERNET` (the LAN page), `WRITE_EXTERNAL_STORAGE` / `READ_EXTERNAL_STORAGE` capped at API 28, `ACCESS_WIFI_STATE`
for the address shown on screen. No telemetry, no ads, no background service: the server runs only while the
activity is open and stops in `onDestroy`.

## Limits

- One file per upload; the page does not queue.
- Clips only (`.mp4`, `.webm`, `.mkv`, `.m4v`). Images are not accepted — the launcher's picture folder is a
  separate, older path.
- No authentication: anyone on the same LAN can open the page while the app is frontmost. That is the same
  trade the upstream Aerial page makes; close the app when the room is not trusted.
