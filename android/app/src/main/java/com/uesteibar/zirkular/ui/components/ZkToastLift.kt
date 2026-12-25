package com.uesteibar.zirkular.ui.components

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow

/** Where each bar at the foot of the screen starts, in window pixels, while it is up. */
class ZkToastFloors {
    internal val tops = mutableStateMapOf<Any, Float>()
}

val LocalToastFloors = staticCompositionLocalOf<ZkToastFloors?> { null }

/** Messages stay above this: a bar at the foot of a screen, with a field or a button in it. */
fun Modifier.toastsStayAbove(): Modifier = composed {
    val floors = LocalToastFloors.current ?: return@composed Modifier
    val key = remember { Any() }
    DisposableEffect(floors) { onDispose { floors.tops.remove(key) } }
    Modifier.onGloballyPositioned { floors.tops[key] = it.positionInWindow().y }
}

/** How far up the stack goes from [foot], its usual bottom edge, so that it covers none of the bars. */
internal fun toastLift(foot: Float, floors: Collection<Float>, gap: Float): Float {
    val floor = floors.minOrNull() ?: return 0f
    return (foot - (floor - gap)).coerceAtLeast(0f)
}
