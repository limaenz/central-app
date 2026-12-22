package br.local.central

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointTest {
    @Test fun pairingCodeRequiresExactlyEightAsciiDigits() {
        assertEquals("01234567", pairingCode(" 01234567 "))
        for (value in listOf("1234567", "123456789", "0123 4567", "1234567x", "１２３４５６７８")) {
            assertNull(pairingCode(value))
        }
    }

    @Test fun privateHttpsAndExactFixtureLoopbackAreAccepted() {
        assertEquals("https://host.example:8443", Endpoint.parse(" https://host.example:8443/ ", false).url)
        assertEquals("http://127.0.0.1:8765", Endpoint.parse("http://127.0.0.1:8765", false).url)
        assertFalse(Endpoint.parse("http://localhost", false).tailscale)
        assertTrue(Endpoint.parse("https://host.example.ts.net", true).tailscale)
    }

    @Test fun sendingCredentialsOverLanHttpAndRedirectLikeOriginsAreRejected() {
        for (address in listOf(
            "http://192.168.1.20", "http://127.0.0.1.example", "http://localhost.example",
            "https://user:password@host.example", "https://host.example/x",
            "https://host.example?next=example", "https://host.example#footer",
            "https://host.example:0", "https://host.example:65536"
        )) {
            assertThrows(address, IllegalArgumentException::class.java) { Endpoint.parse(address, false) }
        }
    }

    @Test fun tailscaleModeCannotUseLanOrLoopback() {
        for (address in listOf("http://localhost", "https://host.local", "https://host.example.ts.net.example")) {
            assertThrows(address, IllegalArgumentException::class.java) { Endpoint.parse(address, true) }
        }
    }

    @Test fun tailscaleInviteExtractsCodeWithoutSendingFragment() {
        val invitation = PairingInvitation.parse(" https://host.network.ts.net:8443#01234567 ")!!
        assertEquals("01234567", invitation.code)
        assertEquals("https://host.network.ts.net:8443", invitation.endpoint.url)
        assertTrue(invitation.endpoint.tailscale)
    }

    @Test fun tailscaleInviteRejectsUntrustedOriginsAndMalformedCodes() {
        for (value in listOf("https://host.network.ts.net", "https://host.network.ts.net#%301234567",
            "http://host.network.ts.net#01234567", "https://host.network.ts.net.evil#01234567",
            "https://evil@host.network.ts.net#01234567", "https://host.network.ts.net/path#01234567",
            "https://host.network.ts.net?mode=1#01234567", "https://host.network.ts.net#0123456")) {
            assertNull(value, PairingInvitation.parse(value))
        }
    }
}
