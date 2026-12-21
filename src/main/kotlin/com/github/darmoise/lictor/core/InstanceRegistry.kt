package com.github.darmoise.lictor.core

/** Holds one instance per process; a repeated request must use an equal key. */
internal class InstanceRegistry<K : Any, T : Any> {
    private val lock = Any()
    private var key: K? = null
    private var instance: T? = null

    /** The existing instance for an equal [key]; [IllegalStateException] for a different key. */
    fun getOrCreate(key: K, create: () -> T): T {
        synchronized(lock) {
            val existing = instance
            if (existing != null) {
                check(this.key == key) { "Lictor is already created with a different configuration" }
                return existing
            }
            val created = create()
            this.key = key
            instance = created
            return created
        }
    }
}
