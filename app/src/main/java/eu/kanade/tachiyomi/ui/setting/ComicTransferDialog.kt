package eu.kanade.tachiyomi.ui.setting

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.util.storage.DiskUtil
import org.json.JSONArray
import org.json.JSONObject
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

private data class TransferSource(
    val name: String,
    val mangaCount: Int
)

private data class TransferFile(
    val relPath: String,
    val size: Long
)

private data class TransferChapter(
    val source: String,
    val manga: String,
    val name: String,
    val files: List<TransferFile>
) {
    val totalBytes: Long get() = files.sumOf { it.size }
}

private data class TransferManga(
    val source: String,
    val name: String,
    val chapters: List<TransferChapter>
) {
    val key: String get() = "$source||$name"
    val totalBytes: Long get() = chapters.sumOf { it.totalBytes }
}

private data class SharedDoc(
    val id: Int,
    val name: String,
    val size: Long,
    val uri: Uri? = null
)

private data class DiscoveredSender(
    val name: String,
    val hostPort: String,
    val mode: String
)

private object TransferUiUtil {
    const val HTTP_PORT = 8080
    const val DISCOVERY_PORT = 8081
    const val DISCOVER_REQ = "TACHI_TRANSFER_DISCOVER"
    const val DISCOVER_ACK = "TACHI_TRANSFER_HERE"

    val accentBlue = Color.parseColor("#1976D2")
    val mutedGray = Color.parseColor("#607D8B")
    val cardBg = Color.parseColor("#FFFFFF")
    val surfaceBg = Color.parseColor("#F4F6F9")
    val titleColor = Color.parseColor("#1F2937")
    val subtitleColor = Color.parseColor("#6B7280")
    val badgeBg = Color.parseColor("#E3F2FD")
    val dividerColor = Color.parseColor("#CBD5E1")
    val uncheckedBorder = Color.parseColor("#64748B")

    fun dp(context: Context, value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }

    fun roundedBg(
        color: Int,
        radiusDp: Int,
        context: Context,
        strokeColor: Int? = null,
        strokeWidthDp: Int = 1
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(context, radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(context, strokeWidthDp), strokeColor)
        }
    }

    fun makeCheckBadge(context: Context, checked: Boolean, sizeDp: Int = 24): TextView {
        return TextView(context).apply {
            val px = dp(context, sizeDp)
            layoutParams = ViewGroup.LayoutParams(px, px)
            gravity = Gravity.CENTER
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            if (checked) {
                text = "✓"
                setTextColor(Color.WHITE)
                background = roundedBg(accentBlue, sizeDp / 2, context, Color.WHITE, 1)
            } else {
                text = ""
                setTextColor(Color.TRANSPARENT)
                background = roundedBg(Color.parseColor("#E6FFFFFF"), sizeDp / 2, context, uncheckedBorder, 2)
            }
        }
    }

    fun makeBottomGradient(): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.TRANSPARENT,
                Color.parseColor("#99000000"),
                Color.parseColor("#E6000000")
            )
        )
    }

    fun makeActionButton(context: Context, label: String, bgColor: Int, textColor: Int = Color.WHITE): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textColor)
            background = roundedBg(bgColor, 8, context)
            setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8))
            minHeight = dp(context, 38)
            minimumHeight = dp(context, 38)
        }
    }

    fun normalizeMatchKey(raw: String): String {
        return raw.lowercase().replace(Regex("[^a-z0-9]"), "")
    }

    fun getLocalIp(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            val list = mutableListOf<String>()
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            list.add(ip)
                        }
                    }
                }
            }
            list.firstOrNull { it.startsWith("192.168.") } ?: list.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun getBroadcastAddresses(): List<InetAddress> {
        val result = linkedSetOf<InetAddress>()
        try {
            result.add(InetAddress.getByName("255.255.255.255"))
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result.toList()
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (ia in nif.interfaceAddresses) {
                    val addr = ia.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        ia.broadcast?.let { result.add(it) }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result.toList()
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format("%.1f MB", mb)
        return String.format("%.2f GB", mb / 1024.0)
    }

    fun isImageName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf("jpg", "jpeg", "png", "webp")
    }
}

