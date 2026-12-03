# SSS Rocket 0.5.0 — Integration report

## Preserved host application

- Original SSS Rocket Android package/application ID: `com.nn7.grabit`.
- Original WebView UI, RTL layout, colors, share intent, browser, local API, job database, notifications, download library, cookies manager, and quality picker are retained.
- The source baseline was checked against the latest `nn7` main commit `b3fc31e465738a22249e31947b48bdcb40b63748`; the share-quality-picker and downloader-extraction changes are present in the baseline.
- GitHub release/update links now target `hald2020aa-hue/mm3`.

## Integrated capabilities

- NewPipe Extractor v0.27.1 as a secondary metadata/search/stream extractor.
- NewPipe fallback for supported services when yt-dlp extraction fails or returns no usable formats.
- YouTube search fallback through NewPipe when yt-dlp search fails or returns no results.
- YTDLnis-derived Web PO Token generation using the included BotGuard WebView helper. Player and GVS tokens are passed to yt-dlp as Web-client extractor arguments.
- The existing `youtubedl-android` 0.18.1 package already configures its bundled QuickJS runtime for yt-dlp; no duplicate JavaScript runtime is added.
- NewPipe direct media downloads support HTTP Range resume where the server honors it, safe restart when Range is ignored, progress/speed/ETA reporting, cancellation, and the existing speed limit setting.
- Video-only and audio-only streams are combined with the already bundled FFmpeg executable. Audio can be converted to MP3 or M4A.
- HLS manifest fallback is handed to the existing yt-dlp/FFmpeg stack.
- A per-job marker keeps NewPipe partial downloads on pause/restart instead of deleting them and restarting the primary extractor.
- An Android settings toggle enables/disables the NewPipe + PO Token fallback.

## Why BGUtils is not bundled

YTDLnis can also use a BGUtils provider backed by a separate Node/Deno runtime. That would add another runtime distribution and installation/update path. This integration instead uses the YTDLnis-derived Web PO Token generator with NewPipe's BotGuard flow and passes those tokens directly to yt-dlp. This avoids a second runtime and keeps the APK smaller. It is an alternative PO Token path, not a claim that the BGUtils server itself is included.

## Limitations

- NewPipe fallback is available only for services recognized by NewPipe Extractor v0.27.1. yt-dlp remains the primary broad-coverage extractor.
- PO Tokens do not grant account access and do not bypass login, age restrictions, private content, DRM, or site permissions.
- Resume depends on the media server honoring HTTP Range. When it ignores Range, the partial stream is restarted safely.
- Site extraction can break when providers change their APIs; maintainers should update yt-dlp/NewPipe dependencies and test current public URLs.

## Validation performed in the authoring environment

- Python core tests: 17 passed.
- JavaScript syntax check: passed.
- Python source syntax check: passed.
- NewPipe bridge/downloader Kotlin sources: compiled against API-shaped local stubs to check Kotlin syntax and internal typing.
- Full Android Gradle build and on-device tests were not run in this environment because Android SDK/Gradle distribution access was unavailable. GitHub Actions on `mm3` must complete the real dependency resolution, Android unit tests, and APK build before the release is treated as build-verified.
