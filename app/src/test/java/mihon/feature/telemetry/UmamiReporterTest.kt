package mihon.feature.telemetry

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class UmamiReporterTest {

    private val json = Json { encodeDefaults = true }

    @Test
    fun `normalizeEndpoint rejects blank and insecure remote http hosts`() {
        UmamiReporter.normalizeEndpoint("").shouldBeNull()
        UmamiReporter.normalizeEndpoint("   ").shouldBeNull()
        UmamiReporter.normalizeEndpoint("http://analytics.glcode.id").shouldBeNull()
        UmamiReporter.normalizeEndpoint("https://analytics.glcode.id/") shouldBe "https://analytics.glcode.id"
        UmamiReporter.normalizeEndpoint("http://127.0.0.1:8080/") shouldBe "http://127.0.0.1:8080"
    }

    @Test
    fun `nothing is counted before onboarding is finished, with analytics off or in a vault`() {
        fun permits(onboarded: Boolean = true, analytics: Boolean = true, vault: Boolean = false) =
            UmamiReporter.permitsCollection(
                onboardingFinished = onboarded,
                analyticsEnabled = analytics,
                inPrivateProfile = vault,
            )

        permits() shouldBe true
        permits(onboarded = false) shouldBe false
        permits(analytics = false) shouldBe false
        permits(vault = true) shouldBe false
    }

    @Test
    fun `buildAnonymousPayload emits only allowlisted coarse metadata with zero PII`() {
        val envelope = UmamiReporter.buildAnonymousPayload(
            websiteId = "11111111-2222-3333-4444-555555555555",
            eventName = UmamiReporter.EVENT_APP_OPEN,
            appVersion = "0.21.3-sync.52",
            buildVariant = "nogms",
            androidSdk = 34,
            syncBackend = "GLC",
            language = "id-ID",
        )
        envelope.type shouldBe "event"
        envelope.payload.url shouldBe "/app/nogms"
        envelope.payload.data.syncBackend shouldBe "glc"
        envelope.payload.data.variant shouldBe "nogms"
        envelope.payload.data.androidSdk shouldBe 34

        // Unknown sync backend values normalize to "none" so arbitrary strings never leak
        val sanitized = UmamiReporter.buildAnonymousPayload(
            websiteId = "11111111-2222-3333-4444-555555555555",
            eventName = UmamiReporter.EVENT_APP_OPEN,
            appVersion = "0.21.3-sync.52",
            buildVariant = "clean",
            androidSdk = 34,
            syncBackend = "dexa@glmail.id",
            language = "en-US",
        )
        sanitized.payload.data.syncBackend shouldBe "none"
        val encoded = json.encodeToString(UmamiEnvelope.serializer(), sanitized)
        encoded shouldNotContain "dexa@glmail.id"
        encoded shouldNotContain "glmail"
    }
}
