# Real-device acceptance checklist

Run these checks on an Android 10+ device after GitHub Actions produces the APK.

## Extraction and quality picker

- [ ] Open a public YouTube video link from Share → SSS Rocket.
- [ ] Confirm title, thumbnail, duration and available video/audio choices load.
- [ ] Confirm the chosen resolution is reflected in the download job.
- [ ] Confirm MP3 128/192/320 and M4A choices appear when supported.
- [ ] Repeat with a public SoundCloud track and one additional NewPipe-supported service.

## Fallback behavior

- [ ] With NewPipe fallback enabled, test a public YouTube URL that yt-dlp cannot extract in the current environment; confirm NewPipe is attempted.
- [ ] Confirm the job does not claim to bypass login, age gates, private content or DRM.
- [ ] Disable the NewPipe fallback in Android settings and confirm the primary yt-dlp path still works.

## Download integrity

- [ ] Download a progressive video and play the saved file.
- [ ] Download a DASH video-only stream and confirm audio/video are muxed and playable.
- [ ] Download MP3 and M4A and verify both play.
- [ ] Pause a NewPipe direct-stream download, resume it, and confirm the partial file continues when the server supports HTTP Range.
- [ ] Repeat pause/resume for HLS where available.
- [ ] Confirm cancel stops active network/FFmpeg work and does not leave a running process.
- [ ] Confirm the configured speed limit applies to NewPipe direct downloads.

## Compatibility and update

- [ ] Install the ARM64 APK on the target device; confirm it updates the existing `com.nn7.grabit` app without uninstalling it.
- [ ] Confirm the original theme, browser, share target, cookies screens, queue, notifications and library remain unchanged.
- [ ] Confirm the in-app updater points to `hald2020aa-hue/mm3`.
