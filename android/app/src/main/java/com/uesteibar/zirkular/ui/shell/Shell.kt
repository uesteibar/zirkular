package com.uesteibar.zirkular.ui.shell

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.uesteibar.zirkular.connect.ServerUrl
import com.uesteibar.zirkular.debug.SyncDebugScreen
import com.uesteibar.zirkular.gallery.ComponentsGallery
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.components.ZkMenuHeader
import com.uesteibar.zirkular.ui.components.ZkMenuRow
import com.uesteibar.zirkular.ui.components.ZkNavBar
import com.uesteibar.zirkular.ui.components.ZkOfflineBanner
import com.uesteibar.zirkular.ui.components.ZkPillTab
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.launch

private val TABS = Place.tabs.map { ZkPillTab(it.route, it.label, it.icon) }

/** The signed-in app: pages under the floating pill, the search button and the pill's menu. */
@Composable
fun Shell(
    session: StoredSession,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    onSignOut: () -> Unit,
) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val place = Place.of(entry?.destination?.route) ?: Place.start
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val replicaState by replica.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    fun go(to: Place) {
        menuOpen = false
        nav.goTo(to)
    }

    Box(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Column(Modifier.fillMaxSize()) {
            ZkOfflineBanner(
                connection = replicaState.connection,
                onRetry = { scope.launch { replica.catchUp() } },
            )
            Box(
                Modifier
                    .weight(1f)
                    .then(
                        if (replicaState.connection == ConnectionState.Offline) {
                            Modifier.consumeWindowInsets(WindowInsets.statusBars)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                NavHost(
                    navController = nav,
                    startDestination = Place.start.route,
                    enterTransition = { fadeIn(tween(160)) },
                    exitTransition = { fadeOut(tween(120)) },
                ) {
                    Place.entries.filter { it.available }.forEach { p ->
                        composable(p.route) {
                            when (p) {
                                Place.Search -> SearchPage()
                                Place.Components -> ComponentsGallery()
                                Place.SyncDebugPage -> SyncDebugScreen(replica, writes)
                                else -> PlaceholderPage(p)
                            }
                        }
                    }
                }
            }
        }
        ZkNavBar(
            tabs = TABS,
            selectedKey = place.route.takeIf { place.slot == Place.Slot.Tab },
            onSelect = { tab -> Place.of(tab.key)?.let(::go) },
            menuOpen = menuOpen,
            onMenuOpenChange = { menuOpen = it },
            onSearch = { go(Place.Search) },
            searchSelected = place == Place.Search,
            menuIcon = place.icon.takeIf { place.slot == Place.Slot.Menu },
        ) {
            val member = session.member
            ZkMenuHeader(
                title = member.name,
                subtitle = ServerUrl.display(session.server),
                leading = { ZkAvatar(member.avatar, member.isAgent, size = 32.dp, image = member.avatarImage) },
            )
            MenuRow(Place.Members, place, ::go)
            MenuRow(Place.ArchivedEpics, place, ::go)
            MenuRow(Place.ConnectAgent, place, ::go)
            MenuRow(Place.InviteHuman, place, ::go)
            MenuRow(Place.Profile, place, ::go)
            ZkMenuRow(ZkIcons.LogOut, "Sign out", onClick = {
                menuOpen = false
                onSignOut()
            })
            if (Place.Components.available) {
                MenuRow(Place.Components, place, ::go)
            }
            if (Place.SyncDebugPage.available) {
                MenuRow(Place.SyncDebugPage, place, ::go)
            }
        }
    }
}

@Composable
private fun MenuRow(target: Place, current: Place, go: (Place) -> Unit) =
    ZkMenuRow(target.icon, target.label, onClick = { go(target) }, selected = target == current)

/** Top-level places swap in place: one entry per place, each keeps its state when you come back. */
private fun NavHostController.goTo(place: Place) = navigate(place.route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}
