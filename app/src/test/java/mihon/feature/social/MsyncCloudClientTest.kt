package mihon.feature.social

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import mihon.sync.config.SyncPreferences
import org.junit.jupiter.api.Test

class MsyncCloudClientTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `normalizeBaseUrl auto-migrates legacy cloud glcode url and preserves custom hosts`() {
        MsyncCloudClient.normalizeBaseUrl("") shouldBe SyncPreferences.DEFAULT_MSYNC_CLOUD_URL
        MsyncCloudClient.normalizeBaseUrl("https://cloud.glcode.id") shouldBe "https://msync-api.glcode.id"
        MsyncCloudClient.normalizeBaseUrl("https://cloud.glcode.id/") shouldBe "https://msync-api.glcode.id"
        MsyncCloudClient.normalizeBaseUrl("https://my-selfhost.example/api/") shouldBe "https://my-selfhost.example/api"
        MsyncCloudClient.normalizeBaseUrl("http://10.0.2.2:8080") shouldBe "http://10.0.2.2:8080"
        // Plain HTTP non-local hosts are rejected
        MsyncCloudClient.normalizeBaseUrl("http://insecure.example.com").shouldBeNull()
    }

    @Test
    fun `Social v2 wire models deserialize votes, isOwn, chapter counts, and reports`() {
        val commentsJson = """
            {
              "comments": [
                {
                  "id": "cmt_1",
                  "workId": "wrk_1",
                  "chapterNumber": 45.5,
                  "authorHandle": "dexa",
                  "body": "Peak chapter",
                  "isSpoiler": true,
                  "createdAtMs": 1700000000000,
                  "likeCount": 12,
                  "viewerLiked": true,
                  "isOwn": true
                }
              ]
            }
        """.trimIndent()
        val parsed = json.decodeFromString(CloudCommentsResponse.serializer(), commentsJson)
        parsed.comments.size shouldBe 1
        parsed.comments[0].authorHandle shouldBe "dexa"
        parsed.comments[0].likeCount shouldBe 12
        parsed.comments[0].viewerLiked shouldBe true
        parsed.comments[0].isOwn shouldBe true

        val vote = json.decodeFromString(
            CloudCommentVoteResponse.serializer(),
            """{"commentId":"cmt_1","liked":false,"likeCount":11}""",
        )
        vote.liked shouldBe false
        vote.likeCount shouldBe 11

        val counts = json.decodeFromString(
            CloudChapterCountsResponse.serializer(),
            """{"counts":[{"chapterNumber":45.0,"count":7}]}""",
        )
        counts.counts.single().count shouldBe 7

        val report = json.decodeFromString(
            CloudReportCommentResponse.serializer(),
            """{"commentId":"cmt_1","reported":true,"hidden":false}""",
        )
        report.reported shouldBe true
        report.hidden shouldBe false
    }
}
