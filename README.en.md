<p align="center">
  <img src="doc/readme/icon.png" width="104" alt="NikonZ icon" />
</p>

<h1 align="center">NikonZ</h1>

<p align="center"><b>Wireless &amp; wired photo transfer and remote control for Nikon cameras on Android</b><br/>
Native Kotlin · Jetpack Compose · Material 3 · Direct PTP/IP and PTP/USB · No cloud, no login, no third-party SDK</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%2010%2B-D0A71C?style=flat-square&labelColor=070805" alt="Platform: Android 10+" />
  <img src="https://img.shields.io/badge/Kotlin-2.2.10-D0A71C?style=flat-square&labelColor=070805" alt="Kotlin 2.2.10" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose%20%C2%B7%20Material%203-D0A71C?style=flat-square&labelColor=070805" alt="Jetpack Compose · Material 3" />
  <img src="https://img.shields.io/badge/Version-1.0.0-D0A71C?style=flat-square&labelColor=070805" alt="Version 1.0.0" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-D0A71C?style=flat-square&labelColor=070805" alt="License: Apache-2.0" /></a>
</p>

<p align="center"><b>English</b> · <a href="README.md">简体中文</a></p>

---

**NikonZ** (display name in the app: **Z**) is an open-source third-party Android app for getting photos off Nikon cameras. It boils the workflow down to three steps: **enable Wi‑Fi on the camera (or plug in a USB cable) → join the camera's network on your phone → search, preview and download originals in the app**. Photos travel directly between phone and camera and never touch a cloud.

Besides direct camera Wi‑Fi, it also supports **USB cable transfer (PTP/USB)** — handy for cameras like the Z6II whose Wi‑Fi tops out around 2 MB/s — and **remote shooting**: live view, touch AF, shutter/video, and a camera-style exposure dial.

## Screenshots

<table>
  <tr>
    <td align="center" width="25%"><img src="doc/readme/connect.png" width="210" alt="Connect" /><br/><sub><b>Connect</b><br/>Guided Wi‑Fi / USB setup</sub></td>
    <td align="center" width="25%"><img src="doc/readme/camera-gallery.png" width="210" alt="Camera gallery" /><br/><sub><b>Camera gallery</b><br/>3-column date grid · filters · multi-select</sub></td>
    <td align="center" width="25%"><img src="doc/readme/camera-viewer.png" width="210" alt="Camera viewer" /><br/><sub><b>Full-screen viewer</b><br/>Fast preview · histogram · EXIF sheet</sub></td>
    <td align="center" width="25%"><img src="doc/readme/transfer.png" width="210" alt="Transfer" /><br/><sub><b>Transfer queue</b><br/>Live speed · resume · pause/cancel</sub></td>
  </tr>
  <tr>
    <td align="center" width="25%"><img src="doc/readme/remote.png" width="210" alt="Remote shooting" /><br/><sub><b>Remote shooting</b><br/>Live view · tap to focus · shutter/record</sub></td>
    <td align="center" width="25%"><img src="doc/readme/remote-dial.png" width="210" alt="Shooting parameters dial" /><br/><sub><b>Parameter dial</b><br/>Mode / shutter / aperture / ISO / EV / WB</sub></td>
    <td align="center" width="25%"><img src="doc/readme/local.png" width="210" alt="Local library" /><br/><sub><b>Local library</b><br/>Timeline toggle · 3-column grid</sub></td>
    <td align="center" width="25%"><img src="doc/readme/local-viewer.png" width="210" alt="Local viewer" /><br/><sub><b>Local viewer</b><br/>Original decoding · pull-up info sheet</sub></td>
  </tr>
  <tr>
    <td align="center" width="25%"><img src="doc/readme/settings.png" width="210" alt="Settings" /><br/><sub><b>Settings</b><br/>Theme · storage · about</sub></td>
    <td align="center" width="25%"><img src="doc/readme/dark-connect.png" width="210" alt="Dark theme" /><br/><sub><b>Dark theme</b><br/>System / light / dark</sub></td>
    <td align="center" width="25%"></td>
    <td align="center" width="25%"></td>
  </tr>
