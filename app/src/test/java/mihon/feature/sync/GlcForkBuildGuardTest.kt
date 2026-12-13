package mihon.feature.sync

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class GlcForkBuildGuardTest {

    @Test
    fun `official signed release with default client does not trigger fork notice`() {
        val assessment = GlcForkBuildGuard.evaluate(
            packageName = "id.glcode.mihonsync",
            certFingerprints = listOf(GlcForkBuildGuard.OFFICIAL_CERTIFICATE_SHA256),
            isCustomOidcClient = false,
        )
        assessment.isOfficialSignedBuild shouldBe true
        assessment.usesDefaultOfficialClient shouldBe true
        assessment.needsOwnOidcRegistration shouldBe false
    }

    @Test
    fun `self-signed fork using default client triggers OIDC registration notice`() {
        val assessment = GlcForkBuildGuard.evaluate(
            packageName = "com.example.myfork",
            certFingerprints = listOf("AA:BB:CC:DD"),
            isCustomOidcClient = false,
        )
        assessment.isOfficialSignedBuild shouldBe false
        assessment.usesDefaultOfficialClient shouldBe true
        assessment.needsOwnOidcRegistration shouldBe true
    }

    @Test
    fun `same package name signed with unofficial debug key triggers OIDC registration notice`() {
        val assessment = GlcForkBuildGuard.evaluate(
            packageName = "id.glcode.mihonsync",
            certFingerprints = listOf("11:22:33:44"),
            isCustomOidcClient = false,
        )
        assessment.isOfficialSignedBuild shouldBe false
        assessment.needsOwnOidcRegistration shouldBe true
    }

    @Test
    fun `self-signed fork configured with its own OIDC client suppresses notice cleanly`() {
        val assessment = GlcForkBuildGuard.evaluate(
            packageName = "com.example.myfork",
            certFingerprints = listOf("AA:BB:CC:DD"),
            isCustomOidcClient = true,
        )
        assessment.isOfficialSignedBuild shouldBe false
        assessment.usesDefaultOfficialClient shouldBe false
        assessment.needsOwnOidcRegistration shouldBe false
    }
}
