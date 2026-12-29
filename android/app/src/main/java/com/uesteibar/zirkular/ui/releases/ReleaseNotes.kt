package com.uesteibar.zirkular.ui.releases

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.releases.Release
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.time.LocalDate

private const val FIXES = "And a bunch of bug fixes."

/** What some releases brought, each under its version and date. With [named] false the page says which version it is. */
@Composable
internal fun ReleaseNotes(releases: List<Release>, named: Boolean = true) {
    val today = remember { LocalDate.now() }
    releases.forEach { release ->
        val date = dueLabel(release.date, today)
        Notes(if (named) "Version ${release.version} · $date" else date, release)
    }
}

@Composable
private fun Notes(title: String, release: Release) = Column(
    Modifier.fillMaxWidth().padding(horizontal = ZkDimens.page, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    val c = Zk.colors
    ZkText(title, Modifier.semantics { heading() }, style = Zk.type.caption, color = c.t3)
    release.changes.forEach { change ->
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            ZkText(change.title, style = Zk.type.label, maxLines = Int.MAX_VALUE)
            ZkText(change.text, style = Zk.type.secondary, color = c.t3, maxLines = Int.MAX_VALUE)
        }
    }
    if (release.fixes) ZkText(FIXES, style = Zk.type.secondary, color = c.t3)
}