</table>

> Screenshots were captured on a Pixel 10 emulator with the bundled mock camera (`Z 8 (Mock)`); photos are sample data. Real devices and cameras may look slightly different.

## Features

### Connectivity: Wi‑Fi and USB

- **Direct camera Wi‑Fi (primary path)**: On the camera, go to *Connect to smart device → Wi‑Fi connection → Establish Wi‑Fi connection* and note the SSID/password. Join that network on your phone, then tap **Search camera** in the app. The app **never scans automatically**; it connects straight to the camera gateway (usually `192.168.1.1:15740`) with a real PTP/IP handshake. In standard object mode the camera's AP needs no host pairing to browse and download; if the gateway has no PTP service, the app falls back to mDNS and subnet scanning.
- **USB cable (PTP/USB)**: Connect the camera and phone with a data-capable USB‑C cable (Android USB Host / OTG). It uses PIMA 15740 PTP/USB containers and offers exactly the same gallery, viewer, transfer queue and local library as Wi‑Fi. When a USB camera is detected, the Connect screen switches to USB-first mode.
- **STA / PC tether compatibility**: On a phone hotspot or shared LAN, the app supports Nikon's *Connect to computer / PC* direct commands and host pairing (4-digit pairing code or confirm on camera), as well as the *Connect to smart device* STA mode.
- **Guided setup**: Built-in step-by-step Wi‑Fi and USB instructions, quick reconnect via **Last connection**, and no engineering details (IPs, USB VID:PID) cluttering the UI — they go to logs only.

### Transfer: resilient and controllable

- **Resume and auto-reconnect**: On a link failure the app keeps the bytes already written, reconnects with the same GUID and resumes from the current `.part` offset; incomplete files are never published to the gallery.
- **Chunk fallback**: 8 MB → 4 → 2 → 1 → 0.5 MB automatic fallback, with segmented-read fallbacks in both standard and direct modes.
- **Pause / resume / cancel-and-clean / retry**: Pausing keeps the `.part` file for resume; cancelling removes the task and deletes its temp file; failed tasks can be retried or cleaned up.
- **Batch summary**: The transfer header reports only the current batch (count, progress, live speed, ETA); each task shows progress, speed and pause/cancel.
- **Downloaded dedupe**: Photos already saved locally show a scrim in the camera gallery and cannot be selected again; **Select all** skips them. Deleting the local copy makes them downloadable again.
- **Foreground safeguards**: The screen stays awake and a Wi‑Fi low-latency lock is held during transfers (not for USB); thumbnail/preview loading yields to active transfers.

### Gallery and viewers

- **Camera gallery**: 3-column date-grouped grid with All / Photos / RAW / Videos filters, multi-select and select-all; thumbnails are oriented from the original EXIF data.
- **Fast, sharp preview**: Opening a photo first fetches the embedded preview (JPEG: 256 KB header + MPF for a 1620×1080 preview; RAW: 512 KB preview header for 1620×1080), then pulls the full-size original in the background in 1 MB chunks (up to a 6048×4024 embedded JPEG for RAW). Swiping away cancels at a chunk boundary; a small bottom capsule shows original progress.
- **Full-screen viewer**: Swipe between photos, pinch to zoom 1–5×, double-tap for 2.5×/reset, pan while zoomed; full-resolution bitmaps are enabled within the heap budget; a translucent RGB histogram sits below the top bar; pulling up the bottom sheet reveals the full EXIF **Photo info** (single nested-scroll surface; Back collapses it first).
- **Local viewer**: Decodes local JPEG/RAW files directly with full-resolution zoom, shared-element open/close animation, open (system app), share, delete and full EXIF info.

### Remote shooting

