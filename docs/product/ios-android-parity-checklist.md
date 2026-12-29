# iOS and Android Wallet Parity Checklist

Code-audit baseline: 2026-07-29. Reworked and revalidated: 2026-07-30. Open items code-reverified: 2026-08-01.

This checklist tracks verified differences in cross-platform product behavior. The iOS implementation is the default reference for what the product does; the [Android design charter](../android/DESIGN-ANDROID.md) remains authoritative for how Android looks, moves, and feels.

Parity means the same user outcome, safety guarantees, data correctness, capability, and accessible meaning. It does **not** require identical layouts, controls, gestures, animations, navigation chrome, copy capitalization, punctuation, or feedback timing.

Directions:

- **iOS → Android** — bring the verified iOS product behavior to Android using native Android patterns.
- **Android → iOS** — bring the verified Android product behavior to iOS using native iOS patterns.
- **Converge** — neither implementation is the complete rule; adopt one shared product contract.
- **Product decision** — choose and document the shared rule before implementation.

Priorities describe user impact, not the kind of work:

- **P0** — security, identity loss, wallet lockout, payment correctness, or potential loss/confusion around funds.
- **P1** — missing functionality, incorrect or materially misleading state, or an accessibility blocker in a core flow.
- **P2** — non-blocking context, copy, discoverability, feedback, or accessibility refinement.

An item is complete only when the behavior is verified on both platforms, including relevant loading, empty, error, and assistive-technology states. Add automated coverage where the rule can regress below the UI; otherwise record reproducible manual evidence.

Platform-specific capabilities remain intentionally outside parity, including iCloud backup, Android host-card-emulation for NFC receive, native biometric presentation, system back/swipe conventions, and platform-native sheet or navigation treatment.

## Required parity

### App shell and Wallet home


- [x] **[P1 · iOS → Android] Honor the preferred primary balance unit on Wallet home.** Android always constructs the home balance with sats as the primary value, even when the user selected fiat; iOS uses `amountDisplayPrimary`. Neither Home implementation currently offers an amount-flip control. **Done when:** Android opens with the saved sats/fiat preference and its visible and accessibility values consistently reflect that preference. A Home-specific flip interaction, if desired, is a separate product decision.

- [x] **[P1 · iOS → Android] Gate payment actions on wallet runtime readiness.** iOS shows “Preparing wallet…” and disables Receive/Send until the runtime is ready; Android enables them based on mint presence alone. **Done when:** Android exposes a preparation state and cannot enter a money-moving flow before the runtime is ready.

- [x] **[P1 · Android → iOS] Add the no-mint Wallet empty state and CTA.** Android explains that a mint is needed and provides “Add mint”; iOS shows the generic “No Activity Yet” state even when no mint exists. **Done when:** iOS distinguishes “no mint” from “no activity” and links directly to mint setup.

- [x] **[P1 · iOS → Android] Keep Receive usable without an active mint.** iOS can create an any-mint Cashu Request without an active mint; Android disables Receive on Home and pins new requests to the active mint. **Done when:** Android allows the any-mint ecash receive path without a mint while clearly disabling or explaining receive methods that truly require one.

- [x] **[P1 · iOS → Android] Drive the received-amount beat from an explicit receive event.** Android infers a receive from any balance increase, which can show a false `+amount` after a restore, mint operation, or unrelated balance refresh; iOS uses a receipt notification. **Done when:** Android only shows the beat for a confirmed incoming payment and only lets Home own the success haptic for background receipts that have no in-flow confirmation.

- [x] **[P2 · iOS → Android] Add an accessible loading label.** iOS shows “Loading Wallet…” with its progress indicator; Android shows an unlabeled indicator. **Done when:** Android visually or semantically identifies the startup operation as loading the wallet.

- [x] **[P2 · Converge] Update Home action hints for the unified flows.** iOS accessibility hints still describe opening “options” for ecash and Lightning even though the buttons now open unified Send/Receive surfaces; Android exposes only the button names. **Done when:** both platforms describe the actual destination and supported inputs without referring to a retired chooser.

### Send — unified destination and payment flow

- [x] **[P1 · iOS → Android] Reject malformed Lightning invoices at destination entry.** Send uses the central payment decoder without a prefix-only BOLT11 fallback. Valid and amountless BOLT11 invoices and the existing BOLT12 fallback retain their routing. **Verification:** All six destination tests passed with native CDK; Android unit/lint/build checks passed. Invalid destination entry was inspected on-device.


- [x] **[P1 · iOS → Android] Support fiat-primary amount entry.** iOS converts keypad input according to the saved sats/fiat primary setting; Android’s unified Send amount step always interprets the input as sats. **Done when:** Android entry, Send Max, validation, and amount presentation honor the selected primary unit without changing the sat amount being paid.

- [x] **[P1 · iOS → Android] Honor the preferred unit on payment confirmation.** Android confirmation renders a fixed sat string; iOS keeps the saved primary value and alternate conversion available. **Done when:** Android confirmation leads with the persisted primary unit and makes the alternate value available visually and to accessibility services through a native Android presentation. An identical iOS flip control is not required.

- [x] **[P1 · iOS → Android] Show the Cashu Request fee estimate before payment.** iOS calculates the input fee and shows loading, no-fee, amount, or unavailable state; Android omits a fee row from Cashu Request confirmation. **Done when:** Android reserves and fills a fee row before the Pay action and does not present an unknown estimate as zero.

- [x] **[P1 · iOS → Android] Preserve relevant payment facts through terminal states.** Android’s processing, success, and failure screen can drop facts shown during confirmation. **Done when:** each rail has a documented stable row set across processing, success, and failure: amount and method; mint when applicable; destination for on-chain; network/input fees when applicable; and Cashu Request memo, route, or fee context when applicable.

- [x] **[P1 · Android → iOS] Explain rail-changing fallback and recovery routes.** Android explicitly identifies Lightning fallback, adding a requested mint, or topping up the target mint; iOS can rely only on a mint row or CTA wording. **Done when:** iOS names a route whenever it materially changes how the request will be paid or what recovery will occur. The ordinary compatible-mint route does not need a duplicate “Pay from” label.

- [x] **[P2 · Converge] Remove platform names from payment warnings.** Android says “supported on Android” and “Android can pay…” while iOS says “this wallet.” **Done when:** shared limitations and fallback messages use product language and equivalent terminology on both platforms.

