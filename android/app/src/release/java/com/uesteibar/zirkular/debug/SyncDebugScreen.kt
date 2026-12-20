package com.uesteibar.zirkular.debug

import androidx.compose.runtime.Composable
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites

/** Release builds carry no Sync debug screen: the menu row and page are omitted. */
object SyncDebug {
    const val AVAILABLE = false
}

@Composable
fun SyncDebugScreen(
    replica: ReplicaStore,
    writes: ReplicaWrites,
    onOpenRoute: (String) -> Unit = {},
) = Unit
