package com.example.ytwatchertest

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.MediaStore
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Watcher {

    data class Video(val id: String, val title: String)
    data class Fetched(val name: String, val videos: List<Video>)
    data class Channel(val url: String, val name: String, val seen: MutableSet<String>)

    private const val BLOCK_COOLDOWN_MS = 2 * 60 * 60 * 1000L   // 2 hours
    private val dataLock = Any()

    private fun prefs(context: Context) =
        context.getSharedPreferences("watcher", Context.MODE_PRIVATE)

    // ---------- Network (Wi-Fi only) ----------

    enum class Net { WIFI_OK, WIFI_NO_INTERNET, MOBILE_ONLY, OFFLINE }

    fun networkStatus(context: Context): Net {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        var wifiConnected = false
        var wifiHasInternet = false
        var mobileHasInternet = false

        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            val hasInternet =
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                wifiConnected = true
                if (hasInternet) wifiHasInternet = true
            } else if (hasInternet) {
                mobileHasInternet = true
            }
        }

        return when {
            wifiHasInternet -> Net.WIFI_OK
            wifiConnected -> Net.WIFI_NO_INTERNET
            mobileHasInternet -> Net.MOBILE_ONLY
            else -> Net.OFFLINE
        }
    }

    fun describe(net: Net): String = when (net) {
        Net.WIFI_OK -> "Wi-Fi connected, internet OK"
        Net.WIFI_NO_INTERNET -> "Wi-Fi has NO internet. Check your modem or hotspot."
        Net.MOBILE_ONLY -> "Not on Wi-Fi. Your mobile data is NOT used."
        Net.OFFLINE -> "No connection at all"
    }

    // Downloads are allowed only on Wi-Fi that really has internet.
    fun canDownload(context: Context): Boolean =
        networkStatus(context) == Net.WIFI_OK

    // ---------- YouTube block and cool-down ----------

    fun looksBlocked(message: String?): Boolean {
        val m = (message ?: "").lowercase()
        return m.contains("not a bot") || m.contains("sign in to confirm")
    }

    private fun blockedUntil(context: Context): Long =
        prefs(context).getLong("blockedUntil", 0L)

    fun inCooldown(context: Context): Boolean =
        System.currentTimeMillis() < blockedUntil(context)

    private fun startCooldown(context: Context) {
        prefs(context).edit()
            .putLong("blockedUntil", System.currentTimeMillis() + BLOCK_COOLDOWN_MS)
            .apply()
    }

    private fun clearCooldown(context: Context) {
        prefs(context).edit().putLong("blockedUntil", 0L).apply()
    }

    fun blockedMessage(context: Context): String {
        val left = blockedUntil(context) - System.currentTimeMillis()
        val minutes = if (left <= 0) 0 else (left + 59999) / 60000
        return "YouTube blocked this network.\nTrying again later (in about $minutes minutes)."
    }

    // ---------- Engine ----------

    // Starts yt-dlp and ffmpeg. Updates yt-dlp (only on Wi-Fi) if the last update was over 12 hours ago.
    fun startEngine(context: Context, onStep: (String) -> Unit = {}) {
        YoutubeDL.getInstance().init(context)
        FFmpeg.getInstance().init(context)

        val last = prefs(context).getLong("lastUpdate", 0L)
        val now = System.currentTimeMillis()
        if (now - last > 12 * 60 * 60 * 1000L && canDownload(context)) {
            onStep("Step 1: updating yt-dlp (this can be slow)...")
            try {
                YoutubeDL.getInstance().updateYoutubeDL(
                    context,
                    YoutubeDL.UpdateChannel.NIGHTLY
                )
                prefs(context).edit().putLong("lastUpdate", now).apply()
            } catch (e: Exception) {
                // Update failed. Keep using the current engine.
            }
        }
    }

    // ---------- Saved channels (many) ----------

    private fun saveChannels(context: Context, list: List<Channel>) {
        val arr = JSONArray()
        for (c in list) {
            val o = JSONObject()
            o.put("url", c.url)
            o.put("name", c.name)
            val s = JSONArray()
            for (id in c.seen) s.put(id)
            o.put("seen", s)
            arr.put(o)
        }
        prefs(context).edit().putString("channels", arr.toString()).apply()
    }

    // Moves the old single channel (from the earlier app version) into the new list.
    private fun migrateOldChannel(context: Context) {
        val p = prefs(context)
        if (p.contains("channels")) return
        val oldUrl = p.getString("channel", null) ?: return
        val oldSeen = (p.getStringSet("seen", emptySet()) ?: emptySet()).toMutableSet()
        val name = oldUrl.substringAfter("youtube.com/").substringBefore("/videos")
        saveChannels(context, listOf(Channel(oldUrl, name, oldSeen)))
    }

    fun loadChannels(context: Context): MutableList<Channel> {
        synchronized(dataLock) {
            migrateOldChannel(context)
            val text = prefs(context).getString("channels", "[]") ?: "[]"
            val arr = JSONArray(text)
            val list = mutableListOf<Channel>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val seen = mutableSetOf<String>()
                val s = o.optJSONArray("seen")
                if (s != null) {
                    for (j in 0 until s.length()) seen.add(s.getString(j))
                }
                val url = o.getString("url")
                list.add(Channel(url, o.optString("name", url), seen))
            }
            return list
        }
    }

    private fun markSeen(context: Context, url: String, id: String) {
        synchronized(dataLock) {
            val list = loadChannels(context)
            val channel = list.firstOrNull { it.url == url }
            if (channel != null) {
                channel.seen.add(id)
                saveChannels(context, list)
            }
        }
    }

    private fun unmarkSeen(context: Context, url: String, id: String) {
        synchronized(dataLock) {
            val list = loadChannels(context)
            val channel = list.firstOrNull { it.url == url }
            if (channel != null) {
                channel.seen.remove(id)
                saveChannels(context, list)
            }
        }
    }

    fun removeChannel(context: Context, url: String) {
        synchronized(dataLock) {
            val list = loadChannels(context)
            list.removeAll { it.url == url }
            saveChannels(context, list)
        }
    }

    // ---------- Download history ----------

    private fun addHistory(context: Context, title: String, channelName: String) {
        synchronized(dataLock) {
            val old = JSONArray(prefs(context).getString("history", "[]") ?: "[]")
            val fresh = JSONArray()
            fresh.put(
                JSONObject()
                    .put("t", System.currentTimeMillis())
                    .put("title", title)
                    .put("channel", channelName)
            )
            for (i in 0 until minOf(old.length(), 99)) fresh.put(old.get(i))
            prefs(context).edit().putString("history", fresh.toString()).apply()
        }
    }

    fun historyText(context: Context, limit: Int = 30): String {
        val arr = synchronized(dataLock) {
            JSONArray(prefs(context).getString("history", "[]") ?: "[]")
        }
        if (arr.length() == 0) return "No videos downloaded yet."

        val format = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
        val sb = StringBuilder()
        for (i in 0 until minOf(arr.length(), limit)) {
            val o = arr.getJSONObject(i)
            sb.append(format.format(Date(o.getLong("t")))).append("\n")
            sb.append(o.optString("title")).append("\n")
            sb.append("(").append(o.optString("channel")).append(")\n\n")
        }
        return sb.toString().trim()
    }

    // ---------- Channel reading ----------

    fun fixChannelUrl(raw: String): String {
        val trimmed = raw.trim()
        val cleaned = if (trimmed.contains("list=")) trimmed else trimmed.substringBefore("?")
        val url = cleaned.trimEnd('/')
        val isChannel = url.contains("/@") || url.contains("/channel/") ||
                url.contains("/c/") || url.contains("/user/")
        val hasTab = url.endsWith("/videos") || url.endsWith("/streams") ||
                url.endsWith("/shorts") || url.endsWith("/live")
        return if (isChannel && !hasTab) "$url/videos" else url
    }

    fun fetchChannel(url: String, count: Int): Fetched {
        val request = YoutubeDLRequest(url)
        request.addOption("--flat-playlist")
        request.addOption("-J")
        request.addOption("--playlist-end", count.toString())
        val response = YoutubeDL.getInstance().execute(request)

        val json = JSONObject(response.out)
        val name = listOf(
            json.optString("channel"),
            json.optString("uploader"),
            json.optString("title")
        ).firstOrNull { it.isNotEmpty() && it != "null" } ?: url

        val entries = json.optJSONArray("entries") ?: return Fetched(name, emptyList())
        val list = mutableListOf<Video>()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            val id = entry.optString("id")
            if (id.isNotEmpty()) list.add(Video(id, entry.optString("title", "Untitled")))
        }
        return Fetched(name, list)
    }

    fun addChannel(context: Context, rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return "Paste a channel link first."

        val looksLikeVideo = (trimmed.contains("watch?v=") || trimmed.contains("youtu.be/")) &&
                !trimmed.contains("/@") && !trimmed.contains("/channel/")
        if (looksLikeVideo) {
            return "This looks like a single video link.\n" +
                    "Please paste a CHANNEL link (it looks like youtube.com/@name)."
        }

        val url = fixChannelUrl(trimmed)
        if (loadChannels(context).any { it.url == url }) {
            return "You are already watching this channel."
        }

        val fetched = fetchChannel(url, 10)
        if (fetched.videos.isEmpty()) {
            return "Could not find any videos at:\n$url\n\nNothing was saved. Is this a channel link?"
        }

        synchronized(dataLock) {
            val list = loadChannels(context)
            list.add(Channel(url, fetched.name, fetched.videos.map { it.id }.toMutableSet()))
            saveChannels(context, list)
        }
        return "Now watching: ${fetched.name}\n\n" +
                "Marked ${fetched.videos.size} existing videos as already seen.\n" +
                "Only NEW uploads will be downloaded from now on."
    }

    // Test helper: makes the newest video of every channel count as new again.
    fun pretendNewest(context: Context): String {
        val channels = loadChannels(context)
        if (channels.isEmpty()) return "No channels yet. Add a channel first."

        val sb = StringBuilder("OK. These videos will now count as NEW:\n")
        for (ch in channels) {
            val newest = fetchChannel(ch.url, 1).videos
            if (newest.isNotEmpty()) {
                unmarkSeen(context, ch.url, newest[0].id)
                sb.append("- ${newest[0].title}\n")
            }
        }
        sb.append("\nNow tap 'Check now' (or 'Test: run background check').")
        return sb.toString()
    }

    // ---------- Download and save ----------

    // Copies a finished video into the phone's Movies/HostelFetch folder.
    private fun saveToMovies(context: Context, file: File): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false

        val name = file.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val mime = when (file.extension.lowercase()) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            else -> "video/mp4"
        }

        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/YTWatcher")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: return false

        return try {
            val out = resolver.openOutputStream(uri)
            if (out == null) {
                resolver.delete(uri, null, null)
                false
            } else {
                out.use { output -> file.inputStream().use { it.copyTo(output) } }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            false
        }
    }

    // One yt-dlp try. clientArgs = null means the normal way.
    private fun runYtDlp(video: Video, temp: File, clientArgs: String?) {
        val request = YoutubeDLRequest("https://www.youtube.com/watch?v=${video.id}")
        request.addOption("-o", temp.absolutePath + "/%(upload_date)s - %(title)s.%(ext)s")
        request.addOption("-f", "bv*[height<=360]+ba/b[height<=360]/b")
        request.addOption("--merge-output-format", "mp4")
        if (clientArgs != null) request.addOption("--extractor-args", clientArgs)
        YoutubeDL.getInstance().execute(request)
    }

    private fun downloadVideo(context: Context, video: Video): String {
        val temp = File(context.getExternalFilesDir(null), "temp_${video.id}")

        // Fallback plan: normal way, then the android_vr way, then the normal way again.
        val attempts = listOf<String?>(null, "youtube:player_client=android_vr", null)
        var lastError: Exception? = null

        for ((index, clientArgs) in attempts.withIndex()) {
            temp.deleteRecursively()
            temp.mkdirs()
            try {
                runYtDlp(video, temp, clientArgs)
                lastError = null
                break
            } catch (e: Exception) {
                lastError = e
                // Only a YouTube block is worth another try. Other errors stop right away.
                if (!looksBlocked(e.message)) throw e
                if (index < attempts.size - 1) Thread.sleep(5000)
            }
        }
        lastError?.let { throw it }

        val videoTypes = listOf("mp4", "mkv", "webm", "mov")
        val result = temp.listFiles()
            ?.filter { it.extension.lowercase() in videoTypes }
            ?.maxByOrNull { it.length() }
            ?: throw Exception("Download finished, but no video file was found.")

        if (saveToMovies(context, result)) {
            temp.deleteRecursively()
            return "Movies/YTWatcher"
        }

        val backup = File(context.getExternalFilesDir(null), "downloads")
        backup.mkdirs()
        result.copyTo(File(backup, result.name), overwrite = true)
        temp.deleteRecursively()
        return "the app's own folder (could not copy to Movies)"
    }

    // One check-and-download pass over ALL channels.
    // Used by the button AND by the background job.
    // ignoreCooldown = true is used by the 'Check now' button (you pressed it yourself).
    @Synchronized
    fun runCheck(
        context: Context,
        ignoreCooldown: Boolean = false,
        onProgress: (String) -> Unit = {}
    ): String {
        val channels = loadChannels(context)
        if (channels.isEmpty()) return "No channels yet. Add a channel first."
        if (!ignoreCooldown && inCooldown(context)) return blockedMessage(context)

        val report = StringBuilder()
        var anyFresh = false

        for ((channelIndex, ch) in channels.withIndex()) {
            if (channelIndex > 0) Thread.sleep(3000)   // short pause between channels

            val latest = try {
                fetchChannel(ch.url, 5).videos
            } catch (e: Exception) {
                if (looksBlocked(e.message)) {
                    startCooldown(context)
                    report.append(blockedMessage(context))
                    return report.toString()
                }
                report.append("${ch.name}: could not read this channel.\n\n")
                continue
            }

            val fresh = latest.filter { it.id !in ch.seen }
            if (fresh.isEmpty()) continue

            anyFresh = true
            report.append("${ch.name}: ${fresh.size} new video(s)\n\n")

            for ((i, video) in fresh.reversed().withIndex()) {
                // Stop if the phone left Wi-Fi in the middle of the work.
                if (!canDownload(context)) {
                    report.append("STOPPED: ${describe(networkStatus(context))}.\nWill try again later.\n")
                    return report.toString()
                }
                onProgress("Downloading:\n${video.title}\n\n$report")
                try {
                    val where = downloadVideo(context, video)
                    markSeen(context, ch.url, video.id)
                    ch.seen.add(video.id)
                    addHistory(context, video.title, ch.name)
                    clearCooldown(context)
                    report.append("DONE: ${video.title}\n   Saved in $where\n\n")
                    if (i < fresh.size - 1) Thread.sleep(3000)   // short pause between videos
                } catch (e: Exception) {
                    if (looksBlocked(e.message)) {
                        startCooldown(context)
                        report.append("\n${blockedMessage(context)}\n")
                        return report.toString()
                    }
                    report.append("FAILED: ${video.title}\n${e.message}\n\n")
                }
            }
        }

        if (!anyFresh && report.isEmpty()) {
            return "No new videos.\n(Checked ${channels.size} channel(s).)"
        }
        return report.toString()
    }

    // ---------- Last run message ----------

    fun saveLastRun(context: Context, message: String) {
        prefs(context).edit()
            .putLong("lastRunAt", System.currentTimeMillis())
            .putString("lastRunMessage", message)
            .apply()
    }

    fun lastRun(context: Context): String {
        val at = prefs(context).getLong("lastRunAt", 0L)
        val message = prefs(context).getString("lastRunMessage", null)
        if (at == 0L || message == null) return "No auto-check has run yet."

        val minutes = (System.currentTimeMillis() - at) / 60000
        val ago = when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes minutes ago"
            minutes < 24 * 60 -> "${minutes / 60} hours ${minutes % 60} minutes ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
        return "Ran $ago\n$message"
    }
}