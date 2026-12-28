package mihon.feature.portable

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

class OkHttpAidokuBridgeTest {

    private var requests = 0
    private val bridge = OkHttpAidokuBridge(
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests++
                // A site that never answers
                while (!chain.call().isCanceled()) Thread.sleep(5)
                throw IOException("Canceled")
            }
            .build(),
    )

    @Test
    @Timeout(10)
    fun `a timeout ends the request a plugin is waiting for`() = runBlocking {
        assertThrows<TimeoutCancellationException> {
            withTimeout(100.milliseconds) {
                withContext(Dispatchers.IO) {
                    bridge.cancellable { bridge.execute(REQUEST) }
                }
            }
        }
        assertEquals(1, requests)

        // The plugin may ask for something else before it gives up
        assertTrue(bridge.execute(REQUEST).contains("\"ok\":false"))
    }

    @Test
    fun `returns what the plugin found`() = runBlocking {
        assertEquals("found", bridge.cancellable { "found" })
    }

    companion object {
        private const val REQUEST = """{"method":"GET","url":"https://example.org/"}"""
    }
}
