# Copy guidance

Shared product copy contracts for the iOS and Android apps. Each section is
self-contained; platform-native wording may differ where a section allows it,
but equivalent contexts must communicate the same meaning.

## Facts in sentences

Since 2026-12-26 payment screens say their facts in short sentences instead of
listing labels and values (`docs/product/DESIGN.md`, The Said-in-Words Rule).
`DetailWords` holds them on both platforms, word for word the same; add a
sentence there, never at the call site.

| Fact | Said as |
| --- | --- |
| Who got it | "To {name, mint or short address}" |
| Which mint it came from | "From {mint}", with the fee on the end: "From Demo mint, ₿2 network fee" |
| The amount, when it isn't shown large | leads the first line: "₿2,100 to Mia" |
| When | "Paid Dec 25 at 6:04 PM", "Claimed …", "Confirmed …", "Completed …" (a transfer), "Failed …", "Pending since …" |
| A later state | after the date: "Sent Dec 25 at 6:04 PM, claimed" / "…, confirmed" / "…, reclaimed", "Created …, expired" |
| What pressing the button costs | "₿2 network fee, ₿2,102 in total"; "₿23 in total, plus mint fees" when the mint adds its own |
| What a fee takes off | "₿5,001 minus a ₿1 fee" |
| What someone wrote | in quotation marks: “Flat white” |

- A short phrase takes no full stop. A whole sentence does: "The mint is added
  to your wallet and topped up first."
- Lightning and Bitcoin charge a **network fee**; what a mint charges for ecash
  is a **fee**.
- Name a mint the way the wallet knows it, and never change how it is
  capitalised.
- Say a thing once. If the amount, the title or an avatar shows it, no sentence
  repeats it.

## Zero-fee wording by meaning

"Free", "No fee", and "0 sat" are not interchangeable, and since 2026-12-20
nothing is said about a zero fee wherever it would have been one of them. Three
meanings exist; each has exactly one wording class per platform.

### 1. Prospective user charge: "you will be charged nothing"

Context: a fee estimate or preview shown *before* the user commits (send/pay
confirmation, scanned-request review, receive-token review). The line above the
button tells the user what they will be charged.

Wording (2026-12-20): once the fee is known to be zero, **leave it out**,
as receipts do. A line that says the user pays nothing is noise on a screen
that is about the money they move. While the fee is still being worked out the
line says so, "Checking the fee…", with a small spinner: an unknown fee must
never read as no fee, since Pay may be pressed before the estimate lands. When
the estimate says zero the line closes in place (animated); a fee above zero
takes its place, and one that couldn't be found says "Fee unavailable". Never "0 sat", "Free" or
"No fee".

- iOS: `ReceiveTokenDetailView` review, the Cashu Request pay confirm and
  status screen in `SendView` and `ScannerWrapperView`, and the Lightning pay
  confirm.
- Android: `ReceiveTokenReview`, `CashuRequestFeeEstimate` (nothing for
  `NoFee`), and `SendPaymentDetails`.
- Both: a nil or null `DetailFee` means a fee known to be zero.

### 2. Accounting value — the fee actually paid was zero

Context: a settled receipt, success screen, or history detail describing what
happened. The fee records a fact about the completed transaction.

Wording: when the recorded fee is greater than zero, say the recorded amount
at the end of the mint's line ("From Demo mint, ₿2 network fee"). When the recorded fee is zero,
**say nothing about it** — a receipt records what happened, and a
zero fee is noise. Never "0 sat", "Free", or "No fee" on a receipt. The Details
page is the exception: it lists every recorded value for support, zero included.

- iOS: `TransactionDetailView` (only when `fee > 0`), `SendView`
  generated-token and claimed faces (only when `tokenFee > 0`),
  `ReceiveTokenDetailView` success.
- Android: `TransactionDetailScreen`, `SendEcashScreen`, and
  `ReceiveTokenReview`'s claimed receipt (only when `claimed.fee > 0`).

### 3. Numeric reserve / upper bound — an estimate, not a zero-fee statement

