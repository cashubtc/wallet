# Savings and Spending: the on-chain wallet (BDK) next to ecash

Status: in development (2026-12-10; review and choice sheets redesigned
2026-12-12, §9). Applies to iOS and Android equally.

## 1. Product contract

**One wallet, two sources.** There is one balance, one history, one Send and
one Receive. Money sits in one of two places, named for what they are for:

| Name (user-facing) | What it is | Internal |
|---|---|---|
| **Spending** | ecash at your mints (Cashu, CDK) | ecash rail, `privacy = private` |
| **Savings** | your own on-chain Bitcoin (BDK, self-custodial) | on-chain rail, `privacy = standard` |

User-facing text never says "private", "non-private", "rail", "ecash rail" or
"on-chain rail". The tradeoff is stated plainly where a source is chosen:
Spending payments go through your mint; Savings payments are public on the
Bitcoin network. Internal type names (`PaymentPrivacy`, `privacy`) stay.

**The wallet picks, the user can override.** When a payment can come from (or
go to) either place, the router picks the source (§7: the user's remembered
preference, balances, cost; Spending is never switched to Savings
automatically). The review does not ask a question. It names the choice in one
quiet row, and tapping that row opens the source list.

- **Route row.** Send → Review: label "From", value "Spending · <mint name>" or
  "Savings", trailing chevron. Receive (Bitcoin address), under the QR: label
  "To", same values. It is the first row under the hero (Send) or the QR
  (Receive), in the same row component as the other detail rows. Accessibility:
  label "Pay from, Spending, <mint name>" / "Receive to, Savings"; hint "Shows
  where this payment can come from" / "Shows where this payment can go".
- **Source list.** Tapping the row opens the choice sheet (§9), titled "Pay
  from" (Send) or "Receive to" (Receive). One row per source: each of your
  mints that can pay on-chain ("Spending · <mint name>"), then "Savings". Each
  row is a title over one supporting line:
  - Title: "Spending · Testnut" / "Savings".
  - Supporting text (Send): what it can spend and, when a quote exists, the
    fee in words: "849,719 sat available · fee up to 1,022 sat" (a mint's
    reserve) or "79,438 sat available · fee 281 sat". No quote, no fee: never
    an invented number. (Receive): "Arrives at your mint" / "Your own
    address".
  - Nothing trails the row but the checkmark, so a long mint name keeps the
    title's whole width.
  - The selected row has a checkmark (its slot is always reserved).
  - A source the router marked unaffordable or failed stays in the list,
    disabled, with its reason replacing the supporting text: "Not enough ·
    12,000 sat available", or the failure's first sentence ("Couldn't reach the
    mint.").
  The trade-off is said once, in a footnote under the rows, instead of on
  every row. Send: "Spending pays through your mint. Savings pays from your
  own Bitcoin, and its payments are public on the Bitcoin network." Receive:
  "Spending arrives at your mint. Savings arrives at your own address, which
  is public on the Bitcoin network."
  Picking a row closes the sheet and re-plans with that source for this
  payment only. More sources (Lightning, PayPal) join the list as rows when
  their rail exists; there is no placeholder row.
- **One source only.** With a single candidate source the row still names it,
  without a chevron, and does nothing when tapped.
- **Remembered preference, per direction.** Send and Receive each remember
  their own preference (`sendPrivacyPreference`, `receivePrivacyPreference`,
  default Spending; migrated from the old `privatePaymentsDefault`). A pick in
  the list changes only the current payment and is saved on commit: on Send
  when the payment is submitted, on Receive when the shown address is copied or
  shared or a payment to it arrives. Settings → Savings → Defaults has "Pay
  from" and "Receive to", each Spending or Savings.
- **Not shown** for Lightning invoices and addresses, Cashu tokens and requests,
  any payment while Savings is unavailable, or a non-sat unit: those keep
  today's screens.

**Funds are never hidden.** A network whose on-chain wallet holds money keeps
the rail while the mint's network holds nothing, so adding a mint on another
network (or overriding the network) can't hide a balance. Once that balance is
spent, the mint's network takes over. With on-chain funds and no mint at all,
Send still opens and pays on-chain.

**Availability: on by default (2026-12-30).** Savings is on from the first
launch, with no setup screen and no on-chain mint needed: its BDK wallet opens
on the default network (Bitcoin mainnet in release; debug builds keep their
configurable default) and syncs with the default chain server. A held mint
advertising the NUT-04/05 `onchain` method (`supportedMintMethods.contains(.onchain)`
/ Android equivalent) puts Savings on that mint's network once it is read
(below). The only way off is the "Savings" switch in Settings → Savings
(`savingsEnabled`: never touched = on, `true` = on, `false` = off). Off, the
app is the Cashu-only wallet: no route row, no BDK sync, no network requests to
a chain server; the Settings row stays, so the switch can be turned back on.
Funds are never hidden: while Savings holds a balance it stays on whatever the
switch says, and the switch is not shown. A restored wallet full-scans Savings
once on its first load. Deterministic UI tests start with Savings off (Android
`UiRuntimePolicy.DeterministicTest`, iOS debug UI-test and unit-test hosts) so
they never reach a real chain server; a test opts in by turning the switch on,
forcing a network (`-onchainDebugForceNetwork`), or with
`UITEST_SAVINGS_DEFAULT_ON=1` on iOS.

