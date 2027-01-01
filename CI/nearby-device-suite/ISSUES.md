# Nearby device suite: issues found

Two runs on 28 December 2026 with a Galaxy S21 (Android 15) and an iPhone 13 Pro
Max (iOS 26.5): the first on upstream main `7f31abdc5`, the second on the branch
with the fixes. Each issue starts with where it stands after the second run; the
text below that, with its line numbers, describes the first one.

Order: most important first; the numbers are only names.

## NB-11 Any-mint request: the money arrives, but both phones say it failed (high)

**Fixed.** Once the ecash is claimed, the payer is told it was received, and the receiver keeps it at the mint it came from when the move to the default mint fails.

- **Case:** P12 with Android paying.
- **Steps:** On the iPhone the default mint is Testnut. Open a Cashu Request for 22
  sats without choosing a mint. Android pays it from the mutinynet mint, which the
  iPhone also has.
- **Expected:** Received, at the default mint or at the mint it came from.
- **Actual:** iPhone: "Moving to your default mint", then "Payment Failed / The
  payment failed. Try again or use another mint." Android: "Payment failed / This
  payment couldn't be reclaimed yet. Check History before trying again." But the 22
  sats left Android and are in the iPhone's wallet at mutinynet. Both histories show
  the payment as completed.
- **Why it matters:** Both people are told to try again, so the payer can pay twice.
- **Cause (proven in code):** `WalletManager+Nearby.swift`,
  `settleForeignNearbyToken`, first claims the ecash (`sourceWallet.receive`) and
  then converts it over Lightning. Any error after the claim is reported to the payer
  as a rejection. Android does the same in `NfcForeignMintSettlement.kt`; its own
  error text says "Received funds remain at the source mint", and
  `BitchatPaymentCoordinator.kt` still answers `NOT_CLAIMED`.
- **About this test:** The conversion had to fail here, because the two test mints
  cannot pay each other. With real mints it fails when the fee is over the 5 % limit
  or the Lightning payment does not go through.
- **Android as the receiver:** Not reproduced on the phone. Its default mint was the
  one that was paid, so nothing was converted, and that payment passed.
- **Idea:** Once the ecash is claimed, tell the payer it was received, and keep it at
  the mint it came from if the conversion fails.

## NB-01 Android often never lists the iPhone (high)

**Fixed.** Android starts service discovery again when the MTU answer arrives late, unless its result is already in. See NB-12 for a rarer case with the same symptom.

- **Cases:** D1, D8, P3, P14 with Android paying; D8 and P14 with the iPhone paying.
- **Steps:** Open a Cashu Request on the iPhone. Open Send, Nearby on Android.
- **Expected:** The iPhone is listed within 10 s.
- **Actual:** With bitchat running in the background on both phones, 0 of 9
  openings listed the iPhone within 12 s, and one opening left alone for 45 s did
  not either. With bitchat closed on Android, 10 of 10 did, in about 2 s.
- **Evidence:** Android's log shows the same sequence for each failed attempt:
  `MTU timeout ... falling back to discoverServices` after 2.5 s,
  `GATT MTU changed` 0.2 to 0.45 s later, no services discovered, then
  `setup watchdog timeout (8000ms)`. The next attempt does the same. Attempts
  whose MTU answer comes within 2.5 s work.
- **Cause (proven up to the marked step):** `AndroidBleMeshTransport.kt`,
  `MTU_FALLBACK_TIMEOUT_MS = 2_500` (line 1128). When the MTU answer is late,
  the fallback calls `triggerServiceDiscovery` while the MTU request is still
  open. *Guess:* Android refuses or drops that call because it runs one GATT
  operation at a time. Discovery is guarded by `discoveryStarted.compareAndSet`
  (line 808), so the late `onMtuChanged` (line 888) cannot start it again, and
  the link dies in the watchdog.
- **When it happens:** When the phones already have a Bluetooth connection as the
  wallet starts looking, here one held by bitchat on Android. Two checks agree:
  closing bitchat on Android took the rate from 0 of 9 to 10 of 10, and with
  bitchat running the iPhone was listed 3 times out of 3 when its Bluetooth was
  switched off and on while Android was already looking. In both cases the MTU
  answer was never late.
- **Idea:** Allow discovery to run once more from a late `onMtuChanged`, or wait
  for the MTU answer longer; test both with an existing connection.

