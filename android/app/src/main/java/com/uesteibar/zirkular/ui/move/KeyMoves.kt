package com.uesteibar.zirkular.ui.move

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable

/**
 * The moves made in this workspace, so that the pages already open follow an issue to its new key. Nothing navigates:
 * each back-stack entry resolves its own key, so Back never lands on a key that went and lists stay where they are.
 */
class KeyMoves(moves: List<KeyMove> = emptyList(), opened: Map<String, Int> = emptyMap()) {
    private val moves = mutableStateListOf<KeyMove>().apply { addAll(moves) }

    /** For each page, how many moves there were when it opened. */
    private val opened = HashMap(opened)

    /** The key that the page of back-stack entry [entry], opened on [key], shows now. */
    fun shown(entry: String, key: String): String = movedKey(key, moves, opened.getOrPut("$entry/$key") { moves.size })

    fun add(went: List<KeyMove>) {
        moves.addAll(went)
    }

    companion object {
        val Saver = listSaver<KeyMoves, String>(
            save = { keys ->
                keys.moves.map { "${it.from} ${it.to}" } + keys.opened.map { (page, since) -> "@$page $since" }
            },
            restore = { saved ->
                val (pages, moves) = saved.partition { it.startsWith("@") }
                KeyMoves(
                    moves.map { KeyMove(it.substringBefore(' '), it.substringAfter(' ')) },
                    pages.associate { it.drop(1).substringBeforeLast(' ') to it.substringAfterLast(' ').toInt() },
                )
            },
        )
    }
}

@Composable
fun rememberKeyMoves(): KeyMoves = rememberSaveable(saver = KeyMoves.Saver) { KeyMoves() }
