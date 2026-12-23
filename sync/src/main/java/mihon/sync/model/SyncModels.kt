package mihon.sync.model

import kotlinx.serialization.Serializable

@Serializable
enum class SyncBackendType {
    NONE,
    GLC_DRIVE,
    CUSTOM_WEBDAV,
    CUSTOM_S3,
}

@Serializable
enum class SyncOpType {
    HISTORY_UPSERT,
    HISTORY_DELETE,
    HISTORY_CLEAR_ALL,
    CHAPTER_PROGRESS,
    MANGA_FAVORITE,
    MANGA_CATEGORIES,
    CATEGORY_UPSERT,
    CATEGORY_DELETE,
    CATEGORY_REORDER,
    EXTENSION_STORE_UPSERT,
    EXTENSION_STORE_DELETE,
    MANGA_MIGRATED,
    WORK_MERGE,
    WORK_SPLIT,
    TRACK_UPSERT,
    TRACK_DELETE,
    PORTABLE_REPO_UPSERT,
    PORTABLE_REPO_DELETE,
}

@Serializable
data class SyncMangaRef(
    val source: Long,
    val url: String,
) {
    fun key(): String = "$source|$url"
}

/**
 * Optional cross-platform external tracker anchors matching `msync-core::WireExternalIds`.
 */
@Serializable
data class WireExternalIds(
    val mal: Long? = null,
    val anilist: Long? = null,
    val mangaupdates: String? = null,
    val mangadex: String? = null,
    val kitsu: Long? = null,
) {
    fun isEmpty(): Boolean =
        mal == null && anilist == null && mangaupdates.isNullOrBlank() && mangadex.isNullOrBlank() && kitsu == null
}

/**
 * Deterministic client-side work fingerprint for future cross-source entity resolution and catalog deduplication.
 */
@Serializable
data class CanonicalWorkFingerprint(
    val normalizedTitle: String,
    val normalizedAuthor: String? = null,
    val externalIds: WireExternalIds? = null,
    val canonicalTags: List<String>? = null,
)

/**
 * Lightweight metadata carried alongside history/progress/favorite ops so a brand-new device can render
 * reading history and library entries immediately before installing extensions or fetching remote details.
 */
@Serializable
data class SyncMangaMetadata(
    val title: String,
    val thumbnailUrl: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val status: Long = 0L,
    val workId: String? = null,
    val externalIds: WireExternalIds? = null,
    val canonicalTags: List<String>? = null,
    val fingerprint: CanonicalWorkFingerprint? = null,
)

@Serializable
data class SyncTrackData(
    val trackerId: Long,
    val remoteId: Long,
    val libraryId: Long? = null,
    val title: String = "",
    val lastChapterRead: Double = 0.0,
    val totalChapters: Long = 0L,
    val status: Long = 0L,
    val score: Double = 0.0,
    val remoteUrl: String = "",
    val startDateMs: Long? = null,
    val finishDateMs: Long? = null,
    val private: Boolean = false,
)

@Serializable
data class SyncChapterMetadata(
    val url: String,
    val name: String,
    val chapterNumber: Double = -1.0,
    val scanlator: String? = null,
    val sourceOrder: Long = 0L,
)

@Serializable
data class MigratedChapterState(
    val chapter: SyncChapterMetadata,
    val read: Boolean,
    val bookmark: Boolean,
    val lastPageRead: Int,
    val dateFetchMs: Long,
    val readAtMs: Long? = null,
    val readDurationMs: Long = 0L,
)

@Serializable
data class SyncPortableInstalledPlugin(
    val pluginId: String,
    val name: String = "",
    val repoIndexUrl: String? = null,
    val pluginUrl: String? = null,
    val sha256Hex: String? = null,
    val isNsfw: Boolean = false,
    val installedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val deleted: Boolean = false,
)

@Serializable
data class SyncOperation(
    val opId: String,
    val deviceId: String,
    val seq: Long = 0L,
    val timestamp: Long,
    val type: SyncOpType,
    val manga: SyncMangaRef? = null,
    val mangaMeta: SyncMangaMetadata? = null,
    val chapter: SyncChapterMetadata? = null,
    val read: Boolean? = null,
    val bookmark: Boolean? = null,
    val lastPageRead: Int? = null,
    val readAtMs: Long? = null,
    val readDurationMs: Long? = null,
    val favorite: Boolean? = null,
    val favoriteAtMs: Long? = null,
    val categoryName: String? = null,
    val previousCategoryName: String? = null,
    val categoryOrder: Long? = null,
    val categoryFlags: Long? = null,
    val categoryNames: List<String>? = null,
    val extensionStoreUrl: String? = null,
    val extensionStoreName: String? = null,
    val targetManga: SyncMangaRef? = null,
    val targetMangaMeta: SyncMangaMetadata? = null,
    val replaceOld: Boolean? = null,
    val migratedChapters: List<MigratedChapterState>? = null,
    val targetWorkId: String? = null,
    val sourceWorkId: String? = null,
    val track: SyncTrackData? = null,
    val trackerId: Long? = null,
    val portableRepoUrl: String? = null,
    val portableRepoName: String? = null,
    val portableRepoSigningKey: String? = null,
    val portableInstalledPlugins: List<SyncPortableInstalledPlugin>? = null,
)

@Serializable
data class OpFileEntry(
    val file: String,
    val startSeq: Long,
    val endSeq: Long,
    val count: Int,
)

/**
 * An extension loaded on a device. [signatures] ties [pkgName] to its publisher, since any repo can list that name.
 */
@Serializable
data class SyncInstalledExtension(
    val pkgName: String,
    val name: String,
    val signatures: List<String> = emptyList(),
)

@Serializable
data class DeviceHead(
    val schemaVersion: Int = SCHEMA_VERSION,
    val deviceId: String,
    val deviceName: String,
    val headSeq: Long = 0L,
    val snapshotSeq: Long = 0L,
    val snapshotFile: String? = null,
    val opFiles: List<OpFileEntry> = emptyList(),
    val updatedAt: Long = 0L,
    /** Null when the device doesn't report its extensions. Only set on the default profile. */
    val installedExtensions: List<SyncInstalledExtension>? = null,
) {
    companion object {
        const val SCHEMA_VERSION = 1
    }
}

data class SyncPeerDevice(
    val deviceId: String,
    val deviceName: String,
    val lastSeq: Long,
    val lastSeenAtMs: Long,
)

data class SyncStatus(
    val backend: SyncBackendType = SyncBackendType.NONE,
    val accountLabel: String = "",
    val isSyncing: Boolean = false,
    val progressMessage: String? = null,
    val lastResultSummary: String? = null,
    val lastSyncAtMs: Long = 0L,
    val pendingOutboxCount: Int = 0,
    val lastError: String? = null,
    val requiresReauth: Boolean = false,
    val peers: List<SyncPeerDevice> = emptyList(),
) {
    val isConnected: Boolean
        get() = backend != SyncBackendType.NONE
}

enum class TombstoneKind(val wireName: String) {
    HISTORY_MANGA("history_manga"),
    HISTORY_CHAPTER("history_chapter"),
    HISTORY_ALL("history_all"),
    MANGA_UNFAVORITE("manga_unfavorite"),
    MANGA_MIGRATED_FROM("manga_migrated_from"),
    CATEGORY_DELETED("category_deleted"),
    EXTENSION_STORE_DELETED("extension_store_deleted"),
    TRACK_DELETED("track_deleted"),
    PORTABLE_REPO_DELETED("portable_repo_deleted"),
}