### Send — ecash and locked ecash

- [x] **[P1 · iOS → Android] Support fiat-primary entry when creating ecash.** iOS allows sat-denominated ecash to be entered in the preferred fiat unit; Android’s ecash keypad always uses sats. **Done when:** Android entry, validation, Send Max, and the generated amount honor the saved primary unit.

- [x] **[P1 · iOS → Android] Add scanning for a P2PK recipient key.** Android now opens the same scanner-first flow as iOS, including the opt-in “Lock to my key” shortcut and a paste shortcut only when the clipboard contains a valid key. Scans and quick fills use one validation path and the same invalid-key copy.

- [x] **[P2 · iOS → Android] Show a clear confirmed P2PK recipient state.** Android leaves the full technical input field in the amount layout after validation; iOS replaces it with a compact confirmation. **Done when:** Android clearly identifies the validated recipient, distinguishes “your key” where applicable, and provides accessible edit and remove actions. The exact iOS chip treatment is not required.

- [x] **[P2 · iOS → Android] Replace protocol jargon in lock accessibility copy.** Android announces “P2PK off” and “P2PK locked”; iOS describes the user outcome. **Done when:** Android’s visible and assistive copy leads with “Lock ecash” and the recipient effect, with P2PK only as optional supporting terminology.

- [x] **[P1 · Converge] Provide manual claim-status checking when automatic checks are disabled.** Both generated-token screens and pending outgoing ecash details expose “Check Status,” distinguish claimed, unclaimed, and failed checks, and keep errors retryable. **Done when:** users on either platform can run a one-off spent check without re-enabling background polling.

- [x] **[P1 · iOS → Android] Include the send fee on the Claimed receipt.** iOS shows the fee when the token-generation swap charged one; Android’s pending view shows it but the full-screen Claimed terminal drops it. **Done when:** Android’s Claimed details preserve Amount, applicable Fee, and Mint.

### Receive — unified entry and Cashu tokens

- [x] **[P1 · iOS → Android] Create new ecash requests as any-mint requests by default.** iOS creates a NUT-18 request with no mint restriction; Android silently inserts the active mint, changing who can pay. **Done when:** Android leaves the mint list empty unless the user explicitly selects a mint, and tests cover request creation with and without a restriction.

- [x] **[P1 · Converge] Use one Nostr-readiness rule and recovery message.** Android requires both a public key and relays and says “check your relays”; iOS checks initialized identity and points broadly to Settings → Nostr. **Done when:** both validate every prerequisite needed for a deliverable request and name the exact setting that needs attention.

- [x] **[P0 · iOS → Android] Warn before receiving from an unknown mint.** iOS identifies that receiving will add a new mint and asks the user to continue only if they trust it; Android has no equivalent trust warning. **Done when:** Android displays the normalized mint host and explains that the mint will be added; claim remains one-tap after the user has seen the caution (iOS parity).

- [x] **[P1 · iOS → Android] Show the actual P2PK lock target.** Android uses a generic “Requires your key” row only when the key is not held and hides the row when it is held; iOS identifies the recipient. **Done when:** Android always identifies a locked token’s recipient and clearly distinguishes claimable from unclaimable before the user acts.

- [x] **[P1 · Android → iOS] Show the token memo during review.** Android includes a Memo row when present; iOS does not. **Done when:** iOS lets the recipient review the sender’s memo before claiming.

- [x] **[P1 · iOS → Android] Preserve a memo when choosing Receive later.** iOS stores the decoded token memo in the pending receive; Android’s pending-token conversion drops it. **Done when:** the Android History row and later claim retain the original memo.

- [x] **[P0 · iOS → Android] Report the actually paid receive fee.** iOS derives the final fee from gross token value minus the amount credited; Android carries the preview fee into success even if settlement differs. **Done when:** Android’s receipt reconciles the displayed fee against the credited amount and tests cover a settlement that differs from the preview.

### Receive — Lightning, reusable invoices, on-chain, and Cashu Requests

- [x] **[P1 · iOS → Android] Support fiat-primary amount entry on Bitcoin receive rails.** iOS lets a sat Lightning invoice be entered in fiat; Android’s receive keypad uses fixed sat entry. **Done when:** Android entry and validation honor the persisted primary display setting without changing the sat-denominated quote.

- [x] **[P2 · iOS → Android] Honor the preferred unit on generated invoice details.** iOS keeps sats and fiat available under a BOLT11 or fixed BOLT12 QR; Android renders a fixed amount string. **Done when:** Android leads with the saved primary unit and exposes the alternate conversion visually and accessibly through a native presentation.

- [x] **[P1 · iOS → Android] Make expiry the primary one-shot invoice status.** Android now derives the primary status and countdown from one clock. Settlement and issuance states take precedence; reusable offers and on-chain recovery retain their behavior. Regression tests cover the expiry boundary and settlement precedence. **Verification:** Expiry-boundary and settlement-precedence regressions, Android unit/lint/build checks, and before/after invoice captures passed.

- [ ] **[P1 · Android → iOS] Add Total received to reusable-invoice details.** Android shows a cumulative total after BOLT12 payments; iOS swaps to a paid success state but exposes no cumulative total anywhere. **Done when:** iOS exposes the unit-correct cumulative amount.

- [x] **[P1 · Android → iOS] Correlate an open Cashu Request success to a new payment record.** Android watches the request’s received-payment IDs; iOS has a fallback that treats any balance increase while the receive sheet is open as payment for that request. **Done when:** iOS cannot show request success for an unrelated balance increase, with regression coverage for concurrent balance changes.

- [x] **[P2 · Android → iOS] Show Total received in Cashu Request details.** The total row landed in #344. Regression coverage now checks cumulative mint-unit totals across live payments, duplicate delivery, and reopening from persisted History. Requested amounts and payment counts remain separate. **Verification:** Six payment-observation tests passed, including cumulative totals and reopening. Native sat/USD receipt captures and iOS builds passed.

### History and transaction details

- [x] **[P1 · Android → iOS] Search transaction and request memos.** Android includes memos in History search; iOS searches titles and numeric amounts only. **Done when:** iOS matches memo text case-insensitively for both item types.

- [x] **[P2 · iOS → Android] Search a Cashu Request’s Total received amount.** Android searches positive cumulative received totals alongside requested amounts, titles, and descriptions. Queries are trimmed before matching; filters and ordering remain unchanged. **Verification:** Focused total-search regressions, Android unit/lint/build checks, and matched History search captures passed.

