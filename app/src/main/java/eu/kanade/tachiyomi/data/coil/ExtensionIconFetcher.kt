package eu.kanade.tachiyomi.data.coil

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.network.await
import mihon.feature.portable.PortablePluginManager
import okhttp3.Call
import okhttp3.Request
import okio.Buffer
import okio.Path.Companion.toOkioPath
import java.io.File

/**
 * The icon of an installed extension, drawn at [density].
 */
data class InstalledExtensionIcon(
    val pkgName: String,
    val versionCode: Long,
    val density: Int,
)

/**
 * The icon of the installed extension that provides the source with [sourceId].
 */
data class InstalledSourceIcon(val sourceId: Long)

class ExtensionIconFetcher(
    private val context: Context,
    private val options: Options,
    private val getPkgName: suspend () -> String?,
    private val density: Int?,
    private val resolvePortableIcon: (suspend () -> Any?)? = null,
    private val callFactoryLazy: Lazy<Call.Factory>? = null,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val portableModel = resolvePortableIcon?.invoke()
        if (portableModel != null) {
            fetchPortableModel(portableModel)?.let { return it }
        }

        val pkgName = getPkgName() ?: error("No installed extension")
        val appInfo = ExtensionLoader.getExtensionPackageInfoFromPkgName(context, pkgName)?.applicationInfo
            ?: error("Extension $pkgName isn't installed")
        val drawable: Drawable = if (density == null) {
            appInfo.loadIcon(context.packageManager)
        } else {
            context.packageManager.getResourcesForApplication(appInfo)
                .getDrawableForDensity(appInfo.icon, density, null)
                ?: error("Extension $pkgName has no icon")
        }
        // Adaptive icons aren't bitmaps, and only bitmaps are kept in the memory cache
        return ImageFetchResult(
            image = drawable.toBitmap().asImage(),
            isSampled = false,
            dataSource = DataSource.DISK,
        )
    }

    private suspend fun fetchPortableModel(model: Any): FetchResult? {
        return when (model) {
            is File -> {
                if (!model.exists() || !model.isFile || model.length() <= 0L) return null
                SourceFetchResult(
                    source = ImageSource(
                        file = model.toOkioPath(),
                        fileSystem = options.fileSystem,
                    ),
                    mimeType = "image/png",
                    dataSource = DataSource.DISK,
                )
            }
            is String -> {
                val url = model.trim()
                if (!url.startsWith("https://")) return null
                val callFactory = callFactoryLazy?.value ?: return null
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "image/png, image/webp, image/*, */*;q=0.5")
                    .get()
                    .build()
                callFactory.newCall(req).await().use { resp ->
                    if (!resp.isSuccessful) return null
                    val bytes = resp.body.bytes()
                    if (bytes.isEmpty() || bytes.size > MAX_PORTABLE_ICON_BYTES) return null
                    val mimeType = resp.header("Content-Type")?.substringBefore(';')?.trim()
                    if (mimeType != null &&
                        (mimeType.startsWith("text/") || mimeType.contains("html", ignoreCase = true))
                    ) {
                        return null
                    }
                    val buffer = Buffer().apply { write(bytes) }
                    SourceFetchResult(
                        source = ImageSource(
                            source = buffer,
                            fileSystem = options.fileSystem,
                        ),
                        mimeType = mimeType,
                        dataSource = DataSource.NETWORK,
                    )
                }
            }
            else -> null
        }
    }

    class ExtensionFactory(
        private val context: Context,
        private val portablePluginManager: Lazy<PortablePluginManager>? = null,
        private val callFactoryLazy: Lazy<Call.Factory>? = null,
    ) : Fetcher.Factory<InstalledExtensionIcon> {
        override fun create(data: InstalledExtensionIcon, options: Options, imageLoader: ImageLoader): Fetcher {
            return ExtensionIconFetcher(
                context = context,
                options = options,
                getPkgName = { data.pkgName },
                density = data.density,
                resolvePortableIcon = portablePluginManager?.let { mgr ->
                    { mgr.value.resolveIconModelForPackage(data.pkgName) }
                },
                callFactoryLazy = callFactoryLazy,
            )
        }
    }

    class SourceFactory(
        private val context: Context,
        private val extensionManager: Lazy<ExtensionManager>,
        private val portablePluginManager: Lazy<PortablePluginManager>? = null,
        private val callFactoryLazy: Lazy<Call.Factory>? = null,
    ) : Fetcher.Factory<InstalledSourceIcon> {
        override fun create(data: InstalledSourceIcon, options: Options, imageLoader: ImageLoader): Fetcher {
            return ExtensionIconFetcher(
                context = context,
                options = options,
                getPkgName = { extensionManager.value.getExtensionPackage(data.sourceId) },
                density = null,
                resolvePortableIcon = portablePluginManager?.let { mgr ->
                    { mgr.value.resolveIconModelForSource(data.sourceId) }
                },
                callFactoryLazy = callFactoryLazy,
            )
        }
    }

    companion object {
        private const val MAX_PORTABLE_ICON_BYTES = 2 * 1024 * 1024
    }
}

class InstalledExtensionIconKeyer : Keyer<InstalledExtensionIcon> {
    override fun key(data: InstalledExtensionIcon, options: Options): String {
        return "extension;${data.pkgName};${data.versionCode};${data.density}"
    }
}

class InstalledSourceIconKeyer : Keyer<InstalledSourceIcon> {
    override fun key(data: InstalledSourceIcon, options: Options): String {
        return "source;${data.sourceId}"
    }
}
