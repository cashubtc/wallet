# Savings and Spending: the on-chain wallet (BDK) next to ecash

Status: in development (2026-12-10). Applies to iOS and Android equally.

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
- **Source list.** Tapping the row opens a native sheet (iOS: sheet with an
  inset-grouped `List`, medium detent; Android: `ModalBottomSheet` with
  `ListItem`s), titled "Pay from" (Send) or "Receive to" (Receive). One row per
  source: each of your mints that can pay on-chain ("Spending · <mint name>"),
  then "Savings". Each row shows:
  - Title: "Spending · Testnut" / "Savings".
  - Supporting text (Send): "Through your mint · 849,719 sat available" /
    "Public on the Bitcoin network · 79,438 sat available". (Receive):
    "Arrives at your mint" / "Your own address, public on the Bitcoin network".
  - Trailing (Send, when a quote exists): the fee, "Up to 1,022 sat" (mint
    reserve) or "281 sat", and nothing otherwise. Never an invented number.
  - The selected row has a checkmark.
  - A source the router marked unaffordable or failed stays in the list,
    disabled, with its reason replacing the supporting text: "Not enough ·
    12,000 sat available", or the failure's first sentence ("Couldn't reach the
    mint.").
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

**Automatic availability.** The on-chain rail becomes available, with no setup
screen, as soon as any added mint advertises the NUT-04/05 `onchain` method
(`supportedMintMethods.contains(.onchain)` / Android equivalent). Once activated
for a network it stays available while the BDK wallet holds any balance or
history, even if the mint is removed: funds are never hidden. Without an
on-chain mint the app is exactly today's Cashu-only wallet: no route row, no
Savings settings section, no BDK sync, no network requests to a chain server.

**Network.** Read from the mint itself, not guessed from its hostname: the
address of an on-chain mint quote (an existing unpaid one is reused, as Receive
already does) tells the network by its prefix, `bc1`/`1`/`3` → bitcoin,
`bcrt1` → regtest, `tb1`/`m`/`n`/`2` → a test network. A test prefix can't
tell signet from testnet, so only there the host decides: "testnet" in the
host → testnet, otherwise signet (mutinynet). The result is checked with BDK's
address validation and cached per mint URL; until it is known the rail stays
off for that mint (no guessing). A user override lives in Settings → Savings →
Advanced. A quote created only to learn the network is marked as a probe and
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
platforms, since the server learns every address of the wallet. The settings footer says: "Your Bitcoin addresses and balance are visible
to this server. Use your own for full privacy."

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
  subtitle shows "N of 3 confirmations" until 3, then the date.
- **Home balance accessibility**: once Savings exists, the balance's spoken
  value adds the split ("Spending 849,719 sats, Savings 79,438 sats"). No second
  visible balance.
- **Detail screen (Savings)**: amount, From/To, Fee
  (only when > 0, per copy-guidance class 2), Fee rate (sat/vB), Status with
  confirmations, Block height, Transaction ID (copy), "View in explorer" (existing
  explorer mapping), and for unconfirmed outgoing transactions a **Speed up**
  action (RBF fee bump, see §4).
- Arrival feedback: an incoming on-chain transaction seen during sync triggers
  the same arrival haptic/animation path the ecash rail uses (WalletEvent
  `txUnconfirmed`/`txConfirmed` from `applyUpdateEvents`).

## 3. Architecture (both platforms, same names)

The UI depends on rails through a small protocol; only the BDK adapter imports
BDK. Leaving the on-chain rail out, or adding Lightning or PayPal later, means
registering another rail, not changing screens.

