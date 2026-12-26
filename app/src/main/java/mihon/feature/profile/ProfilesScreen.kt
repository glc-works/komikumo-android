package mihon.feature.profile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.navigation3.runtime.NavKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowRight
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.ContentCopy
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Edit
import mihon.icons.materialsymbols.rounded.MoreVert
import mihon.icons.materialsymbols.rounded.Security
import mihon.icons.materialsymbols.rounded.SwapCalls
import mihon.icons.materialsymbols.roundedfilled.CheckCircle
import tachiyomi.domain.category.model.Category
import tachiyomi.presentation.core.components.material.Scaffold
import mihon.i18n.fork.R as ForkR

@Serializable
data object ProfilesScreen : NavKey {

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.current
        val scope = rememberCoroutineScope()
        val viewModel = metroViewModel<ProfilesViewModel>()

        val profileState by viewModel.profileState.collectAsState()
        val scopeRevision by viewModel.scopeRevision.collectAsState()
        val categories by viewModel.userCategories.collectAsState()
        val activeProfile = profileState.activeProfile

        var showPinDialog by remember { mutableStateOf(false) }
        var showCreateDialog by remember { mutableStateOf(false) }
        var showFindDialog by remember { mutableStateOf(false) }
        var editingProfile by remember { mutableStateOf<ProfileConfig?>(null) }
        var deletingProfile by remember { mutableStateOf<ProfileConfig?>(null) }
        var isSaving by remember { mutableStateOf(false) }
        var transferCounts by remember { mutableStateOf<TransferableCounts?>(null) }
        var isTransferring by remember { mutableStateOf(false) }

        LaunchedEffect(activeProfile.profileId) {
            if (editingProfile?.requiresAuth == true && editingProfile?.profileId != activeProfile.profileId) {
                editingProfile = null
            }
            if (deletingProfile?.requiresAuth == true && deletingProfile?.profileId != activeProfile.profileId) {
                deletingProfile = null
            }
            transferCounts = null
        }

