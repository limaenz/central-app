package br.local.central

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    @Test
    fun `rows enter in order and every one ends in place`() {
        val middle = (0..8).map { introProgress(0.4f, it) }
        assertEquals(middle.sortedDescending(), middle)
        assertTrue((0..8).all { introProgress(0f, it) == 0f && introProgress(1f, it) == 1f })
    }

    @Test
    fun `lock closes after a minute away and only once`() {
        val rule = LockRule(grace = 60)
        assertFalse(rule.expired(1_000))
        rule.leave(100)
        assertFalse(rule.expired(159))
        rule.leave(100)
        assertTrue(rule.expired(160))
        assertFalse(rule.expired(9_000))
    }
}