**Network.** Read from the mint itself, not guessed from its hostname: the
address of an on-chain mint quote (an existing unpaid one is reused, as Receive
already does) tells the network by its prefix, `bc1`/`1`/`3` → bitcoin,
`bcrt1` → regtest, `tb1`/`m`/`n`/`2` → a test network. A test prefix can't
tell signet from testnet, so only there the host decides: "testnet" in the
host → testnet, otherwise signet (mutinynet). The result is checked with BDK's
address validation and cached per mint URL; until it is known that mint does
not set the network (no guessing), and Savings stays on the default network.
Debug builds have a developer override in Settings → Savings → Developer →
Network; release builds have none. A quote created only to learn the network is marked as a probe and
never appears in History or as a pending payment until Receive shows its
address. The detected network is also what the mint calls receive. Each network gets its own BDK database file. Vectors:
`CI/fixtures/payment-routing-vectors.json` → `network`.

**Default chain server (Esplora), per network:**

| Network | Esplora URL |
|---|---|
| bitcoin | `https://mempool.space/api` |
| signet (mutinynet) | `https://mutinynet.com/api` |
| testnet | `https://mempool.space/testnet/api` |
| regtest | none, the user must set one |

Users can switch to their own Esplora or Electrum server in Settings → Savings →
Server. It must be encrypted (`https://` Esplora, `ssl://` Electrum): cleartext
`http://` / `tcp://` is accepted only on regtest and in debug builds, on both
platforms, since the server learns every address of the wallet.

**Same seed.** The BDK wallet uses the existing BIP39 phrase. Descriptors:
BIP84 native segwit, `wpkh(<xprv>/84'/<coin>'/0'/0/*)` external and `.../1/*`
change, coin type 0 on bitcoin and 1 elsewhere. Restoring from the phrase brings
back both wallets (first BDK load does a full scan). Wallet reset deletes the
BDK database files. Secrets never touch disk: BDK persists only public
descriptors and chain data; the mnemonic is read from Keychain/secure storage
when the wallet is loaded and kept only in memory.

## 2. Unified balance and history

- **Home balance** = Cashu sat balance + on-chain `confirmed + trustedPending`
  (own unconfirmed change is spendable). Incoming unconfirmed on-chain value
  (`untrustedPending`) is **not** in the balance; it appears as a pending row,
  matching how a pending on-chain deposit at a mint is shown today.
- **History** merges on-chain rail transactions into the one list, newest first,
  with the existing row component. Titles are the ecash rail's on-chain titles,
  "Bitcoin received" / "Bitcoin sent": one wallet, one vocabulary, so the user
  doesn't have to notice which source ran. The source shows only in the
  detail's **From** (sent) / **To** (received) row: "Spending · <mint>" or
  "Savings". Pending (unconfirmed) rows use the existing pending styling; the
  subtitle says "Pending" until the first confirmation, then the date, the
  same one word a Spending deposit uses. The "N of 3 confirmations" count
  lives in the receipt's Status, not in History.
- **Home balance accessibility**: once Savings exists, the balance's spoken
  value adds the split ("Spending 849,719 sats, Savings 79,438 sats"). No second
  visible balance.
- **Detail screen (Savings)**: amount, From/To, Fee
  (only when > 0, per copy-guidance class 2), Fee rate (sat/vB), Status with
  confirmations, Block height, Transaction ID (copy), "View in block explorer" (existing
  explorer mapping), and for unconfirmed outgoing transactions a **Speed up**
  action (RBF fee bump, see §4).
- Arrival feedback: an incoming on-chain transaction seen during sync triggers
  the same arrival haptic/animation path the ecash rail uses (WalletEvent
  `txUnconfirmed`/`txConfirmed` from `applyUpdateEvents`).

## 3. Architecture (both platforms, same names)

The UI depends on rails through a small protocol; only the BDK adapter imports
BDK. Leaving the on-chain rail out, or adding Lightning or PayPal later, means
registering another rail, not changing screens.