- [x] **[P1 · Converge] Explain all consequences of removing a Cashu Request row.** Both native confirmations state that received funds stay in the wallet, the QR and pending payment routing remain valid, and only the History entry is removed. Removal behavior is unchanged. **Verification:** Android unit/lint/build checks and native confirmation captures passed. The matching iOS build and native removal-sheet capture passed on iOS 26.5.

- [ ] **[P1 · iOS → Android] Add removal for an ordinary parked incoming token.** Android already supports declining a held Cashu Request payment, but it has no equivalent removal for a normal unclaimed token. **Done when:** Android provides a discoverable removal action for ordinary parked tokens and warns that the ecash will be discarded and only the sender can reissue it.

- [ ] **[P2 · iOS → Android] Honor the preferred amount unit in transaction details.** iOS makes sats and fiat available for sat-denominated Lightning/ecash records; Android always displays sats. **Done when:** Android leads with the saved primary setting, exposes the alternate value accessibly, and preserves on-chain and non-sat-unit exceptions.

- [x] **[P2 · iOS → Android] Announce the active History filter.** The filter is labeled “Filter transactions” with an accessibility state of All, Pending only, or Completed only. Menu items expose their selected state; a Compose regression checks every control state. **Verification:** Native Compose checks passed for all three accessibility states; Android unit/lint/build and visual control checks passed.

### Mints list, add, and discovery

- [x] **[P1 · iOS → Android] Add an explicit mint-discovery Retry or Refresh action.** iOS can restart discovery and reload missing previews; Android has no refresh gesture or retry action. **Done when:** Android users can restart discovery without closing the sheet, using a native button or gesture that is visible or accessibly discoverable.

- [x] **[P2 · Converge] Unify discovery-disabled recovery copy.** iOS says WebSockets are required and points to Settings; Android more usefully names Settings → Privacy. **Done when:** both explain why discovery is off and give the exact setting path.

- [x] **[P2 · iOS → Android] Make the discovery empty state reflect an exhausted result.** Android distinguishes active discovery (“Discovering mints…”) and a filtered-zero result (“No matches”), but after discovery completes with zero results it keeps showing “Listening on Nostr…”, mislabeling an exhausted discovery as ongoing; iOS shows a terminal “No Mints Found” with pull-to-retry. **Done when:** Android identifies the exhausted state, safely repeats the query when applicable, and names the Retry or Refresh action that is actually available.

### Mint details

- [x] **[P2 · iOS → Android] Show the fiat secondary balance when enabled.** iOS adds the fiat conversion beneath the sat balance; Android shows only sats plus native non-sat-unit balances. **Done when:** Android mirrors the user’s global fiat-balance preference without converting balances whose unit is not sat.

- [x] **[P1 · iOS → Android] Distinguish cached mint metadata from live refresh state.** Android already shows Checking, Online, and Offline connection states, but it can silently display cached NUT-06 data after a live fetch fails, with no failure message or retry. iOS surfaces the failure with a banner and Offline state, though it too falls back to cached description and payment methods without a stale label. **Done when:** Android identifies loading or refresh, distinguishes cached/stale content from a successful live response, presents a user-facing failure explanation, and offers Retry where useful.

- [x] **[P1 · iOS → Android] Add the Contact section.** iOS renders reported email, web, Nostr, Twitter/X, and Telegram contacts with appropriate actions; Android omits them. **Done when:** Android displays every reported contact, labels the remote source, and opens only safely parsed supported targets.

- [x] **[P1 · iOS → Android] Show reported Terms of Service.** iOS includes the mint’s live Terms link; Android omits it. **Done when:** Android shows a safely parsed external link when reported, clearly identifies the destination, and handles an invalid or absent value without a dead row.

- [x] **[P2 · iOS → Android] Show reported mint software and version.** iOS includes the live software name/version; Android omits it. **Done when:** Android displays the fields when reported and does not invent placeholders for absent values.

- [x] **[P2 · iOS → Android] Add the metadata provenance footer.** iOS says “Information reported by the mint”; Android does not identify the source of remote descriptions, contacts, software, or terms. **Done when:** Android includes an equivalent qualification near the metadata.

- [x] **[P1 · iOS → Android] Preserve and hide absent payment methods.** Android’s domain mapping substitutes BOLT11 when a live NUT-04 or NUT-05 method list is empty, and details always render both directions. **Done when:** Android preserves whether each direction was actually reported, uses compatibility fallback only when metadata is genuinely unknown, and hides a direction the live mint reports as absent.

- [x] **[P1 · iOS → Android] Surface Set as Default progress and errors.** iOS disables the action, shows progress, and renders an inline failure; Android launches the operation with no visible progress or error. **Done when:** Android prevents duplicate submission and clearly reports success or failure without changing the apparent default on failure.

### Settings — information architecture, display, and destructive actions

- [x] **[P1 · Android → iOS] Retry Lightning-address setup from Settings.** “Try setup again” recovers failed wallet initialization and initializes missing NPC keys from the stored seed. Startup and retries share the in-flight runtime load, and successful runtime recovery restarts the Cashu Request listener. Existing identities, wallet data, and preferences are preserved. Loading and errors remain retryable. **Verification:** The initial implementation passed all 13 NPC service tests, the native setup-state capture on iOS 26.5, and app/test-bundle builds. The follow-up concurrency and listener fixes received static review; tests were not rerun.


- [x] **[P2 · iOS → Android] Make App Lock discoverable in a security-oriented Settings location.** Android currently places the toggle under Privacy even though it controls local device access. **Done when:** App Lock is discoverable under a clear security or backup-and-security destination while privacy/background networking controls remain conceptually separate. The exact iOS hierarchy is not required.

- [x] **[P0 · iOS → Android] Authenticate before enabling App Lock.** iOS verifies device-owner authentication and reverts with an error if enabling fails; Android directly persists the toggle. **Done when:** Android cannot enable App Lock until a device-owner challenge succeeds, and cancellation or failure leaves it disabled.

- [x] **[P1 · iOS → Android] Explain unavailable App Lock and preserve access.** iOS detects the absence of a device passcode, gives setup guidance, and explains that seed reveal always authenticates; Android exposes no equivalent guidance. Android’s manager currently fails open, so this is not an established lockout bug. **Done when:** Android reports capability state, points to device security setup, states the seed-reveal guarantee, and never presents an unavailable lock as active.

