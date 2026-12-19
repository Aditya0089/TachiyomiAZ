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
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.backup.BackupCreateService
import eu.kanade.tachiyomi.data.backup.full.FullBackupManager
import eu.kanade.tachiyomi.data.backup.full.models.BackupFull
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.SourceManager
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
    val id: Long,
    val name: String,
    val dir: String,
    val count: Int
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

private data class TransferCategory(
    val id: Int,
    val name: String
)

private data class TransferManga(
    val id: Long,
    val sourceId: Long,
    val source: String,
    val name: String,
    val title: String,
    val unread: Int = 0,
    val read: Int = 0,
    val categories: List<Int> = emptyList(),
    val lastReadRank: Int = Int.MAX_VALUE,
    val dateAdded: Long = 0L
) {
    val key: String get() = "$id"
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

    fun sanitizeFileName(raw: String): String {
        return raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "file_transfer" }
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

    fun formatSpeed(bytesPerSec: Double): String {
        if (bytesPerSec <= 0.0) return "0 KB/s"
        val kb = bytesPerSec / 1024.0
        if (kb < 1024.0) return String.format("%.0f KB/s", kb)
        return String.format("%.2f MB/s", kb / 1024.0)
    }

    fun formatEta(seconds: Long): String {
        if (seconds < 0) return "menghitung..."
        if (seconds < 60) return "± ${seconds} dtk"
        val min = seconds / 60
        val sec = seconds % 60
        if (min < 60) return "± $min mnt $sec dtk"
        val hrs = min / 60
        val remMin = min % 60
        return "± $hrs jam $remMin mnt"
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

    private val db: DatabaseHelper? by lazy {
        try {
            Injekt.get<DatabaseHelper>()
        } catch (_: Exception) {
            null
        }
    }

    private val sourceManager: SourceManager? by lazy {
        try {
            Injekt.get<SourceManager>()
        } catch (_: Exception) {
            null
        }
    }

    private val downloadProvider: DownloadProvider? by lazy {
        try {
            Injekt.get<DownloadProvider>()
        } catch (_: Exception) {
            null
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
                        val json = if (comicRoot != null) buildLibrarySourcesJson() else buildDocsJson()
                        sendResponse(s, 200, "application/json; charset=utf-8", json.toString())
                    }
                    "/list" -> {
                        val json = if (comicRoot != null) {
                            val sourceId = getQueryParam(query, "sourceId")?.toLongOrNull()
                            buildLibraryMangaJson(sourceId)
                        } else {
                            buildDocsJson()
                        }
                        sendResponse(s, 200, "application/json; charset=utf-8", json.toString())
                    }
                    "/chapters" -> {
                        val root = comicRoot ?: return sendResponse(s, 404, "text/plain", "Not comic mode")
                        val idsRaw = getQueryParam(query, "ids").orEmpty()
                        val ids = idsRaw.split(",").mapNotNull { it.toLongOrNull() }
                        val json = scanChaptersForMangaIds(root, ids)
                        sendResponse(s, 200, "application/json; charset=utf-8", json.toString())
                    }
                    "/cover" -> {
                        val root = comicRoot ?: return sendResponse(s, 404, "text/plain", "Not comic mode")
                        val mangaId = getQueryParam(query, "mangaId")?.toLongOrNull()
                        val srcEnc = getQueryParam(query, "source")
                        val mangaEnc = getQueryParam(query, "manga")
                        val srcName = srcEnc?.let { URLDecoder.decode(it, "UTF-8") }.orEmpty()
                        val mangaName = mangaEnc?.let { URLDecoder.decode(it, "UTF-8") }.orEmpty()
                        serveCoverThumbnail(s, out, root, mangaId, srcName, mangaName)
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

    // OPSI 3: Baca langsung dari database Pustaka (favorit), TANPA scan folder downloads/
    private fun buildLibrarySourcesJson(): JSONObject {
        val database = db ?: return JSONObject().put("mode", "sources").put("sources", JSONArray())
        val sm = sourceManager
        val dp = downloadProvider
        val favorites = try { database.getFavoriteMangas() } catch (_: Exception) { emptyList() }
        val grouped = favorites.groupBy { it.source }

        val sourcesArray = JSONArray()
        val entries = grouped.entries.map { (sourceId, list) ->
            val src = sm?.getOrStub(sourceId)
            val displayName = src?.toString()?.ifBlank { "Source $sourceId" } ?: "Source $sourceId"
            val dirName = if (src != null && dp != null) dp.getSourceDirName(src) else displayName
            Triple(sourceId, displayName, Pair(dirName, list.size))
        }.sortedBy { it.second.lowercase() }

        for ((sourceId, displayName, meta) in entries) {
            sourcesArray.put(
                JSONObject()
                    .put("id", sourceId)
                    .put("name", displayName)
                    .put("dir", meta.first)
                    .put("count", meta.second)
            )
        }
        return JSONObject()
            .put("mode", "sources")
            .put("sources", sourcesArray)
    }

    // OPSI 3: Ambil daftar komik, kategori, angka belum dibaca, dan urutan terakhir baca dari database Pustaka
    private fun buildLibraryMangaJson(onlySourceId: Long?): JSONObject {
        val database = db ?: return JSONObject()
            .put("mode", "library")
            .put("categories", JSONArray())
            .put("manga", JSONArray())
        val sm = sourceManager
        val dp = downloadProvider
        val libraryRows = try { database.getLibraryMangas() } catch (_: Exception) { emptyList() }
        val filteredRows = if (onlySourceId != null) {
            libraryRows.filter { it.source == onlySourceId }
        } else {
            libraryRows
        }

        val lastReadMap = try {
            database.getLastReadMangaIds().withIndex().associate { (idx, id) -> id to idx }
        } catch (_: Exception) {
            emptyMap()
        }

        val allCats = try { database.getCategories() } catch (_: Exception) { emptyList() }
        val catNameById = allCats.associate { (it.id ?: 0) to it.name }

        // Satu komik bisa masuk ke lebih dari 1 kategori
        val groupedByManga = filteredRows.groupBy { it.id ?: -1L }.filterKeys { it > 0L }
        val usedCatIds = linkedSetOf<Int>()
        val arr = JSONArray()

        for ((id, rows) in groupedByManga) {
            val m = rows.first()
            val src = sm?.getOrStub(m.source)
            val srcDir = if (src != null && dp != null) dp.getSourceDirName(src) else "Source ${m.source}"
            val mangaDir = dp?.getMangaDirName(m) ?: m.title
            val catIds = rows.map { it.category }.distinct()
            usedCatIds.addAll(catIds)
            val catArr = JSONArray()
            catIds.forEach { catArr.put(it) }

            arr.put(
                JSONObject()
                    .put("id", id)
                    .put("sourceId", m.source)
                    .put("source", srcDir)
                    .put("name", mangaDir)
                    .put("title", m.title)
                    .put("unread", m.unread)
                    .put("read", m.read)
                    .put("categories", catArr)
                    .put("lastReadRank", lastReadMap[id] ?: Int.MAX_VALUE)
                    .put("dateAdded", m.date_added)
            )
        }

        val catsJson = JSONArray()
        if (0 in usedCatIds) {
            catsJson.put(JSONObject().put("id", 0).put("name", "Default"))
        }
        allCats
            .filter { (it.id ?: -1) in usedCatIds && (it.id ?: -1) != 0 }
            .sortedBy { it.order }
            .forEach { cat ->
                val cid = cat.id ?: return@forEach
                catsJson.put(JSONObject().put("id", cid).put("name", catNameById[cid] ?: cat.name))
            }

        return JSONObject()
            .put("mode", "library")
            .put("categories", catsJson)
            .put("manga", arr)
    }

    private fun resolveMangaDirWithFallback(
        rootDir: UniFile,
        manga: eu.kanade.tachiyomi.data.database.models.Manga,
        src: eu.kanade.tachiyomi.source.Source?,
        dp: DownloadProvider?
    ): Pair<String, UniFile>? {
        // 1. Cara resmi DownloadProvider (paling akurat kalau nama folder standar)
        if (src != null && dp != null) {
            val official = try { dp.findMangaDir(manga, src) } catch (_: Exception) { null }
            if (official != null && official.exists()) {
                val srcName = official.parentFile?.name
                    ?: try { dp.getSourceDirName(src) } catch (_: Exception) { "" }
                if (srcName.isNotEmpty()) return srcName to official
            }
        }

        // 2. Cari langsung di rootDir (anti-gagal jika DownloadProvider berbeda / ada karakter khusus)
        val rootChildren = rootDir.listFiles().orEmpty().filter { it.isDirectory && !it.name.isNullOrEmpty() }
        val wantedSourceNames = if (src != null && dp != null) {
            try { dp.getValidSourceDirNames(src) } catch (_: Exception) { emptyList() }
        } else {
            emptyList()
        }
        val wantedSourceKeys = buildSet {
            src?.toString()?.let { add(TransferUiUtil.normalizeMatchKey(it)) }
            wantedSourceNames.forEach { add(TransferUiUtil.normalizeMatchKey(it)) }
        }.filter { it.isNotEmpty() }.toSet()

        val candidateSourceDirs = mutableListOf<UniFile>()
        for (sd in rootChildren) {
            val name = sd.name ?: continue
            val key = TransferUiUtil.normalizeMatchKey(name)
            if (name in wantedSourceNames || wantedSourceKeys.any { key == it || key.startsWith(it) || it.startsWith(key) }) {
                candidateSourceDirs.add(sd)
            }
        }
        // Fallback terakhir: cek semua subfolder source jika masih belum ketemu
        val searchSources = if (candidateSourceDirs.isNotEmpty()) candidateSourceDirs else rootChildren

        val wantedMangaNames = if (dp != null) {
            try { dp.getValidMangaDirNames(manga) } catch (_: Exception) { emptyList() }
        } else {
            emptyList()
        }
        val wantedMangaKeys = buildSet {
            add(TransferUiUtil.normalizeMatchKey(manga.title))
            wantedMangaNames.forEach { add(TransferUiUtil.normalizeMatchKey(it)) }
        }.filter { it.isNotEmpty() }.toSet()

        for (sd in searchSources) {
            val srcName = sd.name ?: continue
            // Cek kecocokan nama persis dulu (cepat)
            for (wn in wantedMangaNames) {
                val exact = sd.findFile(wn)
                if (exact != null && exact.isDirectory) return srcName to exact
            }
            // Cek kecocokan normalisasi (abaikan simbol / spasi / huruf besar-kecil)
            val mDirs = sd.listFiles().orEmpty().filter { it.isDirectory && !it.name.isNullOrEmpty() }
            val matched = mDirs.firstOrNull { md ->
                val mk = TransferUiUtil.normalizeMatchKey(md.name.orEmpty())
                mk.isNotEmpty() && wantedMangaKeys.any { wk -> mk == wk }
            } ?: mDirs.firstOrNull { md ->
                val mk = TransferUiUtil.normalizeMatchKey(md.name.orEmpty())
                mk.length >= 8 && wantedMangaKeys.any { wk -> wk.length >= 8 && (mk.startsWith(wk) || wk.startsWith(mk)) }
            }
            if (matched != null) return srcName to matched
        }
        return null
    }

    // Folder downloads/ baru dibuka KHUSUS untuk komik yang dipilih user
    private fun scanChaptersForMangaIds(rootDir: UniFile, mangaIds: List<Long>): JSONObject {
        val database = db
        val sm = sourceManager
        val dp = downloadProvider
        val chaptersArray = JSONArray()
        val debugReasons = mutableListOf<String>()

        for (mangaId in mangaIds) {
            val manga = try { database?.getManga(mangaId) } catch (_: Exception) { null }
            if (manga == null) {
                debugReasons.add("ID $mangaId tidak ada di DB")
                continue
            }
            val src = sm?.getOrStub(manga.source)
            val resolved = resolveMangaDirWithFallback(rootDir, manga, src, dp)
            if (resolved == null) {
                debugReasons.add("Folder '${manga.title}' tidak ketemu di ${rootDir.name}")
                continue
            }

            val sourceDirName = resolved.first
            val mangaDir = resolved.second
            val mangaDirName = mangaDir.name ?: continue

            val entries = mangaDir.listFiles().orEmpty()
                .sortedBy { it.name.orEmpty().lowercase() }

            var foundForManga = 0
            for (entry in entries) {
                val entryName = entry.name ?: continue
                val filesArray = JSONArray()

                if (entry.isDirectory) {
                    val images = entry.listFiles().orEmpty()
                        .filter { it.isFile && !it.name.isNullOrEmpty() }
                        .sortedBy { it.name.orEmpty().lowercase() }
                    for (f in images) {
                        val rel = "$sourceDirName/$mangaDirName/$entryName/${f.name}"
                        filesArray.put(JSONObject().put("relPath", rel).put("size", f.length()))
                    }
                } else if (entry.isFile && entryName.substringAfterLast('.', "").lowercase() in setOf("cbz", "zip")) {
                    val rel = "$sourceDirName/$mangaDirName/$entryName"
                    filesArray.put(JSONObject().put("relPath", rel).put("size", entry.length()))
                }

                if (filesArray.length() > 0) {
                    foundForManga++
                    chaptersArray.put(
                        JSONObject()
                            .put("source", sourceDirName)
                            .put("manga", manga.title)
                            .put("name", entryName)
                            .put("files", filesArray)
                    )
                }
            }
            if (foundForManga == 0) {
                debugReasons.add("Folder '$sourceDirName/$mangaDirName' kosong (${entries.size} item)")
            }
        }
        return JSONObject()
            .put("chapters", chaptersArray)
            .put("debug", debugReasons.take(2).joinToString(" | "))
    }

    private fun findRealCoverBytesById(mangaId: Long): ByteArray? {
        val database = db ?: return null
        val cache = coverCache ?: return null
        val manga = try { database.getManga(mangaId) } catch (_: Exception) { null } ?: return null

        val customFile = try { cache.getCustomCoverFile(manga) } catch (_: Exception) { null }
        if (customFile != null && customFile.isFile && customFile.length() > 0) {
            return try { customFile.readBytes() } catch (_: Exception) { null }
        }

        val normalFile = try { cache.getCoverFile(manga) } catch (_: Exception) { null }
        if (normalFile != null && normalFile.isFile && normalFile.length() > 0) {
            return try { normalFile.readBytes() } catch (_: Exception) { null }
        }
        return null
    }

    private fun serveCoverThumbnail(
        socket: Socket,
        out: BufferedOutputStream,
        rootDir: UniFile,
        mangaId: Long?,
        sourceName: String,
        mangaName: String
    ) {
        if (sourceName.contains("..") || mangaName.contains("..")) {
            sendResponse(socket, 400, "text/plain", "Invalid name")
            return
        }

        val rawBytes = mangaId?.let { findRealCoverBytesById(it) }
            ?: if (sourceName.isNotEmpty() && mangaName.isNotEmpty()) {
                rootDir.findFile(sourceName)?.findFile(mangaName)?.let { extractCoverBytesFromFolder(it) }
            } else {
                null
            }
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

        val safeName = TransferUiUtil.sanitizeFileName(doc.name)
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
            "Kirim Cadangan (Pustaka & Pengaturan)",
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
                    1 -> createAndShareFullBackup(context)
                    2 -> onPickOtherFiles()
                    3 -> startReceivePicker(context, downloadsUriString)
                }
            }
            .setNegativeButton("Batal", null)
            .create()
            .showWithVisibleButtons()
    }

    private fun createAndShareFullBackup(context: Context) {
        val loading = AlertDialog.Builder(context)
            .setTitle("Membuat Cadangan...")
            .setMessage("Menyiapkan Manga, Kategori, Bab, Pelacakan, Riwayat, dan Pengaturan...")
            .setCancelable(false)
            .create()
            .showWithVisibleButtons()

        Thread {
            try {
                val appCtx = context.applicationContext
                val backupDir = File(appCtx.cacheDir, "transfer_backup").apply {
                    deleteRecursively()
                    mkdirs()
                }
                val fileName = BackupFull.getDefaultFilename()
                val destFile = File(backupDir, fileName)
                val manager = FullBackupManager(appCtx)
                manager.createBackup(
                    uri = Uri.fromFile(destFile),
                    flags = BackupCreateService.BACKUP_ALL,
                    isJob = false
                )

                val doc = SharedDoc(
                    id = 1,
                    name = destFile.name,
                    size = destFile.length(),
                    uri = Uri.fromFile(destFile)
                )

                main.post {
                    if (loading.isShowing) loading.dismiss()
                    if (!destFile.exists() || destFile.length() <= 0L) {
                        Toast.makeText(context, "File cadangan kosong / gagal dibuat.", Toast.LENGTH_LONG).show()
                    } else {
                        startServerDialog(context, comicRoot = null, docs = listOf(doc))
                    }
                }
            } catch (e: Exception) {
                main.post {
                    if (loading.isShowing) loading.dismiss()
                    Toast.makeText(context, "Gagal membuat cadangan: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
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

    // Tahap 1: Baca daftar pustaka dari database Tachiyomi (sangat cepat)
    private fun fetchRemoteSources(context: Context, hostInput: String, downloadsUriString: String) {
        val host = normalizeHost(hostInput)
        val loading = AlertDialog.Builder(context)
            .setTitle("Menghubungkan...")
            .setMessage("Membaca pustaka dari $host")
            .setCancelable(true)
            .create()
            .showWithVisibleButtons()

        Thread {
            try {
                val conn = (URL("http://$host/sources").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 20_000
                    requestMethod = "GET"
                }
                val body = try {
                    if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally {
                    conn.disconnect()
                }

                saveLastHost(context, host)
                val root = JSONObject(body)
                val mode = root.optString("mode", "sources")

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
                        when {
                            sources.isEmpty() -> {
                                Toast.makeText(context, "Pustaka pengirim kosong.", Toast.LENGTH_LONG).show()
                            }
                            sources.size == 1 -> {
                                fetchLibraryManga(context, host, sources[0], sources, downloadsUriString)
                            }
                            else -> {
                                showSourcePicker(context, host, sources, downloadsUriString)
                            }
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
                TransferUiUtil.dp(context, 12)
            )
        }

        val titleView = TextView(context).apply {
            text = "Pilih Pustaka (${sources.size})"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        val subtitleView = TextView(context).apply {
            text = "Data dibaca langsung dari Pustaka (instan tanpa scan folder):"
            textSize = 13f
            setTextColor(TransferUiUtil.subtitleColor)
            setPadding(0, TransferUiUtil.dp(context, 4), 0, TransferUiUtil.dp(context, 10))
        }
        rootLayout.addView(titleView)
        rootLayout.addView(subtitleView)

        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(true)
            .create()

        for (src in sources) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = TransferUiUtil.roundedBg(Color.WHITE, 10, context, TransferUiUtil.dividerColor, 1)
                setPadding(
                    TransferUiUtil.dp(context, 14),
                    TransferUiUtil.dp(context, 12),
                    TransferUiUtil.dp(context, 14),
                    TransferUiUtil.dp(context, 12)
                )
            }
            val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val nameTv = TextView(context).apply {
                text = src.name
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(TransferUiUtil.titleColor)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val countTv = TextView(context).apply {
                text = "${src.count} komik"
                textSize = 12f
                setTextColor(TransferUiUtil.subtitleColor)
            }
            textCol.addView(nameTv)
            textCol.addView(countTv)
            card.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val arrowTv = TextView(context).apply {
                text = "›"
                textSize = 22f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(TransferUiUtil.accentBlue)
            }
            card.addView(arrowTv)

            card.setOnClickListener {
                dialog.dismiss()
                fetchLibraryManga(context, host, src, sources, downloadsUriString)
            }
            rootLayout.addView(
                card,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = TransferUiUtil.dp(context, 8)
                }
            )
        }

        val cancelBtn = TransferUiUtil.makeActionButton(context, "Batal", TransferUiUtil.mutedGray)
        cancelBtn.setOnClickListener { dialog.dismiss() }
        rootLayout.addView(
            LinearLayout(context).apply {
                gravity = Gravity.END
                addView(cancelBtn)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 6)
            }
        )

        dialog.show()
    }

    // Tahap 2: Ambil judul komik dari database favorit (tanpa scan folder)
    private fun fetchLibraryManga(
        context: Context,
        host: String,
        source: TransferSource,
        allSources: List<TransferSource>,
        downloadsUriString: String
    ) {
        val loading = AlertDialog.Builder(context)
            .setTitle("Memuat Komik...")
            .setMessage("Mengambil daftar dari \"${source.name}\"...")
            .setCancelable(true)
            .create()
            .showWithVisibleButtons()

        Thread {
            try {
                val conn = (URL("http://$host/list?sourceId=${source.id}").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 20_000
                    requestMethod = "GET"
                }
                val body = try {
                    if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally {
                    conn.disconnect()
                }

                val root = JSONObject(body)
                val categories = parseCategories(root)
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
                        showMangaPicker(context, host, mangaList, categories, rootDir, source, allSources, downloadsUriString)
                    }
                }
            } catch (e: Exception) {
                main.post {
                    loading.dismiss()
                    Toast.makeText(context, "Gagal memuat daftar: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private enum class MangaSort(val label: String) {
        TITLE_ASC("Abjad (A → Z)"),
        TITLE_DESC("Abjad (Z → A)"),
        UNREAD_ASC("Belum dibaca ↑ (Sedikit → Terbanyak)"),
        UNREAD_DESC("Belum dibaca ↓ (Terbanyak → Sedikit)")
    }

    // Tampilan 3 GRID seperti Pustaka Tachiyomi + kategori + sortir/filter + badge belum dibaca + sampul asli
    private fun showMangaPicker(
        context: Context,
        host: String,
        mangaList: List<TransferManga>,
        categories: List<TransferCategory>,
        rootDir: UniFile,
        source: TransferSource,
        allSources: List<TransferSource>,
        downloadsUriString: String
    ) {
        val selectedKeys = mutableSetOf<String>()
        var activeCategoryId: Int? = null // null = Semua
        var activeSort = MangaSort.TITLE_ASC
        var onlyUnread = false
        var searchQuery = ""
        var filtered = mangaList.sortedBy { it.title.lowercase() }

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
            text = "${source.name} (${mangaList.size})"
            textSize = 17f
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
        val searchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchRow.addView(searchInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sortBtn = TransferUiUtil.makeActionButton(context, "Urutkan", TransferUiUtil.badgeBg, TransferUiUtil.accentBlue)
        searchRow.addView(
            sortBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = TransferUiUtil.dp(context, 6)
            }
        )
        rootLayout.addView(
            searchRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 8)
                bottomMargin = TransferUiUtil.dp(context, 6)
            }
        )

        // Baris tab Kategori Pustaka (muncul jika ada kategori)
        val chipButtons = mutableListOf<Pair<Int?, Button>>()
        if (categories.isNotEmpty()) {
            val catScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
            }
            val catRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val allChip = TransferUiUtil.makeActionButton(
                context,
                "Semua (${mangaList.size})",
                TransferUiUtil.accentBlue,
                Color.WHITE
            ).apply {
                textSize = 11f
                minHeight = TransferUiUtil.dp(context, 30)
                minimumHeight = TransferUiUtil.dp(context, 30)
                setPadding(TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 4), TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 4))
            }
            catRow.addView(allChip)
            chipButtons.add(null to allChip)

            for (cat in categories) {
                val countInCat = mangaList.count { cat.id in it.categories }
                val chip = TransferUiUtil.makeActionButton(
                    context,
                    "${cat.name} ($countInCat)",
                    Color.parseColor("#ECEFF1"),
                    TransferUiUtil.titleColor
                ).apply {
                    textSize = 11f
                    minHeight = TransferUiUtil.dp(context, 30)
                    minimumHeight = TransferUiUtil.dp(context, 30)
                    setPadding(TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 4), TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 4))
                }
                catRow.addView(
                    chip,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        leftMargin = TransferUiUtil.dp(context, 6)
                    }
                )
                chipButtons.add(cat.id to chip)
            }
            catScroll.addView(catRow)
            rootLayout.addView(
                catScroll,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = TransferUiUtil.dp(context, 6)
                }
            )
        }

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
        val backLabel = if (allSources.size > 1) "Ganti Pustaka" else "Batal"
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

                val cacheKey = "$host|${manga.id}"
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
                    text = manga.title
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

                if (manga.unread > 0) {
                    val unreadBadge = TextView(context).apply {
                        text = manga.unread.toString()
                        textSize = 10f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        background = TransferUiUtil.roundedBg(TransferUiUtil.accentBlue, 5, context)
                        setPadding(
                            TransferUiUtil.dp(context, 5),
                            TransferUiUtil.dp(context, 1),
                            TransferUiUtil.dp(context, 5),
                            TransferUiUtil.dp(context, 1)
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
                    frame.addView(unreadBadge)
                }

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

        val gridHeight = (context.resources.displayMetrics.heightPixels * 0.52).toInt()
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

        val applyFilterAndSort = {
            val base = mangaList.filter { m ->
                val catOk = activeCategoryId == null || activeCategoryId in m.categories
                val unreadOk = !onlyUnread || m.unread > 0
                val searchOk = searchQuery.isEmpty() || m.title.lowercase().contains(searchQuery)
                catOk && unreadOk && searchOk
            }
            filtered = when (activeSort) {
                MangaSort.TITLE_ASC -> base.sortedBy { it.title.lowercase() }
                MangaSort.TITLE_DESC -> base.sortedByDescending { it.title.lowercase() }
                MangaSort.UNREAD_ASC -> base.sortedWith(compareBy<TransferManga> { it.unread }.thenBy { it.title.lowercase() })
                MangaSort.UNREAD_DESC -> base.sortedWith(compareByDescending<TransferManga> { it.unread }.thenBy { it.title.lowercase() })
            }
            header.text = "${source.name} (${filtered.size})"
            adapter.notifyDataSetChanged()
        }

        val refreshChips = {
            for ((catId, btn) in chipButtons) {
                val selected = catId == activeCategoryId
                btn.background = TransferUiUtil.roundedBg(
                    if (selected) TransferUiUtil.accentBlue else Color.parseColor("#ECEFF1"),
                    8,
                    context
                )
                btn.setTextColor(if (selected) Color.WHITE else TransferUiUtil.titleColor)
            }
        }
        for ((catId, btn) in chipButtons) {
            btn.setOnClickListener {
                activeCategoryId = catId
                refreshChips()
                applyFilterAndSort()
            }
        }

        sortBtn.setOnClickListener {
            val unreadLabel = when {
                !onlyUnread -> "Belum dibaca (↑↓)"
                activeSort == MangaSort.UNREAD_ASC -> "✓ Belum dibaca ↑ (Sedikit → Terbanyak)"
                else -> "✓ Belum dibaca ↓ (Terbanyak → Sedikit)"
            }
            val options = arrayOf(
                if (activeSort == MangaSort.TITLE_ASC && !onlyUnread) "● Abjad (A → Z)" else "Abjad (A → Z)",
                if (activeSort == MangaSort.TITLE_DESC && !onlyUnread) "● Abjad (Z → A)" else "Abjad (Z → A)",
                unreadLabel
            )
            AlertDialog.Builder(context)
                .setTitle("Urutkan & Filter")
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> {
                            onlyUnread = false
                            activeSort = MangaSort.TITLE_ASC
                        }
                        1 -> {
                            onlyUnread = false
                            activeSort = MangaSort.TITLE_DESC
                        }
                        2 -> {
                            if (!onlyUnread) {
                                onlyUnread = true
                                activeSort = MangaSort.UNREAD_ASC
                            } else if (activeSort == MangaSort.UNREAD_ASC) {
                                activeSort = MangaSort.UNREAD_DESC
                            } else {
                                activeSort = MangaSort.UNREAD_ASC
                            }
                        }
                    }
                    sortBtn.text = when {
                        onlyUnread && activeSort == MangaSort.UNREAD_ASC -> "Urutkan ↑"
                        onlyUnread && activeSort == MangaSort.UNREAD_DESC -> "Urutkan ↓"
                        else -> "Urutkan"
                    }
                    applyFilterAndSort()
                }
                .setNegativeButton("Tutup", null)
                .create()
                .showWithVisibleButtons()
        }

        searchInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString()?.trim()?.lowercase().orEmpty()
                    applyFilterAndSort()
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
                fetchChaptersForSelected(context, host, mangaList, categories, selected, rootDir, source, allSources, downloadsUriString)
            }
        }
        dialog.show()
    }

    // Tahap 3: Scan folder chapter HANYA untuk komik yang dipilih user
    private fun fetchChaptersForSelected(
        context: Context,
        host: String,
        allManga: List<TransferManga>,
        categories: List<TransferCategory>,
        selectedManga: List<TransferManga>,
        rootDir: UniFile,
        source: TransferSource,
        allSources: List<TransferSource>,
        downloadsUriString: String
    ) {
        val loading = AlertDialog.Builder(context)
            .setTitle("Memuat Chapter...")
            .setMessage("Membaca file unduhan untuk ${selectedManga.size} komik terpilih...")
            .setCancelable(true)
            .create()
            .showWithVisibleButtons()

        Thread {
            try {
                val idsParam = selectedManga.joinToString(",") { it.id.toString() }
                val conn = (URL("http://$host/chapters?ids=$idsParam").openConnection() as HttpURLConnection).apply {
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
                val chapters = parseChapters(root)

                main.post {
                    loading.dismiss()
                    val debugNote = root.optString("debug", "")
                    if (chapters.isEmpty()) {
                        val msg = if (debugNote.isNotEmpty()) {
                            "File unduhan tidak ditemukan.\n$debugNote"
                        } else {
                            "Komik terpilih belum punya file unduhan."
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        showMangaPicker(context, host, allManga, categories, rootDir, source, allSources, downloadsUriString)
                    } else {
                        showChapterPicker(context, host, allManga, categories, chapters, rootDir, source, allSources, downloadsUriString)
                    }
                }
            } catch (e: Exception) {
                main.post {
                    loading.dismiss()
                    Toast.makeText(context, "Gagal memuat chapter: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun loadCoverAsync(host: String, manga: TransferManga, cacheKey: String, imageView: ImageView) {
        coverPool.execute {
            try {
                val srcEnc = URLEncoder.encode(manga.source, "UTF-8")
                val mangaEnc = URLEncoder.encode(manga.name, "UTF-8")
                val urlStr = "http://$host/cover?mangaId=${manga.id}&source=$srcEnc&manga=$mangaEnc"
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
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
        data class Header(val mangaTitle: String) : ChapterRow()
        data class Item(val chapter: TransferChapter) : ChapterRow()
    }

    private fun showChapterPicker(
        context: Context,
        host: String,
        allManga: List<TransferManga>,
        categories: List<TransferCategory>,
        allChapters: List<TransferChapter>,
        rootDir: UniFile,
        source: TransferSource,
        allSources: List<TransferSource>,
        downloadsUriString: String
    ) {
        val rows = mutableListOf<ChapterRow>()
        val grouped = allChapters.groupBy { it.manga }
        for ((title, list) in grouped) {
            rows.add(ChapterRow.Header(title))
            for (ch in list) rows.add(ChapterRow.Item(ch))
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
                        TextView(context).apply {
                            text = row.mangaTitle
                            textSize = 13f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(TransferUiUtil.accentBlue)
                            setPadding(
                                TransferUiUtil.dp(context, 4),
                                TransferUiUtil.dp(context, 10),
                                TransferUiUtil.dp(context, 4),
                                TransferUiUtil.dp(context, 2)
                            )
                        }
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
            showMangaPicker(context, host, allManga, categories, rootDir, source, allSources, downloadsUriString)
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

    private class TransferProgressUi(
        val dialog: AlertDialog,
        val fileLabel: TextView,
        val sizeLabel: TextView,
        val speedLabel: TextView,
        val percentLabel: TextView,
        val progressBar: ProgressBar
    )

    private fun createProgressDialog(
        context: Context,
        title: String,
        cancelled: AtomicBoolean
    ): TransferProgressUi {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TransferUiUtil.surfaceBg)
            setPadding(
                TransferUiUtil.dp(context, 18),
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 18),
                TransferUiUtil.dp(context, 14)
            )
        }
        val titleTv = TextView(context).apply {
            text = title
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        val fileTv = TextView(context).apply {
            text = "Menyiapkan transfer..."
            textSize = 13f
            setTextColor(TransferUiUtil.titleColor)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, TransferUiUtil.dp(context, 8), 0, TransferUiUtil.dp(context, 10))
        }
        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            isIndeterminate = false
        }
        val statsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, TransferUiUtil.dp(context, 6), 0, 0)
        }
        val sizeTv = TextView(context).apply {
            text = "0 B"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        val percentTv = TextView(context).apply {
            text = "0%"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.accentBlue)
            gravity = Gravity.END
        }
        statsRow.addView(sizeTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statsRow.addView(percentTv)

        val speedTv = TextView(context).apply {
            text = "Kecepatan: menghitung... • Sisa: menghitung..."
            textSize = 12f
            setTextColor(TransferUiUtil.subtitleColor)
            setPadding(0, TransferUiUtil.dp(context, 4), 0, TransferUiUtil.dp(context, 14))
        }
        val cancelBtn = TransferUiUtil.makeActionButton(context, "Batal", TransferUiUtil.mutedGray)

        root.addView(titleTv)
        root.addView(fileTv)
        root.addView(
            progressBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TransferUiUtil.dp(context, 10))
        )
        root.addView(statsRow)
        root.addView(speedTv)
        root.addView(
            LinearLayout(context).apply {
                gravity = Gravity.END
                addView(cancelBtn)
            }
        )

        val dialog = AlertDialog.Builder(context)
            .setView(root)
            .setCancelable(true)
            .setOnCancelListener { cancelled.set(true) }
            .create()

        cancelBtn.setOnClickListener {
            cancelled.set(true)
            dialog.dismiss()
        }
        dialog.show()
        return TransferProgressUi(dialog, fileTv, sizeTv, speedTv, percentTv, progressBar)
    }

    private fun updateProgressUi(
        ui: TransferProgressUi,
        fileInfo: String,
        doneBytes: Long,
        totalBytes: Long,
        speedBps: Double,
        force: Boolean = false
    ) {
        val pct = if (totalBytes > 0L) ((doneBytes.toDouble() / totalBytes.toDouble()) * 100.0).coerceIn(0.0, 100.0) else 0.0
        val barVal = if (totalBytes > 0L) (pct * 10.0).toInt().coerceIn(0, 1000) else 0
        val sizeStr = if (totalBytes > 0L) {
            "${TransferUiUtil.formatSize(doneBytes)} / ${TransferUiUtil.formatSize(totalBytes)}"
        } else {
            TransferUiUtil.formatSize(doneBytes)
        }
        val etaSec = if (totalBytes > doneBytes && speedBps > 1024.0) {
            ((totalBytes - doneBytes) / speedBps).toLong()
        } else {
            -1L
        }
        val speedStr = if (speedBps > 0.0) {
            "${TransferUiUtil.formatSpeed(speedBps)} • Sisa: ${TransferUiUtil.formatEta(etaSec)}"
        } else if (force && doneBytes >= totalBytes && totalBytes > 0L) {
            "Selesai!"
        } else {
            "Kecepatan: menghitung... • Sisa: menghitung..."
        }
        val pctText = if (totalBytes > 0L) "${pct.toInt()}%" else "..."

        main.post {
            if (!ui.dialog.isShowing) return@post
            ui.fileLabel.text = fileInfo
            ui.progressBar.isIndeterminate = totalBytes <= 0L
            if (totalBytes > 0L) ui.progressBar.progress = barVal
            ui.sizeLabel.text = sizeStr
            ui.percentLabel.text = pctText
            ui.speedLabel.text = speedStr
        }
    }

    private fun downloadOtherFiles(context: Context, host: String, docs: List<SharedDoc>) {
        val cancelled = AtomicBoolean(false)
        val ui = createProgressDialog(context, "Mengunduh File", cancelled)

        Thread {
            val totalFiles = docs.size
            val totalBytes = docs.sumOf { if (it.size > 0L) it.size else 0L }
            var transferredBytes = 0L
            var ok = 0
            var fail = 0
            var lastErr = ""
            val buffer = ByteArray(64 * 1024)
            val startTimeMs = System.currentTimeMillis()
            var lastUiMs = 0L
            var smoothedSpeed = 0.0
            var prevSampleBytes = 0L
            var prevSampleMs = startTimeMs

            for ((idx, doc) in docs.withIndex()) {
                if (cancelled.get()) break
                val fileLabel = "File ${idx + 1} / $totalFiles • ${doc.name}"
                val expectedBytes = if (doc.size > 0L) doc.size else 0L
                var fileStartBytes = transferredBytes
                updateProgressUi(ui, fileLabel, transferredBytes, totalBytes, smoothedSpeed, force = true)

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

                    val safeName = TransferUiUtil.sanitizeFileName(doc.name)
                    var fileBytes = 0L
                    conn.inputStream.use { input ->
                        saveToPublicDownloads(context, safeName, input, buffer, cancelled) { chunk ->
                            fileBytes += chunk
                            transferredBytes += chunk
                            val now = System.currentTimeMillis()
                            if (now - lastUiMs >= 350L) {
                                val dt = (now - prevSampleMs) / 1000.0
                                if (dt >= 0.35) {
                                    val inst = (transferredBytes - prevSampleBytes) / dt
                                    smoothedSpeed = if (smoothedSpeed <= 0.0) inst else (smoothedSpeed * 0.65 + inst * 0.35)
                                    prevSampleBytes = transferredBytes
                                    prevSampleMs = now
                                }
                                lastUiMs = now
                                updateProgressUi(ui, fileLabel, transferredBytes, totalBytes, smoothedSpeed)
                            }
                        }
                    }
                    conn.disconnect()
                    if (!cancelled.get()) {
                        if (expectedBytes > 0L && fileBytes < expectedBytes) {
                            transferredBytes = fileStartBytes + expectedBytes
                        }
                        ok++
                    }
                } catch (e: Exception) {
                    lastErr = e.message ?: e.javaClass.simpleName
                    fail++
                }
            }

            main.post {
                if (ui.dialog.isShowing) ui.dialog.dismiss()
                val errNote = if (fail > 0 && lastErr.isNotEmpty()) "\nError: $lastErr" else ""
                val msg = if (cancelled.get()) {
                    "Transfer dibatalkan. Berhasil: $ok, Gagal: $fail$errNote"
                } else {
                    "Selesai! Tersimpan di Download/TachiyomiTransfer ($ok berhasil, $fail gagal).$errNote"
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun saveToPublicDownloads(
        context: Context,
        fileName: String,
        input: java.io.InputStream,
        buffer: ByteArray,
        cancelled: AtomicBoolean,
        onProgress: (Int) -> Unit
    ) {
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
                        onProgress(read)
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
            val dest = run {
                val candidate = File(dir, fileName)
                if (!candidate.exists()) {
                    candidate
                } else {
                    val base = fileName.substringBeforeLast('.', fileName)
                    val ext = if ('.' in fileName) ".${fileName.substringAfterLast('.')}" else ""
                    var idx = 1
                    var next = File(dir, "$base ($idx)$ext")
                    while (next.exists()) {
                        idx++
                        next = File(dir, "$base ($idx)$ext")
                    }
                    next
                }
            }
            BufferedOutputStream(FileOutputStream(dest)).use { out ->
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    if (cancelled.get()) break
                    out.write(buffer, 0, read)
                    onProgress(read)
                }
            }
            if (cancelled.get()) dest.delete()
        }
    }

    private class ChapterDownloadCardUi(
        val progressBar: ProgressBar,
        val statusLabel: TextView
    )

    private class MangaDownloadGroupUi(
        val headerText: TextView,
        val chaptersContainer: LinearLayout,
        var expanded: Boolean,
        val title: String,
        val totalChapters: Int
    ) {
        fun updateHeader(doneCount: Int, failCount: Int) {
            val arrow = if (expanded) "▾" else "▸"
            val extra = when {
                failCount > 0 -> " • $doneCount/$totalChapters selesai ($failCount gagal)"
                doneCount >= totalChapters -> " • ✓ Selesai ($totalChapters/$totalChapters)"
                else -> " • $doneCount/$totalChapters selesai"
            }
            headerText.text = "$arrow $title$extra"
        }
    }

    private fun startComicDownload(
        context: Context,
        host: String,
        chapters: List<TransferChapter>,
        rootDir: UniFile
    ) {
        val cancelled = AtomicBoolean(false)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TransferUiUtil.surfaceBg)
            setPadding(
                TransferUiUtil.dp(context, 14),
                TransferUiUtil.dp(context, 14),
                TransferUiUtil.dp(context, 14),
                TransferUiUtil.dp(context, 12)
            )
        }

        val titleTv = TextView(context).apply {
            text = "Mengunduh Komik (${chapters.size} ch)"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        val overallBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            isIndeterminate = false
        }
        val overallStatsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, TransferUiUtil.dp(context, 4), 0, 0)
        }
        val overallSizeTv = TextView(context).apply {
            text = "0 B"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
        }
        val overallPctTv = TextView(context).apply {
            text = "0%"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.accentBlue)
        }
        overallStatsRow.addView(overallSizeTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        overallStatsRow.addView(overallPctTv)

        val overallSpeedTv = TextView(context).apply {
            text = "Kecepatan: menghitung... • Sisa: menghitung..."
            textSize = 12f
            setTextColor(TransferUiUtil.subtitleColor)
            setPadding(0, TransferUiUtil.dp(context, 2), 0, TransferUiUtil.dp(context, 8))
        }

        root.addView(titleTv)
        root.addView(
            overallBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TransferUiUtil.dp(context, 8)).apply {
                topMargin = TransferUiUtil.dp(context, 8)
            }
        )
        root.addView(overallStatsRow)
        root.addView(overallSpeedTv)

        // Daftar chapter dikelompokkan per judul komik & bisa disembunyikan (collapse/expand)
        val scrollView = ScrollView(context)
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val chapterUiMap = HashMap<TransferChapter, ChapterDownloadCardUi>()
        val groupUiMap = LinkedHashMap<String, MangaDownloadGroupUi>()
        val groupDoneCount = HashMap<String, Int>()
        val groupFailCount = HashMap<String, Int>()

        val grouped = chapters.groupBy { it.manga }
        for ((mangaTitle, chList) in grouped) {
            groupDoneCount[mangaTitle] = 0
            groupFailCount[mangaTitle] = 0

            val headerTv = TextView(context).apply {
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(TransferUiUtil.accentBlue)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(
                    TransferUiUtil.dp(context, 6),
                    TransferUiUtil.dp(context, 10),
                    TransferUiUtil.dp(context, 6),
                    TransferUiUtil.dp(context, 4)
                )
            }
            val chContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            val groupUi = MangaDownloadGroupUi(
                headerText = headerTv,
                chaptersContainer = chContainer,
                expanded = true,
                title = mangaTitle,
                totalChapters = chList.size
            )
            groupUi.updateHeader(0, 0)
            groupUiMap[mangaTitle] = groupUi

            headerTv.setOnClickListener {
                groupUi.expanded = !groupUi.expanded
                chContainer.visibility = if (groupUi.expanded) View.VISIBLE else View.GONE
                groupUi.updateHeader(groupDoneCount[mangaTitle] ?: 0, groupFailCount[mangaTitle] ?: 0)
            }

            listContainer.addView(headerTv)

            for (ch in chList) {
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = TransferUiUtil.roundedBg(Color.WHITE, 8, context, TransferUiUtil.dividerColor, 1)
                    setPadding(
                        TransferUiUtil.dp(context, 12),
                        TransferUiUtil.dp(context, 8),
                        TransferUiUtil.dp(context, 12),
                        TransferUiUtil.dp(context, 8)
                    )
                }
                val chTitle = TextView(context).apply {
                    text = ch.name
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(TransferUiUtil.titleColor)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                val chBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    progress = 0
                }
                val chStatus = TextView(context).apply {
                    text = "Menunggu • ${TransferUiUtil.formatSize(ch.totalBytes)}"
                    textSize = 11f
                    setTextColor(TransferUiUtil.subtitleColor)
                }
                card.addView(chTitle)
                card.addView(
                    chBar,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TransferUiUtil.dp(context, 6)).apply {
                        topMargin = TransferUiUtil.dp(context, 4)
                        bottomMargin = TransferUiUtil.dp(context, 3)
                    }
                )
                card.addView(chStatus)

                chapterUiMap[ch] = ChapterDownloadCardUi(chBar, chStatus)
                chContainer.addView(
                    card,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = TransferUiUtil.dp(context, 6)
                    }
                )
            }
            listContainer.addView(chContainer)
        }

        scrollView.addView(listContainer)
        val scrollHeight = (context.resources.displayMetrics.heightPixels * 0.48).toInt()
        root.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, scrollHeight))

        val cancelBtn = TransferUiUtil.makeActionButton(context, "Batal", TransferUiUtil.mutedGray)
        root.addView(
            LinearLayout(context).apply {
                gravity = Gravity.END
                addView(cancelBtn)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 10)
            }
        )

        val dialog = AlertDialog.Builder(context)
            .setView(root)
            .setCancelable(true)
            .setOnCancelListener { cancelled.set(true) }
            .create()

        cancelBtn.setOnClickListener {
            cancelled.set(true)
            dialog.dismiss()
        }
        dialog.show()

        Thread {
            val totalBytesAll = chapters.sumOf { ch -> ch.files.sumOf { if (it.size > 0L) it.size else 0L } }
            var overallBytesDone = 0L
            var ok = 0
            var fail = 0
            var lastErr = ""
            val buffer = ByteArray(64 * 1024)
            val startTimeMs = System.currentTimeMillis()
            var lastUiMs = 0L
            var smoothedSpeed = 0.0
            var prevSampleBytes = 0L
            var prevSampleMs = startTimeMs

            for (ch in chapters) {
                if (cancelled.get()) break
                val chTotalBytes = ch.files.sumOf { if (it.size > 0L) it.size else 0L }
                var chBytesDone = 0L
                var chFail = 0
                val cardUi = chapterUiMap[ch]

                main.post {
                    if (!dialog.isShowing) return@post
                    cardUi?.statusLabel?.setTextColor(TransferUiUtil.accentBlue)
                    cardUi?.statusLabel?.text = "Mengunduh... 0% • ${TransferUiUtil.formatSize(chTotalBytes)}"
                }

                for (rf in ch.files) {
                    if (cancelled.get()) break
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
                            val sz = if (rf.size > 0L) rf.size else 0L
                            chBytesDone += sz
                            overallBytesDone += sz
                            prevSampleBytes = overallBytesDone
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
                            lastErr = "HTTP ${conn.responseCode}"
                            chFail++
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
                                    chBytesDone += read
                                    overallBytesDone += read

                                    val now = System.currentTimeMillis()
                                    if (now - lastUiMs >= 350L) {
                                        val dt = (now - prevSampleMs) / 1000.0
                                        if (dt >= 0.35) {
                                            val inst = (overallBytesDone - prevSampleBytes) / dt
                                            smoothedSpeed = if (smoothedSpeed <= 0.0) inst else (smoothedSpeed * 0.65 + inst * 0.35)
                                            prevSampleBytes = overallBytesDone
                                            prevSampleMs = now
                                        }
                                        lastUiMs = now

                                        val allPct = if (totalBytesAll > 0L) ((overallBytesDone.toDouble() / totalBytesAll.toDouble()) * 100.0).coerceIn(0.0, 100.0) else 0.0
                                        val chPct = if (chTotalBytes > 0L) ((chBytesDone.toDouble() / chTotalBytes.toDouble()) * 100.0).coerceIn(0.0, 100.0) else 0.0
                                        val etaAll = if (totalBytesAll > overallBytesDone && smoothedSpeed > 1024.0) ((totalBytesAll - overallBytesDone) / smoothedSpeed).toLong() else -1L
                                        val etaCh = if (chTotalBytes > chBytesDone && smoothedSpeed > 1024.0) ((chTotalBytes - chBytesDone) / smoothedSpeed).toLong() else -1L
                                        val spdText = TransferUiUtil.formatSpeed(smoothedSpeed)

                                        main.post {
                                            if (!dialog.isShowing) return@post
                                            overallBar.progress = (allPct * 10.0).toInt().coerceIn(0, 1000)
                                            overallSizeTv.text = "${TransferUiUtil.formatSize(overallBytesDone)} / ${TransferUiUtil.formatSize(totalBytesAll)}"
                                            overallPctTv.text = "${allPct.toInt()}%"
                                            overallSpeedTv.text = "$spdText • Sisa: ${TransferUiUtil.formatEta(etaAll)}"

                                            cardUi?.progressBar?.progress = (chPct * 10.0).toInt().coerceIn(0, 1000)
                                            cardUi?.statusLabel?.text = "${TransferUiUtil.formatSize(chBytesDone)} / ${TransferUiUtil.formatSize(chTotalBytes)} • ${chPct.toInt()}% • $spdText • ${TransferUiUtil.formatEta(etaCh)}"
                                        }
                                    }
                                }
                            }
                        }
                        conn.disconnect()
                        if (cancelled.get()) {
                            dest.delete()
                        } else {
                            ok++
                        }
                    } catch (e: Exception) {
                        lastErr = e.message ?: e.javaClass.simpleName
                        chFail++
                        fail++
                    }
                }

                if (!cancelled.get()) {
                    val mTitle = ch.manga
                    if (chFail == 0) {
                        groupDoneCount[mTitle] = (groupDoneCount[mTitle] ?: 0) + 1
                    } else {
                        groupFailCount[mTitle] = (groupFailCount[mTitle] ?: 0) + 1
                    }
                    val doneCnt = groupDoneCount[mTitle] ?: 0
                    val failCnt = groupFailCount[mTitle] ?: 0
                    val allPct = if (totalBytesAll > 0L) ((overallBytesDone.toDouble() / totalBytesAll.toDouble()) * 100.0).coerceIn(0.0, 100.0) else 100.0

                    main.post {
                        if (!dialog.isShowing) return@post
                        overallBar.progress = (allPct * 10.0).toInt().coerceIn(0, 1000)
                        overallSizeTv.text = "${TransferUiUtil.formatSize(overallBytesDone)} / ${TransferUiUtil.formatSize(totalBytesAll)}"
                        overallPctTv.text = "${allPct.toInt()}%"

                        if (chFail == 0) {
                            cardUi?.progressBar?.progress = 1000
                            cardUi?.statusLabel?.setTextColor(Color.parseColor("#2E7D32"))
                            cardUi?.statusLabel?.text = "✓ Selesai • ${TransferUiUtil.formatSize(chTotalBytes)}"
                        } else {
                            cardUi?.statusLabel?.setTextColor(Color.parseColor("#C62828"))
                            cardUi?.statusLabel?.text = "✗ Gagal ($chFail file) • $lastErr"
                        }
                        groupUiMap[mTitle]?.updateHeader(doneCnt, failCnt)
                    }
                }
            }

            main.post {
                if (dialog.isShowing) dialog.dismiss()
                val errNote = if (fail > 0 && lastErr.isNotEmpty()) "\nError: $lastErr" else ""
                val msg = if (cancelled.get()) {
                    "Transfer dibatalkan. Berhasil: $ok, Gagal: $fail$errNote"
                } else {
                    "Transfer selesai! Berhasil/ada: $ok file, Gagal: $fail file.$errNote"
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
            result.add(
                TransferSource(
                    id = s.getLong("id"),
                    name = s.getString("name"),
                    dir = s.optString("dir", s.getString("name")),
                    count = s.optInt("count", 0)
                )
            )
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

    private fun parseCategories(root: JSONObject): List<TransferCategory> {
        val arr = root.optJSONArray("categories") ?: return emptyList()
        val result = mutableListOf<TransferCategory>()
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            result.add(TransferCategory(c.getInt("id"), c.getString("name")))
        }
        return result
    }

    private fun parseMangaList(root: JSONObject): List<TransferManga> {
        val mangaArr = root.optJSONArray("manga") ?: return emptyList()
        val result = mutableListOf<TransferManga>()
        for (i in 0 until mangaArr.length()) {
            val m = mangaArr.getJSONObject(i)
            val catArr = m.optJSONArray("categories")
            val cats = mutableListOf<Int>()
            if (catArr != null) {
                for (j in 0 until catArr.length()) cats.add(catArr.getInt(j))
            }
            result.add(
                TransferManga(
                    id = m.getLong("id"),
                    sourceId = m.getLong("sourceId"),
                    source = m.getString("source"),
                    name = m.getString("name"),
                    title = m.optString("title", m.getString("name")),
                    unread = m.optInt("unread", 0),
                    read = m.optInt("read", 0),
                    categories = cats,
                    lastReadRank = m.optInt("lastReadRank", Int.MAX_VALUE),
                    dateAdded = m.optLong("dateAdded", 0L)
                )
            )
        }
        return result
    }

    private fun parseChapters(root: JSONObject): List<TransferChapter> {
        val chArr = root.optJSONArray("chapters") ?: return emptyList()
        val result = mutableListOf<TransferChapter>()
        for (i in 0 until chArr.length()) {
            val c = chArr.getJSONObject(i)
            val fArr = c.getJSONArray("files")
            val files = mutableListOf<TransferFile>()
            for (k in 0 until fArr.length()) {
                val f = fArr.getJSONObject(k)
                files.add(TransferFile(f.getString("relPath"), f.getLong("size")))
            }
            result.add(
                TransferChapter(
                    source = c.getString("source"),
                    manga = c.getString("manga"),
                    name = c.getString("name"),
                    files = files
                )
            )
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
