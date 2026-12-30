package mihon.feature.transfer

import android.content.Intent
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ChannelTransferTest {

    private val stable = Channel.STABLE.packageName
    private val nightly = Channel.NIGHTLY.packageName

    private fun sender(
        action: String? = ChannelTransfer.ACTION_IMPORT,
        scheme: String? = "content",
        authority: String? = "$stable.provider",
        flags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION,
        callingPackage: String? = stable,
        ownPackage: String = nightly,
    ) = ChannelTransfer.sender(action, scheme, authority, flags, callingPackage, ownPackage)

    @Test
    fun `accepts a backup from the sibling channel`() {
        sender() shouldBe Channel.STABLE
        sender(authority = "$nightly.provider", callingPackage = nightly, ownPackage = stable) shouldBe Channel.NIGHTLY
    }

    @Test
    fun `rejects other senders`() {
        sender(callingPackage = null) shouldBe null
        sender(callingPackage = "com.example.evil") shouldBe null
        sender(callingPackage = nightly, authority = "$nightly.provider") shouldBe null
        sender(callingPackage = "id.glcode.mihonsync.dev") shouldBe null
    }

    @Test
    fun `rejects imports into builds that aren't a channel`() {
        sender(ownPackage = "id.glcode.mihonsync.dev") shouldBe null
    }

    @Test
    fun `rejects intents that aren't a granted backup from the sender`() {
        sender(action = Intent.ACTION_VIEW) shouldBe null
        sender(scheme = "file") shouldBe null
        sender(authority = "com.example.evil.provider") shouldBe null
        sender(authority = "$nightly.provider") shouldBe null
        sender(flags = 0) shouldBe null
    }

    @Test
    fun `sends everything by default, sensitive settings included`() {
        ChannelTransfer.defaultOptions.asBooleanArray().all { it } shouldBe true
    }

    @Test
    fun `each import has its own file and deletes only that one`(@TempDir cacheDir: File) {
        val first = ChannelTransfer.newIncomingFile(cacheDir)
        val second = ChannelTransfer.newIncomingFile(cacheDir)
        val userBackup = File(cacheDir, "backup.tachibk").apply { createNewFile() }

        ChannelTransfer.deleteIfIncoming(cacheDir, first.path)
        ChannelTransfer.deleteIfIncoming(cacheDir, userBackup.path)
        ChannelTransfer.deleteIfIncoming(cacheDir, null)

        first.exists() shouldBe false
        second.exists() shouldBe true
        userBackup.exists() shouldBe true
    }
}
