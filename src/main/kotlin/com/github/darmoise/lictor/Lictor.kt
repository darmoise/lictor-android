package com.github.darmoise.lictor

import android.app.Application
import android.content.Context
import android.os.Build
import com.github.darmoise.lictor.android.AndroidClock
import com.github.darmoise.lictor.android.AndroidUrlOpener
import com.github.darmoise.lictor.android.KeystoreDeviceKeyProvider
import com.github.darmoise.lictor.android.LifecycleBridge
import com.github.darmoise.lictor.android.MainThreadNotifier
import com.github.darmoise.lictor.core.ApiClient
import com.github.darmoise.lictor.core.ExecutorScheduler
import com.github.darmoise.lictor.core.ForegroundTracker
import com.github.darmoise.lictor.core.HttpUrlTransport
import com.github.darmoise.lictor.core.InstanceRegistry
import com.github.darmoise.lictor.core.LicenseManager
import com.github.darmoise.lictor.core.ManagerSettings
import com.github.darmoise.lictor.core.OfferStore
import com.github.darmoise.lictor.core.StateStore
import java.io.File

/**
 * The entry point of the library: license state, buy and restore flows, activation codes, reclaim and
 * RuStore import. There is one instance per process, see [create].
 *
 * Reading properties is synchronous and cheap. Listeners and result callbacks run on the main thread.
 * Every other method returns at once and works on one background thread.
 */
public class Lictor private constructor(
    private val config: LictorConfig,
    private val manager: LicenseManager,
    private val tracker: ForegroundTracker,
) {
    /** The license state, recomputed from the device clock at every read. */
    public val state: LicenseState get() = manager.state

    /** The state of the buy or restore flow. */
    public val flow: FlowState get() = manager.flow

    /** True for [LicenseState.Active] and [LicenseState.Grace] only. */
    public val isPremium: Boolean
        get() = state.let { it is LicenseState.Active || it is LicenseState.Grace }

    /**
     * True when the device date and time look wrong (far ahead when the token arrived, or more than a
     * day behind its issue time). The host may suggest checking the date and time.
     */
    public val clockWarning: Boolean get() = manager.clockWarning

    /**
     * The last known offer (price for the buy button) from the cache, or null when there is none. Read it at
     * once and call [loadOffer] to refresh it. A missing offer must never block the buy button.
     */
    public val offer: Offer? get() = manager.offer

    public fun addListener(l: Listener) {
        manager.addListener(l)
    }

    public fun removeListener(l: Listener) {
        manager.removeListener(l)
    }

    /** Starts a purchase: creates a flow on the server and opens its web page in the browser. */
    public fun startPurchase(onResult: ((LictorError?) -> Unit)? = null) {
        manager.startFlow(FlowKind.BUY, onResult)
    }

    /** Starts the restore of a purchase: the web page asks for the e-mail address, not the app. */
    public fun startRestore(onResult: ((LictorError?) -> Unit)? = null) {
        manager.startFlow(FlowKind.RESTORE, onResult)
    }

    /** Forgets the running flow. The user then needs an activation code or a new restore. */
    public fun cancelFlow() {
        manager.cancelFlow()
    }

    /** Activates with the code from the web page or the e-mail ("XXXX-XXXX", the case and dashes do not matter). */
    public fun activateWithCode(code: String, onResult: ((LictorError?) -> Unit)? = null) {
        manager.activateWithCode(code, onResult)
    }

    /** Imports a RuStore purchase by `Purchase.invoiceId` and `Purchase.purchaseId` of the RuStore payments SDK. */
    public fun importRuStore(invoiceId: String, purchaseId: String, onResult: ((LictorError?) -> Unit)? = null) {
        manager.importRuStore(invoiceId, purchaseId, onResult)
    }

    /**
     * Refreshes [offer] from the server when the cache is older than 10 minutes. Needs no license and no device
     * key. The callback gets the current offer (the cached one when the request failed, or null), on the main
     * thread. Calls made at the same time share one request. Do not call it in a loop: the server allows 120
     * requests per hour from one IP address.
     */
    public fun loadOffer(onResult: ((Offer?) -> Unit)? = null) {
        manager.loadOffer(onResult)
    }

    /** Takes the device slot back after [LicenseState.Revoked] with `reclaimable = true`, without an e-mail. */
    public fun reclaim(onResult: ((LictorError?) -> Unit)? = null) {
        manager.reclaim(onResult)
    }

    /**
     * Runs the lifecycle checks (polling of a running flow, token refresh) as if the app came to the
     * foreground. Call it when [create] ran after the first activity was already started.
     */
    public fun checkNow() {
        tracker.checkNow()
    }

    public interface Listener {
        /** The state or [clockWarning] changed. */
        public fun onLicenseChanged(state: LicenseState) {}

        public fun onFlowChanged(flow: FlowState) {}

        /** The offer changed or was erased (null). Not called when a refresh returns the same offer. */
        public fun onOfferChanged(offer: Offer?) {}
    }

    public companion object {
        private val registry = InstanceRegistry<LictorConfig, Lictor>()

        /**
         * Returns the library instance of this process. The first call loads the state file, verifies the
         * stored token once and touches the Android Keystore, so call it from `Application.onCreate` or a
         * background thread. A repeated call with an equal [config] returns the same instance; a different
         * [config] throws [IllegalStateException].
         */
        public fun create(context: Context, config: LictorConfig): Lictor =
            registry.getOrCreate(config) {
                val app = context.applicationContext
                val scheduler = ExecutorScheduler()
                val manager = LicenseManager(
                    settings = ManagerSettings(
                        appId = config.appId,
                        product = config.product,
                        serverPublicKey = config.publicKeyBytes,
                        origin = config.origin,
                        deviceLabel = config.deviceLabel ?: Build.MODEL,
                        graceDays = config.gracePeriodDays,
                    ),
                    api = ApiClient(HttpUrlTransport(config.origin)),
                    keys = KeystoreDeviceKeyProvider(),
                    clock = AndroidClock,
                    urls = AndroidUrlOpener(app),
                    store = StateStore(File(app.noBackupFilesDir, "lictor")),
                    scheduler = scheduler,
                    notifier = MainThreadNotifier(),
                    offerStore = OfferStore(File(app.noBackupFilesDir, "lictor")),
                )
                val tracker = ForegroundTracker(scheduler, manager)
                (app as? Application)?.registerActivityLifecycleCallbacks(LifecycleBridge(tracker))
                manager.start()
                Lictor(config, manager, tracker)
            }
    }
}
