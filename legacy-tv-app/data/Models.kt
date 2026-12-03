package com.janparma.marquee.data

import org.json.JSONObject

data class Profile(
    val id: String,
    val name: String,
    val color: String,
    val prefs: JSONObject,
    val stremio: JSONObject?
) {
    companion object {
        fun from(o: JSONObject) = Profile(
            o.str("id"), o.str("name"), o.optString("color", "#e5383b"),
            o.optJSONObject("prefs") ?: JSONObject(), o.optJSONObject("stremio")
        )
    }
}

data class Addon(val url: String, val manifest: JSONObject) {
    val name: String get() = manifest.optString("name", manifest.optString("id"))
    val base: String get() = url.replace(Regex("/manifest\\.json(\\?.*)?$"), "")
}

data class HomeRow(
    val id: String,
    val kind: String,
    val title: String,
    val config: JSONObject,
    val position: Int,
    val enabled: Boolean
) {
    companion object {
        fun from(o: JSONObject) = HomeRow(
            o.str("id"), o.str("kind"), o.str("title"), o.optJSONObject("config") ?: JSONObject(),
            o.optInt("position"), o.optBoolean("enabled", true)
        )
    }
}

/** A poster on a shelf. For TMDB-sourced items the IMDb id is looked up when opened. */
data class Item(
    val id: String,
    val type: String,
    val name: String,
    val poster: String = "",
    val background: String = "",
    val tmdbId: Int = 0,
    val subtitle: String = "",
    val progress: Float = 0f,
    val release: String = "",
    /** Quality badge, e.g. "4K", or a warning like "Cam quality only". */
    val badge: String = ""
)

data class Video(
    val id: String,
    val season: Int,
    val episode: Int,
    val title: String,
    val overview: String,
    val thumbnail: String,
    val released: String
)

data class Meta(
    val id: String,
    val type: String,
    val name: String,
    val poster: String,
    val background: String,
    val logo: String,
    val description: String,
    val year: String,
    val runtime: String,
    val genres: List<String>,
    val rating: String,
    val videos: List<Video>
)

data class Stream(
    val addon: String,
    val name: String,
    val title: String,
    val url: String,
    val infoHash: String,
    val externalUrl: String,
    val filename: String,
    val bingeGroup: String,
    val headers: JSONObject?
)

data class LibItem(
    val itemId: String,
    val type: String,
    val name: String,
    val poster: String,
    val background: String,
    val inLibrary: Boolean,
    val videoId: String?,
    val positionMs: Long,
    val durationMs: Long,
    val watched: List<String>,
    val lastWatched: String?
) {
    val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    fun toJson(profileId: String): JSONObject = JSONObject()
        .put("profile_id", profileId).put("item_id", itemId).put("type", type).put("name", name)
        .put("poster", poster).put("background", background).put("in_library", inLibrary)
        .put("video_id", videoId ?: JSONObject.NULL).put("position_ms", positionMs).put("duration_ms", durationMs)
        .put("watched", org.json.JSONArray(watched)).put("last_watched", lastWatched ?: JSONObject.NULL)
        .put("updated_at", java.time.Instant.now().toString())

    companion object {
        fun from(o: JSONObject) = LibItem(
            o.str("item_id"), o.str("type"), o.str("name"), o.str("poster"), o.str("background"),
            o.optBoolean("in_library"), o.str("video_id").ifEmpty { null },
            o.optLong("position_ms"), o.optLong("duration_ms"),
            o.optJSONArray("watched")?.strings() ?: emptyList(), o.str("last_watched").ifEmpty { null }
        )
    }
}

/** Sharper artwork: Stremio stores small posters, so ask for bigger posters and real backdrops. */
fun bigPoster(u: String) = u.replace("/poster/small/", "/poster/medium/")
fun backdropFor(id: String, background: String, poster: String, size: String = "large"): String =
    if (Regex("^tt\\d+").containsMatchIn(id)) "https://images.metahub.space/background/$size/${id.substringBefore(":")}/img"
    else background.ifEmpty { bigPoster(poster) }

/** Skip segments for one episode, in milliseconds. end = -1 means "until the end of the file". */
data class Segment(val kind: String, val startMs: Long, val endMs: Long)
