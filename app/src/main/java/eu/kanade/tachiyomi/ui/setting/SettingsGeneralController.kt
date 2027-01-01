package eu.kanade.tachiyomi.ui.setting

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.os.Build
import android.provider.Settings
import androidx.preference.PreferenceScreen
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.preference.asImmediateFlow
import eu.kanade.tachiyomi.util.preference.defaultValue
import eu.kanade.tachiyomi.util.preference.entriesRes
import eu.kanade.tachiyomi.util.preference.intListPreference
import eu.kanade.tachiyomi.util.preference.listPreference
import eu.kanade.tachiyomi.util.preference.onChange
import eu.kanade.tachiyomi.util.preference.onClick
import eu.kanade.tachiyomi.util.preference.preference
import eu.kanade.tachiyomi.util.preference.preferenceCategory
import eu.kanade.tachiyomi.util.preference.switchPreference
import eu.kanade.tachiyomi.util.preference.titleRes
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.system.toast
import exh.ui.lock.FingerLockPreference
import exh.ui.lock.LockPreference
import kotlinx.coroutines.flow.launchIn
import java.io.File
import java.util.Calendar
import eu.kanade.tachiyomi.data.preference.PreferenceKeys as Keys
import eu.kanade.tachiyomi.data.preference.PreferenceValues as Values

class SettingsGeneralController : SettingsController() {
    override fun setupPreferenceScreen(screen: PreferenceScreen) =
        with(screen) {
            titleRes = R.string.pref_category_general

            intListPreference {
                key = Keys.startScreen
                titleRes = R.string.pref_start_screen
                entriesRes =
                    arrayOf(
                        R.string.label_library,
                        R.string.label_recent_updates,
                        R.string.label_recent_manga,
                        R.string.browse
                    )
                entryValues = arrayOf("1", "3", "2", "4")
                defaultValue = "1"
                summary = "%s"
            }
            switchPreference {
                key = Keys.confirmExit
                titleRes = R.string.pref_confirm_exit
                defaultValue = false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                preference {
                    titleRes = R.string.pref_manage_notifications
                    onClick {
                        val intent =
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            }
                        startActivity(intent)
                    }
                }
            }

