package app.kultr.dl.core.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One announcement from evropiani.com/announcements.json: news for the people
 * using the K apps (a new app, an update worth getting) that reaches apps
 * already installed, without an update. The format is described in
 * ANNOUNCEMENTS.md in the Kultr_Website repository; every K app reads it
 * the same way.
 */
data class Announcement(
    /** Never reused: once closed, an id stays closed on that device, even if its text changes. */
    val id: String,
    val title: String,
    val body: String = "",
    /** Where the button goes; no button without one. */
    val link: String? = null,
    /** The button's label, "Open" without one. */
    val button: String? = null,
    /** The apps it is for ("KultrDL", "Kultr" …); null for every app. */
    val apps: List<String>? = null,
    /** "ios", "android", "web" or "desktop"; null for all of them. */
    val platforms: List<String>? = null,
    /** Only from this version on. */
    val versionFrom: String? = null,
    /** Only on versions lower than this. */
    val versionBelow: String? = null,
) {
    /** Whether it is meant for [app] on [platform] at [version]. */
    fun fits(app: String, platform: String, version: String): Boolean {
        fun listed(names: List<String>?, name: String) = names == null || names.any { it.equals(name, ignoreCase = true) }
        if (!listed(apps, app) || !listed(platforms, platform)) return false
        if (versionFrom != null && compareVersions(version, versionFrom) < 0) return false
        if (versionBelow != null && compareVersions(version, versionBelow) >= 0) return false
        return true
    }

    companion object {
        /**
         * Where the file is read, in order: evropiani.com, and kultr.cc when
         * that can't answer. Both hold the same file with the same ids, so
         * nothing shows twice.
         */
        val ADDRESSES = listOf("https://evropiani.com/announcements.json", "https://kultr.cc/announcements.json")

        private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

        /** -1, 0 or 1, comparing "1.5.2" with "1.6" number by number; a missing number counts as 0. */
        fun compareVersions(a: String, b: String): Int {
            val x = numbers(a)
            val y = numbers(b)
            for (i in 0 until maxOf(x.size, y.size)) {
                val left = x.getOrElse(i) { 0L }
                val right = y.getOrElse(i) { 0L }
                if (left != right) return if (left < right) -1 else 1
            }
            return 0
        }

        /** "v1.6.0" → [1, 6, 0]. */
        private fun numbers(version: String): List<Long> =
            version.split('.').filter { it.isNotEmpty() }.map { part ->
                part.dropWhile { it !in '0'..'9' }.takeWhile { it in '0'..'9' }.toLongOrNull() ?: 0L
            }

        /**
         * The announcements in [text], in its order. One without an id or a
         * title is left out, and so is anything that isn't an object; null
         * when [text] isn't JSON at all.
         */
        fun parse(text: String): List<Announcement>? {
            val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return null
            val items: List<JsonElement> = when (root) {
                is JsonObject -> root["announcements"] as? JsonArray ?: emptyList()
                is JsonArray -> root
                else -> emptyList()
            }
            return items.mapNotNull { item ->
                val fields = item as? JsonObject ?: return@mapNotNull null
                fun word(element: JsonElement?): String? =
                    (element as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.trim()?.ifEmpty { null }
                fun text(key: String): String? = word(fields[key])
                // A list, or one name on its own; an empty list means everyone.
                fun names(key: String): List<String>? {
                    text(key)?.let { return listOf(it) }
                    return (fields[key] as? JsonArray).orEmpty().mapNotNull { word(it) }.ifEmpty { null }
                }
                val id = text("id") ?: return@mapNotNull null
                val title = text("title") ?: return@mapNotNull null
                Announcement(
                    id = id,
                    title = title,
                    body = text("body").orEmpty(),
                    link = text("link")?.takeIf { SCHEME.containsMatchIn(it) },
                    button = text("button"),
                    apps = names("apps"),
                    platforms = names("platforms"),
                    versionFrom = text("versionFrom"),
                    versionBelow = text("versionBelow"),
                )
            }
        }

        /**
         * The announcements from the first of [addresses] that answers with a
         * usable file. [get] gives a file's text, or null when the address
         * can't be reached or answers with an error; that one, and one that
         * sends something that isn't JSON, is passed over for the next. Null
         * when none works.
         */
        fun load(addresses: List<String> = ADDRESSES, get: (String) -> String?): List<Announcement>? =
            addresses.firstNotNullOfOrNull { address -> get(address)?.let { parse(it) } }

        /** The ones [app] on [platform] at [version] should show, in order, leaving out [closed]. */
        fun waiting(all: List<Announcement>, closed: Set<String>, app: String, platform: String, version: String) =
            all.filter { it.id !in closed && it.fits(app, platform, version) }
    }
}