- [x] **[P1 · iOS → Android] Show wallet-deletion failures.** The wallet-owned deletion action suppresses duplicate submissions and presents mapped failures in a native snackbar. Every new attempt still requires confirmation. Regression tests cover failure, cancellation, and retry. **Verification:** Unit/lint/build checks and native deletion failure/reconfirmation tests passed; matched failure captures show the snackbar.

- [x] **[P1 · Android → iOS] Read the app version from build metadata.** Android uses `BuildConfig.VERSION_NAME`; iOS hard-codes `1.0.0`. **Done when:** iOS displays the shipped bundle version and, if included, its build number from metadata.

- [x] **[P2 · Android → iOS] Add localized currency names.** iOS currency rows show the localized name beneath the ISO code and include both in the accessibility label, falling back to the code. Names wrap at large text sizes; ordering, selection, and avatars remain native. **Verification:** Native English/German accessibility-size tests and iOS builds passed; localized names were visually reviewed.

- [x] **[P2 · iOS → Android] Show when the BTC price was last updated.** iOS includes a relative timestamp beside the price; Android omits it. **Done when:** Android exposes recency and handles never-loaded and stale states.

### Settings — privacy and background behavior

- [x] **[P1 · iOS → Android] Disable periodic invoice checks when incoming checks are off.** Android leaves the child control interactive even though the runtime requires incoming checks before periodic work runs. **Done when:** Android disables the child visually and semantically, preserves its saved preference for later re-enable, and keeps the effective runtime rule as the logical combination of both settings.

- [x] **[P1 · Android → iOS] Keep WebSockets independent of invoice/token polling.** Android correctly notes that WebSockets also power Nostr discovery; iOS disables the toggle when both incoming-invoice and sent-token checks are off. **Done when:** iOS users can enable discovery and live Nostr features independently.

- [x] **[P2 · Converge] Align privacy-setting concepts and consequences.** Labels differ for sent-ecash checks, periodic invoice checks, and automatic receive. **Done when:** both platforms use equivalent plain-language concepts and explain timing, network activity, and consequences. Native label length and sentence structure may differ.

### Settings — Lightning address

- [x] **[P1 · iOS → Android] Replace “Enable Nostr-NPC bridge” with user-facing language.** iOS says “Enable Lightning Address”; Android exposes internal protocol/component names such as “NPC quote handler.” **Done when:** Android leads with the user outcome and moves implementation terminology to optional technical help.

- [ ] **[P1 · iOS → Android] Gate Lightning settings by feature state.** iOS shows disabled explanation, setup progress, initialization warning, or live controls as appropriate; Android always renders the empty address card and all preference/check controls. **Done when:** Android shows only actions meaningful in the current state.

- [x] **[P1 · iOS → Android] Add initialization and setup feedback.** iOS distinguishes active setup from “Wallet not fully initialized”; Android collapses both into an empty address message. **Done when:** Android communicates progress separately from a recoverable initialization problem and gives an actionable recovery.

- [x] **[P2 · iOS → Android] Rename “Check for paid quotes now.”** iOS uses “Check for payments”; Android exposes quote jargon. **Done when:** both use payment language in the primary action.

- [ ] **[P1 · iOS → Android] Expose Lightning-address connection state accessibly.** iOS exposes Connected, Connecting, or error state in the address row’s accessibility label (and errors additionally as visible text); Android encodes state only in a colored dot with no semantics. **Done when:** TalkBack announces the address and current state, and color is never the only signal.

### Settings — Nostr identity and relays

- [x] **[P2 · iOS → Android] Add the Nostr feature introduction.** iOS explains that Nostr powers the Lightning address, npub.cash requests, encrypted backups, and Wallet Connect; Android starts with signer controls. **Done when:** Android provides equivalent user context before technical key management.

- [x] **[P0 · iOS → Android] Do not silently fail signer changes or key generation/reset.** iOS catches and renders errors; Android wraps several operations in `runCatching` and discards failures. **Done when:** every Android identity mutation has progress where needed, visible user-facing failure feedback, and unchanged state on failure.

- [x] **[P0 · iOS → Android] Require an explicit choice before switching to a missing custom key.** Android automatically generates a new identity when the user selects Custom Key without one; iOS prompts to generate or import. **Done when:** selecting Custom Key never creates or replaces an identity implicitly and asks the user to generate or import before the signer changes.

- [x] **[P1 · iOS → Android] Warn next to private-key reveal and copy.** Android already authenticates reveal/copy but shows masked/reveal/copy controls without nearby consequence text. **Done when:** Android explains that the nsec controls the user’s Nostr identity and Lightning address and must not be shared, before or alongside the authenticated actions.

- [x] **[P1 · Converge] Explain the consequences of nsec import.** Both platforms validate imports and report errors, but neither confirms replacement: iOS shows only a Lightning-address footer with no confirmation step; Android shows a bare text field. **Done when:** both state that importing replaces the current custom identity and affects the Lightning address and Nostr apps/messages before confirmation, while keeping validation errors user-facing.

- [x] **[P0 · Converge] Make every identity-replacement warning complete.** Current generate/reset warnings split consequences between platforms, while import and signer-change paths do not consistently confirm replacement. **Done when:** generate, import, reset, and signer-change paths warn as applicable that the Lightning address changes, Nostr apps/messages use a different identity, and the old key is replaced before destructive confirmation.

- [x] **[P2 · iOS → Android] Give key generation native destructive semantics.** Android’s Generate action is visually neutral even though it replaces an identity; iOS uses a destructive confirmation role. **Done when:** Android uses the platform’s destructive semantic role and accessible announcement for the replacement action. It need not copy iOS styling.

- [x] **[P2 · iOS → Android] Add the relay-purpose explanation.** iOS explains that relays synchronize npub.cash-compatible data and backups; Android lists relays without that context. **Done when:** Android explains why changing the relay list affects wallet features.

- [x] **[P1 · Android] Rebuild the Nostr screen on the shared settings recipe.** Android led with a segmented signer picker, two raw `npub`/`hex` inspector rows, an on-screen masked nsec, and five stacked full-width buttons; every sibling settings screen already used `SectionHeader` + `KeyCard` + plain rows + footer. **Done when:** the Nostr screen reads as a sibling of Locked Ecash and of iOS's Nostr screen while staying Material 3.

