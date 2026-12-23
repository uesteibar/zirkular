package com.uesteibar.zirkular.ui.pulse

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import com.uesteibar.zirkular.api.PulseAnswer
import com.uesteibar.zirkular.api.PulsePeriod
import com.uesteibar.zirkular.api.PulseSlot
import com.uesteibar.zirkular.pulse.pictured
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.projectIconOf
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.theme.Zk
import java.time.Instant
import java.time.ZoneId

// The small pictures beside the words of a selector. Measures in ems grow with the words.

private const val TILE_EM = 1.12f

/** How much of a tile the next one covers: only its edge, so each face and icon can be told. */
private const val OVERLAP_EM = 0.06f
private const val RING_EM = 0.055f
private const val AFTER_TILES_EM = 0.24f

private const val CHEVRON_EM = 0.5f
private const val BEFORE_CHEVRON_EM = 0.08f

/** The chevron's box is wider than its lines. What follows goes this much over it. */
private const val AFTER_CHEVRON_EM = -0.09f

private const val TILE_CORNER = 0.28f
private const val PROJECT_ICON = 0.6f

private val ProjectTop = Color(0xFF5A5A63)
private val ProjectBottom = Color(0xFF2C2C30)
private val ClockTop = Color(0xFFF7F7F8)
private val ClockBottom = Color(0xFFE2E2E6)
private val PageColor = Color(0xFFF1F1F3)
private val PageBand = Color(0xFF3F3F46)
private val TileInk = Color(0xFF27272A)
private val TileEdge = Color(0x2918181B)

private const val PAGE_BAND = 0.27f
private const val PAGE_NUMBER = 0.5f
private const val WEEK_NUMBER = "7"

internal fun tilesWidthEm(count: Int) = count * TILE_EM - (count - 1) * OVERLAP_EM + AFTER_TILES_EM

internal const val CHEVRON_WIDTH_EM = BEFORE_CHEVRON_EM + CHEVRON_EM + AFTER_CHEVRON_EM

/** What the pictures of the selector [slot] show. The period has one, of itself. */
internal fun tilesOf(slot: String, answer: PulseAnswer): List<String> {
    val ids = answer.headline.pieces.find { it.slot == slot }?.ids.orEmpty()
    return when (slot) {
        PulseSlot.PERIOD -> listOf(answer.period.id)
        PulseSlot.MEMBERS -> pictured(answer.selected.members, answer.choices.members, ids)
        else -> pictured(answer.selected.projects, answer.choices.projects, ids)
    }
}

@Composable
internal fun Tiles(slot: String, ids: List<String>, answer: PulseAnswer?, replica: Replica, em: Dp, behind: Color = Zk.colors.bg) {
    val ring = max(1.5.dp, em * RING_EM)
    val tile = em * TILE_EM
    Row(horizontalArrangement = Arrangement.spacedBy(-em * OVERLAP_EM)) {
        ids.forEachIndexed { i, id ->
            Box(Modifier.size(tile), contentAlignment = Alignment.Center) {
                if (i > 0) {
                    val round = slot == PulseSlot.MEMBERS && replica.members[id]?.isAgent != true
                    val edge = tile + ring * 2
                    Box(Modifier.requiredSize(edge).background(behind, if (round) CircleShape else tileShape(edge)))
                }
                PulseTile(slot, id, answer, replica, tile)
            }
        }
    }
}

private fun tileShape(size: Dp) = RoundedCornerShape(size * TILE_CORNER)

@Composable
internal fun PulseTile(slot: String, id: String, answer: PulseAnswer?, replica: Replica, size: Dp) = when (slot) {
    // Only the period is drawn from an answer of Pulse.
    PulseSlot.PERIOD -> PeriodTile(id, checkNotNull(answer), size)
    PulseSlot.MEMBERS -> MemberFace(id, replica, size)
    else -> ProjectTile(replica.projects[id], size)
}

/** The face of a member, or an empty one while the phone does not have them yet. */
@Composable
internal fun MemberFace(id: String, replica: Replica, size: Dp) {
    val member = replica.members[id]
    if (member == null) ZkAvatar(avatar = "", isAgent = false, size = size) else ZkAvatar(member, size = size)
}

@Composable
private fun ProjectTile(project: Project?, size: Dp) {
    Box(
        Modifier.size(size).clip(tileShape(size)).background(Brush.verticalGradient(listOf(ProjectTop, ProjectBottom))),
        contentAlignment = Alignment.Center,
    ) { ZkIcon(projectIconOf(project), tint = Color.White, size = size * PROJECT_ICON) }
}

@Composable
private fun PeriodTile(id: String, answer: PulseAnswer, size: Dp) {
    if (id == PulsePeriod.WEEK) return WeekTile(size)
    if (id == PulsePeriod.SINCE) return ClockTile(answer.since, size)
    val since = answer.periods.find { it.id == id }?.since
    ClockTile(if (id == PulsePeriod.LEFT && since != null) since else answer.until, size)
}

private const val HOURS = 12
private const val CLOCK_GRID = 24f
private const val CLOCK_STROKE = 1.9f

/** A clock that shows a time of the day. */
@Composable
internal fun ClockTile(at: Long, size: Dp) {
    val time = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    val shape = tileShape(size)
    Canvas(
        Modifier.size(size).clip(shape).background(Brush.verticalGradient(listOf(ClockTop, ClockBottom))).border(0.5.dp, TileEdge, shape),
    ) {
        val u = this.size.width / CLOCK_GRID
        drawCircle(TileInk, 8.6f * u, style = Stroke(CLOCK_STROKE * u))
        hand(u, 3.6f, 360f / HOURS * (time.hour % HOURS + time.minute / 60f))
        hand(u, 5.4f, 360f / 60 * time.minute)
    }
}

private fun DrawScope.hand(unit: Float, length: Float, turn: Float) = rotate(turn) {
    drawLine(TileInk, center, center - Offset(0f, length * unit), CLOCK_STROKE * unit, StrokeCap.Round)
}

/** The page of a calendar with the days of a week on it. */
@Composable
private fun WeekTile(size: Dp) {
    val shape = tileShape(size)
    val number = with(LocalDensity.current) { (size * PAGE_NUMBER).toSp() }
    Box(Modifier.size(size).clip(shape).background(PageColor).border(0.5.dp, TileEdge, shape).clearAndSetSemantics {}) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(PAGE_BAND).background(PageBand))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(1 - PAGE_BAND), contentAlignment = Alignment.Center) {
            BasicText(WEEK_NUMBER, style = Zk.type.label.copy(color = TileInk, fontSize = number, lineHeight = number, fontWeight = FontWeight.SemiBold))
        }
    }
}

/** The sign that words open a list. It points up while the list is open. */
@Composable
internal fun SelectorChevron(open: Boolean, tint: Color, em: Dp) {
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "selector")
    Box(Modifier.size(em * (BEFORE_CHEVRON_EM + CHEVRON_EM), em * CHEVRON_EM), contentAlignment = Alignment.CenterEnd) {
        Canvas(Modifier.size(em * CHEVRON_EM)) {
            val u = size.width / 24f
            val lines = Path().apply {
                moveTo(6 * u, 9 * u)
                lineTo(12 * u, 15 * u)
                lineTo(18 * u, 9 * u)
            }
            rotate(turn) { drawPath(lines, tint, style = Stroke(2.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
        }
    }
}
