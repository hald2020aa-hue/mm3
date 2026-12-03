package com.nn7.grabit.newpipe

import com.nn7.grabit.App
import com.nn7.grabit.Cookies
import com.nn7.grabit.CancelledException
import com.nn7.grabit.Job
import com.nn7.grabit.Jobs
import com.nn7.grabit.Prefs
import com.nn7.grabit.UserError
import com.nn7.grabit.newpipe.potoken.NewPipePoTokenGenerator
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * YTDLnis/NewPipe extraction bridge. It is deliberately a fallback: yt-dlp remains the primary
 * engine and the existing SSS interface remains unchanged.
 */
object NewPipeBridge {
    private const val CACHE_TTL_MS = 4 * 60 * 1000L
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    private data class Cached(val at: Long, val info: StreamInfo)
    private val cache = ConcurrentHashMap<String, Cached>()
    private val activeCalls = ConcurrentHashMap<String, okhttp3.Call>()
    private val activeProcesses = ConcurrentHashMap<String, Process>()
    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    @Volatile private var initialized = false
    @Volatile private var poTokenProvider: NewPipePoTokenGenerator? = null

    fun init() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            NewPipe.init(NewPipeDownloader())
            val provider = NewPipePoTokenGenerator()
            poTokenProvider = provider
            YoutubeStreamExtractor.setPoTokenProvider(provider)
            initialized = true
        }
    }

    fun canHandle(url: String): Boolean = runCatching {
        init()
        NewPipe.getServiceByUrl(url) != null
    }.getOrDefault(false)

    /**
     * Build yt-dlp's native Web-client PO Token arguments using the same BotGuard flow used by
     * YTDLnis/NewPipe. Returns null when the URL is not a YouTube video or token generation is
     * unavailable; normal yt-dlp/QuickJS extraction can still proceed.
     */
    fun youtubeExtractorArgs(url: String): String? {
        val videoId = youtubeVideoId(url) ?: return null
        init()
        val result = runCatching { poTokenProvider?.getWebClientPoToken(videoId) }.getOrNull() ?: return null
        val tokens = buildList {
            result.playerRequestPoToken.takeIf { it.isNotBlank() }?.let { add("web.player+$it") }
            result.streamingDataPoToken?.takeIf { it.isNotBlank() }?.let { add("web.gvs+$it") }
        }
        if (tokens.isEmpty()) return null
        return "youtube:player_client=web;po_token=${tokens.joinToString(",")}"
    }

    private fun youtubeVideoId(url: String): String? = runCatching {
        val uri = java.net.URI(url)
        val host = uri.host.orEmpty().lowercase()
        val path = uri.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
        val id = when {
            host == "youtu.be" -> path.firstOrNull()
            host.endsWith("youtube.com") -> when {
                path.firstOrNull() in setOf("shorts", "embed", "live", "v") -> path.getOrNull(1)
                else -> uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("v=") }?.substringAfter('=')
            }
            else -> null
        }
        id?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{6,20}")) }
    }.getOrNull()

    fun info(url: String, fresh: Boolean = false): JSONObject {
        val info = streamInfo(url, fresh)
        val formats = JSONArray()

        info.audioStreams.orEmpty().forEach { stream ->
            if (!stream.isUrl || stream.content.isBlank()) return@forEach
            val ext = extension(stream.format?.suffix)
            val format = JSONObject()
                .put("format_id", "np-a-${stream.id}")
                .put("ext", ext)
                .put("vcodec", "none")
                .put("acodec", stream.codec ?: "unknown")
                .put("abr", stream.bitrate.toDouble() / 1000.0)
                .put("tbr", stream.bitrate.toDouble() / 1000.0)
            stream.itagItem?.contentLength?.takeIf { it > 0 }?.let { format.put("filesize", it) }
            formats.put(format)
        }

        val hasAudio = info.audioStreams.orEmpty().any { it.isUrl && it.content.isNotBlank() }
        info.videoStreams.orEmpty().forEach { stream ->
            if (!stream.isVideoOnly || hasAudio) addVideoFormat(formats, stream, videoOnly = stream.isVideoOnly)
        }
        if (hasAudio) {
            info.videoOnlyStreams.orEmpty().forEach { stream ->
                addVideoFormat(formats, stream, videoOnly = true)
            }
        }
        // Some live/HLS services expose a manifest but no individual stream objects.
        if (formats.length() == 0 && info.hlsUrl.isNotBlank()) {
            formats.put(JSONObject()
                .put("format_id", "np-hls")
                .put("ext", "mp4")
                .put("vcodec", "unknown")
                .put("acodec", "unknown"))
        }
        if (formats.length() == 0) {
            throw UserError("لم يعثر NewPipe على تدفقات قابلة للتنزيل لهذا الرابط", 422)
        }

        val thumb = info.thumbnails.firstOrNull()?.url.orEmpty().ifBlank {
            youtubeVideoId(url)?.let { "https://i.ytimg.com/vi/$it/mqdefault.jpg" }.orEmpty()
        }
        return JSONObject()
            .put("id", info.id)
            .put("title", info.name ?: "")
            .put("uploader", info.uploaderName ?: "")
            .put("duration", if (info.duration > 0) info.duration.toDouble() else JSONObject.NULL)
            .put("thumbnail", thumb)
            .put("extractor_key", "NewPipe")
            .put("extractor", "NewPipe")
            .put("_sss_source", "newpipe")
            .put("formats", formats)
    }

    private fun addVideoFormat(out: JSONArray, stream: VideoStream, videoOnly: Boolean) {
        if (!stream.isUrl || stream.content.isBlank() || stream.height <= 0) return
        val format = JSONObject()
            .put("format_id", "np-v-${stream.id}")
            .put("ext", extension(stream.format?.suffix))
            .put("height", stream.height)
            .put("width", stream.width)
            .put("fps", stream.fps)
            .put("vcodec", stream.codec ?: "unknown")
            .put("acodec", if (videoOnly) "none" else "unknown")
            .put("tbr", stream.bitrate.toDouble() / 1000.0)
        stream.itagItem?.contentLength?.takeIf { it > 0 }?.let { format.put("filesize", it) }
        out.put(format)
    }

    fun search(query: String): JSONArray {
        init()
        val service = NewPipe.getService(ServiceList.YouTube.serviceId)
        val handler = service.searchQHFactory.fromQuery(
            query,
            listOf(YoutubeSearchQueryHandlerFactory.VIDEOS),
            ""
        )
        val result = SearchInfo.getInfo(service, handler)
        val output = JSONArray()
        result.relatedItems.filterIsInstance<StreamInfoItem>().forEach { item ->
            if (item.duration <= 0) return@forEach
            output.put(JSONObject()
                .put("url", item.url)
                .put("title", item.name ?: "")
                .put("thumbnail", item.thumbnails.firstOrNull()?.url.orEmpty())
                .put("duration", if (item.duration > 0) item.duration.toDouble() else JSONObject.NULL)
                .put("uploader", item.uploaderName ?: ""))
        }
        return output
    }

    private fun streamInfo(url: String, fresh: Boolean): StreamInfo {
        init()
        if (!fresh) {
            cache[url]?.takeIf { System.currentTimeMillis() - it.at < CACHE_TTL_MS }?.let { return it.info }
        }
        val fetched = StreamInfo.getInfo(url)
        cache[url] = Cached(System.currentTimeMillis(), fetched)
        if (cache.size > 80) {
            val oldest = cache.entries.minByOrNull { it.value.at }?.key
            if (oldest != null) cache.remove(oldest)
        }
        return fetched
    }

    /** Direct stream fallback. Supports progressive streams and DASH video+audio muxing. */
    fun download(job: Job, tmp: File): File {
        val info = streamInfo(job.url, fresh = true)
        if (job.stop) throw CancelledException()
        job.note = "استخراج وتنزيل احتياطي عبر NewPipe"
        Jobs.onProgress()
        tmp.mkdirs()
        val baseName = safeFileName(info.name, info.id)
        val audioStreams = info.audioStreams.orEmpty().filter { it.isUrl && it.content.isNotBlank() && it.bitrate >= 0 }
        val allVideoStreams = (info.videoStreams.orEmpty() + info.videoOnlyStreams.orEmpty())
            .filter { it.isUrl && it.content.isNotBlank() && it.height > 0 }
        // Without a separate audio track, only progressive (muxed) video streams are usable.
        val videoStreams = if (audioStreams.isEmpty()) allVideoStreams.filterNot { it.isVideoOnly } else allVideoStreams

        if (job.option.startsWith("a:") && audioStreams.isEmpty() && info.hlsUrl.isNotBlank()) {
            return downloadManifest(job, info.hlsUrl, tmp, audio = true)
        }
        if (job.option.startsWith("v:") && videoStreams.isEmpty() && info.hlsUrl.isNotBlank()) {
            return downloadManifest(job, info.hlsUrl, tmp, audio = false)
        }

        if (job.option.startsWith("a:")) {
            val audio = chooseAudio(audioStreams, job.option)
            if (audio != null) {
                val ext = extension(audio.format?.suffix).let { if (it == "bin") "m4a" else it }
                val audioLength = audio.itagItem?.contentLength?.takeIf { it > 0 }
                val source = downloadOne(
                    job, audio.content, File(tmp, "$baseName-audio-${safeTag(audio.id)}.$ext"),
                    estimate(audio.bitrate, info.duration, audioLength), expectedExact = audioLength != null
                )
                if (job.option.startsWith("a:mp3:")) {
                    val bitrate = job.option.substringAfterLast(':').toIntOrNull()?.coerceIn(64, 320) ?: 192
                    val output = File(tmp, "$baseName.mp3")
                    return runFfmpeg(job, listOf(
                        "-hide_banner", "-loglevel", "error", "-y", "-i", source.absolutePath,
                        "-vn", "-map_metadata", "-1", "-c:a", "libmp3lame", "-b:a", "${bitrate}k",
                        output.absolutePath
                    ), output).also { job.label = "صوت مباشر MP3 (${bitrate}K)" }
                }
                job.label = "صوت مباشر (${ext.uppercase()})"
                return source
            }

            // If NewPipe exposes only a progressive A/V stream, extract its audio track locally.
            val muxed = videoStreams.filterNot { it.isVideoOnly }.maxByOrNull { it.bitrate }
                ?: throw UserError("لم يوفر الموقع مسارًا صوتيًا صالحًا عبر NewPipe", 422)
            job.note = "لا يوجد مسار صوت منفصل؛ تنزيل المسار المدمج ثم استخراج الصوت"
            Jobs.onProgress()
            val sourceExt = extension(muxed.format?.suffix).let { if (it == "bin") "mp4" else it }
            val sourceLength = muxed.itagItem?.contentLength?.takeIf { it > 0 }
            val source = downloadOne(
                job, muxed.content, File(tmp, "$baseName-source-${safeTag(muxed.id)}.$sourceExt"),
                estimate(muxed.bitrate, info.duration, sourceLength), expectedExact = sourceLength != null
            )
            return if (job.option.startsWith("a:mp3:")) {
                val bitrate = job.option.substringAfterLast(':').toIntOrNull()?.coerceIn(64, 320) ?: 192
                val output = File(tmp, "$baseName.mp3")
                runFfmpeg(job, listOf(
                    "-hide_banner", "-loglevel", "error", "-y", "-i", source.absolutePath,
                    "-vn", "-map_metadata", "-1", "-c:a", "libmp3lame", "-b:a", "${bitrate}k",
                    output.absolutePath
                ), output).also { job.label = "صوت مستخرج MP3 (${bitrate}K)" }
            } else {
                val output = File(tmp, "$baseName.m4a")
                runFfmpeg(job, listOf(
                    "-hide_banner", "-loglevel", "error", "-y", "-i", source.absolutePath,
                    "-vn", "-map_metadata", "-1", "-c:a", "aac", "-b:a", "192k", "-f", "ipod",
                    output.absolutePath
                ), output).also { job.label = "صوت مستخرج (M4A)" }
            }
        }

        val requestedHeight = job.option.substringAfter(':', "best").toIntOrNull()
        val video = chooseVideo(videoStreams, requestedHeight)
            ?: throw UserError("لم يوفر الموقع مسار فيديو صالحًا عبر NewPipe", 422)
        val videoExt = extension(video.format?.suffix).let { if (it == "bin") "mp4" else it }
        val videoLength = video.itagItem?.contentLength?.takeIf { it > 0 }
        val videoSize = estimate(video.bitrate, info.duration, videoLength)
        val videoFile = downloadOne(
            job, video.content, File(tmp, "$baseName-video-${safeTag(video.id)}.$videoExt"), videoSize,
            expectedExact = videoLength != null
        )

        if (!video.isVideoOnly) {
            job.label = "فيديو مباشر (${video.height}p)"
            return videoFile
        }

        val audio = chooseAudio(audioStreams, "a:m4a")
            ?: throw UserError("استخرج NewPipe الفيديو دون مسار صوت متاح للدمج", 422)
        val audioExt = extension(audio.format?.suffix).let { if (it == "bin") "m4a" else it }
        val audioLength = audio.itagItem?.contentLength?.takeIf { it > 0 }
        val audioSize = estimate(audio.bitrate, info.duration, audioLength)
        val audioFile = downloadOne(
            job, audio.content, File(tmp, "$baseName-audio-${safeTag(audio.id)}.$audioExt"), audioSize,
            baseBytes = videoFile.length(), overallTotal = videoSize + audioSize,
            expectedExact = audioLength != null, overallExact = videoLength != null && audioLength != null
        )

        val outExt = if (videoExt == "mp4" && audioExt in setOf("m4a", "mp4")) "mp4" else "mkv"
        val output = File(tmp, "$baseName-${video.height}p-${safeTag(video.id)}-${safeTag(audio.id)}.$outExt")
        val completeMarker = File(tmp, output.name + ".complete")
        if (output.exists() && output.length() > 0L && completeMarker.exists()) return output
        if (output.exists() && !completeMarker.exists()) output.delete()
        val args = mutableListOf(
            "-hide_banner", "-loglevel", "error", "-y",
            "-i", videoFile.absolutePath, "-i", audioFile.absolutePath,
            "-map", "0:v:0", "-map", "1:a:0", "-c:v", "copy", "-c:a", "copy"
        )
        if (outExt == "mp4") args.addAll(listOf("-movflags", "+faststart"))
        args.add(output.absolutePath)
        return runFfmpeg(job, args, output).also {
            completeMarker.createNewFile()
            job.label = "فيديو مدمج (${video.height}p)"
        }
    }


    private fun downloadManifest(job: Job, manifestUrl: String, tmp: File, audio: Boolean): File {
        if (job.stop) throw CancelledException()
        val outputPrefix = "sss-manifest-${job.option.replace(':', '-') }"
        val outputPattern = File(tmp, "$outputPrefix-%(id)s.%(ext)s").absolutePath
        val request = YoutubeDLRequest(manifestUrl)
        request.addOption("--no-playlist")
        request.addOption("--no-warnings")
        request.addOption("--newline")
        request.addOption("--continue")
        request.addOption("--no-overwrites")
        request.addOption("--retries", "4")
        request.addOption("--fragment-retries", "6")
        request.addOption("--socket-timeout", "20")
        if (Prefs.limitKbps > 0) request.addOption("--limit-rate", "${Prefs.limitKbps}K")
        request.addOption("-o", outputPattern)
        if (audio) {
            val parts = job.option.split(':')
            val fmt = if (parts.getOrNull(1) == "mp3") "mp3" else "m4a"
            request.addOption("-x")
            request.addOption("--audio-format", fmt)
            if (fmt == "mp3") request.addOption("--audio-quality", "${parts.getOrNull(2) ?: "192"}K")
        } else {
            request.addOption("-f", "best")
        }
        job.note = "تنزيل بيان HLS عبر yt-dlp بعد استخراج NewPipe"
        val cookieUse = Cookies.prepare(job.url)
        cookieUse.file?.let { request.addOption("--cookies", it.absolutePath) }
        try {
            YoutubeDL.getInstance().execute(request, job.id) { progress, eta, line ->
                if (job.stop) return@execute
                job.progress = min(98.0, progress.toDouble())
                val speedMatch = Regex("at\\s+([0-9.]+)\\s*([KMG]?)i?B/s").find(line)
                if (speedMatch != null) {
                    val value = speedMatch.groupValues[1].toDoubleOrNull() ?: 0.0
                    val multiplier = when (speedMatch.groupValues[2]) { "K" -> 1024.0; "M" -> 1048576.0; "G" -> 1073741824.0; else -> 1.0 }
                    job.speed = (value * multiplier).toLong()
                }
                job.eta = eta.takeIf { it >= 0 }
                Jobs.onProgress()
            }
        } catch (e: Exception) {
            if (job.stop) throw CancelledException()
            throw UserError("فشل تنزيل مسار HLS البديل: ${e.message ?: "خطأ غير معروف"}", 422, e.message)
        } finally {
            Cookies.cleanup(cookieUse)
        }
        if (job.stop) throw CancelledException()
        return tmp.listFiles()?.filter { it.isFile && it.name.startsWith(outputPrefix) && it.length() > 0 && !it.name.endsWith(".part") }
            ?.filter { it.extension.lowercase() in setOf("mp4", "m4v", "mkv", "webm", "mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "ts", "mov", "3gp") }
            ?.maxByOrNull { it.length() }
            ?: throw UserError("لم يُعثر على الملف الناتج من مسار HLS", 422)
    }

    fun cancel(jobId: String) {
        activeCalls.remove(jobId)?.cancel()
        activeProcesses.remove(jobId)?.let { process ->
            runCatching { process.destroy() }
            if (process.isAlive) runCatching { process.destroyForcibly() }
        }
    }

    private fun chooseAudio(streams: List<AudioStream>, option: String): AudioStream? {
        if (streams.isEmpty()) return null
        if (option == "a:m4a") {
            val m4a = streams.firstOrNull { extension(it.format?.suffix) == "m4a" }
            if (m4a != null) return m4a
        }
        return streams.maxByOrNull { it.bitrate }
    }

    private fun chooseVideo(streams: List<VideoStream>, requestedHeight: Int?): VideoStream? {
        if (streams.isEmpty()) return null
        if (requestedHeight == null) return streams.maxByOrNull { it.height * 1_000_000L + it.bitrate }
        val eligible = streams.filter { it.height <= requestedHeight }
        return (eligible.ifEmpty { streams }).maxByOrNull { it.height * 1_000_000L + it.bitrate }
    }

    private fun downloadOne(
        job: Job,
        url: String,
        destination: File,
        expectedSize: Long,
        baseBytes: Long = 0L,
        overallTotal: Long = expectedSize,
        expectedExact: Boolean = false,
        overallExact: Boolean = expectedExact
    ): File {
        destination.parentFile?.mkdirs()
        // A completed stream can be reused if the app was killed between download and muxing.
        if (destination.exists() && destination.length() > 0L) return destination
        val part = File(destination.parentFile, destination.name + ".part")
        var offset = if (part.exists()) part.length() else 0L
        var attemptFromZero = false

        while (true) {
            if (job.stop) throw CancelledException()
            val requestBuilder = Request.Builder().url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Encoding", "identity")
            refererOrigin(job.url).takeIf { it.isNotBlank() }?.let { requestBuilder.header("Referer", it) }
            if (offset > 0) requestBuilder.header("Range", "bytes=$offset-")
            val call = http.newCall(requestBuilder.build())
            activeCalls[job.id] = call
            var completed: File? = null
            var retryFromZero = false
            try {
                call.execute().use { response ->
                    if (response.code == 416) {
                        if (expectedExact && expectedSize > 0 && offset >= expectedSize && part.exists()) {
                            if (!destination.exists() || destination.delete()) {
                                if (part.renameTo(destination)) completed = destination
                            }
                            if (completed == null) throw UserError("تعذر استكمال الملف الجزئي بعد HTTP 416", 422)
                        } else {
                            throw UserError("رفض الخادم استكمال الملف الجزئي (HTTP 416)", 422, "HTTP 416")
                        }
                    } else if (response.code == 206 && !response.header("Content-Range").orEmpty().trim().startsWith("bytes $offset-")) {
                        if (attemptFromZero) throw UserError("أعاد الخادم نطاقًا غير متوافق مع طلب الاستكمال", 422, "Invalid Content-Range")
                        part.delete()
                        offset = 0L
                        attemptFromZero = true
                        retryFromZero = true
                    } else if (offset > 0 && response.code == 200 && !attemptFromZero) {
                        part.delete()
                        offset = 0L
                        attemptFromZero = true
                        retryFromZero = true
                    } else {
                        if (!response.isSuccessful) {
                            throw UserError("رفض خادم الوسائط التنزيل (HTTP ${response.code})", 422, "HTTP ${response.code}")
                        }
                        val body = response.body ?: throw UserError("استجابة الوسائط فارغة", 422)
                        val responseTotal = body.contentLength().takeIf { it > 0 }?.let { it + offset }
                        val total = responseTotal ?: expectedSize
                        if (total > 0) {
                            job.total = if (overallTotal > 0 && baseBytes > 0) overallTotal else total
                            job.totalExact = if (baseBytes > 0) overallExact else (responseTotal != null || expectedExact)
                        }
                        var downloaded = offset
                        var lastBytes = downloaded
                        var lastAt = System.currentTimeMillis()
                        val throttleLimit = Prefs.limitKbps.toLong() * 1024L
                        val throttleStart = System.currentTimeMillis()
                        var throttleBytes = 0L
                        body.byteStream().use { input ->
                            FileOutputStream(part, offset > 0).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    if (job.stop) throw CancelledException()
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    output.write(buffer, 0, count)
                                    downloaded += count
                                    throttleBytes += count
                                    if (throttleLimit > 0) {
                                        val targetMs = throttleBytes * 1000L / throttleLimit
                                        val elapsedMs = System.currentTimeMillis() - throttleStart
                                        if (targetMs > elapsedMs) {
                                            try { Thread.sleep((targetMs - elapsedMs).coerceAtMost(1000L)) }
                                            catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw CancelledException() }
                                        }
                                    }
                                    val now = System.currentTimeMillis()
                                    val elapsed = max(1L, now - lastAt)
                                    if (now - lastAt >= 500) {
                                        val speed = ((downloaded - lastBytes) * 1000L) / elapsed
                                        job.speed = speed
                                        lastBytes = downloaded
                                        lastAt = now
                                    }
                                    val combined = baseBytes + downloaded
                                    val totalForJob = if (overallTotal > 0) overallTotal else total
                                    job.downloaded = combined
                                    if (totalForJob > 0) {
                                        job.total = totalForJob
                                        job.progress = min(98.5, combined * 100.0 / totalForJob)
                                        job.eta = if (job.speed > 0) ((totalForJob - combined).coerceAtLeast(0) / job.speed) else null
                                    }
                                    if (job.note.isNullOrBlank()) job.note = "تنزيل مباشر عبر NewPipe"
                                    Jobs.onProgress()
                                }
                                output.fd.sync()
                            }
                        }
                        if (!part.renameTo(destination)) {
                            destination.delete()
                            if (!part.renameTo(destination)) throw UserError("تعذر حفظ ملف الوسائط المؤقت", 507)
                        }
                        completed = destination
                    }
                }
            } catch (e: java.io.IOException) {
                if (job.stop) throw CancelledException()
                throw UserError("انقطع اتصال مسار الوسائط: ${e.message ?: "خطأ شبكة"}", 503, e.message)
            } finally {
                activeCalls.remove(job.id, call)
            }
            if (completed != null) return completed!!
            if (retryFromZero) continue
        }
    }

    private fun runFfmpeg(job: Job, args: List<String>, output: File): File {
        if (job.stop) throw CancelledException()
        val app = App.instance
        val binary = File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!binary.exists()) throw UserError("محرك FFmpeg غير موجود داخل التطبيق", 500)
        val command = listOf(binary.absolutePath) + args
        val processBuilder = ProcessBuilder(command).redirectErrorStream(true)
        val packages = File(app.noBackupFilesDir, "youtubedl-android/packages")
        val pythonLib = File(packages, "python/usr/lib")
        val ffmpegLib = File(packages, "ffmpeg/usr/lib")
        val ariaLib = File(packages, "aria2c/usr/lib")
        val nativeLib = File(app.applicationInfo.nativeLibraryDir)
        processBuilder.environment()["LD_LIBRARY_PATH"] = listOf(pythonLib, ffmpegLib, ariaLib, nativeLib)
            .filter { it.exists() }.joinToString(":") { it.absolutePath }
        processBuilder.environment()["PATH"] = nativeLib.absolutePath + ":/system/bin:/system/xbin"
        processBuilder.environment()["HOME"] = File(packages, "python/usr").absolutePath
        processBuilder.environment()["TMPDIR"] = app.cacheDir.absolutePath

        job.note = "جاري دمج/تحويل الوسائط عبر FFmpeg"
        job.progress = max(job.progress, 98.5)
        Jobs.onProgress()
        val process = try { processBuilder.start() } catch (e: Exception) {
            throw UserError("تعذر تشغيل FFmpeg: ${e.message}", 500, e.message)
        }
        activeProcesses[job.id] = process
        val tail = StringBuilder()
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (job.stop) {
                        process.destroyForcibly()
                        throw CancelledException()
                    }
                    if (tail.length > 3500) tail.delete(0, tail.length - 2500)
                    tail.append(line).append('\n')
                }
            }
            val exit = process.waitFor()
            if (job.stop) throw CancelledException()
            if (exit != 0 || !output.exists() || output.length() == 0L) {
                throw UserError("فشل دمج أو تحويل الوسائط", 422, tail.toString().takeLast(1500))
            }
            return output
        } catch (e: InterruptedException) {
            process.destroyForcibly()
            throw CancelledException()
        } finally {
            activeProcesses.remove(job.id, process)
        }
    }

    private fun refererOrigin(url: String): String = runCatching {
        val uri = java.net.URI(url)
        "${uri.scheme}://${uri.host}/"
    }.getOrDefault("")

    private fun safeTag(value: String?): String = value.orEmpty()
        .replace(Regex("[^A-Za-z0-9_-]"), "")
        .take(24)
        .ifBlank { "stream" }

    private fun safeFileName(title: String?, fallbackId: String): String {
        val cleaned = title.orEmpty()
            .replace(Regex("[^\\p{L}\\p{N} ._-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
            fallbackId.ifBlank { "sss-download" }
        } else cleaned
    }

    private fun estimate(bitrate: Int, durationSeconds: Long, contentLength: Long?): Long {
        contentLength?.takeIf { it > 0 }?.let { return it }
        if (bitrate > 0 && durationSeconds > 0) return bitrate.toLong() * durationSeconds / 8L
        return 0L
    }

    private fun extension(name: String?): String = when (name.orEmpty().uppercase()) {
        "MPEG_4", "MPEG-4", "MP4" -> "mp4"
        "M4A" -> "m4a"
        "WEBM", "WEBMA", "WEBMA_OPUS", "WEBM OPUS" -> "webm"
        "MP3" -> "mp3"
        "OGG" -> "ogg"
        "OPUS" -> "opus"
        "3GPP", "3GP" -> "3gp"
        else -> name.orEmpty().lowercase().replace(Regex("[^a-z0-9]"), "").ifEmpty { "bin" }
    }

}