- **Live view**: Opens automatically on the Remote tab while connected, showing a 3:2 view at roughly 8–10 fps; stops when leaving the tab or disconnecting.
- **Touch AF**: Tap the live view to move the AF point and autofocus (taps on black bars are ignored and coordinates are normalized to the displayed image area); the focus box follows the camera-echoed AF area when available.
- **Shutter and video**: Focus button, shutter (optional autofocus and 2/5/10 s self-timer countdown) and video start/stop (best-effort; some cameras require video mode).
- **Parameter dial**: A horizontal arc dial with six top knobs — shooting mode, shutter speed, aperture, ISO, exposure compensation and white balance. Drag to rotate with snap, tap ticks to jump, write once after settling and bounce back on failure. Parameters that are read-only or fixed by the exposure mode show a lock (A locks shutter, S locks aperture, P/AUTO lock shutter + aperture, M unlocks everything).
- **Mutual exclusion**: Live view does not start during an active transfer; parameter writes queue with focus/shutter/record so buttons stay usable without flicker.

### Local library

- Completed downloads are saved to the system gallery under `Pictures/NikonST/` and browsed in-app. Includes a persisted **Timeline** toggle (date sections vs. continuous grid), **pull to refresh**, **double-tap the title to scroll to top** and an auto-hiding scrollbar.
- **Local video**: In-app playback (autoplay, play/pause, seek bar, current/total duration, replay, auto-pause when swiping away) with a smoothed clock-extrapolated progress bar.
- **Local photos**: Direct JPEG/RAW decoding, full-resolution zoom, shared-element open/close transition, histogram, full EXIF, and open/share/delete.

### Design and privacy

- **Material 3**: Light / dark / system theme, a single warm-gold accent, five tabs (Connect / Camera / Remote / Transfer / Local) plus full-screen viewers and a settings bottom sheet, with shared design tokens, headers and motion.
- **Adaptive icon**: Pure black background with a soft Nikon-yellow radial glow and a white single-stroke Z, plus a monochrome layer for Material You themed icons.
- **Privacy first**: No cloud, no account, no ads, no analytics SDK; no storage permission is requested (writes go through MediaStore); all protocol traffic is local between phone and camera.

## Build and install

### Requirements

| Item | Version |
|---|---|
| JDK | 17 |
| Android SDK | Platform 36 (36.1) |
| Build tool | Gradle Wrapper 9.4.1 (included) |
| AGP / Kotlin | 9.2.1 / 2.2.10 |
| Minimum OS | Android 10 (API 29); target/compileSdk 36 |

Make sure `local.properties` points to your Android SDK (or set the `ANDROID_HOME` environment variable).

### Build and install the debug APK

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Run tests and lint

```bash
# 112 JVM unit/integration tests (no emulator or device needed)
./gradlew :app:testDebugUnitTest

./gradlew :app:lintDebug
```

> Release signing and minification are not configured yet; the debug APK is about 64 MB (includes `material-icons-extended`). No prebuilt release packages are published yet — build from source.

## Usage

### Wi‑Fi (primary flow)

1. **Enable Wi‑Fi on the camera**: Camera menu → *Connect to smart device* → *Wi‑Fi connection* → *Establish Wi‑Fi connection*. The camera screen shows the SSID and password.
2. **Join the camera's Wi‑Fi**: Phone Settings → Wi‑Fi, pick the camera's SSID and enter the password. If Android warns *No internet connection*, choose **Keep connection** and do not switch back to mobile data.
3. **Open Z and tap Search camera**: The app does not scan on launch. Tapping *Search camera* starts a real PTP/IP handshake with the camera Wi‑Fi gateway (or use *Last connection*; for USB tap *Connect via USB*).
4. **Preview and download**: Tap a thumbnail for the viewer (zoom, swipe); tap a selection circle or long-press to multi-select, or use *Select all*; the bottom **Download (N)** bar leads to the transfer tab with batch progress and speed. Pause/resume or cancel-and-clean while transferring; afterwards view, open, share or delete in **Local**.

> Keep the phone on the camera Wi‑Fi and the camera powered on during transfer. Camera Wi‑Fi normally has no internet access — that is expected.