Context: a Lightning quote's reserve, said as "Up to ₿2 network fee". "Up to"
carries the estimate meaning, so it is said even when the reserve is zero. This class
is not a zero-fee statement and does not use the classes above.

## Success language by context

The words shown when money moves depend on the surface, not on the payment rail.
Three contexts, three meanings:

### 1. Terminal success screen (celebratory)

The full-screen end state of an in-flight receive flow — Lightning receive
(one-shot invoice, reusable offer, or on-chain deposit), ecash token claim,
Cashu Request payment, and NFC receive (Android-only surface).

- **Meaning:** a celebration that funds just landed in the wallet. The user was
  waiting for this exact payment and watched the flow complete.
- **Contract:** iOS says **"Payment Received"** and Android **"Payment
  received"**, each platform's title casing. The green check is the
  celebration; the title has no exclamation mark (2026-12-19), like every
  other status title ("Payment Sent", "Payment Failed"). The rail is
  irrelevant — the amount and the line under it ("To Demo mint") already carry the specifics.
- **Reference:** iOS `PaymentStatusView` call sites in `ReceiveLightningView`,
  `ReceiveTokenDetailView`, and `CashuRequestDetailView` all pass
  `successTitle: "Payment Received"`; Android `PaymentStatusScreen` terminals in
  `ReceiveLightningScreen`, `ReceiveTokenReview`, `CashuRequestDetailScreen`,
  and `NfcReceiveUi` use the same title.
- **Not a transfer.** Moving ecash between two of the user's own mints ends on
  the same status screen but is not a payment received: nothing new landed in
  the wallet. Its terminal says "Transfer Complete" on iOS and "Transfer
  complete" on Android (each platform's send-terminal casing), "Transfer
  Processing" / "Transfer processing" while a leg is still settling, and
  "Transfer Failed" / "Transfer failed" otherwise. The received celebration
  never plays for a transfer, including when a later sweep finishes it.
  While it runs, the line under "Transferring…" names where the ecash is:
  "Leaving {source}", then "Arriving at {destination}". A settling terminal
  says which leg is outstanding in the same words, never "payment":
  "{destination} is still issuing your ecash. It will arrive automatically."
  or "Still leaving {source}. Your funds are safe."
- **Transfer entry and review.** Each mint's balance is a bare number under
  its name, with no "available" or "Balance" (screen readers hear "2 sat
  available" and "Balance 1 sat"). "Max" sits at the end of the source's
  balance line, as on Send, and fills the largest amount the mint can transfer
  after fees. The visible word is part of its accessible name, so Voice
  Control and Voice Access can say "Max" (or "Using Max"): VoiceOver reads
  "Transfer maximum" with "Max" as an input label, and TalkBack reads "Max"
  with "transfer maximum" as the action. Once used it reads
  "Using Max" until the amount changes; that is the whole explanation of an
  amount that came out under the balance, so no note says it. A problem with
  a mint is said on that mint's line in the route, after its balance and in
  a caution's words (the label's ink in light mode, orange in dark; never
  red), never under the amount: "2 sat · too little to cover the fee"
  (the maximum came out at nothing after fees; Max then goes), "2 sat · can't
  send over Lightning", "1 sat · can't receive over Lightning".
  The note under the amount is for the amount only. It takes the conversion
  line, so it is written to fit one line, with no glyph: red words for an
  error, a caution's words for a caution. A
  wallet error shows its {what broke} sentence alone ("Couldn't reach the
  mint."), since tapping Max again is the retry, and screen readers hear the
  whole message. Over the balance it says "Insufficient balance", as Send
  does. Typing a source's whole balance says "Not enough left for the fee.
  Use Max." before any quote is asked for: the fee is paid from the source on
  top of the amount, so the whole balance cannot arrive, and Max is the one
  control that fixes it. When the quotes lapse on the review screen and are
  replaced, the review says "The fee was updated. Check it and transfer
  again." The commit names the amount that arrives: "Transfer 21 sat".

### 2. History row / transaction detail title (factual record)

The permanent ledger entry after settlement, seen long after the moment of
receipt.

- **Meaning:** a neutral, factual record of what happened — kind first, verb
  second, no exclamation. This is bookkeeping, not celebration.
- **Contract:** kind-first titles identical on both platforms — "Ecash
  received", "Lightning received", "Bitcoin received" (and the outgoing
  counterparts). Single source of truth per platform (iOS
  `WalletTransaction.displayTitle`, Android `TransactionDisplay.title`) so a
  row and the detail it opens read identically.