- [x] **[P0 · Android] Validate relay input instead of failing silently.** `SettingsManager.addRelay` accepted anything and no-opped on invalid or duplicate values, so the Add-relay dialog's error branch was unreachable — typing a bad URL closed the dialog and did nothing. **Done when:** Android requires a `ws://`/`wss://` scheme, rejects duplicates case-insensitively, and shows iOS's wording for both.

- [x] **[P1 · Android] Let a removed relay stay removed.** `SettingsStore.nostrRelays` fell back to the defaults whenever the stored list was empty, so removing the last relay silently restored all three. **Done when:** defaults seed only when the key has never been written, an emptied list persists, and the screen explains which features are off until a relay is added.

- [x] **[P2 · Android] Give the Nostr surface one destructive vocabulary.** Generate used `DestructiveTextButton`, Reset used raw error-coloured text, and Switch was styled neutrally, while the on-screen Generate trigger was the neutral primary CTA. **Done when:** every identity-replacement confirmation uses the same destructive control and the triggers are plain rows.

- [x] **[P2 · Android] Stop announcing copy affordances as "Edit".** `InspectorRow(editable = true)` drew a pencil labelled "Edit npub" for tap-to-copy on the Nostr screen and "Edit Mint" for a picker on Wallet Connect. **Done when:** copy targets read as copy and pickers read as navigation.

- [x] **[Android · Divergence] Confirm before discarding a custom relay list.** *Reset to default relays* asks for confirmation when the current list holds a relay the defaults don't; single-relay removal stays instant. iOS confirms neither. Deliberate: reset is the only relay action that can destroy several custom entries at once.

- [x] **[P2 · iOS] Remove the unreachable "Switch Nostr Key?" confirmation.** `switchSignerType(to:)` always short-circuited to the generate or reset alert, so `pendingSignerType` was never set and the alert was dead code. **Done when:** iOS drops the alert and its warning string; Android keeps its equivalent, where a partially-restored state can still reach the switch path.

- [x] **[P1 · iOS] Make a failed nsec import visible.** `importNsec()` only closed the sheet on success and wrote the error to state rendered *behind* the still-open sheet, so a bech32 decode failure looked like nothing happened. **Done when:** the import sheet renders its own failure.

- [x] **[P2 · iOS] Move the import sheet onto the single-canvas recipe.** `ImportNsecSheet` was the last `Form`-based screen in an otherwise single-canvas Nostr flow. **Done when:** it uses the same section groups, glass field, and footer as the relay and P2PK import surfaces.

### Settings — Wallet Connect and locked-ecash keys

- [x] **[P2 · iOS → Android] Complete the reset-connection recovery warning.** Android already says paired apps will stop working; iOS also explains that access remains broken until the new code is shared. **Done when:** Android states both the disruption and the recovery required before reset.

- [x] **[P1 · Android → iOS] Save a device-key nickname without requiring keyboard Submit.** Android persists each edit; iOS can lose the rename when the user navigates back. **Done when:** iOS saves on change, focus loss, or view disappearance and does not require a hidden keyboard-specific action.

- [ ] **[P2 · Converge] Use complete P2PK import consequence copy.** iOS explains that an imported key can claim locked ecash; Android explains that it is device-only and absent from the seed backup. **Done when:** both state both facts before import.

### Cross-cutting copy, feedback, and accessibility

- [ ] **[P2 · Android → iOS] Describe every accepted input in the default scanner prompt.** iOS omits Lightning invoice even though it accepts one. **Done when:** each platform’s prompt accurately describes the categories accepted by that platform, including Cashu token/request, Lightning invoice, and Bitcoin address where supported. Exact enumeration and sentence structure may remain native.

- [ ] **[P1 · Converge] Standardize mint identity without hiding the trust boundary.** The apps alternate among friendly name, full URL, host, and shortened URL; friendly names are mint-reported and can collide. **Done when:** compact low-risk surfaces use friendly name with normalized-host fallback; payment confirmations and receipts show friendly name plus normalized host; compact lists may omit scheme/trailing slash; and copy, share, and detail always preserve the full URL.

- [x] **[P2 · Converge] Standardize zero-fee wording by meaning.** The apps alternate among “Free,” “No fee,” and “0 sat” for different concepts. **Done when:** shared copy guidance distinguishes a prospective user charge from an accounting value, and equivalent contexts communicate the same meaning. Platform-native wording may differ.

- [x] **[P2 · Converge] Standardize success language by context.** History rows and live confirmations are now semantically equivalent across platforms; the remaining gap was Android’s internal inconsistency between “Payment Received!” (Lightning receive) and “Payment received” (other receive flows); since 2026-12-19 Android says “Payment received” and iOS “Payment Received” on every receive terminal. **Done when:** shared copy guidance defines the semantic distinction and both platforms use equivalent language within each context; exact capitalization and punctuation need not match.

- [x] **[P2 · Android → iOS] Advertise QR context actions to assistive technology.** Android’s shared QR card announces long-press Copy/Share options; iOS’s base QR view can omit actionable context. **Done when:** every actionable iOS QR exposes native accessibility actions or an accurate hint; non-actionable QR views do not promise unavailable actions.

- [ ] **[P2 · Converge] Acknowledge copy success consistently and accessibly.** Some actions change text, some show a check, and some rely on system clipboard feedback. **Done when:** comparable copy actions receive an unambiguous acknowledgement within each platform, assistive technology is notified, and repeated actions cannot produce contradictory state. Visual form and reset timing remain platform-native.

### Savings and Spending: the on-chain wallet (BDK) next to ecash

Contract: [onchain-wallet.md](onchain-wallet.md). Implemented on both platforms at the same time (2026-12-10); each item is complete once verified on both.

- [x] **[P0 · Converge] One rail architecture with BDK isolated.** `PaymentPrivacy`, `PaymentRail` (with `quote`/`pay`) and `ReceivingRail`, `PaymentRailRegistry`, `PaymentRouter`, `CashuPaymentRail`, `OnchainWalletService` and its only BDK adapter, with a guard test against BDK imports elsewhere. **Android:** done (`Core/Rails/`, `BdkImportGuardTest`). **iOS:** done (2026-12-11).

