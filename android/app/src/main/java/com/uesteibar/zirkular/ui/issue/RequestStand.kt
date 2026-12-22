package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.ui.inbox.BlockValue
import com.uesteibar.zirkular.ui.inbox.DecisionBlock
import com.uesteibar.zirkular.ui.inbox.answerBlocks
import com.uesteibar.zirkular.ui.inbox.answeredCount
import com.uesteibar.zirkular.ui.inbox.askers
import com.uesteibar.zirkular.ui.inbox.parsedValues
import com.uesteibar.zirkular.ui.inbox.viewBlocks

/** Where a request stands, as its card says it. Same rules as the web's `StateChip`. */
enum class RequestStand(val label: String) {
    Waiting("Waiting"),
    Answered("Answered"),
    Approved("Approved"),
    Rejected("Rejected"),
    AnsweredElsewhere("Answered elsewhere"),
    Withdrawn("Withdrawn"),
}

fun requestStand(r: AgentRequest): RequestStand {
    val answer = r.answer
    return when {
        r.state == AgentRequest.PENDING -> RequestStand.Waiting
        r.state == AgentRequest.WITHDRAWN || answer == null -> RequestStand.Withdrawn
        answer.via == Answer.VIA_ELSEWHERE -> RequestStand.AnsweredElsewhere
        !answer.words.isNullOrEmpty() -> RequestStand.Answered
        else -> when (verdict(answer)) {
            true -> RequestStand.Approved
            false -> RequestStand.Rejected
            null -> RequestStand.Answered
        }
    }
}

/** Yes or no, when the answer is one. */
private fun verdict(answer: Answer): Boolean? = answer.parsedValues().values.firstNotNullOfOrNull {
    when (it) {
        is BlockValue.Approval -> it.approved
        is BlockValue.Draft -> it.approved
        else -> null
    }
}

/** What the agent would pick, in the first question with options. */
fun recommendedLabel(r: AgentRequest): String? = answerBlocks(r).firstNotNullOfOrNull { block ->
    when (block) {
        is DecisionBlock.Choice -> block.options
        is DecisionBlock.Multi -> block.options
        is DecisionBlock.Variants -> block.options
        else -> null
    }
}?.firstOrNull { it.recommended }?.label

/** How the agent explains what it asks: the first text of the request. */
fun openingText(r: AgentRequest): String? = viewBlocks(r).firstNotNullOfOrNull { (it as? DecisionBlock.Text)?.text }

/** How far along requests asked together are. Same words as the web's `BundleChip`. */
fun bundleStand(rs: List<AgentRequest>): String = when (val done = answeredCount(rs)) {
    0 -> RequestStand.Waiting.label
    rs.size -> RequestStand.Answered.label
    else -> "$done of ${rs.size} answered"
}

/** Who asks whom, and how many requests when they were asked together. */
fun askParts(rs: List<AgentRequest>, names: ChangeNames): List<Part> = buildList {
    val from = askers(rs)
    from.forEachIndexed { i, id ->
        if (i > 0) add(Part.Quiet(if (i == from.lastIndex) " and " else ", "))
        add(Part.Actor(id, names.member(id)))
    }
    add(Part.Quiet(if (from.size > 1) " ask " else " asks "))
    rs.first().to.let { add(Part.Person(it, names.member(it))) }
    if (rs.size > 1) add(Part.Quiet("$DOT${rs.size}${NBSP}requests"))
}

/** Who ended a request and how; nothing while it waits. */
fun endParts(r: AgentRequest, names: ChangeNames): List<Part> {
    fun by(id: String) = Part.Actor(id, names.member(id))
    val answer = r.answer
    val withdrawal = r.withdrawal
    return when {
        answer != null && answer.via == Answer.VIA_ELSEWHERE ->
            listOf(by(answer.by), Part.Quiet(" recorded "), Part.Actor(r.to, names.member(r.to)), Part.Quiet("’s answer"))
        answer != null -> listOf(by(answer.by), Part.Quiet(if (answer.words.isNullOrEmpty()) " answered" else " answered in their own words"))
        withdrawal != null -> listOf(by(withdrawal.by), Part.Quiet(" withdrew the request"))
        else -> emptyList()
    }
}