- **Transfers:** moving ecash between two of the user's own mints is titled
  **"Transfer to {destination}"** — kind first, then where the ecash went, and
  no verb: nothing was received and nothing was sent. Naming the destination is
  what lets a list of transfers be told apart; a destination the wallet no
  longer holds is named by its host. The detail says "To {mint}" and "From
  {mint}". While the destination has yet to issue the ecash it says
  "Arriving at {mint} since …"; while the payment is still settling, "Payment in
  progress since …".

### 3. Transient live confirmation (brief signal)

Short-lived inline feedback while a flow is still on screen or a receipt
arrives passively: the paid badge under a QR, a scanner toast, the NFC
indicator line, a home balance delta, a "N payments received" counter.

- **Meaning:** "a payment just arrived" — enough to confirm the event at a
  glance; the terminal screen or History row is the durable record.
- **Contract:** must name the receipt (e.g. "Payment received", "Received
  21 sat", "Payment received — paying request…"). Celebration vs. neutral tone,
  capitalization, and punctuation are platform-native and may vary by surface.

## Empty states that are the only way forward

When a screen's list starts empty and the action that fills it is a button the
user has to find, the empty-state line is not a description — it is the
navigation. Restore's "Add your mints" step is the case that set this contract.

The step used to look up the user's published mint list automatically on
arrival. That read as the wallet contradicting itself: the subhead says the seed
phrase doesn't record which mints you used, and then a dozen of the user's mints
appeared from nowhere. In a wallet whose whole promise is that nothing leaves
the device unasked, an unexplained list of your own mints is the worst possible
thing to show. The lookup is now user-triggered, which puts the entire burden of
getting people through the step onto copy.

Three states, and each has a distinct job:

1. **Landing** (nothing searched yet) — the state everyone arrives in. Names the
   button literally and capitalized exactly as it appears, plus the manual
   escape hatch: "Tap Find my mints to look for a backup of your mint list, or
   add them above."
2. **Working** — says the wallet is looking, in the user's terms rather than the
   transport's: "Checking for a backup of your mint list…"
3. **Came back empty** — says so and names the way out: "No backup found. Add
   the mints you used before, then restore."

Rules this generalizes to:

- **Name the control, don't describe the situation.** "Add the mints you used
  before" was true and useless; it never mentioned the button that does it.
- **Quote the label verbatim.** Voice Control matches spoken words against a
  control's accessibility label, so the label must equal the visible text and
  the empty state must quote it exactly. Overriding a button's
  `accessibilityLabel` with a longer explanation breaks this; put the
  explanation in the hint instead.
- **Don't say the same thing twice.** A notice and an empty-state line can both
  fire on "nothing found". Gate the notice on the list being non-empty, so
  whichever surface is actually on screen carries the message alone.
- **Reset "already searched" on retreat.** Backing out and returning must land
  on the landing line, not on "No backup found" — otherwise the user comes back
  to a dead screen with no pointer.

Both platforms hold these strings in one place (`RestoreMints*` constants in
`RestoreWalletFlow.kt`; `emptyMintListNotice` in `OnboardingView.swift`).

## Seed entry, word by word

`restoreInput` (and its Settings twin) asks for one word at a time, so a single
line under the card carries three different jobs. Only one can ever be on
screen, and the precedence is fixed: **host notice → per-word rejection →
completion.** While entering, the line is empty — the keyboard's Next key (and
the space bar) already teaches the commit, so a standing instruction would be
furniture. The line only speaks when it has news.

