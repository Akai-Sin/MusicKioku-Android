package io.github.akaisin.musickioku

// Palette subset of the original desktop presets. Dynamic shaders, fonts and animations
// are deliberately not claimed as ported. Non-static accents use a workspace fallback.
data class ThemePalette(val id: String, val name: String, val accent: Long, val background: Long, val muted: Long, val radius: Int) {
    val panel: Long get() = 0xff000000L or ((0..2).fold(0L) { v, channel ->
        val shift = channel * 8
        v or (((((background shr shift) and 255L) * 90 + 2550) / 100) shl shift)
    })
    fun accentFor(workspace: String): Long = if (accent != 0L) accent else if (workspace == "Spotify") 0xff1ed760L else 0xffff3048L
}
object ThemeCatalog {
    val all = listOf(
        ThemePalette("classic", "Classic", 0xffff3048L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("apple-music", "Apple Music", 0xfffa586aL, 0xff000000L, 0xffb2acbaL, 6),
        ThemePalette("apple-music-v3", "Apple Music Refine", 0x00000000L, 0xff000000L, 0xffb2acbaL, 16),
        ThemePalette("ad-nextgen", "AppleTify", 0xfffa243cL, 0xff000000L, 0xff8c8c8cL, 16),
        ThemePalette("wolfthee-theme-bytm", "Better-YTM", 0xffffffffL, 0xff030303L, 0xffbcbcbcL, 6),
        ThemePalette("burn", "Burn", 0xffffffffL, 0xff0c0a0eL, 0xffa3a3a3L, 14),
        ThemePalette("clarity-theme", "Clarity", 0xff1db954L, 0xff0c0a0eL, 0xffb3b3b3L, 20),
        ThemePalette("colorful-vocals", "Colorful Vocals", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("darky", "Darky", 0xfffa586aL, 0xff000000L, 0xffb2acbaL, 24),
        ThemePalette("dynamic-background", "Dynamic Background", 0xffffffffL, 0xff0c0a0eL, 0xffb3b3b3L, 24),
        ThemePalette("thejosueps-equal-tweaks-id", "EqualTweaks", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 10),
        ThemePalette("eblp", "Even Better Lyrics Plus", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("expressive", "Expressive", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 12),
        ThemePalette("fluent", "Fluent", 0x00000000L, 0xff202020L, 0xffc5c5c5L, 8),
        ThemePalette("glassy-blur", "Glassy Blur", 0xffffffffL, 0xff0c0a0eL, 0xffb3b3b3L, 24),
        ThemePalette("lucid", "Lucid", 0xffffffffL, 0xff0c0a0eL, 0xffb2acbaL, 24),
        ThemePalette("lyric-glow", "Lyric Glow", 0xff67d9ffL, 0xff09090bL, 0xffa8a8a8L, 10),
        ThemePalette("material3", "Material 3", 0xffffb4a9L, 0xff1a1110L, 0xffd8c2bfL, 14),
        ThemePalette("minimal", "Minimal", 0xffffffffL, 0xff0c0a0eL, 0xffa3a3a3L, 14),
        ThemePalette("minimalism-music", "Minimalism Music", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("modern-player", "ModernPlayer", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("opacity-based-karaoke", "Opacity Based Karaoke", 0xffffffffL, 0xff0c0a0eL, 0xffa3a3a3L, 14),
        ThemePalette("recover-theme", "reCover", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("spicy-for-ytm", "Spicy for YouTube Music", 0xffffffffL, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("spinning-record", "Spinning Record", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("spotifont", "Spotifont", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("spotlight", "Spotlight", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("sustain", "Sustain", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("youtube-tv-theme", "YouTube TV", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
        ThemePalette("ytm-rs", "ytm-rs", 0x00000000L, 0xff0c0a0eL, 0xffb2acbaL, 14),
    )
    fun byId(id: String): ThemePalette = all.firstOrNull { it.id == id } ?: all.first()
}