### USB connection (faster, ideal for Z6II and other older models)

1. **Connect the cable**: Use a data-capable USB‑C cable between camera and phone (the phone must support USB Host/OTG; some need an adapter). Keep the camera on; for the first try, turn camera Wi‑Fi off.
2. **Check camera USB settings**: If the camera menu has a *USB* / *USB data connection* option (on some models under Network), select **MTP/PTP**. Z6II and similar models work as soon as the cable is plugged in and the camera is on.
3. **Connect in the app**: Open Z's Connect tab, tap the **USB camera** card when detected (or tap *Connect via USB*), and **allow USB device access** in the system dialog. The gallery opens automatically.
4. **Transfer and troubleshoot**: Keep the cable connected and the camera on. If the cable is pulled or the link drops, the app notifies you and retries/resumes. Use `adb logcat -s NikonSt:I` for USB enumeration, permission and protocol logs.

### Remote shooting

1. Connect the camera and open the **Remote** tab to start live view automatically.
2. Tap the live view to move the AF point and autofocus; use the **Focus**, **Shutter** and **Record** buttons to shoot.
3. Pick a parameter knob under **Shooting parameters**, then drag the arc dial below or tap a tick to adjust. Read-only or mode-locked items show a lock icon.
4. Leaving the Remote tab or disconnecting stops live view automatically.

### Try it with the mock camera (no physical camera needed)

The repository includes a protocol-level Python mock Nikon camera. By default it simulates the **camera Wi‑Fi AP path** (standard PTP, no pairing) and supports throttling, disconnect injection and remote commands:

```bash
# Terminal A: start the mock camera (4 MB/s throttle; inject one disconnect after the first 2.5 MB read)
python3 tools/mock_camera/mock_camera.py --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose

# Terminal B: build and install; the emulator reaches the host via 10.0.2.2
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p com.nikonst.app -c android.intent.category.LAUNCHER 1
```

Tap **Search camera** on the Connect tab to discover `10.0.2.2:15740`. Select `DSC_1001.JPG`, `DSC_1004.NEF`, etc. to watch auto-reconnect and resume after the injected disconnect, then open the Remote tab to try live view and the dial.

Compatibility mode (STA direct + 4-digit pairing code `4821`):

```bash
python3 tools/mock_camera/mock_camera.py --mode direct --pairing digits --code 4821 --reset-pairing --throttle-bps 4000000 --verbose
```

See [`tools/mock_camera/README.md`](tools/mock_camera/README.md) for all options and simulated behavior.

## Compatibility and verification status

| Capability | Status | Notes |
|---|---|---|
| Camera Wi‑Fi AP · standard PTP object mode | **Verified on a real Nikon Z6II** | 176 objects listed and chunked `0x101B` download succeeded; ~1.8–2.1 MB/s on the camera's 2.4 GHz hotspot |
| Phone hotspot / LAN · STA direct + pairing | Emulator + mock verified | Direct `0x9434` / `0x9431` / `0x9530` and 4-digit code / camera confirmation; real-device throughput pending |
| USB · PTP/USB | Emulator + mock verified | Real-device enumeration, permission, throughput and unplug/reconnect pending (tens of MB/s expected) |
| Remote shooting (Wi‑Fi / USB) | Emulator + mock verified | Live view, touch AF, property writes and shutter on a real Z6II pending |
| Local library / viewer / video | Emulator + mock verified | Real-device feel and 24 MP photo comfort pending |

- As of 2026-12-28: **112 JVM tests pass**, `lintDebug` reports 0 errors / 14 warnings, emulator + mock camera end-to-end checks pass, and the real Z6II camera Wi‑Fi AP connection and download have been verified on hardware.
- The app targets Nikon cameras supporting PTP/IP and PTP/USB (especially the Z series); other models/firmware may support only part of the feature set, and some remote/video opcodes are best-effort. See [`doc/validation/validation-report.md`](doc/validation/validation-report.md) and [`doc/validation/real-camera-checklist.md`](doc/validation/real-camera-checklist.md) for limits and the real-camera checklist (both in Chinese).
- Non-goals: Bluetooth LE, automatic 2MP transfer, cloud upload, multi-camera management, iOS/desktop; transfers run in the foreground only (no ForegroundService).