| State | String |
| --- | --- |
| Subhead | "Enter your 12 words, one at a time." |
| Entering | *(nothing)* |
| All twelve in | "All 12 words verified." |
| Word refused | "Not a seed word. Check the spelling." |
| Checksum failed | "That's not a valid seed phrase." / "One of the words is probably mistyped. Tap any word below to fix it." |
| Pasted fewer than 12 | "Pasted N words. Enter the rest." |
| Pasted 12, one bad | "Pasted 12 words, but word N isn't in the list." |
| Clipboard unusable | "Nothing in the clipboard looked like a seed phrase." |

Rules this generalizes to:

- **Tell them what to do, not what the field is.** The checksum recovery line
  is "Tap any word below to fix it", not "Seed word 3 of 12" — the ordinal is
  already on the card and the rail already shows the position. Copy earns its
  place by saying something the layout cannot; the old "Press space after each
  word" helper was cut on exactly this rule once the keyboard's Next key made
  it redundant.
- **An error that can't be localised must still point somewhere.** A BIP-39
  checksum failure proves one of the twelve is wrong but never which. "That
  seed phrase doesn't look right" (the old string) left the user with no move.
  The replacement names the recovery — "Tap any word below to fix it" — and the
  UI puts all twelve within reach to make that true.
- **Say what landed, then what's left.** Paste outcomes report the count that
  went in *and* the next action, because a partial paste looks identical to a
  successful one until you count.
- **Distinguish "not a word" from "wrong phrase".** The first is per-word,
  instant, and cheap to fix; the second is about the whole phrase and needs a
  different surface. Sharing one error string for both would tell the user the
  wrong thing half the time.

Both platforms hold these strings in one place (`SeedEntryCopy` in
`SeedWordEntry.kt` and `SeedWordEntry.swift`).

## Cashu Request screen

Under the QR the request screen says how a payer can reach the phone, then
offers what the request asks for as chips, then says the few things worth
knowing (Facts in sentences, above). A chip shows the value itself; one with
nothing set says what tapping it does, never "None" or a dash. Phrases end
without a full stop, like Send's method rows.

| Where | String |
| --- | --- |
| Tap line (Android) | one of: "Ask the sender to hold their phone near yours" (ready); "Add an amount to receive by tap" (opens the amount editor); "Turn on NFC to receive by tap" (opens NFC settings); "Choose a default mint to receive by tap". The words that say what to do come first and are underlined. No line on a phone that can't receive by tap |
| Chips | "{amount}" or "Set an amount"; "{mint name}" or "Choose a mint"; "{unit}", only when the mint has several; then "Details". Screen readers hear the fact's name first: "Amount, 2,100 sats" |
| Lines | "Paid in {unit}", only when it isn't sats and can't be changed; the description, in quotation marks; "{amount} received", only once something arrived |

The request's date is not on this screen; it lives in the Details sheet.

## Nearby (pay a phone close by)

Nearby pays a Cashu Request on a phone a few metres away, over Bluetooth. The
feature is "Nearby" everywhere a person reads it; the mesh underneath
(Bitchat) and its cryptography (Noise, keys, hops) are never named. Each line
must say something the layout cannot: the receiver's name, amount and trust
are already on their row, so no caption repeats them.

