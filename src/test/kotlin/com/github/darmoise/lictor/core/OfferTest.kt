package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.Offer
import com.github.darmoise.lictor.errorBody
import com.github.darmoise.lictor.json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OfferTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val dir by lazy { tmp.newFolder() }
    private val h by lazy { Harness(dir) }
    private val path = "/v1/offer?app_id=app1"

    @After
    fun noErrors() = h.assertNoInternalErrors()

    private fun body(
        productId: String = "premium",
        price: String = "100.00",
        currency: String = "RUB",
        description: String = "Premium license",
    ) = """{"product_id":"$productId","price":"$price","currency":"$currency","description":"$description"}"""

    private fun answer(text: String = body(), status: Int = 200) {
        h.routes[path] = { json(status, text) }
    }

    private fun load(): Offer? {
        var result: Offer? = null
        var done = false
        h.manager.loadOffer {
            result = it
            done = true
        }
        h.sched.run()
        assertTrue("callback was not called", done)
        return result
    }

    private val premium = Offer("premium", "100.00", "RUB", "Premium license")

    @Test
    fun loadsStoresAndNotifies() {
        answer()
        assertNull(h.manager.offer)
        assertEquals(premium, load())
        assertEquals(premium, h.manager.offer)
        assertEquals(listOf<Offer?>(premium), h.offerEvents)
        assertEquals(1, h.count(path))
        assertTrue(File(dir, "offer.json").isFile)
    }

    @Test
    fun freshCacheMeansNoRequestUntilTenMinutes() {
        answer()
        load()
        h.sched.advance(9 * 60 * 1000L)
        assertEquals(premium, load())
        assertEquals(1, h.count(path))
        h.sched.advance(60 * 1000L + 1000)
        load()
        assertEquals(2, h.count(path))
    }

    @Test
    fun networkErrorKeepsTheCache() {
        answer()
        load()
        h.sched.advance(11 * 60 * 1000L)
        h.offline(path)
        assertEquals(premium, load())
        assertEquals(premium, h.manager.offer)
        assertTrue(File(dir, "offer.json").isFile)
    }

    @Test
    fun noCacheAndNoNetworkGivesNull() {
        h.offline(path)
        assertNull(load())
        assertNull(h.manager.offer)
        assertTrue(h.offerEvents.isEmpty())
    }

    @Test
    fun oldServerAnswering404KeepsTheCache() {
        // The default fake answers 404 for unknown paths, like a server without the endpoint.
        assertNull(load())
        answer()
        load()
        h.sched.advance(11 * 60 * 1000L)
        h.routes.remove(path)
        assertEquals(premium, load())
        assertTrue(File(dir, "offer.json").isFile)
    }

    @Test
    fun serverErrorsAndRateLimitKeepTheCache() {
        answer()
        load()
        for (status in listOf(500, 503, 429)) {
            h.sched.advance(11 * 60 * 1000L)
            answer(errorBody(if (status == 429) "rate_limited" else "internal_error"), status)
            assertEquals("status $status", premium, load())
        }
    }

    @Test
    fun unknownAppErasesTheCache() {
        answer()
        load()
        h.sched.advance(11 * 60 * 1000L)
        answer(errorBody("unknown_app"), 400)
        assertNull(load())
        assertNull(h.manager.offer)
        assertFalse(File(dir, "offer.json").exists())
        assertEquals(listOf<Offer?>(premium, null), h.offerEvents)
    }

    @Test
    fun foreignProductErasesTheCache() {
        answer()
        load()
        h.sched.advance(11 * 60 * 1000L)
        answer(body(productId = "other"))
        assertNull(load())
        assertNull(h.manager.offer)
        assertFalse(File(dir, "offer.json").exists())
        assertEquals(listOf<Offer?>(premium, null), h.offerEvents)
    }

    @Test
    fun malformedAnswersAreIgnored() {
        val bad = listOf(
            "not json",
            "[]",
            """{"product_id":"premium","price":"100.00","currency":"RUB"}""",
            """{"product_id":"premium","price":100,"currency":"RUB","description":"d"}""",
            body(price = "1e5"),
            body(price = "100.001"),
            body(price = "-1.00"),
            body(currency = "rub"),
            body(currency = "RU"),
            """{"product_id":null,"price":"1.00","currency":"RUB","description":"d"}""",
        )
        assertNull(h.manager.offer)
        for (text in bad) {
            h.sched.advance(11 * 60 * 1000L)
            answer(text)
            assertNull("body $text", load())
        }
        answer()
        load()
        for (text in bad) {
            h.sched.advance(11 * 60 * 1000L)
            answer(text)
            assertEquals("body $text", premium, load())
        }
        assertEquals(listOf<Offer?>(premium), h.offerEvents)
    }

    @Test
    fun longDescriptionAndUnknownFieldsAreAccepted() {
        val long = "d".repeat(500)
        answer("""{"product_id":"premium","price":"9.99","currency":"USD","description":"$long","extra":{"a":1}}""")
        assertEquals(Offer("premium", "9.99", "USD", long), load())
    }

    @Test
    fun parallelCallsShareOneRequest() {
        answer()
        val results = mutableListOf<Offer?>()
        h.manager.loadOffer { results += it }
        h.manager.loadOffer { results += it }
        h.manager.loadOffer(null)
        h.sched.run()
        assertEquals(listOf<Offer?>(premium, premium), results)
        assertEquals(1, h.count(path))
    }

    @Test
    fun requestPathEncodesTheAppId() {
        assertEquals("/v1/offer?app_id=app+1%26x%3D%C3%A9", recordedPathFor("app 1&x=é"))
        assertEquals("/v1/offer?app_id=app1", recordedPathFor("app1"))
    }

    private fun recordedPathFor(appId: String): String {
        val http = com.github.darmoise.lictor.FakeHttp()
        http.handler = { json(404, errorBody("not_found")) }
        ApiClient(http).offer(appId)
        val r = http.requests.single()
        assertEquals("GET", r.method)
        return r.path
    }

    @Test
    fun requestCarriesNoTokenOrKey() {
        h.withToken(h.token())
        answer()
        load()
        val r = h.http.requests.single { it.path == path }
        assertNull(r.body)
        assertEquals(0, h.http.requests.count { it.path != path && it.path != "/v1/refresh" })
    }

    @Test
    fun doesNotNeedHealthCheck() {
        h.routes["/v1/health"] = { json(200, """{"ok":true,"protocol":99}""") }
        answer()
        assertEquals(premium, load())
        assertEquals(0, h.count("/v1/health"))
    }

    @Test
    fun listenerIsCalledOnlyOnRealChange() {
        answer()
        load()
        h.sched.advance(11 * 60 * 1000L)
        load()
        assertEquals(2, h.count(path))
        assertEquals(1, h.offerEvents.size)
        h.sched.advance(11 * 60 * 1000L)
        answer(body(price = "120.00"))
        load()
        assertEquals(listOf<Offer?>(premium, Offer("premium", "120.00", "RUB", "Premium license")), h.offerEvents)
    }

    @Test
    fun newManagerOnTheSameDirectoryUsesTheCacheWithoutNetwork() {
        answer()
        load()
        h.offline(path)
        h.build()
        assertEquals(premium, h.manager.offer)
        assertEquals(premium, load())
        assertEquals(1, h.count(path))
    }

    @Test
    fun cacheOfAnotherAppOrServerIsIgnored() {
        OfferStore(dir).save(StoredOffer(premium, h.nowSec, "app2", "https://license.example.com"))
        h.build()
        assertNull(h.manager.offer)
        OfferStore(dir).save(StoredOffer(premium, h.nowSec, "app1", "https://other.example.com"))
        h.build()
        assertNull(h.manager.offer)
    }

    @Test
    fun fetchTimeInTheFutureMeansStale() {
        OfferStore(dir).save(StoredOffer(premium, h.nowSec + 3600, "app1", "https://license.example.com"))
        h.build()
        assertEquals(premium, h.manager.offer)
        answer(body(price = "120.00"))
        assertEquals("120.00", load()!!.price)
        assertEquals(1, h.count(path))
    }
}
