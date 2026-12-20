package eu.kanade.tachiyomi.ui.category

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import mihon.feature.profile.DEFAULT_PROFILE_ID
import mihon.feature.profile.ProfileManager
import mihon.feature.social.CloudUserListSummary
import mihon.feature.social.ImportListResult
import mihon.feature.social.ShareCategoryResult
import mihon.feature.social.SharedListManager
import mihon.sync.engine.SyncProfileScopeHolder
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.DeleteCategory
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.ReorderCategory
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import kotlin.time.Duration.Companion.seconds

data class SharedListDeepLinkEvent(val slug: String)

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CategoryViewModel(
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val getCategories: GetCategories,
    private val createCategoryWithName: CreateCategoryWithName,
    private val deleteCategory: DeleteCategory,
    private val reorderCategory: ReorderCategory,
    private val renameCategory: RenameCategory,
    private val profileManager: ProfileManager,
    private val syncProfileScopeHolder: SyncProfileScopeHolder,
    private val sharedListManager: SharedListManager,
) : ViewModel() {

    private val _events: Channel<CategoryEvent> = Channel()
    val events = _events.receiveAsFlow()

    private val dialog = MutableStateFlow<CategoryDialog?>(null)

    val state: StateFlow<CategoryScreenState> = combine(
        getCategories.subscribe(),
        profileManager.state,
        dialog,
    ) { categories, profileState, dialog ->
        val visibleCategories = categories
            .filterNot(Category::isSystemCategory)
            .filter { profileState.isCategoryVisible(it.id) }
        val profileOptions = profileState.selectableTargetProfiles().map { profile ->
            CategoryProfileOption(
                profileId = profile.profileId,
                displayName = profile.displayName,
                isDefault = profile.isDefault,
                isActive = profile.profileId == profileState.activeProfileId,
            )
        }
        val activeProfile = profileState.activeProfile
        CategoryScreenState.Success(
            categories = visibleCategories,
            dialog = dialog,
            profileOptions = profileOptions,
            activeProfileId = profileState.activeProfileId,
            activeProfileName = if (profileState.hasMultipleProfiles) {
                activeProfile.displayName
            } else {
                null
            },
            activeProfileIsPrivate = activeProfile.isHidden || activeProfile.isNsfwVault,
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), CategoryScreenState.Loading)

    fun createCategory(
        name: String,
        targetProfileId: String = profileManager.state.value.activeProfileId,
    ) {
        viewModelScope.launch {
            val profileState = profileManager.state.value
            val selectable = profileState.selectableTargetProfiles()
            val targetProfile = selectable.firstOrNull { it.profileId == targetProfileId }
                ?: profileState.activeProfile
            val beforeIds = getCategories.await().mapTo(HashSet()) { it.id }

            when (createCategoryWithName.await(name)) {
                CreateCategoryWithName.Result.Success -> {
                    val after = getCategories.await()
                    val created = after.firstOrNull { it.id !in beforeIds && !it.isSystemCategory }
                        ?: after.lastOrNull { it.name.equals(name, ignoreCase = true) && !it.isSystemCategory }
                    if (created != null && targetProfile.profileId != DEFAULT_PROFILE_ID) {
                        profileManager.attachCategoriesToProfile(targetProfile.profileId, setOf(created.id))
                    }
                    syncProfileScopeHolder.notifyChanged()
                    if (targetProfile.profileId != profileState.activeProfileId) {
                        _events.send(CategoryEvent.CreatedInOtherProfile(targetProfile.displayName))
                    }
                }
                is CreateCategoryWithName.Result.InternalError -> _events.send(CategoryEvent.InternalError)
            }
        }
    }

    fun deleteCategory(categoryId: Long) {
        viewModelScope.launch {
            // The deletion finishes even if the screen is left while it runs
            when (appScope.async { deleteCategory.await(categoryId = categoryId) }.await()) {
                DeleteCategory.Result.Success -> {
                    profileManager.detachCategory(categoryId)
                    syncProfileScopeHolder.notifyChanged()
                }
                is DeleteCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun changeOrder(category: Category, newIndex: Int) {
        viewModelScope.launch {
            val profileState = profileManager.state.value
            val allUser = getCategories.await().filterNot(Category::isSystemCategory)
            val allWithoutMoving = allUser.filterNot { it.id == category.id }
            val visibleWithoutMoving = allWithoutMoving.filter { profileState.isCategoryVisible(it.id) }
            val clampedVisible = newIndex.coerceIn(0, visibleWithoutMoving.size)
            val globalTargetIndex = when {
                visibleWithoutMoving.isEmpty() -> 0
                clampedVisible == 0 -> allWithoutMoving.indexOfFirst { it.id == visibleWithoutMoving.first().id }
                    .coerceAtLeast(0)
                else -> {
                    val prevVisibleId = visibleWithoutMoving[clampedVisible - 1].id
                    val prevGlobalIdx = allWithoutMoving.indexOfFirst { it.id == prevVisibleId }
                    if (prevGlobalIdx == -1) allWithoutMoving.size else prevGlobalIdx + 1
                }
            }.coerceIn(0, allWithoutMoving.size)

            when (reorderCategory.await(category, globalTargetIndex)) {
                is ReorderCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun renameCategory(category: Category, name: String) {
        viewModelScope.launch {
            when (renameCategory.await(category, name)) {
                is RenameCategory.Result.InternalError -> _events.send(CategoryEvent.InternalError)
                else -> {}
            }
        }
    }

    fun shareCategory(
        category: Category,
        visibility: String,
        isNsfw: Boolean,
        includePrivateProfile: Boolean,
    ) {
        viewModelScope.launch {
            when (
                val res = sharedListManager.shareCategory(
                    category = category,
                    visibility = visibility,
                    includePrivateProfile = includePrivateProfile,
                    isNsfwOverride = isNsfw,
                )
            ) {
                is ShareCategoryResult.Success -> {
                    _events.send(CategoryEvent.SharedListReady(res.list.title, res.shareUrl))
                }
                ShareCategoryResult.NotSignedIn -> _events.send(CategoryEvent.ShareRequiresGlc)
                ShareCategoryResult.EmptyCategory -> _events.send(CategoryEvent.ShareEmptyCategory)
                is ShareCategoryResult.Failure -> _events.send(CategoryEvent.ShareFailed(res.reason))
            }
        }
    }

    fun importSharedList(rawSlugOrUrl: String, confirmNsfw: Boolean = false) {
        viewModelScope.launch {
            when (val res = sharedListManager.importSharedList(rawSlugOrUrl, confirmNsfw = confirmNsfw)) {
                is ImportListResult.Success -> {
                    _events.send(
                        CategoryEvent.ImportedSharedList(
                            categoryName = res.categoryName,
                            addedCount = res.addedCount,
                            updatedCount = res.updatedCount,
                        ),
                    )
                }
                is ImportListResult.NeedsNsfwConfirmation -> {
                    dialog.update { CategoryDialog.ConfirmNsfwImport(res.list) }
                }
                ImportListResult.InvalidLink -> _events.send(CategoryEvent.ImportInvalidLink)
                ImportListResult.NotFound -> _events.send(CategoryEvent.ImportNotFound)
                is ImportListResult.Failure -> _events.send(CategoryEvent.ImportFailed(res.reason))
            }
        }
    }

    fun showDialog(dialog: CategoryDialog) {
        this.dialog.update { dialog }
    }

    fun dismissDialog() {
        dialog.update { null }
    }
}

@Immutable
data class CategoryProfileOption(
    val profileId: String,
    val displayName: String,
    val isDefault: Boolean,
    val isActive: Boolean,
)

sealed interface CategoryDialog {
    data object Create : CategoryDialog
    data class Rename(val category: Category) : CategoryDialog
    data class Delete(val category: Category) : CategoryDialog
    data class Share(val category: Category) : CategoryDialog
    data class ImportList(val initialInput: String = "") : CategoryDialog
    data class ConfirmNsfwImport(val list: CloudUserListSummary) : CategoryDialog
}

sealed interface CategoryEvent {
    sealed class LocalizedMessage(val stringRes: StringResource) : CategoryEvent
    data object InternalError : LocalizedMessage(MR.strings.internal_error)
    data class CreatedInOtherProfile(val profileName: String) : CategoryEvent
    data class SharedListReady(val title: String, val shareUrl: String) : CategoryEvent
    data object ShareRequiresGlc : CategoryEvent
    data object ShareEmptyCategory : CategoryEvent
    data class ShareFailed(val reason: String) : CategoryEvent
    data class ImportedSharedList(
        val categoryName: String,
        val addedCount: Int,
        val updatedCount: Int,
    ) : CategoryEvent
    data object ImportNotFound : CategoryEvent
    data object ImportInvalidLink : CategoryEvent
    data class ImportFailed(val reason: String) : CategoryEvent
}

sealed interface CategoryScreenState {

    @Immutable
    data object Loading : CategoryScreenState

    @Immutable
    data class Success(
        val categories: List<Category>,
        val dialog: CategoryDialog? = null,
        val profileOptions: List<CategoryProfileOption> = emptyList(),
        val activeProfileId: String = DEFAULT_PROFILE_ID,
        val activeProfileName: String? = null,
        val activeProfileIsPrivate: Boolean = false,
    ) : CategoryScreenState {

        val isEmpty: Boolean
            get() = categories.isEmpty()
    }
}
