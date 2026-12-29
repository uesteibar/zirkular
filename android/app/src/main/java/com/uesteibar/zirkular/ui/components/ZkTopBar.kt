package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

/**
 * The bar at the top of a page, below the status bar. A root page passes [title], shown on
 * the left; a deeper page passes [onBack] for a round back button and puts its title in the
 * page with [ZkPageTitle]. [actions] share one pill on the right; [trailing] is for a control that is no icon.
 */
@Composable
fun ZkTopBar(
    modifier: Modifier = Modifier,
    title: String? = null,
    onBack: (() -> Unit)? = null,
    actions: List<ZkAction> = emptyList(),
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = ZkDimens.page)
            .padding(top = 8.dp, bottom = 8.dp)
            .height(ZkDimens.control),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            ZkIconButton(ZkIcons.ChevronLeft, "Back", onBack, iconSize = 22.dp)
            Spacer(Modifier.weight(1f))
        } else if (title != null) {
            ZkText(title, Modifier.weight(1f).semantics { heading() }, style = Zk.type.title)
        } else {
            Spacer(Modifier.weight(1f))
        }
        ZkIconCluster(actions)
        trailing()
    }
}

/** A deeper page's title under its top bar: a small grey kicker (an issue key) over a large title. */
@Composable
fun ZkPageTitle(title: String, modifier: Modifier = Modifier, kicker: String? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = ZkDimens.page).padding(top = 4.dp, bottom = 12.dp)) {
        if (kicker != null) {
            ZkText(kicker, style = Zk.type.secondary, color = Zk.colors.t3)
            Box(Modifier.height(4.dp))
        }
        ZkText(title, Modifier.semantics { heading() }, style = Zk.type.title, maxLines = 3)
    }
}
