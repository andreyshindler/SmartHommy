package com.smarthommy.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.smarthommy.app.data.session.SessionState
import com.smarthommy.app.ui.HomeViewModel
import com.smarthommy.app.ui.appContainer
import com.smarthommy.app.ui.automations.AutomationEditorRoute
import com.smarthommy.app.ui.automations.AutomationsRoute
import com.smarthommy.app.ui.automations.SceneEditorRoute
import com.smarthommy.app.ui.containerViewModel
import com.smarthommy.app.ui.device.DeviceRoute
import com.smarthommy.app.ui.home.HomeRoute
import com.smarthommy.app.ui.integrations.ConnectRoute
import com.smarthommy.app.ui.integrations.IntegrationsRoute
import com.smarthommy.app.ui.login.LoginRoute
import com.smarthommy.app.ui.google.GoogleRoute
import com.smarthommy.app.ui.notifications.NotificationsRoute
import com.smarthommy.app.ui.presence.PresenceRoute
import com.smarthommy.app.ui.quick.QuickControlsRoute
import com.smarthommy.app.ui.rooms.RoomEditorRoute
import com.smarthommy.app.ui.rooms.RoomsRoute
import com.smarthommy.app.ui.settings.SettingsRoute
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import com.smarthommy.app.ui.theme.SmartHommyTheme

class MainActivity : ComponentActivity() {
    /** A screen to open, asked for by a Quick Settings tile that isn't set up yet. */
    private val open = androidx.compose.runtime.mutableStateOf<String?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        open.value = intent.getStringExtra(EXTRA_OPEN)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) open.value = intent.getStringExtra(EXTRA_OPEN)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Palette.Ground.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Palette.NavBar.toArgb()),
        )
        super.onCreate(savedInstanceState)
        setContent {
            SmartHommyTheme {
                val session by appContainer().session.state.collectAsStateWithLifecycle()
                when (val s = session) {
                    SessionState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    is SessionState.LoggedOut -> LoginRoute(s.message)
                    is SessionState.LoggedIn -> SignedInApp(open.value) { open.value = null }
                }
            }
        }
    }

    companion object {
        const val EXTRA_OPEN = "open"
        const val OPEN_QUICK_CONTROLS = "quick-controls"
    }
}

private object Routes {
    const val HOME = "home"
    const val AUTOMATIONS = "automations"
    const val INTEGRATIONS = "integrations"
    const val SETTINGS = "settings"
    const val GOOGLE = "settings/google"
    const val ROOMS = "settings/rooms"
    const val NOTIFICATIONS = "settings/notifications"
    const val PRESENCE = "settings/presence"
    const val QUICK = "settings/quick"
    const val ROOM = "room/{id}"
    fun room(id: String?) = "room/${id ?: NEW}"
    const val DEVICE = "device/{id}"
    const val CONNECT = "connect/{id}"
    const val AUTOMATION = "automation/{id}"
    const val SCENE = "scene/{id}"
    private const val NEW = "new"
    fun device(id: String) = "device/$id"
    fun automation(id: String?) = "automation/${id ?: NEW}"
    fun scene(id: String?) = "scene/${id ?: NEW}"
    fun idOrNew(id: String?) = id?.takeIf { it != NEW }
    fun connect(id: String) = "connect/$id"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.HOME, "Home", AppIcons.Home),
    Tab(Routes.AUTOMATIONS, "Automations", AppIcons.Bolt),
    Tab(Routes.INTEGRATIONS, "Integrations", AppIcons.Plug),
    Tab(Routes.SETTINGS, "Settings", AppIcons.Settings),
)

