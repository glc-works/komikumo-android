package mihon.sync.remote

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import mihon.sync.auth.PkceHelper
import okhttp3.Request
import org.junit.jupiter.api.Test
import java.time.Instant

class RemoteStorageTest {

    @Test
    fun `WebDavStorage parses direct child device directories from PROPFIND multistatus XML`() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/MihonSync/devices/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/MihonSync/devices/device-phone-1/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/MihonSync/devices/device-tablet-2/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/MihonSync/devices/readme.txt</D:href>
                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val dirs = WebDavStorage.parseDirectChildDirectories(xml, "/MihonSync/devices")
        dirs shouldContainExactly listOf("device-phone-1", "device-tablet-2")
    }

    @Test
    fun `S3Storage parses CommonPrefixes into direct child device IDs`() {
        val xml = """
            <ListBucketResult>
              <CommonPrefixes><Prefix>MihonSync/devices/dev-1/</Prefix></CommonPrefixes>
              <CommonPrefixes><Prefix>MihonSync/devices/dev-2/</Prefix></CommonPrefixes>
            </ListBucketResult>
        """.trimIndent()

        S3Storage.parseCommonPrefixes(xml, "MihonSync/devices/") shouldContainExactly listOf("dev-1", "dev-2")
    }

    @Test
    fun `S3SigV4Signer attaches deterministic AWS4-HMAC-SHA256 authorization headers`() {
        val req = Request.Builder()
            .url("https://r2.example.com/my-bucket/MihonSync/devices/dev-1/head.json")
            .get()
            .build()
        val signed = S3SigV4Signer.sign(
            request = req,
            payloadBytes = ByteArray(0),
            accessKeyId = "AKIAEXAMPLE",
            secretAccessKey = "secret-key-example",
            region = "auto",
            now = Instant.parse("2026-11-28T12:00:00Z"),
        )

        signed.header("x-amz-date") shouldBe "20261128T120000Z"
        signed.header("x-amz-content-sha256") shouldBe
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        signed.header("Authorization") shouldStartWith
            "AWS4-HMAC-SHA256 Credential=AKIAEXAMPLE/20261128/auto/s3/aws4_request"
    }

    @Test
    fun `PkceHelper computes RFC 7636 S256 challenge and authorize URL with drive scope`() {
        // RFC 7636 Appendix B test vector
        PkceHelper.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk") shouldBe
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"

        val session = PkceHelper.generateSession()
        val url = PkceHelper.buildAuthorizeUrl(
            issuerUrl = "https://account.glcode.id",
            clientId = "mihon-client-id",
            redirectUri = "id.glcode.mihonsync:/oauth/callback",
            session = session,
        )
        url shouldStartWith "https://account.glcode.id/oauth/authorize?"
        url shouldContain "code_challenge_method=S256"
        url shouldContain "drive"

        val signUpUrl = PkceHelper.buildAuthorizeUrl(
            issuerUrl = "https://account.glcode.id",
            clientId = "mihon-client-id",
            redirectUri = "id.glcode.mihonsync:/oauth/callback",
            session = session,
            prompt = PkceHelper.PROMPT_CREATE,
        )
        signUpUrl shouldContain "prompt=create"
    }
}
