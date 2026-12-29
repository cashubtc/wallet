# Nearby device suite: Android and iOS

What two real phones, one Android and one iPhone, must do when they pay each
other with Nearby. The behaviour comes from `docs/product/nearby-pairing.md` and
the Nearby table in `docs/product/copy-guidance.md`. This file turns both into
cases that can be run, and rerun after a fix, with the same pass rule.

## Rules for every run

1. **Setup.** One Android phone and one iPhone on USB, unlocked, side by side,
   Bluetooth and internet on. Both run a debug build of the same commit,
   installed over the existing app. Never uninstall and never clear app data.
2. **Money.** Pay only from test mints. Main mint "M1":
   `https://mutiny.cashudevkit.org` (mutinynet, no fees). Second mint "M2":
   `https://testnut.cashu.space` (fake payments). Before each payment the runner
   reads the mint on the review screen and stops unless it is a test mint.
3. **Direction.** "A→I" means Android pays iPhone, "I→A" the reverse. A case
   marked "both" is two results, never one.
4. **Evidence.** Every case stores the text on both screens over time, a
   screenshot of each phone at the end, and the balances before and after.
5. **Verdicts.** PASS: every expectation held. FAIL: one did not. BLOCKED: the
   case could not be run, with the reason. A retry never turns a FAIL into a
   PASS; run counts are written down.
6. **Money rule (M).** After every case, once both wallets have settled:
   payer balance change + receiver balance change + mint fees = 0, or the
   missing amount is a pending send that the payer can take back. Anything else
   is a FAIL of the case, whatever the screens say.

Time limits, from the code: a request is announced every 3.5 s and forgotten
after 25 s of silence; connecting gives up after 12 s; a receipt is awaited for
15 s; an emoji check without a payer ends after 10 s; a payer may take 120 s to
review.

## Cases

### S. Setup and Bluetooth states

| ID | Steps | Expected |
|---|---|---|
| S1 | Android receiver without the Bluetooth permission. Refuse once, tap again, allow | "Nearby is off. Allow Bluetooth"; the QR stays; Android asks a second time after one refusal; after allowing, "Visible nearby as {name}" within 5 s without leaving the screen |
| S2 | Android payer without the permission, opens Nearby | "Pay people nearby", "Allow Bluetooth"; after one refusal the button still asks and "Open Settings" is offered |
| S3 | Bluetooth off, then on again, with the Cashu Request open (each phone) | "Nearby is off. Turn on Bluetooth"; back to "Visible nearby as {name}" within 10 s of turning it on, without leaving the screen; the other phone can find it again |
| S4 | Bluetooth off, then on again, with the payer's Nearby sheet open (each phone) | "Bluetooth is off", "Open Settings", "Check Again"; after Check Again (or by itself) it looks for people within 10 s |

### D. Finding each other

| ID | Steps | Expected |
|---|---|---|
| D1 | Receiver opens a request with an amount; payer opens Nearby (both) | Listed within 10 s with the receiver's name, "New" or "Remembered", and the exact amount |
| D2 | As D1 without an amount (both) | "Any amount" |
| D3 | Receiver changes the amount while listed (both) | Payer shows the new amount within 10 s and one entry only |
| D4 | Receiver that is not remembered changes its Nearby name while listed (both) | Payer shows the new name within 10 s and one entry only. (A remembered receiver keeps its saved label.) |
| D5 | Receiver closes the request (both) | Gone from the payer within 5 s, "Ask them to open a Cashu Request." |
| D6 | Receiver app is killed (both) | Gone within 30 s |
| D7 | Receiver goes to the home screen and comes back (both) | Gone within 30 s, listed again within 10 s of coming back |
| D8 | Payer closes and opens Nearby again while the request stays open (both) | Listed again within 10 s |

### V. The emoji check

| ID | Steps | Expected |
|---|---|---|
| V1 | First payment to a new phone (both) | Both phones show the same four emojis in the same order, with the copy from the table; "They match" shows "Matched" on the receiver and moves the payer on; the receiver is remembered |
| V2 | Payer taps "They don't match" (both) | Payer: "Stopped", "Nothing was sent."; receiver is back to "Visible nearby as" within 5 s; not remembered |
| V3 | Receiver taps "They don't match" (both) | Payer: "Stopped", "They said the emojis didn't match. Nothing was sent."; receiver back to visible; not remembered |
| V4 | Try Again after V2 or V3 (both) | Connects again and shows four different emojis, the same on both phones |
| V5 | Payer leaves the check with Back (both) | Receiver back to visible within 5 s; nothing remembered |
| V6 | Payer app is killed during the check (both) | Receiver back to visible within 15 s and payable again |
| V7 | Pay a remembered phone (both) | "Remembered" in the list; no emojis on either phone |
| V8 | Forget the receiver in Settings, pay again (both) | The check comes back |
| V9 | A different key uses a saved name (both) | "Not the {name} you saved" in the list and above the emojis; after "They match" the old entry is gone and the warning does not return |

### P. Paying

| ID | Steps | Expected |
|---|---|---|
| P1 | Pay a request with an amount (both) | Payer: "Payment sent". Receiver: "Payment Received!" with the amount. Both within 15 s of Pay. Rule M; both histories show the payment; the request counts it |
| P2 | Pay a request without an amount (both) | Keypad, review, then as P1 with the typed amount |
| P3 | Pay the same phone twice in a row, new request each time (both) | Both succeed |
| P4 | A payment made of many proofs (1,023 sat or more) (both) | As P1 |
| P5 | Payer waits 40 s on the review before Pay (both) | As P1 |
| P6 | Payer waits 150 s on the review before Pay (both) | As P1 |
| P7 | Receiver closes the request while the payer reviews (both) | "Payment failed" with a reason; rule M: the ecash is back with the payer |
| P8 | Receiver app is killed right after Pay (both) | "Payment sent" + "Not confirmed yet.", or "Payment failed"; rule M; never "Payment sent" as if confirmed |
| P9 | Receiver has no internet when the ecash arrives (both) | Receiver says it could not be received; payer: "Payment failed" + "Their wallet couldn't claim the payment."; rule M |
| P10 | Payer holds only mints the receiver does not accept (both) | "No accepted mint", "They only accept mints you haven't added." |
| P11 | Payer's balance is too small (both) | "Not enough balance.", "This mint holds {balance}."; Pay cannot be used |
| P12 | Request open to any mint, payer pays from a mint the receiver knows but did not choose (both) | Received at that mint or moved to the receiver's default mint; rule M |
| P13 | Payer cancels while connecting (both) | Back to the list at once; the receiver is visible again within 15 s |
| P14 | Connect to the receiver ten times in a row (both) | 10 of 10 reach the review or the emoji check; median and worst time are recorded (issue 543) |

### E. Around the feature

| ID | Steps | Expected |
|---|---|---|
| E1 | bitchat runs in the background on the receiver (both) | D1 and P1 still pass |
| E2 | Rename a remembered receiver in Settings (both) | The list shows the saved label |
| E3 | Screen reader text on the list, the check and the result (both) | The four emoji labels in code order; every button has a name |
| E4 | The same screens side by side | Same facts, same words, or a difference the docs allow |

## Rerun

See `README.md`. A fix is verified when the cases listed with its issue in
`ISSUES.md` pass and the whole suite shows no new FAIL.
