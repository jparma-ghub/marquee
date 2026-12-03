package com.janparma.marquee.data

import org.json.JSONObject

/** Reads a stream's name and filename, compares it with what this TV can decode, and decides which player to use. */
object Codec {
    enum class Level { OK, CONVERT, WARN, HANDOFF, CAM, NO }
    data class Verdict(val level: Level, val badges: List<String>, val message: String, val tier: Int = 0)

    lateinit var caps: JSONObject

    fun analyse(s: Stream): Verdict {
        val t = listOf(s.name, s.title, s.filename).joinToString(" ")
        fun has(re: String) = Regex(re, RegexOption.IGNORE_CASE).containsMatchIn(t)
        val res = when { has("2160p|\\b4k\\b|uhd") -> "4K"; has("1080p") -> "1080p"; has("720p") -> "720p"; else -> "" }
        val hevc = has("hevc|x265|h\\.?265"); val av1 = has("\\bav1\\b"); val h264 = has("x264|h\\.?264|\\bavc\\b")
        val dv = has("\\bdv\\b|dovi|dolby.?vision"); val hdr = has("hdr"); val tenBit = has("10.?bit") || hdr || dv
        val remux = has("remux"); val dts = has("\\bdts"); val truehd = has("truehd"); val atmos = has("atmos"); val eac3 = has("ddp|dd\\+|e-?ac-?3")
        val tier = Availability.tier(t)
        val isCam = Availability.CAM.containsMatchIn(t)
        val badges = listOfNotNull("CAM".takeIf { isCam }, res.ifEmpty { if (tier == 3) "2K" else null }, "HEVC".takeIf { hevc }, "AV1".takeIf { av1 }, "H.264".takeIf { h264 },
            "HDR".takeIf { hdr }, "Dolby Vision".takeIf { dv }, "DTS".takeIf { dts }, "TrueHD".takeIf { truehd },
            "Atmos".takeIf { atmos }, "DD+".takeIf { eac3 })

        if (s.url.isEmpty() && s.infoHash.isNotEmpty()) return Verdict(Level.NO, badges, "Torrent link. Marquee plays direct links, so pick a debrid stream instead.")
        if (s.url.isEmpty()) return Verdict(Level.NO, badges, if (s.externalUrl.isNotEmpty()) "Opens in another app or website" else "No playable link")
        if (isCam) return Verdict(Level.CAM, badges, "Recorded in a cinema. Picture and sound will be poor")

        val pass = caps.optJSONObject("passthrough") ?: JSONObject()
        val notes = mutableListOf<String>()
        var level = Level.OK
        if (av1 && !caps.optBoolean("av1")) { level = Level.HANDOFF; notes += "Your TV has no AV1 decoder, so this opens in the backup player" }
        if (hevc && !caps.optBoolean("hevc")) { level = Level.HANDOFF; notes += "Your TV can't decode this HEVC file, so this opens in the backup player" }
        if (hevc && tenBit && !caps.optBoolean("hevc10")) { level = Level.HANDOFF; notes += "Your TV can't decode 10-bit HEVC, so this opens in the backup player" }
        if (dv && !caps.optBoolean("dv")) {
            if (hdr) notes += "Plays as HDR10 (your TV doesn't do Dolby Vision)"
            else { notes += "Dolby Vision only: colours may look green or purple here, an HDR stream is safer"; if (level == Level.OK) level = Level.WARN }
        }
        val audio = when { truehd -> "truehd"; dts -> "dts"; else -> null }
        if (audio != null && !pass.optBoolean(audio) && level != Level.HANDOFF) {
            if (level == Level.OK) level = Level.CONVERT
            notes += "${if (audio == "dts") "DTS" else "TrueHD"} audio is converted on the fly so you get sound"
        }
        if (remux && res == "4K") notes += "Very large file, needs fast internet"
        if (tier < 2) notes += if (tier == 1) "Only 720p" else "Quality not stated, may be low"
        return Verdict(level, badges, notes.joinToString(". ").ifEmpty { "Plays in the built-in player" }, tier)
    }

    fun rank(l: Level) = when (l) { Level.OK -> 0; Level.CONVERT -> 1; Level.WARN -> 2; Level.HANDOFF -> 3; Level.CAM -> 4; Level.NO -> 5 }

    /** Best picture first (4K, 2K, 1080p), then what plays most smoothly; cam copies and dead links last. */
    val order: Comparator<Verdict> = compareBy<Verdict>({ if (it.level == Level.CAM || it.level == Level.NO) 1 else 0 }, { -it.tier }, { rank(it.level) })
}
