package com.freeftp.app

import android.net.Uri
import android.content.Intent
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Bundle
import android.view.WindowManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation.compose.currentBackStackEntryAsState
import com.freeftp.app.ui.AppNavigationDrawer
import com.freeftp.app.ui.ServerConnectionDialogs
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.freeftp.app.transfer.TransferService
import com.freeftp.app.ui.BrowserScreen
import com.freeftp.app.ui.BrowserViewModel
import com.freeftp.app.ui.FileViewerScreen
import com.freeftp.app.ui.FileViewerViewModel
import com.freeftp.app.ui.VibetransferTheme
import com.freeftp.app.ui.ServerEditScreen
import com.freeftp.app.ui.ServerEditViewModel
import com.freeftp.app.ui.ServerListScreen
import com.freeftp.app.ui.ServerListViewModel
import com.freeftp.app.ui.SettingsScreen
import com.freeftp.app.ui.TransfersScreen

private object Routes {
    const val SERVERS = "servers"
    const val EDIT = "servers/edit"
    const val BROWSE = "browse"
    const val TRANSFERS = "transfers"
    const val VIEWER = "viewer"
    const val SETTINGS = "settings"
}

class MainActivity : ComponentActivity() {
    private var openQueue by mutableIntStateOf(0)
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(TransferService.OPEN_QUEUE, false)) openQueue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(TransferService.OPEN_QUEUE, false)) openQueue++
        setContent {
            val container = applicationContext.appContainer
            val preferences by container.settings.settings.collectAsStateWithLifecycle()
            val active = if (preferences.keepScreenOn) {
                val tasks by container.session.transfers.transfers.collectAsStateWithLifecycle()
                tasks.any { it.state.isActive && it.state != com.freeftp.app.transfer.TransferState.QUEUED }
            } else false
            LaunchedEffect(active) {
                if (active) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            VibetransferTheme(preferences.theme) {
                val nav = rememberNavController()
                LaunchedEffect(openQueue) {
                    if (openQueue > 0) nav.navigate(Routes.TRANSFERS) { launchSingleTop = true }
                }
                FreeFtpNavHost(nav, container)
            }
        }
        val preferences = getSharedPreferences("notification-request", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && !preferences.getBoolean("asked", false)) {
            preferences.edit().putBoolean("asked", true).apply()
            requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun FreeFtpNavHost(navController: NavHostController, container: AppContainer) {
    val servers: ServerListViewModel = viewModel(factory = ServerListViewModel.Factory(container))
    val serverState by servers.state.collectAsStateWithLifecycle()
    val currentProfile by container.session.profile.collectAsStateWithLifecycle()
    val entry by navController.currentBackStackEntryAsState()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val openNavigation: () -> Unit = { scope.launch { drawer.open() } }
    val goHome: () -> Unit = {
        navController.popBackStack(Routes.SERVERS, inclusive = false)
    }
    val connected: () -> Unit = {
        // Discard the previous browser and preview ViewModels after a successful switch.
        navController.navigate(Routes.BROWSE) {
            popUpTo(Routes.SERVERS) { inclusive = false }
        }
    }
    fun navigateFromDrawer(route: String) {
        scope.launch {
            drawer.close()
            if (navController.currentDestination?.route != route &&
                !navController.popBackStack(route, inclusive = false)
            ) {
                navController.navigate(route) { launchSingleTop = true }
            }
        }
    }
    LaunchedEffect(entry?.destination?.route, drawer.isOpen) { servers.refresh() }
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            AppNavigationDrawer(
                profiles = container.groups.ordered(serverState.profiles),
                currentProfile = currentProfile,
                currentRoute = entry?.destination?.route,
                onHome = { scope.launch { drawer.close(); goHome() } },
                onTransfers = { navigateFromDrawer(Routes.TRANSFERS) },
                onSettings = { navigateFromDrawer(Routes.SETTINGS) },
                onAddServer = { navigateFromDrawer(Routes.EDIT) },
                onServer = { profile ->
                    scope.launch {
                        drawer.close()
                        if (profile == container.session.profile.value) {
                            container.groups.visited(profile.id)
                            if (navController.currentDestination?.route != Routes.BROWSE &&
                                !navController.popBackStack(Routes.BROWSE, inclusive = false)
                            ) {
                                connected()
                            }
                        } else {
                            servers.connect(profile, connected)
                        }
                    }
                },
            )
        },
    ) {
        AppNavHost(navController, container, servers, openNavigation, !drawer.isClosed, connected)
    }
    BackHandler(enabled = !drawer.isClosed) { scope.launch { drawer.close() } }
    ServerConnectionDialogs(servers, connected)
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    container: AppContainer,
    servers: ServerListViewModel,
    onOpenNavigation: () -> Unit,
    navigationOpen: Boolean,
    onConnected: () -> Unit,
) {
    NavHost(navController = navController, startDestination = Routes.SERVERS) {
        composable(Routes.SERVERS) {
            ServerListScreen(
                viewModel = servers,
                onOpenNavigation = onOpenNavigation,
                onAddServer = { navController.navigate(Routes.EDIT) },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                onOpenTransfers = { navController.navigate(Routes.TRANSFERS) },
                onEditServer = { navController.navigate("${Routes.EDIT}?id=$it") },
                onConnected = onConnected,
            )
        }

        composable("${Routes.EDIT}?id={id}") { entry ->
            val id = entry.arguments?.getString("id")
            ServerEditScreen(
                viewModel = viewModel(
                    key = "edit-${id ?: "new"}",
                    factory = ServerEditViewModel.Factory(container, id),
                ),
                onDone = { navController.popBackStack() },
                onOpenNavigation = onOpenNavigation,
            )
        }

        composable(Routes.EDIT) {
            ServerEditScreen(
                viewModel = viewModel(key = "edit-new", factory = ServerEditViewModel.Factory(container, null)),
                onDone = { navController.popBackStack() },
                onOpenNavigation = onOpenNavigation,
            )
        }

        composable(Routes.BROWSE) {
            BrowserScreen(
                viewModel = viewModel(factory = BrowserViewModel.Factory(container)),
                onOpenNavigation = onOpenNavigation,
                navigationOpen = navigationOpen,
                onDisconnected = {
                    navController.popBackStack(Routes.SERVERS, inclusive = false)
                },
                onOpenTransfers = { navController.navigate(Routes.TRANSFERS) },
                // Remote paths contain slashes and spaces, so they travel encoded.
                onViewFile = { path ->
                    navController.navigate("${Routes.VIEWER}?path=${Uri.encode(path)}")
                },
            )
        }

        composable("${Routes.VIEWER}?path={path}") { entry ->
            val path = entry.arguments?.getString("path").orEmpty()
            FileViewerScreen(
                viewModel = viewModel(
                    key = "viewer-$path",
                    factory = FileViewerViewModel.Factory(container, path),
                ),
                onOpenNavigation = onOpenNavigation,
            )
        }

        composable(Routes.TRANSFERS) {
            val context = LocalContext.current
            TransfersScreen(
                manager = container.session.transfers,
                onOpenNavigation = onOpenNavigation,
                onOpenFile = { status ->
                    openDownloadedFile(context, status)?.let { problem ->
                        Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
                    }
                },
            )
        }

        composable(Routes.SETTINGS) {
            SettingsScreen(
                downloads = container.downloads,
                store = container.settings,
                engineVersion = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { container.rclone.version } },
                onOpenNavigation = onOpenNavigation,
            )
        }
    }
}