- [x] **[P0 · Converge] Routing contract (§7): quote-based rails, `PaymentRouter.plan`, Send on the router.** Every rail implements `canPay`, `quote` (`quoted` / `unaffordable` / `failed`) and `pay` (settled / pending / failed); the ecash rail wraps today's melt quote and melt unchanged. `plan` quotes every candidate concurrently, orders by preference then total cost, never switches Spending to Savings automatically, moves to Spending when Savings can't pay, and hides, enables or disables the source list (a source that can't pay is listed, disabled, with its reason); Send renders the selected quote through the rail's own review and pays with `router.pay`, for every melt destination (Bitcoin address, BOLT11, BOLT12, Lightning address). A guard test fails if a Send screen references the on-chain rail or BDK. **Android:** done (`RouteDecision`, `PaymentRouter`, `ui/rails/RailReview`; `PaymentRoutingVectorsTest` passes every `routing` vector of `CI/fixtures/payment-routing-vectors.json`, plus `PaymentRouterTest`, `CashuPaymentRailTest`, `RouteSourcesTest`, `SendRailGuardTest`). **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] Remembered source per direction.** `sendPrivacyPreference` and `receivePrivacyPreference`, both Spending by default and migrated from `privatePaymentsDefault`; a pick in the source list changes only the current payment and is saved when Send submits it, or when Receive's shown address is copied, shared or paid; Settings → Savings → Defaults has "Pay from" and "Receive to", each Spending or Savings (iOS `Picker` `.menu`; Android `ListItem` opening a single-choice `AlertDialog`). **Android:** done (`PrivacyPreferences`, `PrivacyPreferenceAndDetectionTest`, `PrivacyPreferencesInstrumentedTest`). **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] Route row and source list instead of the Private switch (§1).** Send review (Bitcoin address) has a "From" route row, Receive (Bitcoin address) a "To" route row under the QR: "Spending · <mint>" or "Savings", chevron, in the same row component as the other detail rows; TalkBack/VoiceOver label "Pay from, Spending, <mint>" / "Receive to, Savings" with the hint (Android: the action "show where this payment can come from / can go"). Tapping opens the native source list (iOS sheet with an inset-grouped `List`, medium detent; Android `ModalBottomSheet` with `ListItem`s) titled "Pay from" / "Receive to": each mint that can pay (receive) on-chain, then Savings, with the tradeoff and balance as supporting text, the fee only from a real quote, a check on the selected row, and an unaffordable or failed source listed, disabled, with its reason. Picking re-plans this payment only. One source: named, no chevron, inert. Not shown for Lightning, ecash, while Savings is unavailable, or for a non-sat unit. No user-facing text says "Private" (Android: `NoPrivateCopyGuardTest`). **Android:** done (`ui/rails/RouteSources.kt`: `RouteRow`, `SourceListSheet`, `sendRouteSources`, `receiveRouteSources`; `RouteSourcesTest`, `NoPrivateCopyGuardTest`, instrumented `BitcoinAddressLayoutStabilityTest`, run and passing on an API 36 emulator). **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] One look for both sources (§8).** Send review for a Bitcoin address has one anatomy at one height for both sources: compact hero, then From (route row) / Speed / Network fee / Total / Coins or Mint always present in that order, one reserved note line, and "Send <amount>"; the mint's Speed tiers come from its on-chain melt `fee_options` (`estimated_blocks` ≤ 2 Fast, ≤ 12 Normal, else Slow; unoffered tiers disabled; the chosen tier picks the option); the last row is "Coins" ("Automatic" / "N coins", chevron to coin control) for Savings or "Mint" (the mint's name, no chevron; chosen in the source list) for Spending; re-quotes show pending rows at their final height, never a spinner face; values cross-fade. The amount step has one "N available · Max" line; the status face reads "Bitcoin sent" for both with Amount, To, Network fee, Total, From ("Spending · <mint>" / "Savings"), then Savings' transaction ID and explorer. Receive shows QR, the To route row, Address, Amount ("Any amount"), explorer and "Copy address" both ways, with the mint's Created and Details behind ⋯, and picking a source cross-fades in place. **Android:** done (`BitcoinAddressReview`, `BitcoinAddressReceiveFace`, `MintOnchainFeeTiers`; `MintOnchainFeeTiersTest`, `BitcoinReviewModelTest`, `BitcoinSendDetailsTest`, and the instrumented `BitcoinAddressLayoutStabilityTest`, which picks the other source through the list on Send review and Receive and checks height and every row within 1 dp, the list's rows and height in both states, and disabled rows' reasons; run and passing). History's receipt for a mint on-chain withdrawal and a wallet send shares the title and rows (Amount, To, Network fee, Total, From, Status, Date, then the source's extras). Without Savings, Android's Bitcoin review keeps the mint picker on the Mint row (more than one mint) and Receive's To row names the mint, inert. **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] Quiet review and one choice sheet (§9).** Send review for a Bitcoin address is four rows on both platforms (From or Mint, Arrives, Network fee, Total) with no segmented control, Custom link or Coins / Mint row. Arrives opens the Speed sheet (speeds fastest first with the wallet's rate or the mint's reserve, then Custom and Coins for Savings). Source list and Speed share one content-fit choice sheet; the source row's supporting line is "N available · fee …" and the trade-off is one footnote. The status screen's To row uses the 8…6 cut. Both platforms quote the mint's cheapest option at the picked speed. **iOS:** done (2026-12-12). **Android:** done (2026-12-12).

- [x] **[P0 · Converge] The mint learns a destination only when it pays it (§7 step 2).** While the ecash rail isn't selected it is evaluated from its balance (amount ≤ spendable → quoted with an unknown fee, else unaffordable) and never asked; only the selected rail fetches a real quote, and picking the mint in the source list fetches it then, rows pending at the same height. The on-chain rail always quotes. **Android:** done (`PaymentRail.estimate`, `PaymentRouter.resolve`, `RoutePrivacyTest`; the routing vectors pass unchanged). **iOS:** done (2026-12-11).

- [x] **[P0 · Converge] Network read from the mint, not its hostname.** Each on-chain mint's network comes from the address of one of its on-chain mint quotes (an unpaid one reused as Receive does, otherwise a new one), checksum-validated, with the host splitting only testnet from signet; it is cached per mint URL (wallet-scoped) and, until known, that mint doesn't turn the rail on. The user override, the debug force switch and "funds are never hidden" still apply. **Android:** done (`OnchainNetwork.detect`, `OnchainMintNetworkDetector`, `settings.onchain.mintNetworks`; `PaymentRoutingVectorsTest` passes every `network` vector). A quote created only for detection is a probe (`settings.onchain.probeQuoteIds`, wallet-scoped): never in History, pending payments or deposit polling until Receive shows its address. The mint's own calls that name a network (the BIP353 melt quote) use the detected network, the hostname only before detection (`OnchainNetwork.forMintCalls`). **iOS:** done (2026-12-11).

- [x] **[P0 · Converge] Automatic availability and no dead control.** The rail turns on when a mint advertises `onchain`, stays on while its wallet holds funds or history, and is absent (no route row, no Savings settings, no chain-server traffic) otherwise; with one source the route row names it without a chevron. **Android:** done, unit tested (`OnchainRailActivationTest`, `PaymentRouterTest`, `OnchainPaymentRailTest`). **iOS:** done (2026-12-11).

- [ ] **[P0 · Converge] Same seed, BIP84, per-network database, reset and restore.** First receive and change addresses match the BIP84 vector; the descriptor export has no private key; reset deletes the BDK files; a restored seed full scans. **Android:** BDK files live in the wallet directory (`onchain/bdk-<network>.sqlite`), so reset deletes them and a restore's replacement moves them; the vector and export run as instrumented tests (`BdkOnchainWalletServiceInstrumentedTest`). **Done when:** iOS passes the vector and export tests.

- [x] **[P1 · Converge] Send Review from Savings.** Slow / Normal / Fast with arrival hints, the rate and the computed fee (and fiat), Custom sat/vB, Total (fee and Total visible without scrolling on a phone-size screen at the default font scale), a BIP21 amount pre-filling the editable amount step (and the "To" row showing the shortened address, not the URI), an on-chain shortfall on the amount step that blocks Continue only when no candidate rail can afford the amount (otherwise the note "Not enough in Savings. N sat available" and review's route row let the user pay from Spending), Speed up settling to "Already confirmed" once the payment confirms while the sheet is open, Coins (coin control, frozen coins disabled), Send max draining the rail, the insufficient-funds message on the amount with Send disabled, and "Sent on-chain" with "View in block explorer". **Android:** done. **iOS:** done (2026-12-10, verified on mutinynet).

- [x] **[P1 · Converge] Receive to Savings.** "On-chain address" is offered whenever Savings is available; the To route row's "Receive to" list swaps the mint's deposit address (Spending · <mint>) and the wallet's own next unused address (Savings) (BIP21 with an amount when one is entered); Copy and Share act on what is shown. **Android:** done; Android's on-chain receive is amountless, so the BIP21 amount path is exercised only in unit tests. **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] One balance, one history.** Home adds confirmed plus own unconfirmed change; incoming unconfirmed shows as a pending row; rows read "Bitcoin received" / "Bitcoin sent", the same titles as the mint's on-chain deposits and withdrawals (one wallet, one vocabulary; the source shows only in the detail's From (sent) / To (received) row, "Spending · <mint>" or "Savings"), with "Pending" until the first confirmation, then the date (the count is only in the receipt); the detail shows From/To Savings, Fee (when paid), Fee rate, Status with confirmations, Block height, Transaction ID, explorer and Speed up; no receipt has a "Private" row; once Savings exists the Home balance's spoken value adds "Spending N sats, Savings M sats" (no second visible balance; Android `HomeBalance.sourceSplitSpoken`); a new incoming transaction plays Home's arrival haptic. **Android:** done (`UnifiedWallet`, `UnifiedWalletTest`). **iOS:** done (2026-12-11).

- [x] **[P0 · Converge] Never pay twice after an unclear broadcast.** The signed transaction is recorded as unconfirmed before it is broadcast, so its coins can't fund another payment; any failure other than a refusal the server confirms (it answered 4xx / an Electrum error and doesn't have the txid) is "possibly sent": the UI shows a pending face with no "Try again", checks by txid and resends the same transaction, and coins are released only on a confirmed refusal. **Android:** done (`OnchainBroadcastPolicy`, `BdkOnchainWalletService.confirmBroadcast`, `RailPaymentResult.Pending(PossiblySent)` rechecked through `PaymentRouter.recheck`, `SendStatus.Unconfirmed`; `OnchainSendSafetyTest`, `BdkOnchainSendSafetyInstrumentedTest`). **iOS:** done (2026-12-11).

