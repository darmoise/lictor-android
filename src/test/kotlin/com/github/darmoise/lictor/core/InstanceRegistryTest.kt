package com.github.darmoise.lictor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class InstanceRegistryTest {
    @Test
    fun sameKeySameInstanceDifferentKeyFails() {
        val r = InstanceRegistry<String, Any>()
        var created = 0
        val a = r.getOrCreate("cfg") { created++; Any() }
        assertSame(a, r.getOrCreate("cfg") { created++; Any() })
        assertEquals(1, created)
        try {
            r.getOrCreate("other") { Any() }
            throw AssertionError("no exception")
        } catch (e: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun concurrentCallsCreateOnce() {
        val r = InstanceRegistry<String, Any>()
        val created = java.util.concurrent.atomic.AtomicInteger()
        val results = java.util.Collections.synchronizedList(mutableListOf<Any>())
        val threads = List(8) { Thread { results += r.getOrCreate("cfg") { created.incrementAndGet(); Thread.sleep(20); Any() } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, created.get())
        assertEquals(1, results.toSet().size)
    }
}
