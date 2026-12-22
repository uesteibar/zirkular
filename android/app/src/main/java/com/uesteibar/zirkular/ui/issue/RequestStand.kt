package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.ui.inbox.BlockValue
import com.uesteibar.zirkular.ui.inbox.DecisionBlock
import com.uesteibar.zirkular.ui.inbox.answerBlocks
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
