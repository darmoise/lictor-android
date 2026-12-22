# UX guide for the host app

The library has no UI. This guide says what each state means for the host's screens and gives English text samples.

## Rules

- Never use the words "account", "sign in", "register", "login" or "log in" in the app, and never put an e-mail field in
  the app. The e-mail address is typed only on the server's web page that the browser opens.
- Never lock the user out because of a network problem. Only `Revoked`, `ClockInvalid` (it turns premium off as well) and (after a time) `Expired` reduce features.
- Show errors next to the action that caused them; do not show raw error names.

## States and screens

| state | what the screen does | sample text |
|---|---|---|
| `NotActivated` | show the offer and the buttons | "Unlock Premium" / "Restore purchase" / "I have an activation code" |
| `Active` | premium features on; nothing to show | - |
| `Grace` | premium on; optional quiet hint | "Could not check your license for a while. Connect to the internet to keep Premium." |
| `Expired` | premium off, offer to restore | "Your license could not be renewed. Connect to the internet and try again, or restore your purchase." |
| `Revoked(DEVICE, reclaimable = true)` | premium off; offer reclaim | "Premium was moved to another device." / button "Restore on this phone" |
| `Revoked(DEVICE, reclaimable = false)` or `Revoked(LICENSE, _)` | premium off; explain, offer restore | "This license is no longer valid. If you think this is a mistake, contact support." |
| `ClockInvalid` | premium off; point to the clock | "Check the date and time of your phone." |
| any state with `clockWarning` | optional hint | "Check the date and time of your phone." |

## Price on the button

Show the price the server publishes (`lictor.offer?.formatPrice()`), and the plain text when there is none:

- with a price: "Unlock Premium - 100,00 ₽"
- without a price: "Unlock Premium"

Rules: the button works with or without the price. Never show "Free", 0 or a placeholder when the price is missing.
Never show the user an error about loading the price. The final price is shown on the payment page.

## Flow screens

| `FlowState` | what to show | sample text |
|---|---|---|
| `InProgress(kind, polling = true)` | a progress indicator and a "Cancel" button | buy: "Waiting for the payment..." / restore: "Waiting for your confirmation..." |
| `InProgress(kind, polling = false)` | a "Check again" button (it calls `checkNow()`) and a hint to enter the activation code. Polling also ends in this state when the server answered "too many requests" (`rate_limited`), so always show the hint and the button here | "Finished in the browser? Come back here, or enter the activation code from the page." |
| `Failed(FLOW_FAILED)` | explain and offer to try again | "The payment was not completed." / "The request was declined." |
| `Failed(FLOW_EXPIRED)` | offer the code | "This request has expired. Enter the activation code from the page or start again." |
| `Failed(EVICTION_LIMIT)` | explain | "Too many devices were changed recently. Try again later." |
| `Failed(LICENSE_REVOKED)` | the restore concerned a revoked license; the license already on the phone is unchanged | "This purchase is no longer valid. If you think this is a mistake, contact support." |

Call the start methods only while your screen is visible: Android 10+ blocks opening the browser from the background.

Before the browser opens, say what happens: "We will open a web page where you enter your e-mail address and pay."
For restore: "We will open a web page where you enter the e-mail address used for the purchase. We send you a link."

## Activation code

Offer it as a small link under the main buttons: "I have an activation code". The code looks like `XXXX-XXXX`; accept any
case, spaces and dashes (use `normalizeActivationCode` to validate while typing).

| error | sample text |
|---|---|
| `INVALID_CODE` | "This code did not work. Check it and try again. Codes work once and expire after 24 hours." |
| `RATE_LIMITED` | "Too many attempts. Try again in a while." |
| `NETWORK` | "No connection. Check your internet and try again." |
| `EVICTION_LIMIT` | "Too many devices were changed recently. Try again later." |
| other | "Something went wrong. Try again later." |

## Other actions

| action | sample text |
|---|---|
| reclaim button | "Restore on this phone" |
| `CLOCK` after reclaim | "Check the date and time of your phone, then try again." |
| `NOT_RECLAIMABLE` | "This phone can no longer be restored this way. Use \"Restore purchase\"." |
| `NO_BROWSER` | "No web browser was found on this phone." |
| `NETWORK` on start | "No connection. Connect to the internet and try again." |
| `KEY_UNAVAILABLE` | "The secure storage of this phone is not ready. Try again in a moment." |
| RuStore import in progress | "Looking for your purchase..." |
| `PURCHASE_NOT_VERIFIED` | "The store did not confirm this purchase." |

Do not show the activation code, the purchase identifiers or the token anywhere except the input field where the user
types the code.
