package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.FlowKind
import com.github.darmoise.lictor.RevokedReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StateStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val full = PersistedState(
        token = "tok.en",
        verifier = "verifier",
        flowKind = FlowKind.RESTORE,
        flowStartedAt = 123,
        revokedReason = RevokedReason.DEVICE,
        revokedReclaimable = true,
        lastRefreshAttempt = 456,
        aheadFlag = true,
        keyMissingSince = 789,
    )

    @Test
    fun roundTrip() {
        val dir = File(tmp.root, "lictor")
        val store = StateStore(dir)
        assertEquals(PersistedState(), store.load())
        assertTrue(store.save(full))
        assertEquals(full, StateStore(dir).load())
        assertTrue(store.save(PersistedState()))
        assertEquals(PersistedState(), store.load())
        assertEquals(listOf("state.json"), dir.list()!!.toList())
    }

    @Test
    fun corruptedOrForeignFilesGiveTheEmptyState() {
        val dir = tmp.newFolder("c")
        val file = File(dir, "state.json")
        for (content in listOf("", "not json", "{\"v\":2,\"token\":\"x\"}", "{\"token\":\"x\"}", "[1]", "{\"v\":1,\"token\":5,\"lastRefreshAttempt\":\"x\"")) {
            file.writeText(content)
            assertEquals("content '$content'", PersistedState(), StateStore(dir).load())
        }
        file.writeText("{\"v\":1,\"token\":5,\"flowKind\":\"NOPE\",\"revokedReason\":7}")
        assertEquals(PersistedState(), StateStore(dir).load())
        file.delete()
        file.mkdir() // a directory instead of a file
        assertEquals(PersistedState(), StateStore(dir).load())
    }

    @Test
    fun failureBetweenTemporaryFileAndRenameKeepsTheOldState() {
        val dir = tmp.newFolder("a")
        val ok = StateStore(dir)
        assertTrue(ok.save(full))
        val crashing = StateStore(dir) { _, _ -> false }
        assertFalse(crashing.save(full.copy(token = "new")))
        assertEquals(full, StateStore(dir).load())
        assertFalse(File(dir, "state.json.tmp").exists())
        // A leftover temporary file from a crash is ignored.
        File(dir, "state.json.tmp").writeText("garbage")
        assertEquals(full, StateStore(dir).load())
        assertTrue(ok.save(full.copy(token = "newer")))
        assertEquals("newer", StateStore(dir).load().token)
    }

    @Test
    fun noLabelOrEmailIsWritten() {
        val dir = tmp.newFolder("b")
        StateStore(dir).save(full)
        val text = File(dir, "state.json").readText()
        assertFalse(text.contains("label"))
        assertFalse(text.contains("mail"))
        assertEquals("tok.en", StateStore(dir).load().token)
    }

    @Test
    fun toStringDoesNotLeakSecrets() {
        assertFalse(full.toString().contains("tok.en"))
        assertFalse(full.toString().contains("verifier"))
    }
}
