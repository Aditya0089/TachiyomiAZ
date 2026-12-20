package eu.kanade.tachiyomi.ui.setting

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.content.ContentUris
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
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
import android.widget.AbsListView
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

    /**
     * Modern compact circular checkmark badge matching the approved 19dp white-ringed design.
     */
    class CleanCheckView(context: Context, checked: Boolean, sizeDp: Int = 19) : View(context) {
        var isChecked: Boolean = checked
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val checkedColor = Color.parseColor("#1B68C8")
        private val uncheckedColor = Color.argb(62, 15, 23, 42)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = 1.5f * context.resources.displayMetrics.density
        }
        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = 2.1f * context.resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val checkPath = Path()

        init {
            val px = dp(context, sizeDp)
            layoutParams = ViewGroup.LayoutParams(px, px)
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f) - (ringPaint.strokeWidth / 2f) - 0.5f
            if (r <= 0f) return
            fillPaint.color = if (isChecked) checkedColor else uncheckedColor
            canvas.drawCircle(cx, cy, r, fillPaint)
            canvas.drawCircle(cx, cy, r, ringPaint)
            if (isChecked) {
                checkPath.reset()
                checkPath.moveTo(cx - r * 0.42f, cy + r * 0.02f)
                checkPath.lineTo(cx - r * 0.12f, cy + r * 0.34f)
                checkPath.lineTo(cx + r * 0.46f, cy - r * 0.30f)
                canvas.drawPath(checkPath, checkPaint)
            }
        }
    }

    fun makeCleanCheckView(context: Context, checked: Boolean, sizeDp: Int = 19): CleanCheckView {
        return CleanCheckView(context, checked, sizeDp)
    }

    /**
     * Reusable long-press + drag multi-select with smooth 60fps edge auto-scrolling
     * for both ListView and GridView.
     */
    fun attachDragSelectAutoScroll(
        view: AbsListView,
        isSelectable: (position: Int) -> Boolean,
        isChecked: (position: Int) -> Boolean,
        setRangeChecked: (from: Int, to: Int, checked: Boolean) -> Unit,
        onDragFinished: () -> Unit
    ) {
        val ctx = view.context
        val handler = Handler(Looper.getMainLooper())
        val touchSlop = dp(ctx, 10)
        val edgeZone = dp(ctx, 56)
        val minStep = dp(ctx, 5).toFloat()
        val maxStep = dp(ctx, 18).toFloat()

        var dragActive = false
        var dragTargetChecked = true
        var dragLastPos = -1
        var pendingPos = -1
        var startX = 0f
        var startY = 0f
        var lastX = 0f
        var lastY = 0f
        var suppressClick = false

        fun applySweep() {
            val curPos = view.pointToPosition(lastX.toInt(), lastY.toInt())
            if (curPos != AbsListView.INVALID_POSITION && curPos != dragLastPos) {
                val from = if (dragLastPos != AbsListView.INVALID_POSITION) minOf(dragLastPos, curPos) else curPos
                val to = if (dragLastPos != AbsListView.INVALID_POSITION) maxOf(dragLastPos, curPos) else curPos
                setRangeChecked(from, to, dragTargetChecked)
                dragLastPos = curPos
            }
        }

        val autoScrollRunnable = object : Runnable {
            override fun run() {
                if (!dragActive) return
                val h = view.height
                if (h > 0) {
                    val delta = when {
                        lastY > h - edgeZone -> {
                            val ratio = ((lastY - (h - edgeZone)) / edgeZone.toFloat()).coerceIn(0f, 1.5f)
                            (minStep + (maxStep - minStep) * ratio).toInt()
                        }
                        lastY < edgeZone -> {
                            val ratio = (((edgeZone - lastY) / edgeZone.toFloat())).coerceIn(0f, 1.5f)
                            -(minStep + (maxStep - minStep) * ratio).toInt()
                        }
                        else -> 0
                    }
                    if (delta != 0) {
                        view.smoothScrollBy(delta, 0)
                        applySweep()
                    }
                }
                handler.postDelayed(this, 16L)
            }
        }

        val longPressRunnable = Runnable {
            val pos = pendingPos
            if (pos != AbsListView.INVALID_POSITION && isSelectable(pos)) {
                dragActive = true
                suppressClick = true
                dragLastPos = pos
                dragTargetChecked = !isChecked(pos)
                view.requestDisallowInterceptTouchEvent(true)
                setRangeChecked(pos, pos, dragTargetChecked)
                handler.removeCallbacks(autoScrollRunnable)
                handler.postDelayed(autoScrollRunnable, 16L)
            }
        }

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    lastX = event.x
                    lastY = event.y
                    suppressClick = false
                    pendingPos = view.pointToPosition(event.x.toInt(), event.y.toInt())
                    if (pendingPos != AbsListView.INVALID_POSITION && isSelectable(pendingPos)) {
                        handler.removeCallbacks(longPressRunnable)
                        handler.postDelayed(longPressRunnable, 240L)
                    }
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = event.x
                    lastY = event.y
                    if (!dragActive) {
                        if (Math.abs(event.x - startX) > touchSlop || Math.abs(event.y - startY) > touchSlop) {
                            handler.removeCallbacks(longPressRunnable)
                        }
                        false
                    } else {
                        applySweep()
                        true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    handler.removeCallbacks(autoScrollRunnable)
                    val wasDragging = dragActive
                    dragActive = false
                    dragLastPos = -1
                    pendingPos = -1
                    view.requestDisallowInterceptTouchEvent(false)
                    if (wasDragging) {
                        onDragFinished()
                        true
                    } else {
                        suppressClick
                    }
                }
                else -> false
            }
        }
    }

    fun makeDialogShell(context: Context, padH: Int = 18, padTop: Int = 18, padBot: Int = 14): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.WHITE, 20, context, Color.parseColor("#E2E8F0"), 1)
            setPadding(dp(context, padH), dp(context, padTop), dp(context, padH), dp(context, padBot))
        }
    }

    fun applyTransparentWindow(dialog: AlertDialog) {
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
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
        val root = TransferUiUtil.makeDialogShell(context, padH = 16, padTop = 18, padBot = 12)
        val header = TextView(context).apply {
            text = "Transfer Wi-Fi"
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        }
        val sub = TextView(context).apply {
            text = "Pilih mode kirim atau terima lewat Wi-Fi lokal"
            textSize = 12.5f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, TransferUiUtil.dp(context, 3), 0, TransferUiUtil.dp(context, 14))
        }
        root.addView(header)
        root.addView(sub)

        val dialogHolder = arrayOfNulls<AlertDialog>(1)

        fun makeTileCard(
            iconText: String,
            iconBg: String,
            iconFg: String,
            title: String,
            desc: String,
            cardBg: String = "#F8FAFC",
            borderHex: String = "#E2E8F0",
            onClick: () -> Unit
        ): LinearLayout {
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = TransferUiUtil.roundedBg(
                    Color.parseColor(cardBg),
                    14,
                    context,
                    Color.parseColor(borderHex),
                    1
                )
                setPadding(
                    TransferUiUtil.dp(context, 12),
                    TransferUiUtil.dp(context, 12),
                    TransferUiUtil.dp(context, 12),
                    TransferUiUtil.dp(context, 12)
                )
                val badge = TextView(context).apply {
                    text = iconText
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor(iconFg))
                    background = TransferUiUtil.roundedBg(Color.parseColor(iconBg), 10, context)
                }
                addView(
                    badge,
                    LinearLayout.LayoutParams(
                        TransferUiUtil.dp(context, 34),
                        TransferUiUtil.dp(context, 34)
                    )
                )
                addView(
                    TextView(context).apply {
                        text = title
                        textSize = 13.5f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.parseColor("#0F172A"))
                        setPadding(0, TransferUiUtil.dp(context, 9), 0, TransferUiUtil.dp(context, 2))
                    }
                )
                addView(
                    TextView(context).apply {
                        text = desc
                        textSize = 11.2f
                        setTextColor(Color.parseColor("#64748B"))
                    }
                )
                setOnClickListener {
                    dialogHolder[0]?.dismiss()
                    onClick()
                }
            }
        }

        fun makeWideCard(
            iconText: String,
            iconBg: String,
            iconFg: String,
            title: String,
            desc: String,
            cardBg: String,
            borderHex: String,
            onClick: () -> Unit
        ): LinearLayout {
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = TransferUiUtil.roundedBg(
                    Color.parseColor(cardBg),
                    14,
                    context,
                    Color.parseColor(borderHex),
                    1
                )
                setPadding(
                    TransferUiUtil.dp(context, 12),
                    TransferUiUtil.dp(context, 11),
                    TransferUiUtil.dp(context, 12),
                    TransferUiUtil.dp(context, 11)
                )
                val badge = TextView(context).apply {
                    text = iconText
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor(iconFg))
                    background = TransferUiUtil.roundedBg(Color.parseColor(iconBg), 10, context)
                }
                addView(
                    badge,
                    LinearLayout.LayoutParams(
                        TransferUiUtil.dp(context, 36),
                        TransferUiUtil.dp(context, 36)
                    )
                )
                addView(
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(TransferUiUtil.dp(context, 11), 0, 0, 0)
                        addView(
                            TextView(context).apply {
                                text = title
                                textSize = 13.5f
                                setTypeface(typeface, Typeface.BOLD)
                                setTextColor(Color.parseColor("#0F172A"))
                            }
                        )
                        addView(
                            TextView(context).apply {
                                text = desc
                                textSize = 11.2f
                                setTextColor(Color.parseColor("#64748B"))
                            }
                        )
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                addView(
                    TextView(context).apply {
                        text = "›"
                        textSize = 18f
                        setTextColor(Color.parseColor("#94A3B8"))
                    }
                )
                setOnClickListener {
                    dialogHolder[0]?.dismiss()
                    onClick()
                }
            }
        }

        val gridRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        gridRow.addView(
            makeTileCard(
                iconText = "BK",
                iconBg = "#DBEAFE",
                iconFg = "#1D4ED8",
                title = "Kirim Komik",
                desc = "Server Wi-Fi & CBZ",
                onClick = {
                    val rootDir = UniFile.fromUri(context, Uri.parse(downloadsUriString))
                    if (rootDir == null || !rootDir.exists()) {
                        Toast.makeText(context, "Folder download tidak ditemukan.", Toast.LENGTH_LONG).show()
                    } else {
                        startServerDialog(context, comicRoot = rootDir, docs = emptyList())
                    }
                }
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = TransferUiUtil.dp(context, 5)
            }
        )
        gridRow.addView(
            makeTileCard(
                iconText = "FL",
                iconBg = "#FFEDD5",
                iconFg = "#C2410C",
                title = "Kirim File",
                desc = "APK, video, musik, dll",
                onClick = { showBuiltInFileSender(context, onPickOtherFiles) }
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = TransferUiUtil.dp(context, 5)
            }
        )
        root.addView(
            gridRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = TransferUiUtil.dp(context, 10)
            }
        )
        root.addView(
            makeWideCard(
                iconText = "CD",
                iconBg = "#EDE9FE",
                iconFg = "#6D28D9",
                title = "Kirim Cadangan",
                desc = "Pustaka, riwayat, & pengaturan",
                cardBg = "#F5F3FF",
                borderHex = "#DDD6FE",
                onClick = { createAndShareFullBackup(context) }
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = TransferUiUtil.dp(context, 10)
            }
        )
        root.addView(
            makeWideCard(
                iconText = "↓",
                iconBg = "#D1FAE5",
                iconFg = "#047857",
                title = "Terima dari HP Lain",
                desc = "Deteksi otomatis atau IP manual",
                cardBg = "#ECFDF5",
                borderHex = "#A7F3D0",
                onClick = { startReceivePicker(context, downloadsUriString) }
            )
        )

        val closeBtn = TextView(context).apply {
            text = "Tutup"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#475569"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#F1F5F9"), 10, context)
            setPadding(0, TransferUiUtil.dp(context, 10), 0, TransferUiUtil.dp(context, 10))
            setOnClickListener { dialogHolder[0]?.dismiss() }
        }
        root.addView(
            closeBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 14)
            }
        )

        val dialog = AlertDialog.Builder(context)
            .setView(root)
            .setCancelable(true)
            .create()
        dialogHolder[0] = dialog
        dialog.show()
        TransferUiUtil.applyTransparentWindow(dialog)
    }

    private fun createAndShareFullBackup(context: Context) {
        val root = TransferUiUtil.makeDialogShell(context, padH = 20, padTop = 22, padBot = 20).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val iconCircle = TextView(context).apply {
            text = "↑"
            textSize = 22f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#6D28D9"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#EDE9FE"), 26, context, Color.parseColor("#DDD6FE"), 2)
        }
        root.addView(
            iconCircle,
            LinearLayout.LayoutParams(TransferUiUtil.dp(context, 52), TransferUiUtil.dp(context, 52))
        )
        root.addView(
            TextView(context).apply {
                text = "Menyiapkan Cadangan"
                textSize = 17f
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#0F172A"))
                setPadding(0, TransferUiUtil.dp(context, 12), 0, TransferUiUtil.dp(context, 4))
            }
        )
        root.addView(
            TextView(context).apply {
                text = "Mengemas data pustaka menjadi file backup..."
                textSize = 12.2f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#64748B"))
            }
        )
        val spinner = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }
        root.addView(
            spinner,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TransferUiUtil.dp(context, 12)).apply {
                topMargin = TransferUiUtil.dp(context, 14)
                bottomMargin = TransferUiUtil.dp(context, 14)
            }
        )

        fun makeMiniChip(label: String): TextView {
            return TextView(context).apply {
                text = label
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#5B21B6"))
                background = TransferUiUtil.roundedBg(Color.parseColor("#F5F3FF"), 10, context, Color.parseColor("#DDD6FE"), 1)
                setPadding(
                    TransferUiUtil.dp(context, 8),
                    TransferUiUtil.dp(context, 8),
                    TransferUiUtil.dp(context, 8),
                    TransferUiUtil.dp(context, 8)
                )
            }
        }
        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(makeMiniChip("Manga"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = TransferUiUtil.dp(context, 4) })
        row1.addView(makeMiniChip("Kategori"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = TransferUiUtil.dp(context, 4) })
        val row2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(makeMiniChip("Riwayat & Bab"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = TransferUiUtil.dp(context, 4) })
        row2.addView(makeMiniChip("Pengaturan"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = TransferUiUtil.dp(context, 4) })
        root.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = TransferUiUtil.dp(context, 8) })
        root.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val loading = AlertDialog.Builder(context)
            .setView(root)
            .setCancelable(false)
            .create()
        loading.show()
        TransferUiUtil.applyTransparentWindow(loading)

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

        val rootLayout = TransferUiUtil.makeDialogShell(context, padH = 18, padTop = 18, padBot = 16)

        val activePill = TextView(context).apply {
            text = "●  Server Wi-Fi Aktif"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#047857"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#ECFDF5"), 999, context, Color.parseColor("#A7F3D0"), 1)
            setPadding(TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 4), TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 4))
        }
        val titleView = TextView(context).apply {
            text = if (comicRoot != null) "Mode Kirim Komik Aktif" else "Kirim ${docs.size} File Aktif"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(0, TransferUiUtil.dp(context, 10), 0, TransferUiUtil.dp(context, 2))
        }
        val subView = TextView(context).apply {
            text = if (comicRoot != null) "Siap ditemukan otomatis oleh HP penerima" else "Siap diunduh lewat aplikasi atau Chrome"
            textSize = 12.2f
            setTextColor(Color.parseColor("#64748B"))
        }

        val infoCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = TransferUiUtil.roundedBg(Color.parseColor("#F8FAFC"), 12, context, Color.parseColor("#E2E8F0"), 1)
            setPadding(TransferUiUtil.dp(context, 12), TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 12), TransferUiUtil.dp(context, 10))
        }
        val statusView = TextView(context).apply {
            text = "Menyalakan server & deteksi otomatis..."
            textSize = 12.5f
            setTextColor(Color.parseColor("#334155"))
        }
        infoCard.addView(statusView)

        val ipCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = TransferUiUtil.roundedBg(Color.parseColor("#EFF6FF"), 12, context, Color.parseColor("#BFDBFE"), 1)
            setPadding(TransferUiUtil.dp(context, 12), TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 10))
            visibility = View.GONE
        }
        val ipText = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#1E3A8A"))
        }
        var currentCopyValue = ""
        val copyBtn = TextView(context).apply {
            text = "Salin"
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = TransferUiUtil.roundedBg(Color.parseColor("#1B68C8"), 8, context)
            setPadding(TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 6), TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 6))
            setOnClickListener {
                if (currentCopyValue.isNotEmpty()) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Transfer Wi-Fi", currentCopyValue))
                    Toast.makeText(context, "Disalin: $currentCopyValue", Toast.LENGTH_SHORT).show()
                }
            }
        }
        ipCard.addView(ipText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ipCard.addView(copyBtn)

        val stopBtn = TextView(context).apply {
            text = "Stop Server"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#B91C1C"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#FEF2F2"), 12, context, Color.parseColor("#FECACA"), 1)
            setPadding(0, TransferUiUtil.dp(context, 11), 0, TransferUiUtil.dp(context, 11))
        }

        rootLayout.addView(activePill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rootLayout.addView(titleView)
        rootLayout.addView(subView)
        rootLayout.addView(
            infoCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 12)
            }
        )
        rootLayout.addView(
            ipCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 8)
            }
        )
        rootLayout.addView(
            stopBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 14)
            }
        )

        val stopServer = {
            server.stop()
            if (activeServer === server) activeServer = null
        }

        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)

        stopBtn.setOnClickListener {
            stopServer()
            dialog.dismiss()
        }
        dialog.show()
        TransferUiUtil.applyTransparentWindow(dialog)

        server.start(
            onStarted = { addr ->
                main.post {
                    statusView.text = if (comicRoot != null) {
                        "Di HP penerima cukup buka:\nTransfer Wi-Fi → Terima dari HP Lain"
                    } else {
                        "Di HP penerima buka Transfer Wi-Fi → Terima dari HP Lain, atau buka tautan di bawah lewat Chrome."
                    }
                    currentCopyValue = if (comicRoot != null) addr else "http://$addr"
                    ipText.text = currentCopyValue
                    ipCard.visibility = View.VISIBLE
                }
            },
            onError = { err ->
                main.post {
                    statusView.text = "Gagal menyalakan server: ${err.message}"
                    ipCard.visibility = View.GONE
                }
            }
        )
    }

    private fun startReceivePicker(context: Context, downloadsUriString: String) {
        val rootLayout = TransferUiUtil.makeDialogShell(context, padH = 16, padTop = 18, padBot = 14)

        val recvBadge = TextView(context).apply {
            text = "◉  Pencarian Otomatis"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#047857"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#ECFDF5"), 999, context, Color.parseColor("#A7F3D0"), 1)
            setPadding(TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 4), TransferUiUtil.dp(context, 10), TransferUiUtil.dp(context, 4))
        }
        rootLayout.addView(recvBadge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val titleView = TextView(context).apply {
            text = "Cari HP Pengirim"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(0, TransferUiUtil.dp(context, 8), 0, 0)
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
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)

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
                            background = TransferUiUtil.roundedBg(Color.parseColor("#F8FAFC"), 12, context, Color.parseColor("#93C5FD"), 1)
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

        TransferUiUtil.attachDragSelectAutoScroll(
            view = gridView,
            isSelectable = { pos -> pos in filtered.indices },
            isChecked = { pos -> filtered.getOrNull(pos)?.key in selectedKeys },
            setRangeChecked = { from, to, checked ->
                var changed = false
                for (i in from..to) {
                    val m = filtered.getOrNull(i) ?: continue
                    val was = m.key in selectedKeys
                    if (was != checked) {
                        if (checked) selectedKeys.add(m.key) else selectedKeys.remove(m.key)
                        changed = true
                    }
                }
                if (changed) {
                    adapter.notifyDataSetChanged()
                    updateSummary()
                }
            },
            onDragFinished = { updateSummary() }
        )

        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)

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
        val loadRoot = TransferUiUtil.makeDialogShell(context, padH = 20, padTop = 22, padBot = 20).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val bookBadge = TextView(context).apply {
            text = "BK"
            textSize = 14f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1D4ED8"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#DBEAFE"), 14, context, Color.parseColor("#BFDBFE"), 1)
        }
        loadRoot.addView(bookBadge, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 48), TransferUiUtil.dp(context, 48)))
        loadRoot.addView(
            TextView(context).apply {
                text = "Memuat Chapter..."
                textSize = 17f
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#0F172A"))
                setPadding(0, TransferUiUtil.dp(context, 12), 0, TransferUiUtil.dp(context, 6))
            }
        )
        loadRoot.addView(
            TextView(context).apply {
                text = "${selectedManga.size} komik"
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#1D4ED8"))
                background = TransferUiUtil.roundedBg(Color.parseColor("#EFF6FF"), 999, context, Color.parseColor("#BFDBFE"), 1)
                setPadding(TransferUiUtil.dp(context, 12), TransferUiUtil.dp(context, 4), TransferUiUtil.dp(context, 12), TransferUiUtil.dp(context, 4))
            }
        )
        loadRoot.addView(
            ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TransferUiUtil.dp(context, 12)).apply {
                topMargin = TransferUiUtil.dp(context, 14)
                bottomMargin = TransferUiUtil.dp(context, 8)
            }
        )
        loadRoot.addView(
            TextView(context).apply {
                text = "Membaca daftar file unduhan dari HP pengirim..."
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#64748B"))
            }
        )
        val loading = AlertDialog.Builder(context)
            .setView(loadRoot)
            .setCancelable(false)
            .create()
        loading.setCanceledOnTouchOutside(false)
        loading.show()
        TransferUiUtil.applyTransparentWindow(loading)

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
        val grouped = allChapters.groupBy { it.manga }
        val expandedMap = grouped.keys.associateWith { true }.toMutableMap()
        val checkedChapters = allChapters.toMutableSet()
        val rows = mutableListOf<ChapterRow>()

        fun rebuildRows() {
            rows.clear()
            for ((title, list) in grouped) {
                rows.add(ChapterRow.Header(title))
                if (expandedMap[title] == true) {
                    for (ch in list) rows.add(ChapterRow.Item(ch))
                }
            }
        }
        rebuildRows()

        val rootLayout = TransferUiUtil.makeDialogShell(context, padH = 18, padTop = 20, padBot = 16)

        // Header with soft-blue book badge + live count/size summary
        val topHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bookIcon = TextView(context).apply {
            text = "BK"
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1D4ED8"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#DBEAFE"), 11, context, Color.parseColor("#BFDBFE"), 1)
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(TransferUiUtil.dp(context, 10), 0, 0, 0)
        }
        val headerTitle = TextView(context).apply {
            text = "Pilih Chapter (${checkedChapters.size})"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        }
        val headerSub = TextView(context).apply {
            textSize = 11.8f
            setTextColor(Color.parseColor("#64748B"))
        }
        titleCol.addView(headerTitle)
        titleCol.addView(headerSub)
        topHeader.addView(bookIcon, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 36), TransferUiUtil.dp(context, 36)))
        topHeader.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rootLayout.addView(topHeader)

        // Clean equal-width Pilih semua & Hapus semua buttons
        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val selectAllBtn = TextView(context).apply {
            text = "Pilih semua"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1D4ED8"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#EFF6FF"), 10, context, Color.parseColor("#BFDBFE"), 1)
            setPadding(0, TransferUiUtil.dp(context, 9), 0, TransferUiUtil.dp(context, 9))
        }
        val clearBtn = TextView(context).apply {
            text = "Hapus semua"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#475569"))
            background = TransferUiUtil.roundedBg(Color.WHITE, 10, context, Color.parseColor("#CBD5E1"), 1)
            setPadding(0, TransferUiUtil.dp(context, 9), 0, TransferUiUtil.dp(context, 9))
        }
        quickRow.addView(selectAllBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = TransferUiUtil.dp(context, 5)
        })
        quickRow.addView(clearBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = TransferUiUtil.dp(context, 5)
        })
        rootLayout.addView(
            quickRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 12)
                bottomMargin = TransferUiUtil.dp(context, 10)
            }
        )

        val backBtn = TextView(context).apply {
            text = "Kembali"
            textSize = 13f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#475569"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#F1F5F9"), 11, context)
            setPadding(TransferUiUtil.dp(context, 16), TransferUiUtil.dp(context, 11), TransferUiUtil.dp(context, 16), TransferUiUtil.dp(context, 11))
        }
        val downloadBtn = TextView(context).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = TransferUiUtil.roundedBg(Color.parseColor("#1B68C8"), 11, context)
            setPadding(TransferUiUtil.dp(context, 16), TransferUiUtil.dp(context, 11), TransferUiUtil.dp(context, 16), TransferUiUtil.dp(context, 11))
        }

        val updateSummary = {
            val totalSize = checkedChapters.sumOf { it.totalBytes }
            val sizeStr = TransferUiUtil.formatSize(totalSize)
            headerTitle.text = "Pilih Chapter (${checkedChapters.size})"
            headerSub.text = "${grouped.size} komik · $sizeStr terpilih"
            if (checkedChapters.isNotEmpty()) {
                downloadBtn.text = "Unduh ${checkedChapters.size} ch · $sizeStr"
                downloadBtn.alpha = 1f
            } else {
                downloadBtn.text = "Pilih chapter"
                downloadBtn.alpha = 0.45f
            }
        }
        updateSummary()

        val listView = ListView(context).apply {
            divider = ColorDrawable(Color.parseColor("#F1F5F9"))
            dividerHeight = TransferUiUtil.dp(context, 1)
        }

        var dragActive = false
        var dragTargetChecked = true
        var dragLastPos = -1
        var dragStartX = 0f
        var dragStartY = 0f
        var pendingPos = -1
        val dragHandler = Handler(Looper.getMainLooper())

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = rows.size
            override fun getItem(position: Int): ChapterRow = rows[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                return when (val row = rows[position]) {
                    is ChapterRow.Header -> {
                        val title = row.mangaTitle
                        val groupItems = grouped[title].orEmpty()
                        val selCount = groupItems.count { it in checkedChapters }
                        val selBytes = groupItems.filter { it in checkedChapters }.sumOf { it.totalBytes }
                        val isExpanded = expandedMap[title] == true
                        val isAll = selCount == groupItems.size && groupItems.isNotEmpty()
                        val isPartial = !isAll && selCount > 0

                        val hdrCard = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = TransferUiUtil.roundedBg(
                                Color.parseColor("#EFF6FF"),
                                12,
                                context,
                                Color.parseColor("#DBEAFE"),
                                1
                            )
                            setPadding(
                                TransferUiUtil.dp(context, 12),
                                TransferUiUtil.dp(context, 10),
                                TransferUiUtil.dp(context, 12),
                                TransferUiUtil.dp(context, 10)
                            )
                        }
                        val accentBar = View(context).apply {
                            val colorHex = when {
                                isAll -> "#2563EB"
                                isPartial -> "#60A5FA"
                                else -> "#CBD5E1"
                            }
                            background = TransferUiUtil.roundedBg(Color.parseColor(colorHex), 99, context)
                        }
                        hdrCard.addView(accentBar, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 4), TransferUiUtil.dp(context, 28)))

                        val info = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(TransferUiUtil.dp(context, 10), 0, TransferUiUtil.dp(context, 8), 0)
                        }
                        info.addView(
                            TextView(context).apply {
                                text = title
                                textSize = 12.8f
                                setTypeface(typeface, Typeface.BOLD)
                                setTextColor(Color.parseColor("#1E3A8A"))
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            }
                        )
                        info.addView(
                            TextView(context).apply {
                                text = "$selCount dari ${groupItems.size} chapter · ${TransferUiUtil.formatSize(selBytes)}"
                                textSize = 11f
                                setTextColor(Color.parseColor("#64748B"))
                            }
                        )
                        hdrCard.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                        val chevPill = TextView(context).apply {
                            text = if (isExpanded) "⌄" else "›"
                            textSize = 14f
                            gravity = Gravity.CENTER
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(Color.parseColor(if (isExpanded) "#1D4ED8" else "#475569"))
                            background = TransferUiUtil.roundedBg(
                                Color.parseColor(if (isExpanded) "#DBEAFE" else "#E2E8F0"),
                                99,
                                context
                            )
                        }
                        hdrCard.addView(chevPill, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 26), TransferUiUtil.dp(context, 26)))

                        val wrapper = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(0, TransferUiUtil.dp(context, if (position == 0) 2 else 10), 0, TransferUiUtil.dp(context, 4))
                            addView(hdrCard)
                        }
                        wrapper.setOnClickListener {
                            expandedMap[title] = !isExpanded
                            rebuildRows()
                            notifyDataSetChanged()
                        }
                        wrapper
                    }
                    is ChapterRow.Item -> {
                        val ch = row.chapter
                        val isChecked = ch in checkedChapters
                        val rowLayout = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setBackgroundColor(if (isChecked) Color.parseColor("#F8FBFF") else Color.TRANSPARENT)
                            setPadding(
                                TransferUiUtil.dp(context, 10),
                                TransferUiUtil.dp(context, 11),
                                TransferUiUtil.dp(context, 10),
                                TransferUiUtil.dp(context, 11)
                            )
                        }
                        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                        textCol.addView(
                            TextView(context).apply {
                                text = ch.name
                                textSize = 13.2f
                                setTypeface(typeface, Typeface.BOLD)
                                setTextColor(Color.parseColor("#0F172A"))
                                maxLines = 2
                                ellipsize = TextUtils.TruncateAt.END
                            }
                        )
                        val fmt = if (ch.files.size == 1 && ch.files.first().relPath.endsWith(".cbz", true)) "CBZ" else "${ch.files.size} file"
                        textCol.addView(
                            TextView(context).apply {
                                text = "${TransferUiUtil.formatSize(ch.totalBytes)} · $fmt"
                                textSize = 11.4f
                                setTextColor(Color.parseColor("#64748B"))
                            }
                        )
                        rowLayout.addView(
                            textCol,
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                rightMargin = TransferUiUtil.dp(context, 10)
                            }
                        )
                        val badge = TransferUiUtil.makeCleanCheckView(context, isChecked, 19)
                        rowLayout.addView(badge, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 19), TransferUiUtil.dp(context, 19)))
                        rowLayout
                    }
                }
            }
        }
        listView.adapter = adapter

        TransferUiUtil.attachDragSelectAutoScroll(
            view = listView,
            isSelectable = { pos -> rows.getOrNull(pos) is ChapterRow.Item },
            isChecked = { pos ->
                val r = rows.getOrNull(pos)
                r is ChapterRow.Item && r.chapter in checkedChapters
            },
            setRangeChecked = { from, to, checked ->
                var changed = false
                for (i in from..to) {
                    val r = rows.getOrNull(i)
                    if (r is ChapterRow.Item) {
                        val was = r.chapter in checkedChapters
                        if (was != checked) {
                            if (checked) checkedChapters.add(r.chapter) else checkedChapters.remove(r.chapter)
                            changed = true
                        }
                    }
                }
                if (changed) {
                    adapter.notifyDataSetChanged()
                    updateSummary()
                }
            },
            onDragFinished = { adapter.notifyDataSetChanged() }
        )

        listView.setOnItemClickListener { _, _, position, _ ->
            when (val row = rows.getOrNull(position)) {
                is ChapterRow.Header -> {
                    val cur = expandedMap[row.mangaTitle] == true
                    expandedMap[row.mangaTitle] = !cur
                    rebuildRows()
                    adapter.notifyDataSetChanged()
                }
                is ChapterRow.Item -> {
                    val ch = row.chapter
                    if (ch in checkedChapters) checkedChapters.remove(ch) else checkedChapters.add(ch)
                    adapter.notifyDataSetChanged()
                    updateSummary()
                }
                null -> Unit
            }
        }

        val listHeight = (context.resources.displayMetrics.heightPixels * 0.48).toInt()
        rootLayout.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight))

        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(backBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = TransferUiUtil.dp(context, 8)
            })
            addView(downloadBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        rootLayout.addView(
            bottomRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 12)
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
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)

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
        TransferUiUtil.applyTransparentWindow(dialog)
    }

    private fun showOtherFilesPicker(context: Context, host: String, docs: List<SharedDoc>) {
        val checkedDocs = docs.toMutableSet()
        var activeFilter = "ALL"

        fun docCategory(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "apk", "apks", "xapk" -> "APK"
                "mp4", "mkv", "avi", "mov", "webm", "3gp" -> "VID"
                "mp3", "m4a", "flac", "wav", "ogg", "aac" -> "MP3"
                "jpg", "jpeg", "png", "webp", "gif", "bmp" -> "IMG"
                else -> "FILE"
            }
        }

        fun docTileColors(cat: String): Pair<String, String> = when (cat) {
            "APK" -> "#EEF2FF" to "#4338CA"
            "VID" -> "#E0F2FE" to "#0369A1"
            "MP3" -> "#FFE4E6" to "#BE123C"
            "IMG" -> "#FEF3C7" to "#B45309"
            else -> "#F1F5F9" to "#475569"
        }

        val rootLayout = TransferUiUtil.makeDialogShell(context, padH = 18, padTop = 18, padBot = 14)

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val header = TextView(context).apply {
            text = "Pilih File (${checkedDocs.size})"
            textSize = 17.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        }
        val toggleAllBtn = TextView(context).apply {
            text = "Batal semua"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1B68C8"))
            setPadding(TransferUiUtil.dp(context, 8), TransferUiUtil.dp(context, 4), 0, TransferUiUtil.dp(context, 4))
        }
        topRow.addView(header, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(toggleAllBtn)
        rootLayout.addView(topRow)

        val filterRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, TransferUiUtil.dp(context, 10), 0, TransferUiUtil.dp(context, 4))
        }
        val filters = listOf("ALL" to "Semua", "APK" to "APK", "VID" to "Video", "MP3" to "Musik", "IMG" to "Gambar")
        val filterViews = mutableListOf<Pair<String, TextView>>()

        fun filteredDocs(): List<SharedDoc> =
            if (activeFilter == "ALL") docs else docs.filter { docCategory(it.name) == activeFilter }

        val listView = ListView(context).apply {
            divider = ColorDrawable(Color.parseColor("#F1F5F9"))
            dividerHeight = TransferUiUtil.dp(context, 1)
        }

        val downloadBtn = TextView(context).apply {
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = TransferUiUtil.roundedBg(Color.parseColor("#0F172A"), 12, context)
            setPadding(0, TransferUiUtil.dp(context, 12), 0, TransferUiUtil.dp(context, 12))
        }
        val cancelBtn = TextView(context).apply {
            text = "Batal"
            textSize = 12.8f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, TransferUiUtil.dp(context, 8), 0, TransferUiUtil.dp(context, 2))
        }

        fun updateSummary() {
            val totalBytes = checkedDocs.sumOf { it.size }
            header.text = "Pilih File (${checkedDocs.size})"
            if (checkedDocs.isNotEmpty()) {
                downloadBtn.text = "Unduh ${checkedDocs.size} file — ${TransferUiUtil.formatSize(totalBytes)}"
                downloadBtn.alpha = 1f
            } else {
                downloadBtn.text = "Pilih minimal 1 file"
                downloadBtn.alpha = 0.45f
            }
            toggleAllBtn.text = if (checkedDocs.size == docs.size) "Batal semua" else "Pilih semua"
        }

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filteredDocs().size
            override fun getItem(position: Int): SharedDoc = filteredDocs()[position]
            override fun getItemId(position: Int): Long = filteredDocs()[position].id.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val doc = filteredDocs()[position]
                val isChecked = doc in checkedDocs
                val cat = docCategory(doc.name)
                val (tileBg, tileFg) = docTileColors(cat)

                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundColor(if (isChecked) Color.parseColor("#F8FBFF") else Color.TRANSPARENT)
                    setPadding(
                        TransferUiUtil.dp(context, 4),
                        TransferUiUtil.dp(context, 10),
                        TransferUiUtil.dp(context, 4),
                        TransferUiUtil.dp(context, 10)
                    )
                }
                val tile = TextView(context).apply {
                    text = cat
                    textSize = 10f
                    gravity = Gravity.CENTER
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor(tileFg))
                    background = TransferUiUtil.roundedBg(Color.parseColor(tileBg), 10, context)
                }
                row.addView(tile, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 36), TransferUiUtil.dp(context, 36)))

                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(TransferUiUtil.dp(context, 10), 0, TransferUiUtil.dp(context, 8), 0)
                }
                textCol.addView(
                    TextView(context).apply {
                        text = doc.name
                        textSize = 13f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.parseColor("#0F172A"))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                )
                textCol.addView(
                    TextView(context).apply {
                        text = "${TransferUiUtil.formatSize(doc.size)} · $cat"
                        textSize = 11.2f
                        setTextColor(Color.parseColor("#64748B"))
                    }
                )
                row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                val badge = TransferUiUtil.makeCleanCheckView(context, isChecked, 19)
                row.addView(badge, LinearLayout.LayoutParams(TransferUiUtil.dp(context, 19), TransferUiUtil.dp(context, 19)))

                row.setOnClickListener {
                    if (doc in checkedDocs) checkedDocs.remove(doc) else checkedDocs.add(doc)
                    notifyDataSetChanged()
                    updateSummary()
                }
                return row
            }
        }

        fun updateFilterTabs() {
            for ((code, tv) in filterViews) {
                val selected = code == activeFilter
                tv.setTextColor(Color.parseColor(if (selected) "#0F172A" else "#64748B"))
                tv.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                tv.background = if (selected) {
                    TransferUiUtil.roundedBg(Color.parseColor("#EEF2F6"), 8, context)
                } else {
                    null
                }
            }
        }

        for ((code, label) in filters) {
            val tv = TextView(context).apply {
                text = label
                textSize = 11.8f
                setPadding(TransferUiUtil.dp(context, 9), TransferUiUtil.dp(context, 5), TransferUiUtil.dp(context, 9), TransferUiUtil.dp(context, 5))
                setOnClickListener {
                    activeFilter = code
                    updateFilterTabs()
                    adapter.notifyDataSetChanged()
                }
            }
            filterViews.add(code to tv)
            filterRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = TransferUiUtil.dp(context, 4)
            })
        }
        val filterScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(filterRow)
        }
        rootLayout.addView(filterScroll)
        rootLayout.addView(
            View(context).apply { setBackgroundColor(Color.parseColor("#E2E8F0")) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TransferUiUtil.dp(context, 1))
        )

        listView.adapter = adapter
        updateFilterTabs()
        updateSummary()

        TransferUiUtil.attachDragSelectAutoScroll(
            view = listView,
            isSelectable = { pos -> pos in filteredDocs().indices },
            isChecked = { pos -> filteredDocs().getOrNull(pos) in checkedDocs },
            setRangeChecked = { from, to, checked ->
                val list = filteredDocs()
                var changed = false
                for (i in from..to) {
                    val d = list.getOrNull(i) ?: continue
                    val was = d in checkedDocs
                    if (was != checked) {
                        if (checked) checkedDocs.add(d) else checkedDocs.remove(d)
                        changed = true
                    }
                }
                if (changed) {
                    adapter.notifyDataSetChanged()
                    updateSummary()
                }
            },
            onDragFinished = { updateSummary() }
        )

        val listHeight = (context.resources.displayMetrics.heightPixels * 0.44).toInt()
        rootLayout.addView(
            listView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight).apply {
                topMargin = TransferUiUtil.dp(context, 4)
                bottomMargin = TransferUiUtil.dp(context, 10)
            }
        )
        rootLayout.addView(downloadBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rootLayout.addView(cancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        toggleAllBtn.setOnClickListener {
            if (checkedDocs.size == docs.size) checkedDocs.clear() else checkedDocs.addAll(docs)
            adapter.notifyDataSetChanged()
            updateSummary()
        }

        val dialog = AlertDialog.Builder(context)
            .setView(rootLayout)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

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
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)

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
            text = "Mengunduh File (${docs.size} file)"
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

        val scrollView = ScrollView(context)
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val fileUiMap = HashMap<Int, ChapterDownloadCardUi>()

        for ((idx, doc) in docs.withIndex()) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = TransferUiUtil.roundedBg(TransferUiUtil.cardBg, 8, context, TransferUiUtil.dividerColor, 1)
                setPadding(
                    TransferUiUtil.dp(context, 12),
                    TransferUiUtil.dp(context, 8),
                    TransferUiUtil.dp(context, 12),
                    TransferUiUtil.dp(context, 8)
                )
            }
            val fileTitle = TextView(context).apply {
                text = "${idx + 1}. ${doc.name}"
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(TransferUiUtil.titleColor)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val fileBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = 0
            }
            val sizeLabel = if (doc.size > 0L) TransferUiUtil.formatSize(doc.size) else "ukuran tidak diketahui"
            val fileStatus = TextView(context).apply {
                text = "Menunggu • $sizeLabel"
                textSize = 11f
                setTextColor(TransferUiUtil.subtitleColor)
            }
            card.addView(fileTitle)
            card.addView(
                fileBar,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TransferUiUtil.dp(context, 6)).apply {
                    topMargin = TransferUiUtil.dp(context, 4)
                    bottomMargin = TransferUiUtil.dp(context, 3)
                }
            )
            card.addView(fileStatus)
            listContainer.addView(
                card,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = TransferUiUtil.dp(context, 6)
                }
            )
            fileUiMap[idx] = ChapterDownloadCardUi(fileBar, fileStatus)
        }

        scrollView.addView(listContainer)
        root.addView(
            scrollView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TransferUiUtil.dp(context, 320))
        )

        val dialog = AlertDialog.Builder(context)
            .setView(root)
            .setCancelable(false)
            .setNegativeButton("Batal") { _, _ -> cancelled.set(true) }
            .create()
        dialog.showWithVisibleButtons()

        Thread {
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

            fun postOverall(doneCount: Int) {
                val pct = if (totalBytes > 0L) ((transferredBytes.coerceAtMost(totalBytes) * 100L) / totalBytes).toInt() else 0
                val barVal = if (totalBytes > 0L) ((transferredBytes.coerceAtMost(totalBytes) * 1000L) / totalBytes).toInt() else 0
                val sizeStr = if (totalBytes > 0L) {
                    "${TransferUiUtil.formatSize(transferredBytes.coerceAtMost(totalBytes))} / ${TransferUiUtil.formatSize(totalBytes)}"
                } else {
                    TransferUiUtil.formatSize(transferredBytes)
                }
                val speedStr = if (smoothedSpeed > 0.0) {
                    val etaText = if (totalBytes > 0L) {
                        val remBytes = (totalBytes - transferredBytes).coerceAtLeast(0L)
                        val etaSec = (remBytes / smoothedSpeed).toLong()
                        TransferUiUtil.formatEta(etaSec)
                    } else {
                        "-"
                    }
                    "${TransferUiUtil.formatSpeed(smoothedSpeed)} • Sisa: $etaText"
                } else {
                    "Kecepatan: menghitung..."
                }
                main.post {
                    if (!dialog.isShowing) return@post
                    titleTv.text = "Mengunduh File ($doneCount / ${docs.size})"
                    overallBar.isIndeterminate = totalBytes <= 0L
                    if (totalBytes > 0L) overallBar.progress = barVal
                    overallSizeTv.text = sizeStr
                    overallPctTv.text = if (totalBytes > 0L) "$pct%" else ""
                    overallSpeedTv.text = speedStr
                }
            }

            for ((idx, doc) in docs.withIndex()) {
                if (cancelled.get()) {
                    main.post {
                        val ui = fileUiMap[idx] ?: return@post
                        ui.statusLabel.text = "Dibatalkan"
                        ui.statusLabel.setTextColor(TransferUiUtil.mutedGray)
                    }
                    continue
                }
                val expectedBytes = if (doc.size > 0L) doc.size else 0L
                val fileStartBytes = transferredBytes
                val totalLabel = if (expectedBytes > 0L) TransferUiUtil.formatSize(expectedBytes) else "?"

                main.post {
                    val ui = fileUiMap[idx] ?: return@post
                    ui.progressBar.isIndeterminate = expectedBytes <= 0L
                    ui.statusLabel.text = "Menghubungkan..."
                    ui.statusLabel.setTextColor(TransferUiUtil.accentBlue)
                }
                postOverall(ok + fail)

                try {
                    val conn = (URL("http://$host/file?id=${doc.id}").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 60_000
                        requestMethod = "GET"
                    }
                    if (conn.responseCode != 200) {
                        val errMsg = "HTTP ${conn.responseCode}"
                        lastErr = errMsg
                        fail++
                        conn.disconnect()
                        main.post {
                            val ui = fileUiMap[idx] ?: return@post
                            ui.progressBar.isIndeterminate = false
                            ui.statusLabel.text = "✗ Gagal • $errMsg"
                            ui.statusLabel.setTextColor(Color.parseColor("#DC2626"))
                        }
                        postOverall(ok + fail)
                        continue
                    }

                    val safeName = TransferUiUtil.sanitizeFileName(doc.name)
                    var fileBytes = 0L
                    conn.inputStream.use { input ->
                        saveToPublicDownloads(context, safeName, input, buffer, cancelled) { chunk ->
                            fileBytes += chunk
                            transferredBytes += chunk
                            val now = System.currentTimeMillis()
                            if (now - lastUiMs >= 250L) {
                                val dt = (now - prevSampleMs) / 1000.0
                                if (dt >= 0.35) {
                                    val inst = (transferredBytes - prevSampleBytes) / dt
                                    smoothedSpeed = if (smoothedSpeed <= 0.0) inst else (smoothedSpeed * 0.65 + inst * 0.35)
                                    prevSampleBytes = transferredBytes
                                    prevSampleMs = now
                                }
                                lastUiMs = now
                                val fPct = if (expectedBytes > 0L) ((fileBytes.coerceAtMost(expectedBytes) * 100L) / expectedBytes).toInt() else 0
                                val fBar = if (expectedBytes > 0L) ((fileBytes.coerceAtMost(expectedBytes) * 1000L) / expectedBytes).toInt() else 0
                                val fText = if (expectedBytes > 0L) {
                                    "Mengunduh... ${TransferUiUtil.formatSize(fileBytes.coerceAtMost(expectedBytes))} / $totalLabel ($fPct%)"
                                } else {
                                    "Mengunduh... ${TransferUiUtil.formatSize(fileBytes)}"
                                }
                                main.post {
                                    val ui = fileUiMap[idx] ?: return@post
                                    ui.progressBar.isIndeterminate = expectedBytes <= 0L
                                    if (expectedBytes > 0L) ui.progressBar.progress = fBar
                                    ui.statusLabel.text = fText
                                    ui.statusLabel.setTextColor(TransferUiUtil.accentBlue)
                                }
                                postOverall(ok + fail)
                            }
                        }
                    }
                    conn.disconnect()
                    if (!cancelled.get()) {
                        if (expectedBytes > 0L && fileBytes < expectedBytes) {
                            transferredBytes = fileStartBytes + expectedBytes
                        }
                        ok++
                        val doneSize = TransferUiUtil.formatSize(if (fileBytes > 0L) fileBytes else expectedBytes)
                        main.post {
                            val ui = fileUiMap[idx] ?: return@post
                            ui.progressBar.isIndeterminate = false
                            ui.progressBar.progress = 1000
                            ui.statusLabel.text = "✓ Selesai • $doneSize"
                            ui.statusLabel.setTextColor(Color.parseColor("#16A34A"))
                        }
                    } else {
                        main.post {
                            val ui = fileUiMap[idx] ?: return@post
                            ui.progressBar.isIndeterminate = false
                            ui.statusLabel.text = "Dibatalkan"
                            ui.statusLabel.setTextColor(TransferUiUtil.mutedGray)
                        }
                    }
                    postOverall(ok + fail)
                } catch (e: Exception) {
                    val errMsg = e.message ?: e.javaClass.simpleName
                    lastErr = errMsg
                    fail++
                    main.post {
                        val ui = fileUiMap[idx] ?: return@post
                        ui.progressBar.isIndeterminate = false
                        ui.statusLabel.text = "✗ Gagal • $errMsg"
                        ui.statusLabel.setTextColor(Color.parseColor("#DC2626"))
                    }
                    postOverall(ok + fail)
                }
            }

            main.post {
                if (dialog.isShowing) dialog.dismiss()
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
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)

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

    private enum class SenderTab(val label: String) {
        APK("APK"),
        VIDEO("Video"),
        MUSIC("Musik"),
        IMAGE("Gambar"),
        INTERNAL("Internal"),
        SDCARD("SD Card")
    }

    private enum class ApkFilter(val label: String) {
        ALL("Semua"),
        INSTALLED("Terpasang"),
        FILE("File APK")
    }

    private data class SenderEntry(
        val key: String,
        val name: String,
        val subtitle: String,
        val size: Long,
        val uri: Uri?,
        val file: File?,
        val isFolder: Boolean = false,
        val packageName: String? = null,
        val apkPath: String? = null,
        val isApkFile: Boolean = false,
        val mediaId: Long = -1L,
        val albumId: Long = -1L,
        val durationMs: Long = 0L,
        val mediaType: String = "other",
        val exportName: String = name
    )

    private fun detectSdCardRoot(context: Context): File? {
        return try {
            val dirs = context.getExternalFilesDirs(null)
            for (d in dirs) {
                if (d == null) continue
                val path = d.absolutePath
                val marker = "/Android/data/"
                val idx = path.indexOf(marker)
                if (idx > 0) {
                    val rootPath = path.substring(0, idx)
                    val rootFile = File(rootPath)
                    if (rootFile.absolutePath != Environment.getExternalStorageDirectory().absolutePath && rootFile.exists()) {
                        return rootFile
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun formatDurationMs(ms: Long): String {
        if (ms <= 0L) return ""
        val totalSec = ms / 1000L
        val m = totalSec / 60L
        val s = totalSec % 60L
        val h = m / 60L
        return if (h > 0) String.format("%d:%02d:%02d", h, m % 60L, s) else String.format("%d:%02d", m, s)
    }

    private fun formatSizeShort(bytes: Long): String {
        if (bytes < 0L) return "-"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format("%.2f GB", bytes / gb)
            bytes >= mb -> String.format("%.1f MB", bytes / mb)
            bytes >= kb -> String.format("%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    private fun makeSquareCheckCorner(context: Context, checked: Boolean, sizeDp: Int = 19): View {
        val sz = TransferUiUtil.dp(context, sizeDp)
        return TransferUiUtil.makeCleanCheckView(context, checked, sizeDp).apply {
            layoutParams = FrameLayout.LayoutParams(sz, sz, Gravity.TOP or Gravity.END).apply {
                topMargin = TransferUiUtil.dp(context, 6)
                marginEnd = TransferUiUtil.dp(context, 6)
            }
        }
    }

    private fun showBuiltInFileSender(
        context: Context,
        onPickOtherFiles: () -> Unit
    ) {
        val sdRoot = detectSdCardRoot(context)
        val internalRoot = Environment.getExternalStorageDirectory()
        val selected = LinkedHashMap<String, SharedDoc>()
        var currentTab = SenderTab.APK
        var apkFilter = ApkFilter.ALL
        var showSystemApps = false
        var currentDir: File = internalRoot
        var currentItems: List<SenderEntry> = emptyList()
        var filteredItems: List<SenderEntry> = emptyList()
        var searchQuery = ""
        val loadExecutor = Executors.newSingleThreadExecutor()
        val thumbExecutor = Executors.newFixedThreadPool(2)
        val thumbCache = LruCache<String, Bitmap>(72)
        val iconCache = LruCache<String, Drawable>(120)
        val mainHandler = Handler(Looper.getMainLooper())
        val isClosed = AtomicBoolean(false)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TransferUiUtil.surfaceBg)
            setPadding(
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 10)
            )
        }

        // Title bar
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, TransferUiUtil.dp(context, 8))
        }
        val titleTv = TextView(context).apply {
            text = "Kirim File"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sysPickerBtn = TextView(context).apply {
            text = "File Sistem"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.accentBlue)
            background = TransferUiUtil.roundedBg(TransferUiUtil.badgeBg, 14, context)
            setPadding(
                TransferUiUtil.dp(context, 10),
                TransferUiUtil.dp(context, 6),
                TransferUiUtil.dp(context, 10),
                TransferUiUtil.dp(context, 6)
            )
        }
        titleRow.addView(titleTv)
        titleRow.addView(sysPickerBtn)
        root.addView(titleRow)

        // Category tab chips
        val tabScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = TransferUiUtil.dp(context, 8) }
        }
        val tabContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabScroll.addView(tabContainer)
        root.addView(tabScroll)

        // Search box
        val searchBox = EditText(context).apply {
            hint = "Cari nama file atau aplikasi..."
            textSize = 13f
            setSingleLine(true)
            setTextColor(TransferUiUtil.titleColor)
            setHintTextColor(TransferUiUtil.subtitleColor)
            background = TransferUiUtil.roundedBg(TransferUiUtil.cardBg, 10, context, TransferUiUtil.dividerColor, 1)
            setPadding(
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 8),
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 8)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = TransferUiUtil.dp(context, 6) }
        }
        root.addView(searchBox)

        // Dynamic sub-bar (APK filter pills + System toggle OR folder path + Back/Select All)
        val subBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, TransferUiUtil.dp(context, 6))
        }
        root.addView(subBar)

        // Content area (GridView for APK/Video/Music/Image, ListView for Internal/SD Card)
        val contentFrame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                TransferUiUtil.dp(context, 380)
            )
        }
        val gridView = GridView(context).apply {
            numColumns = 4
            horizontalSpacing = TransferUiUtil.dp(context, 7)
            verticalSpacing = TransferUiUtil.dp(context, 7)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            isFastScrollEnabled = true
            clipToPadding = false
            setPadding(0, 0, 0, TransferUiUtil.dp(context, 4))
        }
        val listView = ListView(context).apply {
            divider = null
            dividerHeight = TransferUiUtil.dp(context, 4)
            isFastScrollEnabled = true
            visibility = View.GONE
        }
        val emptyTv = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(TransferUiUtil.subtitleColor)
            visibility = View.GONE
            setPadding(TransferUiUtil.dp(context, 16), 0, TransferUiUtil.dp(context, 16), 0)
        }
        val loadingPb = ProgressBar(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        contentFrame.addView(gridView)
        contentFrame.addView(listView)
        contentFrame.addView(emptyTv)
        contentFrame.addView(loadingPb)
        root.addView(contentFrame)

        // Bottom selection summary bar
        val bottomBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = TransferUiUtil.roundedBg(TransferUiUtil.cardBg, 12, context, TransferUiUtil.dividerColor, 1)
            setPadding(
                TransferUiUtil.dp(context, 12),
                TransferUiUtil.dp(context, 8),
                TransferUiUtil.dp(context, 10),
                TransferUiUtil.dp(context, 8)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = TransferUiUtil.dp(context, 8) }
        }
        val summaryTv = TextView(context).apply {
            text = "0 file dipilih"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(TransferUiUtil.titleColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearBtn = TextView(context).apply {
            text = "Reset"
            textSize = 12f
            setTextColor(TransferUiUtil.mutedGray)
            setPadding(
                TransferUiUtil.dp(context, 10),
                TransferUiUtil.dp(context, 6),
                TransferUiUtil.dp(context, 10),
                TransferUiUtil.dp(context, 6)
            )
            visibility = View.GONE
        }
        val sendBtn = Button(context).apply {
            text = "Kirim"
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = TransferUiUtil.roundedBg(TransferUiUtil.accentBlue, 10, context)
            setPadding(
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 6),
                TransferUiUtil.dp(context, 16),
                TransferUiUtil.dp(context, 6)
            )
            isEnabled = false
            alpha = 0.5f
        }
        bottomBar.addView(summaryTv)
        bottomBar.addView(clearBtn)
        bottomBar.addView(sendBtn)
        root.addView(bottomBar)

        fun updateSummary() {
            val count = selected.size
            val totalBytes = selected.values.sumOf { if (it.size > 0L) it.size else 0L }
            summaryTv.text = if (count == 0) "0 file dipilih" else "$count file · ${formatSizeShort(totalBytes)}"
            clearBtn.visibility = if (count > 0) View.VISIBLE else View.GONE
            sendBtn.text = if (count > 0) "Kirim ($count)" else "Kirim"
            sendBtn.isEnabled = count > 0
            sendBtn.alpha = if (count > 0) 1f else 0.5f
        }

        val tabViews = LinkedHashMap<SenderTab, TextView>()
        val allTabs = mutableListOf(
            SenderTab.APK,
            SenderTab.VIDEO,
            SenderTab.MUSIC,
            SenderTab.IMAGE,
            SenderTab.INTERNAL
        ).apply {
            if (sdRoot != null) add(SenderTab.SDCARD)
        }

        fun updateTabStyles() {
            tabViews.forEach { (tab, tv) ->
                val active = tab == currentTab
                tv.setTextColor(if (active) Color.WHITE else TransferUiUtil.titleColor)
                tv.background = TransferUiUtil.roundedBg(
                    color = if (active) TransferUiUtil.accentBlue else TransferUiUtil.cardBg,
                    radiusDp = 16,
                    context = context,
                    strokeColor = if (active) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                    strokeWidthDp = 1
                )
            }
        }

        fun badgeColorFor(entry: SenderEntry): Int {
            return when {
                entry.isFolder -> Color.parseColor("#F59E0B")
                entry.mediaType == "apk" || entry.name.endsWith(".apk", true) -> {
                    if (entry.isApkFile) Color.parseColor("#EA580C") else Color.parseColor("#16A34A")
                }
                entry.mediaType == "video" -> Color.parseColor("#DC2626")
                entry.mediaType == "music" -> Color.parseColor("#9333EA")
                entry.mediaType == "image" -> Color.parseColor("#0284C7")
                else -> Color.parseColor("#475569")
            }
        }

        fun badgeLabelFor(entry: SenderEntry): String {
            return when {
                entry.isFolder -> "DIR"
                entry.mediaType == "apk" || entry.name.endsWith(".apk", true) -> "APK"
                entry.mediaType == "video" -> "VID"
                entry.mediaType == "music" -> "MP3"
                entry.mediaType == "image" -> "IMG"
                else -> {
                    val ext = entry.name.substringAfterLast('.', "").uppercase()
                    if (ext.isNotEmpty() && ext.length <= 4) ext else "FILE"
                }
            }
        }

        fun loadApkDrawableAsync(entry: SenderEntry, iconView: ImageView, fallbackView: View) {
            val cacheKey = if (entry.isApkFile) "file:${entry.apkPath}" else "pkg:${entry.packageName}"
            val cached = iconCache.get(cacheKey)
            if (cached != null) {
                iconView.setImageDrawable(cached)
                iconView.visibility = View.VISIBLE
                fallbackView.visibility = View.GONE
                return
            }
            thumbExecutor.execute {
                if (isClosed.get()) return@execute
                try {
                    val pm = context.packageManager
                    val d: Drawable? = if (entry.isApkFile && entry.apkPath != null) {
                        val pi = pm.getPackageArchiveInfo(entry.apkPath, 0)
                        val ai = pi?.applicationInfo
                        if (ai != null) {
                            ai.sourceDir = entry.apkPath
                            ai.publicSourceDir = entry.apkPath
                            pm.getApplicationIcon(ai)
                        } else null
                    } else if (entry.packageName != null) {
                        pm.getApplicationIcon(entry.packageName)
                    } else null
                    if (d != null) {
                        iconCache.put(cacheKey, d)
                        mainHandler.post {
                            if (!isClosed.get() && iconView.tag == entry.key) {
                                iconView.setImageDrawable(d)
                                iconView.visibility = View.VISIBLE
                                fallbackView.visibility = View.GONE
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }

        fun loadMediaThumbAsync(entry: SenderEntry, thumbView: ImageView, fallbackView: View) {
            val cached = thumbCache.get(entry.key)
            if (cached != null) {
                thumbView.setImageBitmap(cached)
                thumbView.visibility = View.VISIBLE
                fallbackView.visibility = View.GONE
                return
            }
            thumbExecutor.execute {
                if (isClosed.get()) return@execute
                try {
                    val bmp: Bitmap? = when (entry.mediaType) {
                        "video" -> {
                            @Suppress("DEPRECATION")
                            MediaStore.Video.Thumbnails.getThumbnail(
                                context.contentResolver,
                                entry.mediaId,
                                MediaStore.Video.Thumbnails.MINI_KIND,
                                null
                            )
                        }
                        "image" -> {
                            @Suppress("DEPRECATION")
                            MediaStore.Images.Thumbnails.getThumbnail(
                                context.contentResolver,
                                entry.mediaId,
                                MediaStore.Images.Thumbnails.MINI_KIND,
                                null
                            )
                        }
                        "music" -> {
                            if (entry.albumId > 0L) {
                                val artUri = ContentUris.withAppendedId(
                                    Uri.parse("content://media/external/audio/albumart"),
                                    entry.albumId
                                )
                                context.contentResolver.openInputStream(artUri)?.use { input ->
                                    BitmapFactory.decodeStream(input)
                                }
                            } else null
                        }
                        else -> null
                    }
                    if (bmp != null) {
                        thumbCache.put(entry.key, bmp)
                        mainHandler.post {
                            if (!isClosed.get() && thumbView.tag == entry.key) {
                                thumbView.setImageBitmap(bmp)
                                thumbView.visibility = View.VISIBLE
                                fallbackView.visibility = View.GONE
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }

        // Grid adapter for APK (4 cols) & Video / Music / Image (3 cols)
        val gridAdapter = object : BaseAdapter() {
            override fun getCount(): Int = filteredItems.size
            override fun getItem(position: Int): SenderEntry = filteredItems[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val entry = filteredItems[position]
                val checked = selected.containsKey(entry.key)

                if (currentTab == SenderTab.APK) {
                    val cardFrame = FrameLayout(context).apply {
                        background = TransferUiUtil.roundedBg(
                            color = if (checked) Color.parseColor("#F0F7FF") else TransferUiUtil.cardBg,
                            radiusDp = 11,
                            context = context,
                            strokeColor = if (checked) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                            strokeWidthDp = if (checked) 2 else 1
                        )
                    }
                    val col = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(
                            TransferUiUtil.dp(context, 4),
                            TransferUiUtil.dp(context, 8),
                            TransferUiUtil.dp(context, 4),
                            TransferUiUtil.dp(context, 6)
                        )
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    }
                    val iconHolder = FrameLayout(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            TransferUiUtil.dp(context, 48),
                            TransferUiUtil.dp(context, 52)
                        ).apply { bottomMargin = TransferUiUtil.dp(context, 4) }
                    }
                    val fallback = TextView(context).apply {
                        text = "APK"
                        textSize = 11f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        gravity = Gravity.CENTER
                        background = TransferUiUtil.roundedBg(badgeColorFor(entry), 12, context)
                        layoutParams = FrameLayout.LayoutParams(
                            TransferUiUtil.dp(context, 46),
                            TransferUiUtil.dp(context, 46),
                            Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        )
                    }
                    val iv = ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        tag = entry.key
                        visibility = View.GONE
                        layoutParams = FrameLayout.LayoutParams(
                            TransferUiUtil.dp(context, 46),
                            TransferUiUtil.dp(context, 46),
                            Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        )
                    }
                    val typeTag = TextView(context).apply {
                        text = if (entry.isApkFile) "FILE" else "APP"
                        textSize = 8f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        background = TransferUiUtil.roundedBg(
                            Color.parseColor(if (entry.isApkFile) "#EA580C" else "#16A34A"),
                            6,
                            context
                        )
                        setPadding(
                            TransferUiUtil.dp(context, 5),
                            TransferUiUtil.dp(context, 1),
                            TransferUiUtil.dp(context, 5),
                            TransferUiUtil.dp(context, 1)
                        )
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        )
                    }
                    iconHolder.addView(fallback)
                    iconHolder.addView(iv)
                    iconHolder.addView(typeTag)
                    loadApkDrawableAsync(entry, iv, fallback)

                    val nameTv = TextView(context).apply {
                        text = entry.name
                        textSize = 10.5f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(TransferUiUtil.titleColor)
                        gravity = Gravity.CENTER
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    }
                    val sizeTv = TextView(context).apply {
                        text = formatSizeShort(entry.size)
                        textSize = 9.5f
                        setTextColor(TransferUiUtil.subtitleColor)
                        gravity = Gravity.CENTER
                        maxLines = 1
                    }
                    col.addView(iconHolder)
                    col.addView(nameTv)
                    col.addView(sizeTv)
                    cardFrame.addView(col)
                    cardFrame.addView(makeSquareCheckCorner(context, checked, 18))
                    return cardFrame
                } else {
                    // 3-column media card (Video / Music / Image)
                    val card = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        background = TransferUiUtil.roundedBg(
                            color = if (checked) Color.parseColor("#F0F7FF") else TransferUiUtil.cardBg,
                            radiusDp = 10,
                            context = context,
                            strokeColor = if (checked) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                            strokeWidthDp = if (checked) 2 else 1
                        )
                    }
                    val thumbHeight = TransferUiUtil.dp(context, 96)
                    val thumbBox = FrameLayout(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            thumbHeight
                        )
                    }
                    val fallback = TextView(context).apply {
                        text = when (entry.mediaType) {
                            "video" -> "▶"
                            "music" -> "♪"
                            else -> "IMG"
                        }
                        textSize = if (entry.mediaType == "image") 14f else 28f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        gravity = Gravity.CENTER
                        background = TransferUiUtil.roundedBg(badgeColorFor(entry), 8, context)
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                    val iv = ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        tag = entry.key
                        visibility = View.GONE
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                    thumbBox.addView(fallback)
                    thumbBox.addView(iv)
                    thumbBox.addView(makeSquareCheckCorner(context, checked, 20))

                    val durStr = formatDurationMs(entry.durationMs)
                    if (durStr.isNotEmpty()) {
                        val durBadge = TextView(context).apply {
                            text = durStr
                            textSize = 9.5f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(Color.WHITE)
                            background = TransferUiUtil.roundedBg(Color.argb(185, 0, 0, 0), 5, context)
                            setPadding(
                                TransferUiUtil.dp(context, 5),
                                TransferUiUtil.dp(context, 2),
                                TransferUiUtil.dp(context, 5),
                                TransferUiUtil.dp(context, 2)
                            )
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                Gravity.BOTTOM or Gravity.START
                            ).apply {
                                bottomMargin = TransferUiUtil.dp(context, 5)
                                marginStart = TransferUiUtil.dp(context, 5)
                            }
                        }
                        thumbBox.addView(durBadge)
                    }
                    loadMediaThumbAsync(entry, iv, fallback)

                    val metaCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(
                            TransferUiUtil.dp(context, 6),
                            TransferUiUtil.dp(context, 5),
                            TransferUiUtil.dp(context, 6),
                            TransferUiUtil.dp(context, 6)
                        )
                    }
                    val nameTv = TextView(context).apply {
                        text = entry.name
                        textSize = 10.5f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(TransferUiUtil.titleColor)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.MIDDLE
                    }
                    val sizeTv = TextView(context).apply {
                        text = formatSizeShort(entry.size)
                        textSize = 9.5f
                        setTextColor(TransferUiUtil.subtitleColor)
                        maxLines = 1
                    }
                    metaCol.addView(nameTv)
                    metaCol.addView(sizeTv)
                    card.addView(thumbBox)
                    card.addView(metaCol)
                    return card
                }
            }
        }
        gridView.adapter = gridAdapter

        // List adapter for Internal & SD Card folder browsing
        val listAdapter = object : BaseAdapter() {
            override fun getCount(): Int = filteredItems.size
            override fun getItem(position: Int): SenderEntry = filteredItems[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val entry = filteredItems[position]
                val checked = selected.containsKey(entry.key)
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = TransferUiUtil.roundedBg(
                        color = if (checked) Color.parseColor("#F0F7FF") else TransferUiUtil.cardBg,
                        radiusDp = 10,
                        context = context,
                        strokeColor = if (checked) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                        strokeWidthDp = 1
                    )
                    setPadding(
                        TransferUiUtil.dp(context, 10),
                        TransferUiUtil.dp(context, 8),
                        TransferUiUtil.dp(context, 10),
                        TransferUiUtil.dp(context, 8)
                    )
                }
                val iconFrame = FrameLayout(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        TransferUiUtil.dp(context, 40),
                        TransferUiUtil.dp(context, 40)
                    ).apply { marginEnd = TransferUiUtil.dp(context, 10) }
                }
                val fallback = TextView(context).apply {
                    text = badgeLabelFor(entry)
                    textSize = 10f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = TransferUiUtil.roundedBg(badgeColorFor(entry), 8, context)
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                val iv = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    tag = entry.key
                    visibility = View.GONE
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                iconFrame.addView(fallback)
                iconFrame.addView(iv)
                row.addView(iconFrame)

                if (entry.isApkFile && entry.apkPath != null) {
                    loadApkDrawableAsync(entry, iv, fallback)
                }

                val infoCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val nameTv = TextView(context).apply {
                    text = entry.name
                    textSize = 13f
                    setTypeface(typeface, if (entry.isFolder) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(TransferUiUtil.titleColor)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                }
                val subTv = TextView(context).apply {
                    text = entry.subtitle
                    textSize = 11f
                    setTextColor(TransferUiUtil.subtitleColor)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                infoCol.addView(nameTv)
                infoCol.addView(subTv)
                row.addView(infoCol)

                if (!entry.isFolder) {
                    val badge = TransferUiUtil.makeCleanCheckView(context, checked, 19).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            TransferUiUtil.dp(context, 19),
                            TransferUiUtil.dp(context, 19)
                        ).apply { marginStart = TransferUiUtil.dp(context, 8) }
                    }
                    row.addView(badge)
                } else {
                    val arrow = TextView(context).apply {
                        text = "›"
                        textSize = 20f
                        setTextColor(TransferUiUtil.mutedGray)
                        setPadding(TransferUiUtil.dp(context, 8), 0, TransferUiUtil.dp(context, 4), 0)
                    }
                    row.addView(arrow)
                }
                return row
            }
        }
        listView.adapter = listAdapter

        fun isGridTab(tab: SenderTab): Boolean {
            return tab == SenderTab.APK || tab == SenderTab.VIDEO || tab == SenderTab.MUSIC || tab == SenderTab.IMAGE
        }

        fun applyFilter() {
            val q = searchQuery.trim().lowercase()
            filteredItems = if (q.isEmpty()) {
                currentItems
            } else {
                currentItems.filter {
                    it.name.lowercase().contains(q) || it.subtitle.lowercase().contains(q)
                }
            }
            loadingPb.visibility = View.GONE
            if (isGridTab(currentTab)) {
                gridView.numColumns = if (currentTab == SenderTab.APK) 4 else 3
                gridView.visibility = View.VISIBLE
                listView.visibility = View.GONE
                gridAdapter.notifyDataSetChanged()
            } else {
                gridView.visibility = View.GONE
                listView.visibility = View.VISIBLE
                listAdapter.notifyDataSetChanged()
            }

            if (filteredItems.isEmpty()) {
                emptyTv.visibility = View.VISIBLE
                emptyTv.text = when {
                    q.isNotEmpty() -> "Tidak ada hasil untuk \"$searchQuery\"."
                    currentTab == SenderTab.INTERNAL || currentTab == SenderTab.SDCARD ->
                        "Folder kosong atau akses dibatasi Android.\nGunakan tombol File Sistem di kanan atas bila perlu."
                    currentTab == SenderTab.APK && apkFilter == ApkFilter.FILE ->
                        "Tidak ada file .apk mentah ditemukan di folder."
                    else -> "Tidak ada file ditemukan di kategori ini."
                }
            } else {
                emptyTv.visibility = View.GONE
            }
        }

        fun scanRawApkFiles(): List<SenderEntry> {
            val seenPaths = HashSet<String>()
            val out = mutableListOf<SenderEntry>()

            fun addApkFile(f: File) {
                if (!f.exists() || !f.isFile || !f.canRead()) return
                if (!f.name.endsWith(".apk", ignoreCase = true)) return
                val abs = f.absolutePath
                if (!seenPaths.add(abs)) return
                val folderName = f.parentFile?.name ?: "Storage"
                out.add(
                    SenderEntry(
                        key = "apkfile:$abs",
                        name = f.name,
                        subtitle = "$folderName · ${formatSizeShort(f.length())}",
                        size = f.length(),
                        uri = Uri.fromFile(f),
                        file = f,
                        apkPath = abs,
                        isApkFile = true,
                        mediaType = "apk",
                        exportName = f.name
                    )
                )
            }

            fun walkShallow(dir: File?, maxDepth: Int, depth: Int = 0) {
                if (dir == null || !dir.exists() || !dir.isDirectory || depth > maxDepth) return
                val list = try { dir.listFiles() } catch (_: Exception) { null } ?: return
                for (f in list) {
                    if (f.name.startsWith(".")) continue
                    if (f.isFile) {
                        addApkFile(f)
                    } else if (f.isDirectory && f.name != "Android" && depth < maxDepth) {
                        walkShallow(f, maxDepth, depth + 1)
                    }
                }
            }

            try {
                val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                walkShallow(dl, 2)
                walkShallow(internalRoot, 1)
                if (sdRoot != null) walkShallow(sdRoot, 2)
            } catch (_: Exception) {
            }

            return out.sortedBy { it.name.lowercase() }
        }

        fun loadApks(): List<SenderEntry> {
            val result = mutableListOf<SenderEntry>()
            if (apkFilter == ApkFilter.ALL || apkFilter == ApkFilter.INSTALLED) {
                val pm = context.packageManager
                val apps = pm.getInstalledApplications(0)
                val installed = mutableListOf<SenderEntry>()
                for (app in apps) {
                    val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    if (!showSystemApps && isSystem) continue
                    val apkPath = app.sourceDir ?: continue
                    val apkFile = File(apkPath)
                    if (!apkFile.exists() || !apkFile.canRead()) continue
                    val label = try {
                        pm.getApplicationLabel(app).toString()
                    } catch (_: Exception) {
                        app.packageName
                    }
                    val ver = try {
                        pm.getPackageInfo(app.packageName, 0).versionName ?: ""
                    } catch (_: Exception) {
                        ""
                    }
                    val safeLabel = TransferUiUtil.sanitizeFileName(label).ifBlank { app.packageName }
                    val exportName = if (ver.isNotBlank()) "${safeLabel}_v${TransferUiUtil.sanitizeFileName(ver)}.apk" else "$safeLabel.apk"
                    val size = apkFile.length()
                    installed.add(
                        SenderEntry(
                            key = "apk:${app.packageName}",
                            name = label,
                            subtitle = if (ver.isNotBlank()) "v$ver · ${formatSizeShort(size)}" else formatSizeShort(size),
                            size = size,
                            uri = Uri.fromFile(apkFile),
                            file = apkFile,
                            packageName = app.packageName,
                            isApkFile = false,
                            mediaType = "apk",
                            exportName = exportName
                        )
                    )
                }
                result.addAll(installed.sortedBy { it.name.lowercase() })
            }
            if (apkFilter == ApkFilter.ALL || apkFilter == ApkFilter.FILE) {
                result.addAll(scanRawApkFiles())
            }
            return result
        }

        fun loadMedia(tab: SenderTab): List<SenderEntry> {
            val cr = context.contentResolver
            val result = mutableListOf<SenderEntry>()
            try {
                when (tab) {
                    SenderTab.VIDEO -> {
                        val uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        val proj = arrayOf(
                            MediaStore.Video.Media._ID,
                            MediaStore.Video.Media.DISPLAY_NAME,
                            MediaStore.Video.Media.SIZE,
                            MediaStore.Video.Media.DURATION
                        )
                        cr.query(uri, proj, null, null, "${MediaStore.Video.Media.DATE_MODIFIED} DESC")?.use { c ->
                            while (c.moveToNext()) {
                                val id = c.getLong(0)
                                val name = c.getString(1) ?: "video_$id.mp4"
                                val size = c.getLong(2)
                                val dur = c.getLong(3)
                                result.add(
                                    SenderEntry(
                                        key = "vid:$id",
                                        name = name,
                                        subtitle = formatSizeShort(size),
                                        size = size,
                                        uri = ContentUris.withAppendedId(uri, id),
                                        file = null,
                                        mediaId = id,
                                        durationMs = dur,
                                        mediaType = "video",
                                        exportName = name
                                    )
                                )
                            }
                        }
                    }
                    SenderTab.MUSIC -> {
                        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        val proj = arrayOf(
                            MediaStore.Audio.Media._ID,
                            MediaStore.Audio.Media.DISPLAY_NAME,
                            MediaStore.Audio.Media.SIZE,
                            MediaStore.Audio.Media.DURATION,
                            MediaStore.Audio.Media.ALBUM_ID
                        )
                        cr.query(uri, proj, null, null, "${MediaStore.Audio.Media.DISPLAY_NAME} ASC")?.use { c ->
                            while (c.moveToNext()) {
                                val id = c.getLong(0)
                                val name = c.getString(1) ?: "audio_$id.mp3"
                                val size = c.getLong(2)
                                val dur = c.getLong(3)
                                val albumId = c.getLong(4)
                                result.add(
                                    SenderEntry(
                                        key = "aud:$id",
                                        name = name,
                                        subtitle = formatSizeShort(size),
                                        size = size,
                                        uri = ContentUris.withAppendedId(uri, id),
                                        file = null,
                                        mediaId = id,
                                        albumId = albumId,
                                        durationMs = dur,
                                        mediaType = "music",
                                        exportName = name
                                    )
                                )
                            }
                        }
                    }
                    SenderTab.IMAGE -> {
                        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        val proj = arrayOf(
                            MediaStore.Images.Media._ID,
                            MediaStore.Images.Media.DISPLAY_NAME,
                            MediaStore.Images.Media.SIZE
                        )
                        cr.query(uri, proj, null, null, "${MediaStore.Images.Media.DATE_MODIFIED} DESC")?.use { c ->
                            var count = 0
                            while (c.moveToNext() && count < 400) {
                                val id = c.getLong(0)
                                val name = c.getString(1) ?: "image_$id.jpg"
                                val size = c.getLong(2)
                                result.add(
                                    SenderEntry(
                                        key = "img:$id",
                                        name = name,
                                        subtitle = formatSizeShort(size),
                                        size = size,
                                        uri = ContentUris.withAppendedId(uri, id),
                                        file = null,
                                        mediaId = id,
                                        mediaType = "image",
                                        exportName = name
                                    )
                                )
                                count++
                            }
                        }
                    }
                    else -> Unit
                }
            } catch (_: Exception) {
            }
            return result
        }

        fun loadFolder(dir: File): List<SenderEntry> {
            val files = try { dir.listFiles()?.toList().orEmpty() } catch (_: Exception) { emptyList() }
            val sorted = files
                .filter { !it.name.startsWith(".") }
                .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            return sorted.map { f ->
                if (f.isDirectory) {
                    val count = try { f.list()?.size ?: 0 } catch (_: Exception) { 0 }
                    SenderEntry(
                        key = "dir:${f.absolutePath}",
                        name = f.name,
                        subtitle = "$count item",
                        size = 0L,
                        uri = null,
                        file = f,
                        isFolder = true
                    )
                } else {
                    val lower = f.name.lowercase()
                    val isApk = lower.endsWith(".apk")
                    val mType = when {
                        isApk -> "apk"
                        lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".avi") || lower.endsWith(".webm") -> "video"
                        lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".flac") || lower.endsWith(".wav") || lower.endsWith(".ogg") -> "music"
                        lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".gif") -> "image"
                        else -> "other"
                    }
                    SenderEntry(
                        key = "file:${f.absolutePath}",
                        name = f.name,
                        subtitle = formatSizeShort(f.length()),
                        size = f.length(),
                        uri = Uri.fromFile(f),
                        file = f,
                        apkPath = if (isApk) f.absolutePath else null,
                        isApkFile = isApk,
                        mediaType = mType,
                        exportName = f.name
                    )
                }
            }
        }

        lateinit var loadCurrentTab: () -> Unit

        fun updateSubBar() {
            subBar.removeAllViews()
            when (currentTab) {
                SenderTab.APK -> {
                    subBar.visibility = View.VISIBLE
                    val pillRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    ApkFilter.values().forEach { f ->
                        val active = f == apkFilter
                        val pill = TextView(context).apply {
                            text = f.label
                            textSize = 11f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(if (active) TransferUiUtil.accentBlue else TransferUiUtil.subtitleColor)
                            background = TransferUiUtil.roundedBg(
                                color = if (active) TransferUiUtil.badgeBg else TransferUiUtil.cardBg,
                                radiusDp = 12,
                                context = context,
                                strokeColor = if (active) TransferUiUtil.accentBlue else TransferUiUtil.dividerColor,
                                strokeWidthDp = 1
                            )
                            setPadding(
                                TransferUiUtil.dp(context, 9),
                                TransferUiUtil.dp(context, 4),
                                TransferUiUtil.dp(context, 9),
                                TransferUiUtil.dp(context, 4)
                            )
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { marginEnd = TransferUiUtil.dp(context, 5) }
                            setOnClickListener {
                                if (apkFilter != f) {
                                    apkFilter = f
                                    loadCurrentTab()
                                }
                            }
                        }
                        pillRow.addView(pill)
                    }
                    subBar.addView(pillRow)
                    if (apkFilter != ApkFilter.FILE) {
                        val sysBtn = TextView(context).apply {
                            text = if (showSystemApps) "Tutup Sistem" else "+ Sistem"
                            textSize = 11f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(TransferUiUtil.accentBlue)
                            background = TransferUiUtil.roundedBg(TransferUiUtil.badgeBg, 12, context)
                            setPadding(
                                TransferUiUtil.dp(context, 9),
                                TransferUiUtil.dp(context, 4),
                                TransferUiUtil.dp(context, 9),
                                TransferUiUtil.dp(context, 4)
                            )
                            setOnClickListener {
                                showSystemApps = !showSystemApps
                                loadCurrentTab()
                            }
                        }
                        subBar.addView(sysBtn)
                    }
                }
                SenderTab.INTERNAL, SenderTab.SDCARD -> {
                    val baseRoot = if (currentTab == SenderTab.SDCARD && sdRoot != null) sdRoot else internalRoot
                    val rel = currentDir.absolutePath.removePrefix(baseRoot.absolutePath).ifEmpty { "/" }
                    subBar.visibility = View.VISIBLE
                    val pathTv = TextView(context).apply {
                        text = if (currentTab == SenderTab.SDCARD) "SD: $rel" else "Internal: $rel"
                        textSize = 12f
                        setTextColor(TransferUiUtil.subtitleColor)
                        ellipsize = TextUtils.TruncateAt.START
                        maxLines = 1
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val atRoot = currentDir.absolutePath == baseRoot.absolutePath
                    val actionTv = TextView(context).apply {
                        text = if (atRoot) "Pilih Semua" else "‹ Kembali"
                        textSize = 11.5f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(TransferUiUtil.accentBlue)
                        background = TransferUiUtil.roundedBg(TransferUiUtil.badgeBg, 12, context)
                        setPadding(
                            TransferUiUtil.dp(context, 10),
                            TransferUiUtil.dp(context, 5),
                            TransferUiUtil.dp(context, 10),
                            TransferUiUtil.dp(context, 5)
                        )
                        setOnClickListener {
                            if (atRoot) {
                                filteredItems.filter { !it.isFolder && it.uri != null }.forEach { entry ->
                                    selected[entry.key] = SharedDoc(0, entry.exportName, entry.size, entry.uri!!)
                                }
                                listAdapter.notifyDataSetChanged()
                                updateSummary()
                            } else {
                                val parent = currentDir.parentFile
                                currentDir = if (parent != null && parent.absolutePath.startsWith(baseRoot.absolutePath)) parent else baseRoot
                                loadCurrentTab()
                            }
                        }
                    }
                    subBar.addView(pathTv)
                    subBar.addView(actionTv)
                }
                else -> {
                    subBar.visibility = View.GONE
                }
            }
        }

        loadCurrentTab = {
            updateTabStyles()
            updateSubBar()
            loadingPb.visibility = View.VISIBLE
            emptyTv.visibility = View.GONE
            val tabSnapshot = currentTab
            val dirSnapshot = currentDir
            loadExecutor.execute {
                val items = when (tabSnapshot) {
                    SenderTab.APK -> loadApks()
                    SenderTab.VIDEO, SenderTab.MUSIC, SenderTab.IMAGE -> loadMedia(tabSnapshot)
                    SenderTab.INTERNAL, SenderTab.SDCARD -> loadFolder(dirSnapshot)
                }
                mainHandler.post {
                    if (isClosed.get() || tabSnapshot != currentTab) return@post
                    currentItems = items
                    applyFilter()
                }
            }
        }

        allTabs.forEach { tab ->
            val chip = TextView(context).apply {
                text = tab.label
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(
                    TransferUiUtil.dp(context, 13),
                    TransferUiUtil.dp(context, 7),
                    TransferUiUtil.dp(context, 13),
                    TransferUiUtil.dp(context, 7)
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = TransferUiUtil.dp(context, 6) }
                setOnClickListener {
                    if (currentTab != tab) {
                        currentTab = tab
                        if (tab == SenderTab.INTERNAL) currentDir = internalRoot
                        if (tab == SenderTab.SDCARD && sdRoot != null) currentDir = sdRoot
                        loadCurrentTab()
                    }
                }
            }
            tabViews[tab] = chip
            tabContainer.addView(chip)
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty()
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        fun handleItemClick(position: Int) {
            val entry = filteredItems.getOrNull(position) ?: return
            if (entry.isFolder && entry.file != null) {
                currentDir = entry.file
                loadCurrentTab()
            } else if (entry.uri != null) {
                if (selected.containsKey(entry.key)) {
                    selected.remove(entry.key)
                } else {
                    selected[entry.key] = SharedDoc(
                        id = selected.size + 1,
                        name = entry.exportName,
                        size = entry.size,
                        uri = entry.uri
                    )
                }
                if (isGridTab(currentTab)) gridAdapter.notifyDataSetChanged() else listAdapter.notifyDataSetChanged()
                updateSummary()
            }
        }

        gridView.setOnItemClickListener { _, _, position, _ -> handleItemClick(position) }
        listView.setOnItemClickListener { _, _, position, _ -> handleItemClick(position) }

        clearBtn.setOnClickListener {
            selected.clear()
            gridAdapter.notifyDataSetChanged()
            listAdapter.notifyDataSetChanged()
            updateSummary()
        }

        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        val closeBtn = TextView(context).apply {
            text = "Tutup"
            textSize = 13f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1B68C8"))
            background = TransferUiUtil.roundedBg(Color.parseColor("#F1F5F9"), 10, context)
            setPadding(0, TransferUiUtil.dp(context, 10), 0, TransferUiUtil.dp(context, 10))
            setOnClickListener { dialogHolder[0]?.dismiss() }
        }
        root.addView(
            closeBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TransferUiUtil.dp(context, 8)
            }
        )
        root.background = TransferUiUtil.roundedBg(Color.WHITE, 20, context, Color.parseColor("#E2E8F0"), 1)

        TransferUiUtil.attachDragSelectAutoScroll(
            view = gridView,
            isSelectable = { pos -> filteredItems.getOrNull(pos)?.let { !it.isFolder && it.uri != null } == true },
            isChecked = { pos -> filteredItems.getOrNull(pos)?.key in selected },
            setRangeChecked = { from, to, checked ->
                var changed = false
                for (i in from..to) {
                    val entry = filteredItems.getOrNull(i) ?: continue
                    if (entry.isFolder || entry.uri == null) continue
                    val was = selected.containsKey(entry.key)
                    if (was != checked) {
                        if (checked) {
                            selected[entry.key] = SharedDoc(
                                id = selected.size + 1,
                                name = entry.exportName,
                                size = entry.size,
                                uri = entry.uri
                            )
                        } else {
                            selected.remove(entry.key)
                        }
                        changed = true
                    }
                }
                if (changed) {
                    gridAdapter.notifyDataSetChanged()
                    updateSummary()
                }
            },
            onDragFinished = { updateSummary() }
        )

        TransferUiUtil.attachDragSelectAutoScroll(
            view = listView,
            isSelectable = { pos -> filteredItems.getOrNull(pos)?.let { !it.isFolder && it.uri != null } == true },
            isChecked = { pos -> filteredItems.getOrNull(pos)?.key in selected },
            setRangeChecked = { from, to, checked ->
                var changed = false
                for (i in from..to) {
                    val entry = filteredItems.getOrNull(i) ?: continue
                    if (entry.isFolder || entry.uri == null) continue
                    val was = selected.containsKey(entry.key)
                    if (was != checked) {
                        if (checked) {
                            selected[entry.key] = SharedDoc(
                                id = selected.size + 1,
                                name = entry.exportName,
                                size = entry.size,
                                uri = entry.uri
                            )
                        } else {
                            selected.remove(entry.key)
                        }
                        changed = true
                    }
                }
                if (changed) {
                    listAdapter.notifyDataSetChanged()
                    updateSummary()
                }
            },
            onDragFinished = { updateSummary() }
        )

        val dialog = AlertDialog.Builder(context)
            .setView(root)
            .setCancelable(false)
            .create()
        dialogHolder[0] = dialog
        dialog.setCanceledOnTouchOutside(false)

        sysPickerBtn.setOnClickListener {
            dialog.dismiss()
            onPickOtherFiles()
        }

        sendBtn.setOnClickListener {
            if (selected.isEmpty()) return@setOnClickListener
            val docs = selected.values.mapIndexed { idx, d ->
                SharedDoc(id = idx + 1, name = d.name, size = d.size, uri = d.uri)
            }
            dialog.dismiss()
            startServerDialog(context, comicRoot = null, docs = docs)
        }

        dialog.setOnDismissListener {
            isClosed.set(true)
            loadExecutor.shutdownNow()
            thumbExecutor.shutdownNow()
        }

        dialog.showWithVisibleButtons()
        TransferUiUtil.applyTransparentWindow(dialog)
        updateSummary()
        loadCurrentTab()
    }
}
