package br.local.central

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerTest {
    private val paired = CentralState(Power.Starting, Paired(Endpoint.parse("https://bridge.example", false), "token"),
        connection = Connection.Connecting)
    private val linked = WorkState(WorkLink("https://code.example", "VM"))

    @Test
    fun `the app starts off`() = assertEquals(Power.Off, CentralState().power)

    @Test
    fun `it opens only after every connection is ready or refused`() {
        assertFalse(settled(paired, linked))
        assertFalse(settled(paired.copy(connection = Connection.Connected), linked))
        assertFalse(settled(paired, linked.copy(phase = WorkPhase.Online)))
        assertTrue(settled(paired.copy(connection = Connection.Connected), linked.copy(phase = WorkPhase.Online)))
        assertTrue(settled(paired.copy(connection = Connection.InvalidPairing), linked.copy(phase = WorkPhase.Expired)))
        assertFalse(settled(paired.copy(connection = Connection.Unreachable), linked.copy(phase = WorkPhase.Online)))
        assertFalse(settled(paired.copy(connection = Connection.Connected), linked.copy(phase = WorkPhase.Offline)))
    }

    @Test
    fun `a service that is hidden or not paired is not waited for`() {
        val ready = paired.copy(connection = Connection.Connected)
        assertTrue(settled(ready, WorkState()))
        assertTrue(settled(ready.copy(hiddenServices = setOf(AppService.Code)), linked))
        assertTrue(settled(CentralState(Power.Starting), linked.copy(phase = WorkPhase.Online)))
    }

    @Test
    fun `the approval shows a long message cut without breaking a symbol`() {
        assertEquals("oi", "oi".ellipsis(300))
        assertEquals("aaa…", "aaa😀bb".ellipsis(4))
    }

    @Test
    fun `the screen names only what the button opens`() {
        val state = paired.copy(connection = Connection.Connected, hiddenServices = setOf(AppService.Outlook))
        assertEquals(listOf("Teams" to true, "T3 Code" to false), opening(state, linked))
        assertEquals(listOf("T3 Code" to false), opening(CentralState(), linked))
    }
}
