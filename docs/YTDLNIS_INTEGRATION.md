# SSS Rocket × YTDLnis integration notes

## Architecture

1. SSS Rocket's existing Android UI, local API, share intents, job queue, settings, storage and notification flow remain the host application.
2. `youtubedl-android` / yt-dlp remains the primary extractor and downloader.
3. The existing `youtubedl-android` 0.18.1 package already bundles its QuickJS runtime and configures it for yt-dlp; adding a second JS runtime would duplicate native code and increase APK size.
4. NewPipe Extractor is a secondary metadata/search extractor. It is attempted only after the primary extractor fails and only for URLs NewPipe recognizes.
5. NewPipe's Web PO Token provider is adapted from YTDLnis. It uses a local WebView and the included `po_token.html` helper to generate the player and streaming tokens. When a YouTube URL is analyzed or downloaded, the Web-client tokens are passed to yt-dlp using its `youtube:player_client=web;po_token=...` extractor arguments.
6. If page extraction still fails, NewPipe stream URLs are used directly. Progressive streams are downloaded as one file; DASH video-only streams are downloaded with the best available audio and muxed with the bundled FFmpeg executable. Audio-only streams can be converted to MP3.

## Resumption and cancellation

- NewPipe direct streams are written to `.part` files.
- Existing partial bytes are resumed with an HTTP `Range` request.
- If a server ignores Range and responds with a full `200` response, the partial file is discarded and the stream is restarted from zero.
- Cancelling a job cancels its active OkHttp call or FFmpeg process.
- Signed media URLs are refreshed by re-extracting `StreamInfo` when a new download attempt starts.

## Cookies and privacy

- NewPipe's HTTP adapter obtains the temporary cookie file for the exact request URL from SSS Rocket's existing per-site cookie store.
- Temporary cookie files are deleted after each request.
- Cookie values and PO Tokens are not logged by release builds.
- Direct media CDN requests use the signed media URL and a browser user-agent; cookies are not copied to unrelated hosts.

## Supported behavior and limitations

- NewPipe fallback works only for services recognized by the NewPipe Extractor version included in the build.
- yt-dlp remains the broad-coverage primary extractor.
- PO Tokens can help with YouTube's BotGuard/PO Token checks; they do not provide account access, bypass private/age-gated content requirements, or decrypt DRM.
- Some services return HLS/DASH manifests rather than progressive streams. HLS is handed back to yt-dlp; DASH direct streams are muxed locally.
- Resume depends on the media host honoring HTTP Range. If it does not, the app restarts that stream safely.
- A site can change its protocol at any time; real-device tests against current public URLs are required before a release is described as fully verified.

## License

YTDLnis and NewPipe Extractor components are GPL-3.0. The combined distributed source includes the GPL-3.0 license and third-party attribution notices.