## NB-02 "Couldn't Connect" although the phone is listed (high)

**Fixed.** Three changes work together: every copy of the service is used (cashubtc/wallet#557), a stopping transport sends its last frames before it closes the links, and Android sends on both links it may have to a phone. The "0 of 3, kept open" row below may be too low: the runner could wait for the wrong name in that mode, which has been corrected.

- **Cases:** P14 with the iPhone paying. Same as cashubtc/wallet#543.
- **Steps:** Android shows a request. On the iPhone open Nearby, tap the Android
  phone. After it worked or failed, close Nearby and try again.
- **Actual:** The list shows the Android phone, then "Couldn't Connect" after
  12 s ("Timed out establishing a secure session"). Rounds that
  reached the review or the emoji check:

  | bitchat | Wallet restarted each time | Wallet kept open |
  |---|---|---|
  | running on both phones | 3 of 10 | 0 of 3 |
  | closed on Android | 8 of 10 | 5 of 10 |

- **Evidence:** It is all or nothing. In every round that ended in "Couldn't
  Connect", Android logged no new link after the iPhone opened Nearby. In every
  round that worked, except one, it logged at least one. Failed rounds tend to
  follow a round that worked.
- **Cause (guess):** Android keeps sending into an old link that the iPhone's
  wallet no longer reads. Both wallet and bitchat publish the same Bluetooth
  service, and each phone takes the first copy it finds:
  `CoreBluetoothMeshTransport.swift:699` (`services?.first`) and
  `AndroidBleMeshTransport.kt:914` (`getService`). cashubtc/wallet#557, open
  now, changes this. It may not be enough: the error also comes with bitchat
  closed on Android (iOS had started the iPhone's bitchat again by itself, so a
  run entirely without bitchat is still missing). Rerun P14 with it.

## NB-03 Request closed during the review: Android says "Payment sent" (medium)

**Fixed.** The payer is told when the receiver closes the request, and stops with "Payment failed" and "They're no longer asking for this payment."

- **Case:** P7 with Android paying.
- **Steps:** Android reaches the review. Close the request on the iPhone. Tap
  Pay on Android.
- **Expected:** "Payment failed", the ecash back with the payer.
- **Actual:** After 16 s "Payment sent / Not confirmed yet." The 33 sats are held
  until the payer finds the receipt in History and uses Manage pending ecash,
  Reclaim (that works). The review does not notice that the receiver has left.
- **Compare:** The iPhone as payer says "Payment Failed" after 0.9 s and keeps its
  ecash, but only with the general text "The payment could not be sent."; the
  text "They're no longer asking for this payment." did not appear in either direction.
- **Cause (guess):** Closing a request only stops the receive session
  (`BitchatPaymentCoordinator.swift`, `deactivateReceive`), the connected payer
  is not told.

## NB-04 Receiver stays on "{name} connected" after the payer left (medium)

**Fixed.** A payer who leaves before paying always says so. A payer who goes silent is released after 15 s.

- **Case:** P13 with Android paying and with the iPhone paying
- **Steps:** Pay a phone that is remembered. On the review tap Back.
- **Expected:** The receiver is back to "Visible nearby as {name}" within 15 s.
- **Actual:** It still says "{name} connected" after 40 s, and another 40 s after
  the payer's app was killed. With the iPhone paying, Android does the same (40 s).
  Opening Nearby and paying again still works.
- **Cause (proven in code):** The payer sends STOPPED only while its phase is
  `Verifying` (`BitchatSendSession.kt:912`). A remembered receiver skips that
  phase, and after a match it is over, so nothing is sent. On the receiver the
  10 s watchdog also covers only the emoji check.

## NB-05 iPhone: the "Choose a mint" sheet of a Cashu Request is missing from the accessibility tree (medium)

**Changed after the runs below, on 29 December 2026:** the mint, unit and name sheets now open at full height. On the iPhone, iOS leaves out a sheet of medium or content height when it is opened from a full-screen cover. An empty SwiftUI page does the same; a large sheet, or one opened from a normal page or from another sheet, is read. The simulator does not show it. `accessibilityAddTraits(.isModal)` and `accessibilityViewIsModal` do not help. Not yet listened to with VoiceOver itself.

- **Case:** E3.
- **Steps:** iPhone, Receive, Ecash, tap the mint row. Read the screen with an
  accessibility client.
- **Actual:** The sheet is on the screen, but the client only gets the elements
  behind it. The amount sheet of the same screen is fine.
- **Not checked:** VoiceOver itself. Do that first.
- **Where:** `CashuRequestMintPickerSheet.swift`.

## NB-06 Android receiver: after one refusal "Allow Bluetooth" opens App info (low)

**Fixed.** Android asks again as long as the system allows it.

- **Case:** S1.
- **Steps:** Android without the Nearby devices permission, open a Cashu Request,
  tap "Nearby is off. Allow Bluetooth", refuse. Tap it again.
- **Expected:** Android asks a second time, as `nearby-pairing.md` says and as the
  payer's sheet does.
- **Actual:** The system's App info opens and the person must find the permission
  there.
- **Cause (proven in code):** `BitchatReceiveUi.kt:181` goes to the settings
  whenever the last answer was no.

## NB-07 "New Request" keeps the old request (check whether it is meant)

**Fixed on both.** New Request makes a new request; editing the amount or mint keeps the same one. Covered by unit tests; on the phones only the screen after the tap was checked.

- **Steps:** Android, open a paid Cashu Request, tap New Request.
- **Expected:** A new request. The iPhone's hint says "Generates a fresh Cashu
  Request and rotates the QR".
- **Actual:** The QR code stays the same and "Total received" keeps the old sum.
- **iPhone:** Same in the code (`CashuRequestDetailView.swift:513`,
  `id: existing.id`), not checked on the phone. Not special to Nearby.

## NB-08 Android keeps 29 sats as "pending" after a receive that failed (low)

**Open.** The entry belongs to the CDK library: a receive that lost its connection is retried at each start, and the retry fails because the payer has taken the ecash back. A payment that arrives right after the app starts waits for that retry, a few seconds with a slow mint.

- **Case:** P9 with the iPhone paying.
- **Steps:** Switch Android's internet off after connecting, pay it 29 sats.
- **Actual:** Both screens are right and the iPhone has its ecash back, but
  Android's wallet database still holds the 29 sats as `PENDING`. They are not
  shown anywhere and not counted in the balance, so no money is lost.

## NB-10 Android receiver does not notice that Bluetooth is back (medium)

**Fixed.** The request and the payer's sheet follow Bluetooth and Location being switched back on.

- **Case:** S3 with the iPhone paying.
- **Steps:** Android shows a Cashu Request. Switch Bluetooth off, then on again
  without leaving the screen (Quick Settings, or `adb shell cmd bluetooth_manager`).
- **Expected:** "Visible nearby as {name}" again within 10 s.
- **Actual:** The off message comes at once, but "Nearby is off. Turn on
  Bluetooth" is still there 60 s after Bluetooth is on. Tapping it opens the system
  settings; coming back from there makes the phone visible.
- **Cause (likely, from the code):** `BitchatReceiveUi.kt` starts receiving on
  `ON_RESUME`; nothing listens for the Bluetooth state turning on.

## NB-09 Wording and look differ (low)

**Fixed** for the wording: "Not enough balance." on both. The other two differences are intended: Android's neutral status button is in `DESIGN.md`, number formats follow the region.

- The iPhone says "Insufficient balance"; Android and `copy-guidance.md` say
  "Not enough balance."
- "Try Again" is the bright main button on the iPhone's "Stopped" and "Payment
  Failed" screens. On Android it is as dark as "Done". Check whether that is meant.
- The iPhone receiver writes 1,023 as "1.023" and the payer as "1,023": each phone
  follows its own region, so this is only listed to save the next tester the time.

## NB-12 Android's Bluetooth stays busy after the wallet is killed during a lookup (rare, open)

- **Case:** Found while preparing D3 with Android paying, once in the second run.
- **What happened:** The runner killed the iPhone's and Android's wallet within the same
  second. The iPhone's services changed, Android's system started to look them up
  again for the wallet, and the wallet was gone before the answer. From then on the
  system queued every new request to that iPhone ("Already has a pending command"),
  so the iPhone was not listed for over a minute, also after Android's wallet was
  started again. It worked again after the iPhone's wallet was restarted.
- **Cause (from Android's log):** The system's Bluetooth service, not the wallet. The
  connection stays up because bitchat holds it too.
- **Idea:** The iPhone kept sending on its own link in the meantime, probably to
  bitchat's copy. If the iPhone noticed Android's new copy, the lookup on Android
  would not be needed.

## Open questions

- Paying an "any mint" request from a mint the receiver has never added is refused
  on purpose. The payer sees "This payment couldn't be reclaimed yet." because taking the ecash
  back failed too, twice so far, with 21 and 22 test sats. The mint used
  (testnut.cashu.space) says it was reset and old ecash is invalid, so this proves
  nothing about the wallet yet. Repeat it with fresh ecash from another test mint.

## Results

"I→A" is the iPhone paying, "A→I" Android paying. First run → second run; one
word means the case was only run once.

| Case | I→A | A→I |
|---|---|---|
| S1 Receiver without permission | FAIL (NB-06) → PASS | not run (iPhone receiver) |
| S2 Payer without permission | not run (iPhone payer) | PASS, first run only |
| S3 Receiver, Bluetooth off and on | FAIL (NB-10) → PASS | PASS → PASS |
| S4 Payer, Bluetooth off and on | PASS, first run only | PASS → PASS, now without a tap |
| D1 Listed within 10 s | PASS → PASS | FAIL (NB-01) → PASS |
| D2, D5, D6 | PASS → PASS | PASS → PASS |
| D3, D7 | PASS → PASS | PASS → one FAIL (NB-12), then PASS |
| D4 Renamed while listed | PASS, first run only | PASS, first run only |
| D8 Listed again after reopening | FAIL, 2 of 3 → PASS, 4 of 4 | FAIL (NB-01) → PASS, 4 of 4 |
| V1 to V5, V7, V8 | PASS → PASS | PASS → PASS |
| V6 Payer app killed during the check | FAIL with bitchat → PASS with bitchat | PASS → PASS |
| V9 Reused name | PASS for the warning, first run only | not run (needs a third key) |
| P1 Payment | PASS → 3 of 4 in time, see below | PASS once connected → 3 of 7 in time, see below |
| P4 Many proofs | PASS → slow, 24 s, else right | PASS → PASS |
| P6 Long review | PASS → PASS | PASS → PASS |
| P2, P3, P5 | PASS, first run only | PASS, first run only |
| P7 Request closed during the review | PASS, general text → PASS with the reason | FAIL (NB-03) → PASS |
| P8 Receiver killed after Pay | PASS → PASS | PASS → PASS |
| P9 Receiver offline | PASS, first run only, see NB-08 | BLOCKED, airplane mode ends the USB driver |
| P10 No accepted mint | BLOCKED, Android has no mint the iPhone lacks | PASS, first run only |
| P11 Balance too small | PASS, first run only | PASS, first run only |
| P12 Any-mint request | PASS → PASS; unknown mint open | FAIL (NB-11) → PASS |
| P13 Payer leaves | FAIL (NB-04) → PASS | FAIL (NB-04) → PASS |
| E1 bitchat running | FAIL → PASS | FAIL → PASS |
| E2 Renamed receiver | PASS, first run only | PASS, first run only |
| E3 Screen reader | NB-05 still open | text read by the runner only |
| E4 Side by side | small differences, NB-09 | same |

P14, how many of ten attempts connected:

| | I→A before | I→A after | A→I before | A→I after |
|---|---|---|---|---|
| bitchat running, wallet restarted | 3 of 10 | 10 of 10 | 0 of 9 | 10 of 10 |
| bitchat running, wallet kept open | 0 of 3 (see NB-02) | 10 of 10 | not run | 10 of 10 |
| bitchat closed on Android, wallet restarted | 8 of 10 | 10 of 10 | 10 of 10 | 10 of 10 |
| bitchat closed on Android, wallet kept open | 5 of 10 | 10 of 10 | 3 of 3 | 10 of 10 |

P1 ran 11 times and P4 twice after the fixes. The money and the final state were
right each time, but 6 of these 13 runs took 16 to 24 s, over the 15 s of the
contract, so the results file counts them as FAIL. In the first run the slowest took
7 s. The time went to the test mint: in three runs that were timed step by step, the
ecash reached the iPhone after 1 to 4 s and the mint needed 6 to 9 s more, and in
Android's log of a slow run each request to it took about 3 s. When the receiver needs
more than 15 s, the payer sees "Payment sent / Not confirmed yet."; that happened twice.

`results-2026-12-28.jsonl` holds the first run and `results-2026-12-28-fixed.jsonl`
the second. Rows marked VOID were mistakes of the runner, with the reason.