## Protocol and implementation notes

- **PTP/IP (CIPA DC-X005 / ISO 15740)**: 8-byte little-endian frame header over command/event TCP channels; `OpenSession` transaction id 0; Probe/Ping ↔ Pong heartbeat on the event channel.
- **Standard object mode (camera Wi‑Fi AP primary path)**: `0x1004` storage → `0x1007` handles → `0x9805` bulk properties (fallback `0x1008`) → `0x90C4` / `0x100A` thumbnails → `0x101B` chunked download (fallback `0x9431` → `0x1009`) → publish to `Pictures/NikonST/`. The first connection goes straight to `GetDeviceInfo` + listing without sending `0x952B`.
- **STA / PC direct mode**: When pairing is required, send `0x952B` / `0x935A` after `OpenSession`; direct mode uses `0x9434` metadata, `0x9421` sizes, `0x9431` ranged reads and `0x9530` camera-rendered previews.
- **PTP/USB (PIMA 15740)**: 12-byte little-endian containers (Command / Data / Response / Event) over bulk endpoints; `bulkTransfer` is capped at 16 KB per call. Devices are matched by Nikon VID `0x04B0` and the Still Image class; `OpenSession` uses txid 0 and there is no `0x952B` host pairing.
- **Remote control**: `0x9201` / `0x9202` / `0x9203` live view; `0x9205` move AF area + `0x90C1` AF drive; `0x9207` shutter (fallback `0x100E`); `0x9435` + `0x920A` / `0x920B` video; `0x1014` / `0x1015` / `0x1016` property reads/writes (`0x500E`, `0x500D` + Nikon `0xD100`, `0x5007`, `0x500F`, `0x5010`, `0x5005`).
- **Persistence**: Write to a `.part` temp file (camera key + handle + size, preventing cross-camera resume), then publish to `Pictures/NikonST/` via MediaStore on completion; cancel/failure cleans up the temp file.

Protocol references and research: [`doc/registers/evidence.md`](doc/registers/evidence.md), [`doc/context/nikon-usb-research.md`](doc/context/nikon-usb-research.md) and [`doc/context/snapbridge-control-research.md`](doc/context/snapbridge-control-research.md) (Chinese).

## Project structure

```text
app/src/main/java/com/nikonst/app/
├── protocol/    Pure-JVM PTP/IP and PTP/USB protocol, dataset/EXIF/histogram parsers, remote protocol
├── usb/         Android USB Host: camera enumeration, permission, attach/detach and bulk pipes
├── discovery/   Camera Wi‑Fi gateway direct candidate, subnet scan fallback, mDNS
├── connection/  Session orchestration, GUID pairing, reconnect, Wi‑Fi / USB branching
├── transfer/    Transfer queue, chunk fallback, resume, speed stats
├── remote/      Live view loop, property reads/writes, focus/shutter/self-timer/video
├── data/        SharedPreferences, MediaStore publish/query, thumbnail cache, histogram
└── ui/          Material 3 UI: Connect / Camera / Remote / Transfer / Local / viewers / settings
app/src/test/    JVM unit tests and in-process mock camera integration tests (112 tests)
tools/mock_camera/  Python PTP/IP mock camera, sample media and preparation script
doc/             Requirements, research, design, ADRs/evidence/assumptions/parked, validation, screenshots and README assets
```

## Documentation