```
Core/Rails/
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
| Rescan | drop the database for that network, then full scan. Frozen coins are also kept outside the database (wallet-scoped settings) and frozen again in the rebuilt one |

Not in this version (noted follow-ups): compact block filters (Kyoto / `CbfBuilder`)
as a private sync mode, moving funds between rails behind the scenes, taproot
(BIP86) receive addresses, cancel-by-RBF.

## 5. UX surfaces

**Send (bc1 address or BIP21 URI, on-chain rail available, unit sat):**
1. Existing parsing and amount entry. A BIP21 `amount` pre-fills the keypad and
   stays editable (paste, typing, scan).
2. **Review** gets the route row (§1) and the §8 rows. Spending runs today's
   mint on-chain melt unchanged. Savings uses:
   - **Fee**: segmented picker Slow / Normal / Fast with arrival hints ("~1 day",
     "~1 hr", "~10 min") and the computed fee in sat (and fiat), plus a
     "Custom" sat/vB entry one tap deeper.
   - **Total** (amount + fee).
   - The review uses a compact hero so the route row, fee speed, fee, total and
     Coins are on screen above Send on a standard iPhone at default text size.
   - **Coins**: "Automatic" with a chevron, opening coin control (list UTXOs with
     amount, confirmations and address, multi-select; frozen coins shown disabled).
   - "Send max" on the amount step drains the wallet on this rail.
   - Insufficient funds on the selected rail: the Send button is disabled and the
     amount row turns into the existing inline error style with "Not enough in
     Savings. N sat available"; the route row stays usable so the user can pick
     Spending.
3. **Send** signs, broadcasts, and shows the §8 status screen ("Bitcoin
   sent") plus "View in explorer"; its amount and fee are the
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

**Settings → Savings** (only while Savings is available; the row's supporting
text is "Your own Bitcoin: server, coins, backup"):
- Savings balance
- Defaults: "Pay from" and "Receive to", each a native picker (iOS `Picker` with
  `.menu` style; Android `ListItem` opening a single-choice dialog) with Spending
  and Savings. Footer: "Spending pays through your mint. Savings uses your own
  Bitcoin; its payments are public on the Bitcoin network. You can change it on
  each payment."
- Server: Esplora/Electrum URL, with the privacy footer above; "Test connection"
- Coins: UTXO list with freeze/unfreeze
- Export public descriptor (copy / share; footer: "Lets apps watch this wallet.
  It can't spend.")
- Advanced: Network (auto from the mint; override), Rescan wallet
- Debug builds only: "Use on-chain without an on-chain mint" (forces the rail
  available with the chosen network; for testing on mutinynet).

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
3. Rows, always all present, in this order:
   - **From** route row (§1): "Spending · <mint name>" / "Savings", chevron
     opening the "Pay from" list.
   - **Speed**: Slow / Normal / Fast segmented control with the arrival hint
     line. Savings: the wallet's fee tiers (Custom one tap deeper). Spending:
     the mint's on-chain melt `fee_options` mapped by `estimated_blocks` (≤2
     Fast, ≤12 Normal, else Slow); tiers the mint doesn't offer are disabled, a
     single option selects its tier.
   - **Network fee**: exact fee, or "Up to N" for the mint's reserve
     (copy-guidance class 3).
   - **Total**.
   - **Coins** (Savings: "Automatic" / "N coins", chevron to coin control) or
     **Mint** (Spending: the mint's name, no chevron; the mint is chosen in the
     source list). Same row component, same height.
4. One note line, two lines tall, always reserved, for the §7 notes.
5. Button: "Send <amount>" for both.

**Source list sheet:** same rows for every state; picking a source keeps the
review's layout (only values change).

**Amount step:** one balance line, "N available · Max", for whichever source §7
selected.

**Status and receipt:** one title, "Bitcoin sent" (pending glyph and
"Confirming" / the mint's "Processing" as the status line), and the same rows
in the same order: Amount, To, Network fee, Total, From, then the extras at the
end (transaction ID and explorer for Savings).

**Receive (Bitcoin address):** the same sheet and height for both sources: QR,
**To** route row, Address (copy), Amount (or "Any amount"), View in explorer,
and the same primary button. Mint-only "Created" and "Details" sit behind the ⋯
menu. Picking a source cross-fades the QR and values in place.

**Verify:** a UI test per platform switches the source on Send review and on
Receive through the source list, and asserts that the screen's height and each
row's y-position are unchanged (tolerance 1 pt/dp); it also opens the source
list in both states and checks it has the same rows and height.

## Android implementation notes (2026-12-10)

- Server addresses must be encrypted (`https://` Esplora, `ssl://` Electrum);
  `http://` / `tcp://` are accepted only on regtest and in debug builds, since
  the server learns every address of the wallet.
- Android's on-chain receive has no amount step, so its own-address QR is a bare
  address; the BIP21-with-amount path exists in the rail (`Bip21.build`) but no
  Android screen enters an amount for it yet.
- A BIP21 amount on Send fills the amount keypad and stays editable.
- Debug builds always list Settings → Savings, so the "Use on-chain without an
  on-chain mint" toggle can be reached before the rail exists.
