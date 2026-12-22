package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.Offer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OfferStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val origin = "https://license.example.com"
    private val offer = Offer("premium", "100.00", "RUB", "Premium \"license\"\nline")
    private val stored = StoredOffer(offer, 1234, "app1", origin)

    @Test
    fun roundTrip() {
        val dir = File(tmp.root, "lictor")
        val store = OfferStore(dir)
        assertNull(store.load("app1", origin))
        assertTrue(store.save(stored))
        val back = OfferStore(dir).load("app1", origin)!!
        assertEquals(offer, back.offer)
        assertEquals(1234L, back.fetchedAt)
        assertEquals(listOf("offer.json"), dir.list()!!.toList())
        store.clear()
        assertNull(store.load("app1", origin))
    }

    @Test
    fun fileHoldsNoTokenFields() {
        val dir = tmp.newFolder("t")
        OfferStore(dir).save(stored)
        val text = File(dir, "offer.json").readText()
        assertFalse(text.contains("token"))
        assertFalse(text.contains("verifier"))
    }

    @Test
    fun corruptedFileGivesNothing() {
        val dir = tmp.newFolder("c")
        val file = File(dir, "offer.json")
        for (content in listOf("", "not json", "[1]", "{\"v\":2}", "{\"v\":1,\"appId\":\"app1\"}",
            "{\"v\":1,\"appId\":\"app1\",\"origin\":\"$origin\",\"productId\":1,\"price\":\"1\",\"currency\":\"RUB\",\"description\":\"d\",\"fetchedAt\":1}")) {
            file.writeText(content)
            assertNull("content '$content'", OfferStore(dir).load("app1", origin))
        }
    }

    @Test
    fun otherAppOrOriginGivesNothing() {
        val dir = tmp.newFolder("o")
        OfferStore(dir).save(stored)
        assertNull(OfferStore(dir).load("app2", origin))
        assertNull(OfferStore(dir).load("app1", "https://other.example.com"))
        assertEquals(offer, OfferStore(dir).load("app1", origin)!!.offer)
    }

    @Test
    fun failedWriteDoesNotThrowAndKeepsTheOldFile() {
        val dir = tmp.newFolder("f")
        assertTrue(OfferStore(dir).save(stored))
        val failing = OfferStore(dir) { _, _ -> false }
        val newer = StoredOffer(Offer("premium", "200.00", "RUB", "d"), 5, "app1", origin)
        assertFalse(failing.save(newer))
        assertEquals("100.00", OfferStore(dir).load("app1", origin)!!.offer.price)
        assertEquals(listOf("offer.json"), dir.list()!!.toList())
        val blocked = File(tmp.root, "blocked").apply { writeText("x") }
        assertFalse(OfferStore(File(blocked, "sub")).save(stored))
        assertFalse(OfferStore(null).save(stored))
    }
}
