package br.local.central

import java.io.File
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineChatsTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val scope = "installation-a:binding"
    private val chat = InboxItem("teams:chat1", Source.Teams, "Equipe", "Texto privado", 123,
        binding = "binding", metadata = ItemMetadata(section = "Pessoas", muted = true))
    private val page = HistoryPage(List(40) { Message("m$it", "Pessoa", "Mensagem privada $it", it.toLong(), false) }, "m0")

    @Test fun coldOpenRestoresOnlyTheBoundChatsAndNoCleartextIsWritten() {
        val dir = temp.newFolder()
        OfflineChats(dir, { key }).apply {
            saveItems(scope, listOf(chat))
            savePage(scope, chat, page)
        }
        val cold = OfflineChats(dir, { key })
        assertEquals(listOf(chat), cold.items(scope))
        assertEquals(page, cold.page(scope, cold.items(scope).single()))
        assertNull(cold.page("another", chat))
        assertNull(cold.page(scope, chat.copy(binding = "other")))
        assertTrue(cold.items("another").isEmpty())
        dir.listFiles()!!.forEach {
            assertFalse(it.name.contains("chat1"))
            assertFalse(it.readText().contains("privad"))
        }
        cold.clear()
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun imageOnlyMessagesAndUnavailableSlotsSurviveColdOpen() {
        val dir = temp.newFolder()
        val images = HistoryPage(listOf(Message("photo", "", "", 1L, false, listOf("/9j/test", ""))), null)
        OfflineChats(dir, { key }).savePage(scope, chat, images)
        assertEquals(images, OfflineChats(dir, { key }).page(scope, chat))
    }

    @Test fun corruptedPagesDoNotHideTheIndexOrOtherChats() {
        val dir = temp.newFolder()
        val cold = OfflineChats(dir, { key })
        val other = chat.copy(id = "teams:b")
        cold.saveItems(scope, listOf(chat, other))
        cold.savePage(scope, chat, page)
        val file = dir.listFiles()!!.single { it.name != "inbox" }
        file.writeBytes(file.readBytes().dropLast(1).toByteArray())
        cold.savePage(scope, other, page)
        assertNull(cold.page(scope, chat))
        assertEquals(page, cold.page(scope, other))
        assertEquals(2, cold.items(scope).size)
        cold.savePage(scope, chat, page)
        assertEquals(page, cold.page(scope, chat))
    }

    @Test fun capsBytesAndTrimsOldMessagesPreservingPagination() {
        val dir = temp.newFolder()
        val cold = OfflineChats(dir, { key }, budget = 4096)
        cold.saveItems(scope, listOf(chat))
        val long = HistoryPage(List(200) { Message("m$it", "A", "Linha $it", it.toLong(), false) }, null)
        repeat(20) { cold.savePage(scope, chat.copy(id = "teams:$it"), long) }
        assertTrue(dir.listFiles()!!.sumOf(File::length) <= 4096)
        assertEquals(1, cold.items(scope).size)
        val last = cold.page(scope, chat.copy(id = "teams:19"))!!
        assertEquals(160, last.messages.size)
        assertEquals("m40", last.before)
    }

    @Test fun remoteDataWinsAndOlderOfflineChatsRemainAccessible() {
        val fresh = chat.copy(preview = "Nova mensagem")
        val other = chat.copy(id = "teams:b")
        assertEquals(listOf(fresh, other), listOf(fresh).withSavedChats(listOf(chat, other), "binding"))
        assertTrue(emptyList<InboxItem>().withSavedChats(listOf(other), "different").isEmpty())
    }
}
