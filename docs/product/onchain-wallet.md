# On-chain wallet (BDK) behind the Private switch

Status: in development (2026-12-10). Applies to iOS and Android equally.

## 1. Product contract

**One wallet.** The user never sees "two wallets". There is one balance, one
history, one Send and one Receive. The self-custodial on-chain wallet (BDK) is an
internal *rail* next to the Cashu ecash rail.

**One choice: Private.** When a payment can go either way, the user sees a single
native switch row labelled **Private**:

| Private | Rail | Meaning shown to the user |
|---|---|---|
| On (default) | Cashu (CDK) | Paid or received through the mint as ecash |
| Off | On-chain (BDK) | Paid or received on-chain from this wallet; visible on the blockchain |

- The row sits on **Send → Review** (below the destination, above the fee rows)
  and on **Receive → on-chain address** (below the QR). Fee and arrival rows
  update live when it flips; on Receive the QR and address swap.
- **Remembered default.** Flipping the switch updates the remembered value
  (`privatePaymentsDefault`, default `true`), which the next payment starts
  with. Settings → Bitcoin has the same value as "Private by default".
- **No dead control.** The row is hidden when only one rail can handle the
  payment: Lightning invoices and addresses, Cashu tokens and requests, any
  payment while the on-chain rail is unavailable, or a non-sat unit.
- iOS: native `Toggle` in the existing grouped rows, label "Private" with the SF
  Symbol `shield.lefthalf.filled` (on) / `shield` (off) as the row's leading
  label image. Android: Material 3 `ListItem` with a trailing `Switch`, icon
  `Icons.Outlined.Shield` / `Icons.Filled.Shield`. One-line supporting text under
  the title explains the consequence of the current state:
  - On: "Paid through your mint as ecash" (Send) / "Received as ecash at your
    mint" (Receive)
  - Off: "Sent on-chain. Visible on the blockchain" (Send) / "Your own address.
    Visible on the blockchain" (Receive)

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
on-chain mint the app is exactly today's Cashu-only wallet: no switch, no
Bitcoin settings section, no BDK sync, no network requests to a chain server.

**Network.** Derived from the on-chain mint with the existing host mapping
(`bitcoinNetwork(for:)` on iOS, the Android equivalent): `bitcoin`, `signet`
(mutinynet when the host is the CDK on-chain mint or contains "mutinynet"),
`testnet`, `regtest`. A user override lives in Settings → Bitcoin → Advanced.
Each network gets its own BDK database file.

**Default chain server (Esplora), per network:**

| Network | Esplora URL |
|---|---|
| bitcoin | `https://mempool.space/api` |
| signet (mutinynet) | `https://mutinynet.com/api` |
| testnet | `https://mempool.space/testnet/api` |
| regtest | none, the user must set one |

Users can switch to their own Esplora or Electrum server in Settings → Bitcoin →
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
  doesn't have to notice which rail ran. The rail shows only in the detail's
  **Private: Yes/No** row. Pending (unconfirmed) rows use the existing pending styling;
  the subtitle shows "N of 3 confirmations" until 3, then the date. Ecash rows
  keep today's look; the transaction detail gains a **Private: Yes/No** row.
- **Detail screen (on-chain rail)**: amount, Private: No, To/From address, Fee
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
                            privacies are possible (drives whether the switch is shown)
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
    func refresh() async
}
protocol SendingRail: PaymentRail {
    func prepareSend(_ request: RailSendRequest) async throws -> RailSendQuote
    func send(_ quote: RailSendQuote) async throws -> RailSendResult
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
- The existing Cashu send/receive flows stay as they are; when Private is on
  the existing code path runs unchanged. The `CashuPaymentRail` adapter exposes
  balance/activity/availability so the registry can aggregate, and
  implements `canPay` for routing.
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
2. **Review** gets the Private row. Private on runs today's mint on-chain melt
   unchanged. Private off swaps the rows to the on-chain rail:
   - **Fee**: segmented picker Slow / Normal / Fast with arrival hints ("~1 day",
     "~1 hr", "~10 min") and the computed fee in sat (and fiat), plus a
     "Custom" sat/vB entry one tap deeper.
   - **Total** (amount + fee).
   - The review uses a compact hero so the switch, fee speed, fee, total and
     Coins are on screen above Send on a standard iPhone at default text size.
   - **Coins**: "Automatic" with a chevron, opening coin control (list UTXOs with
     amount, confirmations and address, multi-select; frozen coins shown disabled).
   - "Send max" on the amount step drains the wallet on this rail.
   - Insufficient funds on the selected rail: the Send button is disabled and the
     amount row turns into the existing inline error style with "Not enough on-chain
     balance. N sat available"; the Private row stays usable so the user can switch.
3. **Send** signs, broadcasts, and shows the existing success screen with
   "Sent on-chain" plus "View in explorer"; its amount and fee are the
   broadcast transaction's. The rail is fixed when Send is tapped. A broadcast
   with no definite answer is not a failure: the status face is the pending
   clock titled "Checking Payment" with "Check Again" and Done, never Try
   Again.

**Receive:** the existing "On-chain address" option in the method picker is
also offered whenever the on-chain rail is available. The Private row under the
QR switches between the mint deposit address (existing flow, unchanged) and the
wallet's own next unused address (BIP21 with amount if one was entered). Copy
and Share act on whatever is shown. Incoming payments to the own address show as
pending rows and then confirm.

**Settings → Bitcoin** (only while the on-chain rail is available):
- Private by default (toggle)
- Server: Esplora/Electrum URL, with the privacy footer above; "Test connection"
- Coins: UTXO list with freeze/unfreeze
- Export public descriptor (copy / share; footer: "Lets apps watch this wallet.
  It can't spend.")
- Advanced: Network (auto from the mint; override), Rescan wallet
- Debug builds only: "Use on-chain without an on-chain mint" (forces the rail
  available with the chosen network; for testing on mutinynet).

## 6. Testing

- Unit tests: activation policy, network/server mapping, router decisions
  (switch visibility per destination type), fee tier mapping, BIP21 building,
  balance aggregation, history merge ordering, privacy default persistence, the
  BDK import guard.
- BDK-backed tests (in-memory persister, no network): the BIP84 test vector
  (mnemonic "abandon abandon … about", first receive address on bitcoin
  `bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu`, first change address
  `bc1q8c6fshw2dlwun7ekn9qwf37cu2rn755upcp6el`); descriptor export contains no
  private key material.
- Manual end-to-end on mutinynet (signet): receive to the own address, send,
  speed up, coin freeze, descriptor export, Private on/off on the same bc1 address
  against a local `cdk-mintd` with `onchain_backend = "bdk"` on signet.

## Android implementation notes (2026-12-10)

- Server addresses must be encrypted (`https://` Esplora, `ssl://` Electrum);
  `http://` / `tcp://` are accepted only on regtest and in debug builds, since
  the server learns every address of the wallet.
- Android's on-chain receive has no amount step, so its own-address QR is a bare
  address; the BIP21-with-amount path exists in the rail (`Bip21.build`) but no
  Android screen enters an amount for it yet.
- A BIP21 amount on Send fills the amount keypad and stays editable.
- Debug builds always list Settings → Bitcoin, so the "Use on-chain without an
  on-chain mint" toggle can be reached before the rail exists.
