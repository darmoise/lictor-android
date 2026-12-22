package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.Offer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** A cached offer with the time it was fetched and the server it belongs to. */
internal class StoredOffer(val offer: Offer, val fetchedAt: Long, val appId: String, val origin: String)

/**
 * The offer cache file: `<dir>/offer.json`, written atomically like the state file. It holds no token and no
 * device data. With a null [dir] nothing is persisted.
 */
internal class OfferStore(
    private val dir: File?,
    private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
) {
    private val file = dir?.let { File(it, "offer.json") }
    private val tmp = dir?.let { File(it, "offer.json.tmp") }

    /** Reads the cache; a missing, corrupted or foreign file (other app id or origin) gives null. */
    fun load(appId: String, origin: String): StoredOffer? {
        val f = file ?: return null
        return try {
            if (!f.isFile || f.length() > MAX_FILE_BYTES) return null
            val json = parseObject(f.readText(Charsets.UTF_8)) ?: return null
            if (json.longOrNull("v") != SCHEMA_VERSION.toLong()) return null
            if (json.stringOrNull("appId") != appId || json.stringOrNull("origin") != origin) return null
            val offer = Offer(
                json.stringOrNull("productId") ?: return null,
                json.stringOrNull("price") ?: return null,
                json.stringOrNull("currency") ?: return null,
                json.stringOrNull("description") ?: return null,
            )
            StoredOffer(offer, json.longOrNull("fetchedAt") ?: return null, appId, origin)
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    /** Writes the cache atomically. Returns false when the write failed (the old file is kept). */
    fun save(s: StoredOffer): Boolean {
        val d = dir ?: return false
        val f = file ?: return false
        val t = tmp ?: return false
        return try {
            if (!d.isDirectory && !d.mkdirs() && !d.isDirectory) return false
            val sb = StringBuilder("{\"v\":").append(SCHEMA_VERSION)
            sb.append(",\"appId\":").append(jsonString(s.appId))
            sb.append(",\"origin\":").append(jsonString(s.origin))
            sb.append(",\"productId\":").append(jsonString(s.offer.productId))
            sb.append(",\"price\":").append(jsonString(s.offer.price))
            sb.append(",\"currency\":").append(jsonString(s.offer.currency))
            sb.append(",\"description\":").append(jsonString(s.offer.description))
            sb.append(",\"fetchedAt\":").append(s.fetchedAt)
            sb.append('}')
            FileOutputStream(t).use { out ->
                out.write(sb.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!rename(t, f)) {
                t.delete()
                return false
            }
            true
        } catch (e: IOException) {
            false
        } catch (e: RuntimeException) {
            false
        }
    }

    /** Deletes the cache file. */
    fun clear() {
        try {
            file?.delete()
        } catch (e: RuntimeException) {
            // Nothing to do: a file that cannot be deleted is ignored or overwritten later.
        }
    }

    private companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_FILE_BYTES = 1024 * 1024L
    }
}
