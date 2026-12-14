package com.example.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.service.ServerStatus
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.SettingsScreen
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

sealed interface AppRoute {
    @Serializable
    data object Sms : AppRoute

    @Serializable
    data object Settings : AppRoute

    @Serializable
    data object Logs : AppRoute
}

private data class NavDestinationItem(
    val route: AppRoute,
    val labelRes: Int,
    val icon: ImageVector,
    val testTag: String
)

private val navItems = listOf(
    NavDestinationItem(AppRoute.Sms, R.string.nav_sms, Icons.Default.Sms, "nav_sms"),
    NavDestinationItem(AppRoute.Settings, R.string.nav_settings, Icons.Default.Build, "nav_settings"),
    NavDestinationItem(AppRoute.Logs, R.string.nav_logs, Icons.AutoMirrored.Filled.Article, "nav_logs")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenSmsApp(
    viewModel: MainViewModel,
    widthSizeClass: WindowWidthSizeClass
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val serverState by viewModel.serverState.collectAsStateWithLifecycle()
    val networkIps by viewModel.networkIps.collectAsStateWithLifecycle()
    val settingsState by viewModel.settingsState.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val hasSmsPermission by viewModel.hasSmsPermission.collectAsStateWithLifecycle()

    val showSnackbar: (String) -> Unit = { message ->
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    val startAfterPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.onPermissionsUpdated()
        viewModel.startServer()
    }

    val requestPermissionsOnlyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.onPermissionsUpdated()
    }

    val useNavigationRail = widthSizeClass != WindowWidthSizeClass.Compact

    fun navigateTo(route: AppRoute) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
        if (route == AppRoute.Logs) {
            viewModel.refreshLogs()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                actions = {
                    IconButton(
                        onClick = { viewModel.refreshStatus() },
                        modifier = Modifier.testTag("refresh_status_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.action_refresh_status)
                        )
                    }
                }
            )
        },
        bottomBar = {
            if (!useNavigationRail) {
                NavigationBar {
                    navItems.forEach { item ->
                        val selected = currentDestination?.hasRoute(item.route::class) == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = { navigateTo(item.route) },
                            icon = { Icon(item.icon, contentDescription = null) },
                            label = { Text(stringResource(item.labelRes)) },
                            modifier = Modifier.testTag(item.testTag)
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
            if (useNavigationRail) {
                NavigationRail {
                    navItems.forEach { item ->
                        val selected = currentDestination?.hasRoute(item.route::class) == true
                        NavigationRailItem(
                            selected = selected,
                            onClick = { navigateTo(item.route) },
                            icon = { Icon(item.icon, contentDescription = null) },
                            label = { Text(stringResource(item.labelRes)) },
                            modifier = Modifier.testTag(item.testTag)
                        )
                    }
                }
            }

            NavHost(
                navController = navController,
                startDestination = AppRoute.Sms,
                modifier = Modifier.weight(1f)
            ) {
                composable<AppRoute.Sms> {
                    HomeScreen(
                        serverState = serverState,
                        networkIps = networkIps,
                        hasApiKey = settingsState.hasApiKey,
                        hasSmsPermission = hasSmsPermission,
                        onToggleServer = {
                            val isRunning = serverState.status == ServerStatus.RUNNING ||
                                serverState.status == ServerStatus.STARTING
                            if (isRunning) {
                                viewModel.toggleServer()
                            } else if (!viewModel.checkSmsPermissions()) {
                                startAfterPermissionLauncher.launch(viewModel.requiredPermissions())
                            } else {
                                viewModel.toggleServer()
                            }
                        },
                        onRequestPermissions = {
                            requestPermissionsOnlyLauncher.launch(viewModel.requiredPermissions())
                        },
                        onNavigateToSettings = { navigateTo(AppRoute.Settings) },
                        onShowMessage = showSnackbar
                    )
                }

                composable<AppRoute.Settings> {
                    SettingsScreen(
                        state = settingsState,
                        onPortChanged = { viewModel.updatePortInput(it) },
                        onSave = { boot -> viewModel.saveSettings(boot) },
                        onReset = { viewModel.resetSettings() },
                        onGenerateKey = { viewModel.generateNewApiKey() },
                        onShowMessage = showSnackbar
                    )
                }

                composable<AppRoute.Logs> {
                    LogsScreen(
                        logs = logs,
                        onRefresh = { viewModel.refreshLogs() },
                        onClear = { viewModel.clearLogs() },
                        onShowMessage = showSnackbar
                    )
                }
            }
        }
    }
}
