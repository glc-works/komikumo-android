package eu.kanade.tachiyomi.util.system

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AppIconSwitcherTest {

    @Test
    fun `fromId resolves known presets case-insensitively and defaults safely`() {
        AppIconPreset.fromId("default") shouldBe AppIconPreset.DEFAULT
        AppIconPreset.fromId("KUMO") shouldBe AppIconPreset.KUMO
        AppIconPreset.fromId(" bookworm ") shouldBe AppIconPreset.BOOKWORM
        AppIconPreset.fromId("unknown-icon") shouldBe AppIconPreset.DEFAULT
        AppIconPreset.fromId(null) shouldBe AppIconPreset.DEFAULT
    }

    @Test
    fun `resolveComponentPlan enables target first and disables every other unique alias`() {
        val plan = AppIconSwitcher.resolveComponentPlan(AppIconPreset.GOLD)
        plan shouldHaveSize AppIconPreset.entries.size
        plan.first() shouldBe (AppIconPreset.GOLD to true)
        plan.drop(1).all { !it.second } shouldBe true
        plan.map { it.first.aliasClassName }.toSet() shouldHaveSize AppIconPreset.entries.size
    }
}