            preferenceCategory {
                titleRes = R.string.pref_category_display

                listPreference {
                    key = Keys.lang
                    titleRes = R.string.pref_language

                    val langs = mutableListOf<Pair<String, String>>()
                    langs += Pair("", "${context.getString(R.string.system_default)} (${LocaleHelper.getDisplayName("")})")
                    langs +=
                        arrayOf(
                            "ar", "bg", "bn", "ca", "cs", "de", "el", "en-US", "en-GB", "es", "fr", "he",
                            "hi", "hr", "hu", "in", "it", "ja", "ko", "lv", "ms", "nb-rNO", "nl", "pl", "pt",
                            "pt-BR", "ro", "ru", "sc", "sr", "sv", "th", "tl", "tr", "uk", "vi", "zh-rCN"
                        )
                            .map {
                                Pair(it, LocaleHelper.getDisplayName(it))
                            }
                            .sortedBy { it.second }

                    entryValues = langs.map { it.first }.toTypedArray()
                    entries = langs.map { it.second }.toTypedArray()
                    defaultValue = ""
                    summary = "%s"

                    onChange { newValue ->
                        val activity = activity ?: return@onChange false
                        val app = activity.application
                        LocaleHelper.changeLocale(newValue.toString())
                        LocaleHelper.updateConfiguration(app, app.resources.configuration)
                        activity.recreate()
                        true
                    }
                }
                listPreference {
                    key = Keys.dateFormat
                    titleRes = R.string.pref_date_format
                    entryValues = arrayOf("", "MM/dd/yy", "dd/MM/yy", "yyyy-MM-dd")

                    val currentDate = Calendar.getInstance().time
                    entries =
                        entryValues.map { value ->
                            val formattedDate = preferences.dateFormat(value.toString()).format(currentDate)
                            if (value == "") {
                                "${context.getString(R.string.system_default)} ($formattedDate)"
                            } else {
                                "$value ($formattedDate)"
                            }
                        }.toTypedArray()

                    defaultValue = ""
                    summary = "%s"
                }
                listPreference {
                    key = Keys.themeMode
                    titleRes = R.string.pref_theme_mode

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        entriesRes =
                            arrayOf(
                                R.string.theme_system,
                                R.string.theme_light,
                                R.string.theme_dark
                            )
                        entryValues =
                            arrayOf(
                                Values.ThemeMode.system.name,
                                Values.ThemeMode.light.name,
                                Values.ThemeMode.dark.name
                            )
                        defaultValue = Values.ThemeMode.system.name
                    } else {
                        entriesRes =
                            arrayOf(
                                R.string.theme_light,
                                R.string.theme_dark
                            )
                        entryValues =
                            arrayOf(
                                Values.ThemeMode.light.name,
                                Values.ThemeMode.dark.name
                            )
                        defaultValue = Values.ThemeMode.light.name
                    }

                    summary = "%s"

                    onChange {
                        activity?.recreate()
                        true
                    }
                }
                listPreference {
                    key = Keys.themeLight
                    titleRes = R.string.pref_theme_light
                    entriesRes =
                        arrayOf(
                            R.string.theme_light_default,
                            R.string.theme_light_blue,
                            R.string.theme_smoothie,
                            R.string.theme_fumo,
                            R.string.theme_custom
                        )
                    entryValues =
                        arrayOf(
                            Values.LightThemeVariant.default.name,
                            Values.LightThemeVariant.blue.name,
                            Values.LightThemeVariant.smoothie.name,
                            Values.LightThemeVariant.fumo.name,
                            Values.LightThemeVariant.custom.name
                        )
                    defaultValue = Values.LightThemeVariant.default.name
                    summary = "%s"

                    preferences.themeMode().asImmediateFlow { isVisible = it != Values.ThemeMode.dark }
                        .launchIn(scope)

                    onChange { newValue ->
                        if (newValue == Values.LightThemeVariant.custom.name) {
                            openCustomBackgroundPicker()
                        } else if (preferences.themeMode().get() != Values.ThemeMode.dark) {
                            activity?.recreate()
                        }
                        true
                    }
                }
                listPreference {
                    key = Keys.themeDark
                    titleRes = R.string.pref_theme_dark
                    entriesRes =
                        arrayOf(
                            R.string.theme_dark_default,
                            R.string.theme_dark_blue,
                            R.string.theme_dark_amoled,
                            R.string.theme_dark_red,
                            R.string.theme_custom
                        )
                    entryValues =
                        arrayOf(
                            Values.DarkThemeVariant.default.name,
                            Values.DarkThemeVariant.blue.name,
                            Values.DarkThemeVariant.amoled.name,
                            Values.DarkThemeVariant.red.name,
                            Values.DarkThemeVariant.custom.name
                        )
                    defaultValue = Values.DarkThemeVariant.default.name
                    summary = "%s"

                    preferences.themeMode().asImmediateFlow { isVisible = it != Values.ThemeMode.light }
                        .launchIn(scope)

                    onChange { newValue ->
                        if (newValue == Values.DarkThemeVariant.custom.name) {
                            openCustomBackgroundPicker()
                        } else if (preferences.themeMode().get() != Values.ThemeMode.light) {
                            activity?.recreate()
                        }
                        true
                    }
                }
            }

            // --> EXH
            switchPreference {
                key = Keys.eh_expandFilters
                title = "Expand all search filters by default"
                defaultValue = false
            }

            switchPreference {
                key = Keys.eh_autoSolveCaptchas
                title = "Automatically solve captcha"
                summary =
                    "Use HIGHLY EXPERIMENTAL automatic ReCAPTCHA solver. Will be grayed out if unsupported by your device."
                defaultValue = false
            }

            preferenceCategory {
                title = "Application lock"

                LockPreference(context).apply {
                    key = "pref_app_lock" // Not persistent so use random key
                    isPersistent = false

                    addPreference(this)
                }

                FingerLockPreference(context).apply {
                    key = "pref_lock_finger" // Not persistent so use random key
                    isPersistent = false

                    addPreference(this)

                    // Call after addPreference
                    dependency = "pref_app_lock"
                }

                switchPreference {
                    key = Keys.eh_lock_manually

                    title = "Lock manually only"
                    summary =
                        "Disable automatic app locking. The app can still be locked manually by long-pressing the three-lines/back button in the top left corner."
                    defaultValue = false
                }
                switchPreference {
                    key = Keys.secureScreen
                    title = "Enable Secure Screen"
                    defaultValue = false
                }
                switchPreference {
                    key = Keys.hideNotificationContent
                    titleRes = R.string.hide_notification_content
                    defaultValue = false
                }
            }
            // <-- EXH
        }

    private fun openCustomBackgroundPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        startActivityForResult(intent, REQUEST_PICK_BACKGROUND)
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        if (requestCode == REQUEST_PICK_BACKGROUND && resultCode == Activity.RESULT_OK) {
            val sourceUri = data?.data ?: return
            val ctx = activity ?: return
            try {
                val mime = ctx.contentResolver.getType(sourceUri)
                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"
                val fileName = "$CUSTOM_BG_PREFIX.$ext"
                val savedUri = copyBackgroundToDownloads(ctx, sourceUri, fileName)
                preferences.customBackgroundUri().set(savedUri.toString())
                ctx.toast(R.string.theme_custom_saved)
                ctx.recreate()
            } catch (_: Exception) {
                ctx.toast(R.string.theme_custom_failed)
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun copyBackgroundToDownloads(
        ctx: Activity,
        sourceUri: Uri,
        fileName: String
    ): Uri {
        val downloadsDir = try {
            UniFile.fromUri(ctx, Uri.parse(preferences.downloadsDirectory().get()))
        } catch (_: Exception) {
            null
        }

        if (downloadsDir != null && downloadsDir.exists() && downloadsDir.canWrite()) {
            DiskUtil.createNoMediaFile(downloadsDir, ctx)
            downloadsDir.listFiles()
                ?.filter { it.name?.startsWith(CUSTOM_BG_PREFIX) == true }
                ?.forEach { it.delete() }

            val destFile = downloadsDir.createFile(fileName)
            if (destFile != null) {
                ctx.contentResolver.openInputStream(sourceUri)?.use { src ->
                    destFile.openOutputStream().use { dst ->
                        src.copyTo(dst, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Cannot open selected image")
                return destFile.uri
            }
        }

        // Fallback to app private storage so deleting original image still won't break background
        ctx.filesDir.listFiles()
            ?.filter { it.name.startsWith(CUSTOM_BG_PREFIX) }
            ?.forEach { it.delete() }
        val fallback = File(ctx.filesDir, fileName)
        ctx.contentResolver.openInputStream(sourceUri)?.use { src ->
            fallback.outputStream().use { dst ->
                src.copyTo(dst, bufferSize = 64 * 1024)
            }
        } ?: throw IllegalStateException("Cannot open selected image")
        return Uri.fromFile(fallback)
    }

    companion object {
        private const val REQUEST_PICK_BACKGROUND = 4021
        private const val CUSTOM_BG_PREFIX = "custom_background"
    }
}
