package eu.kanade.tachiyomi.ui.setting

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceScreen
import com.afollestad.materialdialogs.MaterialDialog
import com.afollestad.materialdialogs.list.listItemsMultiChoice
import com.afollestad.materialdialogs.list.listItemsSingleChoice
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Category
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.data.preference.asImmediateFlow
import eu.kanade.tachiyomi.ui.base.controller.DialogController
import eu.kanade.tachiyomi.util.preference.defaultValue
import eu.kanade.tachiyomi.util.preference.entriesRes
import eu.kanade.tachiyomi.util.preference.intListPreference
import eu.kanade.tachiyomi.util.preference.multiSelectListPreference
import eu.kanade.tachiyomi.util.preference.onClick
import eu.kanade.tachiyomi.util.preference.preference
import eu.kanade.tachiyomi.util.preference.preferenceCategory
import eu.kanade.tachiyomi.util.preference.summaryRes
import eu.kanade.tachiyomi.util.preference.switchPreference
import eu.kanade.tachiyomi.util.preference.titleRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.io.File
import eu.kanade.tachiyomi.data.preference.PreferenceKeys as Keys

class SettingsDownloadController : SettingsController() {
    private val db: DatabaseHelper by injectLazy()
    private val downloadManager: DownloadManager by injectLazy()
    private val sourceManager: SourceManager by injectLazy()

    override fun setupPreferenceScreen(screen: PreferenceScreen) =
        with(screen) {
            titleRes = R.string.pref_category_downloads

            preference {
                key = Keys.downloadsDirectory
                titleRes = R.string.pref_download_directory
                onClick {
                    val ctrl = DownloadDirectoriesDialog()
                    ctrl.targetController = this@SettingsDownloadController
                    ctrl.showDialog(router)
                }

                preferences.downloadsDirectory().asFlow()
                    .onEach { path ->
                        val dir = UniFile.fromUri(context, Uri.parse(path))
                        summary = dir.filePath ?: path
                    }
                    .launchIn(scope)
            }
            switchPreference {
                key = Keys.disallowNonAsciiFilenames
                titleRes = R.string.pref_disallow_non_ascii_filenames
                summaryRes = R.string.pref_disallow_non_ascii_filenames_details
                defaultValue = false
            }
            switchPreference {
                key = Keys.downloadOnlyOverWifi
                titleRes = R.string.pref_download_only_over_wifi
                defaultValue = true
            }
            switchPreference {
                key = "download_two_chapters"
                title = "Download 2 chapter sekaligus"
                summary = "Unduh 2 chapter bersamaan dari sumber yang sama (matikan jika terkena batas server)"
                defaultValue = false
            }
            preferenceCategory {
                titleRes = R.string.pref_remove_after_read

                switchPreference {
                    key = Keys.removeAfterMarkedAsRead
                    titleRes = R.string.pref_remove_after_marked_as_read
                    defaultValue = false
                }
                intListPreference {
                    key = Keys.removeAfterReadSlots
                    titleRes = R.string.pref_remove_after_read
                    entriesRes =
                        arrayOf(
                            R.string.disabled,
                            R.string.last_read_chapter,
                            R.string.second_to_last,
                            R.string.third_to_last,
                            R.string.fourth_to_last,
                            R.string.fifth_to_last
                        )
                    entryValues = arrayOf("-1", "0", "1", "2", "3", "4")
                    defaultValue = "-1"
                    summary = "%s"
                }
                preference {
                    key = "cleanup_read_downloads"
                    title = "Cari & hapus chapter yang sudah dibaca"
                    summary = "Pindai chapter read & folder komik yang tidak ada di pustaka"
                    onClick {
                        scanAndDeleteReadDownloads()
                    }
                }
            }

            val dbCategories = db.getCategories()
            val categories = listOf(Category.createDefault()) + dbCategories

            preferenceCategory {
                titleRes = R.string.pref_download_new

                switchPreference {
                    key = Keys.downloadNew
                    titleRes = R.string.pref_download_new
                    defaultValue = false
                }
                multiSelectListPreference {
                    key = Keys.downloadNewCategories
                    titleRes = R.string.pref_download_new_categories
                    entries = categories.map { it.name }.toTypedArray()
                    entryValues = categories.map { it.id.toString() }.toTypedArray()

                    preferences.downloadNew().asImmediateFlow { isVisible = it }
                        .launchIn(scope)

                    preferences.downloadNewCategories().asFlow()
                        .onEach { mutableSet ->
                            val selectedCategories =
                                mutableSet
                                    .mapNotNull { id -> categories.find { it.id == id.toInt() } }
                                    .sortedBy { it.order }

                            summary =
                                if (selectedCategories.isEmpty()) {
                                    resources?.getString(R.string.all)
                                } else {
                                    selectedCategories.joinToString { it.name }
                                }
                        }
                        .launchIn(scope)
                }
            }
        }

