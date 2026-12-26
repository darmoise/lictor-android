# Integration guide

## Initialization

```kotlin
val lictor = Lictor.create(applicationContext, config)
```

- `create` loads the state file, checks the stored token (one Ed25519 verification, about 10 ms on a warm
  desktop JVM, more on a slow phone; measure on your lowest supported device) and uses the Android Keystore. Call it from `Application.onCreate` or a
  background thread.
- Initialize in the **main process only**. `Application.onCreate` runs in every process of the app; check
  `Application.getProcessName()` on API 28+ (or the process name by other means) before creating the instance.
- The library keeps only `context.applicationContext`. Repeated `create` with an equal `LictorConfig` returns the
  same instance; a different config throws `IllegalStateException`. The call is thread-safe.
- `LictorConfig` validates its input: `baseUrl` must be `https`, an origin without path (a trailing `/` is accepted),
  `serverPublicKey` must be standard base64 of 32 bytes on the Ed25519 curve, `appId` must not be empty. A wrong
  value throws `IllegalArgumentException`.
- The library registers `Application.ActivityLifecycleCallbacks` itself. If `create` runs after the first activity
  has already started (lazy initialization), call `lictor.checkNow()` once from that activity.

## Lifecycle

The library has no background services. Work happens when the app comes to the foreground (the first started
activity), after `create`, and on `checkNow()`:

1. If a buy or restore flow is stored, a polling session starts: the first request at once, then about every 2 seconds,
   at most 120 seconds. The session stops when the app goes to the background (with a delay of about one second, so
   screen rotation does not interrupt it), and a new session starts at the next foreground. After a process restart
   the stored flow is picked up in the same way.
2. The token renewal policy runs (see below).
3. Listeners get `onLicenseChanged` when the state changed with time (for example `Active` to `Grace`).

Return from the browser through the App Link (`https://<server>/open/<appId>`, the exact path of this app; the plain `/open` is the legacy form) simply brings the app to the foreground and
starts the polling session. The link carries no secret.

### Renewal policy

- `Active`: renewal starts when a third of the token life is left (10 days of 30), at most once per 24 hours.
- `Grace` and `Expired`: renewal is tried at most once per hour. The server accepts an expired token of an active
  license, so the state returns to `Active` by itself when the network is back.
- While `clockWarning` is true, renewal is tried every hour (at most) regardless of the remaining life.
- A revoked state (`Revoked`) does not start renewals.
- If the stored time of the last attempt is in the future (the clock went back), the throttle is ignored.

## Flows

- `startPurchase` / `startRestore`: checks `GET /v1/health` once per process, creates a flow, stores the verifier, opens
  the page. With no network the call fails with `NETWORK` before the browser opens. If no browser exists, `NO_BROWSER`.
  The page address must be https on the same host as `baseUrl`, otherwise `BAD_RESPONSE`.
- If the server answers `license_revoked` while the flow is polled, the verifier is erased and the flow becomes
  `Failed(LICENSE_REVOKED)`. The token and the state already on the device are **not** touched, because the flow may have
  concerned another license. Only an explicit answer of the renewal request blocks the current license.
- The page is opened with `startActivity` after the network requests. Android 10+ blocks starting activities from the
  background, so call `startPurchase` / `startRestore` only while your activity is visible and do not call them just
  before the app can go to the background.
- `cancelFlow()` erases the verifier. If the user already paid, an activation code or a new restore is needed.
- `activateWithCode`: the code is normalized locally (trim, spaces and dashes removed, upper case, `O` to `0`,
  `I` and `L` to `1`); a malformed code fails with `INVALID_CODE` without a request. The public function
  `normalizeActivationCode` is available for input fields.
- `reclaim()`: possible only in `Revoked(DEVICE, reclaimable = true)` with the old token still stored. The request is
  signed with the device key. If the device clock is off, the library retries once with the server's time and
  otherwise reports `CLOCK`.

## Price on the button

The server publishes the price of the app's product, so the buy button can show it:

```kotlin
button.text = lictor.offer?.let { "Unlock Premium - ${it.formatPrice()}" } ?: "Unlock Premium"   // cached value, at once
lictor.loadOffer { offer -> /* null when there is no price */ button.text = label(offer) }       // refresh
// or react to changes: Lictor.Listener.onOfferChanged(offer: Offer?)
```

- `lictor.offer` reads the cache and never blocks. `loadOffer` asks `GET /v1/offer?app_id=...` when the cache is older
  than 10 minutes; calls made at the same time share one request. It needs no license, device key or token, and the
  library does not call it by itself: call it when your offer screen opens, not in a loop. The server allows 120
  requests per hour from one IP address.
- The button must work without a price. If there is no cache and the request fails, `offer` stays `null`; show the
  button without a price and do not show an error. The request does not check the protocol version and treats any
  unexpected answer as "no price". An older server without the endpoint (404) simply has no price.
- The price is informative. The amount charged is set by the server and shown on the payment page.
- `formatPrice(locale)` gives two decimals and no thousands separator, with the decimal separator of the locale.
  Currency symbols: RUB `₽`, USD `$`, EUR `€`, KZT `₸`, UAH `₴`, BYN `Br`, GBP `£`; every other currency
  is shown by its code. Russian, Ukrainian, Belarusian and Kazakh locales and locales with a decimal comma put the
  symbol after the number with a no-break space ("100,00 ₽", "9,99 €"); other locales put it before the number
  ("$9.99", "CHF 9.99"). A host that wants another format can use `offer.price` and `offer.currency` directly.
