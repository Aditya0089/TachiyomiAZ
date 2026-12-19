package eu.kanade.tachiyomi.ui.setting

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.hippo.unifile.UniFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private data class TransferFile(
    val relPath: String,
    val size: Long
)

private data class TransferChapter(
    val source: String,
    val manga: String,
    val name: String,
    val files: List<TransferFile>
)

private data class TransferManga(
    val source: String,
    val name: String,
    val chapters: List<TransferChapter>
) {
    val displayTitle: String get() = "$name ($source)"
}

private data class SharedDoc(
    val id: Int,
    val name: String,
    val size: Long,
    val uri: Uri? = null
)

private object LocalIpUtil {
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

    fun formatSize(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format("%.1f MB", mb)
        return String.format("%.2f GB", mb / 1024.0)
    }
}

private class TransferHttpServer(
    private val context: Context,
    private val comicRoot: UniFile?,
    private val sharedDocs: List<SharedDoc>,
    private val port: Int = 8080
) {
    private var serverSocket: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val pool = Executors.newCachedThreadPool()

    fun start(onStarted: (String) -> Unit, onError: (Exception) -> Unit) {
        if (running.getAndSet(true)) return
        Thread {
            try {
                val socket = ServerSocket(port)
                serverSocket = socket
                val ip = LocalIpUtil.getLocalIp() ?: "192.168.x.x"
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
            }
        }.start()
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        pool.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 30_000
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
                    "/list" -> {
                        val json = if (comicRoot != null) scanComicsJson() else buildDocsJson()
                        sendResponse(s, 200, "application/json; charset=utf-8", json.toString())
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
                    append("<li style='margin:10px 0'><a href='/file?id=${doc.id}'>$safeName</a> (${LocalIpUtil.formatSize(doc.size)})</li>")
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

    private fun scanComicsJson(): JSONObject {
        val rootDir = comicRoot ?: return JSONObject().put("mode", "comics").put("manga", JSONArray())
        val mangaArray = JSONArray()
        val sourceDirs = rootDir.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.isNullOrEmpty() }
            .sortedBy { it.name.orEmpty().lowercase() }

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

    fun show(
        context: Context,
        downloadsUriString: String,
        onPickOtherFiles: () -> Unit
    ) {
        val options = arrayOf(
            "Kirim Komik (Server Wi-Fi)",
            "Kirim File Lain (APK, Foto, Video, dll.)",
            "Terima dari HP Lain"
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
                    2 -> startReceiveInput(context, downloadsUriString)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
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
        val server = TransferHttpServer(context.applicationContext, comicRoot, docs, 8080)
        activeServer = server

        val statusView = TextView(context).apply {
            setPadding(48, 32, 48, 16)
            text = "Menyalakan server..."
            textSize = 15f
        }

        val title = if (comicRoot != null) "Mode Kirim Komik Aktif" else "Kirim ${docs.size} File Aktif"
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(statusView)
            .setCancelable(false)
            .setPositiveButton("Stop Server") { _, _ ->
                server.stop()
                activeServer = null
            }
            .show()

        server.start(
            onStarted = { addr ->
                main.post {
                    statusView.text = if (comicRoot != null) {
                        "Pastikan kedua HP di Wi-Fi / Hotspot yang sama.\n\n" +
                            "Ketik alamat ini di HP penerima:\n$addr"
                    } else {
                        "Pastikan kedua HP di Wi-Fi / Hotspot yang sama.\n\n" +
                            "Ketik di HP penerima (menu Terima):\n$addr\n\n" +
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

    private fun startReceiveInput(context: Context, downloadsUriString: String) {
        val prefix = LocalIpUtil.getLocalIp()?.substringBeforeLast('.')?.plus(".") ?: ""
        val input = EditText(context).apply {
            hint = "Contoh: 192.168.43.1:8080"
            setText(prefix)
            setSelection(text.length)
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(input)
        }

        AlertDialog.Builder(context)
            .setTitle("Alamat HP Pengirim")
            .setMessage("Masukkan IP:Port dari layar HP pengirim.")
            .setView(box)
            .setPositiveButton("Hubungkan") { _, _ ->
                val addr = input.text.toString().trim()
                if (addr.isNotEmpty()) fetchRemoteList(context, addr, downloadsUriString)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun fetchRemoteList(context: Context, hostInput: String, downloadsUriString: String) {
        val host = normalizeHost(hostInput)
        val loading = AlertDialog.Builder(context)
            .setTitle("Menghubungkan...")
            .setMessage("Mengambil daftar dari $host")
            .setCancelable(false)
            .show()

        Thread {
            try {
                val conn = (URL("http://$host/list").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 30_000
                    requestMethod = "GET"
                }
                val body = try {
                    if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally {
                    conn.disconnect()
                }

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
                        val rootDir = UniFile.fromUri(context, Uri.parse(downloadsUriString))
                        if (rootDir == null || !rootDir.exists()) {
                            Toast.makeText(context, "Folder download lokal tidak ditemukan.", Toast.LENGTH_LONG).show()
                            return@post
                        }
                        val mangaList = parseMangaList(root)
                        if (mangaList.isEmpty()) {
                            Toast.makeText(context, "Folder download pengirim kosong.", Toast.LENGTH_LONG).show()
                        } else {
                            showMangaPicker(context, host, mangaList, rootDir)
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

    private fun showOtherFilesPicker(context: Context, host: String, docs: List<SharedDoc>) {
        val labels = docs.map { "${it.name} (${LocalIpUtil.formatSize(it.size)})" }.toTypedArray()
        val checked = BooleanArray(docs.size) { true }

        AlertDialog.Builder(context)
            .setTitle("Pilih File (${docs.size})")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Unduh") { _, _ ->
                val picked = docs.filterIndexed { i, _ -> checked[i] }
                if (picked.isEmpty()) {
                    Toast.makeText(context, "Belum ada file dipilih.", Toast.LENGTH_SHORT).show()
                } else {
                    downloadOtherFiles(context, host, picked)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun downloadOtherFiles(context: Context, host: String, docs: List<SharedDoc>) {
        val cancelled = AtomicBoolean(false)
        val statusText = TextView(context).apply { text = "Menyiapkan transfer..." }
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
            .setCancelable(false)
            .setNegativeButton("Batal") { _, _ -> cancelled.set(true) }
            .create()
        dialog.show()

        Thread {
            val total = docs.size
            var ok = 0
            var fail = 0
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
                        readTimeout = 30_000
                        requestMethod = "GET"
                    }
                    if (conn.responseCode != 200) {
                        fail++
                        conn.disconnect()
                        continue
                    }

                    conn.inputStream.use { input ->
                        saveToPublicDownloads(context, doc.name, input, buffer, cancelled)
                    }
                    conn.disconnect()
                    if (!cancelled.get()) ok++
                } catch (_: Exception) {
                    fail++
                }
            }

            main.post {
                dialog.dismiss()
                val msg = if (cancelled.get()) {
                    "Transfer dibatalkan. Berhasil: $ok, Gagal: $fail"
                } else {
                    "Selesai! Tersimpan di Download/TachiyomiTransfer ($ok berhasil, $fail gagal)."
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
        cancelled: AtomicBoolean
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

    private fun showMangaPicker(
        context: Context,
        host: String,
        mangaList: List<TransferManga>,
        rootDir: UniFile
    ) {
        val titles = mangaList.map { "${it.displayTitle} (${it.chapters.size} ch)" }.toTypedArray()
        val checked = BooleanArray(mangaList.size)

        AlertDialog.Builder(context)
            .setTitle("Pilih Komik")
            .setMultiChoiceItems(titles, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Pilih Chapter") { _, _ ->
                val selected = mangaList.filterIndexed { i, _ -> checked[i] }
                if (selected.isEmpty()) {
                    Toast.makeText(context, "Belum ada komik dipilih.", Toast.LENGTH_SHORT).show()
                } else {
                    showChapterPicker(context, host, selected, rootDir)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showChapterPicker(
        context: Context,
        host: String,
        selectedManga: List<TransferManga>,
        rootDir: UniFile
    ) {
        val allChapters = selectedManga.flatMap { it.chapters }
        val labels = allChapters.map { "[${it.manga}] ${it.name}" }.toTypedArray()
        val checked = BooleanArray(allChapters.size) { true }

        AlertDialog.Builder(context)
            .setTitle("Pilih Chapter (${allChapters.size})")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Unduh") { _, _ ->
                val picked = allChapters.filterIndexed { i, _ -> checked[i] }
                if (picked.isEmpty()) {
                    Toast.makeText(context, "Belum ada chapter dipilih.", Toast.LENGTH_SHORT).show()
                } else {
                    startComicDownload(context, host, picked, rootDir)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun startComicDownload(
        context: Context,
        host: String,
        chapters: List<TransferChapter>,
        rootDir: UniFile
    ) {
        val cancelled = AtomicBoolean(false)
        val statusText = TextView(context).apply { text = "Menyiapkan transfer..." }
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
            .setCancelable(false)
            .setNegativeButton("Batal") { _, _ -> cancelled.set(true) }
            .create()
        dialog.show()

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
                        readTimeout = 30_000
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
        return if (":" in trimmed) trimmed else "$trimmed:8080"
    }
}
