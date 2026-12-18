package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.download.model.DownloadQueue
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.getAllImageUrlsFromPageList
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.saveTo
import eu.kanade.tachiyomi.util.system.ImageUtil
import eu.kanade.tachiyomi.util.system.launchNow
import eu.kanade.tachiyomi.util.system.launchUI
import eu.kanade.tachiyomi.util.system.withUIContext
import exh.isEhBasedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Response
import timber.log.Timber
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.io.BufferedOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Downloader(
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val sourceManager: SourceManager
) {
    private val preferences: PreferencesHelper by injectLazy()

    private val chapterCache: ChapterCache by injectLazy()

    private val store = DownloadStore(context, sourceManager)

    val queue = DownloadQueue(store)

    private val notifier by lazy { DownloadNotifier(context) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var downloaderJob: Job? = null

    private val sourceSemaphore = Semaphore(5)

    private val sourceSlots = ConcurrentHashMap<Long, Semaphore>()

    private var lastConcurrencyLimit: Int = 1

    private val downloadsFlow = MutableSharedFlow<List<Download>>(extraBufferCapacity = 64)

    val runningFlow = MutableStateFlow(false)

    @Volatile
    var isRunning: Boolean = false
        private set

    init {
        launchNow {
            val chapters = async { store.restore() }
            queue.addAll(chapters.await())
        }
    }

    fun start(): Boolean {
        if (isRunning || queue.isEmpty()) {
            return false
        }

        if (downloaderJob?.isActive != true) {
            initializeSubscriptions()
        }

        val pending = queue.filter { it.status != Download.DOWNLOADED }
        pending.forEach { if (it.status != Download.QUEUE) it.status = Download.QUEUE }

        notifier.paused = false

        if (!downloadsFlow.tryEmit(pending)) {
            Timber.e("Download queue buffer full; ${pending.size} downloads were not dispatched")
        }
        return pending.isNotEmpty()
    }

    fun stop(reason: String? = null) {
        destroySubscriptions()
        queue
            .filter { it.status == Download.DOWNLOADING }
            .forEach { it.status = Download.ERROR }

        if (reason != null) {
            notifier.onWarning(reason)
        } else {
            if (notifier.paused) {
                notifier.paused = false
                notifier.onPaused()
            } else {
                notifier.dismissProgress()
                notifier.onComplete()
            }
        }
    }

    fun pause() {
        destroySubscriptions()
        queue
            .filter { it.status == Download.DOWNLOADING }
            .forEach { it.status = Download.QUEUE }
        notifier.paused = true
    }

    fun clearQueue(isNotification: Boolean = false) {
        destroySubscriptions()

        if (isNotification) {
            queue
                .filter { it.status == Download.QUEUE }
                .forEach { it.status = Download.NOT_DOWNLOADED }
        }
        queue.clear()
        notifier.dismissProgress()
    }

    private fun initializeSubscriptions() {
        if (isRunning) return
        isRunning = true
        runningFlow.value = true

        val limit = if (preferences.downloadTwoChapters().get()) 2 else 1
        if (limit != lastConcurrencyLimit) {
            sourceSlots.clear()
            lastConcurrencyLimit = limit
        }

        downloaderJob?.cancel()
        downloaderJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                downloadsFlow.collect { downloads ->
                    downloads.forEach { download ->
                        launch {
                            val sourceLock = sourceSlots.getOrPut(download.source.id) { Semaphore(limit) }
                            sourceLock.withPermit {
                                sourceSemaphore.withPermit {
                                    try {
                                        val result = downloadChapter(download)
                                        withUIContext { completeDownload(result) }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (error: Throwable) {
                                        withUIContext {
                                            DownloadService.stop(context)
                                            Timber.e(error)
                                            notifier.onError(error.message)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
    }

    private fun destroySubscriptions() {
        if (!isRunning) return
        isRunning = false
        runningFlow.value = false

        downloaderJob?.cancel()
        downloaderJob = null
    }

    fun queueChapters(
        manga: Manga,
        chapters: List<Chapter>,
        autoStart: Boolean
    ) = launchUI {
        val source = sourceManager.get(manga.source) as? HttpSource ?: return@launchUI
        val wasEmpty = queue.isEmpty()
        val chaptersWithoutDir =
            async(Dispatchers.IO) {
                chapters
                    .filter { provider.findChapterDir(it, manga, source) == null }
                    .sortedByDescending { it.source_order }
            }

        val chaptersToQueue =
            chaptersWithoutDir.await()
                .filter { chapter -> queue.none { it.chapter.id == chapter.id } }
                .map { Download(source, manga, it) }

        if (chaptersToQueue.isNotEmpty()) {
            queue.addAll(chaptersToQueue)

            if (isRunning) {
                if (!downloadsFlow.tryEmit(chaptersToQueue)) {
                    Timber.e("Download queue buffer full; ${chaptersToQueue.size} downloads were not dispatched")
                }
            }

            if (autoStart && wasEmpty) {
                DownloadService.start(this@Downloader.context)
            }
        }
    }

    private suspend fun downloadChapter(download: Download): Download {
        val mangaDir = provider.getMangaDir(download.manga, download.source)

        val availSpace = DiskUtil.getAvailableStorageSpace(mangaDir)
        if (availSpace != -1L && availSpace < MIN_DISK_SPACE) {
            download.status = Download.ERROR
            notifier.onError(context.getString(R.string.download_insufficient_space), download.chapter.name)
            return download
        }

        val chapterDirname = provider.getChapterDirName(download.chapter)
        val tmpDir = mangaDir.createDirectory(chapterDirname + TMP_DIR_SUFFIX)

        try {
            val pageList =
                if (download.pages == null) {
                    download.source.getPageList(download.chapter).also { pages ->
                        if (pages.isEmpty()) {
                            throw Exception(context.getString(R.string.page_list_empty_error))
                        }
                        download.pages = pages
                    }
                } else {
                    download.pages!!
                }

            tmpDir.listFiles()
                ?.filter { it.name!!.endsWith(".tmp") }
                ?.forEach { it.delete() }

            download.downloadedImages = 0
            download.status = Download.DOWNLOADING

            coroutineScope {
                val resolved = Channel<Page>(Channel.UNLIMITED)

                launch {
                    try {
                        download.source.getAllImageUrlsFromPageList(pageList).collect { resolved.send(it) }
                    } finally {
                        resolved.close()
                    }
                }

                repeat(5) {
                    launch {
                        for (page in resolved) {
                            getOrDownloadImage(page, download, tmpDir)
                            notifier.onProgressChange(download)
                        }
                    }
                }
            }

            ensureSuccessfulDownload(download, mangaDir, tmpDir, chapterDirname)
        } catch (e: CancellationException) {
            throw e
        } catch (error: Throwable) {
            download.status = Download.ERROR
            notifier.onError(error.message, download.chapter.name)
        }
        return download
    }

    private suspend fun getOrDownloadImage(
        page: Page,
        download: Download,
        tmpDir: UniFile
    ): Page {
        if (page.imageUrl == null) {
            return page
        }

        val digitCount = (download.pages?.size ?: 0).toString().length.coerceAtLeast(3)
        val filename = String.format(Locale.ENGLISH, "%0${digitCount}d", page.number)
        val tmpFile = tmpDir.findFile("$filename.tmp")

        tmpFile?.delete()

        val imageFile = tmpDir.listFiles()!!.find { it.name!!.startsWith("$filename.") }

        try {
            val file =
                when {
                    imageFile != null -> imageFile
                    chapterCache.isImageInCache(
                        page.imageUrl!!
                    ) -> copyImageFromCache(chapterCache.getImageFile(page.imageUrl!!), tmpDir, filename)
                    else -> downloadImage(page, download.source, tmpDir, filename)
                }

            page.uri = file.uri
            page.progress = 100
            download.downloadedImages++
            page.status = Page.READY
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            page.progress = 0
            page.status = Page.ERROR
        }
        return page
    }

    private suspend fun downloadImage(
        page: Page,
        source: HttpSource,
        tmpDir: UniFile,
        filename: String
    ): UniFile {
        page.status = Page.DOWNLOAD_IMAGE
        page.progress = 0

        var lastError: Throwable? = null
        repeat(4) { attempt ->
            if (attempt > 0) {
                delay((2 shl attempt - 1) * 1000L)
            }
            try {
                if (page.imageUrl == null && source.isEhBasedSource()) {
                    source.getImageUrl(page)?.let { page.imageUrl = it }
                }
                val response = source.getImage(page)
                val file = tmpDir.createFile("$filename.tmp")
                try {
                    response.body.source().saveTo(file.openOutputStream())
                    val extension = getImageExtension(response, file)
                    file.renameTo("$filename.$extension")
                } catch (e: Exception) {
                    response.close()
                    file.delete()
                    if (source.isEhBasedSource()) page.imageUrl = null
                    throw e
                }
                return file
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: Exception("Failed to download image")
    }

    private fun copyImageFromCache(
        cacheFile: File,
        tmpDir: UniFile,
        filename: String
    ): UniFile {
        val tmpFile = tmpDir.createFile("$filename.tmp")
        cacheFile.inputStream().use { input ->
            tmpFile.openOutputStream().use { output ->
                input.copyTo(output)
            }
        }
        val extension = ImageUtil.findImageType(cacheFile.inputStream()) ?: return tmpFile
        tmpFile.renameTo("$filename.${extension.extension}")
        cacheFile.delete()
        return tmpFile
    }

    private fun getImageExtension(
        response: Response,
        file: UniFile
    ): String {
        val mime = response.body.contentType()?.run { if (type == "image") "image/$subtype" else null }
        return ImageUtil.getExtensionFromMimeType(mime) { file.openInputStream() }
    }

    private fun ensureSuccessfulDownload(
        download: Download,
        mangaDir: UniFile,
        tmpDir: UniFile,
        dirname: String
    ) {
        val downloadedImages = tmpDir.listFiles().orEmpty()
            .filterNot { it.name!!.endsWith(".tmp") }
            .sortedBy { it.name }

        download.status =
            if (downloadedImages.size == download.pages!!.size) {
                Download.DOWNLOADED
            } else {
                Download.ERROR
            }

        if (download.status == Download.DOWNLOADED) {
            val cbzName = "$dirname.cbz"
            var savedAsCbz = false
            var cbzFile: UniFile? = null
            try {
                mangaDir.findFile(cbzName)?.delete()
                cbzFile = mangaDir.createFile(cbzName)
                if (cbzFile != null) {
                    ZipOutputStream(BufferedOutputStream(cbzFile.openOutputStream())).use { zip ->
                        zip.setMethod(ZipOutputStream.STORED)
                        downloadedImages.forEach { img ->
                            val bytes = img.openInputStream().use { it.readBytes() }
                            val crc = CRC32().apply { update(bytes) }
                            val entry = ZipEntry(img.name ?: "page.jpg").apply {
                                method = ZipEntry.STORED
                                size = bytes.size.toLong()
                                compressedSize = bytes.size.toLong()
                                this.crc = crc.value
                            }
                            zip.putNextEntry(entry)
                            zip.write(bytes)
                            zip.closeEntry()
                        }
                    }
                    tmpDir.delete()
                    cache.addChapter(cbzName, mangaDir, download.manga)
                    savedAsCbz = true
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to pack CBZ, falling back to folder")
                try {
                    cbzFile?.delete()
                } catch (_: Exception) {
                }
            }
            if (!savedAsCbz) {
                tmpDir.renameTo(dirname)
                cache.addChapter(dirname, mangaDir, download.manga)
                DiskUtil.createNoMediaFile(tmpDir, context)
            }
        }
    }

    private fun completeDownload(download: Download) {
        if (download.status == Download.DOWNLOADED) {
            queue.remove(download)
        }
        if (areAllDownloadsFinished()) {
            DownloadService.stop(context)
        }
    }

    private fun areAllDownloadsFinished(): Boolean {
        return queue.none { it.status <= Download.DOWNLOADING }
    }

    companion object {
        const val TMP_DIR_SUFFIX = "_tmp"

        const val MIN_DISK_SPACE = 50 * 1024 * 1024
    }
}
