package mihon.feature.manga

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import mihon.feature.discovery.ReadingTasteEngine
import org.junit.jupiter.api.Test

class CoverThemeAndRecommendationsTest {

    @Test
    fun `CoverThemeExtractor picks vivid dominant accent and ignores grayscale`() {
        val grayscale = IntArray(64) { 0xFF808080.toInt() }
        CoverThemeExtractor.extractAccentArgb(grayscale).shouldBeNull()

        val crimson = IntArray(64) { 0xFFD93848.toInt() }
        val extracted = CoverThemeExtractor.extractAccentArgb(crimson).shouldNotBeNull()
        val r = (extracted ushr 16) and 0xFF
        val g = (extracted ushr 8) and 0xFF
        val b = extracted and 0xFF
        (r > 180 && g < 100 && b < 110) shouldBe true
    }

    @Test
    fun `CoverThemeExtractor synthesizes full MaterialKolor Expressive scheme with AMOLED and error preservation`() {
        val crimsonSeed = 0xFFD93848.toInt()
        val baseDark = darkColorScheme()
        val baseLight = lightColorScheme()

        val darkScheme = CoverThemeExtractor.applyAccentToScheme(baseDark, crimsonSeed, isAmoled = false)
        val amoledScheme = CoverThemeExtractor.applyAccentToScheme(baseDark, crimsonSeed, isAmoled = true)
        val lightScheme = CoverThemeExtractor.applyAccentToScheme(baseLight, crimsonSeed, isAmoled = true)

        // Full tonal palette synthesis updates primary, secondary, tertiary, and surface containers
        darkScheme.primary shouldNotBe baseDark.primary
        darkScheme.secondary shouldNotBe baseDark.secondary
        darkScheme.tertiary shouldNotBe baseDark.tertiary
        darkScheme.surfaceContainer shouldNotBe baseDark.surfaceContainer

        // Polarity & AMOLED pure-black preservation
        (darkScheme.surface.luminance() < 0.25f) shouldBe true
        (lightScheme.surface.luminance() > 0.75f) shouldBe true
        amoledScheme.background shouldBe Color.Black
        amoledScheme.surface shouldBe Color.Black
        // Light mode never turns black even if AMOLED flag is true
        lightScheme.background shouldNotBe Color.Black

        // Semantic error roles remain intact
        darkScheme.error shouldBe baseDark.error
        amoledScheme.error shouldBe baseDark.error
        lightScheme.error shouldBe baseLight.error
    }

    @Test
    fun `MangaRecommendationsService parses AniList GraphQL response cleanly`() {
        val sampleJson = """
            {
              "data": {
                "Media": {
                  "recommendations": {
                    "nodes": [
                      {
                        "rating": 42,
                        "mediaRecommendation": {
                          "id": 30002,
                          "title": { "romaji": "Berserk", "english": "Berserk", "native": "ベルセルク" },
                          "coverImage": { "large": "https://img/berserk.jpg", "medium": "https://img/berserk_m.jpg" },
                          "meanScore": 93
                        }
                      },
                      {
                        "rating": 20,
                        "mediaRecommendation": {
                          "id": 30642,
                          "title": { "romaji": "Vinland Saga", "english": null, "native": "ヴィンランド・サガ" },
                          "coverImage": { "large": null, "medium": "https://img/vinland.jpg" },
                          "meanScore": 89
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val recs = MangaRecommendationsService.parseRecommendationsResponse(sampleJson, excludeTitle = "Vagabond")
        recs shouldHaveSize 2
        recs[0].title shouldBe "Berserk"
        recs[0].coverUrl shouldBe "https://img/berserk.jpg"
        recs[0].meanScore shouldBe 93
        recs[1].title shouldBe "Vinland Saga"
        recs[1].coverUrl shouldBe "https://img/vinland.jpg"
    }

    @Test
    fun `MangaRecommendationsService genre and trending payloads enforce SFW isAdult false`() {
        val genrePayload = MangaRecommendationsService.buildGenreDiscoveryPayload(
            genres = listOf("Action", "Fantasy"),
            sort = "SCORE_DESC",
            perPage = 15,
        )
        genrePayload.contains("isAdult: false") shouldBe true
        genrePayload.contains("\"Action\"") shouldBe true
        genrePayload.contains("\"Fantasy\"") shouldBe true

        val trendingPayload = MangaRecommendationsService.buildTrendingDiscoveryPayload(perPage = 12)
        trendingPayload.contains("isAdult: false") shouldBe true
        trendingPayload.contains("TRENDING_DESC") shouldBe true
    }

    @Test
    fun `MangaRecommendationsService parses Page media, skips adult items, and deduplicates library titles`() {
        val sampleJson = """
            {
              "data": {
                "Page": {
                  "media": [
                    {
                      "id": 1001,
                      "isAdult": false,
                      "format": "MANGA",
                      "genres": ["Action", "Fantasy"],
                      "title": { "romaji": "Omniscient Reader's Viewpoint", "english": "Omniscient Reader" },
                      "coverImage": { "large": "https://img/orv.jpg" },
                      "meanScore": 87
                    },
                    {
                      "id": 1002,
                      "isAdult": true,
                      "format": "MANGA",
                      "genres": ["Romance", "Hentai"],
                      "title": { "romaji": "Adult Blocked", "english": "Adult Blocked" },
                      "coverImage": { "large": "https://img/adult.jpg" },
                      "meanScore": 70
                    },
                    {
                      "id": 1003,
                      "isAdult": false,
                      "format": "MANGA",
                      "genres": ["Adventure", "Fantasy"],
                      "title": { "romaji": "Frieren: Beyond Journey's End", "english": "Frieren: Beyond Journey's End" },
                      "coverImage": { "large": "https://img/frieren.jpg" },
                      "meanScore": 90
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val alreadyInLibrary = setOf(
            ReadingTasteEngine.normalizeTitleForDedup("Frieren - Beyond Journey's End!"),
        )
        val results = MangaRecommendationsService.parsePageMediaResponse(
            responseBody = sampleJson,
            excludeNormalizedTitles = alreadyInLibrary,
        )

        results shouldHaveSize 1
        results[0].id shouldBe 1001L
        results[0].title shouldBe "Omniscient Reader"
        results[0].genres shouldBe listOf("Action", "Fantasy")
        results[0].meanScore shouldBe 87
    }
}
