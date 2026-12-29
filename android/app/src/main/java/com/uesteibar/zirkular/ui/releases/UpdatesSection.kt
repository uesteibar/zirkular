package com.uesteibar.zirkular.ui.releases

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.ZirkularApp
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSwitchRow

/** Your own profile: whether this phone looks for a newer version. Not in a build that never does. */
@Composable
fun UpdatesSection() {
    val updates = (LocalContext.current.applicationContext as ZirkularApp).updates
    if (!updates.available) return
    val checks by updates.checks.collectAsStateWithLifecycle()
    Column {
        ZkDivider(Modifier.padding(top = 8.dp))
        ZkSectionHeader("This app")
        ZkSwitchRow(
            title = "Check for updates",
            subtitle = "Says when a newer version is out",
            checked = checks,
            onCheckedChange = { updates.setChecks(it) },
        )
    }
}
