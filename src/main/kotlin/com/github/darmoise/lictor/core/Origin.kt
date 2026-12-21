package com.github.darmoise.lictor.core

import java.net.URI
import java.net.URISyntaxException

/** Origin handling that matches the server's OriginOf (lower-case host, default port dropped). */
internal object Origin {
    /** Returns `https://host[:port]` for a base URL (a trailing slash is accepted) or throws. */
    fun parseBase(baseUrl: String): String {
        val uri = try {
            URI(baseUrl.trim())
        } catch (e: URISyntaxException) {
            throw IllegalArgumentException("baseUrl is not a valid URL")
        }
        require(uri.scheme.equals("https", ignoreCase = true)) { "baseUrl must use https" }
        require(uri.userInfo == null && uri.query == null && uri.fragment == null) { "baseUrl must be an origin only" }
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") { "baseUrl must not have a path" }
        return of(uri) ?: throw IllegalArgumentException("baseUrl must have a host")
    }

    /** The normalized origin of [uri], or null when it has no scheme or host. */
    fun of(uri: URI): String? {
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase()
        if (host.isNullOrEmpty()) return null
        val port = uri.port
        val h = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val defaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return if (port > 0 && !defaultPort) "$scheme://$h:$port" else "$scheme://$h"
    }

    /** True when [url] is an https URL on exactly the [origin] and carries no user info. */
    fun isOnOrigin(url: String, origin: String): Boolean {
        val uri = try {
            URI(url)
        } catch (e: URISyntaxException) {
            return false
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null) return false
        return of(uri) == origin
    }
}
