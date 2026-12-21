package app.kultr.dl.data

import android.content.Context
import androidx.core.content.edit
import app.kultr.dl.BuildConfig
import app.kultr.dl.core.util.Announcement

/** One version's notes, as written for its release page. */
data class VersionNotes(val version: String, val markdown: String)

/**
 * What changed in every version, from the release notes bundled with the app
 * (the same ones the release page shows), and which of them this person has
 * not seen yet.
 */
class UpdateLog(private val context: Context) {
    private val prefs = context.getSharedPreferences("kultrdl.ui", Context.MODE_PRIVATE)

    /** Every version up to this one, newest first. */
    val all: List<VersionNotes> by lazy {
        val names = runCatching { context.assets.list(DIR) }.getOrNull().orEmpty()
        names.mapNotNull { name ->
            val version = name.removeSuffix(".md").removePrefix("v")
            if (Announcement.compareVersions(version, BuildConfig.VERSION_NAME) > 0) return@mapNotNull null
            runCatching { context.assets.open("$DIR/$name").use { it.readBytes().decodeToString() } }.getOrNull()?.let { VersionNotes(version, it) }
        }.sortedWith { a, b -> Announcement.compareVersions(b.version, a.version) }
    }

    /**
     * The versions to tell about on this start: every one since the version
     * last opened. A fresh install has nothing to catch up on; an update from
     * before KultrDL kept track (1.5.0 and older) hears about this version.
     */
    fun unseen(): List<VersionNotes> {
        val last = prefs.getString(KEY, null)
        return when {
            last != null -> all.filter { Announcement.compareVersions(it.version, last) > 0 }
            updated() -> all.take(1)
            else -> emptyList()
        }.also { if (last != BuildConfig.VERSION_NAME) prefs.edit { putString(KEY, BuildConfig.VERSION_NAME) } }
    }

    /** Whether KultrDL was installed over an earlier one on this phone. */
    private fun updated(): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.lastUpdateTime > info.firstInstallTime
    }.getOrDefault(false)

    private companion object {
        const val DIR = "release-notes"
        const val KEY = "whatsNew.lastSeen"
    }
}
