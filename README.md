# lictor-android

A small Android client library for the [Lictor](https://github.com/darmoise/lictor-server) license server.

**No account, no sign-in: the e-mail address is typed only on the server's web page**, like in any web shop.
The app never asks for an e-mail address and has no login screen.

- Offline check of a signed license token (Ed25519), with a grace period.
- Buy and restore flow through the browser, polling for the result, activation code as a fallback.
- Silent token renewal, "restore on this phone" without an e-mail, import of a RuStore purchase.
- No UI, no analytics, no coroutines. The only dependency is `kotlin-stdlib`.

The library implements **protocol version 1** of the server (`protocol/` in the server repository).

| library tag | protocol version |
|---|---|
| v0.1.0 | 1 |

The library refuses to work with a server whose `GET /v1/health` reports a higher protocol version
(`LictorError.UNSUPPORTED_SERVER`). The library tag and the protocol version are independent.

## Install

The library is published through [JitPack](https://jitpack.io). Settings file:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Module file:

```kotlin
dependencies {
    implementation("com.github.darmoise:lictor-android:v0.1.0")
}
```

Requirements: `minSdk` 23, Kotlin 2.0 or newer in the host app. The AAR contains no third-party code.
The manifest adds only the `INTERNET` permission.

## Quick start

Get the public key of your server once (`GET /v1/pubkey`, field `public_key`) and put it into the app.

```kotlin
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Initialize in the main process only (see docs/integration.md).
        lictor = Lictor.create(
            this,
            LictorConfig(
                baseUrl = "https://license.example.com",
                appId = "app1",                      // app_id configured on the server
                product = "premium",
                serverPublicKey = "<base64 from /v1/pubkey>",
            ),
        )
    }

    companion object {
        lateinit var lictor: Lictor
    }
}
```

`Lictor.create` reads the state file, verifies the stored token once and touches the Android Keystore.
Call it from `Application.onCreate` or from a background thread. A second call with an equal config
returns the same instance; a different config throws `IllegalStateException`.

### Use the license

```kotlin
if (App.lictor.isPremium) { /* unlock */ }

App.lictor.startPurchase { error -> if (error != null) showError(error) }   // opens the browser
App.lictor.startRestore { error -> if (error != null) showError(error) }    // e-mail is typed on the web page
App.lictor.activateWithCode(userInput) { error -> /* null = success */ }     // "XXXX-XXXX" from the page or e-mail
App.lictor.reclaim { error -> /* after Revoked(DEVICE, reclaimable = true) */ }
App.lictor.importRuStore(invoiceId, purchaseId) { error -> /* RuStore purchase, no e-mail */ }

App.lictor.offer?.formatPrice()                         // price for the buy button from the cache, or null
App.lictor.loadOffer { offer -> /* refresh; null = no price */ }
```

All methods return at once and are safe to call on the main thread. Callbacks and listeners run on the main thread;
`null` in a callback means success. Read `lictor.state`, `lictor.flow` and `lictor.clockWarning` at any time.

```kotlin
App.lictor.addListener(object : Lictor.Listener {
    override fun onLicenseChanged(state: LicenseState) { render(state) }
    override fun onFlowChanged(flow: FlowState) { renderFlow(flow) }
})
```

A `Flow` for the host (no coroutines in the library):

```kotlin
fun Lictor.licenseFlow(): Flow<LicenseState> = callbackFlow {
    val listener = object : Lictor.Listener {
        override fun onLicenseChanged(state: LicenseState) { trySend(state) }
    }
    addListener(listener)
    trySend(state)
    awaitClose { removeListener(listener) }
}
```

### Return from the browser (App Link)

After payment or restore, the server pages show an "Open the app" button that points to
`https://license.example.com/open/<appId>`, where `<appId>` is the same `appId` that you pass to `Lictor.create` and that
is configured in `LICTOR_APPS` on the server (lower case). Declare it in the host manifest with `autoVerify`:

```xml
<activity android:name=".MainActivity" android:exported="true">
    <intent-filter android:autoVerify="true">
        <action android:name="android.intent.action.VIEW" />
        <category android:name="android.intent.category.DEFAULT" />
        <category android:name="android.intent.category.BROWSABLE" />
        <data android:scheme="https" android:host="license.example.com" android:path="/open/app1" />
    </intent-filter>
</activity>
```

Keep `android:path="/open/<appId>"` as an exact path (not `pathPrefix`): without it the `/f/...` page link would open
the app itself instead of the browser. If one server serves two apps, each app declares only its own path
(`/open/app1` in the first app, `/open/app2` in the second), so every "Open the app" button opens the right app.

Earlier versions of this guide used the plain `/open` path. The server still serves `/open`, but its pages now link to
`/open/<appId>`, which a manifest with `android:path="/open"` does not match: in an already installed app with the old
manifest the link opens in the browser instead of the app. Nothing is lost, because the library polls the server when
the app returns to the foreground. During the transition you can declare both paths in the intent filter:

```xml
<data android:scheme="https" android:host="license.example.com" android:path="/open" />
<data android:scheme="https" android:host="license.example.com" android:path="/open/app1" />
```

The server must publish a matching `/.well-known/assetlinks.json`; how it is derived from the server's app settings is
described in the [server documentation](https://github.com/darmoise/lictor-server). The library needs no code for the
return: when the app comes to the foreground, it polls the server for the result.

## States

| `LicenseState` | meaning | `isPremium` |
|---|---|---|
| `NotActivated` | no license on this device | no |
| `Active(expiresAtEpochSec)` | valid token | yes |
| `Grace(expiredAtEpochSec, graceEndsAtEpochSec)` | token expired, grace period (default 14 days) running; renewal is tried hourly | yes |
| `Expired` | token and grace period are over | no |
| `Revoked(reason, reclaimable)` | the server explicitly revoked the license or this device | no |
| `ClockInvalid` | the device clock is more than a day behind the token's issue time | no |

The license is blocked only by explicit server answers (`license_revoked`, `device_revoked`). Timeouts,
HTTP 5xx and any other failure never block it; the library just tries again later.
`clockWarning` is true when the date and time look wrong, so the host can suggest checking them.

| `FlowState` | meaning |
|---|---|
| `Idle` | nothing is running |
| `InProgress(kind, polling)` | a buy or restore page was opened; `polling` is true while the app asks the server for the result. With `polling = false` (polling ended, or the server answered `rate_limited`) the host should show a hint about the activation code and a "check again" button (`checkNow()`) |
| `Failed(error)` | the flow ended; reset by the next start or by `cancelFlow()` |

| `LictorError` | meaning |
|---|---|
| `NETWORK` | no connection, timeout, TLS failure |
| `SERVER` | unexpected server answer or 5xx |
| `RATE_LIMITED` | too many requests |
| `UNSUPPORTED_SERVER` | the server speaks a newer protocol |
| `UNKNOWN_APP` | `appId` is not configured on the server |
| `INVALID_CODE` | the activation code is malformed, unknown, used or expired |
| `INVALID_INPUT` | RuStore identifiers have a wrong format (not sent) |
| `PURCHASE_NOT_VERIFIED` | the store does not confirm the purchase |
| `PROVIDER_DISABLED` | the server has no store import configured |
| `EVICTION_LIMIT` | too many device replacements; nothing was consumed |
| `LICENSE_REVOKED` / `DEVICE_REVOKED` | explicit revocation. When it ends a restore flow or an activation, the license already on the device is left unchanged |
| `NOT_RECLAIMABLE` | reclaim is not possible in the current state |
| `FLOW_FAILED` / `FLOW_EXPIRED` | the web flow was denied, failed, or is unknown to the server |
| `CLOCK` | the device clock is wrong (reclaim rejected twice) |
| `BAD_RESPONSE` | protocol violation, or the token did not verify |
| `KEY_UNAVAILABLE` | the Keystore key cannot be used right now; try again later |
| `NO_BROWSER` | no application can open the page |

More details, lifecycle, storage, threat model: [docs/integration.md](docs/integration.md).
Texts and screens for the host app: [docs/ux-guide.md](docs/ux-guide.md).

## Design in short

- Token check on pure Kotlin Ed25519 (`BigInteger`), the same code on every API level. One check takes about 10 ms on a warm desktop JVM (measure on your lowest supported device);
  the result is cached while the token string is unchanged.
- The device key is ECDSA P-256 in the Android Keystore (non-exportable). The token is bound to it.
- State and the price cache are stored in `noBackupFilesDir`, so Auto Backup does not copy them.
- The price request (`GET /v1/offer`) does not check the protocol version; any unexpected answer means "no price".
- One background daemon thread; no WorkManager, no services. Renewal and polling run when the app comes to the foreground.
- No logging at all. The token, the verifier and activation codes are never written anywhere except the state file.
- HTTPS only. The server public key is part of the app configuration; no pinning, no trust on first use.

## What is verified and what is not

Verified by JVM unit tests (`./gradlew testDebugUnitTest`): token verification against all vectors of the protocol
(`valid`, `invalid`, activation codes, reclaim proofs), Ed25519 against RFC 8032 and against the JDK, key conversion,
the state file, the HTTP transport, the license automaton on fakes with virtual time, the policy. Also checked
by Gradle: `lintDebug`, `assembleRelease`, publication to a local Maven repository, and source checks (no `android.`
in the core, no logging, no third-party imports).

**Not verified in this environment** (no device, no emulator, no GitHub, no JitPack): the code on the Android Keystore,
Intent and lifecycle callbacks on a device, the real `noBackupFilesDir`, the instrumented tests in `src/androidTest`,
the GitHub Actions workflows, the JitPack build, and a manual run against a real server.

## Limitations

- A token is valid offline until `exp`. A revoked license or device keeps working until the next successful renewal
  or until the token (plus grace period) expires.
- Moving the device date back is detected only when it is more than a day behind the token's issue time.
- The host must not copy the token or the verifier to its own storage or logs.
- Rooted devices are outside the threat model.
- Android 6.0 to 7.1.1 (API 23-25) lack the ISRG Root X1 root: with a Let's Encrypt certificate the requests fail with a TLS error and the library reports `NETWORK`. Use a certificate from a CA trusted on those versions, or a higher `minSdk` in the host.

## Build

```
./gradlew --no-daemon testDebugUnitTest lintDebug assembleRelease
scripts/sync-protocol.sh <path-to-lictor-server>   # refreshes src/test/resources/protocol/
```

## License

MIT, see [LICENSE](LICENSE).
