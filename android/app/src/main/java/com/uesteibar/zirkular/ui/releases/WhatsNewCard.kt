package com.uesteibar.zirkular.ui.releases

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.releases.NewsCard
import com.uesteibar.zirkular.releases.SeenReleases
import com.uesteibar.zirkular.releases.WhatsNew
import com.uesteibar.zirkular.releases.newsOf
import com.uesteibar.zirkular.ui.components.toastsStayAbove
import com.uesteibar.zirkular.ui.components.ZkActionSheet
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkMenuRow
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.ZkLift
import com.uesteibar.zirkular.ui.theme.zkFloating

private const val WHATS_NEW = "What’s new"
private const val EARLIER = "Earlier versions"

internal fun cardKicker(version: String) = "$WHATS_NEW in $APP_NAME $version"

/** As wide as the pill and the search button under it. */
private val CardMaxWidth = 376.dp
private val CardMargin = 12.dp

/** The list of what is new, while it is open: opening it marks all as seen, so it keeps the mark from [before]. */
@Stable
class WhatsNewList(private val whatsNew: WhatsNew, open: Boolean = false, before: String? = null) {
    var isOpen by mutableStateOf(open)
        private set
    var before by mutableStateOf(before)
        private set

    fun open() {
        before = whatsNew.state.value?.seen
        isOpen = true
        whatsNew.markAllSeen()
    }

    fun close() {
        isOpen = false
    }
}

@Composable
fun rememberWhatsNewList(whatsNew: WhatsNew): WhatsNewList = rememberSaveable(
    saver = listSaver({ listOf(it.isOpen, it.before) }, { WhatsNewList(whatsNew, it[0] as Boolean, it[1] as String?) }),
) { WhatsNewList(whatsNew) }

@Composable
fun WhatsNewRow(onClick: () -> Unit) = ZkMenuRow(ZkIcons.Gift, WHATS_NEW, onClick = onClick)

/** What an update brought, over the pill, until it is opened or dismissed. Not while something [covered] its place. */
@Composable
fun WhatsNewCard(whatsNew: WhatsNew, covered: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val state by whatsNew.state.collectAsStateWithLifecycle()
    val card = remember(state) { state?.news?.card }
    // The last one stays on the card while it goes.
    var shown by remember { mutableStateOf(card) }
    if (card != null) shown = card
    AnimatedVisibility(
        visible = card != null && !covered,
        modifier = modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = CardMargin)
            .padding(bottom = ZkDimens.pillLift + ZkDimens.pill + CardMargin)
            .widthIn(max = CardMaxWidth),
        enter = fadeIn() + slideInVertically { it / 4 },
        exit = fadeOut(),
    ) { shown?.let { Card(it, onOpen, onDismiss = { whatsNew.markAllSeen() }) } }
}

@Composable
private fun Card(card: NewsCard, onOpen: () -> Unit, onDismiss: () -> Unit) {
    val c = Zk.colors
    Box(Modifier.fillMaxWidth().toastsStayAbove().zkFloating(RoundedCornerShape(ZkDimens.popoverRadius), lift = ZkLift.Card)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(start = 18.dp, end = 52.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ZkText(cardKicker(card.version), style = Zk.type.caption, color = c.t3)
            ZkText(card.title, style = Zk.type.label, maxLines = 2)
            ZkText(card.text, style = Zk.type.secondary, color = c.t3, maxLines = 3)
        }
        ZkIconButton(
            ZkIcons.X, "Dismiss", onDismiss,
            Modifier.align(Alignment.TopEnd).padding(end = 4.dp),
            look = ZkButtonLook.Plain,
            iconSize = 16.dp,
            tint = c.t3,
        )
    }
}

@Composable
fun WhatsNewSheet(whatsNew: WhatsNew, list: WhatsNewList) {
    val state by whatsNew.state.collectAsStateWithLifecycle()
    ZkActionSheet(visible = list.isOpen && state != null, onDismiss = list::close, title = WHATS_NEW) {
        state?.let { Notes(it, list.before) }
    }
}

@Composable
private fun Notes(state: SeenReleases, before: String?) {
    val news = remember(state.releases, before) { newsOf(state.releases, before) }
    var all by rememberSaveable { mutableStateOf(false) }
    ReleaseNotes(news.list)
    when {
        all -> ReleaseNotes(news.earlier)
        news.earlier.isNotEmpty() -> ZkButton(EARLIER, onClick = { all = true }, kind = ZkButtonKind.Text)
    }
}
