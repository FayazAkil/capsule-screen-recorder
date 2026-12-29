<p align="center">
  <img src="assets/banner.svg" alt="Capsule — the tiny screen recorder for Android" width="100%">
</p>

<p align="center">
  <a href="https://screencapsule.netlify.app"><img alt="Website" src="https://img.shields.io/badge/website-live-ff453a?style=for-the-badge&logo=googlechrome&logoColor=white"></a>
  <img alt="Android 10+" src="https://img.shields.io/badge/Android-10%2B-3ddc84?style=for-the-badge&logo=android&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white">
  <img alt="Version" src="https://img.shields.io/badge/version-1.2-18181b?style=for-the-badge">
  <img alt="APK size" src="https://img.shields.io/badge/APK-19%20MB-18181b?style=for-the-badge">
  <img alt="License: MIT" src="https://img.shields.io/badge/License-MIT-3ddc84?style=for-the-badge">
</p>

<p align="center">
  <b>Your phone can record 4K video. It just has no good way to record the screen.</b><br>
  Capsule fixes that in 19 MB — no ads, no account, no nonsense.
</p>

---

## Why Capsule

Most phones either ship without a screen recorder or bundle one inside a 300 MB app full of things you never asked for. Capsule does one job and gets out of the way:

- **Grab it, tap, done.** A tiny floating capsule sits on top of your apps.
- **It stays small.** 19 MB download, no ads, no account, no background junk.
- **Your videos stay yours.** Files land in your Gallery, not in some cloud. The app has no internet permission, so it cannot send them anywhere.

---

## Features that actually matter

| | Feature | What it means for you |
|---|---|---|
| 🫧 | **Floating capsule** | A draggable pill with a live timer and a stop button. It stays above every app, so you never leave what you record. |
| 🎙️ | **Pick your sound** | System audio, microphone, both mixed together, or mute. Choose per recording. |
| ✂️ | **Trim & crop** | Cut the boring start and end. Crop to 16:9, 9:16, 1:1, or 4:3 presets — or drag the free **manual crop frame** to any frame you want. |
| ▶️ | **Real playback controls** | Play/pause button, a draggable progress bar, and a live `mm:ss / mm:ss` clock — right under the video, on screen. |
| 📉 | **Low storage footprint** | Record at 1080p or 720p, 30 fps. Pick H.264 or H.265 (HEVC), and Low / Medium / High quality: about 20 / 31 / 61 MB per minute at 1080p. |
| 🗂️ | **Built-in library** | See every recording, its duration and size. Tap to edit, share, or delete. |
| 🧹 | **Delete original after save** | Optional switch frees the space as soon as your edited copy is safe. |

---

## How small is small?

| App | Install size |
|---|---|
| Typical social app | 150+ MB |
| Typical mobile game | 500+ MB |
| **Capsule** | **19 MB** |

One small app, one job, zero bloat.

---

## Recordings, trimmed and cropped

```
Record at 1080p / 30 fps  →  Trim start & end  →  Crop frame  →  Save copy to Gallery
```

1. Pick a recording in the library.
2. Preview it with play/pause and drag the progress bar to find the right frame.
3. Set trim marks. Pick a crop preset, or tap **Manual crop** and drag the frame and its corners.
4. Save. The copy goes to `Movies/Screen Recorder/` and shows up in Gallery.

---

## Languages used

| Language | Lines | What it does |
|---|---|---|
| **Kotlin** | ~2,280 | The whole app: capture engine, encoder, mixer, muxer, editor, UI logic |
| **XML** | ~710 | Layouts, Material 3 theme, vector icons, launcher art |
| **HTML · CSS · JS** | ~600 | The single-file landing page in `site/` |
| **Kotlin DSL (Gradle)** | ~70 | Build configuration |

**Tech stack:** Kotlin 2.0 · Android SDK 35 (min 29) · Material 3 · Media3 Transformer 1.5 · MediaProjection · MediaCodec · MediaMuxer · AudioPlaybackCapture

---

## Under the hood

- **Capture** — `MediaProjection` → `VirtualDisplay` → `MediaCodec` surface encoder → `MediaMuxer` writing straight into MediaStore.
- **Audio** — `AudioRecord` + `AudioPlaybackCapture` (system) and mic mixed to stereo 48 kHz AAC at 128 kbps.
- **Editing** — Media3 `Transformer` with clip ranges, normalized crop coordinates, and H.264 re-encode for maximum compatibility.
- **Capsule** — a foreground-service overlay window with its own timer, pause, and stop controls.
- **No native libraries, no trackers, no internet permission.** The APK has no architecture-specific code, so it runs on every compatible phone.

---

## Install

**Easiest:** open the live site and tap **Download APK** → https://screencapsule.netlify.app

Then:
1. Open the downloaded file. Allow "Install unknown apps" if Android asks.
2. Open **Capsule** and tap **Start recording**.
3. Allow microphone (only if sound is not None), allow **Display over other apps**, then accept Android's capture prompt.

> The current APK is a debug build, signed with the debug key. Good for personal use and testing with friends.

### Build from source

```bash
# Requirements: JDK 17, Android SDK 35
./gradlew assembleDebug
# APK → app/build/outputs/apk/debug/app-debug.apk
```

---

## What Capsule deliberately does not do

Android itself blocks some things. These are limits, not bugs:

- Apps can block sound capture (some streaming and music apps). Calls and voice chat are never captured.
- Apps can block screen capture (banking apps, password screens). Those areas record black.
- Recording stops when you end capture from the system status chip or lock the screen.
- The floating capsule is drawn on top, so it appears in the recording. Drag it out of the way.
- Trim and crop re-encode. Long recordings take a few seconds to a few minutes on a mid-range phone.

---

## Project layout

```
app/src/main/java/com/capsule/recorder/
├── RecorderEngine.kt      capture, video/audio encoding, mixing, MP4 muxing
├── RecordingService.kt    foreground service + notification
├── OverlayCapsule.kt      floating capsule window
├── MuxerController.kt     thread-safe MP4 writer
├── MainActivity.kt        settings, permissions, recording list
├── EditorActivity.kt      trim + crop with Media3 Transformer
├── CropOverlayView.kt     manual crop frame
├── Recordings.kt          MediaStore library + adapter
├── RecorderPrefs.kt       saved user choices
└── Formats.kt             quality, audio, bitrate, duration & size helpers

site/index.html            landing page (single file, no build step)
assets/banner.svg          this README's banner
```

---

## Roadmap

- [ ] Signed release build + Play Store listing
- [ ] Optional tip jar / paid Pro extras (keep the core free)
- [ ] Custom domain for the website

---

## License

MIT. You can use, change, share, and sell this code — just keep the copyright notice. See [LICENSE](LICENSE) for the full text.