- Charter & requirements: [`doc/context/charter.md`](doc/context/charter.md) · [`doc/context/requirements.md`](doc/context/requirements.md)
- Research: [`doc/context/snapbridge-analysis.md`](doc/context/snapbridge-analysis.md) · [`doc/context/nikon-usb-research.md`](doc/context/nikon-usb-research.md) · [`doc/context/snapbridge-control-research.md`](doc/context/snapbridge-control-research.md)
- Design: [`doc/plan/design.md`](doc/plan/design.md)
- Decisions / evidence / assumptions / parked: [`doc/registers/decisions.md`](doc/registers/decisions.md) · [`doc/registers/evidence.md`](doc/registers/evidence.md) · [`doc/registers/assumptions.md`](doc/registers/assumptions.md) · [`doc/registers/parked.md`](doc/registers/parked.md)
- Validation & review: [`doc/validation/validation-report.md`](doc/validation/validation-report.md) · [`doc/validation/independent-review.md`](doc/validation/independent-review.md) · [`doc/validation/real-camera-checklist.md`](doc/validation/real-camera-checklist.md)
- Development log (R1–R46, archived 2026-12-28): [`README.dev-log.md`](README.dev-log.md)
- Mock camera guide: [`tools/mock_camera/README.md`](tools/mock_camera/README.md) · Full screenshot directory: [`doc/validation/screenshots/`](doc/validation/screenshots/)

(Project documentation is written in Chinese.)

## FAQ

**Why is the project called NikonZ while the app shows Z? Why are the package and gallery folder still NikonST?**

The project/repository is **NikonZ**, while the launcher label stays the concise **Z**. The `applicationId` remains `com.nikonst.app`, the system gallery folder remains `Pictures/NikonST/` and the log tag remains `NikonSt`, so upgrading over older versions keeps downloaded photos, pairing info and existing settings intact.

**My phone reports "No internet connection" after joining the camera Wi‑Fi.**

Choose **Keep connection / Use this Wi‑Fi without internet**, and turn off auto-switch to mobile data / smart network switching in system Wi‑Fi settings. The app binds its probes and PTP/IP sockets to the camera Wi‑Fi source address, but system network switching can still interrupt the connection.

**The camera cannot be found.**

Make sure the camera is in *Connect to smart device → Wi‑Fi connection → Establish Wi‑Fi connection* and showing an SSID; confirm the phone is still on that hotspot; then tap **Search camera** again. If it still fails, try a USB cable (OTG), or — when the camera supports it — *Connect to computer / PC* with a phone hotspot.

**Wi‑Fi transfer is slow.**

The Z6II's own 2.4 GHz hotspot measures about 1.8–2.1 MB/s, which is the camera hardware ceiling (comparable to SnapBridge). Use **USB** instead, or put the camera in STA / PC mode on a phone 5 GHz hotspot (the app shows a hint).

**Does an interrupted download lose progress?**

No. The transfer engine keeps the `.part` file, reconnects automatically and resumes from the written offset. You can also pause/resume, retry failures or cancel and clean up manually.

**Which cameras are supported?**

Primarily Nikon cameras supporting PTP/IP and PTP/USB (optimized for the Z series). The Z6II camera Wi‑Fi AP path has been verified on hardware; USB and remote shooting on real hardware are still pending, and other models/firmware may only work partially. See the validation report and real-camera checklist.

## Acknowledgements and disclaimer

- Protocol facts and field experience were informed by the gphoto/libgphoto2 community, [N-link](https://github.com/cloud804d/fork_Wan-1230_N-link) (MIT), [ZENCHE](https://github.com/Tauber01/ZENCHE) and [mmattes/ptpip](https://github.com/mmattes/ptpip). The implementation in this project is original.
- Sample photos used by the mock camera are from Unsplash; credits and sources are in [`tools/mock_camera/media_src/SOURCES.md`](tools/mock_camera/media_src/SOURCES.md).
- This is an independent third-party tool and is not affiliated with Nikon Corporation. SnapBridge is a trademark of Nikon Corporation. Follow local regulations and device warranty terms when using camera connection modes.
- Feedback and suggestions: open an Issue / PR on GitHub; developer seagazer ([github.com/seagazer](https://github.com/seagazer) · lifeflowon@gmail.com).

## License

Licensed under the [Apache License 2.0](LICENSE). Copyright © 2026 seagazer. See [`NOTICE`](NOTICE) for third-party notes.
