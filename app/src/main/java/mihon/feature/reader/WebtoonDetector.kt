package mihon.feature.reader

/**
 * Pure aspect-ratio and metadata heuristics for automatic webtoon (Long Strip) detection.
 */
object WebtoonDetector {

    // Standard manga pages are ~1.38-1.60; sliced webtoon strips are commonly 1.85-2.0+ (e.g. 720x1440)
    private const val TALL_PAGE_RATIO = 1.85f
    private const val EXTREME_STRIP_RATIO = 2.4f

    private val WEBTOON_GENRE_HINTS = setOf(
        "webtoon",
        "webtoons",
        "long strip",
        "long-strip",
        "web comic",
        "webcomic",
        "vertical",
        "scrolling",
        "manhwa",
        "manhua",
    )

    fun isWebtoonPageDimensions(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        return (height.toFloat() / width.toFloat()) >= TALL_PAGE_RATIO
    }

    /**
     * Returns true when sampled page dimensions indicate a vertical webtoon strip:
     * - Either at least 2 sampled pages have aspect ratio >= 1.85, OR
     * - Any sampled page has an unmistakably tall strip ratio >= 2.4.
     */
    fun shouldAutoSwitchToWebtoon(sampledDimensions: List<Pair<Int, Int>>): Boolean {
        if (sampledDimensions.isEmpty()) return false
        var tallCount = 0
        for ((width, height) in sampledDimensions) {
            if (width <= 0 || height <= 0) continue
            val ratio = height.toFloat() / width.toFloat()
            if (ratio >= EXTREME_STRIP_RATIO) return true
            if (ratio >= TALL_PAGE_RATIO) {
                tallCount++
                if (tallCount >= 2) return true
            }
        }
        return false
    }

    fun hasWebtoonMetadataHint(genres: List<String>?): Boolean {
        if (genres.isNullOrEmpty()) return false
        return genres.any { raw ->
            val normalized = raw.trim().lowercase()
            normalized in WEBTOON_GENRE_HINTS ||
                normalized.contains("webtoon") ||
                normalized.contains("long strip") ||
                normalized.contains("long-strip")
        }
    }
}
