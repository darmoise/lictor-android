package com.github.darmoise.lictor

/** Errors reported to callbacks and in [FlowState.Failed]. */
public enum class LictorError {
    /** No connection, timeout or TLS failure. */
    NETWORK,

    /** The server answered with an error, or something unexpected. */
    SERVER,
    RATE_LIMITED,

    /** The server speaks a newer protocol than this library. */
    UNSUPPORTED_SERVER,
    UNKNOWN_APP,
    INVALID_CODE,
    INVALID_INPUT,
    PURCHASE_NOT_VERIFIED,
    PROVIDER_DISABLED,
    EVICTION_LIMIT,
    LICENSE_REVOKED,
    DEVICE_REVOKED,
    NOT_RECLAIMABLE,
    FLOW_FAILED,
    FLOW_EXPIRED,

    /** The device clock is wrong (reclaim signature rejected twice). */
    CLOCK,

    /** The response violated the protocol, or the token did not verify. */
    BAD_RESPONSE,

    /** The Android Keystore key is temporarily unavailable. */
    KEY_UNAVAILABLE,

    /** No application can open the web page. */
    NO_BROWSER,
}