The rails live in `ios/CashuWallet/Core/Rails/` (folders `Cashu/`, `Onchain/`)
and in the Android packages `com.cashu.me.rails`, `rails.cashu` and
`rails.onchain` (`android/app/src/main/java/com/cashu/me/rails/`), each folder
its package. Their screens are in `Views/Bitcoin/` and `ui/bitcoin`, `ui/rails`.
Send's routed payment is held by `SendFlow` (`Views/Send/SendFlow.swift`,
`ui/send/SendFlow.kt`), with the review in `Views/Send/RailReview.swift` and
`ui/rails/RailReview.kt`; Receive's choice of source by `ReceiveRequestFlow`
(`Views/Receive/`, `ui/receive/`). The preferences are declared with the other
settings (`Core/Settings/SettingsStore.swift`, `settings/SettingsStore.kt`), and
the wallet-scoped ones and the on-chain wallet's files are claimed in
`WalletScopedComponents` on both platforms.

```
Core/Rails/ · rails/
  PaymentPrivacy            enum { private, standard }
  PaymentRail               protocol/interface, see below
  PaymentRailRegistry       holds rails; observable aggregated balance + activity; availability
  PaymentRouter             (destination, privacy) -> rail; `privacyChoice(for:)` -> which
                            sources are possible (drives the route row and source list)
  RailModels                RailBalance, RailActivity, RailSendQuote, RailReceiveRequest, FeeTier…
  Cashu/CashuPaymentRail    adapter over the existing WalletManager (balance, availability,
                            canPay); does NOT rewrite the existing ecash flows
  Onchain/
    OnchainWalletService    protocol: BDK-agnostic on-chain wallet API (§4). The rail and UI
                            only see this.
    BdkOnchainWalletService the ONLY files that import BitcoinDevKit / org.bitcoindevkit
    OnchainPaymentRail      PaymentRail over OnchainWalletService
    OnchainRailActivation   pure policy: available? which network? (unit tested)
    OnchainNetwork          network enum + default server + explorer mapping (unit tested)
    OnchainChainServer      esplora(url) | electrum(url)
```

`PaymentRail` (Swift shape; Kotlin mirrors it with suspend funs and StateFlow):

```swift
protocol PaymentRail: AnyObject {
    var id: PaymentRailID { get }          // .cashu, .onchain  (open set: string-backed)
    var privacy: PaymentPrivacy { get }
    var isAvailable: Bool { get }
    var balance: RailBalance { get }       // spendableSat, pendingIncomingSat, pendingOutgoingSat
    var activity: [RailActivity] { get }   // normalized history items
    func canPay(_ destination: PaymentDestination) -> Bool
    func canReceive(_ kind: ReceiveKind) -> Bool
    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult  // §7
    func pay(_ quote: RailQuote) async throws -> RailPaymentResult
    func refresh() async
}
protocol ReceivingRail: PaymentRail {
    func receiveRequest(amountSat: UInt64?) async throws -> RailReceiveRequest
}
```

Rules:
- Views never import BDK and never call `OnchainWalletService` directly for
  sends; they go through `PaymentRouter` / the rail. (Settings screens for coins,
  server, and descriptor export may talk to `OnchainWalletService` through the rail's
  `service` accessor.)
- A guard test fails if any file other than the `Bdk*` adapter imports BDK
  (`import BitcoinDevKit` / `org.bitcoindevkit`).
- `CashuPaymentRail` wraps the existing mint melt code behind `quote`/`pay`
  without changing its behaviour; Send screens reach every rail only through
  `PaymentRouter` (§7), and a guard test keeps rail types out of them.
- Dependency injection: iOS through the existing environment-object setup (the rail
  registry is created next to `WalletManager`); Android through `AppContainer`
  (the BDK gateway is created like `CdkWalletGatewayImpl`). Tests inject a fake
  `OnchainWalletService`.
- All BDK calls run off the main thread (BDK calls block). Serialize wallet access
  (Swift `actor`; Kotlin `Mutex` + `Dispatchers.IO`). Persist after every
  mutation (`wallet.persist(persister)`).

## 4. BDK feature set (OnchainWalletService)

