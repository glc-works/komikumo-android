package mihon.feature.reader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class WebtoonDetectorTest {

    @Test
    fun `standard manga pages are not detected as webtoon`() {
        WebtoonDetector.isWebtoonPageDimensions(1000, 1450) shouldBe false
        WebtoonDetector.shouldAutoSwitchToWebtoon(
            listOf(1000 to 1450, 1000 to 1500, 2000 to 1400),
        ) shouldBe false
    }

    @Test
    fun `two tall pages or one extreme strip trigger webtoon switch`() {
        WebtoonDetector.isWebtoonPageDimensions(720, 1440) shouldBe true
        WebtoonDetector.isWebtoonPageDimensions(800, 1800) shouldBe true
        WebtoonDetector.shouldAutoSwitchToWebtoon(
            listOf(720 to 1440, 720 to 1440),
        ) shouldBe true
        WebtoonDetector.shouldAutoSwitchToWebtoon(
            listOf(800 to 1800, 800 to 1900),
        ) shouldBe true
        WebtoonDetector.shouldAutoSwitchToWebtoon(
            listOf(720 to 1800),
        ) shouldBe true
    }

    @Test
    fun `single moderately tall cover page does not false positive`() {
        WebtoonDetector.shouldAutoSwitchToWebtoon(
            listOf(800 to 1760, 1000 to 1450, 1066 to 1600),
        ) shouldBe false
    }

    @Test
    fun `metadata hint detects webtoon, long strip, manhwa, and manhua genres`() {
        WebtoonDetector.hasWebtoonMetadataHint(listOf("Action", "Long Strip", "Fantasy")) shouldBe true
        WebtoonDetector.hasWebtoonMetadataHint(listOf("Action", "Webtoon")) shouldBe true
        WebtoonDetector.hasWebtoonMetadataHint(listOf("Action", "Manhwa", "Fantasy")) shouldBe true
        WebtoonDetector.hasWebtoonMetadataHint(listOf("Cultivation", "Manhua")) shouldBe true
        WebtoonDetector.hasWebtoonMetadataHint(listOf("Official Colored Webtoon")) shouldBe true
        WebtoonDetector.hasWebtoonMetadataHint(listOf("Action", "Manga", "Comedy", "Full Color")) shouldBe false
    }
}
