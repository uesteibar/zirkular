package com.uesteibar.zirkular.ui.newissue

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkChipLook
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.daily.newIssueDueChipLabel
import com.uesteibar.zirkular.ui.daily.newIssueWordsDueLabel
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val NO_DUE = "Due date"
private const val SET_IT = "Set it"
private const val NOT_DUE = "Not a due date"
private val PART_TARGET = 44.dp
private val SAID_DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.US)

/**
 * The due date in the chip tray: what is set, in blue when words set it, and what words offer, with a part that takes
 * it and one that turns it down.
 */
@Composable
internal fun DueChips(due: DueNow, today: LocalDate, onOpen: () -> Unit, onAccept: () -> Unit, onRefuse: () -> Unit) {
    val requester = remember { BringIntoViewRequester() }
    val set = due.set?.words
    val offer = due.offer?.words
    // Only a date that appears or changes brings the tray to it: a tray a finger scrolled away stays there.
    LaunchedEffect(set?.day, set?.time, offer?.day, offer?.time) {
        if (set == null && offer == null) return@LaunchedEffect
        withFrameNanos {}
        requester.bringIntoView()
    }
    Row(
        Modifier.bringIntoViewRequester(requester),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (due.due != null || offer == null) {
            ZkChip(
                onOpen,
                label = due.due?.let { if (set != null) newIssueWordsDueLabel(it, today) else newIssueDueChipLabel(it, today) } ?: NO_DUE,
                icon = ZkIcons.Calendar,
                placeholder = due.due == null,
                look = if (set != null) ZkChipLook.Due else ZkChipLook.Filled,
            )
        }
        if (offer != null) {
            WordsOffer(newIssueWordsDueLabel(Due(offer.day, offer.time), today) + "?", ZkIcons.Calendar, NOT_DUE, onAccept, onRefuse)
        }
    }
}

/** A value that words offer: a dashed chip with a part that takes it and one, named [refusal], that turns it down. */
@Composable
internal fun WordsOffer(label: String, icon: ImageVector, refusal: String, onAccept: () -> Unit, onRefuse: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier.height(ZkDimens.chip).drawBehind {
            val round = CornerRadius(size.height / 2)
            val dashes = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
            drawRoundRect(c.sheet, cornerRadius = round)
            drawRoundRect(c.dueLine, cornerRadius = round, style = Stroke(1.dp.toPx(), pathEffect = dashes))
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Part("$label $SET_IT", onAccept) {
            ZkIcon(icon, tint = c.dueInk, size = 16.dp)
            ZkText(label, style = Zk.type.label, color = c.dueInk)
        }
        Box(
            Modifier.width(1.dp).fillMaxHeight().drawBehind {
                val dashes = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                drawLine(c.dueLine, Offset.Zero, Offset(0f, size.height), size.width, pathEffect = dashes)
            },
        )
        Part(refusal, onRefuse) { ZkIcon(ZkIcons.X, tint = c.dueInk, size = 14.dp) }
    }
}

/** A part of the offer: a target of 44 dp around what is drawn at the chip's height. */
@Composable
private fun Part(name: String, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    val presses = remember { MutableInteractionSource() }
    Box(
        Modifier
            .widthIn(min = PART_TARGET)
            .requiredHeight(PART_TARGET)
            .clickable(presses, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .height(ZkDimens.chip)
                .clip(CircleShape)
                .indication(presses, LocalIndication.current)
                .padding(horizontal = 11.dp)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** What is said, once, of a date that [words] set or that is offered, to who does not see the colour. */
internal fun dueSaid(due: DueNow, words: String?, today: LocalDate): String {
    fun long(day: String, time: String?): String {
        val date = LocalDate.parse(day)
        val year = if (date.year == today.year) "" else " ${date.year}"
        return listOfNotNull(date.format(SAID_DAY) + year, time).joinToString(", ")
    }
    val set = due.set?.words
    val offer = due.offer?.words
    return when {
        set != null -> "Due date set: ${long(set.day, set.time)}, from “$words”"
        offer != null -> "Due date suggested: ${long(offer.day, offer.time)}"
        else -> ""
    }
}

@Composable
internal fun DueSaid(said: String) {
    Box(
        Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = said
        },
    )
}
