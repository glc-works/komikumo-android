package mihon.feature.profile

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import mihon.sync.config.SyncCredentialStore
import mihon.sync.crypto.SyncE2eCipher
import mihon.sync.engine.PrivateProfileInfo
import mihon.sync.engine.SyncEngine
import mihon.sync.engine.SyncProfileScopeHolder
import mihon.sync.remote.SyncRemoteStorage
import mihon.sync.remote.SyncStorageFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.interactor.GetCategories

@OptIn(ExperimentalCoroutinesApi::class)
class ProfilesViewModelTest {

    private val profileManager = ProfileManager(InMemoryPreferenceStore(), Json { ignoreUnknownKeys = true })
    private val credentialStore = mockk<SyncCredentialStore>(relaxed = true)
    private val syncEngine = mockk<SyncEngine>()
    private val storageFactory = mockk<SyncStorageFactory>()

    @BeforeEach
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun createViewModel() = ProfilesViewModel(
        profileManager = profileManager,
        profileTransferManager = mockk(relaxed = true),
        credentialStore = credentialStore,
        syncProfileScopeHolder = SyncProfileScopeHolder(),
        getCategories = mockk<GetCategories> { every { subscribe() } returns flowOf(emptyList()) },
        createCategoryWithName = mockk(),
        syncStorageFactory = storageFactory,
        syncEngine = syncEngine,
    )

    @Test
    fun `a found hidden profile is added under the same ID and opened`() = runTest {
        every { storageFactory.currentStorage() } returns storageWith("vault_1")
        profileManager.createProfile("Other", ProfileAuthPolicy.NONE, categoryIds = setOf(8L))
        coEvery { syncEngine.prepareProfileReturn("vault_1") } returns setOf(7L, 8L)
        val viewModel = createViewModel()

        val found = viewModel.findPrivateProfiles(" pass ").getOrThrow()
        found shouldBe listOf(PrivateProfileInfo("vault_1", "Vault", isNsfwVault = true, isHidden = true))
        viewModel.addFoundProfile(found.single(), "pass", "1357").isSuccess shouldBe true

        val active = profileManager.activeProfile
        active.profileId shouldBe "vault_1"
        active.isHidden shouldBe true
        active.isNsfwVault shouldBe true
        verify { credentialStore.putSecret(SyncCredentialStore.profileE2eKey("vault_1"), "pass") }
        active.categoryIds shouldBe setOf(7L)

        viewModel.findPrivateProfiles("pass").getOrThrow() shouldBe emptyList()
    }

    @Test
    fun `finding profiles fails when sync is not connected`() = runTest {
        every { storageFactory.currentStorage() } returns null

        createViewModel().findPrivateProfiles("pass").isFailure shouldBe true
    }

    private fun storageWith(profileId: String): SyncRemoteStorage {
        val info = """{"profileId":"$profileId","displayName":"Vault","isNsfwVault":true,"isHidden":true}"""
        return object : SyncRemoteStorage by mockk() {
            override suspend fun listDirectories(relativePath: String) = listOf(profileId)

            override suspend fun getBytes(relativePath: String) = SyncE2eCipher.encrypt("pass", info.toByteArray())
        }
    }
}
