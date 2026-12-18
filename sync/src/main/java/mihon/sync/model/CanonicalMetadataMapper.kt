package mihon.sync.model

import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track
import java.text.Normalizer

/**
 * Maps local Mihon [Manga] + linked [Track] entries into optional `msync-core` compatible
 * canonical metadata (`workId`, `externalIds`, `canonicalTags`) carried inside Sync v1 ops.
 *
 * All emitted fields remain optional/nullable so older Android `v0.21.3-sync.14` clients and
 * MSync Web/Desktop/HarmonyOS/iOS peers stay 100% wire-compatible in both directions.
 */
object CanonicalMetadataMapper {

    const val TRACKER_MYANIMELIST = 1L
    const val TRACKER_ANILIST = 2L
    const val TRACKER_KITSU = 3L
    const val TRACKER_MANGA_UPDATES = 7L

    private val TRAILING_COUNT_REGEX = Regex("""\s*[\(\[]\s*\d[\d.,kKmM+]*\s*[\)\]]\s*$""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
    private val MANGADEX_UUID_REGEX = Regex(
        """(?i)(?:^|/)([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(?:/|$|\?)""",
    )

    // Matches msync-canon::TagNormalizer and mihon.feature.search.TagNormalizer synonym table.
    private val TAG_SYNONYMS: Map<String, String> = buildMap {
        fun add(canonical: String, vararg aliases: String) {
            put(canonical, canonical)
            for (alias in aliases) {
                put(normalizeSlug(alias), canonical)
            }
        }
        add("action", "aksi", "laga")
        add("adventure", "petualangan", "petualang")
        add("comedy", "komedi", "humor", "lucu")
        add("drama")
        add("fantasy", "fantasi")
        add("romance", "romansa", "romantis", "percintaan")
        add("sci-fi", "scifi", "science-fiction", "fiksi-ilmiah")
        add("slice-of-life", "kehidupan-sehari-hari", "sehari-hari")
        add("horror", "horor")
        add("mystery", "misteri")
        add("psychological", "psikologis", "psikologi")
        add("supernatural", "supranatural")
        add("thriller", "tegang")
        add("suspense")
        add("tragedy", "tragedi")
        add("historical", "history", "sejarah")
        add("martial-arts", "bela-diri", "silat")
        add("school-life", "school", "sekolah", "kehidupan-sekolah")
        add("sports", "sport", "olahraga")
        add("shounen", "shonen")
        add("shoujo", "shojo")
        add("seinen")
        add("josei")
        add("isekai", "dunia-lain")
        add("reincarnation", "reinkarnasi")
        add("time-travel", "perjalanan-waktu")
        add("magic", "sihir")
        add("demons", "demon", "iblis")
        add("vampire", "vampires", "vampir")
        add("mecha", "meka", "robot")
        add("harem")
        add("reverse-harem")
        add("ecchi")
        add("boys-love", "boy-s-love", "yaoi", "shounen-ai", "bl")
        add("girls-love", "girl-s-love", "yuri", "shoujo-ai", "gl")
        add("crime", "kriminal", "kejahatan")
        add("military", "militer")
        add("medical", "medis", "kedokteran")
        add("cooking", "food", "memasak", "kuliner")
        add("music", "musik")
        add("video-games", "game", "games", "gaming")
        add("post-apocalyptic", "apocalypse", "kiamat")
        add("survival", "bertahan-hidup")
        add("monsters", "monster")
        add("oneshot", "one-shot")
        add("manhwa")
        add("manhua")
        add("webtoon", "long-strip", "web-comic", "webcomic")
        add("murim")
        add("wuxia")
        add("xianxia")
    }

    fun normalizeSlug(raw: String): String {
        val cleaned = Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .replace(TRAILING_COUNT_REGEX, "")
            .trim()
            .lowercase()
            .replace("&", " and ")
            .replace("'", "")
            .replace("\u2019", "")
        return NON_ALNUM_REGEX.replace(cleaned, "-").trim('-')
    }

    fun canonicalizeTags(rawTags: List<String>?): List<String>? {
        if (rawTags.isNullOrEmpty()) return null
        val out = LinkedHashSet<String>()
        for (raw in rawTags) {
            val slug = normalizeSlug(raw)
            if (slug.isEmpty()) continue
            out += TAG_SYNONYMS[slug] ?: slug
        }
        return out.toList().takeIf { it.isNotEmpty() }
    }

    fun extractExternalIds(mangaUrl: String, tracks: List<Track>): WireExternalIds? {
        var mal: Long? = null
        var anilist: Long? = null
        var kitsu: Long? = null
        var mangaupdates: String? = null
        val mangadex = MANGADEX_UUID_REGEX.find(mangaUrl)?.groupValues?.getOrNull(1)?.lowercase()

        for (track in tracks) {
            if (track.remoteId <= 0L) continue
            when (track.trackerId) {
                TRACKER_MYANIMELIST -> if (mal == null) mal = track.remoteId
                TRACKER_ANILIST -> if (anilist == null) anilist = track.remoteId
                TRACKER_KITSU -> if (kitsu == null) kitsu = track.remoteId
                TRACKER_MANGA_UPDATES -> if (mangaupdates == null) mangaupdates = track.remoteId.toString()
            }
        }

        val ids = WireExternalIds(
            mal = mal,
            anilist = anilist,
            mangaupdates = mangaupdates,
            mangadex = mangadex,
            kitsu = kitsu,
        )
        return ids.takeUnless { it.isEmpty() }
    }

    /**
     * Derives a deterministic anchor-based `workId` when an external tracker ID is available,
     * matching `msync-core`'s priority order (`mal` > `anilist` > `mangaupdates` > `mangadex` > `kitsu`).
     */
    fun deriveWorkId(externalIds: WireExternalIds?): String? {
        if (externalIds == null) return null
        return when {
            externalIds.mal != null -> "ext:mal:${externalIds.mal}"
            externalIds.anilist != null -> "ext:al:${externalIds.anilist}"
            !externalIds.mangaupdates.isNullOrBlank() -> "ext:mu:${externalIds.mangaupdates}"
            !externalIds.mangadex.isNullOrBlank() -> "ext:md:${externalIds.mangadex}"
            externalIds.kitsu != null -> "ext:kitsu:${externalIds.kitsu}"
            else -> null
        }
    }

    private val BRACKET_NOISE_REGEX = Regex(
        """(?i)[\(\[\{]\s*(official|colored|full\s*color|digital|uncensored|raw|scan|remastered|webtoon|manga|manhwa|manhua|colored\s*edition|official\s*colored)\s*[\)\]\}]""",
    )
    private val PUNCT_KEEP_UNICODE_REGEX = Regex("""[^\p{L}\p{N}]+""")

    fun normalizeTitleForFingerprint(raw: String): String {
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val stripped = BRACKET_NOISE_REGEX.replace(nfkc, " ")
        return PUNCT_KEEP_UNICODE_REGEX.replace(stripped, " ")
            .trim()
            .lowercase()
    }

    fun normalizeAuthorForFingerprint(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        return PUNCT_KEEP_UNICODE_REGEX.replace(nfkc, " ")
            .trim()
            .lowercase()
            .takeIf { it.isNotEmpty() }
    }

    fun buildFingerprint(manga: Manga, tracks: List<Track> = emptyList()): CanonicalWorkFingerprint? {
        val normalizedTitle = normalizeTitleForFingerprint(manga.title)
        if (normalizedTitle.isEmpty()) return null
        return CanonicalWorkFingerprint(
            normalizedTitle = normalizedTitle,
            normalizedAuthor = normalizeAuthorForFingerprint(manga.author ?: manga.artist),
            externalIds = extractExternalIds(manga.url, tracks),
            canonicalTags = canonicalizeTags(manga.genre),
        )
    }

    fun toMetadata(manga: Manga, tracks: List<Track> = emptyList()): SyncMangaMetadata {
        val externalIds = extractExternalIds(manga.url, tracks)
        val canonicalTags = canonicalizeTags(manga.genre)
        val normalizedTitle = normalizeTitleForFingerprint(manga.title)
        val fingerprint = normalizedTitle.takeIf { it.isNotEmpty() }?.let {
            CanonicalWorkFingerprint(
                normalizedTitle = it,
                normalizedAuthor = normalizeAuthorForFingerprint(manga.author ?: manga.artist),
                externalIds = externalIds,
                canonicalTags = canonicalTags,
            )
        }
        return SyncMangaMetadata(
            title = manga.title,
            thumbnailUrl = manga.thumbnailUrl,
            author = manga.author,
            artist = manga.artist,
            status = manga.status.code.toLong(),
            workId = deriveWorkId(externalIds),
            externalIds = externalIds,
            canonicalTags = canonicalTags,
            fingerprint = fingerprint,
        )
    }
}