- An answer for another product, or `unknown_app`, erases the cache; network errors, 5xx, 429 and 404 keep it.

## RuStore import

The library does not depend on the RuStore SDK. The host reads the identifiers with the RuStore payments SDK
(`getPurchases()`; `Purchase.invoiceId` and `Purchase.purchaseId`) and passes them unchanged (only trimmed):

```kotlin
lictor.importRuStore(invoiceId = purchase.invoiceId, purchaseId = purchase.purchaseId) { error -> /* null = ok */ }
```

`purchaseId` is a secret that proves ownership: do not log it and do not show it in the UI. A repeated import works as
long as the app can obtain the identifiers from the store.

## What is stored and where

`noBackupFilesDir/lictor/state.json`, written atomically (temporary file and rename). It holds the token, the verifier of
a running flow, the flow kind and start time, the revocation marker, the time of the last renewal attempt and the
"clock is ahead" flag. It holds no device label and no e-mail. A damaged file is treated as empty.

- The directory is excluded from Auto Backup and device transfer by the platform, so no manifest merge is needed. The
  Keystore key does not move to another phone either, so a copied token would fail the device check and be erased.
  The host should still declare its own backup rules for its own files, and must never copy the token or the verifier
  into its own storage.
- The file is not encrypted. A token without the private key of the device is useless for an unmodified library on
  another device. The server's `/v1/refresh` does not require a device signature: the holder of a token whose `dev`
  matches the request key can renew it. The conclusion of the threat model does not change.

`noBackupFilesDir/lictor/offer.json` is the offer cache (app id, server origin, product id, price, currency,
description and the time of the fetch), written the same way. It holds no token and no device data. A cache that
belongs to another app id or server, or a damaged file, is treated as empty.

## Logging

The library writes nothing to the log. Keep it that way in the host: **never log the token, the verifier or an
activation code**.

## The device key

An ECDSA P-256 key with the alias `lictor_device_key_v1` is created lazily in the Android Keystore on first use. It is
not exportable and needs no user authentication.

- If the Keystore is temporarily unusable, calls fail with `KEY_UNAVAILABLE` and the state does not change. The stored
  token is **not** erased and the state is computed without the device check; the check is repeated on every foreground
  and `checkNow()`. While the key is unverified, renewal, reclaim and polling do not run. A working key is never
  deleted because of a single negative answer: the Android Keystore also answers "not found" (null or false) when it
  has a temporary problem.
- When nothing depends on the key (no token, no running flow, no revocation marker), a missing key is created at once.
  When something does, the loss is confirmed in two steps. The first observation ("no alias", or "no public key") is
  re-checked on a fresh Keystore instance and the private key is probed; if it is readable, nothing is recreated.
  Otherwise the library stores the time of the first observation in the state file and keeps answering
  `KEY_UNAVAILABLE`. The key is replaced only after a later check finds the same picture in another process run at least
  30 minutes after the first observation, or in any run at least 24 hours after it. Any successful check of the key clears the marker. Until the loss is
  confirmed the token stays and the state is computed without the device check.
- If the key is lost (the alias is gone and a new key was generated), the token no longer matches the
  device: it is erased and the state becomes `NotActivated`. Restore the purchase through the browser (`startRestore`);
  the device uses a slot as usual. Reclaim is not possible without the old key.

## Threat model and known limits

- Rooted devices and a modified library are outside the model.
- The token is checked offline against the server key embedded in the app. Revocation takes effect at the next
  successful renewal or at expiry (up to 30 days plus the grace period without network).
- Device clock: if the clock is more than a day behind the token's issue time, the state is `ClockInvalid` and renewal
  runs every hour. A user who manually pins the date inside the window [issue time minus one day, expiry) can keep the
  license alive offline until the token expires; this is a known limit of an offline model. While the clock runs ahead
  of the server (more than a day at the time of receipt), `clockWarning` is true and renewal is tried hourly.
  If the clock runs ahead by more than the token life plus the grace period, a fresh token is `Expired` at once, with
  `clockWarning`, until the date is fixed.
- No certificate pinning and no trust on first use: the server key is configured by the app author, the transport is
  HTTPS with the system trust store. There is no key rotation in protocol version 1.

## Known limitations

- If writing `state.json` fails (for example the disk is full), the new token or the erased verifier lives only in memory
  until the process restarts.
- Devices before Android 7.1.1 do not trust the ISRG Root X1 root. With a Let's Encrypt certificate on the server,
  requests on API 23-24 fail with a TLS error and the library returns `NETWORK`. Use a certificate from a CA that these
  versions trust, or set a higher `minSdk` in the host app.

## Shrinking

No reflection and no serializers are used, so the library ships no consumer ProGuard or R8 rules and needs none.

## Publishing

Releases are built by JitPack from tags `vMAJOR.MINOR.PATCH` (`jitpack.yml` runs
`./gradlew --no-daemon -x test -x lint publishReleasePublicationToMavenLocal`). The JitPack build is not verified in
the authoring environment; if the `install` command is not picked up there, remove `jitpack.yml` and JitPack will use
its defaults. The GitHub release workflow publishes the AAR and `SHA256SUMS`.

## Tests of the library

`scripts/sync-protocol.sh <path-to-lictor-server>` copies `test-vectors.json` and `VERSION` from the server repository
and compares the copies. The unit tests need no server and no network.
