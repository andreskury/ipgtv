package com.andreskury.ipgtv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ZapTest {
    private val list = listOf("a", "b", "c", "d", "e")

    @Test fun stepsToTheNextPlayable() {
        assertEquals("b", Zap.step(list, 0, 1) { true })
        assertEquals("d", Zap.step(list, 0, 1) { it != "b" && it != "c" })
    }

    @Test fun stepsBackwardsAndWraps() {
        assertEquals("e", Zap.step(list, 0, -1) { true })
        assertEquals("d", Zap.step(list, 0, -1) { it != "e" })
        assertEquals("a", Zap.step(list, 4, 1) { true })
        assertEquals("b", Zap.step(list, 4, 1) { it != "a" })
    }

    @Test fun fallsBackToTheAdjacentWhenNothingIsPlayable() {
        assertEquals("b", Zap.step(list, 0, 1) { false })
        assertEquals("e", Zap.step(list, 0, -1) { false })
    }

    @Test fun startsAtTheTopWhenTheCurrentChannelIsNotInTheList() {
        assertEquals("a", Zap.step(list, -1, 1) { it != "a" })
    }
}