@Composable
private fun SignedInApp(open: String?, onOpened: () -> Unit) {
    val nav = rememberNavController()
    LaunchedEffect(open) {
        if (open == MainActivity.OPEN_QUICK_CONTROLS) nav.navigate(Routes.QUICK)
        if (open != null) onOpened()
    }
    val snackbar = remember { SnackbarHostState() }
    val homeVm = containerViewModel { HomeViewModel(it.home, it.live) }
    LaunchedEffect(homeVm) { homeVm.messages.collect { snackbar.showSnackbar(it) } }

    val entry by nav.currentBackStackEntryAsState()
    val destination = entry?.destination
    val showBar = tabs.any { t -> destination?.hierarchy?.any { it.route == t.route } == true }

    Scaffold(
        containerColor = Palette.Ground,
        contentColor = Palette.Text,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (showBar) {
                NavigationBar(containerColor = Palette.NavBar) {
                    tabs.forEach { tab ->
                        val selected = destination?.hierarchy?.any { it.route == tab.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                nav.navigate(tab.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Palette.Ground,
                                selectedTextColor = Palette.Amber,
                                indicatorColor = Palette.Amber,
                                unselectedIconColor = Palette.Muted,
                                unselectedTextColor = Palette.Muted,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = Routes.HOME, modifier = Modifier.padding(padding)) {
            composable(Routes.HOME) {
                HomeRoute(
                    vm = homeVm,
                    onOpenDevice = { nav.navigate(Routes.device(it)) },
                    onAddIntegration = { nav.navigate(Routes.INTEGRATIONS) { launchSingleTop = true } },
                )
            }
            composable(Routes.INTEGRATIONS) {
                IntegrationsRoute(onConnect = { nav.navigate(Routes.connect(it)) }, onMessage = { snackbar.showSnackbar(it) })
            }
            composable(Routes.AUTOMATIONS) {
                AutomationsRoute(
                    onOpenAutomation = { nav.navigate(Routes.automation(it)) },
                    onOpenScene = { nav.navigate(Routes.scene(it)) },
                    onMessage = { snackbar.showSnackbar(it) },
                )
            }
            composable(Routes.AUTOMATION) { e ->
                AutomationEditorRoute(
                    automationId = Routes.idOrNew(e.arguments?.getString("id")),
                    onDone = { nav.popBackStack() },
                    onMessage = { snackbar.showSnackbar(it) },
                )
            }
            composable(Routes.SCENE) { e ->
                SceneEditorRoute(
                    sceneId = Routes.idOrNew(e.arguments?.getString("id")),
                    onDone = { nav.popBackStack() },
                    onMessage = { snackbar.showSnackbar(it) },
                )
            }
            composable(Routes.SETTINGS) {
                SettingsRoute(
                    onOpenGoogle = { nav.navigate(Routes.GOOGLE) },
                    onOpenRooms = { nav.navigate(Routes.ROOMS) },
                    onOpenNotifications = { nav.navigate(Routes.NOTIFICATIONS) },
                    onOpenPresence = { nav.navigate(Routes.PRESENCE) },
                    onOpenQuick = { nav.navigate(Routes.QUICK) },
                    onMessage = { snackbar.showSnackbar(it) },
                )
            }
            composable(Routes.NOTIFICATIONS) {
                NotificationsRoute(onBack = { nav.popBackStack() }, onMessage = { snackbar.showSnackbar(it) })
            }
            composable(Routes.QUICK) {
                QuickControlsRoute(onBack = { nav.popBackStack() }, onMessage = { snackbar.showSnackbar(it) })
            }
            composable(Routes.PRESENCE) {
                PresenceRoute(onBack = { nav.popBackStack() }, onMessage = { snackbar.showSnackbar(it) })
            }
            composable(Routes.ROOMS) {
                RoomsRoute(onBack = { nav.popBackStack() }, onOpenRoom = { nav.navigate(Routes.room(it)) }, onMessage = { snackbar.showSnackbar(it) })
            }
            composable(Routes.ROOM) { e ->
                RoomEditorRoute(roomId = Routes.idOrNew(e.arguments?.getString("id")), onDone = { nav.popBackStack() })
            }
            composable(Routes.GOOGLE) {
                GoogleRoute(onBack = { nav.popBackStack() }, onMessage = { snackbar.showSnackbar(it) })
            }
            composable(Routes.DEVICE) { e ->
                DeviceRoute(deviceId = e.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
            }
            composable(Routes.CONNECT) { e ->
                ConnectRoute(
                    integrationId = e.arguments?.getString("id").orEmpty(),
                    onBack = { nav.popBackStack() },
                    onDone = { nav.popBackStack() },
                )
            }
        }
    }
}