| Capability | BDK API |
|---|---|
| Create/load wallet from the seed | `Mnemonic.fromString`, `DescriptorSecretKey(networkKind:mnemonic:password:)`, `Descriptor.newBip84`, `Wallet(…persister:)` / `Wallet.load(…)`, `Persister.newSqlite(path:)` |
| First sync (restore) | `startFullScan()` + `EsploraClient.fullScan(stopGap: 20, parallelRequests: 4)` |
| Ongoing sync | `startSyncWithRevealedSpks()` + `sync`; `applyUpdateEvents` → events for arrivals; on foreground, pull-to-refresh, every 60 s while a tx is unconfirmed, and right after broadcast |
| Electrum server | `ElectrumClient(url:)` `fullScan` / `sync` behind the same `OnchainChainServer` switch |
| Receive address | `nextUnusedAddress(.external)` (then `persist`), BIP21 `bitcoin:<addr>?amount=<btc>` when an amount is given |
| Balance | `balance()`: confirmed, trustedPending, untrustedPending, immature, total |
| History | `transactions()` + `txDetails(txid)` (sent, received, fee, feeRate, chainPosition); `sentAndReceived` |
| Fee estimates | `EsploraClient.getFeeEstimates()` → tiers Fast (target 1–2 blocks), Normal (6), Slow (144), plus custom sat/vB; Electrum `estimateFee`. Non-finite values are dropped and rates are capped at 10,000 sat/vB. No rate is ever invented: until estimates arrive the fee line says "Checking fee rate…"; if they fail it says so and a custom rate still works |
| Build/preview send | `TxBuilder().addRecipient(script, amount).feeRate(…)` → `finish(wallet)` → `psbt.fee()`, vsize, for the live fee row before signing |
| Send max | `drainWallet().drainTo(script)` |
| Coin control | `listUnspent()`, `addUtxos` + `manuallySelectedOnly`, `lockOutpoint`/`unlockOutpoint` (frozen coins, persisted) |
| Sign + broadcast | Rebuild from exactly the reviewed inputs (`addUtxos` + `manuallySelectedOnly`; refuse if the amount or fee differs), `wallet.sign(psbt)`, `psbt.extractTx()`, reserve the inputs (`applyUnconfirmedTxs` + `persist`) **before** `EsploraClient.broadcast` / `ElectrumClient.transactionBroadcast`, then sync. Only a definite refusal (Esplora 4xx, Electrum protocol error) releases the inputs (`applyEvictedTxs`); "already known" counts as sent; anything else is **possibly sent**: the inputs stay reserved, the txid is remembered, and the same signed transaction is checked by id (`getTx` / `transactionGetRaw`) and broadcast again (on "Check Again", and before every sync), never rebuilt |
| Speed up (RBF) | `BumpFeeTxBuilder(txid:feeRate:).finish(wallet)` → sign → broadcast; offered on unconfirmed outgoing transactions. Every option pays at least the original rate + 1 sat/vB (BIP125 relay increment), rounded up, even when estimates are lower; Normal, Fast and Custom |
| Spendable coins | Confirmed coins and the wallet's own unconfirmed change. Unconfirmed coins paid by others (`untrustedPending`) never fund a payment, Send max included (`unspendable`), and coin control shows them disabled ("Unconfirmed") |
| Validate address | `Address(address:network:)` + `isValidForNetwork` |
| Export watch-only | `publicDescriptor(.external/.internal)` (copy/share) |
| Rescan | drop the database for that network, then full scan with stop gap 20 ("Rescan") or 100 ("Deep rescan", for wallets that skipped many addresses): `sync(fullScan:stopGap:)` / `rescan(stopGap)`, `OnchainStopGap.standard`/`.deep`. Frozen coins are also kept outside the database (wallet-scoped settings) and frozen again in the rebuilt one |

Not in this version (noted follow-ups): compact block filters (Kyoto / `CbfBuilder`)
as a private sync mode, moving funds between rails behind the scenes (a move
the user starts is §10), taproot
(BIP86) receive addresses, cancel-by-RBF.

## 5. UX surfaces

**Send (bc1 address or BIP21 URI, on-chain rail available, unit sat):**
1. Existing parsing and amount entry. A BIP21 `amount` pre-fills the keypad and
   stays editable (paste, typing, scan).
