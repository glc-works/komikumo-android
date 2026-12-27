package eu.kanade.presentation.more.onboarding

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ThemeStepTest {

    @Test
    fun `matchesLanguageOption handles regional and script tags`() {
        matchesLanguageOption("id-ID", "id") shouldBe true
        matchesLanguageOption("in-ID", "id") shouldBe true
        matchesLanguageOption("en-US", "en") shouldBe true
        matchesLanguageOption("ja-JP", "ja") shouldBe true
        matchesLanguageOption("ko-KR", "ko") shouldBe true
        matchesLanguageOption("ar-SA", "ar") shouldBe true
        matchesLanguageOption("zh-Hans-CN", "zh-CN") shouldBe true
        matchesLanguageOption("zh-Hant-TW", "zh-TW") shouldBe true
        matchesLanguageOption("zh-HK", "zh-TW") shouldBe true

        matchesLanguageOption("zh-Hans-CN", "zh-TW") shouldBe false
        matchesLanguageOption("en-US", "id") shouldBe false
        matchesLanguageOption("", "en") shouldBe false
    }
}