        fun copySyncId(profileId: String) {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("Komikumo Profile ID", profileId))
            Toast.makeText(
                context,
                context.getString(ForkR.string.profile_sync_id_copied, profileId),
                Toast.LENGTH_SHORT,
            ).show()
        }

        fun lockToDefault() {
            viewModel.profileManager.lockToDefault()
            Toast.makeText(
                context,
                context.getString(ForkR.string.profile_locked_toast),
                Toast.LENGTH_SHORT,
            ).show()
        }

        fun activateProfile(target: ProfileConfig) {
            if (target.profileId == activeProfile.profileId) return
            when (target.authPolicy) {
                ProfileAuthPolicy.NONE -> {
                    viewModel.profileManager.switchToOpenProfile(target.profileId)
                    Toast.makeText(
                        context,
                        context.getString(ForkR.string.profile_switched_toast, target.displayName),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                ProfileAuthPolicy.APP_PIN -> {
                    showPinDialog = true
                }
                ProfileAuthPolicy.BIOMETRIC_OR_DEVICE,
                ProfileAuthPolicy.BIOMETRIC_OR_PIN,
                -> {
                    val activity = context.findFragmentActivity()
                    if (activity != null && activity.isAuthenticationSupported()) {
                        scope.launch {
                            val ok = activity.authenticate(
                                title = context.getString(
                                    ForkR.string.profile_biometric_prompt_title,
                                    target.displayName,
                                ),
                                subtitle = null,
                            )
                            if (ok) {
                                viewModel.profileManager.activateAfterBiometric(target.profileId)
                                Toast.makeText(
                                    context,
                                    context.getString(ForkR.string.profile_switched_toast, target.displayName),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else if (target.supportsPin) {
                                showPinDialog = true
                            }
                        }
                    } else if (target.supportsPin) {
                        showPinDialog = true
                    } else {
                        Toast.makeText(
                            context,
                            context.getString(ForkR.string.profile_biometric_unavailable),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }

        val pinUnlockTitle = stringResource(ForkR.string.profile_pin_unlock_action)
        val transferTitle = stringResource(ForkR.string.profile_transfer_action)

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(ForkR.string.profile_section_title),
                    navigateUp = { navigator.pop() },
                    actions = {
                        val barActions = buildList<AppBar.AppBarAction> {
                            if (profileState.hasMultipleProfiles) {
                                add(
                                    AppBar.Action(
                                        title = transferTitle,
                                        icon = MaterialSymbols.Rounded.SwapCalls,
                                        onClick = {
                                            scope.launch {
                                                transferCounts = viewModel.profileTransferManager
                                                    .countTransferableInActiveProfile()
                                            }
                                        },
                                    ),
                                )
                            }
                            add(
                                AppBar.Action(
                                    title = pinUnlockTitle,
                                    icon = MaterialSymbols.Rounded.Security,
                                    onClick = { showPinDialog = true },
                                ),
                            )
                        }
                        AppBarActions(barActions)
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = { showCreateDialog = true },
                    icon = { Icon(MaterialSymbols.Rounded.Add, contentDescription = null) },
                    text = { Text(stringResource(ForkR.string.profile_create_action)) },
                )
            },
        ) { contentPadding ->
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = contentPadding.calculateTopPadding() + 8.dp,
                    bottom = contentPadding.calculateBottomPadding() + 88.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (profileState.visibleProfiles.size > 1) {
                    item(key = "switch_hint") {
                        Text(
                            text = stringResource(ForkR.string.profile_tap_to_switch),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }

                if (activeProfile.isHidden) {
                    item(key = "stealth_active_${activeProfile.profileId}") {
                        ProfileCard(
                            profile = activeProfile,
                            isActive = true,
                            isStealthSession = true,
                            hasE2e = remember(activeProfile.profileId, scopeRevision) {
                                viewModel.hasE2ePassphrase(activeProfile.profileId)
                            },
                            onActivate = {},
                            onEdit = { editingProfile = activeProfile },
                            onDelete = { deletingProfile = activeProfile },
                            onCopySyncId = { copySyncId(activeProfile.profileId) },
                            onLockNow = ::lockToDefault,
                        )
                    }
                }

                items(
                    items = profileState.visibleProfiles,
                    key = { it.profileId },
                ) { profile ->
                    val isProfileActive = profile.profileId == activeProfile.profileId
                    val canManage = profile.isDefault || !profile.requiresAuth || isProfileActive
                    val canLock = isProfileActive && !profile.isDefault && profile.requiresAuth
                    ProfileCard(
                        profile = profile,
                        isActive = isProfileActive,
                        isStealthSession = false,
                        hasE2e = remember(profile.profileId, scopeRevision) {
                            viewModel.hasE2ePassphrase(profile.profileId)
                        },
                        onActivate = { activateProfile(profile) },
                        onEdit = if (canManage) ({ editingProfile = profile }) else null,
                        onDelete = if (!profile.isDefault && canManage) ({ deletingProfile = profile }) else null,
                        onCopySyncId = if (!profile.isDefault && canManage) {
                            { copySyncId(profile.profileId) }
                        } else {
                            null
                        },
                        onLockNow = if (canLock) ::lockToDefault else null,
                    )
                }

                item(key = "find_profile") {
                    TextButton(onClick = { showFindDialog = true }) {
                        Text(stringResource(ForkR.string.profile_find_action))
                    }
                }

                item(key = "isolation_info") {
                    Text(
                        text = stringResource(ForkR.string.profile_isolation_info),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                    )
                }
            }
        }

        if (showFindDialog) {
            FindProfileDialog(
                isSyncConnected = remember { viewModel.isSyncConnected() },
                onDismiss = { showFindDialog = false },
                onFind = viewModel::findPrivateProfiles,
                onAdd = viewModel::addFoundProfile,
                onAdded = { added ->
                    showFindDialog = false
                    Toast.makeText(
                        context,
                        context.getString(ForkR.string.profile_switched_toast, added.displayName),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
        }

        if (showPinDialog) {
            ProfilePinDialog(
                onDismiss = { showPinDialog = false },
                onVerifyPin = { pin -> viewModel.profileManager.unlockByPin(pin) },
                onUnlocked = { unlocked ->
                    showPinDialog = false
                    Toast.makeText(
                        context,
                        context.getString(ForkR.string.profile_switched_toast, unlocked.displayName),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
        }

        transferCounts?.let { counts ->
            MoveToProfileDialog(
                profileState = profileState,
                bulkCounts = counts,
                isMoving = isTransferring,
                onVerifyPin = { pin -> viewModel.profileManager.verifyProfileByPin(pin) },
                onDismiss = { if (!isTransferring) transferCounts = null },
                onConfirm = { targetProfileId, includeLibrary, includeNonLibraryHistory ->
                    isTransferring = true
                    scope.launch {
                        val result = viewModel.profileTransferManager.moveAllFromActiveProfile(
                            targetProfileId = targetProfileId,
                            includeLibrary = includeLibrary,
                            includeNonLibraryHistory = includeNonLibraryHistory,
                        )
                        isTransferring = false
                        result
                            .onSuccess { summary ->
                                transferCounts = null
                                Toast.makeText(
                                    context,
                                    context.getString(
                                        ForkR.string.profile_move_success_toast,
                                        summary.movedCount,
                                        summary.targetProfileName,
                                    ),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                            .onFailure { err ->
                                Toast.makeText(
                                    context,
                                    err.message ?: "Transfer failed",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                    }
                },
            )
        }

        if (showCreateDialog || editingProfile != null) {
            val existingHasE2e = remember(editingProfile?.profileId, scopeRevision) {
                editingProfile?.let { viewModel.hasE2ePassphrase(it.profileId) } ?: false
            }
            ProfileEditorDialog(
                existing = editingProfile,
                existingHasE2e = existingHasE2e,
                categories = categories,
                isSaving = isSaving,
                onDismiss = {
                    if (!isSaving) {
                        showCreateDialog = false
                        editingProfile = null
                    }
                },
                onSave = {
                        name,
                        customId,
                        policy,
                        pin,
                        e2ePass,
                        clearE2e,
                        isHidden,
                        isNsfw,
                        secureScreen,
                        autoLock,
                        catIds,
                        autoCat,
                    ->
                    if (isSaving) return@ProfileEditorDialog
                    isSaving = true
                    scope.launch {
                        val result = try {
                            viewModel.saveProfile(
                                editingProfileId = editingProfile?.profileId,
                                displayName = name,
                                customProfileId = customId,
                                authPolicy = policy,
                                pin = pin,
                                e2ePassphrase = e2ePass,
                                clearE2ePassphrase = clearE2e,
                                isHidden = isHidden,
                                isNsfwVault = isNsfw,
                                forceSecureScreen = secureScreen,
                                autoLockOnBackground = autoLock,
                                selectedCategoryIds = catIds,
                                autoCreateCategory = autoCat,
                            )
                        } finally {
                            isSaving = false
                        }
                        result.onSuccess { saved ->
                            showCreateDialog = false
                            editingProfile = null
                            if (saved.isHidden) {
                                Toast.makeText(
                                    context,
                                    context.getString(ForkR.string.profile_stealth_created_toast),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }.onFailure { err ->
                            Toast.makeText(
                                context,
                                err.message ?: err::class.simpleName.orEmpty(),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                },
            )
        }

        deletingProfile?.let { target ->
            AlertDialog(
                onDismissRequest = { deletingProfile = null },
                title = { Text(stringResource(ForkR.string.profile_delete_title)) },
                text = { Text(stringResource(ForkR.string.profile_delete_body, target.displayName)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.deleteProfile(target.profileId).onFailure { err ->
                                Toast.makeText(
                                    context,
                                    err.message ?: err::class.simpleName.orEmpty(),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                            deletingProfile = null
                        },
                    ) {
                        Text(
                            text = stringResource(ForkR.string.profile_delete_action),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deletingProfile = null }) {
                        Text(stringResource(ForkR.string.sync_cancel))
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCard(
    profile: ProfileConfig,
    isActive: Boolean,
    isStealthSession: Boolean,
    hasE2e: Boolean,
    onActivate: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onCopySyncId: (() -> Unit)?,
    onLockNow: (() -> Unit)?,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val hasOverflowActions = onEdit != null || onCopySyncId != null || onDelete != null
    val containerColor = if (isActive) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val avatarBg = when {
        isStealthSession -> MaterialTheme.colorScheme.tertiaryContainer
        isActive -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val avatarFg = when {
        isStealthSession -> MaterialTheme.colorScheme.onTertiaryContainer
        isActive -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = !isActive, onClick = onActivate),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(avatarBg),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isStealthSession || profile.isHidden) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Security,
                            contentDescription = null,
                            tint = avatarFg,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        val initial = profile.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P"
                        Text(
                            text = initial,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = avatarFg,
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = profile.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = if (profile.isDefault) {
                        stringResource(ForkR.string.profile_default_workspace)
                    } else if (profile.categoryIds.isEmpty()) {
                        stringResource(ForkR.string.profile_categories_none)
                    } else {
                        stringResource(ForkR.string.profile_categories_count, profile.categoryIds.size)
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (onLockNow != null) {
                        FilledTonalButton(
                            onClick = onLockNow,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = stringResource(ForkR.string.profile_lock_now),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    } else if (isActive) {
                        Icon(
                            imageVector = MaterialSymbols.RoundedFilled.CheckCircle,
                            contentDescription = stringResource(ForkR.string.profile_active_badge),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (profile.requiresAuth) {
                                MaterialSymbols.Rounded.Security
                            } else {
                                MaterialSymbols.AutoMirroredRounded.ArrowRight
                            },
                            contentDescription = stringResource(
                                if (profile.requiresAuth) {
                                    ForkR.string.profile_unlock_action
                                } else {
                                    ForkR.string.profile_switch_action
                                },
                            ),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    if (hasOverflowActions) {
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.MoreVert,
                                    contentDescription = stringResource(ForkR.string.profile_edit_title),
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                if (onEdit != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(ForkR.string.profile_edit_title)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = MaterialSymbols.Rounded.Edit,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onEdit()
                                        },
                                    )
                                }
                                if (onCopySyncId != null) {
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(stringResource(ForkR.string.profile_copy_sync_id))
                                                Text(
                                                    text = profile.profileId,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = MaterialSymbols.Rounded.ContentCopy,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onCopySyncId()
                                        },
                                    )
                                }
                                if (onDelete != null) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = stringResource(ForkR.string.profile_delete_action),
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = MaterialSymbols.Rounded.Delete,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onDelete()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isActive) {
                    ProfileBadgePill(
                        text = stringResource(ForkR.string.profile_active_badge),
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                if (isStealthSession) {
                    ProfileBadgePill(
                        text = stringResource(ForkR.string.profile_stealth_badge),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
                if (hasE2e) {
                    ProfileBadgePill(
                        text = stringResource(ForkR.string.profile_e2e_badge),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                if (profile.isNsfwVault) {
                    ProfileBadgePill(
                        text = stringResource(ForkR.string.profile_nsfw_badge),
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                if (profile.forceSecureScreen) {
                    ProfileBadgePill(
                        text = stringResource(ForkR.string.profile_secure_badge),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ProfileBadgePill(
                    text = authPolicyLabel(profile.authPolicy),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ProfileBadgePill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun authPolicyLabel(policy: ProfileAuthPolicy): String = when (policy) {
    ProfileAuthPolicy.NONE -> stringResource(ForkR.string.profile_auth_open)
    ProfileAuthPolicy.BIOMETRIC_OR_DEVICE -> stringResource(ForkR.string.profile_auth_biometric)
    ProfileAuthPolicy.APP_PIN -> stringResource(ForkR.string.profile_auth_pin)
    ProfileAuthPolicy.BIOMETRIC_OR_PIN -> stringResource(ForkR.string.profile_auth_biometric_or_pin)
}

@Composable
private fun ProfileEditorDialog(
    existing: ProfileConfig?,
    existingHasE2e: Boolean,
    categories: List<Category>,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (
        displayName: String,
        customProfileId: String?,
        authPolicy: ProfileAuthPolicy,
        pin: String?,
        e2ePassphrase: String?,
        clearE2ePassphrase: Boolean,
        isHidden: Boolean,
        isNsfwVault: Boolean,
        forceSecureScreen: Boolean,
        autoLockOnBackground: Boolean,
        categoryIds: Set<Long>,
        autoCreateCategory: Boolean,
    ) -> Unit,
) {
    val isDefault = existing?.isDefault == true
    var displayName by remember(existing) { mutableStateOf(existing?.displayName.orEmpty()) }
    var customProfileId by remember(existing) { mutableStateOf("") }
    var authPolicy by remember(existing) {
        mutableStateOf(existing?.authPolicy ?: ProfileAuthPolicy.BIOMETRIC_OR_PIN)
    }
    var pin by remember(existing) { mutableStateOf("") }
    var e2ePassphrase by remember(existing) { mutableStateOf("") }
    var clearE2ePassphrase by remember(existing) { mutableStateOf(false) }
    var isHidden by remember(existing) { mutableStateOf(existing?.isHidden ?: false) }
    var isNsfwVault by remember(existing) { mutableStateOf(existing?.isNsfwVault ?: false) }
    var forceSecureScreen by remember(existing) { mutableStateOf(existing?.forceSecureScreen ?: !isDefault) }
    var autoLockOnBackground by remember(existing) { mutableStateOf(existing?.autoLockOnBackground ?: !isDefault) }
    var selectedCategories by remember(existing) { mutableStateOf(existing?.categoryIds ?: emptySet()) }
    var autoCreateCategory by remember(existing) { mutableStateOf(existing == null) }

    val availablePolicies = if (isHidden) {
        listOf(ProfileAuthPolicy.APP_PIN, ProfileAuthPolicy.BIOMETRIC_OR_PIN)
    } else {
        ProfileAuthPolicy.entries
    }
    val needsPin = !isDefault && (
        isHidden || authPolicy == ProfileAuthPolicy.APP_PIN || authPolicy == ProfileAuthPolicy.BIOMETRIC_OR_PIN
        )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (existing == null) ForkR.string.profile_create_action else ForkR.string.profile_edit_title,
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text(stringResource(ForkR.string.profile_field_name)) },
                    singleLine = true,
                    enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (existing == null) {
                    var showSyncIdField by remember { mutableStateOf(false) }
                    TextButton(
                        onClick = { showSyncIdField = !showSyncIdField },
                        enabled = !isSaving,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(ForkR.string.profile_link_existing_id_toggle),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    AnimatedVisibility(visible = showSyncIdField) {
                        OutlinedTextField(
                            value = customProfileId,
                            onValueChange = { customProfileId = it },
                            label = { Text(stringResource(ForkR.string.profile_field_sync_id)) },
                            supportingText = { Text(stringResource(ForkR.string.profile_field_sync_id_hint)) },
                            singleLine = true,
                            enabled = !isSaving,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (!isDefault) {
                    Text(
                        text = stringResource(ForkR.string.profile_field_auth_policy),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    availablePolicies.forEach { policy ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isSaving) { authPolicy = policy },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = authPolicy == policy,
                                onClick = { authPolicy = policy },
                                enabled = !isSaving,
                            )
                            Text(authPolicyLabel(policy), style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    if (needsPin) {
                        OutlinedTextField(
                            value = pin,
                            onValueChange = { input ->
                                if (input.length <= MAX_PROFILE_PIN_LENGTH && input.all(Char::isDigit)) {
                                    pin = input
                                }
                            },
                            label = {
                                Text(
                                    stringResource(
                                        if (existing?.pinHash != null) {
                                            ForkR.string.profile_field_pin_keep
                                        } else {
                                            ForkR.string.profile_field_pin
                                        },
                                    ),
                                )
                            },
                            singleLine = true,
                            enabled = !isSaving,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    OutlinedTextField(
                        value = e2ePassphrase,
                        onValueChange = {
                            e2ePassphrase = it
                            if (it.isNotEmpty()) clearE2ePassphrase = false
                        },
                        label = {
                            Text(
                                stringResource(
                                    if (existingHasE2e) {
                                        ForkR.string.profile_field_e2e_passphrase_keep
                                    } else {
                                        ForkR.string.profile_field_e2e_passphrase
                                    },
                                ),
                            )
                        },
                        supportingText = {
                            Text(stringResource(ForkR.string.profile_field_e2e_hint))
                        },
                        singleLine = true,
                        enabled = !isSaving && !clearE2ePassphrase,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (existing != null && existingHasE2e) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isSaving) {
                                    clearE2ePassphrase = !clearE2ePassphrase
                                    if (clearE2ePassphrase) e2ePassphrase = ""
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = clearE2ePassphrase,
                                onCheckedChange = { checked ->
                                    clearE2ePassphrase = checked
                                    if (checked) e2ePassphrase = ""
                                },
                                enabled = !isSaving,
                            )
                            Text(
                                text = stringResource(ForkR.string.profile_field_e2e_clear),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    ToggleRow(
                        title = stringResource(ForkR.string.profile_field_stealth),
                        subtitle = stringResource(ForkR.string.profile_field_stealth_summary),
                        checked = isHidden,
                        onCheckedChange = {
                            isHidden = it
                            val allowsPin = authPolicy == ProfileAuthPolicy.APP_PIN ||
                                authPolicy == ProfileAuthPolicy.BIOMETRIC_OR_PIN
                            if (it && !allowsPin) {
                                authPolicy = ProfileAuthPolicy.APP_PIN
                            }
                        },
                    )
                    ToggleRow(
                        title = stringResource(ForkR.string.profile_field_nsfw),
                        checked = isNsfwVault,
                        onCheckedChange = { isNsfwVault = it },
                    )
                }

                ToggleRow(
                    title = stringResource(ForkR.string.profile_field_secure_screen),
                    checked = forceSecureScreen,
                    onCheckedChange = { forceSecureScreen = it },
                )

                if (!isDefault) {
                    if (authPolicy != ProfileAuthPolicy.NONE) {
                        ToggleRow(
                            title = stringResource(ForkR.string.profile_field_auto_lock),
                            subtitle = stringResource(ForkR.string.profile_field_auto_lock_summary),
                            checked = autoLockOnBackground,
                            onCheckedChange = { autoLockOnBackground = it },
                        )
                    }

                    HorizontalDivider()

                    if (existing == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isSaving) { autoCreateCategory = !autoCreateCategory },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = autoCreateCategory,
                                onCheckedChange = { autoCreateCategory = it },
                                enabled = !isSaving,
                            )
                            Text(
                                text = stringResource(ForkR.string.profile_field_auto_category),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }

                    Text(
                        text = stringResource(ForkR.string.profile_field_categories),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = stringResource(ForkR.string.profile_field_categories_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    categories.forEach { category ->
                        val checked = category.id in selectedCategories
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isSaving) {
                                    selectedCategories = if (checked) {
                                        selectedCategories - category.id
                                    } else {
                                        selectedCategories + category.id
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    selectedCategories = if (isChecked) {
                                        selectedCategories + category.id
                                    } else {
                                        selectedCategories - category.id
                                    }
                                },
                                enabled = !isSaving,
                            )
                            Text(category.name, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        displayName,
                        customProfileId.ifBlank { null },
                        authPolicy,
                        pin.ifBlank { null },
                        e2ePassphrase.ifBlank { null },
                        clearE2ePassphrase,
                        isHidden,
                        isNsfwVault,
                        forceSecureScreen,
                        if (authPolicy == ProfileAuthPolicy.NONE) false else autoLockOnBackground,
                        selectedCategories,
                        autoCreateCategory,
                    )
                },
                enabled = !isSaving && displayName.isNotBlank(),
            ) {
                Text(stringResource(ForkR.string.profile_save_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text(stringResource(ForkR.string.sync_cancel))
            }
        },
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
