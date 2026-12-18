package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import uy.kohesive.injekt.injectLazy

/**
 * This class is used to provide the directories where the downloads should be saved.
 * It uses the following path scheme: /<root downloads dir>/<source name>/<manga>/<chapter>
 *
 * @param context the application context.
 */
class DownloadProvider(private val context: Context) {
    private val preferences: PreferencesHelper by injectLazy()

    private val scope = CoroutineScope(Job() + Dispatchers.Main)

    /**
     * The root directory for downloads.
     */
    private var downloadsDir =
        preferences.downloadsDirectory().get().let {
            val dir = UniFile.fromUri(context, it.toUri())
            DiskUtil.createNoMediaFile(dir, context)
            dir
        }

    init {
        preferences.downloadsDirectory().asFlow()
            .onEach { downloadsDir = UniFile.fromUri(context, it.toUri()) }
            .launchIn(scope)
    }

    internal fun getMangaDir(
        manga: Manga,
        source: Source
    ): UniFile {
        try {
            return downloadsDir
                .createDirectory(getSourceDirName(source))
                .createDirectory(getMangaDirName(manga))
        } catch (_: NullPointerException) {
            throw Exception(context.getString(R.string.invalid_download_dir))
        }
    }

    fun findSourceDir(source: Source): UniFile? {
        return findSourceDirs(source).firstOrNull()
    }

    fun findSourceDirs(source: Source): List<UniFile> {
        return listOf(downloadsDir).findChildren(getValidSourceDirNames(source))
    }

    fun findMangaDir(
        manga: Manga,
        source: Source
    ): UniFile? {
        return findMangaDirs(manga, source).firstOrNull()
    }

    fun findMangaDirs(
        manga: Manga,
        source: Source
    ): List<UniFile> {
        return findSourceDirs(source).findChildren(getValidMangaDirNames(manga))
    }

    fun findChapterDir(
        chapter: Chapter,
        manga: Manga,
        source: Source
    ): UniFile? {
        return findMangaDirs(manga, source).findChildren(getValidChapterDirNames(chapter)).firstOrNull()
    }

    fun findChapterDirs(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source
    ): List<UniFile> {
        val mangaDirs = findMangaDirs(manga, source)
        if (mangaDirs.isEmpty()) return emptyList()

        val chapterDirs = mutableMapOf<String, UniFile>()
        mangaDirs.forEach { dir ->
            dir.listFiles().orEmpty().forEach { file ->
                file.name?.let { chapterDirs.putIfAbsent(it, file) }
            }
        }
        return chapters.mapNotNull { chapter ->
            getValidChapterDirNames(chapter).firstNotNullOfOrNull { chapterDirs[it] }
        }
    }

    private fun List<UniFile>.findChildren(names: List<String>): List<UniFile> {
        val wanted = names.distinct()
        return flatMap { dir ->
            if (wanted.size == 1) {
                listOfNotNull(dir.findFile(wanted.single()))
            } else {
                val children = dir.listFiles().orEmpty().associateBy { it.name }
                wanted.mapNotNull { children[it] }
            }
        }.sortedBy { wanted.indexOf(it.name) }
    }

    fun getSourceDirName(source: Source, disallowNonAscii: Boolean = preferences.disallowNonAsciiFilenames().get()): String {
        return DiskUtil.buildValidFilename(source.toString(), disallowNonAscii = disallowNonAscii)
    }

    fun getValidSourceDirNames(source: Source): List<String> {
        return listOf(
            getSourceDirName(source, true),
            getSourceDirName(source, false)
        )
    }

    fun getMangaDirName(manga: Manga, disallowNonAscii: Boolean = preferences.disallowNonAsciiFilenames().get()): String {
        return DiskUtil.buildValidFilename(manga.title, disallowNonAscii = disallowNonAscii)
    }

    fun getValidMangaDirNames(manga: Manga): List<String> {
        return listOf(
            getMangaDirName(manga, true),
            getMangaDirName(manga, false)
        )
    }

    fun getChapterDirName(chapter: Chapter, disallowNonAscii: Boolean = preferences.disallowNonAsciiFilenames().get()): String {
        return DiskUtil.buildValidFilename(
            when {
                chapter.scanlator != null -> "${chapter.scanlator}_${chapter.name}"
                else -> chapter.name
            },
            disallowNonAscii = disallowNonAscii
        )
    }

    fun getValidChapterDirNames(chapter: Chapter): List<String> {
        val baseNames = listOfNotNull(
            getChapterDirName(chapter, true),
            getChapterDirName(chapter, false),
            DiskUtil.buildValidFilename(chapter.name),
            if (chapter.scanlator == null) {
                DiskUtil.buildValidFilename("_${chapter.name}")
            } else {
                null
            }
        ).distinct()
        return baseNames.flatMap { name ->
            listOf("$name.cbz", name, "$name.zip")
        }
    }
}
