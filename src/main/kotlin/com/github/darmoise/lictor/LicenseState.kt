package com.github.darmoise.lictor

/** The license state computed from the stored token and the device clock. */
public sealed class LicenseState {
    /** No license on this device. */
    public data object NotActivated : LicenseState()

    /** A valid token; [expiresAtEpochSec] is its `exp`. */
    public data class Active(public val expiresAtEpochSec: Long) : LicenseState()

    /** The token expired, but the grace period is still running. */
    public data class Grace(public val expiredAtEpochSec: Long, public val graceEndsAtEpochSec: Long) : LicenseState()

    /** The token and the grace period are over. */
    public data object Expired : LicenseState()

    /** The server explicitly revoked the license or this device. */
    public data class Revoked(public val reason: RevokedReason, public val reclaimable: Boolean) : LicenseState()

    /** The device clock is more than a day behind the time the token was issued. */
    public data object ClockInvalid : LicenseState()
}

/** Why the license is revoked. */
public enum class RevokedReason { LICENSE, DEVICE }

/** The state of the buy or restore flow. */
public sealed class FlowState {
    public data object Idle : FlowState()

    /** A flow was started; [polling] is true while the app asks the server for the result. */
    public data class InProgress(public val kind: FlowKind, public val polling: Boolean) : FlowState()

    /** The flow ended with [error]; reset to [Idle] by a new start or [Lictor.cancelFlow]. */
    public data class Failed(public val error: LictorError) : FlowState()
}

/** The kind of a web flow. */
public enum class FlowKind { BUY, RESTORE }
