package com.uesteibar.zirkular.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkSearchField
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

/** A page the later slices fill: its title, what it will hold, and which sub-issue builds it. */
@Composable
fun PlaceholderPage(place: Place) {
    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        ZkTopBar(title = place.label)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            ZkEmptyState(
                icon = place.icon,
                title = "${place.label} comes in ${place.filledBy}",
                message = place.about,
            )
        }
        PillClearance()
    }
}

/** Search: the field is real, the results come with the lists. */
@Composable
fun SearchPage() {
    var query by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Box(Modifier.statusBarsPadding().padding(horizontal = ZkDimens.page, vertical = 8.dp)) {
            ZkSearchField(query = query, onQueryChange = { query = it }, placeholder = "Search issues, projects, people")
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            ZkEmptyState(
                icon = Place.Search.icon,
                title = "Search comes in ${Place.Search.filledBy}",
                message = Place.Search.about,
            )
        }
        PillClearance()
    }
}

/**
 * Bottom padding that clears the floating bottom pill plus the system navigation/gesture bar,
 * so the last item of any scrolling list or board column scrolls completely above the pill.
 * Shared across ZIR-84/85/87/89.
 */
@Composable
fun pillBottomPadding(extra: Dp = 0.dp): Dp =
    ZkDimens.pillClearance + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + extra

/** Convenience [PaddingValues] with [pillBottomPadding] at the bottom for scrolling containers. */
@Composable
fun pillContentPadding(
    top: Dp = 0.dp,
    horizontal: Dp = 0.dp,
    extraBottom: Dp = 0.dp,
): PaddingValues = PaddingValues(
    start = horizontal,
    top = top,
    end = horizontal,
    bottom = pillBottomPadding(extraBottom),
)

/** Room under a non-scrolling page for the floating pill and the navigation bar. */
@Composable
fun PillClearance() {
    Column {
        Spacer(Modifier.height(ZkDimens.pillClearance))
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
}