private class TransferHttpServer(
    private val context: Context,
    private val comicRoot: UniFile?,
    private val sharedDocs: List<SharedDoc>,
    private val port: Int = TransferUiUtil.HTTP_PORT
) {
    private var serverSocket: ServerSocket? = null
    private var discoverySocket: DatagramSocket? = null
    private val running = AtomicBoolean(false)
    private val pool = Executors.newCachedThreadPool()

    private val mangaCoverIndex: Map<String, Manga> by lazy {
        if (comicRoot == null) return@lazy emptyMap()
        try {
            val db: DatabaseHelper = Injekt.get()
            val all = db.getMangas()
            val map = HashMap<String, Manga>(all.size * 2)
            for (m in all) {
                val safeTitle = DiskUtil.buildValidFilename(m.title)
                map[safeTitle.lowercase()] = m
                map[m.title.lowercase()] = m
                map[TransferUiUtil.normalizeMatchKey(safeTitle)] = m
                map[TransferUiUtil.normalizeMatchKey(m.title)] = m
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private val coverCache: CoverCache? by lazy {
        try {
            Injekt.get<CoverCache>()
        } catch (_: Exception) {
            null
        }
    }

    fun start(onStarted: (String) -> Unit, onError: (Exception) -> Unit) {
        if (running.getAndSet(true)) return
        startDiscoveryResponder()
        Thread {
            try {
                val socket = ServerSocket(port)
                serverSocket = socket
                val ip = TransferUiUtil.getLocalIp() ?: "192.168.x.x"
                onStarted("$ip:$port")

                while (running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    pool.execute { handleClient(client) }
                }
            } catch (e: Exception) {
                if (running.get()) onError(e)
            } finally {
                running.set(false)
                try { discoverySocket?.close() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun startDiscoveryResponder() {
        Thread {
            try {
                val udp = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(TransferUiUtil.DISCOVERY_PORT))
                }
                discoverySocket = udp
                val mode = if (comicRoot != null) "Komik" else "File Lain"
                val deviceName = Build.MODEL?.ifBlank { "HP Pengirim" } ?: "HP Pengirim"
                val buf = ByteArray(512)

                while (running.get()) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        udp.receive(packet)
                    } catch (_: Exception) {
                        break
                    }
                    val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    if (msg == TransferUiUtil.DISCOVER_REQ) {
                        val reply = "${TransferUiUtil.DISCOVER_ACK}|$deviceName|$port|$mode"
                            .toByteArray(Charsets.UTF_8)
                        val resp = DatagramPacket(reply, reply.size, packet.address, packet.port)
                        try { udp.send(resp) } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { discoverySocket?.close() } catch (_: Exception) {}
                discoverySocket = null
            }
        }.start()
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        try { discoverySocket?.close() } catch (_: Exception) {}
        serverSocket = null
        discoverySocket = null
        pool.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 90_000
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine() ?: return
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }

                val parts = requestLine.split(" ")
                if (parts.size < 2 || parts[0] != "GET") {
                    sendResponse(s, 405, "text/plain", "Method Not Allowed")
                    return
                }

                val rawTarget = parts[1]
                val path = rawTarget.substringBefore("?")
                val query = rawTarget.substringAfter("?", "")
                val out = BufferedOutputStream(s.getOutputStream())

                when (path) {
                    "/" -> sendResponse(s, 200, "text/html; charset=utf-8", buildBrowserHtml())
                    "/sources" -> {
                        val json = if (comicRoot != null) scanSourcesJson() else buildDocsJson()
                        sendResponse(s, 200, "application/json; charset=utf-8", json.toString())
                    }
                    "/list" -> {
                        val json = if (comicRoot != null) {
                            val srcFilter = getQueryParam(query, "source")?.let {
                                URLDecoder.decode(it, "UTF-8")
                            }
                            scanComicsJson(srcFilter)
                        } else {
                            buildDocsJson()
                        }
                        sendResponse(s, 200, "application/json; charset=utf-8", json.toString())
                    }
                    "/cover" -> {
                        val root = comicRoot ?: return sendResponse(s, 404, "text/plain", "Not comic mode")
                        val srcEnc = getQueryParam(query, "source") ?: return sendResponse(s, 400, "text/plain", "Missing source")
                        val mangaEnc = getQueryParam(query, "manga") ?: return sendResponse(s, 400, "text/plain", "Missing manga")
                        val srcName = URLDecoder.decode(srcEnc, "UTF-8")
                        val mangaName = URLDecoder.decode(mangaEnc, "UTF-8")
                        serveCoverThumbnail(s, out, root, srcName, mangaName)
                    }
                    "/file" -> {
                        if (comicRoot != null) {
                            val relEncoded = getQueryParam(query, "path")
                                ?: return sendResponse(s, 400, "text/plain", "Missing path")
                            val relPath = URLDecoder.decode(relEncoded, "UTF-8")
                            serveUniFile(s, out, comicRoot, relPath)
                        } else {
                            val idStr = getQueryParam(query, "id")
                                ?: return sendResponse(s, 400, "text/plain", "Missing id")
                            val doc = sharedDocs.firstOrNull { it.id == idStr.toIntOrNull() }
                                ?: return sendResponse(s, 404, "text/plain", "File not found")
                            serveSharedDoc(s, out, doc)
                        }
                    }
                    else -> sendResponse(s, 404, "text/plain", "Not Found")
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun getQueryParam(query: String, key: String): String? {
        val prefix = "$key="
        return query.split("&").firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
    }

    // Ringan: hanya baca daftar folder sumber + hitung jumlah folder komik
    private fun scanSourcesJson(): JSONObject {
        val rootDir = comicRoot ?: return JSONObject().put("mode", "comics").put("sources", JSONArray())
        val arr = JSONArray()
        val sourceDirs = rootDir.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.isNullOrEmpty() }
            .sortedBy { it.name.orEmpty().lowercase() }

        for (srcDir in sourceDirs) {
            val srcName = srcDir.name ?: continue
            val mangaCount = srcDir.listFiles().orEmpty().count { it.isDirectory && !it.name.isNullOrEmpty() }
            if (mangaCount > 0) {
                arr.put(
                    JSONObject()
                        .put("name", srcName)
                        .put("count", mangaCount)
                )
            }
        }
        return JSONObject()
            .put("mode", "comics")
            .put("sources", arr)
    }

    private fun findRealCoverBytes(mangaDirName: String): ByteArray? {
        val cache = coverCache ?: return null
        val matched = mangaCoverIndex[mangaDirName.lowercase()]
            ?: mangaCoverIndex[TransferUiUtil.normalizeMatchKey(mangaDirName)]
            ?: return null

        val customFile = try { cache.getCustomCoverFile(matched) } catch (_: Exception) { null }
        if (customFile != null && customFile.isFile && customFile.length() > 0) {
            return try { customFile.readBytes() } catch (_: Exception) { null }
        }

        val normalFile = try { cache.getCoverFile(matched) } catch (_: Exception) { null }
        if (normalFile != null && normalFile.isFile && normalFile.length() > 0) {
            return try { normalFile.readBytes() } catch (_: Exception) { null }
        }
        return null
    }

    private fun serveCoverThumbnail(
        socket: Socket,
        out: BufferedOutputStream,
        rootDir: UniFile,
        sourceName: String,
        mangaName: String
    ) {
        if (sourceName.contains("..") || mangaName.contains("..")) {
            sendResponse(socket, 400, "text/plain", "Invalid name")
            return
        }

        val rawBytes = findRealCoverBytes(mangaName)
            ?: rootDir.findFile(sourceName)?.findFile(mangaName)?.let { extractCoverBytesFromFolder(it) }
            ?: return sendResponse(socket, 404, "text/plain", "No cover")

        val thumbBytes = createThumbnailJpeg(rawBytes) ?: rawBytes
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: image/jpeg\r\n")
            append("Content-Length: ${thumbBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(thumbBytes)
        out.flush()
    }

    private fun extractCoverBytesFromFolder(mangaDir: UniFile): ByteArray? {
        val entries = mangaDir.listFiles().orEmpty()
            .sortedBy { it.name.orEmpty().lowercase() }

        val coverFile = entries.firstOrNull {
            it.isFile && it.name.orEmpty().substringBeforeLast('.').equals("cover", ignoreCase = true) &&
                TransferUiUtil.isImageName(it.name.orEmpty())
        }
        if (coverFile != null) {
            return try {
                coverFile.openInputStream().use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
        }

        for (entry in entries) {
            if (entry.isDirectory) {
                val firstImg = entry.listFiles().orEmpty()
                    .filter { it.isFile && TransferUiUtil.isImageName(it.name.orEmpty()) }
                    .minByOrNull { it.name.orEmpty().lowercase() }
                if (firstImg != null) {
                    return try {
                        firstImg.openInputStream().use { it.readBytes() }
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }

        for (entry in entries) {
            val ext = entry.name.orEmpty().substringAfterLast('.', "").lowercase()
            if (entry.isFile && ext in setOf("cbz", "zip")) {
                try {
                    ZipInputStream(BufferedInputStream(entry.openInputStream())).use { zip ->
                        var ze = zip.nextEntry
                        while (ze != null) {
                            if (!ze.isDirectory && TransferUiUtil.isImageName(ze.name)) {
                                val bos = ByteArrayOutputStream()
                                val buf = ByteArray(16 * 1024)
                                var r: Int
                                while (zip.read(buf).also { r = it } != -1) {
                                    bos.write(buf, 0, r)
                                }
                                return bos.toByteArray()
                            }
                            ze = zip.nextEntry
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
        return null
    }

    private fun createThumbnailJpeg(raw: ByteArray): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > 260 || bounds.outHeight / sample > 360) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return null
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos)
            bmp.recycle()
            bos.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun buildBrowserHtml(): String {
        return buildString {
            append("<!DOCTYPE html><html><head><meta charset='utf-8'>")
            append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
            append("<title>Transfer Wi-Fi</title></head>")
            append("<body style='font-family:sans-serif;padding:16px'>")
            if (comicRoot != null) {
                append("<h2>Mode Kirim Komik Aktif</h2>")
                append("<p>Buka menu <b>Transfer Wi-Fi &rarr; Terima dari HP Lain</b> di aplikasi TachiyomiAZ penerima.</p>")
            } else {
                append("<h2>File yang Dibagikan</h2><ul>")
                for (doc in sharedDocs) {
                    val safeName = doc.name.replace("<", "&lt;").replace(">", "&gt;")
                    append("<li style='margin:10px 0'><a href='/file?id=${doc.id}'>$safeName</a> (${TransferUiUtil.formatSize(doc.size)})</li>")
                }
                append("</ul>")
            }
            append("</body></html>")
        }
    }

    private fun buildDocsJson(): JSONObject {
        val arr = JSONArray()
        for (doc in sharedDocs) {
            arr.put(
                JSONObject()
                    .put("id", doc.id)
                    .put("name", doc.name)
                    .put("size", doc.size)
            )
        }
        return JSONObject()
            .put("mode", "files")
            .put("files", arr)
    }

    private fun serveSharedDoc(socket: Socket, out: BufferedOutputStream, doc: SharedDoc) {
        val uri = doc.uri ?: return sendResponse(socket, 404, "text/plain", "Missing URI")
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: return sendResponse(socket, 404, "text/plain", "Cannot open file")

        val safeName = doc.name.replace("\"", "_")
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Disposition: attachment; filename=\"$safeName\"\r\n")
            if (doc.size > 0) append("Content-Length: ${doc.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.UTF_8))

        val buffer = ByteArray(64 * 1024)
        BufferedInputStream(inputStream).use { input ->
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                out.write(buffer, 0, read)
            }
        }
        out.flush()
    }

    private fun serveUniFile(socket: Socket, out: BufferedOutputStream, rootDir: UniFile, relPath: String) {
        val segments = relPath.split("/").filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == ".." || it == "." }) {
            sendResponse(socket, 400, "text/plain", "Invalid path")
            return
        }

        var current: UniFile? = rootDir
        for (seg in segments) {
            current = current?.findFile(seg)
            if (current == null) break
        }

        val target = current
        if (target == null || !target.isFile) {
            sendResponse(socket, 404, "text/plain", "File not found")
            return
        }

        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: ${target.length()}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.UTF_8))

        val buffer = ByteArray(64 * 1024)
        BufferedInputStream(target.openInputStream()).use { input ->
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                out.write(buffer, 0, read)
            }
        }
        out.flush()
    }

    // Jika sourceFilter diisi, HANYA pindai 1 folder sumber tersebut agar ringan & anti-timeout
    private fun scanComicsJson(sourceFilter: String? = null): JSONObject {
        val rootDir = comicRoot ?: return JSONObject().put("mode", "comics").put("manga", JSONArray())
        val mangaArray = JSONArray()
        val sourceDirs = if (!sourceFilter.isNullOrEmpty()) {
            listOfNotNull(rootDir.findFile(sourceFilter)?.takeIf { it.isDirectory })
        } else {
            rootDir.listFiles().orEmpty()
                .filter { it.isDirectory && !it.name.isNullOrEmpty() }
                .sortedBy { it.name.orEmpty().lowercase() }
        }

        for (sourceDir in sourceDirs) {
            val sourceName = sourceDir.name ?: continue
            val mangaDirs = sourceDir.listFiles().orEmpty()
                .filter { it.isDirectory && !it.name.isNullOrEmpty() }
                .sortedBy { it.name.orEmpty().lowercase() }

            for (mangaDir in mangaDirs) {
                val mangaName = mangaDir.name ?: continue
                val chaptersArray = JSONArray()
                val entries = mangaDir.listFiles().orEmpty()
                    .sortedBy { it.name.orEmpty().lowercase() }

                for (entry in entries) {
                    val entryName = entry.name ?: continue
                    val filesArray = JSONArray()

                    if (entry.isDirectory) {
                        val images = entry.listFiles().orEmpty()
                            .filter { it.isFile && !it.name.isNullOrEmpty() }
                            .sortedBy { it.name.orEmpty().lowercase() }
                        for (f in images) {
                            val rel = "$sourceName/$mangaName/$entryName/${f.name}"
                            filesArray.put(JSONObject().put("relPath", rel).put("size", f.length()))
                        }
                    } else if (entry.isFile && entryName.substringAfterLast('.', "").lowercase() in setOf("cbz", "zip")) {
                        val rel = "$sourceName/$mangaName/$entryName"
                        filesArray.put(JSONObject().put("relPath", rel).put("size", entry.length()))
                    }

                    if (filesArray.length() > 0) {
                        chaptersArray.put(
                            JSONObject()
                                .put("name", entryName)
                                .put("files", filesArray)
                        )
                    }
                }

                if (chaptersArray.length() > 0) {
                    mangaArray.put(
                        JSONObject()
                            .put("source", sourceName)
                            .put("name", mangaName)
                            .put("chapters", chaptersArray)
                    )
                }
            }
        }
        return JSONObject()
            .put("mode", "comics")
            .put("manga", mangaArray)
    }

    private fun sendResponse(socket: Socket, code: Int, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val status = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }
}

object ComicTransferDialog {
    private val main = Handler(Looper.getMainLooper())
    private var activeServer: TransferHttpServer? = null
    private val coverCache = LruCache<String, Bitmap>(64)
    private val coverPool = Executors.newFixedThreadPool(4)
    private const val PREF_NAME = "comic_transfer_prefs"
    private const val KEY_LAST_HOST = "last_host"

    private fun AlertDialog.showWithVisibleButtons(): AlertDialog {
        setOnShowListener {
            getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(TransferUiUtil.accentBlue)
            getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(TransferUiUtil.mutedGray)
            getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(TransferUiUtil.accentBlue)
        }
        show()
        return this
    }

    private fun saveLastHost(context: Context, host: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_HOST, host)
            .apply()
    }

    private fun getLastHost(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_HOST, "")
            .orEmpty()
    }

    fun show(
        context: Context,
        downloadsUriString: String,
        onPickOtherFiles: () -> Unit
    ) {
        val options = arrayOf(
            "Kirim Komik (Server Wi-Fi)",
            "Kirim File Lain (APK, Foto, Video, dll.)",
            "Terima dari HP Lain (Auto-Deteksi)"
        )
        AlertDialog.Builder(context)
            .setTitle("Transfer Wi-Fi")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val rootDir = UniFile.fromUri(context, Uri.parse(downloadsUriString))
                        if (rootDir == null || !rootDir.exists()) {
                            Toast.makeText(context, "Folder download tidak ditemukan.", Toast.LENGTH_LONG).show()
                        } else {
                            startServerDialog(context, comicRoot = rootDir, docs = emptyList())
                        }
                    }
                    1 -> onPickOtherFiles()
                    2 -> startReceivePicker(context, downloadsUriString)
                }
            }
            .setNegativeButton("Batal", null)
            .create()
            .showWithVisibleButtons()
    }

    fun startSharingPickedUris(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val docs = uris.mapIndexed { index, uri ->
            val info = queryUriMeta(context, uri)
            SharedDoc(
                id = index + 1,
                name = info.first ?: "file_${index + 1}",
                size = info.second,
                uri = uri
            )
        }
        startServerDialog(context, comicRoot = null, docs = docs)
    }

    private fun queryUriMeta(context: Context, uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size: Long = -1L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        } catch (_: Exception) {
        }
        return name to size
    }

    private fun startServerDialog(
        context: Context,
        comicRoot: UniFile?,
        docs: List<SharedDoc>
    ) {
        activeServer?.stop()
        val server = TransferHttpServer(context.applicationContext, comicRoot, docs, TransferUiUtil.HTTP_PORT)
        activeServer = server

        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TransferUiUtil.surfaceBg)
            setPadding(
                TransferUiUtil.dp(context, 18),
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 18),
                TransferUiUtil.dp(context, 14)
            )
        }

        val titleView = TextView(context).apply {
            text = if (comicRoot != null) "Mode Kirim Komik Aktif" else "Kirim ${docs.size} File Aktif"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        val statusView = TextView(context).apply {
            text = "Menyalakan server & deteksi otomatis..."
            textSize = 14f
            setTextColor(TransferUiUtil.titleColor)
            setPadding(0, TransferUiUtil.dp(context, 10), 0, TransferUiUtil.dp(context, 14))
        }
        val stopBtn = TransferUiUtil.makeActionButton(context, "Stop Server", TransferUiUtil.mutedGray)

        rootLayout.addView(titleView)
        rootLayout.addView(statusView)
        rootLayout.addView(
            LinearLayout(context).apply {
                gravity = Gravity.END
                addView(stopBtn)
            }
        )

        val stopServer = {
            server.stop()
            if (activeServer === server) activeServer = null
        }

        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(true)
            .setOnCancelListener { stopServer() }
            .create()

        stopBtn.setOnClickListener {
            stopServer()
            dialog.dismiss()
        }
        dialog.show()

        server.start(
            onStarted = { addr ->
                main.post {
                    statusView.text = if (comicRoot != null) {
                        "Siap ditemukan otomatis!\n\n" +
                            "Di HP penerima cukup buka:\nTransfer Wi-Fi → Terima dari HP Lain\n\n" +
                            "IP cadangan (manual):\n$addr"
                    } else {
                        "Siap ditemukan otomatis!\n\n" +
                            "Di HP penerima buka:\nTransfer Wi-Fi → Terima dari HP Lain\n\n" +
                            "Atau buka di Chrome HP penerima:\nhttp://$addr"
                    }
                }
            },
            onError = { err ->
                main.post {
                    statusView.text = "Gagal menyalakan server: ${err.message}"
                }
            }
        )
    }

    private fun startReceivePicker(context: Context, downloadsUriString: String) {
        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TransferUiUtil.surfaceBg)
            setPadding(
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 14)
            )
        }

        val titleView = TextView(context).apply {
            text = "Cari HP Pengirim"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        val scanStatus = TextView(context).apply {
            text = "Mencari HP pengirim di Wi-Fi / Hotspot..."
            textSize = 13f
            setTextColor(TransferUiUtil.subtitleColor)
        }
        val sendersContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val lastHost = getLastHost(context)
        val fallbackPrefix = TransferUiUtil.getLocalIp()?.substringBeforeLast('.')?.plus(".") ?: ""
        val input = EditText(context).apply {
            hint = "Contoh: 192.168.43.1:8080"
            setText(if (lastHost.isNotEmpty()) lastHost else fallbackPrefix)
            setTextColor(TransferUiUtil.titleColor)
            setHintTextColor(TransferUiUtil.subtitleColor)
            background = TransferUiUtil.roundedBg(Color.WHITE, 8, context, TransferUiUtil.dividerColor)
            setPadding(
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 8),
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 8)
            )
            setSelection(text.length)
            isSingleLine = true
        }

        val manualLabel = TextView(context).apply {
            text = "Atau masukkan IP manual:"
            textSize = 12f
            setTextColor(TransferUiUtil.subtitleColor)
            setPadding(0, TransferUiUtil.dp(context, 12), 0, TransferUiUtil.dp(context, 6))
        }

        val rescanBtn = TransferUiUtil.makeActionButton(context, "Cari Ulang", TransferUiUtil.badgeBg, TransferUiUtil.accentBlue)
        val cancelBtn = TransferUiUtil.makeActionButton(context, "Batal", TransferUiUtil.mutedGray)
        val connectBtn = TransferUiUtil.makeActionButton(context, "Hubungkan", TransferUiUtil.accentBlue)

        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(rescanBtn)
            addView(
                cancelBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = TransferUiUtil.dp(context, 6)
                }
            )
            addView(
                connectBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = TransferUiUtil.dp(context, 6)
                }
            )
        }

        rootLayout.addView(titleView)
        rootLayout.addView(
            scanStatus,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 4)
                bottomMargin = TransferUiUtil.dp(context, 8)
            }
        )
        rootLayout.addView(sendersContainer)
        rootLayout.addView(manualLabel)
        rootLayout.addView(input)
        rootLayout.addView(
            bottomRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 12)
            }
        )

        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(true)
            .create()

        val runScan = {
            sendersContainer.removeAllViews()
            scanStatus.text = "Mencari HP pengirim di Wi-Fi / Hotspot..."
            discoverSendersAsync { found ->
                if (!dialog.isShowing) return@discoverSendersAsync
                sendersContainer.removeAllViews()
                if (found.isEmpty()) {
                    scanStatus.text = "Belum ketemu. Pastikan Mode Kirim aktif di HP pengirim, lalu tekan Cari Ulang."
                } else {
                    scanStatus.text = "Ditemukan ${found.size} HP pengirim — ketuk untuk langsung sambung:"
                    for (sender in found) {
                        val card = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            background = TransferUiUtil.roundedBg(Color.WHITE, 10, context, TransferUiUtil.accentBlue, 2)
                            setPadding(
                                TransferUiUtil.dp(context, 12),
                                TransferUiUtil.dp(context, 10),
                                TransferUiUtil.dp(context, 12),
                                TransferUiUtil.dp(context, 10)
                            )
                        }
                        val nameTv = TextView(context).apply {
                            text = "${sender.name} (${sender.mode})"
                            textSize = 14f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(TransferUiUtil.accentBlue)
                        }
                        val ipTv = TextView(context).apply {
                            text = sender.hostPort
                            textSize = 12f
                            setTextColor(TransferUiUtil.subtitleColor)
                        }
                        card.addView(nameTv)
                        card.addView(ipTv)
                        card.setOnClickListener {
                            dialog.dismiss()
                            fetchRemoteSources(context, sender.hostPort, downloadsUriString)
                        }
                        sendersContainer.addView(
                            card,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = TransferUiUtil.dp(context, 6)
                            }
                        )
                    }
                }
            }
        }

        rescanBtn.setOnClickListener { runScan() }
        cancelBtn.setOnClickListener { dialog.dismiss() }
        connectBtn.setOnClickListener {
            val addr = input.text.toString().trim()
            if (addr.isNotEmpty()) {
                dialog.dismiss()
                fetchRemoteSources(context, addr, downloadsUriString)
            }
        }

        dialog.show()
        runScan()
    }

    private fun discoverSendersAsync(onDone: (List<DiscoveredSender>) -> Unit) {
        Thread {
            val found = linkedMapOf<String, DiscoveredSender>()
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.soTimeout = 350
                    val req = TransferUiUtil.DISCOVER_REQ.toByteArray(Charsets.UTF_8)
                    val targets = TransferUiUtil.getBroadcastAddresses()

                    repeat(2) {
                        for (addr in targets) {
                            try {
                                socket.send(DatagramPacket(req, req.size, addr, TransferUiUtil.DISCOVERY_PORT))
                            } catch (_: Exception) {
                            }
                        }
                        val deadline = System.currentTimeMillis() + 650
                        val buf = ByteArray(512)
                        while (System.currentTimeMillis() < deadline) {
                            val packet = DatagramPacket(buf, buf.size)
                            try {
                                socket.receive(packet)
                                val text = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                                if (text.startsWith(TransferUiUtil.DISCOVER_ACK + "|")) {
                                    val parts = text.split("|")
                                    val name = parts.getOrNull(1).orEmpty().ifBlank { "HP Pengirim" }
                                    val port = parts.getOrNull(2)?.toIntOrNull() ?: TransferUiUtil.HTTP_PORT
                                    val mode = parts.getOrNull(3).orEmpty().ifBlank { "Komik" }
                                    val ip = packet.address.hostAddress ?: continue
                                    val hostPort = "$ip:$port"
                                    found[hostPort] = DiscoveredSender(name, hostPort, mode)
                                }
                            } catch (_: SocketTimeoutException) {
                                break
                            } catch (_: Exception) {
                                break
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            main.post { onDone(found.values.toList()) }
        }.start()
    }

    // Tahap 1 ringan: ambil daftar pustaka/sumber saja (/sources), tidak memuat semua chapter sekaligus
    private fun fetchRemoteSources(context: Context, hostInput: String, downloadsUriString: String) {
        val host = normalizeHost(hostInput)
        val loading = AlertDialog.Builder(context)
            .setTitle("Menghubungkan...")
            .setMessage("Memuat daftar pustaka dari $host")
            .setCancelable(true)
            .create()
            .showWithVisibleButtons()

        Thread {
            try {
                val conn = (URL("http://$host/sources").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 30_000
                    requestMethod = "GET"
                }
                val code = conn.responseCode
                if (code == 404) {
                    // Fallback jika HP pengirim masih memakai APK versi lama
                    conn.disconnect()
                    main.post {
                        loading.dismiss()
                        fetchMangaForSource(context, host, null, emptyList(), downloadsUriString)
                    }
                    return@Thread
                }
                val body = try {
                    if (code != 200) throw IllegalStateException("HTTP $code")
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally {
                    conn.disconnect()
                }

                saveLastHost(context, host)
                val root = JSONObject(body)
                val mode = root.optString("mode", "comics")

                main.post {
                    loading.dismiss()
                    if (mode == "files") {
                        val docs = parseSharedDocs(root)
                        if (docs.isEmpty()) {
                            Toast.makeText(context, "Tidak ada file dibagikan.", Toast.LENGTH_LONG).show()
                        } else {
                            showOtherFilesPicker(context, host, docs)
                        }
                    } else {
                        val sources = parseSources(root)
                        if (sources.isEmpty()) {
                            Toast.makeText(context, "Folder download pengirim kosong.", Toast.LENGTH_LONG).show()
                        } else if (sources.size == 1) {
                            fetchMangaForSource(context, host, sources.first().name, sources, downloadsUriString)
                        } else {
                            showSourcePicker(context, host, sources, downloadsUriString)
                        }
                    }
                }
            } catch (e: Exception) {
                main.post {
                    loading.dismiss()
                    Toast.makeText(context, "Gagal terhubung: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showSourcePicker(
        context: Context,
        host: String,
        sources: List<TransferSource>,
        downloadsUriString: String
    ) {
        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TransferUiUtil.surfaceBg)
            setPadding(
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 14)
            )
        }

        val header = TextView(context).apply {
            text = "Pilih Pustaka / Sumber"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        val subtitle = TextView(context).apply {
            text = "Pilih salah satu sumber agar memuat lebih cepat & ringan:"
            textSize = 12f
            setTextColor(TransferUiUtil.subtitleColor)
            setPadding(0, TransferUiUtil.dp(context, 4), 0, TransferUiUtil.dp(context, 10))
        }
        rootLayout.addView(header)
        rootLayout.addView(subtitle)

        val cancelBtn = TransferUiUtil.makeActionButton(context, "Batal", TransferUiUtil.mutedGray)
        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(true)
            .create()

        for (src in sources) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = TransferUiUtil.roundedBg(Color.WHITE, 10, context, TransferUiUtil.accentBlue, 1)
                setPadding(
                    TransferUiUtil.dp(context, 14),
                    TransferUiUtil.dp(context, 12),
                    TransferUiUtil.dp(context, 14),
                    TransferUiUtil.dp(context, 12)
                )
            }
            val nameTv = TextView(context).apply {
                text = src.name
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(TransferUiUtil.titleColor)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val countBadge = TextView(context).apply {
                text = "${src.mangaCount} komik"
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(TransferUiUtil.accentBlue)
                background = TransferUiUtil.roundedBg(TransferUiUtil.badgeBg, 6, context)
                setPadding(
                    TransferUiUtil.dp(context, 8),
                    TransferUiUtil.dp(context, 3),
                    TransferUiUtil.dp(context, 8),
                    TransferUiUtil.dp(context, 3)
                )
            }
            card.addView(nameTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(
                countBadge,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = TransferUiUtil.dp(context, 8)
                }
            )
            card.setOnClickListener {
                dialog.dismiss()
                fetchMangaForSource(context, host, src.name, sources, downloadsUriString)
            }
            rootLayout.addView(
                card,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = TransferUiUtil.dp(context, 8)
                }
            )
        }

        rootLayout.addView(
            LinearLayout(context).apply {
                gravity = Gravity.END
                addView(cancelBtn)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 4)
            }
        )
        cancelBtn.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    // Tahap 2: muat komik untuk 1 sumber terpilih saja
    private fun fetchMangaForSource(
        context: Context,
        host: String,
        sourceName: String?,
        allSources: List<TransferSource>,
        downloadsUriString: String
    ) {
        val label = sourceName ?: "semua sumber"
        val loading = AlertDialog.Builder(context)
            .setTitle("Memuat Komik...")
            .setMessage("Membaca pustaka $label")
            .setCancelable(true)
            .create()
            .showWithVisibleButtons()

        Thread {
            try {
                val urlStr = if (!sourceName.isNullOrEmpty()) {
                    "http://$host/list?source=${URLEncoder.encode(sourceName, "UTF-8")}"
                } else {
                    "http://$host/list"
                }
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 90_000
                    requestMethod = "GET"
                }
                val body = try {
                    if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally {
                    conn.disconnect()
                }

                val root = JSONObject(body)
                val mangaList = parseMangaList(root)
                main.post {
                    loading.dismiss()
                    val rootDir = UniFile.fromUri(context, Uri.parse(downloadsUriString))
                    if (rootDir == null || !rootDir.exists()) {
                        Toast.makeText(context, "Folder download lokal tidak ditemukan.", Toast.LENGTH_LONG).show()
                        return@post
                    }
                    if (mangaList.isEmpty()) {
                        Toast.makeText(context, "Tidak ada komik di pustaka ini.", Toast.LENGTH_LONG).show()
                    } else {
                        showMangaPicker(context, host, mangaList, sourceName, allSources, downloadsUriString, rootDir)
                    }
                }
            } catch (e: Exception) {
                main.post {
                    loading.dismiss()
                    Toast.makeText(context, "Gagal memuat $label: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showMangaPicker(
        context: Context,
        host: String,
        mangaList: List<TransferManga>,
        sourceName: String?,
        allSources: List<TransferSource>,
        downloadsUriString: String,
        rootDir: UniFile
    ) {
        val selectedKeys = mutableSetOf<String>()
        var filtered = mangaList.toList()

        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TransferUiUtil.surfaceBg)
            setPadding(
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 10)
            )
        }

        val header = TextView(context).apply {
            text = if (!sourceName.isNullOrEmpty()) "$sourceName (${mangaList.size})" else "Pilih Komik (${mangaList.size})"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        rootLayout.addView(header)

        val searchInput = EditText(context).apply {
            hint = "Cari judul komik..."
            textSize = 14f
            setTextColor(TransferUiUtil.titleColor)
            setHintTextColor(TransferUiUtil.subtitleColor)
            background = TransferUiUtil.roundedBg(Color.WHITE, 10, context, TransferUiUtil.dividerColor)
            setPadding(
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 8),
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 8)
            )
            isSingleLine = true
        }
        rootLayout.addView(
            searchInput,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 8)
                bottomMargin = TransferUiUtil.dp(context, 8)
            }
        )

        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val selectAllBtn = TransferUiUtil.makeActionButton(context, "Pilih Semua", TransferUiUtil.badgeBg, TransferUiUtil.accentBlue)
        val clearBtn = TransferUiUtil.makeActionButton(context, "Kosongkan", Color.parseColor("#ECEFF1"), TransferUiUtil.mutedGray)
        val countText = TextView(context).apply {
            text = "0 dipilih"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.subtitleColor)
            gravity = Gravity.END
        }
        quickRow.addView(selectAllBtn)
        quickRow.addView(
            clearBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = TransferUiUtil.dp(context, 6)
            }
        )
        quickRow.addView(countText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rootLayout.addView(
            quickRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = TransferUiUtil.dp(context, 8)
            }
        )

        val gridView = GridView(context).apply {
            numColumns = 3
            horizontalSpacing = TransferUiUtil.dp(context, 6)
            verticalSpacing = TransferUiUtil.dp(context, 8)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            isVerticalScrollBarEnabled = true
        }

        val nextBtn = TransferUiUtil.makeActionButton(context, "Pilih Chapter", TransferUiUtil.accentBlue)
        val backLabel = if (allSources.size > 1) "Ganti Sumber" else "Batal"
        val cancelBtn = TransferUiUtil.makeActionButton(context, backLabel, TransferUiUtil.mutedGray)

        val updateSummary = {
            countText.text = "${selectedKeys.size} dipilih"
            nextBtn.text = if (selectedKeys.isEmpty()) "Pilih Chapter" else "Pilih Chapter (${selectedKeys.size})"
        }

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filtered.size
            override fun getItem(position: Int): TransferManga = filtered[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val manga = filtered[position]
                val isSelected = manga.key in selectedKeys

                val cellHeight = (context.resources.displayMetrics.widthPixels * 0.38).toInt()
                    .coerceIn(TransferUiUtil.dp(context, 130), TransferUiUtil.dp(context, 175))

                val frame = FrameLayout(context).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cellHeight)
                    background = TransferUiUtil.roundedBg(
                        Color.parseColor("#DDE3EA"),
                        8,
                        context,
                        if (isSelected) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                        if (isSelected) 3 else 1
                    )
                    clipToOutline = true
                }

                val coverView = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                frame.addView(coverView)

                val cacheKey = "$host|${manga.key}"
                coverView.tag = cacheKey
                val cached = coverCache.get(cacheKey)
                if (cached != null) {
                    coverView.setImageBitmap(cached)
                } else {
                    coverView.setImageDrawable(null)
                    loadCoverAsync(host, manga, cacheKey, coverView)
                }

                val gradientOverlay = View(context).apply {
                    background = TransferUiUtil.makeBottomGradient()
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        TransferUiUtil.dp(context, 62),
                        Gravity.BOTTOM
                    )
                }
                frame.addView(gradientOverlay)

                val titleView = TextView(context).apply {
                    text = manga.name
                    textSize = 11f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(
                        TransferUiUtil.dp(context, 6),
                        0,
                        TransferUiUtil.dp(context, 6),
                        TransferUiUtil.dp(context, 5)
                    )
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM
                    )
                }
                frame.addView(titleView)

                val chBadge = TextView(context).apply {
                    text = "${manga.chapters.size} ch"
                    textSize = 10f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    background = TransferUiUtil.roundedBg(TransferUiUtil.accentBlue, 5, context)
                    setPadding(
                        TransferUiUtil.dp(context, 5),
                        TransferUiUtil.dp(context, 2),
                        TransferUiUtil.dp(context, 5),
                        TransferUiUtil.dp(context, 2)
                    )
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    ).apply {
                        topMargin = TransferUiUtil.dp(context, 5)
                        leftMargin = TransferUiUtil.dp(context, 5)
                    }
                }
                frame.addView(chBadge)

                val checkBadge = TransferUiUtil.makeCheckBadge(context, isSelected, 22)
                checkBadge.layoutParams = FrameLayout.LayoutParams(
                    TransferUiUtil.dp(context, 22),
                    TransferUiUtil.dp(context, 22),
                    Gravity.TOP or Gravity.END
                ).apply {
                    topMargin = TransferUiUtil.dp(context, 5)
                    rightMargin = TransferUiUtil.dp(context, 5)
                }
                frame.addView(checkBadge)

                frame.setOnClickListener {
                    if (manga.key in selectedKeys) selectedKeys.remove(manga.key)
                    else selectedKeys.add(manga.key)
                    val nowSelected = manga.key in selectedKeys
                    frame.background = TransferUiUtil.roundedBg(
                        Color.parseColor("#DDE3EA"),
                        8,
                        context,
                        if (nowSelected) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                        if (nowSelected) 3 else 1
                    )
                    if (nowSelected) {
                        checkBadge.text = "✓"
                        checkBadge.setTextColor(Color.WHITE)
                        checkBadge.background = TransferUiUtil.roundedBg(TransferUiUtil.accentBlue, 11, context, Color.WHITE, 1)
                    } else {
                        checkBadge.text = ""
                        checkBadge.setTextColor(Color.TRANSPARENT)
                        checkBadge.background = TransferUiUtil.roundedBg(Color.parseColor("#E6FFFFFF"), 11, context, TransferUiUtil.uncheckedBorder, 2)
                    }
                    updateSummary()
                }
                return frame
            }
        }
        gridView.adapter = adapter

        val gridHeight = (context.resources.displayMetrics.heightPixels * 0.58).toInt()
        rootLayout.addView(gridView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, gridHeight))

        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(cancelBtn)
            addView(
                nextBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = TransferUiUtil.dp(context, 8)
                }
            )
        }
        rootLayout.addView(
            bottomRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 10)
            }
        )

        searchInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val q = s?.toString()?.trim()?.lowercase().orEmpty()
                    filtered = if (q.isEmpty()) mangaList else mangaList.filter {
                        it.name.lowercase().contains(q) || it.source.lowercase().contains(q)
                    }
                    adapter.notifyDataSetChanged()
                }
                override fun afterTextChanged(s: Editable?) {}
            }
        )

        selectAllBtn.setOnClickListener {
            filtered.forEach { selectedKeys.add(it.key) }
            adapter.notifyDataSetChanged()
            updateSummary()
        }
        clearBtn.setOnClickListener {
            selectedKeys.clear()
            adapter.notifyDataSetChanged()
            updateSummary()
        }

        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(true)
            .create()

        cancelBtn.setOnClickListener {
            dialog.dismiss()
            if (allSources.size > 1) {
                showSourcePicker(context, host, allSources, downloadsUriString)
            }
        }
        nextBtn.setOnClickListener {
            val selected = mangaList.filter { it.key in selectedKeys }
            if (selected.isEmpty()) {
                Toast.makeText(context, "Belum ada komik dipilih.", Toast.LENGTH_SHORT).show()
            } else {
                dialog.dismiss()
                showChapterPicker(context, host, mangaList, selected, sourceName, allSources, downloadsUriString, rootDir)
            }
        }
        dialog.show()
    }

    private fun loadCoverAsync(host: String, manga: TransferManga, cacheKey: String, imageView: ImageView) {
        coverPool.execute {
            try {
                val srcEnc = URLEncoder.encode(manga.source, "UTF-8")
                val mangaEnc = URLEncoder.encode(manga.name, "UTF-8")
                val conn = (URL("http://$host/cover?source=$srcEnc&manga=$mangaEnc").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 8_000
                    requestMethod = "GET"
                }
                if (conn.responseCode == 200) {
                    val bytes = conn.inputStream.use { it.readBytes() }
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        coverCache.put(cacheKey, bmp)
                        main.post {
                            if (imageView.tag == cacheKey) {
                                imageView.setImageBitmap(bmp)
                            }
                        }
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private sealed class ChapterRow {
        data class Header(val manga: TransferManga) : ChapterRow()
        data class Item(val chapter: TransferChapter) : ChapterRow()
    }

    private fun showChapterPicker(
        context: Context,
        host: String,
        allManga: List<TransferManga>,
        selectedManga: List<TransferManga>,
        sourceName: String?,
        allSources: List<TransferSource>,
        downloadsUriString: String,
        rootDir: UniFile
    ) {
        val rows = mutableListOf<ChapterRow>()
        val allChapters = mutableListOf<TransferChapter>()
        for (m in selectedManga) {
            rows.add(ChapterRow.Header(m))
            for (ch in m.chapters) {
                rows.add(ChapterRow.Item(ch))
                allChapters.add(ch)
            }
        }
        val checkedChapters = allChapters.toMutableSet()

        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TransferUiUtil.surfaceBg)
            setPadding(
                TransferUiUtil.dp(context, 14),
                TransferUiUtil.dp(context, 14),
                TransferUiUtil.dp(context, 14),
                TransferUiUtil.dp(context, 12)
            )
        }

        val header = TextView(context).apply {
            text = "Pilih Chapter (${allChapters.size})"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        rootLayout.addView(header)

        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val selectAllBtn = TransferUiUtil.makeActionButton(context, "Pilih Semua", TransferUiUtil.badgeBg, TransferUiUtil.accentBlue)
        val clearBtn = TransferUiUtil.makeActionButton(context, "Kosongkan", Color.parseColor("#ECEFF1"), TransferUiUtil.mutedGray)
        val countText = TextView(context).apply {
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.subtitleColor)
            gravity = Gravity.END
        }
        quickRow.addView(selectAllBtn)
        quickRow.addView(
            clearBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = TransferUiUtil.dp(context, 6)
            }
        )
        quickRow.addView(countText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rootLayout.addView(
            quickRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 8)
                bottomMargin = TransferUiUtil.dp(context, 8)
            }
        )

        val downloadBtn = TransferUiUtil.makeActionButton(context, "Unduh", TransferUiUtil.accentBlue)
        val backBtn = TransferUiUtil.makeActionButton(context, "Kembali", TransferUiUtil.mutedGray)

        val updateSummary = {
            val totalSize = checkedChapters.sumOf { it.totalBytes }
            countText.text = "${checkedChapters.size} ch • ${TransferUiUtil.formatSize(totalSize)}"
            downloadBtn.text = "Unduh (${checkedChapters.size})"
        }
        updateSummary()

        val listView = ListView(context).apply {
            divider = null
            dividerHeight = TransferUiUtil.dp(context, 6)
        }

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = rows.size
            override fun getItem(position: Int): ChapterRow = rows[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                return when (val row = rows[position]) {
                    is ChapterRow.Header -> {
                        val bar = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(
                                TransferUiUtil.dp(context, 4),
                                TransferUiUtil.dp(context, 10),
                                TransferUiUtil.dp(context, 4),
                                TransferUiUtil.dp(context, 2)
                            )
                        }
                        val thumb = ImageView(context).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            background = TransferUiUtil.roundedBg(Color.parseColor("#DDE3EA"), 4, context)
                        }
                        val key = "$host|${row.manga.key}"
                        thumb.tag = key
                        val bmp = coverCache.get(key)
                        if (bmp != null) thumb.setImageBitmap(bmp)
                        else loadCoverAsync(host, row.manga, key, thumb)
                        bar.addView(thumb, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 28), TransferUiUtil.dp(context, 38)))

                        val tv = TextView(context).apply {
                            text = row.manga.name
                            textSize = 13f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(TransferUiUtil.accentBlue)
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        bar.addView(
                            tv,
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                leftMargin = TransferUiUtil.dp(context, 8)
                            }
                        )
                        bar
                    }
                    is ChapterRow.Item -> {
                        val ch = row.chapter
                        val isChecked = ch in checkedChapters
                        val card = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = TransferUiUtil.roundedBg(
                                TransferUiUtil.cardBg,
                                8,
                                context,
                                if (isChecked) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                                if (isChecked) 2 else 1
                            )
                            setPadding(
                                TransferUiUtil.dp(context, 12),
                                TransferUiUtil.dp(context, 9),
                                TransferUiUtil.dp(context, 10),
                                TransferUiUtil.dp(context, 9)
                            )
                        }
                        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                        val nameView = TextView(context).apply {
                            text = ch.name
                            textSize = 13f
                            setTextColor(TransferUiUtil.titleColor)
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        val sizeView = TextView(context).apply {
                            text = "${ch.files.size} file • ${TransferUiUtil.formatSize(ch.totalBytes)}"
                            textSize = 11f
                            setTextColor(TransferUiUtil.subtitleColor)
                        }
                        textCol.addView(nameView)
                        textCol.addView(sizeView)
                        card.addView(
                            textCol,
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                rightMargin = TransferUiUtil.dp(context, 8)
                            }
                        )

                        val badge = TransferUiUtil.makeCheckBadge(context, isChecked, 24)
                        card.addView(badge, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 24), TransferUiUtil.dp(context, 24)))

                        card.setOnClickListener {
                            if (ch in checkedChapters) checkedChapters.remove(ch)
                            else checkedChapters.add(ch)
                            val now = ch in checkedChapters
                            card.background = TransferUiUtil.roundedBg(
                                TransferUiUtil.cardBg,
                                8,
                                context,
                                if (now) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                                if (now) 2 else 1
                            )
                            if (now) {
                                badge.text = "✓"
                                badge.setTextColor(Color.WHITE)
                                badge.background = TransferUiUtil.roundedBg(TransferUiUtil.accentBlue, 12, context, Color.WHITE, 1)
                            } else {
                                badge.text = ""
                                badge.setTextColor(Color.TRANSPARENT)
                                badge.background = TransferUiUtil.roundedBg(Color.parseColor("#E6FFFFFF"), 12, context, TransferUiUtil.uncheckedBorder, 2)
                            }
                            updateSummary()
                        }
                        card
                    }
                }
            }
        }
        listView.adapter = adapter

        val listHeight = (context.resources.displayMetrics.heightPixels * 0.56).toInt()
        rootLayout.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight))

        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(backBtn)
            addView(
                downloadBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = TransferUiUtil.dp(context, 8)
                }
            )
        }
        rootLayout.addView(
            bottomRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 10)
            }
        )

        selectAllBtn.setOnClickListener {
            checkedChapters.clear()
            checkedChapters.addAll(allChapters)
            adapter.notifyDataSetChanged()
            updateSummary()
        }
        clearBtn.setOnClickListener {
            checkedChapters.clear()
            adapter.notifyDataSetChanged()
            updateSummary()
        }

        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(true)
            .create()

        backBtn.setOnClickListener {
            dialog.dismiss()
            showMangaPicker(context, host, allManga, sourceName, allSources, downloadsUriString, rootDir)
        }
        downloadBtn.setOnClickListener {
            val picked = allChapters.filter { it in checkedChapters }
            if (picked.isEmpty()) {
                Toast.makeText(context, "Belum ada chapter dipilih.", Toast.LENGTH_SHORT).show()
            } else {
                dialog.dismiss()
                startComicDownload(context, host, picked, rootDir)
            }
        }
        dialog.show()
    }

    private fun showOtherFilesPicker(context: Context, host: String, docs: List<SharedDoc>) {
        val checkedDocs = docs.toMutableSet()

        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TransferUiUtil.surfaceBg)
            setPadding(
                TransferUiUtil.dp(context, 14),
                TransferUiUtil.dp(context, 14),
                TransferUiUtil.dp(context, 14),
                TransferUiUtil.dp(context, 12)
            )
        }

        val header = TextView(context).apply {
            text = "Pilih File (${docs.size})"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        rootLayout.addView(header)

        val listView = ListView(context).apply {
            divider = null
            dividerHeight = TransferUiUtil.dp(context, 6)
        }
        val downloadBtn = TransferUiUtil.makeActionButton(context, "Unduh (${docs.size})", TransferUiUtil.accentBlue)
        val cancelBtn = TransferUiUtil.makeActionButton(context, "Batal", TransferUiUtil.mutedGray)

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = docs.size
            override fun getItem(position: Int): SharedDoc = docs[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val doc = docs[position]
                val isChecked = doc in checkedDocs
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = TransferUiUtil.roundedBg(
                        TransferUiUtil.cardBg,
                        8,
                        context,
                        if (isChecked) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                        if (isChecked) 2 else 1
                    )
                    setPadding(
                        TransferUiUtil.dp(context, 12),
                        TransferUiUtil.dp(context, 10),
                        TransferUiUtil.dp(context, 10),
                        TransferUiUtil.dp(context, 10)
                    )
                }
                val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val nameTv = TextView(context).apply {
                    text = doc.name
                    textSize = 13f
                    setTextColor(TransferUiUtil.titleColor)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                val sizeTv = TextView(context).apply {
                    text = TransferUiUtil.formatSize(doc.size)
                    textSize = 11f
                    setTextColor(TransferUiUtil.subtitleColor)
                }
                textCol.addView(nameTv)
                textCol.addView(sizeTv)
                card.addView(
                    textCol,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = TransferUiUtil.dp(context, 8)
                    }
                )
                val badge = TransferUiUtil.makeCheckBadge(context, isChecked, 24)
                card.addView(badge, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 24), TransferUiUtil.dp(context, 24)))

                card.setOnClickListener {
                    if (doc in checkedDocs) checkedDocs.remove(doc)
                    else checkedDocs.add(doc)
                    val now = doc in checkedDocs
                    card.background = TransferUiUtil.roundedBg(
                        TransferUiUtil.cardBg,
                        8,
                        context,
                        if (now) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                        if (now) 2 else 1
                    )
                    if (now) {
                        badge.text = "✓"
                        badge.setTextColor(Color.WHITE)
                        badge.background = TransferUiUtil.roundedBg(TransferUiUtil.accentBlue, 12, context, Color.WHITE, 1)
                    } else {
                        badge.text = ""
                        badge.setTextColor(Color.TRANSPARENT)
                        badge.background = TransferUiUtil.roundedBg(Color.parseColor("#E6FFFFFF"), 12, context, TransferUiUtil.uncheckedBorder, 2)
                    }
                    downloadBtn.text = "Unduh (${checkedDocs.size})"
                }
                return card
            }
        }
        listView.adapter = adapter

        val listHeight = (context.resources.displayMetrics.heightPixels * 0.5).toInt()
        rootLayout.addView(
            listView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight).apply {
                topMargin = TransferUiUtil.dp(context, 8)
            }
        )

        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(cancelBtn)
            addView(
                downloadBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = TransferUiUtil.dp(context, 8)
                }
            )
        }
        rootLayout.addView(
            bottomRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 10)
            }
        )

        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(true)
            .create()

        cancelBtn.setOnClickListener { dialog.dismiss() }
        downloadBtn.setOnClickListener {
            val picked = docs.filter { it in checkedDocs }
            if (picked.isEmpty()) {
                Toast.makeText(context, "Belum ada file dipilih.", Toast.LENGTH_SHORT).show()
            } else {
                dialog.dismiss()
                downloadOtherFiles(context, host, picked)
            }
        }
        dialog.show()
    }

    private fun downloadOtherFiles(context: Context, host: String, docs: List<SharedDoc>) {
        val cancelled = AtomicBoolean(false)
        val statusText = TextView(context).apply {
            text = "Menyiapkan transfer..."
            setTextColor(TransferUiUtil.titleColor)
        }
        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            addView(statusText)
            addView(progressBar)
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("Mengunduh File")
            .setView(layout)
            .setCancelable(true)
            .setOnCancelListener { cancelled.set(true) }
            .setNegativeButton("Batal") { _, _ -> cancelled.set(true) }
            .create()
            .showWithVisibleButtons()

        Thread {
            val total = docs.size
            var ok = 0
            var fail = 0
            var lastErr = ""
            val buffer = ByteArray(64 * 1024)

            for ((idx, doc) in docs.withIndex()) {
                if (cancelled.get()) break
                val pct = if (total > 0) (idx * 100) / total else 0
                main.post {
                    progressBar.progress = pct
                    statusText.text = "${idx + 1} / $total\n${doc.name}"
                }

                try {
                    val conn = (URL("http://$host/file?id=${doc.id}").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 60_000
                        requestMethod = "GET"
                    }
                    if (conn.responseCode != 200) {
                        lastErr = "HTTP ${conn.responseCode}"
                        fail++
                        conn.disconnect()
                        continue
                    }

                    conn.inputStream.use { input ->
                        saveToPublicDownloads(context, doc.name, input, buffer, cancelled)
                    }
                    conn.disconnect()
                    if (!cancelled.get()) ok++
                } catch (e: Exception) {
                    lastErr = e.message ?: e.javaClass.simpleName
                    fail++
                }
            }

            main.post {
                dialog.dismiss()
                val errSuffix = if (fail > 0 && lastErr.isNotEmpty()) "\nError: $lastErr" else ""
                val msg = if (cancelled.get()) {
                    "Transfer dibatalkan. Berhasil: $ok, Gagal: $fail$errSuffix"
                } else {
                    "Selesai! Tersimpan di Download/TachiyomiTransfer ($ok berhasil, $fail gagal).$errSuffix"
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun saveToPublicDownloads(
        context: Context,
        rawFileName: String,
        input: java.io.InputStream,
        buffer: ByteArray,
        cancelled: AtomicBoolean
    ) {
        val fileName = rawFileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "file_transfer" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TachiyomiTransfer")
            }
            val resolver = context.contentResolver
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Gagal membuat file di Downloads")
            resolver.openOutputStream(itemUri)?.use { rawOut ->
                BufferedOutputStream(rawOut).use { out ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        if (cancelled.get()) break
                        out.write(buffer, 0, read)
                    }
                }
            } ?: throw IllegalStateException("Gagal membuka output stream")
            if (cancelled.get()) resolver.delete(itemUri, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "TachiyomiTransfer"
            )
            dir.mkdirs()
            val dest = File(dir, fileName)
            BufferedOutputStream(FileOutputStream(dest)).use { out ->
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    if (cancelled.get()) break
                    out.write(buffer, 0, read)
                }
            }
            if (cancelled.get()) dest.delete()
        }
    }

    private fun startComicDownload(
        context: Context,
        host: String,
        chapters: List<TransferChapter>,
        rootDir: UniFile
    ) {
        val cancelled = AtomicBoolean(false)
        val statusText = TextView(context).apply {
            text = "Menyiapkan transfer..."
            setTextColor(TransferUiUtil.titleColor)
        }
        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            addView(statusText)
            addView(progressBar)
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("Mengunduh Komik")
            .setView(layout)
            .setCancelable(true)
            .setOnCancelListener { cancelled.set(true) }
            .setNegativeButton("Batal") { _, _ -> cancelled.set(true) }
            .create()
            .showWithVisibleButtons()

        Thread {
            val allFiles = chapters.flatMap { it.files }
            val total = allFiles.size
            var ok = 0
            var fail = 0
            val buffer = ByteArray(64 * 1024)

            for ((idx, rf) in allFiles.withIndex()) {
                if (cancelled.get()) break
                val name = rf.relPath.substringAfterLast('/')
                val pct = if (total > 0) (idx * 100) / total else 0
                main.post {
                    progressBar.progress = pct
                    statusText.text = "$idx / $total file ($pct%)\n$name"
                }

                try {
                    val segments = rf.relPath.split("/").filter { it.isNotEmpty() }
                    var dir: UniFile = rootDir
                    for (seg in segments.dropLast(1)) {
                        dir = dir.findFile(seg) ?: dir.createDirectory(seg)
                            ?: throw IllegalStateException("Gagal buat folder $seg")
                    }
                    val fileName = segments.last()
                    val existing = dir.findFile(fileName)
                    if (existing != null && existing.isFile && existing.length() == rf.size) {
                        ok++
                        continue
                    }

                    val encoded = URLEncoder.encode(rf.relPath, "UTF-8")
                    val conn = (URL("http://$host/file?path=$encoded").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 60_000
                        requestMethod = "GET"
                    }

                    if (conn.responseCode != 200) {
                        fail++
                        conn.disconnect()
                        continue
                    }

                    existing?.delete()
                    val dest = dir.createFile(fileName)
                        ?: throw IllegalStateException("Gagal buat file $fileName")

                    conn.inputStream.use { input ->
                        BufferedOutputStream(dest.openOutputStream()).use { out ->
                            var read: Int
                            while (input.read(buffer).also { read = it } != -1) {
                                if (cancelled.get()) break
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    conn.disconnect()

                    if (cancelled.get()) {
                        dest.delete()
                    } else {
                        ok++
                    }
                } catch (_: Exception) {
                    fail++
                }
            }

            main.post {
                dialog.dismiss()
                val msg = if (cancelled.get()) {
                    "Transfer dibatalkan. Berhasil: $ok, Gagal: $fail"
                } else {
                    "Transfer selesai! Berhasil/ada: $ok file, Gagal: $fail file."
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun parseSources(root: JSONObject): List<TransferSource> {
        val arr = root.optJSONArray("sources") ?: return emptyList()
        val result = mutableListOf<TransferSource>()
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            result.add(TransferSource(s.getString("name"), s.optInt("count", 0)))
        }
        return result
    }

    private fun parseSharedDocs(root: JSONObject): List<SharedDoc> {
        val arr = root.optJSONArray("files") ?: return emptyList()
        val result = mutableListOf<SharedDoc>()
        for (i in 0 until arr.length()) {
            val f = arr.getJSONObject(i)
            result.add(SharedDoc(f.getInt("id"), f.getString("name"), f.optLong("size", -1L)))
        }
        return result
    }

    private fun parseMangaList(root: JSONObject): List<TransferManga> {
        val mangaArr = root.optJSONArray("manga") ?: return emptyList()
        val result = mutableListOf<TransferManga>()
        for (i in 0 until mangaArr.length()) {
            val m = mangaArr.getJSONObject(i)
            val source = m.getString("source")
            val mangaName = m.getString("name")
            val chArr = m.getJSONArray("chapters")
            val chapters = mutableListOf<TransferChapter>()
            for (j in 0 until chArr.length()) {
                val c = chArr.getJSONObject(j)
                val fArr = c.getJSONArray("files")
                val files = mutableListOf<TransferFile>()
                for (k in 0 until fArr.length()) {
                    val f = fArr.getJSONObject(k)
                    files.add(TransferFile(f.getString("relPath"), f.getLong("size")))
                }
                chapters.add(TransferChapter(source, mangaName, c.getString("name"), files))
            }
            result.add(TransferManga(source, mangaName, chapters))
        }
        return result
    }

    private fun normalizeHost(input: String): String {
        val trimmed = input.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
        return if (":" in trimmed) trimmed else "$trimmed:${TransferUiUtil.HTTP_PORT}"
    }
}