| Where | String |
| --- | --- |
| Send method row | "Nearby" / "Pay a phone close by" (TalkBack: "Nearby. Pay a phone close by") |
| Sheet title | "Nearby" |
| List, nobody there | "Ask them to open a Cashu Request." |
| Radar (TalkBack only) | "Looking for people nearby" / "1 person nearby" / "N people nearby" |
| Row trust, remembered | "Remembered" under the name, in the memo's grey; a memo goes on the line below it. A new phone shows nothing on its row |
| Row trust, impersonation | caution glyph + "Not the {saved name} you saved" |
| Row being connected | spinner in the amount slot (TalkBack: "Connecting", tap to cancel) |
| Discover header | "You appear as" / "{your name}" / "Edit" |
| Open request (row and card) | "Any amount", in grey, where the amount goes |
| One phone | "{name}"; "New", "Remembered" or the caution line under it; the amount; the memo; "Pay {name}" (in progress while connecting) |
| Emoji check, payer | "Check the emojis"; the four labels under the emojis; "{name} should show the same four."; "They match" / "They don't match"; then "Matched", with the buttons and the line faded out |
| Emoji check, impersonation | "Not the {saved name} you saved" above the emojis |
| Emoji check, receiver | "Check the emojis"; "{sender name} wants to pay you. They should see the same four." ("Someone" with no name); "They don't match"; then "Matched" |
| Emoji check (TalkBack) | the four labels in code order, comma-separated: "Tennis, Pineapple, Snowman, Beer" |
| Permission | "Pay people nearby" / "Use Bluetooth to find people next to you who are asking to be paid." / button "Allow Bluetooth". The title says what Nearby does; only the button asks |
| Permission refused | "Bluetooth is off for Cashu" / "Turn on Bluetooth for Cashu in Settings to find people nearby." / button "Open Settings" |
| Bluetooth off | "Bluetooth is off" / "Turn it on to find people nearby." |
| Location off (Android 11 and older) | "Location is off" / "This phone needs it on to find people nearby." |
| No Bluetooth LE | "Nearby isn't available" / "This phone can't use Bluetooth LE." |
| Review, can't pay | "Can't pay this request" / the sat-only line; "No accepted mint" / "They only accept mints you haven't added."; "Not enough balance." / "This mint holds {balance}." |
| Pay button | "Pay {amount}" |
| Status | "Processing…"; "Payment sent"; "Payment sent" + "Not confirmed yet." (pending clock); "Couldn't connect" (caution); "Payment failed" + Try Again / Done |
| Status, check stopped | "Stopped" + "Nothing was sent." (this phone said no) or "They said the emojis didn't match. Nothing was sent." + Try Again / Done |
| Status, receiver declined | "Payment failed" + one of: "They're no longer asking for this payment." / "They're receiving another payment. Try again in a moment." / "Their wallet couldn't read the payment." / "The payment didn't match their request." / "Their wallet couldn't claim the payment." / "They couldn't accept the payment." |
| Receiver radar line (Cashu Request) | "Visible nearby as {your name}", the name in primary semibold |
| Receiver radar line, payer connected | "{sender name} connected", or "Sender connected" with no name, takes the line's place while connected or paying, and is announced |
| Receiver name | the radar line itself, with a pencil after the name, opens the name sheet, "Nearby name"; the name can't be edited while a payer is connected |
| Receiver radar, setup | "Nearby is off." then the fix, underlined: "Allow Bluetooth", "Turn on Bluetooth", "Turn on Location" (older Android), or "Open Settings" once permission was refused (iOS). The state comes first because a value reading "Allow Bluetooth" looked like a permission already granted. VoiceOver and TalkBack hint: "Allow Bluetooth for Nearby" / "Turn on Bluetooth for Nearby" |
| Receiver overlay | the NFC overlay's titles ("Payment Received!" …), no transport line |
| Settings | "Nearby payments"; "Your name"; "Remembered receivers" / "People you remember when paying appear here."; "Details" › "Key"; receiver page "Name", "Their name", "Key", "Forget Receiver" |

Rules this generalizes to:

- **Name the feature by what it does for the person,** not by the protocol
  that carries it.
- **Check once, then trust.** The emoji check appears only for a receiver
  this phone has not remembered (always for one borrowing a saved name), and
  "They match" is what remembers it. Asking again for a remembered receiver
  would teach people to tap through it. Compare pictures, not digits: four
  emojis with their names read aloud across a counter, where six digits did
  not.
- **Trust is a glyph and, when it warns, words** — never a colour alone.
- **Reuse the payment words.** Nearby's review and status say exactly what
  Send's do; a person paying should not learn a second vocabulary.
- **Peers send codes, never words.** A receiver's reply says why it declined
  with a reason code; the sender's phone picks its own sentence. Text from
  another device never reaches the screen.

Android holds these strings in `BitchatCopy` (`ui/bitchat/BitchatCopy.kt`), and iOS holds them in `NearbyCopy` (`Views/Bitchat/NearbyCopy.swift`).

