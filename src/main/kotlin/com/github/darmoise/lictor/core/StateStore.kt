package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.FlowKind
import com.github.darmoise.lictor.RevokedReason
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Everything the library keeps on disk. There is no device label and no e-mail. */
internal data class PersistedState(
    val token: String? = null,
    val verifier: String? = null,
    val flowKind: FlowKind? = null,
    /** Epoch seconds when the flow was started. */
    val flowStartedAt: Long = 0,
    val revokedReason: RevokedReason? = null,
    val revokedReclaimable: Boolean = false,
    /** Epoch seconds of the last refresh attempt, also a failed one. */
    val lastRefreshAttempt: Long = 0,
    /** True when the device clock was more than a day ahead of `iat` at the time the token was received. */
    val aheadFlag: Boolean = false,
    /** Epoch seconds of the first observation that the device key is missing; 0 when there is none. */
    val keyMissingSince: Long = 0,
) {
    override fun toString(): String = "PersistedState" // never print the token or the verifier
}

/** The state file: `<dir>/state.json`, written atomically (temporary file, then rename). */
internal class StateStore(
    private val dir: File,
    private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
) {
    private val file = File(dir, "state.json")
    private val tmp = File(dir, "state.json.tmp")

    /** Reads the state; a missing, unreadable or corrupted file gives the empty state. */
    fun load(): PersistedState {
        return try {
            if (!file.isFile || file.length() > MAX_FILE_BYTES) return PersistedState()
            val json = parseObject(file.readText(Charsets.UTF_8)) ?: return PersistedState()
            if (json.longOrNull("v") != SCHEMA_VERSION.toLong()) return PersistedState()
            PersistedState(
                token = json.stringOrNull("token"),
                verifier = json.stringOrNull("verifier"),
                flowKind = json.stringOrNull("flowKind")?.let { name -> FlowKind.values().firstOrNull { it.name == name } },
                flowStartedAt = json.longOrNull("flowStartedAt") ?: 0,
                revokedReason = json.stringOrNull("revokedReason")?.let { name -> RevokedReason.values().firstOrNull { it.name == name } },
                revokedReclaimable = json.booleanOrNull("revokedReclaimable") ?: false,
                lastRefreshAttempt = json.longOrNull("lastRefreshAttempt") ?: 0,
                aheadFlag = json.booleanOrNull("aheadFlag") ?: false,
                keyMissingSince = json.longOrNull("keyMissingSince") ?: 0,
            )
        } catch (e: IOException) {
            PersistedState()
        } catch (e: RuntimeException) {
            PersistedState()
        }
    }

    /** Writes the state atomically. Returns false when the write failed (the old file is kept). */
    fun save(state: PersistedState): Boolean {
        return try {
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return false
            val sb = StringBuilder("{\"v\":").append(SCHEMA_VERSION)
            state.token?.let { sb.append(",\"token\":").append(jsonString(it)) }
            state.verifier?.let { sb.append(",\"verifier\":").append(jsonString(it)) }
            state.flowKind?.let { sb.append(",\"flowKind\":").append(jsonString(it.name)) }
            sb.append(",\"flowStartedAt\":").append(state.flowStartedAt)
            state.revokedReason?.let { sb.append(",\"revokedReason\":").append(jsonString(it.name)) }
            sb.append(",\"revokedReclaimable\":").append(state.revokedReclaimable)
            sb.append(",\"lastRefreshAttempt\":").append(state.lastRefreshAttempt)
            sb.append(",\"aheadFlag\":").append(state.aheadFlag)
            sb.append(",\"keyMissingSince\":").append(state.keyMissingSince)
            sb.append('}')
            FileOutputStream(tmp).use { out ->
                out.write(sb.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!rename(tmp, file)) {
                tmp.delete()
                return false
            }
            true
        } catch (e: IOException) {
            false
        } catch (e: RuntimeException) {
            false
        }
    }

    private companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_FILE_BYTES = 256 * 1024L
    }
}
