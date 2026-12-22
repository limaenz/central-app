package br.local.central

import org.junit.Assert.*
import org.junit.Test

class WorkServerTest {
    @Test fun `reads every invitation form T3 Code creates`() {
        val direct = WorkInvite.parse(" https://VM.example.com:443/pair#token=ABCD2345EFGH ")!!
        assertEquals("https://vm.example.com", direct.origin)
        assertEquals("ABCD2345EFGH", direct.code)
        val hosted = WorkInvite.parse("https://app.t3.codes/pair?host=https%3A%2F%2Fvm.example.com%3A8443%2F&label=Work#token=ABCD2345EFGH")!!
        assertEquals("https://vm.example.com:8443", hosted.origin)
        for (scheme in listOf("t3code", "t3code-nightly")) {
            val app = WorkInvite.parse("$scheme://pair?pairingUrl=https%3A%2F%2Fvm.example.com%2Fpair%23token%3DABCD2345EFGH")!!
            assertEquals("https://vm.example.com", app.origin)
            assertEquals("ABCD2345EFGH", app.code)
        }
        assertEquals("http://127.0.0.1:4199", WorkInvite.parse("http://127.0.0.1:4199/pair#token=ABCD2345EFGH")!!.origin)
    }

    @Test fun `rejects addresses that would expose or misdirect the code`() {
        for (value in listOf(null, "", "ABCD2345EFGH", "https://vm.example.com", "https://vm.example.com/pair",
            "http://vm.example.com/pair#token=ABCD2345EFGH", "https://me:secret@vm.example.com/pair#token=ABCD2345EFGH",
            "https://vm.example.com/other#token=ABCD2345EFGH", "javascript:alert(1)",
            "https://app.t3.codes/pair?host=http%3A%2F%2Fvm.example.com#token=ABCD2345EFGH",
            "t3code://open?pairingUrl=https%3A%2F%2Fvm.example.com%2Fpair%23token%3DABCD2345EFGH"))
            assertNull(value, WorkInvite.parse(value))
    }

    @Test fun `joins a typed address and a bare code`() {
        for (address in listOf("vm.example.com", " https://VM.example.com/ ", "https://vm.example.com/pair")) {
            val invite = WorkInvite.parse(address, " ABCD2345EFGH ")!!
            assertEquals("https://vm.example.com", invite.origin)
            assertEquals("ABCD2345EFGH", invite.code)
        }
        assertEquals("ABCD2345EFGH", WorkInvite.parse("https://vm.example.com/pair#token=ABCD2345EFGH", "")!!.code)
        for ((address, code) in listOf("" to "ABCD2345EFGH", "http://vm.example.com" to "ABCD2345EFGH",
            "vm.example.com" to "no spaces", "me:secret@vm.example.com" to "ABCD2345EFGH", "vm.example.com/other" to "ABCD2345EFGH"))
            assertNull(address, WorkInvite.parse(address, code))
    }

    @Test fun `does not print the code`() {
        assertFalse("ABCD2345EFGH" in WorkInvite.parse("https://vm.example.com/pair#token=ABCD2345EFGH").toString())
    }
}
