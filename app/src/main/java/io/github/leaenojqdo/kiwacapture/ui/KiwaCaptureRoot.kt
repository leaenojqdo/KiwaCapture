package io.github.leaenojqdo.kiwacapture.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import io.github.leaenojqdo.kiwacapture.R
import io.github.leaenojqdo.kiwacapture.ui.components.AeroBackdrop
import io.github.leaenojqdo.kiwacapture.ui.screens.ActivityScreen
import io.github.leaenojqdo.kiwacapture.ui.screens.ChannelsScreen
import io.github.leaenojqdo.kiwacapture.ui.screens.DashboardScreen
import io.github.leaenojqdo.kiwacapture.ui.screens.RecordingsScreen
import io.github.leaenojqdo.kiwacapture.ui.screens.RecoveryScreen
import io.github.leaenojqdo.kiwacapture.ui.screens.SettingsScreen
import io.github.leaenojqdo.kiwacapture.ui.screens.AccountWebViewScreen
import io.github.leaenojqdo.kiwacapture.security.AccountPlatform
import io.github.leaenojqdo.kiwacapture.ui.theme.KiwaCaptureTheme
import io.github.leaenojqdo.kiwacapture.ui.theme.LocalAeroPalette

enum class KiwaDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME("dashboard", R.string.nav_home, Icons.Filled.Home, Icons.Outlined.Home),
    CHANNELS("channels", R.string.nav_channels, Icons.Filled.LiveTv, Icons.Outlined.LiveTv),
    RECORDINGS("recordings", R.string.nav_recordings, Icons.Filled.VideoLibrary, Icons.Outlined.VideoLibrary),
    RECOVERY("recovery", R.string.nav_recovery, Icons.Filled.Restore, Icons.Outlined.Restore),
    ACTIVITY("activity", R.string.nav_activity, Icons.Filled.Terminal, Icons.Outlined.Terminal),
    SETTINGS("settings", R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
}