- [x] **[P0 · Converge] Sign exactly what was reviewed.** The quote records its inputs (the drained set for Send max); Send rebuilds with exactly those coins and refuses (nothing signed) if the fee grew or the amount changed; a quote whose coins were already spent can't be sent again; one send at a time, and a second tap is ignored; the success rows show what was broadcast. **Android:** done (`OnchainSendGuard`, `RailSendQuote.inputs`). **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] Unconfirmed coins from others are never spent.** Automatic selection and Send max exclude unconfirmed outputs on the receive keychain (BDK `untrustedPending`); own unconfirmed change stays spendable; coin control shows them disabled ("Spendable once confirmed"). **Android:** done (`OnchainCoinPolicy`). **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] Funds on another network are never hidden.** A network whose wallet held a balance at its last sync is preferred over an on-chain mint on another network; with no mint, a funded network comes before one with only history; the user's network override still wins. **Android:** done (`OnchainRailActivation`, `settings.onchain.fundedNetworks`). **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] Frozen coins survive a rescan; transient I/O never deletes the wallet.** Rescan carries locked outpoints into the rebuilt database; only an invalid or mismatched changeset rebuilds it, a persistence error is reported and the file kept. **Android:** done. **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] Speed up works with flat fee estimates.** Every option is at least the original rate + 1 sat/vB, Custom refuses lower rates, and BDK's fee-too-low and the network's refusal read in plain language ("Choose at least N sat/vB", "Your payment is still on its way"). **Android:** done (`FeeRateRules`, `FeeTierRates.forSpeedUp`). **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] No invented fee rates.** Before estimates load the fee is a pending skeleton and no rate shows; when they fail or the server has none, standard rates are used with a note saying so. **Android:** done (`FeeTierRates.isFallback`, `feeRatesNote`). **iOS:** done (2026-12-11).