    private sealed class CleanupEntry(
        val title: String,
        val chapterCount: Int,
        val bytes: Long
    ) {
        class ReadInLibrary(
            val manga: Manga,
            val chapters: List<Chapter>,
            bytes: Long
        ) : CleanupEntry(manga.title, chapters.size, bytes)

        class NotInLibrary(
            val mangaDir: UniFile,
            val displayName: String,
            chapterCount: Int,
            bytes: Long
        ) : CleanupEntry(displayName, chapterCount, bytes)
    }

    private fun uniFileSize(file: UniFile): Long {
        if (file.isDirectory) {
            return file.listFiles()?.sumOf { uniFileSize(it) } ?: 0L
        }
        return file.length().coerceAtLeast(0L)
    }

    private fun scanAndDeleteReadDownloads() {
        val act = activity ?: return
        val dp = act.resources.displayMetrics.density
        val pad = (20 * dp).toInt()

        val container = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * dp).toInt(), pad, (8 * dp).toInt())
        }
        val statusText = TextView(act).apply {
            text = "Menyiapkan daftar komik..."
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val progressBar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * dp).toInt()
                bottomMargin = (6 * dp).toInt()
            }
        }
        val countText = TextView(act).apply {
            text = ""
            textSize = 12f
            alpha = 0.7f
            gravity = Gravity.END
        }
        container.addView(statusText)
        container.addView(progressBar)
        container.addView(countText)

        var scanJob: kotlinx.coroutines.Job? = null
        val progressDialog = AlertDialog.Builder(act)
            .setTitle("Memindai folder download...")
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("Batal") { _, _ -> scanJob?.cancel() }
            .show()

        scanJob = scope.launch {
            val provider = DownloadProvider(act)
            val entries = try {
                withContext(Dispatchers.IO) {
                    val mangas = db.getLibraryMangasAsFlow().first().distinctBy { it.id }
                    val libraryDirUris = HashSet<String>()
                    val readEntries = mutableListOf<CleanupEntry>()

                    val totalLibrary = mangas.size
                    withContext(Dispatchers.Main) {
                        progressBar.isIndeterminate = totalLibrary == 0
                        progressBar.max = totalLibrary.coerceAtLeast(1)
                        progressBar.progress = 0
                    }

                    var lastUiUpdate = 0L
                    mangas.forEachIndexed { index, manga ->
                        val now = System.currentTimeMillis()
                        if (now - lastUiUpdate >= 50L || index == totalLibrary - 1) {
                            lastUiUpdate = now
                            withContext(Dispatchers.Main) {
                                statusText.text = manga.title
                                progressBar.progress = index + 1
                                countText.text = "${index + 1} / $totalLibrary • Pustaka"
                            }
                        }
                        if (manga.source == 0L) return@forEachIndexed
                        val source = sourceManager.getOrStub(manga.source)
                        for (dir in provider.findMangaDirs(manga, source)) {
                            libraryDirUris.add(dir.uri.toString())
                        }
                        val readDownloaded = db.getChapters(manga)
                            .filter { it.read && downloadManager.isChapterDownloaded(it, manga, skipCache = true) }
                        if (readDownloaded.isNotEmpty()) {
                            val totalBytes = provider.findChapterDirs(readDownloaded, manga, source)
                                .sumOf { uniFileSize(it) }
                            readEntries.add(CleanupEntry.ReadInLibrary(manga, readDownloaded, totalBytes))
                        }
                    }

                    val orphanEntries = mutableListOf<CleanupEntry>()
                    val rootDir = UniFile.fromUri(act, Uri.parse(preferences.downloadsDirectory().get()))
                    val allMangaDirs = rootDir?.listFiles().orEmpty()
                        .filter {
                            val name = it.name.orEmpty()
                            it.isDirectory && !name.startsWith(".") && !name.equals("local", ignoreCase = true)
                        }
                        .flatMap { sourceDir ->
                            sourceDir.listFiles().orEmpty()
                                .filter { it.isDirectory && !it.name.orEmpty().startsWith(".") }
                        }

                    val totalFolders = allMangaDirs.size
                    if (totalFolders > 0) {
                        withContext(Dispatchers.Main) {
                            progressBar.isIndeterminate = false
                            progressBar.max = totalFolders
                            progressBar.progress = 0
                        }
                    }

                    lastUiUpdate = 0L
                    allMangaDirs.forEachIndexed { index, mangaDir ->
                        val folderName = mangaDir.name.orEmpty().ifBlank { "Folder tanpa nama" }
                        val now = System.currentTimeMillis()
                        if (now - lastUiUpdate >= 50L || index == totalFolders - 1) {
                            lastUiUpdate = now
                            withContext(Dispatchers.Main) {
                                statusText.text = folderName
                                progressBar.progress = index + 1
                                countText.text = "${index + 1} / $totalFolders • Folder download"
                            }
                        }
                        if (libraryDirUris.contains(mangaDir.uri.toString())) return@forEachIndexed
                        val chCount = mangaDir.listFiles().orEmpty().count { f ->
                            val name = f.name.orEmpty()
                            !name.startsWith(".") && (f.isDirectory || name.endsWith(".cbz", ignoreCase = true))
                        }
                        if (chCount <= 0) return@forEachIndexed
                        val bytes = uniFileSize(mangaDir)
                        orphanEntries.add(CleanupEntry.NotInLibrary(mangaDir, folderName, chCount, bytes))
                    }

                    readEntries.sortedByDescending { it.bytes } + orphanEntries.sortedByDescending { it.bytes }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                progressDialog.dismiss()
                act.toast("Pemindaian dibatalkan")
                return@launch
            } finally {
                if (progressDialog.isShowing) progressDialog.dismiss()
            }

            if (entries.isEmpty()) {
                act.toast("Folder download sudah bersih")
                return@launch
            }

            val totalChapters = entries.sumOf { it.chapterCount }
            val totalBytes = entries.sumOf { it.bytes }
            val labels = entries.map { entry ->
                val sizeText = Formatter.formatShortFileSize(act, entry.bytes)
                when (entry) {
                    is CleanupEntry.ReadInLibrary ->
                        "${entry.title}\n${entry.chapterCount} chapter • $sizeText"
                    is CleanupEntry.NotInLibrary ->
                        "${entry.title}\n${entry.chapterCount} chapter • $sizeText • Tidak ada di pustaka"
                }
            }
            val initialSelection = entries.mapIndexedNotNull { idx, entry ->
                if (entry is CleanupEntry.ReadInLibrary) idx else null
            }.toIntArray()

            MaterialDialog(act).show {
                title(text = "Ditemukan $totalChapters chapter (${Formatter.formatShortFileSize(act, totalBytes)})")
                listItemsMultiChoice(
                    items = labels,
                    initialSelection = initialSelection,
                    allowEmptySelection = false
                ) { _, indices, _ ->
                    val selected = indices.map { entries[it] }
                    scope.launch {
                        val (deletedCh, deletedBytes) = withContext(Dispatchers.IO) {
                            var chCount = 0
                            var byteCount = 0L
                            for (entry in selected) {
                                when (entry) {
                                    is CleanupEntry.ReadInLibrary -> {
                                        val source = sourceManager.getOrStub(entry.manga.source)
                                        downloadManager.deleteChapters(entry.chapters, entry.manga, source)
                                    }
                                    is CleanupEntry.NotInLibrary -> {
                                        entry.mangaDir.delete()
                                    }
                                }
                                chCount += entry.chapterCount
                                byteCount += entry.bytes
                            }
                            chCount to byteCount
                        }
                        act.toast("Berhasil menghapus $deletedCh chapter (${Formatter.formatShortFileSize(act, deletedBytes)})")
                    }
                }
                positiveButton(text = "Hapus terpilih")
                negativeButton(text = "Batal")
            }
        }
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        when (requestCode) {
            DOWNLOAD_DIR ->
                if (data != null && resultCode == Activity.RESULT_OK) {
                    val context = applicationContext ?: return
                    val uri = data.data
                    val flags =
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION

                    if (uri != null) {
                        @Suppress("NewApi")
                        context.contentResolver.takePersistableUriPermission(uri, flags)
                    }

                    val file = UniFile.fromUri(context, uri)
                    preferences.downloadsDirectory().set(file.uri.toString())
                }
        }
    }

    fun predefinedDirectorySelected(selectedDir: String) {
        val path = Uri.fromFile(File(selectedDir))
        preferences.downloadsDirectory().set(path.toString())
    }

    fun customDirectorySelected(currentDir: String) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent, DOWNLOAD_DIR)
    }

    class DownloadDirectoriesDialog : DialogController() {
        private val preferences: PreferencesHelper = Injekt.get()

        override fun onCreateDialog(savedViewState: Bundle?): Dialog {
            val activity = activity!!
            val currentDir = preferences.downloadsDirectory().get()
            val externalDirs = (getExternalDirs() + File(activity.getString(R.string.custom_dir))).map(File::toString)
            val selectedIndex = externalDirs.indexOfFirst { it in currentDir }

            return MaterialDialog(activity)
                .listItemsSingleChoice(
                    items = externalDirs,
                    initialSelection = selectedIndex
                ) { _, position, text ->
                    val target = targetController as? SettingsDownloadController
                    if (position == externalDirs.lastIndex) {
                        target?.customDirectorySelected(currentDir)
                    } else {
                        target?.predefinedDirectorySelected(text.toString())
                    }
                }
        }

        private fun getExternalDirs(): List<File> {
            val defaultDir =
                Environment.getExternalStorageDirectory().absolutePath +
                    File.separator + resources?.getString(R.string.app_name) +
                    File.separator + "downloads"

            return mutableListOf(File(defaultDir)) +
                ContextCompat.getExternalFilesDirs(activity!!, "").filterNotNull()
        }
    }

    private companion object {
        const val DOWNLOAD_DIR = 104
    }
}
