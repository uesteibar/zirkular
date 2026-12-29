package com.uesteibar.zirkular.ui.push

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PushCardTurnTest {
    private var shown = false
    private fun turn(canPush: Boolean = true) =
        PushCardTurn(canPush, wasShown = { shown }, markShown = { shown = true }, TestScope(UnconfinedTestDispatcher()))

    @Test
    fun `after pairing it waits until it is known who the person is`() {
        val card = turn()
        card.paired()
        assertFalse(card.isOpen.value)
        card.known(inSteps = false)
        assertTrue(card.isOpen.value)
    }

    @Test
    fun `a person with the first steps gets it when they shared the line or closed the page`() {
        val card = turn()
        card.paired()
        card.known(inSteps = true)
        assertFalse(card.isOpen.value)
        card.known(inSteps = false)
        assertFalse("the steps are over: that is no pairing", card.isOpen.value)
        card.offer()
        assertTrue(card.isOpen.value)
    }

    @Test
    fun `it shows once`() {
        val card = turn()
        card.offer()
        card.close()
        assertFalse(card.isOpen.value)
        card.offer()
        assertFalse(card.isOpen.value)
        card.paired()
        card.known(inSteps = false)
        assertFalse(card.isOpen.value)
    }

    @Test
    fun `who opens the app without pairing does not get it`() {
        val card = turn()
        card.known(inSteps = false)
        assertFalse(card.isOpen.value)
    }

    @Test
    fun `a build that cannot push never shows it`() {
        val card = turn(canPush = false)
        card.paired()
        card.known(inSteps = false)
        card.offer()
        assertFalse(card.isOpen.value)
    }
}