- [x] **[P2 · Converge] Debug builds accept a local cleartext test mint.** `http://` on localhost / 127.0.0.1 / 10.0.2.2 is accepted in debug builds (Add mint and onboarding's first mint); release builds stay HTTPS-only. **Android:** done (`UiRuntimePolicy.production`, `UiRuntimePolicyTest`). **iOS:** done (2026-12-11).

- [x] **[P1 · Converge] Settings → Savings.** Listed as "Savings" with "Your own Bitcoin: server, coins, backup"; Savings balance, Defaults ("Pay from", "Receive to"; footer "Spending pays through your mint. Savings uses your own Bitcoin; its payments are public on the Bitcoin network. You can change it on each payment."), Server (Esplora or Electrum, Test connection, privacy footer), Coins with freeze, Export public descriptor, Advanced (network override, Rescan), and the debug-only "Use on-chain without an on-chain mint" with a network picker. **Android:** done. **iOS:** done (2026-12-11).

- [ ] **[P1 · Converge] Manual end-to-end on Mutinynet.** Receive to the own address, send, speed up, freeze, export, and Spending / Savings on the same bc1 address against a local `cdk-mintd` on signet. **Done when:** run and recorded on both platforms (not yet run on Android).

## Product decision

- [ ] **[P1 · Product decision] Decide whether startup pending-token checks are independent.** Android exposes separate startup and ongoing sent-token preferences, but its startup runtime currently requires both; iOS uses the sent-token setting for both behaviors. **Decision is closed when:** product documents either one combined rule or two genuinely independent rules, Android’s runtime matches it, and iOS exposes the same model.

## Optional, non-blocking polish

These items may improve efficiency or discoverability but are not required for functional parity and should not block a parity release.

- [ ] **[Optional · Converge] Offer direct switch-mint recovery for applicable failures.** Both platforms effectively ship the same retry-then-mint-row path today: iOS wires a “Choose another mint” failure action, but it is gated to the confirmation step and unreachable from the failure screen. **Done when:** a failure another mint can resolve offers a one-step switch that preserves quote context.

- [ ] **[Optional · iOS → Android] Include the History query in the no-results message.** **Done when:** the empty state safely repeats the active query without making the message noisy.

- [ ] **[Optional · Android → iOS] Use filter-specific History empty-state titles.** **Done when:** the empty state names Pending or Completed when that context is more helpful than the existing generic title.

- [ ] **[Optional · iOS → Android] Open an ordinary unclaimed token directly in claim review.** The current two-step route is functionally complete. **Done when:** tapping the row opens claim review and a secondary route preserves access to transaction details.

- [ ] **[Optional · iOS → Android] Add Share mint to top actions.** Copy already covers the required data-access outcome. **Done when:** a clearly labeled action sends the full URL to the native Android share sheet.

- [ ] **[Optional · iOS → Android] Show the Lightning-address last-check time.** **Done when:** a relative timestamp updates after manual or automatic checks and has an accessible full-date value where useful.

- [ ] **[Optional · Android → iOS] Add a persistent visible Copy Lightning address action.** iOS already provides QR, Share, and context-menu access. **Done when:** discoverability evidence supports another control and the added action copies the full address with accessible confirmation.

- [x] **[Optional · Android → iOS] Expose the Nostr public-key hex in an advanced view.** **Done when:** the full value is copyable without displacing npub as the primary identity or cluttering the normal surface.

- [x] **[Optional · iOS → Android] Add Copy to relay rows.** Native text selection or another existing route may already be sufficient. **Done when:** the action copies the full relay URL and acknowledges success accessibly.

## Related non-parity follow-ups

These are important, but they belong in dedicated security/privacy, design-system, or style/tooling backlogs rather than the release parity gate.

- [x] **[P0 · Security/privacy] Audit crash-report data and narrow the displayed privacy promise.** **Done when:** captures and breadcrumbs are inventoried on both platforms, sensitive wallet payloads are sanitized, redaction is tested, and displayed promises are limited to guarantees the implementation enforces.

- [ ] **[P2 · Design system] Define an accessible currency-row avatar rule.** **Done when:** the design system documents a neutral currency code or monogram rule instead of country flags or ambiguous symbols, while retaining ISO code and localized currency name in text.

- [ ] **[P2 · Style/tooling] Define and lint one in-progress ellipsis rule per platform.** **Done when:** each platform’s copy/style system has a documented, automatically checked typography rule; cross-platform glyph identity is not required.

- [ ] **[P1 · Design system] Unify the inline-error surface across platforms.** The two apps render in-context errors through components that disagree on severity count (Android 4, iOS 3), `error` glyph (outlined circle vs filled triangle), `tinted` default (true vs false), and row alignment — and iOS ships a second surface, `ErrorBannerView`, with no Android counterpart. 12 Android and 8 iOS visual variants in total. **Done when:** one severity vocabulary and one glyph table are shared, iOS collapses to a single notice surface, and the hand-rolled variants named in `inline-error-audit.md` §4 route through the component. See [inline-error-audit.md](inline-error-audit.md).

- [ ] **[P2 · Design system] Retire the hand-rolled inline errors.** Highest priority: `SendView.swift:294` (`sendInputNotice`, a clone of the shared component that drops the VoiceOver severity prefix), the two scanner overlays, and `SendEcashScreen.kt:957` (bare red text under an already-`isError` field). **Done when:** no screen renders raw error-coloured text, which is the contract `InlineNotice`'s own KDoc already claims.


- [x] **[P2 · iOS → Android] Animate restore progress in shared restore components.** Material motion animates per-mint state changes and the recovered total, preserves trailing alignment, and can be interrupted. Reduced motion replaces values immediately. **Verification:** Native interruption and reduced-motion regressions, Android unit/lint/build checks, and local transition-recording review passed.

## Completed and verified in the baseline

- [x] **[P1 · iOS → Android] Surface wallet startup failures on onboarding.** Android presents initialization failures with user-facing recovery.

- [x] **[P1 · iOS → Android] Validate a custom first-mint URL before staging it.** Android uses the shared validator and keeps malformed-host feedback visible until input changes.

- [x] **[P2 · iOS → Android] Collapse the hidden seed phrase into one accessibility action.** TalkBack exposes one reveal control while hidden and the ordered words only after reveal.

- [x] **[P1 · iOS → Android] Translate per-mint restore failures into wallet-facing copy.** Android preserves Retry and does not expose CDK/FFI implementation text.
