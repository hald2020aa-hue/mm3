# Third-party notices

This application remains the SSS Rocket project. The following third-party components are used:

- **yt-dlp Android wrapper** (`io.github.junkfood02.youtubedl-android:library` and `ffmpeg`, 0.18.1), GPL-3.0. Project: https://github.com/yausername/youtubedl-android
- **NewPipe Extractor** (`com.github.teamnewpipe:newpipeextractor`, v0.27.1), GPL-3.0. Project: https://github.com/TeamNewPipe/NewPipeExtractor
- **YTDLnis** by Denis Çerri, GPL-3.0. Project: https://github.com/deniscerri/ytdlnis
- **OkHttp** (5.3.2), **Gson** (2.13.2), and **Kotlin Coroutines** (1.10.2), Apache-2.0.
- **yt-dlp** and the bundled **FFmpeg** executable are supplied through the youtubedl-android packages; consult those upstream projects for the precise notices and FFmpeg build configuration.

The NewPipe downloader adapter and Web PO Token integration in `android/app/src/main/java/com/nn7/grabit/newpipe/` are adapted from the corresponding YTDLnis NewPipe integration. The implementation has been adapted to SSS Rocket's encrypted, per-site cookie store and download job system. The BotGuard helper asset `android/app/src/main/assets/po_token.html` is carried with that integration.

The combined distributed application source is provided under GPL-3.0. See `LICENSE`.