2. **Review** is four quiet rows under the hero (§8): **From** (the route
   row, §1), **Arrives**, **Network fee**, **Total**. Spending runs today's
   mint on-chain melt unchanged. What most people never change is one tap
   deeper, in the **Speed** sheet the Arrives row opens (§9):
   - **Speeds**: Fast, Normal, Slow, fastest first, each with "Arrives in ~10
     min" (~1 hr, ~1 day) and what it costs from real numbers only: the
     wallet's rate ("12 sat/vB") for Savings, the mint's reserve ("Fee up to
     1,554 sat") for Spending. A speed the mint doesn't offer isn't listed; when it has
     several options at one speed, the cheapest is the one shown and quoted.
     Picking one closes the sheet and re-prices the review.
   - **Custom** (Savings): a whole-number sat/vB entry, replacing the Speed sheet.
   - **Coins** (Savings): "Automatic" / "N coins", opening coin control (list
     UTXOs with amount, confirmations and address, multi-select; frozen coins
     shown disabled).
   - Footnote: "A higher fee confirms sooner." (Savings) / "Your mint sets
     these fees." (Spending).
   - **Total** on the review is amount + fee.
   - "Send max" on the amount step drains the wallet on this rail.
   - Insufficient funds on the selected rail: the Send button is disabled and
     the note line says "Not enough in Savings. N sat available"; the route row
     stays usable so the user can pick Spending.
3. **Send** signs, broadcasts, and shows the §8 status screen ("Bitcoin
   sent") plus "View in block explorer"; its amount and fee are the
   broadcast transaction's. The rail is fixed when Send is tapped. A broadcast
   with no definite answer is not a failure: the status face is the pending
   clock titled "Checking Payment" with "Check Again" and Done, never Try
   Again.

**Receive:** the existing "On-chain address" option in the method picker is
also offered whenever Savings is available. The route row under the QR ("To
Spending · <mint>" / "To Savings") opens the "Receive to" list; Spending shows
the mint deposit address (existing flow, unchanged), Savings the wallet's own
next unused address (BIP21 with amount if one was entered). Copy
and Share act on whatever is shown. Incoming payments to the own address show as
pending rows and then confirm.

**Settings → Savings** (2026-12-30). Under Settings → Payments, a plain row
like its neighbours: icon, "Savings", chevron; always listed. The screen,
titled "Savings", is the same on both platforms and has no section footers and
no explanatory sentences; every row says what it is:
1. First group, no header: the "Savings" switch, as on the system's own
   Bluetooth and Wi-Fi pages. It shows only when it can be changed: hidden
   while Savings holds funds (instead of a disabled switch with an
   explanation) and in DEBUG launches that force a network. When on, under
   it: "Balance" (follows the ₿/sat setting), "Incoming" only when above
   zero, and "Last updated" ("Just now", "2 min ago", "3 hr ago", "Updating…",
   "Not yet"). A failed sync reads "Couldn't update" and the row retries on
   tap; pull to refresh also updates.
2. "Move": "Move to Spending" and "Move to Savings" (icon, title, chevron),
   which open the Move flow (§10). A row is listed only when Savings is on
   and at least one mint can take part (on-chain minting for → Spending,
   on-chain melting for → Savings, on Savings' network when the mint's is
   known); the group is hidden when neither row is. A row whose source holds
   nothing (Savings' spendable balance; the ecash at those mints) is shown
   disabled. No footer.
3. "Defaults": "Pay from" and "Receive to", each a settings row (icon, title,
   the current source on the right) opening a native picker with Spending and
   Savings: iOS a `Menu` holding a `Picker`; Android a `NavRow` opening a
   `CashuModalBottomSheet`.
4. "Wallet": "Server" (its host on the right) and "Coins".
5. "Backup": "Public descriptor" and "Rescan".

Sub-screens:
- **Server:** the server in use, an address field, "Save", "Test connection"
  ("Connected · block 850,000" or a short error), and "Use default" once a
  server of your own is saved. Validation errors are short inline errors
  ("That server address isn't valid.").
- **Coins:** one row per coin (amount; confirmations and address) with a lock
  toggle, "Freeze" / "Frozen" (iOS a button-style `Toggle`, Android a
  `FilterChip`; accessibility label "Freeze coin of N sats"). Empty: "No coins
  yet".
- **Public descriptor:** "Receive" and "Change" blocks, Copy and Share.
- **Rescan:** the shared confirmation sheet, "Rescan wallet?" / "Checks the
  blockchain again for this wallet's payments.", with "Rescan" (stop gap 20),
  "Deep rescan" (stop gap 100) and Cancel.
- **Debug builds only (Developer):** one Network picker row (Automatic uses
  the configured default, Bitcoin mainnet unless overridden via Gradle
  `-PonchainNetwork=signet` or Xcode launch/env `-onchainDefaultNetwork signet`
  / `-onchainDebugForceNetwork signet`), no footer, so developers can test on
  Signet (mutinynet) without exposing network selection to release users.
  Release builds show nothing developer-ish.

## 6. Testing

- Unit tests: activation policy, network/server mapping, router decisions
  (route row and source list states per destination type), fee tier mapping, BIP21 building,
  balance aggregation, history merge ordering, privacy default persistence, the
  BDK import guard.
- BDK-backed tests (in-memory persister, no network): the BIP84 test vector
  (mnemonic "abandon abandon … about", first receive address on bitcoin
  `bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu`, first change address
  `bc1q8c6fshw2dlwun7ekn9qwf37cu2rn755upcp6el`); descriptor export contains no
  private key material.
- Manual end-to-end on mutinynet (signet): receive to the own address, send,
  speed up, coin freeze, descriptor export, Spending and Savings on the same bc1 address
  against a local `cdk-mintd` with `onchain_backend = "bdk"` on signet.

## 7. Routing contract

The router, not the screen, decides how a payment is made, and the screen only
shows and runs a **quote**. Both platforms implement the same rules and pass the
same vectors (`CI/fixtures/payment-routing-vectors.json` → `routing`).

**Interface.** Every rail (ecash included) implements:

- `canPay(destination) -> Bool`: capability only (method, unit, network).
- `quote(request) async -> RailQuoteResult` with `request = (destination,
  amountSat | sendMax)`: `.quoted(RailQuote)`, `.unaffordable(availableSat,
  neededSat)` or `.failed(message)`. A `RailQuote` carries `railID`, `privacy`,
  `amountSat`, `feeSat`, whether the fee is exact or an upper bound ("Up to"),
  `totalSat`, and an opaque rail payload (the mint's melt quote; the on-chain
  wallet's pinned inputs and fee rate).
- `pay(quote) async throws -> RailPaymentResult`: settled, pending (with the
  existing mint "processing" / on-chain "possibly sent" states) or failed.

The ecash rail wraps today's mint melt code without changing its behaviour.
(`SendingRail` from the first version is gone: every rail sends through
`quote`/`pay`.)
Send screens never branch on a rail type and never call a rail directly: they
ask `PaymentRouter.plan(...)`, render the selected quote (with rail-specific
detail rows supplied by the rail's own view, such as the on-chain fee picker or
the mint selector), and call `router.pay(plan.selected)`. A guard test fails if a
Send screen file references the on-chain rail or BDK types directly.

**Plan.** `plan(destination, amount, preference) -> RoutePlan`:

1. Candidates are the available rails whose `canPay` is true. None → the
   destination can't be paid (today's "no mint supports this" states).
2. All candidates are evaluated concurrently. **A rail that would reveal the
   destination to a third party (the mint) is evaluated locally until it is
   selected**: affordability comes from its spendable balance (amount ≤
   spendable → treated as quoted with an unknown fee, else unaffordable), and
   only the selected rail fetches a real quote. Picking it in the source list
   fetches its quote then. The on-chain rail may always quote: its chain server never sees the
   destination.
3. One candidate → it is selected; the route row names it without a chevron.
4. Two or more → the source list offers them. Candidates are ordered by
   preference (preferred privacy first), then by total cost. The selected quote
   is the first affordable one, **except that Spending is never switched to
   Savings automatically**: when Spending (`private`) is preferred and no
   Spending source can afford the payment, Spending stays selected with Send
   disabled and the note "Not enough in Spending. Pay from Savings instead (N
   sat available)." (N = Savings' spendable balance), or, when the mint
   couldn't quote, the failure's first sentence plus "Pay from Savings
   instead." Moving to Spending is automatic: when Savings is preferred but
   can't afford it and Spending can, Spending is selected with the note "Not
   enough in Savings, paying from Spending."
5. A source that can't pay at all for this amount stays in the list, disabled,
   with its reason (`otherSideCannotPay`); no note.
6. Picking a source re-plans with that preference for this payment only; Send
   commits it as the saved preference (§1).
7. `nothingCanPay`: the selected source's own message, "Not enough in Spending.
   N sat available" or "Not enough in Savings. N sat available".

In the vectors, `expected.switch` keeps its name for the route list's state:
`hidden` (one source), `enabled` (another source can be picked), `disabled`
(another source is listed but can't pay). A third rail fits without UI
changes: it declares its privacy and joins the ordering and the list.

**Amount step.** Its balance line shows what the currently selected rail can
spend. Continue is blocked only when no candidate rail can afford the amount.

## 8. One look for both sources

Changing the source must feel like changing one value, not opening another
screen. Spending and Savings render the **same anatomy** at the **same
height**: same components, same rows in the same order, same button label. Only
values change, with the platform's numeric/text content transition. Nothing
reflows, nothing slides, the sheet never resizes, and a re-quote shows the rows
in their pending state at their final height instead of swapping in a spinner
face.

**Send review (any Bitcoin address destination):**

1. "To" header with the shortened address (same as today).
2. Hero amount: one compact size for every Bitcoin-address review.
3. Four rows, always all present, in this order, each one line at one
   height:
   - **From** route row (§1): "Spending · <mint name>" / "Savings", chevron
     opening the "Pay from" list. Without Savings (a Cashu-only wallet) this
     row is **Mint**, with a chevron when another mint can pay.
   - **Arrives**: when the payment is likely to confirm, "~1 hr" ("Custom · 5
     sat/vB" for a custom rate, "Checking…" until rates or the mint's quote
     land, "Set a fee rate" when the server gave none). Chevron opening the
     Speed sheet (§5) whenever there is something to choose: always for
     Savings; for Spending when the mint offers more than one option
     (`fee_options` mapped by `estimated_blocks`: ≤2 Fast, ≤12 Normal, else
     Slow). With one option the row only names it.
   - **Network fee**: exact fee, or "Up to N" for the mint's reserve
     (copy-guidance class 3).
   - **Total**.
   There is no segmented control, no Custom link and no Coins or Mint row on
   the review: From names the mint, and speed, custom rate and coins live in
   the Speed sheet.
4. One note line, two lines tall, always reserved, for the §7 notes.
5. Button: "Send <amount>" for both.

**Source list and Speed sheets:** the same choice sheet (§9), same rows for
every state; picking a row keeps the review's layout (only values change).

**Amount step:** one balance line, "N available · Max", for whichever source §7
selected.

**Status and receipt:** one title, "Bitcoin sent" (pending glyph and
"Confirming" / the mint's "Processing" as the status line), and the same rows
in the same order: Amount, To (the 8…6 cut, as on the review's To header),
Network fee, Total, From, then the extras at the end (transaction ID and
explorer for Savings).

**Receive (Bitcoin address):** the same sheet and height for both sources: QR,
**To** route row, Address (copy), Amount (or "Any amount"), View in explorer,
and the same primary button. Mint-only "Created" and "Details" sit behind the ⋯
menu. Picking a source cross-fades the QR and values in place.

**Verify:** a UI test per platform switches the source on Send review and on
Receive through the source list, and asserts that the screen's height and each
row's y-position are unchanged (tolerance 1 pt/dp); it also opens the source
list in both states and checks it has the same rows and height, picks a speed
in the Speed sheet (the fee re-prices, nothing moves) and reaches coin control
from it.

## 9. Quiet by default (2026-12-12)

The on-chain wallet should be invisible until it matters. A person paying a
Bitcoin address sees what they see on every other send: who, how much, what
it costs, and one button. Everything else is one tap deeper.

**What is on the review, and why.**

| Row | Answers | Tap |
|---|---|---|
| From | Where does the money come from? | "Pay from" sheet |
| Arrives | When will it get there? | "Speed" sheet |
| Network fee | What does it cost? | none |
| Total | What leaves my wallet? | none |

A Lightning review has Network fee and Total; a Bitcoin-address review adds
only the two rows that are true of Bitcoin and of nothing else: it can come
from two places, and it takes time. Fee rates, sat/vB, custom rates and coin
selection are expert controls: present, complete, and out of the way.

**One choice sheet.** Every choice on a payment (source, speed) uses the same
sheet, the app's own content-fit list (the mint picker's pattern), never a
second style:

- Titled ("Pay from", "Receive to", "Speed"), with the drag handle; it hugs
  its rows instead of stopping at half height over empty space, and opens
  fully at accessibility text sizes.
- Choice rows: title, one supporting line, an optional quiet trailing fact,
  and a checkmark slot that is always reserved. Rows are at least 56 pt/dp
  tall; the title is one line, the supporting text one line in ordinary
  cases and never more than two at default text sizes.
- Optional links under a hairline (Custom, Coins): title, current value,
  chevron. A link replaces the sheet with its own (custom rate, coin control).
- One footnote at the end for what would otherwise be repeated on every row.
- Picking a choice gives the selection haptic, closes the sheet and changes
  values on the screen underneath in place.

iOS: `PaymentChoiceSheet` (`NavigationStack` + measured height detent,
`compactBottomSheetSurface`). Android: `PaymentChoiceSheet`
(`ModalBottomSheet`, `ListItem` rows).

**Words.** Rows say what a person wants to know, in their terms: "Arrives ~1
hr", not "Fee tier: Normal"; "Fee up to 1,554 sat", not a bare number beside a
balance. A number never appears without saying what it is ("fee up to 1,022
sat", after the balance it comes out of).

**States.** Every row holds its place in every state: waiting shows the
pending value at final height ("Checking…" for Arrives), a failure shows in
the note line, never as a different screen.

**Savings itself is quiet too (2026-12-30).** Savings is on by default (§1),
so nobody has to find a switch to receive Bitcoin to their own address. Its
settings (§5) are rows and values, no footers: a status is a short value
("2 min ago", "Couldn't update"), and a control that can't change is hidden
rather than shown disabled with an explanation.

## 10. Move between Savings and Spending (2026-12-30)

Moving your own money from one place to the other, started by you; the
router never moves money behind the scenes (§4 follow-ups).

**Entry.** Settings → Savings → "Move" (§5): "Move to Spending" / "Move to
Savings". Each opens one sheet titled the same.

**Flow.** Send's own parts, in Send's order:
1. *Amount*: Send's keypad and its Bitcoin-address line, "N available · Max".
   Available is Savings' spendable balance (→ Spending) or the chosen mint's
   ecash (→ Savings). Over it, the note says "Not enough in Savings. N sat
   available" / "Not enough in Spending. N sat available", as on Send (§5),
   and Continue is disabled. Max drains Savings (→ Spending; the review
   prices it again to the mint's own address) or asks the mint what fits
   (→ Savings): the reserve at the review's speed plus the input and swap
   fees the melt's proofs add, so the review never shows a shortfall. Send's
   Max to a Bitcoin address from Spending is sized the same way.
2. *Mint*: a route-style row on the review, To "Spending · <mint>"
   (→ Spending) or From "Spending · <mint>" (→ Savings), limited to the
   mints that can take part. It starts on the active mint when it can (and,
   paying out, holds ecash), else the one holding the most; with more than
   one, its chevron opens the choice sheet (§9) titled "Move to" / "Move
   from". The mint's NUT-04/05 on-chain `min_amount` / `max_amount` are
   checked on the review: "Less than this mint's minimum of N." / "More
   than this mint's maximum of N." in the note line, Move disabled.
3. *Review* (§8 anatomy): compact hero, From, To, Arrives, Network fee,
   Total, the reserved note line, and "Move". → Spending prices the Savings
   transaction like a Savings send: the Speed sheet (Fast/Normal/Slow,
   Custom, Coins), exact fee. → Savings' fee is the mint's: its on-chain fee
   options as speeds, "Up to" the reserve plus the reviewed input and swap
   fees (the melt hardening).
4. *Status* (the payment status face): "Moving…" while it runs; then the
   pending clock, "Moving to Spending" / "Moving to Savings", with "Your ecash
   arrives once the Bitcoin network confirms the payment." / "Your Bitcoin is
   in Savings once the network confirms it."; "Moved to Spending" / "Moved to
   Savings" once done (the rule below). "View in History" and Done. A move
   that sent nothing fails with "Move Failed" and Try Again; a Savings
   broadcast with no definite answer is "Checking Payment" with Check Again,
   as on Send.

**Execution.** Each move has a record (`SavingsMoveRecord`, wallet-scoped
`wallet.savingsMoves.v1` on both platforms): direction, mint, quote id,
address, amount, state (`draft` / `committed` / `failed`) and the Savings
txid. Committed records are never dropped.
- *Savings → Spending*: the review creates an on-chain mint quote at the mint
  (the ordinary on-chain mint quote, not the network probe) and claims it as
  a `draft` record before History reloads; a later review at the same mint
  reuses that draft instead of a new address. The draft's quote never lists
  in History and Receive never hands it out as its deposit address. Move
  commits the record, saves it, then pays exactly the reviewed transaction
  through the Savings send path (pinned inputs, reserved before broadcast, a
  possibly sent payment checked by id and sent again unchanged, never
  rebuilt), and saves the txid. The mint-quote sweeper mints the ecash once
  the mint sees its confirmations, after a relaunch too. A definite refusal
  sends nothing: the record goes back to `draft`. Moving again with a
  committed record only reports where it is.
- *Spending → Savings*: Savings' next unused receive address (revealed and
  kept by BDK; the address Receive shows until money reaches it), and an
  on-chain melt to it through the ecash rail's quote and pay (quote
  validation, fee re-check, expired-quote re-pricing). A `committed` record
  is saved before the mint is paid; the melt quote actually paid replaces the
  reviewed one if it was re-priced. A melt that sent nothing removes the
  record; an unknown outcome keeps it.
- After a relaunch, a committed record without its txid is linked to the
  Savings transaction BDK holds (outgoing to the deposit address, or the
  payout arriving at the address with the move's amount). Nothing is ever
  sent again automatically.
- A move is the user's own money, like a transfer between mints: neither
  the ecash issued for a move's deposit quote nor the payout arriving in
  Savings (its txid, else the address and amount of a `committed` move)
  plays the incoming-payment feedback (haptic, "+N", announcement).

**History: one row per move.** Where History merges the Savings rows with the
ecash rows (`PaymentRailRegistry.mergedTransactions`, Android
`UnifiedWallet`), `SavingsMoveProjection` folds a move's two legs into one
row, "Moved to Spending" / "Moved to Savings" ("Move failed" for a melt that
failed), with the two-way arrow and the pending styling ("Pending") until it
is done. Legs are found through the record (quote id and txid; by address
until the txid is known); without a record, a Savings payment to the deposit
address of one of the wallet's own on-chain mint quotes, or an on-chain melt
paying one of Savings' own addresses with the same amount, collapses the same
way, so Bitcoin sent by hand between the two places is one row too.

*Done rule*: a move is done when the money can be spent where it went. To
Spending: when the mint has issued the ecash. To Savings: when the Savings
transaction has its first confirmation (an unconfirmed receive is not in the
Savings balance).

*Detail page*: hero amount (a green check when done), Amount, From, To,
Network fee and Mint fee (each only above zero; the mint fee is what it kept
when it issued less than arrived), Status ("Pending, 1 of 3 confirmations"
counting to the mint's required confirmations, "Pending, the mint is paying
it out", "Completed, 4 confirmations", "Failed"), Date, Transaction ID (copy)
and "View in block explorer". It refreshes while pending.

Code: `Core/Rails/Move/` (`SavingsMove.swift`, `SavingsMoveService.swift`)
and `Views/Bitcoin/SavingsMove*.swift` on iOS; Android mirrors the names
(core outside `ui`, screens in `ui.bitcoin`).

## Android implementation notes (2026-12-10)

- Server addresses must be encrypted (`https://` Esplora, `ssl://` Electrum);
  `http://` / `tcp://` are accepted only on regtest and in debug builds, since
  the server learns every address of the wallet.
- Android's on-chain receive has no amount step, so its own-address QR is a bare
  address; the BIP21-with-amount path exists in the rail (`Bip21.build`) but no
  Android screen enters an amount for it yet.
- A BIP21 amount on Send fills the amount keypad and stays editable.
- Settings → Savings is always listed (§5), so the Savings switch can be
  turned back on after it was turned off.
