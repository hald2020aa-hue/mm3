# Changelog

## 0.5.0 — YTDLnis / NewPipe integration

- Kept SSS Rocket as the host application and retained the existing UI, share picker, browser, queue, cookie manager and download library.
- Added NewPipe Extractor as a fallback metadata, search and stream extractor for supported services.
- Added YTDLnis-derived Web PO Token generation through the BotGuard WebView helper and passed Web player/GVS tokens to yt-dlp.
- Reused the QuickJS runtime already bundled by youtubedl-android 0.18.1 instead of bundling a second JavaScript runtime.
- Added direct NewPipe media downloads with HTTP Range resume, cancellation, progress, speed limit, FFmpeg muxing and audio extraction.
- Added an Android setting to enable or disable NewPipe + PO Token fallback.
- Updated the in-app update endpoint and release links to `hald2020aa-hue/mm3`.
- Added third-party licensing notices and integration/real-device test documentation.
