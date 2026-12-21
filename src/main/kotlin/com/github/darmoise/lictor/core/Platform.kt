package com.github.darmoise.lictor.core

import java.io.IOException

/** An HTTP answer; [body] is the UTF-8 text (possibly empty). */
internal class HttpResult(val status: Int, val body: String)

/** JSON-over-HTTP transport. Network failures are reported as [IOException]. */
internal interface Http {
    @Throws(IOException::class)
    fun post(path: String, jsonBody: String): HttpResult

    @Throws(IOException::class)
    fun get(path: String): HttpResult
}

/** The non-exportable device key (ECDSA P-256). */
internal interface DeviceKey {
    /** The uncompressed point 0x04 || X || Y, 65 bytes. */
    val publicRaw: ByteArray

    /** SHA256withECDSA signature in ASN.1 DER. */
    fun signDer(message: ByteArray): ByteArray
}

/** Thrown when the device key cannot be used right now. The key is never re-created because of it. */
internal class KeyUnavailableException(message: String? = null, cause: Throwable? = null) : Exception(message, cause)

/** Creates the key lazily on first use and returns the same key afterwards. */
internal interface DeviceKeyProvider {
    /** Tells the provider what depends on the key; called once, before the first [get]. */
    fun attach(usage: KeyUsage) {}

    @Throws(KeyUnavailableException::class)
    fun get(): DeviceKey
}

internal interface Clock {
    /** Wall-clock time in milliseconds (the device date and time, may jump). */
    fun nowMillis(): Long

    /** Monotonic milliseconds for measuring durations. */
    fun monotonicMillis(): Long
}

internal interface UrlOpener {
    /** Opens [url] in a browser; false when no application can handle it. */
    fun open(url: String): Boolean
}

internal interface Cancellable {
    fun cancel()
}

/** One single-threaded worker with delayed tasks. */
internal interface Scheduler {
    fun execute(task: Runnable)
    fun schedule(delayMillis: Long, task: Runnable): Cancellable
}

/** Delivers callbacks on the main thread. */
internal interface Notifier {
    fun post(task: Runnable)
}