@Composable
fun KiwaCaptureRoot(viewModel: KiwaCaptureViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val stripchatCookies = remember(uiState.secretsStatus.revision) { viewModel.stripchatCookiesForRecovery() }
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val isAccountBrowser = currentDestination?.route?.startsWith("account-browser/") == true

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    fun navigateTo(dest: KiwaDestination) {
        navController.navigate(dest.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    KiwaCaptureTheme(darkGlass = uiState.settings.darkGlassTheme) {
        val palette = LocalAeroPalette.current
        val recoveryCount = uiState.coordinator.recoveryStagedFiles.size

        AeroBackdrop {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useRail = maxWidth >= 600.dp

                Scaffold(
                    containerColor = Color.Transparent,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                        if (!useRail && !isAccountBrowser) {
                            NavigationBar(
                                containerColor = palette.navContainer,
                                windowInsets = WindowInsets.navigationBars
                            ) {
                                KiwaDestination.entries.forEach { dest ->
                                    val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { navigateTo(dest) },
                                        icon = {
                                            DestinationIcon(
                                                dest = dest,
                                                selected = selected,
                                                recoveryCount = recoveryCount
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = stringResource(dest.labelRes),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        alwaysShowLabel = false,
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = palette.accentAqua,
                                            selectedTextColor = palette.accentAqua,
                                            indicatorColor = palette.accentAqua.copy(alpha = 0.16f),
                                            unselectedIconColor = palette.textSecondary,
                                            unselectedTextColor = palette.textSecondary
                                        ),
                                        modifier = Modifier.testTag("nav_${dest.route}")
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (useRail && !isAccountBrowser) {
                            NavigationRail(
                                containerColor = palette.navContainer,
                                modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                            ) {
                                KiwaDestination.entries.forEach { dest ->
                                    val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = { navigateTo(dest) },
                                        icon = {
                                            DestinationIcon(
                                                dest = dest,
                                                selected = selected,
                                                recoveryCount = recoveryCount
                                            )
                                        },
                                        label = { Text(stringResource(dest.labelRes)) },
                                        modifier = Modifier.testTag("rail_${dest.route}")
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier.weight(1f).fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            NavHost(
                                navController = navController,
                                startDestination = KiwaDestination.HOME.route
                            ) {
                                composable(KiwaDestination.HOME.route) {
                                    DashboardScreen(
                                        uiState = uiState,
                                        onStartService = viewModel::startService,
                                        onStopService = viewModel::stopService,
                                        onOpenChannels = { navigateTo(KiwaDestination.CHANNELS) },
                                        onOpenRecovery = { navigateTo(KiwaDestination.RECOVERY) },
                                        onOpenRecordings = { navigateTo(KiwaDestination.RECORDINGS) }
                                    )
                                }
                                composable(KiwaDestination.CHANNELS.route) {
                                    ChannelsScreen(
                                        uiState = uiState,
                                        onAddChannel = viewModel::addChannel,
                                        onUpdateChannel = viewModel::updateChannel,
                                        onToggleEnabled = viewModel::setChannelEnabled,
                                        onRemoveChannel = viewModel::removeChannel,
                                        stripchatCookies = stripchatCookies,
                                        onRecoverStripchat = viewModel::submitStripchatRecovery
                                    )
                                }
                                composable(KiwaDestination.RECORDINGS.route) {
                                    RecordingsScreen(
                                        uiState = uiState,
                                        onExportFile = viewModel::exportStagedFile,
                                        onExportAll = viewModel::exportAllPendingCompleted,
                                        onRefresh = viewModel::refreshStaging
                                    )
                                }
                                composable(KiwaDestination.RECOVERY.route) {
                                    RecoveryScreen(
                                        uiState = uiState,
                                        onExportRecovery = viewModel::exportStagedFile,
                                        onDiscardRecovery = viewModel::discardRecoveryFile,
                                        onRefresh = viewModel::refreshStaging
                                    )
                                }
                                composable(KiwaDestination.ACTIVITY.route) {
                                    ActivityScreen(
                                        uiState = uiState,
                                        onClearLogs = viewModel::clearLogs,
                                        onExportLogs = viewModel::exportLogs
                                    )
                                }
                                composable(KiwaDestination.SETTINGS.route) {
                                    SettingsScreen(
                                        uiState = uiState,
                                        onUpdateSettings = viewModel::updateSettings,
                                        onSaveSafFolder = viewModel::saveSafFolder,
                                        onResetFolder = viewModel::resetToDefaultFolder,
                                        onSaveSecrets = viewModel::saveSecrets,
                                        onClearSecrets = viewModel::clearSecrets,
                                        onRefreshBattery = viewModel::refreshBatteryStatus,
                                        onOpenAccount = { platform ->
                                            navController.navigate("account-browser/${platform.site}")
                                        },
                                        onDeleteAccount = viewModel::deleteAccountSession,
                                        selectiveDeleteSupported = viewModel.accountSelectiveDeleteSupported(),
                                        cookieInfoSupported = viewModel.accountCookieInfoSupported()
                                    )
                                }
                                composable("account-browser/stripchat") {
                                    AccountWebViewScreen(
                                        platform = AccountPlatform.STRIPCHAT,
                                        onClose = { navController.popBackStack() },
                                        onBrowserClosed = viewModel::refreshAccountSessions
                                    )
                                }
                                composable("account-browser/chaturbate") {
                                    AccountWebViewScreen(
                                        platform = AccountPlatform.CHATURBATE,
                                        onClose = { navController.popBackStack() },
                                        onBrowserClosed = viewModel::refreshAccountSessions
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DestinationIcon(
    dest: KiwaDestination,
    selected: Boolean,
    recoveryCount: Int
) {
    val icon = if (selected) dest.selectedIcon else dest.unselectedIcon
    if (dest == KiwaDestination.RECOVERY && recoveryCount > 0) {
        BadgedBox(badge = { Badge { Text(recoveryCount.toString()) } }) {
            Icon(icon, contentDescription = stringResource(dest.labelRes))
        }
    } else {
        Icon(icon, contentDescription = stringResource(dest.labelRes))
    }
}
