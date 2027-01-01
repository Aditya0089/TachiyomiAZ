package eu.kanade.tachiyomi.ui.reader.loader

import android.app.Application
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import uy.kohesive.injekt.injectLazy
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Loader used to load a chapter from the downloaded chapters (folders and CBZ/ZIP archives).
 */
class DownloadPageLoader(
    private val chapterDir: UniFile,
    private val downloadManager: DownloadManager
) : PageLoader() {
    private val context by injectLazy<Application>()

    companion object {
        private val cacheLock = Any()
        private const val MAX_CACHED_ARCHIVES = 5
    }

    override suspend fun getPages(): List<ReaderPage> {
        val nameLower = chapterDir.name.orEmpty().lowercase(Locale.ROOT)
        if (chapterDir.isFile && (nameLower.endsWith(".cbz") || nameLower.endsWith(".zip"))) {
            return loadArchivePages()
        }

        return downloadManager.buildPageList(chapterDir)
            .map { page ->
                ReaderPage(page.index, page.url, page.imageUrl) {
                    context.contentResolver.openInputStream(page.uri ?: Uri.EMPTY)!!
                }.apply {
                    status = Page.READY
                }
            }
    }

    private fun loadArchivePages(): List<ReaderPage> {
        val localFile = resolveLocalArchiveFile()
        val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "jxl", "heif", "heic", "bmp")

        val entryNames = ZipFile(localFile).use { zip ->
            val names = mutableListOf<String>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.isDirectory) {
                    val ext = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (ext in imageExts) {
                        names.add(entry.name)
                    }
                }
            }
            names.sortedWith { a, b -> a.compareToCaseInsensitiveNaturalOrder(b) }
        }

        if (entryNames.isEmpty()) {
            throw Exception("Page list is empty")
        }

        return entryNames.mapIndexed { index, entryName ->
            ReaderPage(index) {
                val bytes = try {
                    val file = if (localFile.exists() && localFile.length() > 0L) {
                        localFile
                    } else {
                        resolveLocalArchiveFile()
                    }
                    readZipEntryBytes(file, entryName)
                } catch (_: Exception) {
                    val refreshed = resolveLocalArchiveFile()
                    readZipEntryBytes(refreshed, entryName)
                }
                if (bytes.isEmpty()) {
                    throw Exception("CBZ entry is empty: $entryName")
                }
                ByteArrayInputStream(bytes)
            }.apply {
                status = Page.READY
            }
        }
    }

    private fun readZipEntryBytes(file: File, entryName: String): ByteArray {
        return ZipFile(file).use { zip ->
            val entry = zip.getEntry(entryName)
                ?: throw Exception("CBZ entry not found: $entryName")
            zip.getInputStream(entry).use { it.readBytes() }
        }
    }

    private fun resolveLocalArchiveFile(): File {
        val uri = chapterDir.uri
        if (uri.scheme == "file") {
            val direct = uri.path?.let { File(it) }
            if (direct != null && direct.exists() && direct.canRead()) {
                return direct
            }
        }

        synchronized(cacheLock) {
            val cacheName = "cbz_reader_${uri.toString().hashCode().toUInt()}.zip"
            val target = File(context.cacheDir, cacheName)
            val expectedSize = chapterDir.length()

            if (!target.exists() || target.length() == 0L || (expectedSize > 0 && target.length() != expectedSize)) {
                val tmpFile = File(context.cacheDir, "$cacheName.tmp")
                if (tmpFile.exists()) tmpFile.delete()

                val input = context.contentResolver.openInputStream(uri)
                    ?: throw Exception("Failed to open CBZ archive")
                input.use { src ->
                    tmpFile.outputStream().use { dst ->
                        src.copyTo(dst, bufferSize = 64 * 1024)
                        dst.flush()
                    }
                }
                if (target.exists()) target.delete()
                if (!tmpFile.renameTo(target)) {
                    tmpFile.copyTo(target, overwrite = true)
                    tmpFile.delete()
                }
            }

            target.setLastModified(System.currentTimeMillis())

            val cachedFiles = context.cacheDir.listFiles()
                ?.filter { it.name.startsWith("cbz_reader_") && it.name.endsWith(".zip") }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            cachedFiles.drop(MAX_CACHED_ARCHIVES)
                .filter { it.name != cacheName }
                .forEach { it.delete() }

            return target
        }
    }

    override fun getPage(page: ReaderPage): Flow<Int> {
        return flowOf(Page.READY)
    }
}
