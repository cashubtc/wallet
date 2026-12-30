---
name: Cashu Wallet
description: Privacy-first iOS wallet for Cashu ecash (incl. NUT-18 Cashu Requests over Nostr), Lightning (BOLT11 + BOLT12), on-chain Bitcoin, and NFC.
colors:
  accent-ink: "#000000"
  primary-text: "#000000"
  secondary-text: "#3C3C434D"
  separator-hair: "#3C3C4349"
  surface: "#FFFFFF"
  state-confirmed: "#34C759"
  state-pending: "#FF9500"
  state-error: "#FF3B30"
  selection-tint: "#0000001F"
  pending-tint: "#FF95001A"
  error-tint: "#FF3B302E"
typography:
  # Reified in ios/CashuWallet/DesignSystem/CashuTextRole.swift and
  # android .../ui/theme/Type.kt. Sizes are iOS pt at the default text size;
  # tracking is em, resolved against the live size. See DESIGN.md section 3.
  amountHero:
    fontSize: "64px"
    fontWeight: 600
    lineHeight: 1.1
    letterSpacing: "-0.015em"
    fontFeature: "tnum"
  amountConfirm:
    fontSize: "48px"
    fontWeight: 600
    lineHeight: 1.1
    letterSpacing: "-0.01em"
    fontFeature: "tnum"
  amountCompact:
    fontSize: "36px"
    fontWeight: 600
    lineHeight: 1.15
    fontFeature: "tnum"
  amountRow:
    fontSize: "17px"
    fontWeight: 500
    lineHeight: 1.29
    fontFeature: "tnum"
  title:
    fontSize: "28px"
    fontWeight: 600
    lineHeight: 1.14
  title3:
    fontSize: "20px"
    fontWeight: 500
    lineHeight: 1.2
  bodyEmphasis:
    fontSize: "17px"
    fontWeight: 600
    lineHeight: 1.29
  body:
    fontSize: "17px"
    fontWeight: 400
    lineHeight: 1.29
  textLink:
    fontSize: "15px"
    fontWeight: 500
    lineHeight: 1.3
  metadata:
    fontSize: "13px"
    fontWeight: 400
    lineHeight: 1.31
  caption:
    fontSize: "12px"
    fontWeight: 400
    lineHeight: 1.33
  overline:
    fontSize: "12px"
    fontWeight: 600
    lineHeight: 1.33
    letterSpacing: "0.06em"
    textTransform: "uppercase"
  monoCaption:
    fontFamily: "SF Mono, ui-monospace, Menlo, monospace"
    fontSize: "11px"
    fontWeight: 400
    lineHeight: 1.36
rounded:
  hairline: "8px"
  card: "12px"
  surface: "14px"
  large: "20px"
  capsule: "9999px"
spacing:
  micro: "4px"
  tight: "6px"
  snug: "8px"
  default: "12px"
  comfortable: "16px"
  loose: "20px"
  section: "24px"
  page: "28px"
components:
  button-glass:
    backgroundColor: "{colors.selection-tint}"
    textColor: "{colors.primary-text}"
    rounded: "{rounded.capsule}"
    padding: "18px 24px"
    typography: "{typography.body-emphasis}"
  button-utility:
    backgroundColor: "transparent"
    textColor: "{colors.secondary-text}"
    rounded: "{rounded.capsule}"
    padding: "6px 16px"
    typography: "{typography.caption}"
  row-history:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.primary-text}"
    padding: "12px 16px"
    typography: "{typography.body-emphasis}"
  badge-pending:
    backgroundColor: "{colors.pending-tint}"
    textColor: "{colors.state-pending}"
    rounded: "{rounded.capsule}"
    padding: "4px 8px"
    typography: "{typography.caption-emphasis}"
  badge-confirmed:
    backgroundColor: "transparent"
    textColor: "{colors.state-confirmed}"
    rounded: "{rounded.capsule}"
    padding: "4px 8px"
    typography: "{typography.caption-emphasis}"
  transaction-icon:
    backgroundColor: "Color(.secondarySystemFill)"
    textColor: "{colors.secondary-text}"
    rounded: "circle"
    iconSymbol: "arrow.down (incoming) / arrow.up (outgoing)"
    iconSize: "16px"
    note: "Leading 36x36 history-row glyph (TransactionIcon). Pure directional arrow, always muted; direction is the arrow's orientation, never colour. The primary amount carries state: green +amount for completed incoming, unsigned .primary for completed outgoing, .secondary for pending/expired. Carve-out: supersedes the prior kind-glyph + corner directional badge model."
  row-inspector-editable:
    backgroundColor: "the grouped box: iOS Color(.tertiarySystemFill); Android surfaceContainer, surfaceContainerHighest on a sheet's grey"
    textColor: "{colors.primary-text}"
    secondaryTextColor: "{colors.secondary-text}"
    padding: "12px 16px"
    typography: "iOS footnote / Android bodyMedium"
    trailingHintSymbol: "pencil"
    leadingSymbol: null
    note: "Cashu Request detail. Label + value only, no leading field icon (Iconless-Row Rule). Tap opens a medium-detent sub-sheet."
  divider-canvas:
    backgroundColor: "{colors.separator-hair}"
    height: "0.5px"
---

# Design System: Cashu Wallet

## 1. Overview

**Creative North Star: "The System Utility"**

Cashu Wallet should feel like one of Apple's own first-party apps — Wallet, Notes,
Find My, Health — quietly slotted into iOS rather than painted on top of it. The
target sensation when a user picks it up for the first time: "this is the wallet
Apple would have shipped if Apple shipped ecash." Identity is deliberately absent,
because the identity *is* "behaves correctly on iPhone."

The system commits to native materials, native typography, native motion, and the
native semantic palette. Liquid Glass on iOS 26+ is the single concession to the
current OS generation; below 26, the same surfaces fall back to system materials
(`.thinMaterial`, `.quaternary`) without losing structural intent. Colour is
reserved for state, never for brand. Numbers get the typographic care of a
chronograph face. Pending values stay quiet; only confirmed values are allowed
green.

- **Where content scrolls under fixed buttons or a bar, the system's scroll edge
  effect shows it running on behind them.** On iOS 26 and later, pinned buttons
  over scrolling content go in `safeAreaBar(edge: .bottom)` with
  `.scrollEdgeEffectStyle(.soft, for: .bottom)` (`PayFlowScaffold`), not the
  automatic style, which laid a grey band behind the buttons in dark mode; tab and
  navigation bars apply the effect themselves, so a mask must never stop content
  at a system bar's edge (`scrollEdgeFade(underTabBar:)`). The app's own
  `scrollEdgeFade` is only the fallback below iOS 26. The soft edge is kept even
  at the largest text sizes, where the details behind the buttons can meet the
  "Receive Later" label.
  Why: with the soft edge you can see there is more to scroll; a fade above the
  buttons only hints at it. Android has no such effect and uses Material's own
  signs instead (`docs/android/DESIGN-ANDROID.md`, the charter).
  <!-- 2026-12-04: "with the app's own fade you can't see that there is more info under to scroll? with Apple's soft edge you can? that seems better to me"; "I agree Apple soft edge is the way to go"; earlier "ideally using the iOS native fade if we have it" -->
- **Scrolled to the end, the last line stops 24 pt short of the buttons.** Content
  that scrolls under fixed buttons ends with 24 pt of room after its last line
  (`PayFlowScaffold.endRoom`), on every pay screen, so a New mint note at the end
  doesn't sit on Receive. While the content is still scrolled under the buttons,
  nothing changes. Android uses the same 24 dp (`spacing.section`), only once its
  page scrolls; a page that fits is unchanged.
  Why: with no room, the last line sat right on top of the button, which looked
  sloppy.
  <!-- 2026-12-04: "the text is too close to the receive button. it just looks a bit sloppy. i think we should make more breathing room when the user scrolls up"; chose 24 pt from 16, 24 and 32 shown side by side; every pay screen, and Android to match -->

What this system explicitly rejects, pulled verbatim from docs/product/PRODUCT.md:

- Gamified crypto consumer apps (MetaMask, Coinbase Wallet, Trust Wallet)
- Hero-metric SaaS dashboards
- Neon-on-black "crypto default" aesthetic
- Heavy custom branding (mascots, illustrated empty states, signature gradients)

**Key Characteristics:**

- Semantic-only palette. Zero custom color extensions. `Color.primary`,
  `Color.secondary`, `Color.accentColor` plus three state hues (green, orange, red).
- Inverted-ink `AccentColor`: pure black in light mode, pure white in dark mode.
  Pure black/white appears here, in scanner overlays, and inside QR codes only.
- One sans family: San Francisco at native iOS text styles. No display pairings,
  no custom fonts, no fluid clamps.
- Liquid Glass on iOS 26+ for primary interactive surfaces. Quiet fallbacks below.
- Hairline `CanvasDivider` (0.5pt at `Color(.separator)`) where a single-canvas
  detail needs separation. Home and History activity rows use spacing alone.
  No card stacks, no nested containers — with three narrow, documented
  exceptions: the seed cards (The Seed Card Exception, §5), the one grouped
  box that holds a screen's detail rows (The Grouped-Rows Rule, §5), and the
  card for the one phone Nearby found (`nearby-pairing.md`, Discover).
- Motion is exponential ease-out, in the 180–350ms range. Eight named animations
  carry the full vocabulary: row stagger, badge symbol-replace, chooser cascade,
  press feedback, sheet cross-fade (in-sheet flow swap), payment-received
  celebration, active progress, and route swap. Nothing decorative beyond that.
- One inspector pattern for editable detail rows (Cashu Request → Mint, Amount):
  secondary label + trailing value (regular weight, adaptive wrapping) + trailing
  `pencil` hint glyph. Tap opens a `.medium`-detent sub-sheet rather than pushing
  a screen. No leading field icon — see The Iconless-Row Rule, §5.
  *(2026-12-20)* An editable row with nothing set reads as what it does, not
  as a value: "Set an amount", "Add a description" or "Choose a mint" in the
  row's label position, in the primary colour, with the pencil and no value.
  "Any amount" or "None" told someone who doesn't know requests nothing. Once
  set, the row is label, value and pencil again. A row that can't be edited
  right now keeps "Any amount" or "Any mint" as a plain value.

### Payment flow consistency

- Full-height payment screens and Discover mints use the app canvas in both
  themes: white in light mode and black in dark mode. Compact Send, Receive,
  Add Mint, and content-fitting History sheets retain their elevated surface.
- Every completed payment uses the shared large amount hero. Unit words such
  as `sat` are vertically centered beside the numerals. Simple BOLT11 received
  receipts omit Mint; applicable send receipts retain mint and settled fees.
- Done is secondary. Cashu Request Pay is also secondary. Lightning Address
  keeps secondary Copy and primary Share under the QR, with a truncated address
  underneath the code. Its complete white QR card is at most 280pt/dp on both
  platforms, including padding, and shrinks to fit narrow windows.
- Mint selection uses the same centered, muted From/To treatment beside the
  amount context across entry and confirmation routes. Outgoing entry retains
  a separate available-balance line and Max. Single-mint wallets have no picker
  chevron. The identity and Max retain native touch targets.
- *Transfer is the exception (2026-09-30).* Moving ecash between two held mints
  has no outside party: both ends are the user's own mints and choosing between
  them is the point of the screen. The amount hero stays on top; beneath it a
  route block stacks a From row and a To row, each with the mint's name and
  balance (2026-10-01: no avatar; the slot reads as three left-aligned lines,
  caption, name, balance), split by one hairline that carries the swap control. Top is always
  From. The available line and Max belong to the From slot, not to a mint, so
  they stay put when the mints trade places. *(2026-10-01: Transfer drops the
  Max button; the source's balance is the control, and tapping it fills the
  maximum. Both balances are bare secondary numbers, no "available" or
  "Balance"; screen readers hear the words. Send keeps its Max.)*
  *(2026-10-18: Max is back, at the end of the source's balance line as on
  Send; the balance is a plain number again, not a control. At large text Max
  drops under the balance. Once used it reads "Using Max", dimmed, until the
  amount changes, which says why the amount came out under the balance.)* No
  fill, card or pill. With exactly
  two mints the rows have no chevron and the swap control is the only way to
  change the pair. *(2026-10-18: with three or more mints the chevron follows
  the mint's name, as on Send's "From {mint}", rather than sitting at the
  trailing edge, where it crowded Max on the line below.)* *(2026-10-18: the
  balance line and Max belong to the mint, not to the slot. On a swap they
  change with the mint's name (§6 animation 8); only the caption stays with
  the slot.)* `MintTransferRouteView` (iOS) / `MintTransferRouteBlock` (Android).
  *(2026-10-01: each slot carries a visible footnote / labelMedium caption,
  "From" and "To", that stays with the slot when the mints trade places, so the
  direction is read from words rather than from the glyph. The destination's
  line is its balance alone, with no preview of the balance after the
  transfer. A problem with a mint (it
  can't send or receive over Lightning, or its balance can't cover the fee) is
  said on that mint's line after its balance, in red words with no glyph; the
  note under the amount is for the amount only. *(2026-12-04: a mint's problem
  is a caution, so its words are the caution's, the label's ink in light mode
  and orange in dark, not red; see Pending Orange.)* *(2026-10-18: that note takes
  the conversion line under the amount, as Family does: red words for a
  problem, secondary for information, never a glyph. 2026-12-04: red for an
  error only; a caution is the label's ink in light mode and orange in dark. The line is already
  there, so the note costs no room and the amount never moves when one
  appears; with no price to show, the line is held empty. It is never
  truncated: a note that wraps at a larger text size takes its extra lines
  from the amount, which steps down its ladder instead of meeting the mints.
  Where even the compact amount and both mints no longer fit above the pad
  (iOS from xxLarge, Android from 1.3× text, the app's usual cut-over; it
  was 1.5× until 2026-10-18), they scroll instead,
  and the amount is scrolled into view when a note appears. Send's amount screens say
  their notes the same way; see inline-error-fixes.md §1b.)*
  The review names the mints in its From and To rows, without avatars, and the
  commit is the tonal "Transfer 21 sat", like Continue: moving between your own
  mints is no payment. While the transfer runs the status screen keeps its rows up
  and a secondary line names the leg in flight, "Leaving {source}" then
  "Arriving at {destination}", announced as it changes.)*
  *(2026-10-18: the faces move like Send's. On iOS entry and review cross-fade
  (§6 animation 5; they used to slide the full width), on Android they keep the
  shared-axis `TwoFaceScreen`, and on both the status screen fades in over the
  review and back out on Try Again, never sideways (§6 animation 6). The quote
  landing on the review fades the amount, rows and button in place.)*
  *(2026-10-18, consistency pass: nothing on the review moves when the
  transfer starts. The status screen keeps the review's own rows, From, To,
  Network fee and Total, in the same order and at the same place, so they fade
  onto themselves; at success the amount takes the hero, Total leaves and the
  fee becomes the fee paid. A commit whose quotes lapsed keeps the review up
  and holds only the fee and Total as pending while they are quoted again,
  with the button held off under its old label. Max reserves the width of
  "Using Max", so the line never changes layout when Max lands, and its words
  and spinner cross-fade. The mint picker is Send's own (`MintSelectorSheet` /
  `MintPickerSheet`), which lists a mint that can't take part dimmed, with the
  reason in place of its balance. Caution failures show the orange triangle on
  both platforms. Try Again on the failure face is quiet like the flow's other
  actions, not the white primary that Send's retry uses on iOS; Android's
  status button is the neutral fill on every flow.)*
- *The status screen is one frame (2026-12-19).* Every face of the shared
  status screen (`PaymentStatusView` / `PaymentStatusScreen`), and the
  faces built in its anatomy (Couldn't Confirm Send), is the same stack at
  the same place on the screen: the 72pt/dp icon slot, 16 below it the
  title, 8 below that one slot at least 80pt/dp tall for the amount or the
  message, then the rows, 228pt/dp below the icon's top. The icon's top is a
  fixed share of the window's height (iOS 0.268, Android 0.26:
  `PayFlowAnchor` / `PayFlowTopSpacer`), worked out in layout units, so a
  sheet with a title bar and a full screen put the icon and the amount on
  the same line. It used to be 16% of the space under the header, which put
  a full screen's icon higher than a sheet's (15pt on iPhone, 57dp on
  Android). Sheets keep their old place; full screens moved down to them. A
  view that starts low in the window (an iPad form sheet, a part-height
  sheet) keeps the 16%. The reviews share the scaffold, so they moved with
  it. While a payment runs, the amount is already in the slot and the rows
  are up; landing changes only the icon and the title. A failure, a
  settlement still running or a processing step puts its words in the slot
  and lists the amount among the rows. Two text styles: the title2 /
  titleLarge semibold title, and body / bodyLarge for the message and every
  row (44pt/dp rows: `PaymentDetailLayout.status`, Android
  `LocalStatusDetailRows`). Transfer's review uses the status rows too,
  because the status screen takes them over in place. Titles carry no
  exclamation mark: "Payment Sent", "Payment Received" on iOS, "Payment
  sent", "Payment received" on Android.
- Payment facts use regular footnote/bodyMedium type, secondary labels and
  primary values, in the grouped box (The Grouped-Rows Rule, §5): 12pt/dp
  vertical padding, a 44pt/48dp minimum row height, text 16pt/dp in from the
  box's edges, and the box at the screen's content width up to 560pt/dp. The
  status screen's rows are in the same box, in the larger type above. At accessibility sizes,
  labels stack above full values; both platforms also adapt when an ordinary-size
  value cannot fit horizontally. Monetary values must remain readable.
- History receipts, live incoming requests and the pay flows all use the same
  box and row measures; the receipts' old full-width spacing exception is gone
  (2026-12-19).
- *A zero fee shows no row (2026-12-20).* Before paying or receiving as after
  it, a fee known to be zero leaves the Fee row out rather than saying "No
  fee". A fee still being worked out keeps its row with a spinner (iOS) or
  skeleton (Android), so it never reads as no fee; the row closes in place once
  the fee is known to be zero, and stays for a fee above zero or one that
  couldn't be found (`docs/product/copy-guidance.md`, Zero-fee wording). A Lightning reserve shown as "Up to …" is an estimate and
  keeps its row.
- *Pending ecash (2026-11-26, updated 2026-12-18 & 2026-12-20).* Healthy unclaimed ecash
  tokens do not block new sends or Cashu Request payments from the same mint.
  This screen is shown when a send attempt fails after creating a token that
  could not be reclaimed, when an unfinished or inconsistent send saga needs
  verification before sending again, or from History's "Manage pending ecash".
  It is Send's Pending Ecash screen under a heading (opened from a receipt it
  is a page titled Pending Ecash, so the heading is hidden there): "Pending Ecash" and one
  secondary line explaining how to check or reclaim it, then the code on its white card, the compact
  amount, Mint and a copyable Token row (no Date since 2026-12-20: the receipt
  in History has it), with two quiet actions pinned
  underneath: Check Status and Reclaim side by side (stacked at
  accessibility sizes and on narrow windows). There is no Done: the sheet's
  close button leaves, as on Send's own token screen. The code gives up height so the
  amount and rows stay above the actions, the way receipts fit their code to
  their rows. A check that changes nothing says "Not claimed yet" in the app's
  confirmation toast, as does a reclaim of one of several ("Reclaimed ₿21").
  Only a failure stays on screen, under the rows, and the code makes room
  for it. Reclaim confirms in the shared
  confirmation sheet. Checking, reclaiming and every settled outcome are the
  shared status screen: "Checking…" or "Reclaiming…", then "Payment Complete",
  "Ecash Reclaimed" over the amount that came back (with the fee, when the
  mint kept one), or "No Pending Ecash". A send the wallet can't confirm wears
  the caution triangle, "Couldn't Confirm Send", with Check Again alone.
  With several tokens out, they show one at a time, swiped sideways, with a
  dot for each under them; Check Status and Reclaim act on the one on show.
  The amount follows the wallet's bitcoin sign and fiat settings, as on
  Send. Android writes the titles in sentence case, like its other send
  terminals. `PendingSendRecoveryView`
  (iOS) / `PendingSendRecoveryContent` (Android).
  *Scope (2026-12-18).* Before blocking a new send, the wallet recovers an
  interrupted earlier send once; the screen appears only if that send still
  can't be confirmed. When it stopped a send before anything was sent, Done
  (or the settled outcome's Done) returns to the amount or confirm step with
  the input kept; after a real attempt it still closes the flow, so a second
  try can't pay twice. Opened for one token (History, Recover deposit), the
  screen judges only that token, never another send stuck at the same mint.
  Recover deposit and mint restore still wait while ecash from that mint is
  unclaimed (a restore would reset that token); the notice says so — "You
  have unclaimed ecash from this mint. Reclaim it or wait until it's claimed,
  then try again." — with a quiet "Manage pending ecash" under it that opens
  this screen on those tokens.
- Idle QR screens have no waiting clock, glow, or label. Active claim progress,
  actionable failures, expiry, and received totals remain. A failed Lightning
  Address claim offers Retry and never claims success before credit. Meaningful
  status updates are announced once through native accessibility facilities.
  *On-chain exception (2026-10-02, amended 2026-11-29):* a deposit takes
  10–60+ minutes, so once one is seen its amount takes the QR's place with a
  small spinner and "Pending" under it — see **On-chain receive status**. The
  idle address itself stays as quiet as any other QR.

### Activity detail pages *(amended 2026-12-21; sheets from 2026-09-06)*

History and Home activity details are pages pushed onto the tab's navigation
stack on iOS and Android, while retaining the existing payment-specific content
and actions. They were sheets until 2026-12-21. A receipt with a QR, rows and
actions outgrew a sheet that sizes itself to its content, scrolling inside a
swipe-to-dismiss sheet fought the gesture, and Details, Read more and Pending
Ecash stacked sheets on top of it.

- Every transaction and stored receive request pushes a page on the app canvas
  with a centered inline title, the system back button and edge swipe (Android:
  the back arrow, system Back and predictive Back). No drag handle, scrim or
  backdrop blur. The tab bar (Android: the bottom bar) stays visible and in
  place on receipt pages and on every other pushed page, on both platforms;
  only the Restore flow hides it. Tapping the tab a page came from goes
  back to that tab's main screen, on both platforms.
- Keep one trailing header control for shareable artifacts. Live on-chain and
  reusable Lightning requests use a menu containing Share and New address/invoice;
  one-shot invoices and receipts show Share directly. QR context-menu Copy/Share
  and the visible Copy button remain.
- Live incoming Lightning invoices, reusable offers, Bitcoin addresses and
  Cashu Requests opened from History or Home push as pages showing the same live
  request (QR, rows, Copy, menu); the stored quote is resolved before the push,
  so the page never opens blank. From the Receive button they stay sheets that
  fit their content, with a visible drag handle and no close/back-to-input
  control. Amount entry and payment completion keep their full-height flow
  presentation. Long request content remains scrollable.
- History reopens the exact stored quote, preserving its mint and unit for edits.
  Missing quotes and settled one-shot payments fall back to receipts. Receipt QR
  rendering remains necessary for outgoing payments, pending sent ecash, and
  missing quotes; it uses the same native QR component as Receive. Claims,
  recovery, fees and payment proofs retain their receipt-specific behavior.
- Keep QR codes immediately visible in their original position above the amount.
  Preserve adaptive QR sizing, compact amounts beside a QR, normal receipt amounts,
  and the existing rows and spacing. No QR disclosure or collapse animation.
  A receipt page never shrinks its QR to fit the screen; the rows scroll
  instead. On a white page in light mode the white QR card takes a one-pixel
  separator outline so it keeps its edge.
- Preserve the green check for completed receipts and red cross for failed
  receipts, plus the lifecycle text. Reusable requests retain their stored payments,
  visible total received, and live QR after receiving payments.
- Keep Copy, New Request, and inline Mint/Amount/Unit editing directly available
  on Cashu Requests. Reuse the existing request view and its delivery behavior.
- Preserve pending outbound invoice/address QR and copy/share availability,
  settled ecash Copy, explorer/proof references, and manual token status checks.
  Settled one-shot codes retire as before.
- Unclaimed incoming ecash opens its receipt page with Receive to enter the
  claim flow. Action buttons are pinned at the bottom of the page and the
  content scrolls above them.
- Pending sent ecash keeps Copy as its only button. **Manage pending ecash** is
  a chevron row in the detail box directly above Details, styled like Details,
  because it opens a page rather than acting in place. That page is titled
  **Pending Ecash** and hides the screen's own Pending Ecash heading.
- **Details sheet** *(added 2026-10-02)*. Every transaction and receive-request receipt ends with a
  quiet **Details ›** row (secondary label, trailing chevron, no value) that
  pushes the **Details** page onto the same stack, as the Description "Read
  more" reader does *(pages since 2026-12-21; a nested sheet before)*. It holds the identifiers support and
  developers need, in fixed sections: **Transaction** (ID, Method, Direction,
  Status, Status detail while pending, Date with seconds, Amount, Fee, Mint URL,
  Saga ID), **Quote** when the row has one (Quote ID, Type, Request, State, then
  paid/issued amounts for a mint quote or amount/fee reserve for a melt quote,
  Expiry, Last updated), and **Payment** (Payment Proof, or the on-chain
  Transaction ID plus the block explorer row). Rows follow the receipt canon:
  opaque references cut `prefix(8)…suffix(6)` with tap-to-copy of the full value;
  the Mint URL wraps instead. App-synthesized rows (an unpaid quote, a held token)
  omit the CDK ID. **Copy all** copies the sections as plain `Label: value` text
  with untruncated values and ISO 8601 UTC dates, for pasting into a support
  request. Details read local CDK snapshots only (no network), and never show a
  quote's NUT-20 secret key or a spendable token. It closes with Back on both
  platforms; Done is gone, since Back does its job.
  Transaction fields update while the page is open, including completion,
  fees, and proof; cached quotes never replace the current transaction.
  Receive-request Details retains the artifact's ID and method in **Request**,
  reads its local **Quote** counters, and lists each linked payment's ID, amount,
  and date. **Payment details** opens individual transaction Details without
  adding duplicate History rows. The on-chain explorer targets the same
  resolved txid shown in Details, including the stored melt-quote fallback.

## 2. Colors: The Inverted-Ink Palette

A semantic-only palette built on iOS system colors plus three state hues. The
single committed brand choice is the inverted `AccentColor`: black on light, white
on dark.

### Primary

- **System Ink** (light `#000000` / dark `#FFFFFF`): the `AccentColor` defined in
  `ios/CashuWallet/Resources/Assets.xcassets/AccentColor.colorset`. Used for tints and
  the 15% primary-color frost behind every `glassButton()` capsule (see
  `FullWidthCapsuleButtonStyle`). The ink reads as system label everywhere; there
  is no inverted-fill variant — Liquid Glass is the singular primary surface.

### Neutral

- **Label** (`Color.primary`, light `#000000` / dark `#FFFFFF`): every body line
  and every non-state text element. Roughly 14+ direct usages.
- **Secondary Label** (`Color.secondary`, light `#3C3C434D` / dark `#EBEBF599`):
  timestamps, captions, hint text, the truncated Lightning address chip, the
  unit-toggle ("sats" / "₿") label.
- **Surface** (`Color(.systemBackground)`, light `#FFFFFF` / dark `#000000`): the
  canvas behind every screen, and every background that needs to contrast with
  `.primary` ink.
- **Hairline** (`Color(.separator)`, light `#3C3C4349` / dark `#54545899`): the
  fill of `CanvasDivider` (0.5pt). The only separator on a canvas.

### State

State colors are iOS system semantics, never custom hex. They appear at full
opacity for foreground (icon, status text) and at low opacity (10–18%) when used
as a tinted background.

- **Confirmed Green** (`Color.green`, ≈ `#34C759` / `#30D158`): green is the
  receiver's reward. A completed incoming transaction or received Cashu Request
  uses green for its primary `+amount`; outgoing amounts remain `.primary`, and
  pending/expired amounts remain `.secondary`. Green also lives in
  **off-row / detail-surface success states**: the
  default-mint indicator dot; the `checkmark.seal.fill` "N payments received"
  status and `checkmark.circle.fill` toast inside `CashuRequestDetailView`; the
  64pt `checkmark.circle.fill` success icon on `PaymentStatusView`; and the same
  64pt completed check on the transaction detail page (`TransactionDetailView`).
  The Nearby emoji check's "Matched" check takes the status screen's success
  check and its entrance (2026-12-19) but **not its green**: nothing has been
  paid yet, so it is drawn in ink (`.primary` on iOS, `onSurface` with the mark
  cut out on Android, 2026-12-20).
  *As of 2026-07-05 the home received-delta beat is no longer green.* The leading
  directional arrow is always `.secondary` regardless of direction or state;
  only the received primary amount turns green on a ledger row.
- **Pending Orange** (`Color.orange`, ≈ `#FF9500` / `#FF9F0A`): foreground for the
  actionable caution and asynchronous settlement, including the amber
  `exclamationmark.triangle.fill` on `PaymentStatusView`. *(2026-12-04: a
  caution said in words with no glyph, the note under an amount, the title of
  a note after detail rows and a mint's problem on Transfer, is never red and
  never a custom amber. In dark mode it is this orange; in light mode, where
  plain orange is 2.2:1 on white, it is the label's ink, as Apple's own apps
  write it, and the orange stays on the glyphs. One token,
  `ErrorSeverity.noteForeground`; Android `noteColor`, from
  `CashuColors.cautionText`.)* Idle receive QR screens
  have no orange clock, pulse, or waiting label (the on-chain Status row is a
  plain monochrome row value). It does **not**
  appear on a transaction *row* — a pending row is the muted `.secondary` amount
  alone (amended 2026-06-01) — nor on the transaction detail page, whose pending
  state is a monochrome "Pending" `Status` row (2026-07-05(c)). When used as a
  background it lives at `.opacity(0.1)` — the quiet-pending principle made visual.
- **Error Red** (`Color.red`, ≈ `#FF3B30` / `#FF453A`): the `.failed` status
  foreground and destructive-action accents. *(2026-10-18: also the words of an
  amount note, for caution as well as error, since orange text fails contrast on
  a light background. In light mode the note resolves `systemRed` at increased
  contrast (≈ `#D70015`), through the one token `ErrorSeverity.noteForeground`;
  Android uses `colorScheme.error`.)* *(Amended 2026-12-04: for an error only.
  A caution is never red; see Pending Orange.)* As a tint background it appears at
  `.opacity(0.18)` (e.g. the authorizing-overlay destructive surface).

### Selection / Pressed

- **Selection Tint** (`Color.primary.opacity(0.12)`): selected toggle capsules in
  Receive Lightning, multi-select chips. Tints, never fills.
- **Press feedback**: opacity drop to `0.7` (disabled to `0.4`) inside
  `FullWidthCapsuleButtonStyle`, plus the `PressableButtonStyle` 0.97 scale (0.09s
  down, 0.18s spring back). No color shift.

### Named Rules

**The Semantic-Only Rule.** No file in `ios/CashuWallet/` defines a custom
`extension Color`. If a new color is needed, it is either a system semantic
(`Color.primary`, `Color.secondary`, `Color.accentColor`, `Color(.systemBackground)`,
`Color(.separator)`) or one of three state hues at a stated opacity. There is no
fourth case.

**The One Green Rule.** *Amended 2026-07-21:* within a ledger row, green belongs
only to the primary amount of completed incoming money: green `+amount` for an
incoming transaction or received Cashu Request. A completed outgoing amount is
unsigned `.primary`; pending and expired amounts are unsigned `.secondary`.
The title, timestamp, leading arrow, and converted sub-amount never turn green.
The shared `TransactionAmountColumn` is the canonical implementation; do not
re-derive the sign or color elsewhere. Direction for outgoing rows is already
carried by the title and upward arrow, so a minus sign adds noise without new
information.

Outside ledger rows, confirmed green also appears in deliberate success and
selection states, including:
1. The **default-mint indicator dot** — a small green dot on a mint's icon
   (Mints list `MintsListView`, mint profile `MintDetailView`) marking the
   user's selected default mint. A *selection* marker (same axis as "Set as
   Default"), carries no amount or arrow, never appears on a transaction row
   (added 2026-05-31).
*Amended 2026-07-05: the home-screen received-delta beat is no longer green.* The
green `✓ +amount` celebration under the balance was retired as corny; the hero
balance now rolls upward (`.contentTransition(.numericText())`) and a **monochrome**
`+amount` (`.secondary`, in `MainWalletView.receivedDeltaBeat`) confirms the exact
receipt in the fiat slot, with a `.success` haptic for background receipts.

*Amended 2026-07-05(b)→(c): what was "corny" was the **small** green
`checkmark.circle.fill` + "Received" **worded badge**, not green itself.* The brief
2026-07-05(b) removal of the green check from `PaymentStatusView` and the detail
sheet was **reverted**. `PaymentStatusView` success keeps its 64pt green
`checkmark.circle.fill` (`.symbolEffect(.bounce)`) above the large amount hero.
The amount is not repeated in the detail rows. The detail page regains a green check too, but as the
**large** 64pt one (below); only the small worded "✓ Received" badge stays retired.
`CashuRequestDetailView` omits the payment-count seal and shows Total received
while retaining the request QR and stored payment records.

The detail page (`TransactionDetailView`) is a **hero state slot above a crisp
`.primary` amount hero**. Every transaction opens as a pushed receipt page (see
**Activity detail pages**), and Back returns to its list. The slot resolves by state: an **actionable request**
shows its QR (unclaimed outgoing token — gated on `status == .pending` since the
token string is retained after claim — or a pending invoice); a **completed**
transaction, including a payment to a reusable BOLT12 offer, shows the 64pt green
`checkmark.circle.fill`; a **failed** one shows the 64pt red `xmark.circle.fill`;
both bounce in on open (`.symbolEffect(.bounce, value: didAppear)`), matching the
payment-success entrance. A **pending, no-QR** transaction shows no glyph. The old
directional-arrow-on-a-circle hero and the small green "✓ Received" badge are gone.
State also rides an explicit **`Status` row** — the first detail row, monochrome
value (the hero glyph already carries the colour): completed → **Claimed** (ecash)
/ **Paid** (lightning) / **Confirmed** (on-chain); pending → **Pending**; failed →
**Failed**; expired → **Expired** *(added 2026-07-21: an unpaid BOLT11 invoice
past its quote expiry — the QR/Share/Copy retire with it and the hero stays
empty like a pending no-QR row; no red X, since nothing failed, the invoice
simply lapsed. A quote paid before expiry stays **Pending** even past expiry —
NUT-04 lets it be minted afterwards)*. A **`Date` row** follows. Metadata is a
plain two-column label/value list with no leading field icons; only copyable
values receive a trailing affordance. Remaining rows are conditional essentials —
**Fee** when `> 0`, **Mint** always; the **Unit** row and the settled **Request**
row stay dropped (`unitLabel` is always BTC/SAT; the live request is the QR/Copy).
Opaque reference values, including **Payment Proof**, render as
`prefix(8)…suffix(6)` while their Copy action preserves the full value.
On-chain keeps **Address** / **Transaction ID**, and its address QR only while
the address is unfunded: once a deposit is seen the receipt is money in flight,
not a request, so the QR (and its Share) retire while the Address row stays
copyable and the receipt keeps checking. *(Amended 2026-11-29.)* A seen,
pending incoming deposit drops its **Status** row and shows, under the hero
amount, the same progress block as the receive sheet (spinner and "Pending",
the count on its own line); when retries need attention it reads "Couldn’t add
it yet" with a **Retry Now** button. An unfunded address keeps "Waiting for
deposit" as its Status, and the row reads **Confirmed** once issued. The **Type**
row stays omitted (the nav title names kind/direction).

**The Settled-Ecash Receipt carve-out.** *Added 2026-07-05.* A **settled ecash
token** (completed, either direction) additionally exposes the **bottom Copy
button as a quiet secondary tonal action** — it copies the raw token string as a *record* of what was
received/sent. This is a deliberate exception to the actionability gate above: a
claimed token is spent, so the QR hero and top **Share stay retired** for it (the
green-check "done" hero and the "Claimed" Status row already read the screen as
settled). Only the *passive* Copy is extended, via a `copyableContent` slot
distinct from `showsQR` — a spent token must never be re-presented as a scannable
or shareable payment code. Consistent with the Share-At-Top Rule below, which
governs sheets that *display a shareable QR artifact* (a settled ecash row shows
none). Received tokens are persisted at redeem time for this — Copy surfaces only
on rows received/sent after this shipped, since older received tokens were
discarded and can't be recovered.

**Failed History rows.** On iOS and Android, show an X in the existing muted
icon circle and use the same muted, unsigned primary amount as pending payments.
Preserve the two-line title/date layout and row height, without a visible status
label. The X distinguishes failure without relying on color. Accessibility
continues to announce the transaction's failed status. Failed remains a terminal
status, separate from pending and expired recovery behavior.

**The Quiet Pending Rule.** *Amended 2026-06-01.* On **any list row** —
transaction or Cashu Request — pending/waiting is conveyed by the muted
`.secondary` amount **alone**: no badge, no icon, no orange. (The
`arrow.triangle.2.circlepath` per-row refresh button *and* the waiting-request
leading `clock` were both removed; manual re-check lives on History
pull-to-refresh — `.refreshable { syncPendingMintQuotes(); checkAllPendingTokens() }`.)
Idle receive screens also omit the waiting clock and label.
*On-chain exception (2026-11-29):* a seen deposit's row shows "Pending" (or
"Couldn’t add it yet") where its time sits and titles "Receiving Bitcoin",
because a muted amount alone was being read as money already in the wallet.
It is still plain secondary text, no badge or colour.
Meaningful progress, claim errors, expiry, and received totals remain visible. History's pending state
uses a monochrome "Pending" `Status` row. Never a full-saturation pill or loud
"PENDING" wordmark.

*Amended 2026-07-21: only a completed incoming row uses a sign: green `+amount`.
Completed outgoing rows are unsigned and `.primary`; their title and upward arrow
already carry direction. Pending and expired rows are also unsigned and muted.
Cashu Request / Reusable Invoice rows follow the same rule: waiting is bare and
muted, received is green with `+`.*

*Amended 2026-07-21: **expired** rows (`isUnsettled` = pending or expired) keep
the same bare, muted amount — an expired invoice never credited the balance, so
it must not read as settled.*

**The Fiat Sub-Amount Rule.** When
`settings.showFiatBalance && priceService.btcPriceUSD > 0`, any sat-unit row
renders its configured primary amount with the converted value below it in
`.system(.subheadline, design: .rounded).weight(.regular) / .secondary /
.monospacedDigit()`. The primary value is the neighboring
`.system(.body, design: .rounded).weight(.medium)`: enough hierarchy to preserve
the configured primary currency without making the conversion read like tiny
metadata. Cashu Request "any amount" rows (no fixed expected total) render no
trailing element and therefore no fiat. Fiat re-renders silently on price
ticks; no `.contentTransition`. Same gate as the hero balance fiat line, so
turning fiat off in Settings clears the entire app uniformly.

**The Amount Column Rule.** No list row has a left-of-amount indicator anymore
— both the transaction `arrow.triangle.2.circlepath` refresh button and the
waiting-Cashu-Request `clock` were removed (2026-06-01). Every row's amount
anchors to the trailing edge so the column reads as one straight vertical line
down the list. The `Spacer(minLength:)` before the amount column pushes the
amount right; the trailing edge stays fixed.

## 3. Typography

*Rewritten 2026-08-03. The system below is reified in code — it is no longer
prose that the implementation is expected to follow by hand. That gap is what
produced 465 `.font()` call sites across ~65 distinct specs, six sizes serving
one amount role, and a home balance in a different typeface from the amount you
type one screen later.*

**Body Font:** San Francisco (`SF Pro`), via the iOS system font stack. No
`Font.custom(...)`, no font files in `Resources/`. **This is an iOS-specific
rule**, and the reason is worth recording: SF Symbols are drawn to SF Pro's cap
height and weight axis, so pairing them with any other family desynchronises
icon-and-label alignment across every `Label`, settings row and the tab bar —
and alerts, action sheets, the share sheet and the keyboard render in SF Pro
regardless, so a bundled body face would leave the app permanently mixed-face.
Android incurs neither cost and ships Inter, the closest open face to SF Pro;
see DESIGN-ANDROID.md.

**Mono Font:** San Francisco Mono, used for token IDs, mnemonic words, and any
place a hex/base58 string would otherwise blur.

**Character:** the silent typographic confidence of a native iOS app. Type is
applied by *role*, through `.cashuText(_:)` and `.cashuAmount(_:value:)` — never
by a bare `.system(size:)` or a hand-written `.tracking()`. A role carries font,
face, weight, tracking, casing, line limit and numeric treatment as one value,
because those travelling separately is exactly how a call site came to take the
size and forget the tracking, or take the tabular figures and forget the digit
transition.

### The roles

Defined in `ios/CashuWallet/DesignSystem/CashuTextRole.swift`.

| Role | Size | Weight | Tracking | Notes |
|---|---|---|---|---|
| `amountHero` | 64pt, scaled vs `.largeTitle`, capped 84 | semibold | −0.015em | balance, amount entry, payment review and success |
| `amountConfirm` | 48pt, vs `.title`, capped 64 | semibold | −0.010em | transaction detail |
| `amountCompact` | 36pt, vs `.title2`, capped 48 | semibold | −0.005em | Lightning, Cashu Request, QR-adjacent |
| `amountRow` | `.body` | medium | 0 | list rows, fee lines, sub-balances |
| `numberPadKey` | `.title` | regular | 0 | tabular, so keys don't shift width |
| `title` | `.title` | semibold | 0 | onboarding heroes, modal headings |
| `title3` | `.title3` | medium | 0 | in-flow section heads |
| `bodyEmphasis` | `.body` | semibold | 0 | button labels, row titles |
| `body` | `.body` | regular | 0 | prose, settings rows, detail values |
| `textLink` | `.subheadline` | medium | 0 | borderless tertiary actions |
| `metadata` | `.footnote` | regular | 0 | timestamps, secondary row text |
| `caption` | `.caption` | regular | 0 | incidental chrome only |
| `overline` | `.caption` | semibold | 0.06em | uppercase section headers |
| `monoBody` / `monoCaption` | `.subheadline` / `.caption2` | regular | 0 | hex, mnemonics, npubs |

**Metadata sits at `.footnote` (13pt), not `.caption` (12pt).** Metadata is
already demoted by secondary ink; stacking the 12pt floor on top of that is a
double demotion that pushes it under the legibility line. `caption` and
`caption2` are reserved for genuinely incidental chrome.

### Notes on particular roles

- **The amount ladder is four rungs and no more.** Amounts are typed by role,
  never by point size. Six sizes serving this one job (64/56/53/48/44/32) is how
  the balance and the amount being typed one screen later ended up in different
  typefaces at different weights. `amountHero` covers the balance *and* live
  entry deliberately: they are the same object and now say so.
- **No `design: .rounded`.** It previously applied to the send/receive heroes
  but not the home balance, so the two most important numbers in the app were
  set in different faces. Everything is SF Pro.
- **Navigation-bar titles** — including the sheet/flow screens (Send, Pending
  Ecash, Pay, Receive, Lightning Invoice) — use the **native inline title**
  (`.navigationTitle` + `.navigationBarTitleDisplayMode(.inline)`), so they
  centre to the screen and scale via the system. Do not use `title3` or an
  ad-hoc `.principal` font for a nav-bar title.
- **Text Link** is always applied via `.textLinkButton()`
  (`TextLinkButtonStyle`), never hand-rolled per site: "Skip" / "Skip for now",
  "What is ecash?", "Copy", "Add custom mint URL".
- **Overline** is the only uppercase in the system, and casing lives in the role
  so no call site has to remember it. Use the shared `SectionHeader`.

### Named Rules

**The Semantic-Only Rule.** No file in `ios/CashuWallet/` defines a custom
`extension Color`. If a new color is needed, it is either a system semantic
(`Color.primary`, `Color.secondary`, `Color.accentColor`, `Color(.systemBackground)`,
`Color(.separator)`) or one of three state hues at a stated opacity. There is no
fourth case.

**The One Green Rule.** *Amended 2026-07-21:* within a ledger row, green belongs
only to the primary amount of completed incoming money: green `+amount` for an
incoming transaction or received Cashu Request. A completed outgoing amount is
unsigned `.primary`; pending and expired amounts are unsigned `.secondary`.
The title, timestamp, leading arrow, and converted sub-amount never turn green.
The shared `TransactionAmountColumn` is the canonical implementation; do not
re-derive the sign or color elsewhere. Direction for outgoing rows is already
carried by the title and upward arrow, so a minus sign adds noise without new
information.

Outside ledger rows, confirmed green also appears in deliberate success and
selection states, including:
1. The **default-mint indicator dot** — a small green dot on a mint's icon
   (Mints list `MintsListView`, mint profile `MintDetailView`) marking the
   user's selected default mint. A *selection* marker (same axis as "Set as
   Default"), carries no amount or arrow, never appears on a transaction row
   (added 2026-05-31).
*Amended 2026-07-05: the home-screen received-delta beat is no longer green.* The
green `✓ +amount` celebration under the balance was retired as corny; the hero
balance now rolls upward (`.contentTransition(.numericText())`) and a **monochrome**
`+amount` (`.secondary`, in `MainWalletView.receivedDeltaBeat`) confirms the exact
receipt in the fiat slot, with a `.success` haptic for background receipts.

*Amended 2026-07-05(b)→(c): what was "corny" was the **small** green
`checkmark.circle.fill` + "Received" **worded badge**, not green itself.* The brief
2026-07-05(b) removal of the green check from `PaymentStatusView` and the detail
sheet was **reverted**. `PaymentStatusView` success keeps its 64pt green
`checkmark.circle.fill` (`.symbolEffect(.bounce)`) above the large amount hero.
The amount is not repeated in the detail rows. The detail page regains a green check too, but as the
**large** 64pt one (below); only the small worded "✓ Received" badge stays retired.
`CashuRequestDetailView` omits the payment-count seal and shows Total received
while retaining the request QR and stored payment records.

The detail page (`TransactionDetailView`) is a **hero state slot above a crisp
`.primary` amount hero**. Every transaction opens as a pushed receipt page (see
**Activity detail pages**), and Back returns to its list. The slot resolves by state: an **actionable request**
shows its QR (unclaimed outgoing token — gated on `status == .pending` since the
token string is retained after claim — or a pending invoice); a **completed**
transaction, including a payment to a reusable BOLT12 offer, shows the 64pt green
`checkmark.circle.fill`; a **failed** one shows the 64pt red `xmark.circle.fill`;
both bounce in on open (`.symbolEffect(.bounce, value: didAppear)`), matching the
payment-success entrance. A **pending, no-QR** transaction shows no glyph. The old
directional-arrow-on-a-circle hero and the small green "✓ Received" badge are gone.
State also rides an explicit **`Status` row** — the first detail row, monochrome
value (the hero glyph already carries the colour): completed → **Claimed** (ecash)
/ **Paid** (lightning) / **Confirmed** (on-chain); pending → **Pending**; failed →
**Failed**; expired → **Expired** *(added 2026-07-21: an unpaid BOLT11 invoice
past its quote expiry — the QR/Share/Copy retire with it and the hero stays
empty like a pending no-QR row; no red X, since nothing failed, the invoice
simply lapsed. A quote paid before expiry stays **Pending** even past expiry —
NUT-04 lets it be minted afterwards)*. A **`Date` row** follows. Metadata is a
plain two-column label/value list with no leading field icons; only copyable
values receive a trailing affordance. Remaining rows are conditional essentials —
**Fee** when `> 0`, **Mint** always; the **Unit** row and the settled **Request**
row stay dropped (`unitLabel` is always BTC/SAT; the live request is the QR/Copy).
Opaque reference values, including **Payment Proof**, render as
`prefix(8)…suffix(6)` while their Copy action preserves the full value.
On-chain keeps **Address** / **Transaction ID**, and its address QR only while
the address is unfunded: once a deposit is seen the receipt is money in flight,
not a request, so the QR (and its Share) retire while the Address row stays
copyable and the receipt keeps checking. *(Amended 2026-11-29.)* A seen,
pending incoming deposit drops its **Status** row and shows, under the hero
amount, the same progress block as the receive sheet (spinner and "Pending",
the count on its own line); when retries need attention it reads "Couldn’t add
it yet" with a **Retry Now** button. An unfunded address keeps "Waiting for
deposit" as its Status, and the row reads **Confirmed** once issued. The **Type**
row stays omitted (the nav title names kind/direction).

**The Settled-Ecash Receipt carve-out.** *Added 2026-07-05.* A **settled ecash
token** (completed, either direction) additionally exposes the **bottom Copy
button as a quiet secondary tonal action** — it copies the raw token string as a *record* of what was
received/sent. This is a deliberate exception to the actionability gate above: a
claimed token is spent, so the QR hero and top **Share stay retired** for it (the
green-check "done" hero and the "Claimed" Status row already read the screen as
settled). Only the *passive* Copy is extended, via a `copyableContent` slot
distinct from `showsQR` — a spent token must never be re-presented as a scannable
or shareable payment code. Consistent with the Share-At-Top Rule below, which
governs sheets that *display a shareable QR artifact* (a settled ecash row shows
none). Received tokens are persisted at redeem time for this — Copy surfaces only
on rows received/sent after this shipped, since older received tokens were
discarded and can't be recovered.

**The Quiet Pending Rule.** *Amended 2026-06-01.* On **any list row** —
transaction or Cashu Request — pending/waiting is conveyed by the muted
`.secondary` amount **alone**: no badge, no icon, no orange. (The
`arrow.triangle.2.circlepath` per-row refresh button *and* the waiting-request
leading `clock` were both removed; manual re-check lives on History
pull-to-refresh — `.refreshable { syncPendingMintQuotes(); checkAllPendingTokens() }`.)
Idle receive screens also omit the waiting clock and label.
*On-chain exception (2026-11-29):* a seen deposit's row shows "Pending" (or
"Couldn’t add it yet") where its time sits and titles "Receiving Bitcoin",
because a muted amount alone was being read as money already in the wallet.
It is still plain secondary text, no badge or colour.
Meaningful progress, claim errors, expiry, and received totals remain visible. History's pending state
uses a monochrome "Pending" `Status` row. Never a full-saturation pill or loud
"PENDING" wordmark.

*Amended 2026-07-21: only a completed incoming row uses a sign: green `+amount`.
Completed outgoing rows are unsigned and `.primary`; their title and upward arrow
already carry direction. Pending and expired rows are also unsigned and muted.
Cashu Request / Reusable Invoice rows follow the same rule: waiting is bare and
muted, received is green with `+`.*

*Amended 2026-07-21: **expired** rows (`isUnsettled` = pending or expired) keep
the same bare, muted amount — an expired invoice never credited the balance, so
it must not read as settled.*

**The Fiat Sub-Amount Rule.** When
`settings.showFiatBalance && priceService.btcPriceUSD > 0`, any sat-unit row
renders its configured primary amount with the converted value below it in
`.system(.subheadline, design: .rounded).weight(.regular) / .secondary /
.monospacedDigit()`. The primary value is the neighboring
`.system(.body, design: .rounded).weight(.medium)`: enough hierarchy to preserve
the configured primary currency without making the conversion read like tiny
metadata. Cashu Request "any amount" rows (no fixed expected total) render no
trailing element and therefore no fiat. Fiat re-renders silently on price
ticks; no `.contentTransition`. Same gate as the hero balance fiat line, so
turning fiat off in Settings clears the entire app uniformly.

**The Amount Column Rule.** No list row has a left-of-amount indicator anymore
— both the transaction `arrow.triangle.2.circlepath` refresh button and the
waiting-Cashu-Request `clock` were removed (2026-06-01). Every row's amount
anchors to the trailing edge so the column reads as one straight vertical line
down the list. The `Spacer(minLength:)` before the amount column pushes the
amount right; the trailing edge stays fixed.

## 3. Typography

*Rewritten 2026-08-03. The system below is reified in code — it is no longer
prose that the implementation is expected to follow by hand. That gap is what
produced 465 `.font()` call sites across ~65 distinct specs, six sizes serving
one amount role, and a home balance in a different typeface from the amount you
type one screen later.*

**Body Font:** San Francisco (`SF Pro`), via the iOS system font stack. No
`Font.custom(...)`, no font files in `Resources/`. **This is an iOS-specific
rule**, and the reason is worth recording: SF Symbols are drawn to SF Pro's cap
height and weight axis, so pairing them with any other family desynchronises
icon-and-label alignment across every `Label`, settings row and the tab bar —
and alerts, action sheets, the share sheet and the keyboard render in SF Pro
regardless, so a bundled body face would leave the app permanently mixed-face.
Android incurs neither cost and ships Inter, the closest open face to SF Pro;
see DESIGN-ANDROID.md.

**Mono Font:** San Francisco Mono, used for token IDs, mnemonic words, and any
place a hex/base58 string would otherwise blur.

**Character:** the silent typographic confidence of a native iOS app. Type is
applied by *role*, through `.cashuText(_:)` and `.cashuAmount(_:value:)` — never
by a bare `.system(size:)` or a hand-written `.tracking()`. A role carries font,
face, weight, tracking, casing, line limit and numeric treatment as one value,
because those travelling separately is exactly how a call site came to take the
size and forget the tracking, or take the tabular figures and forget the digit
transition.

### The roles

Defined in `ios/CashuWallet/DesignSystem/CashuTextRole.swift`.

| Role | Size | Weight | Tracking | Notes |
|---|---|---|---|---|
| `amountHero` | 64pt, scaled vs `.largeTitle`, capped 84 | semibold | −0.015em | balance, amount entry, payment review and success |
| `amountConfirm` | 48pt, vs `.title`, capped 64 | semibold | −0.010em | transaction detail |
| `amountCompact` | 36pt, vs `.title2`, capped 48 | semibold | −0.005em | Lightning, Cashu Request, QR-adjacent |
| `amountRow` | `.body` | medium | 0 | list rows, fee lines, sub-balances |
| `numberPadKey` | `.title` | regular | 0 | tabular, so keys don't shift width |
| `title` | `.title` | semibold | 0 | onboarding heroes, modal headings |
| `title3` | `.title3` | medium | 0 | in-flow section heads |
| `bodyEmphasis` | `.body` | semibold | 0 | button labels, row titles |
| `body` | `.body` | regular | 0 | prose, settings rows, detail values |
| `textLink` | `.subheadline` | medium | 0 | borderless tertiary actions |
| `metadata` | `.footnote` | regular | 0 | timestamps, secondary row text |
| `caption` | `.caption` | regular | 0 | incidental chrome only |
| `overline` | `.caption` | semibold | 0.06em | uppercase section headers |
| `monoBody` / `monoCaption` | `.subheadline` / `.caption2` | regular | 0 | hex, mnemonics, npubs |

**Metadata sits at `.footnote` (13pt), not `.caption` (12pt).** Metadata is
already demoted by secondary ink; stacking the 12pt floor on top of that is a
double demotion that pushes it under the legibility line. `caption` and
`caption2` are reserved for genuinely incidental chrome.

### Hierarchy

- **Balance** (`.largeTitle.bold()` + `.monospacedDigit()` + `.contentTransition(.numericText())`):
  the wallet balance and the recovered-amount counter. Tabular figures, animated
  digit-by-digit on change. The single most important typographic moment in the
  app. `MainWalletView.swift:93`, `AnimatedBalanceView.swift`.
- **Onboarding Hero** (`.largeTitle.weight(.heavy)` + `.tracking(-0.5)`): one
  treatment for every step's title, welcome included — all of them the top
  `OnboardingStepHeader` in `OnboardingChassis.swift`.
- **Title** (`.title.weight(.heavy)` / `.weight(.semibold)`): the "What is
  ecash?" concept-sheet heading. `OnboardingView.swift` (`conceptSheet`).
- **Title3** (`.title3.weight(.medium)`): in-flow section heads such as the
  send/receive transaction-type label, and in-body modal headings.
  `MainWalletView.swift:165`. Note: navigation-bar titles — including the
  sheet/flow screens (Send, Pending Ecash, Pay, Receive, Lightning Invoice) —
  use the **native inline title** (`.navigationTitle` + `.navigationBarTitleDisplayMode(.inline)`,
  ~17pt), so they center to the screen and scale via the system. Do not use
  Title3 (or an ad-hoc `.principal` font) for a nav-bar title.
- **Body Emphasis** (`.body.weight(.semibold)`): primary button labels (inside
  `glassButton()` / `FullWidthCapsuleButtonStyle`), history row title.
- **Body** (`.body`): default for prose, settings rows, detail values.
- **Text Link** (`.subheadline.weight(.medium)`, `.secondary`): borderless
  tertiary actions — "Skip" / "Skip for now", "Copy",
  "Add custom mint URL". Always applied via `.textLinkButton()`
  (`TextLinkButtonStyle`), never hand-rolled per site.
- **Callout** (`.callout`): supporting descriptive text under hero headings,
  e.g. "An ecash wallet for Bitcoin and Lightning." — the onboarding chassis
  subhead slot (`OnboardingChassis.swift`).
- **Caption Emphasis** (`.caption.weight(.semibold)`, tracking `0.06em`,
  uppercase): history section headers ("TODAY", "YESTERDAY", "THIS WEEK").
  `HistoryView.swift:140`.
- **Caption** (`.caption` / `.caption2`): timestamps, pending badges, unit toggle.
- **Mono Caption** (`.system(.caption2, design: .monospaced)`): truncated
  Lightning addresses, token IDs, anywhere a hex string would otherwise mush.
  `MainWalletView.swift:138`.

### Named Rules

**The Tabular Figure Rule.** Every balance, amount, and fee chains
`.monospacedDigit()`. Every numeric value that changes chains
`.contentTransition(.numericText(value:))` so digits slide rather than reflow.
This is non-negotiable; numeric jitter on a money value reads as broken.

*Amended 2026-12-10: the same holds for any number that ticks on its own*, such
as an invoice's "Expires in" countdown and the animated-QR scan percentage:
tabular figures, so a centred line doesn't shuffle sideways every second. And a
button whose work runs in place shows its spinner through `LoadingButtonLabel`
(iOS), which keeps the label's size, never a spinner swapped in for the words
or added beside them. Otherwise the button changes height or its words slide,
and the controls around it move.

*Amended 2026-10-24: an amount being typed is the exception.* `.numericText`
matches the old string to the new one from both ends, so once a grouping
separator appears or moves it rolls the digits in between: typing the last 0
of 2,100 rolled a 0 in after the 1. While it fits at full size, the keypad's
amount (`AmountLockup` with `isEntry`) is one view per glyph, each named by
its place in the typing. The digit just typed arrives at the end, the others
slide aside, and a moved separator blur-replaces. Past full size it is the one
`Text` with `.numericText` again, so a long amount still scales as a unit.

**The System-Style Rule.** *Amended 2026-08-03.* Text is applied by role
(`.cashuText(_:)` / `.cashuAmount(_:value:)`), and roles resolve to named iOS
text styles so Dynamic Type works from xSmall through AX5. A bare
`.system(size:)` outside `DesignSystem/` is a bug; the only exceptions are SF
Symbol glyph sizes and the ActivityOrb. No `.system(size: 14)` to "make it fit";
pick the right role and let the layout breathe.

**The Leading Rule.** *Added 2026-08-03.* A size change is a line-box change.
Hero roles carry their own leading, and a reserved height for a hero is computed
from `CashuTextRole.lineHeight(at:fonts:)` — never from a constant. A constant
box around scaled text is a crop waiting to happen: the home status line held an
18pt slot around a `.body`, whose line box is ~22pt, so it was clipping at the
*default* text size. Reserved heights must stay fixed within a text size, so a
unit swap cannot reflow the canvas, while growing with it, so large text is not
cropped. (Android enforces the same rule mechanically via `TextStyle.atSize`;
see DESIGN-ANDROID.md.)

**The Size-Role Rule.** *Added 2026-08-03.* Amounts are typed by role —
`amountHero` / `amountConfirm` / `amountCompact` / `amountRow` — never by point
size. Six sizes serving one role is how the same number came to render in two
typefaces on adjacent screens.

**The Lockup Rule.** *Added 2026-08-03.* A unit is never joined into a numeral
string. Formatters return `AmountParts { value, affix }` and `AmountLockup`
composes the two, subordinating a unit *word* on three axes — half the size, one
weight step down, secondary ink — while leaving a currency *symbol* at full ink
and weight. The unit sits on the digits' **baseline**, not their cap line: a unit
word is lowercase, so its visual mass is at x-height, and lifting it to the cap
line leaves it floating like a superscript. At parity the unit occupied roughly a
third of the lockup while carrying none of the information.

**Tracking is expressed in em, never in points.** A point value is correct at one
text size and wrong at every other. Five of the six hand-rolled section headers
froze `.tracking(1.2)` — 0.1em at 12pt, nearly double the documented 0.06em.

## 4. Elevation

The system is **flat by default with one elevation layer**: Liquid Glass on iOS
26+, falling back to `.thinMaterial` or `.quaternary` below. Surfaces sit
directly on the canvas; depth comes from material translucency and the
`CanvasDivider` hairline, not from shadows.

There are **no** `.shadow(...)` modifiers in the production view tree. Depth is
carried entirely by Liquid Glass materials and the `CanvasDivider` hairline; the
only "lift" the system ships is a single subtle press scale (0.97 via
`PressableButtonStyle`, 0.09s down / 0.18s spring back). (The home-screen success
toast that once held the lone shadow was retired in favor of the balance-anchored
received-delta beat — see Notifications.)

### Material Vocabulary

- **Liquid Glass — Regular** (iOS 26+, `.glassEffect(.regular, in: shape)`):
  primary interactive containers (unit toggle, action buttons, capsule chips on
  the main canvas). Adapts to ambient color; behaves correctly under scroll.
- **Liquid Glass — Interactive** (iOS 26+, `.regular.interactive()`): when the
  surface must respond to press with the system's own glass distortion. Used by
  `.liquidGlass(in:, interactive: true)`.
- **Fallback — Thin Material** (`.thinMaterial`): input fields, token chips,
  receive/send container surfaces on iOS < 26. ~14 usages.
- **Fallback — Quaternary Fill** (`Color.quaternary`): when the surface is too
  small or too dense for a material blur to read cleanly.

### Named Rules

**The Flat-By-Default Rule.** No drop shadows on cards, buttons, rows, or any
surface that lives *in* the canvas. No glow rings, no inner shadows, no glossy
highlights. Depth on the canvas is conveyed by translucent materials and
hairline `CanvasDivider`s, not by elevation geometry.

**No-Shadow Absolute.** There are zero `.shadow(...)` modifiers in the app, and
no exceptions. The Floating-Toast Exception that once permitted a single soft
shadow on `NotificationBadgeView` is retired along with the toast itself (the
home receive confirmation now lives on the balance — see Notifications). If you
find yourself reaching for a shadow, the layout is wrong; the alternative is a
hairline `CanvasDivider`, a material change, or Liquid Glass.

**The Glass-As-Surface Rule.** Liquid Glass is a *surface*, not a *decoration*.
It belongs on container shapes (`Capsule`, `RoundedRectangle(cornerRadius: 12)`)
that hold real interactive content. It never wraps text purely for visual
texture. The general absolute ban on "glassmorphism as default" still applies;
this app earns its glass because the underlying iOS 26 API is genuinely the
right tool for the job.

## 5. Components

### Buttons

- **Shape:** `Capsule()` is the default for every full-width action — primary
  and otherwise. `RoundedRectangle(cornerRadius: 12)` for inline pill chips
  and notification cards. No rectangular buttons.
- **Primary & Secondary — `.glassButton()`** (= `FullWidthCapsuleButtonStyle`):
  full-width Liquid Glass capsule rendered with `.regular.tint(Color.primary
  .opacity(0.15)).interactive()` on iOS 26+, falling back to `.quaternary` on
  iOS 18–25. `.body.weight(.semibold)`, `.padding(.vertical, 18)`. Pressed
  state: opacity 0.85 with a `.snappy(0.18)` animation. Disabled: opacity 0.4.
  **This is the only button surface vocabulary in the app.** Defined in
  `ios/CashuWallet/Views/Components/LiquidGlassModifiers.swift`. Used everywhere a
  button needs a visible affordance: Create Wallet, Continue, Pay, Send,
  Receive, Copy, Restore, etc. *(2026-10-18: a payment's commit is no longer
  the white primary. Send's "Pay {amount} sat", the Cashu request's Pay and
  Transfer's "Transfer {amount}" use the quiet `.flatSheetSecondaryButton()`,
  as Android's neutral `PrimaryButton` fill already did. Nearby's "Pay {name}"
  on the discover card is `glassButton()`: it connects, and the commit comes
  on the screens after it.)* *(2026-12-10: a
  Settings page's main action is plain `glassButton()`, like the others there;
  Lightning address "Try setup again" dropped its `prominent:` inverted-ink
  fill. `prominent:` stays on the Lightning address Share under the QR.)*
- **Second action — `.flatSheetSecondaryButton()`** (= `FlatSheetSecondaryButtonStyle`):
  the quiet filled capsule, same size and type as `glassButton()`, a 11%
  primary fill with primary ink. It is for the second choice beside or under
  the main action (Change Amount, Retry Quote, New Request, Paste, Cancel), for
  Done on a finished screen, and for helper actions on something already made:
  a full-width Copy (a token, an invoice, a request, an address) and Check
  Status are always this style, including when they are the only button. An
  inline Copy beside other content stays a text link. A payment's commit also uses it (the 2026-10-18 note above).
  *(2026-12-10: the Top up sheet's Copy Invoice and the History receipt's
  Check Status moved here from `glassButton()`, matching Receive's invoice and
  Send's token screen.)* *(2026-12-10: a sheet that only explains and closes
  (What is ecash?, the mint-list backup explainer in onboarding, Locked Ecash)
  closes with Got it in this style, never `glassButton()`. A reveal sheet makes
  Reveal the `glassButton()` main action and Copy this quiet style once the
  secret shows: the Backup sheet's recovery phrase now matches the private-key
  sheet, replacing the 2026-09-14 single quiet button that served both.)*
- **Text link — `.textLinkButton()`** (= `TextLinkButtonStyle`): the canonical
  borderless, text-only tertiary action. `.subheadline.weight(.medium)`,
  `.secondary`, press-dim to 0.6, disabled 0.4 — the same feedback family as
  `glassButton()`. The style owns font + color + feedback only; layout
  (full-width, padding, an optional leading SF Symbol like the "+" on "Add
  custom mint URL") stays at the call site, since text links range from inline
  ("Copy") to full-width ("Skip", "Add custom mint URL"). Used for "Skip" /
  "Skip for now", "Copy", and "Add custom mint URL". Defined
  in `ios/CashuWallet/Views/Components/LiquidGlassModifiers.swift`. Every
  inline Retry is a text link too (restore rows, Lightning Address, mint
  detail), so it dims while its retry runs. *(2026-12-10: Home's "View all
  activity" and the Retry in Receive ecash's fee row moved onto this style from
  a hand-styled plain button and the system default. "View all activity" drops
  from body to subheadline as a result.)*
- **Text link under a CTA — `.ctaStackTextLinkButton()`**
  (= `CtaStackTextLinkButtonStyle`): the text link that sits directly under a
  full-width capsule ("Receive Later", the onboarding chassis' skip slot). It
  takes the capsule's `.body.weight(.semibold)` and 18pt padding, in secondary
  ink with no fill, so the pair differs by fill and ink, never by type size.
- **Utility — `.buttonStyle(.plain)`** with a bare SF Symbol (no text label),
  often wrapped in `.liquidGlass(in: Capsule(), interactive: true)` when the
  symbol earns a glass surface. Reserved for **icon-only** actions: the
  unit-symbol toggle on the main wallet, the truncated Lightning address copy
  chip, the "Back" chevron, and inline chevron disclosures. Text links go
  through `.textLinkButton()`, not raw `.plain`.
- **Home action row — raw `.liquidGlass(in: Capsule(), interactive: true)`**:
  the Receive / Scan / Send triptych in `MainWalletView` uses inline glass
  rather than `glassButton()` because it needs `GlassEffectContainer` (iOS 26
  merged-glass effect) and three different shapes (Capsule + Circle + Capsule).
  Typography and padding match `FullWidthCapsuleButtonStyle` exactly
  (`.body.weight(.semibold)`, `.padding(.vertical, 18)`) so it reads as one
  family.
- **Send/Receive-method row (carve-out) — round filled icon buttons.** The Send
  and Receive sheets offer their "ways to send/receive" — Scan · Ecash · Tap /
  Scan · Ecash · Bitcoin — as a centered row of **circular** icon buttons
  (`CircularGlassIconButton`): a 72pt `.quaternary` circle, a monochrome
  `.title` SF Symbol, 40pt row gaps, and a one-word `.caption.weight(.medium)`
  label below, with `PressableButtonStyle` press feedback. The metrics mirror
  Android's `CircularMethodButton` (72dp circle · 32dp icon · 40dp gap) for
  cross-platform parity. This is Apple's sheet-action-circle
  pattern (Maps, Find My, Wallet) — deliberately **not** Liquid Glass: the row
  scrolls with the sheet's content, and the content layer gets no glass. Glass
  here would sit on the sheet's own glass background (glass can't sample
  glass) and turn near-invisible under the system Clear appearance; the
  semantic fill renders identically under Clear and Tinted and adapts to
  Increase Contrast. Same surface on all OS versions. The carve-out beyond the
  full-width capsule stays justified because the SF Symbol *is* the affordance
  (icon-only, no text on the surface).
- **Press feedback — `PressableButtonStyle`**: 0.97 scale on press down
  (`.snappy(0.09)`), spring back on release (`.snappy(0.18)`). Apply only
  where the glass style doesn't already carry feedback (the chooser
  cascade).

### History Rows

The canonical list pattern. Defined in
`ios/CashuWallet/Views/History/HistoryView.swift`.

- **Leading**: a single directional arrow on a soft neutral circle, via
  `TransactionIcon` — `arrow.down` for incoming, `arrow.up` for outgoing,
  16pt `.medium`, `Color.secondary` on a 36×36 `Color(.secondarySystemFill)`
  circle that reads cleanly against either canvas. The arrow is **always
  muted**: direction is carried by the arrow's orientation, never by colour.
  State colour lives only on the trailing amount (see the One Green Rule).
  Payment method (ecash / Lightning / on-chain) is no longer drawn here — it
  is named in the title text.
  *Carve-out (felt-influenced):* this replaces the earlier kind-glyph +
  corner directional badge model. Rationale: a single quiet arrow is more
  aligned with the "System Utility" North Star and removes redundant colour
  (the amount already signals direction and confirmation).
- **Title**: left-aligned, `.body.weight(.medium)`, single line. **Kind-first,
  capitalized kind, lowercase verb** across all six cases — "Ecash received",
  "Ecash sent", "Lightning received", "Lightning paid", "Bitcoin received",
  "Bitcoin sent". Single source of truth: `WalletTransaction.displayTitle`
  (Models.swift), reused by the History/Home rows **and** the transaction detail
  nav title, so a row and the sheet it opens always read identically. *(2026-06-01:
  was verb-first lowercase "Received ecash"; unified to kind-first.)*
  *(2026-07-21: a BOLT11 mint quote still awaiting payment titles as
  **"Lightning invoice"** — `isUnpaidInvoice` — flipping to "Lightning received"
  only once the invoice is paid. "Received" must never assert money that hasn't
  arrived; this also covers the expired state, which keeps the invoice title.
  Mirrors the request-row precedent `CashuRequest.displayTitle`.)*
  *(2026-12-16: the same rule for payments out. A Lightning payment the mint
  is still holding titles **"Lightning payment"**, with the bare muted amount
  of any pending row, until it settles as "Lightning paid" or "Payment
  failed". A sent token the user reclaimed titles **"Ecash reclaimed"**, its
  receipt Status reads **Reclaimed**, and it carries no X or red glyph: CDK
  closes a reclaimed send as failed, but the ecash is back in the wallet.
  `isPendingLightningPayment` / `isReclaimedEcash`.)*
  *(2026-09-30: a transfer between two held mints is one row titled
  **"Transfer"** with a two-way `arrow.left.arrow.right` in the leading circle.
  It is neither received nor sent: the amount is unsigned `.primary`, never
  green, and no received beat plays. CDK records the transfer as a Lightning
  payment at one mint and a Lightning receipt at the other;
  `MintTransferProjection` folds the pair into the payment's row when the wallet
  holds a record linking them, and leaves both rows as they are when it does
  not. While the destination has yet to issue, the row is pending and its detail
  says which leg is outstanding. The detail names both mints as From and To.)*
  *(2026-10-01: the title names where the ecash went, "Transfer to macadamia
  Mint", so a list of transfers can be told apart; a destination no longer held
  is named by its host. `WalletTransaction.displayTitle(mints:)` /
  `TransactionDisplay.title` stay the single source for the row, the detail
  title and search.)*
  *(2026-10-02: the on-chain counterpart — a deposit address nothing has reached
  yet titles as **"Bitcoin address"** — `isUnfundedAddress` — with no trailing
  amount (the any-amount request-row precedent), then **"Receiving Bitcoin"**
  once a deposit is seen, and "Bitcoin received" only once the mint has issued
  its ecash (amended 2026-11-29; a confirmation is not money in the wallet). Like an unpaid
  invoice it lists in History but not Home Recent, which only carries money in
  motion; past its quote expiry it reads Expired and retires its QR. Its row
  note and receipt Status use the shared on-chain vocabulary — see **On-chain
  receive status**.)*
- **Timestamp**: `.caption`, `Color.secondary`, immediately under the title.
  Formatted with `RelativeDateTimeFormatter(.abbreviated)` ("2 hr ago", "3 d ago").
- **Trailing amount**: `.system(.body, design: .rounded).weight(.medium)
  .monospacedDigit()`, `.contentTransition(.numericText(value:))`. Completed
  incoming → green `+amount`; completed outgoing → unsigned `.primary`; pending
  or expired → unsigned `.secondary`.
- **Never cut short** *(2026-12-04)*: the amount, its fiat line and the time
  are never truncated or split mid-number; the title gives way first, ending in
  an ellipsis. When they can't share a line (the accessibility text sizes on
  iOS; on Android, whenever the time no longer fits beside the amount, as with
  a nine-digit amount on a small phone or the largest font), the row stacks:
  title, time, then the amount and its fiat line at the start, and a stacked
  iOS amount scales down rather than being cut. iOS `TransactionRowView`,
  Android `LedgerRowLayout`.
  *(2026-12-10: the same rule reaches every row that carries an amount. Cashu
  Request rows use the ledger row's layout. A Mints-list row keeps its balance
  beside the name while the name has at least as much room as the balance,
  and moves it under the address otherwise. The mint picker's balance line,
  the mint detail Balance row and Home's fiat line stay on one line and scale
  down at the largest text sizes. Mint detail rows put the value under the
  label when it can't fit whole beside it. A long mint URL is cut in the
  middle, since mints on one host differ at the end of their paths.
  Amended the same day: the Mints list shows the address without its scheme
  (host and path). At the accessibility text sizes its rows put the icon above
  the text, mint rows and the Transfer, Add mint and Discover mints rows
  alike, so words wrap between words and never break mid-word. Mint detail's
  per-unit balance rows ("Balance (MSAT)") follow the main Balance row.)*
- **Edges** *(2026-12-04)*: History's and Home's rows run on under the tab bar,
  which fades them itself (Home's top mask reaches under the bar,
  `scrollEdgeFade(underTabBar:)`; it used to stop at the bar and cut the last
  row). On Android they stop above the floating tab bar, with no fade.
  The rule behind both is in the Overview (scroll edge effect) and the Android
  charter.
- **A date ahead of the clock** *(2026-12-04)* reads as the time or date it
  carries, never "Now" until it comes (a payment made on a phone whose clock
  was wrong). "Now" is within a minute either way.
- **Pending indicator**: none on the row. Pending is the muted `.secondary`
  amount alone (the `arrow.triangle.2.circlepath` refresh button was removed
  2026-06-01). Manual re-check is History pull-to-refresh
  (`syncPendingMintQuotes()` + `checkAllPendingTokens()`).
- **Separator**: none. Home and History activity rows flow on the canvas with
  spacing and section grouping carrying the rhythm.
- **Entrance**: none — rows appear in place. *(Retired 2026-07-06.)* The list
  once staggered its first eight rows in on appearance, but the History tab is
  swapped for `Color.clear` when unselected (`MainTabView.tabContent`, a
  deliberate "fast boot" lazy-mount), so `HistoryView` **remounts on every
  visit** and the `hasAppearedOnce`-gated stagger replayed each time — reading as
  an unwanted swoop-in on every Home→History switch, not a once-only flourish.
  Since the remount is load-bearing and can't cheaply be made to persist the
  flag, the entrance animation was removed outright: no offset, no per-row delay,
  no fade. Scroll-reset on filter change still animates via `.snappy(0.25)`
  (`proxy.scrollTo`); that is a reflow, not an entrance.

### Cashu Request Rows (inline in the timeline)

Cashu Requests sit **inline in the chronological transaction timeline**,
anchored to `request.createdAt`, grouped into the same TODAY / YESTERDAY /
THIS WEEK / … buckets as transactions. They are not pinned to a separate
section. Defined in `HistoryView.swift` → `cashuRequestRow(request:, staggerIndex:)`.

- **Leading**: `TransactionIcon(direction: .incoming)` — a muted `arrow.down`
  on the same 36×36 neutral circle as transaction rows (a Cashu Request is,
  structurally, an incoming-ecash event in waiting). Static: the row's amount
  and title carry the waiting → received transition, not the icon.
- **Title**: "Cashu Request", `.body.weight(.medium)`, single line. Stays
  the same across all states; the badge carries status.
- **Subtitle**: `formatRelativeDate(request.createdAt)`, `.caption`,
  `.secondary` — matches transaction rows exactly. Payment counts
  ("3 payments received") are not surfaced on the row or detail page;
  `CashuRequestDetailView` shows Total received instead.
- **Trailing amount** (`.body` medium primary with a `.subheadline` regular
  conversion, matching every other amount):
  - Fixed-amount + waiting: `amount` in `.secondary`, no indicator — the muted
    amount alone signals waiting (the target is visible while pending).
  - Fixed-amount + received: `+amount` in `.green`, monospaced digit,
    `.contentTransition(.numericText(value:))`. Cumulative for multi-payment.
  - Any-amount + waiting: no trailing element at all.
  - Any-amount + received: `+\(totalReceived)` in `.green`, cumulative.
- **Duplicate suppression**: when a payment lands, `WalletManager
  .receiveCashuRequestPayment` diffs the mint's incoming transaction ids
  before/after the receive, identifies the new CDK tx id, and stores it on
  `CashuRequest.receivedPayments`. `HistoryView` computes
  `requestClaimedTxIds` from the store and drops those transactions from the
  unified `filteredItems` list, so the request row is the *single*
  representation of the event. The CDK transaction record stays in storage
  (balance math intact); only the row is hidden.
- **Tap target**: a `NavigationLink` to `CashuRequestDetailView`. Transaction
  rows still open as a `.sheet(item:)`. The "requests are navigable content;
  transactions are modal records" asymmetry stays.
- **Long-press delete**: a `.contextMenu` exposes a destructive
  "Remove from history" entry that sets a `requestPendingDeletion` state,
  driving a `.confirmationDialog`. Confirm calls
  `CashuRequestStore.delete(id:)`. The deletion is local only — the encoded
  request remains valid for any sender still holding the QR; only the row
  goes away.

### Inputs

- **TextField** (Send/Receive): bare `TextField("placeholder", text:)` with no
  `.textFieldStyle`. Placement provides the affordance — typically inside a
  `.thinMaterial` `RoundedRectangle(cornerRadius: 14)` container.
- **TextField** (Settings): historically `.textFieldStyle(.roundedBorder)` — the
  system rounded style. *Carve-out (2026-07-05): the Nostr relay field dropped
  `.roundedBorder` for the `.thinMaterial`/`liquidGlass`
  `RoundedRectangle(cornerRadius: 14)` input used by `ImportP2PKSheet`, so the
  Nostr settings hub reads as one family with Locked Ecash. New settings inputs
  should follow that glass field, not `.roundedBorder`.* Any remaining
  `.roundedBorder` fields are legacy.
- **Amount entry**: never a raw TextField. The dedicated
  `ios/CashuWallet/Views/Components/AmountEntryView.swift` view owns this — a
  full-screen canvas with `CurrencyAmountDisplay`, fiat-primary toggle, mint
  selector, and inline number pad. Amount is a *moment*, not a form field.
- **Keyboards** *(2026-12-10)*: every field names its keyboard. Addresses a
  person types (mint and relay URLs) take the URL keyboard. Fields that only
  take machine strings (invoices, tokens, Cashu requests, nsec keys, seed
  words) take an ASCII keyboard with autocorrect and capitals off, so the
  keyboard opens on Latin letters whatever language keyboard is in use. Return
  does what the field's siblings do: on every mint-URL field it adds the mint.
- **Small controls inside a field** *(2026-12-10)* (Paste, Clear, a trailing
  glyph) keep a 44pt hit area without growing the row: pad the label, then
  cancel the growth with negative padding. When the button style sets its own
  content shape (`textLinkButton()`), put the negative padding outside the
  button, or the style's shape cuts the hit area back to the text.
- **Paste in Send and Receive** *(2026-12-10)* is the app's own text link:
  the word "Paste" in the bold label style at the field's end, with a 44pt
  hit area that doesn't grow the row. It reads the clipboard itself, so iOS
  shows its "Allow Paste?" prompt when the text came from another app; the
  system Paste button would avoid that, but its filled capsule stood out in
  the field and its width cut the placeholder short. Receive keeps Paste in
  place with an empty clipboard, and a tap then gives a light haptic. Send
  shows Paste only while the clipboard holds text.

### Sheets

Sheets are the dominant modal pattern. Full-screen covers are the full-screen
*payment pages* — token claim, scan-routed melt / Cashu-request pay, held
NUT-18 approval — screens that must read as brand-new with nothing visible
beneath. The camera scanner itself is a `.sheet` everywhere.

**Sheet-navigation contract** (mirrored on Android by `AuthenticatedShell`):

- **One flow surface at a time.** `NavigationManager` owns a single home-sheet
  slot (`WalletSheet`) and a single full-screen cover slot (`FlowCover`).
  Story progression *replaces* — either an in-place `.sheet(item:)` content
  swap (Send → Send Ecash, Receive → Bitcoin, Receive → Send payable) or a
  parked handoff via `NavigationManager.present`, which closes the outgoing
  surface and presents the next one from `onDismiss`. Surfaces never stack;
  the scanner self-dismisses before its result presents.
- **Dismissal abandons to the wallet.** Swipe-down or X from any flow surface
  lands on the screen beneath (normally Home) — never on an earlier sheet.
  In-sheet chevrons/pills own internal step-back.
- **Dismissal locks only while money moves.** `interactiveDismissDisabled` +
  a hidden/disabled close button during the irreversible execution window
  (melt executing, token generating, claim processing); every waiting or
  composing phase stays freely dismissible.
- **Interrupts defer until idle.** Deep-linked tokens and held NUT-18
  approvals queue in `NavigationManager` / `CashuRequestListener` and present
  only when no flow surface is open, the runtime is ready, and the app is
  unlocked. Nothing is dropped — skipped items re-present on the next idle
  transition.

Presentation styles:

- **Default**: `.sheet(item:)` + `.presentationDetents([.large])` +
  `.presentationDragIndicator(.visible)`. Use for any flow that has its own
  internal navigation (Send, Receive, Mints).
- **Adaptive**: `.presentationDetents([.medium, .large])`. Use for inspection-
  style sheets (Settings → Backup, single-mint detail).
- **Content-fit**: the unified Send/Receive input faces measure their body and
  drive `.presentationDetents([.height(measured)])` so Scan · Ecash · Tap stay
  thumb-reachable; later steps expand to `.large`.
- **Fixed height**: `.presentationDetents([.height(340)])` for compact
  confirmation surfaces (`AuthorizingOverlay`). Pair with
  `.presentationBackgroundInteraction(.disabled)` to lock the underlying canvas.
- **Sub-sheets on a sheet**: `CashuRequestDetailView` opens
  `CashuRequestMintPickerSheet` and `CashuRequestAmountPickerSheet` as nested
  sheets at `.presentationDetents([.medium])`. The parent stays put; the
  sub-sheet is a transient editor and dismisses on selection. Transient
  value-returning editors (mint/unit/amount pickers, in-flow scanners) are the
  one sanctioned exception to "never stack" — they return to the step beneath,
  they are not story progression.
- **Confirmation dialogs**: `.confirmationDialog(...)` for destructive
  actions (remove mint, sign out). Never a custom alert sheet.
- **Sheet background (carve-out, 2026-06-29)**: full-screen `.large` flows and
  `.fullScreenCover`s pin to the flat canvas via `canvasSheetBackground()` so they
  read seamless with home. Compact bottom-sheet pickers and choosers retain the
  shared elevated compact-sheet surface in both themes. History receipts are
  pages on the flat canvas *(since 2026-12-21)*.
- **Send with an empty wallet (2026-12-15)**: the sheet uses the shape of
  Home's "No Activity Yet" empty state: the ecash note icon from the Ecash
  rows, "Nothing to Send Yet", one line, then Receive as the quiet filled
  button. The note names what is missing; picked over the tray, a wallet and
  a paper plane, shown side by side. No zero amount: Home's zero balance sits
  right behind the sheet. Receive only moves to another sheet, so it is never
  the white primary. Android matches.

### Cashu Request Inspector

The signature surface of the NUT-18 receive flow.
`ios/CashuWallet/Views/Receive/CashuRequestDetailView.swift`. The view runs in two
contexts: full-screen when `UnifiedReceiveView` mints a fresh request, or —
from History — pushed as a page on History's navigation stack.
**Detail surfaces are always pushed pages, never sheets** *(reversed
2026-12-21)* — tapping any History item or Home transaction pushes the same
way, so the two never diverge into a push vs. sheet split. The same content scales to both
contexts.

- **QR**: 280×280 `QRCodeView(content:, showControls: false, staticOnly: true)`
  on a `Color.white` `RoundedRectangle(cornerRadius: 20)` with 16pt padding.
  White is intentional and one of the three explicit exceptions to "no
  `.white`" in the palette rules (the others being scanner overlay and QR
  contexts themselves). Context menu on long-press exposes Copy + Share.
- **Amount**: when set, rendered through `CurrencyAmountDisplay` at
  `primarySize: 32` so it doesn't compete with the QR but still reads as the
  dominant numeric element. *(Retired 2026-12-18: the Amount row carries it; see Request
  rows below.)*
- **Delivery state**: the idle QR has no waiting badge (a seen on-chain
  deposit replaces the QR; see **On-chain receive status**). A detected payment can
  show active claim progress or a recoverable error with Retry. Once credited,
  use the shared success screen and large amount; Done is explicit and secondary.
  Reusable requests retain their stored payment records and show Total received
  when returning to the request.

**Request rows (2026-12-19).** Under the QR the page lists its facts in the
app's shared detail rows, as the Lightning and Bitcoin requests, History and
the review screens do: label on the left, value on the right, a `pencil` on
what can be changed (`PaymentMetadataRow`, footnote type), all in one grouped
box (`DetailRowGroup`, The Grouped-Rows Rule, §5). An earlier draft drew its
own two-line grouped rows here; the page now shares the rows and the box with
every other screen. Android matches with
`InspectorRow` (`docs/android/DESIGN-ANDROID.md`). The page is built in
`CashuRequestInspector.swift`; the debug catalog shows it over fixtures at
`SHOW_COMPONENT_CATALOG=cashu-request-<variant>` (`any-nearby`,
`amount-connected`, `no-nearby`, `permission`, `bluetooth-off`, `worst`, and
`cycle`, which steps through every change below to watch it animate; add
`-xxxl`, `-ax3` or `-ax5` for large text).

Top to bottom, under the unchanged bar (close, "Cashu Request", Share):

- **QR**: the same `PaymentCodeCard`, 200–280 pt: it gives up height so the
  usual page fits an iPhone 17 without scrolling, and stops at 200 pt, after
  which the page scrolls.
- **Delivery notice** (Nostr key unavailable): first, under the code it is
  about, in the detail rows' note style (`noticeFollowsDetailRows`): no glyph,
  the title in the caution ink, the message secondary.
- **Nearby**, only when Nearby receive is offered: the radar
  (`NearbyReceiveRadar`): one centred footnote line with the pay screen's
  radar (`NearbyReceiveRings`) to its left at the line's height (18 pt,
  scaled with the text), two hairline rings with you as an ink dot at the
  centre. Visible, a ring of ink
  leaves you every 1.3 s (two rings, each 2.6 s, half a period apart) and the
  line reads "Visible nearby as" your name, the name in primary semibold.
  Each ring spreads on a cubic ease-out, fades in over the first 8% of its run
  and fades as (1 − t)², so it grows out of you and is gone before it slows
  by the outer ring; the first leaves you as you turn visible.
  Once a payer connects the rings rest, the payer shows as a smaller dot on
  the outer ring, their name takes the line ("Quiet Otter connected",
  or "Sender connected" with no name), and VoiceOver announces it. Then a "Nearby name"
  row with your name as payers see it, which opens the name sheet; it loses
  its pencil while a payer is connected, so the name can't change under them.
  Without permission or with Bluetooth off the rings and your dot dim and
  hold still, the line reads "Nearby is off." and then the fix, underlined in
  primary ("Allow Bluetooth", "Turn on Bluetooth", or "Open Settings" once
  permission was refused), and the field and line are one button; the name
  row goes. The button is 44 pt tall: the line's room runs up into the gap
  under the QR, so the page is laid out as if it weren't. Under Reduce Motion
  the rings never run.
  *(2026-12-20: replaces the status line and the setup row. A row whose value
  read "Allow Bluetooth" looked like a permission already granted, and when
  Bluetooth was missing the status line simply disappeared, so nothing said
  Nearby was not working. The radar says the state in words and shows it in
  the picture.)*
  *(2026-12-21: the picture was a field of dots with your monogram; it is now
  the pay radar's own rings. A dot grid with people on it is how Cash App
  draws Nearby payments, and borrowing the radar makes the request and pay
  screens two ends of one thing. The pay radar sweeps because the payer is
  looking; these rings go out because you are being found.)*
  *(2026-12-22: the rings sit to the left of the line on every phone, at the
  line's height, instead of at 84 pt over it. The big radar cost the QR its
  size, and the QR is what the page is for. The usual page keeps the code at
  its full size whatever Nearby is doing; a description, a total or an error
  still takes from it, as any row does. The dots keep a floor so they stay
  visible, and your halo stays inside the inner ring. The payer's slow ping
  went: at this size it ran over your own dot, and stillness says "found"
  better than another loop.)*
- **The request**: Amount (the amount, or "Set an amount" while any amount
  is accepted), Mint (its name, its host, or "Choose a mint" while any mint
  is), Unit, then Description and Total received when there
  is one. Unit has no pencil when the mint has one unit, and nothing edits
  while a Nearby payment arrives. Created is not on the page; the Details
  sheet carries the date.
- **Details**: the shared `PaymentDetailsButton` row, opening the same Details
  sheet.
- **New Request error**: after the rows in `DetailNotes`, glyphless.
- **Copy / New Request**: unchanged, pinned under the soft scroll edge
  (`safeAreaBar` on iOS 26), with 24 pt after the last line.

**Motion.** Only the existing roles (`CashuMotion`):

- A row, line or note that arrives or leaves fades while the space it takes
  opens or closes (`reflow`), uncovered from its top edge in step with the
  rows below moving (`AnyTransition.inspectorReveal`). Nothing slides in from
  a side, and the page never jumps.
- The Nearby line is one view in every state, so it changes in place: the old
  words blur out in 0.1 s, the new ones come into focus over `crossFade`, and
  the rings move with them to the line's new centre. Android fades through
  (`fadeThrough`). Two lines are never read at once. Under Reduce Motion
  nothing slides: the old line fades out, then the new one in, rings and all.
- New Request cross-fades the code on the same white card; the card never
  dims.
- The page appears in place: changes animate only once it is up, so Nearby
  arriving with the session plays no entrance. No row stagger (retired, §6).
- Reduce Motion: every one of these is a fade (`reducedFade`), with no
  uncovering.

### On-chain receive status

*Added 2026-10-02; rebuilt 2026-11-29.* An on-chain deposit takes minutes to
hours, so unlike the instant rails its sheet says, quietly and in place, what
is happening. Reviewers read the old "In mempool" Status value as a payment
that had arrived, and a single confirmation as money in the wallet when the
mint still wanted more, so the sheet now says "Pending" until the ecash lands.

- **Waiting:** the address QR, then the To route row ("Spending · <mint>"),
  Address, Amount ("Any amount") and the explorer link, the same card as the
  wallet's own address (see Savings and Spending → Receive, one card both
  ways). Without Savings the first row is Mint (the mint's name). Created and
  Details sit behind the ⋯ menu. No Status row and no waiting label. **Copy
  Address** is the primary button.
- **Seen:** once a deposit is seen, the amount takes the QR's place, in the
  same square so the sheet keeps its height, at the confirm amount size
  (`AmountLockup` `.amountConfirm` on iOS, `CashuTheme.type.amountConfirm` on
  Android). Under it, in body text and secondary colour, two lines: the stage,
  with a small spinner hanging to its left so both lines share one centre, and
  the confirmation count on its own line, never joined by a comma. The count's
  line stays reserved while empty so nothing moves when it arrives. The swap
  is a 0.2 s cross-fade, none under Reduce Motion.
- **Stage line:** "Pending" while in the mempool and while confirming,
  "Adding to wallet…" while the ecash is issued, "Retrying" while issuance
  retries automatically, all with the spinner. "Couldn’t add it yet", without
  the spinner, once retries need attention.
- **Count line:** measured against what the mint asks for: "0 of 3
  confirmations" in the mempool, then "1 of 3 confirmations", held at the
  required number. The requirement is the mint's NUT-04 on-chain
  `options.confirmations`, read from `/v1/info` directly because the CDK
  bindings do not carry it, and kept in `onchainMintConfirmations`. A mint that
  publishes none gets the plain "*n* confirmation(s)" and nothing in the
  mempool.
- **Title:** "Receiving Bitcoin" from the first sighting until the ecash lands,
  then the shared success screen.
- **Bottom button:** **Done** once the deposit shows, or **Retry Now** when it
  needs attention. The "…" menu gains **Show QR Code**, which brings the
  address back with its Copy button, and **Show Payment** to return.
- **Expired:** an address past its quote expiry with nothing paid keeps a
  Status row reading "Expired". It is the only Status row left on the sheet.
- The mint's counters outrank the block explorer, and a sighting outranks
  expiry. Each change is announced once (VoiceOver announcement, TalkBack
  polite live region) as one element: amount, stage, count. One model,
  `OnchainDepositStatus` on both platforms, feeds the sheet, the Home and
  History rows and the receipt.
- **Rows and receipt:** the row titles "Receiving Bitcoin" and shows "Pending"
  (or "Couldn’t add it yet") where its time sits; the receipt shows the same
  amount, stage and count, with no Status row, and **Retry Now** when it needs
  attention.
- **The QR never resizes** from in-place changes: `PaymentDetailContent` latches
  its size per quote; later growth scrolls.
- **Address** shows the address in the standard 8…6 cut so it can be checked
  against the sender's screen; tapping copies the full address.
- **Created** is not on the request pages (2026-12-20): when a request was
  made doesn't help anyone pay it. The Details sheet keeps the quote's
  creation time, the same date its History row shows.
- **Reuse:** Receive hands out the newest address at the mint that the mint has
  not credited and that has not expired; once money arrives, the next Receive
  gets a fresh address. A deposit still in the mempool does not block reuse —
  the sheet then opens on the payment, and **New address** in the menu gives a
  fresh one.
- **Lightning** keeps its own status line under the amount (unchanged by the
  2026-11-29 on-chain rebuild): "Adding to wallet…" in flight, "Payment
  received · retrying" while retrying automatically, and "Payment received ·
  not added yet" with a trailing retry glyph (`arrow.clockwise` / `Refresh`,
  set inline in the text; the line is the button) once retries need attention.
  Once an invoice is paid its "Expires in…" caption is gone: the expiry no
  longer applies.

- **Editable inspector rows** (Mint, Amount): see `row-inspector-editable`
  in the YAML frontmatter. Tap opens the appropriate `.medium`-detent
  sub-sheet. Selecting a value calls back into the parent which regenerates
  the request: the QR changes. Mint and Amount edits keep the request's id and
  its payments; a new Unit starts a new request, and the prior one stays in
  History.
- **Read-only rows** (Unit): same row shape, no pencil glyph, no
  tap target.
- **Row dividers**: the grouped box's own hairline between rows (The
  Grouped-Rows Rule, §5), not `CanvasDivider()`.
- **Actions**: two siblings via `glassButton()` — "Copy" (stays visually stable
  and raises the shared confirmation toast) and "New Request" (the same terms
  under a new id, with nothing received yet; the prior one stays in History). Order matters: the existing request lives on the left
  because it is the thing you'd usually share; the destructive-ish rotate
  lives on the right.

### Savings and Spending (route row and source list)

*Added 2026-12-10, rebuilt 2026-12-11 (was the Private switch).* The wallet's
own on-chain Bitcoin (BDK) sits next to ecash as a second source, never a
second wallet: one balance, one history, one Send and one Receive
(`docs/product/onchain-wallet.md`). The two sources are named for what they
are for: **Spending** (ecash at your mints) and **Savings** (your own
Bitcoin). User-facing text never says "private", "non-private", "rail" or
"on-chain rail"; internal names (`PaymentPrivacy`, `.private` = Spending,
`.standard` = Savings) stay.

- **The wallet picks, one quiet row says so.** `PaymentRouter.plan` picks the
  source (the remembered preference, balances, cost; Spending is never
  switched to Savings automatically). The review asks nothing: it names the
  pick in a **route row**, the first row under the hero on Send → Review
  ("From", value "Spending · <mint>" or "Savings") and right under the QR on
  Receive → Bitcoin address ("To", same values). Same row component and
  height as the other detail rows (`PaymentRouteRow` over
  `PaymentSourceDetailRow`, which holds a 44 pt row whether or not it has a
  chevron). Trailing chevron when there is another source; with one source
  the row still names it, without a chevron, and does nothing when tapped.
  Accessibility: label "Pay from, Spending, <mint>" / "Receive to, Savings",
  hint "Shows where this payment can come from" / "Shows where this payment
  can go"; Voice Control answers to "From"/"Pay from" and "To"/"Receive to".
  Not shown for Lightning, Cashu tokens and requests, a non-sat unit, or
  while Savings is unavailable (then today's screens: Send's last row is Mint
  with a chevron to another mint; Receive's first row is Mint).
  Why: most people never need to change the source, so the default is a
  statement, not a question; the override is one tap away.
- **Source list.** Tapping the route row opens the choice sheet
  (`PaymentSourceSheet` over `PaymentChoiceSheet`, see **One choice sheet**
  below) titled "Pay from" or "Receive to". One row per source: each mint
  that can pay (or take deposits) on-chain as "Spending · <mint>", then
  "Savings". One supporting line on Send: what the source can spend, then the
  fee from a real quote only, in words, "849,719 sat available · fee up to
  1,022 sat" (a mint's reserve) / "79,438 sat available · fee 281 sat"; a
  balance estimate shows no fee. On Receive: "Arrives at your mint" / "Your
  own address". Nothing trails a row but the checkmark (slot reserved so
  nothing shifts), so a long mint name keeps the title's whole width. The
  trade-off is said once, in the footnote: "Spending pays through your mint.
  Savings pays from your own Bitcoin, and its payments are public on the
  Bitcoin network." (Receive: "Spending arrives at your mint. Savings arrives
  at your own address, which is public on the Bitcoin network.") A source the
  router marked unaffordable or failed stays listed, disabled, its reason
  replacing the supporting text ("Not enough · 12,000 sat available", or the
  failure's first sentence). Mints the router didn't ask are judged by their
  balance. Picking a row closes the sheet and re-plans for this payment only
  (`RoutedPaymentSession.choose`): a Spending row selects that mint, Savings
  the on-chain rail. The list has the same rows and height whichever source
  is selected.
  Why: a third source (Lightning, PayPal) joins as a row, not a new control,
  and the trade-off (where it goes, what it costs) is visible where it's
  chosen. *(2026-12-12: the trade-off moved from every row to one footnote and
  the fee from the trailing edge to the supporting line; with a real mint
  name the rows wrapped to three lines and a bare number sat beside the
  balance.)*
- **One choice sheet** *(2026-12-12)*. Every choice on a payment (source,
  speed) uses one sheet, the app's own content-fit list (the mint picker's
  pattern: `NavigationStack`, inline title, measured height detent, drag
  indicator, `compactBottomSheetSurface`), never a second style. Choice rows:
  title in body, one supporting line in subheadline secondary, an optional
  quiet trailing fact, a reserved checkmark slot, at least 56 pt tall. Under
  one hairline, optional links (title, current value, chevron) that replace
  the sheet with their own. One footnote at the end. Picking a choice gives
  the selection haptic and closes the sheet; values on the screen underneath
  change in place. At accessibility sizes the sheet may open fully and
  supporting lines wrap. Android: `PaymentChoiceSheet` on
  `CashuModalBottomSheet` with `ListItem` rows.
  Why: the earlier `.medium` inset-grouped list stopped at half height over
  empty space and looked like Settings inside a payment; one sheet that hugs
  its rows reads as part of the review.
- **Preference per direction, saved on commit.** Send and Receive each start
  at their own remembered source (`sendPrivacyPreference`,
  `receivePrivacyPreference`, Spending by default). A pick in the list
  changes only the payment on screen; Send saves it when the payment is
  submitted, Receive when the shown address is copied or shared or a payment
  to it arrives. A mint deposit reopened from History shows that deposit
  whatever the preference.
- **Notes** go in the review's one reserved two-line note line, in the note
  ink (a caution is never red): "Not enough in Spending. Pay from Savings
  instead (N sat available)." (N is what Savings can spend) or "<the mint's
  failure, first sentence> Pay from Savings instead." while Spending stays
  selected with Send disabled; "Not enough in Savings, paying from
  Spending." (info) when Savings was preferred but Spending pays; and when
  nothing can pay, the selected source's own "Not enough in Spending. N sat
  available" / "Not enough in Savings. N sat available". When the other
  source can't pay there is no note: the list shows why.
- **One look for both sources (Bitcoin address).** Picking a source changes
  values, never the screen (onchain-wallet.md §8). *(Rebuilt 2026-12-12,
  onchain-wallet.md §9: quiet by default.)* Send → Review shows four rows
  under the compact hero, always all present, each one line at one 44 pt
  height with the values on one right edge (the chevron slot is reserved on
  every row, `PaymentSourceDetailRow`): **From** (the route row; **Mint**
  without Savings, with a chevron when another mint can pay), **Arrives**
  ("~1 hr"; "Custom · 5 sat/vB"; "Checking…" until rates or the mint's quote
  land; "Set a fee rate" when the server gave none), **Network fee** (exact,
  or "Up to N" for the mint's reserve) and **Total**. Then the reserved
  two-line note line and "Send ₿N" for both ("Try Again" in the same slot
  when the selected source couldn't price it). There is no segmented
  control, no Custom link and no Coins or Mint row on the review. Arrives has
  a chevron whenever there is something to choose (always for Savings; for
  Spending when the mint offers more than one speed) and opens **Speed**, the
  choice sheet: Fast, Normal, Slow, fastest first, each "Arrives in ~10 min"
  with what it costs from real numbers only (Savings: the rate, "12 sat/vB";
  Spending: the mint's reserve for its cheapest option at that speed, "Fee up
  to 1,554 sat"; a speed the mint doesn't offer isn't listed), then for
  Savings the links **Custom** (a sat/vB entry) and **Coins** ("Automatic" /
  "N coins", coin control), and the footnote "A higher fee confirms sooner."
  / "Your mint sets these fees." A re-quote shows the priced rows pending at
  their final height; no waiting face, no reflow, no sheet resize. The amount
  step's source is one line, "N available · Max", for the source the payment
  would take. Success is titled "Bitcoin sent" for both, with the pending
  clock and "Confirming" (Savings) or "Processing" (Spending) as the status
  line, and the rows Amount, To (the 8…6 cut), Network fee, Total, From
  ("Spending · <mint>" / "Savings"), then the extras (transaction ID; "View
  in Explorer" above Done for Savings). A broadcast with no definite answer
  wears the pending clock, "Checking Payment" and Check Again above Done; it
  never offers Try Again, which would pay twice.
  Why: a Lightning review is Network fee and Total; a Bitcoin address adds
  only what is true of Bitcoin alone, where it comes from and when it
  arrives. The segmented control, the rate, Custom and Coins made every
  payment look like an expert's; they are all still there, one tap deeper.
- **Receive, one card both ways.** A Bitcoin address receive is the same
  sheet at the same height whichever source it goes to: QR, **To** route
  row, Address (8…6 cut, tap to copy), Amount (or "Any amount"), "View
  address in block explorer", and **Copy Address**. The mint-only Created
  and Details live behind the ⋯ menu. Picking a source cross-fades the QR
  and the values in place; picking another mint fetches that mint's deposit
  address (the old one keeps being watched for the sheet's life).
- **History.** Savings rows use the shared row and the on-chain titles
  "Bitcoin received" / "Bitcoin sent" (one wallet, one vocabulary), the
  pending styling and "Pending" where the time sits while unconfirmed, then
  the date. No confirmation count on the row: a Spending deposit says one
  word there, and Savings matches it; the count is the receipt's Status. A Bitcoin receipt reads the same whichever
  source moved the money (§8): sent shows Amount, To (tap to copy), Network
  fee ("—" when unknown), Total, From ("Spending · <mint>" or "Savings"),
  Status, Date, then the extras (fee rate and block height for Savings, the
  transaction ID for both) and **Speed Up** (replace-by-fee, a `.medium`
  sheet: Normal / Fast / Custom, every rate at least the original + 1
  sat/vB) while an outgoing Savings payment is unconfirmed. Received shows
  Address, To ("Spending · <mint>", or "Savings" for the wallet's own
  address), Status, Date, then block height and transaction ID; the amount
  is the hero, not a row. There is no Private row. A
  Cashu-only wallet (no Savings) keeps its receipt rows (Mint, Address,
  Transaction ID) and its send status rows (Method, To, Amount, fee, Total,
  Mint); only the title, "Bitcoin sent", is shared.
- **Home balance.** One visible balance. Once Savings exists its spoken value
  adds the split: "Spending 849,719 sats, Savings 79,438 sats".
- **The mint is asked last.** A melt quote shows the mint the address, so
  while Savings is preferred the mint side is judged by its balance only and
  the address goes to the mint only once Spending is selected (preferred,
  picked in the list, or the only way). Picked, its rows wait in their
  pending state at final height until its quote lands.

### Settings → Savings

*Added 2026-12-10 as Settings → Bitcoin; renamed 2026-12-11; simplified
2026-12-30.* A plain "Savings" row under Payments (`bitcoinsign.circle`,
title, chevron, no supporting line), always listed, opening a page in the
Settings canvas style (`SettingsSectionGroup`, no `SettingsSectionFooter`
anywhere). Savings is on by default (onchain-wallet.md §1). No explanatory
sentences: every row says what it is. Why: the old screen read like a debug
panel; a status is a value, and a control that can't change is hidden, not
disabled with an explanation.

- **First section (no header; the screen is titled Savings):** a "Savings"
  `Toggle` row like the system's Bluetooth and Wi-Fi pages, shown only when it
  can change (hidden while Savings holds Bitcoin and in DEBUG force-network
  launches). When on: "Balance" (`creditcard`, follows the ₿/sat setting),
  "Incoming" (`clock`, only when above zero) and "Last updated"
  (`arrow.triangle.2.circlepath`; "Just now", "2 min ago", "Updating…",
  refreshed by a 30 s `TimelineView`). After a failed sync it reads "Couldn't
  update" with a trailing `arrow.clockwise` and the row retries on tap; pull
  to refresh also updates.
- **Move (slot):** an empty `moveSection` right after the first section, for
  "Move to Spending" / "Move to Savings".
- **Defaults:** "Pay from" (`arrow.up.right`) and "Receive to"
  (`arrow.down.left`), each a row like the screen's others: icon, title, the
  current source on the right with `chevron.up.chevron.down`. The row is the
  label of a `Menu` holding a `Picker` with Spending and Savings. Not a bare
  `.menu` `Picker`: outside a `List` it drops its label and shows only the
  value, centred. Every pick-one-value row on the Savings screens uses the
  same row (`SettingsMenuPickerRow`). Not `.inline` either: outside a `List`
  it falls back to a wheel.
- **Wallet:** Server (its host on the right) and Coins. Server: the server in
  use, an address field, Save, "Test connection", "Use default"; validation
  errors stay short inline notices. Coins is a native list; each coin has a
  trailing button-style `Toggle` with a lock ("Freeze" / "Frozen"), its
  accessibility label "Freeze coin of N sats". Empty: "No coins yet".
- **Backup:** "Public descriptor" ("Receive" and "Change" blocks, Copy and
  Share) and "Rescan" behind the shared confirmation sheet, which carries a
  second action here: "Rescan" (stop gap 20), "Deep rescan" (stop gap 100),
  Cancel, stacked.
- **Debug builds only (Developer):** one Network picker row
  (`SettingsMenuPickerRow`, Automatic uses the configured default, Bitcoin
  mainnet unless overridden via `-onchainDefaultNetwork` /
  `ONCHAIN_DEFAULT_NETWORK` / `-PonchainNetwork`), no footer.

### Notifications

- **Received delta beat** (home screen): when `cashuTokenReceived` fires, the
  hero balance rolls upward via `.contentTransition(.numericText())` +
  `.animation(.snappy, value:)` (the same numeric roll as the Send/Receive
  `CurrencyAmountDisplay`) and a transient **monochrome** `+amount` (`.secondary`,
  grouped through `AmountFormatter`, no unit, no directional arrow, no checkmark)
  takes over the fiat sub-amount slot beneath the balance, scaling in via
  `.scale(scale: 0.9).combined(with: .opacity)` / `.spring(0.5, 0.7)`, holding 2.5s, then
  fading as the fiat line returns; reduce-motion collapses it to an opacity
  cross-fade. The rolling total is the primary signal — the `+amount` just names
  the exact receipt. A `.success` haptic fires only for background receives whose
  poster sets `"homeHaptic"` (e.g. npub.cash); in-flow receives own their haptic on
  `PaymentStatusView` / `CashuRequestDetailView`, so the home beat stays silent to
  avoid a double-buzz. Defined in `MainWalletView` (`balanceStatusLine` /
  `receivedDeltaBeat`). *Amended 2026-07-05: de-greened — the green `✓` celebration
  was retired as corny; the balance roll now carries the moment.*
- **`ErrorBannerView`**: inline red banner for in-context errors. Screen-level
  async/system failures, `.footnote`, bordered. Prefer the `.errorBanner(_:)`
  modifier to pin it to the bottom safe area.
- **`InlineNotice`**: the control-tied notice for preconditions and validation —
  the thing that sits under a field or amount and says why you can't proceed.
  `.caption`, no border, optional `title`/`detail`/`tinted`. Shares
  `ErrorSeverity` with the banner. This is the surface most error copy uses
  (~38 call sites) and it was previously undocumented here.
  > These two disagree on body size and border, and are used interchangeably for
  > the same kinds of failure. See `inline-error-audit.md` for the divergence
  > inventory and the proposed collapse into one surface.

  *(2026-12-04: a notice that follows a screen's detail rows is no longer
  drawn this way. It sits under the rows' box at their size, with no glyph:
  `DetailNotes` on both platforms. See The Aligned-Note
  Rule, §5. A notice under a field or an amount keeps the look above.)*

### QR codes

Every QR in both apps is drawn by one shared style: iOS `QRCodeStyle.swift`,
Android `QrSymbolStyle.kt`, with the same geometry in module units.

- **Data modules are rounded squares**: inset 0.07 on each side (0.86 wide),
  corner radius 0.29.
- **Finder markers (the three big corner squares) are rounded**: outer 7×7
  ring at radius 2.2, its 5×5 gap at 1.3, the 3×3 centre at 0.9.
- **Alignment markers stay standard squares**, never restyled. Restyled ones
  made jsQR, a scanner common in web wallets, miss dotted codes even at full
  size.
- Black on white only, never inverted, with a one-module quiet zone inside the
  white card's own padding. Drawn as a vector path, so it is sharp at any size
  and for every animated (NUT-16) frame.
- Encoding is unchanged: CoreImage at error correction M on iOS, ZXing at its
  default L on Android.

Why: the plain square modules looked generic. Rounded squares were chosen after
real codes in six module styles, each with square and rounded finder markers,
were scored by ten scanner engines (Apple Vision,
Google ML Kit on a Pixel 6, ZXing, ZBar, WeChat, the browser engines) on clean
and camera-like images. They scan as well as the old squares: within ±2 of
144 tries on each platform. Rounded finder markers cost nothing outside
OpenCV's built-in detector, which can't find them. Full results:
[qr-style-scan-compatibility.md](qr-style-scan-compatibility.md).
<!-- 2026-12-20: "The QR codes in our application are pretty basic and very boring"; after side-by-side previews and scanner scores: "Go with rounded squares and rounded markers" -->

### Signature: ActivityOrb

`ios/CashuWallet/Views/Components/ActivityOrbView.swift` — a pulsing `circle.dotted`
SF Symbol that fades in (`.easeIn(0.3)`), rotates linearly forever
(`.linear(2).repeatForever()`), and fades out (`.easeOut(0.5)`) when work
finishes. Used as a quiet "something is happening in the background" indicator
that doesn't block interaction. The closest thing this system has to a logo
moment — and it is still a system glyph at a system color.

### Named Rules

**The CanvasDivider Rule.** Single-canvas detail screens such as Lightning
Invoice detail use `CanvasDivider` between rows. Raw `Divider()` is legacy.
There are no card stacks. Home and History transaction activity are an explicit
carve-out: their rows flow without hairlines, separated by spacing and grouping.

*Carve-out (Settings, 2026-06-28):* the Settings screen and its detail
subscreens drop hairlines entirely — rows flow on the bare canvas, separated by
section-group spacing alone, each with a plain leading SF Symbol
(`SettingsRowIcon`). A "Family wallet" treatment requested by the user. Settings
is no longer governed by this rule; History and the Lightning Invoice detail
still are. Icons stay plain and monochrome — no tile, no box, no color (the
Semantic-Only Rule holds).

**The Monochrome-Glyph Rule.** Iconography is monochrome SF Symbols at system
colors — never emoji, never `PaymentMethodKind.symbol` glyphs. *Carve-out
(currency picker, 2026-06-28):* a flag **emoji** is permitted as the leading
avatar in `CurrencyPickerSheet`, and only there — clipped inside the circular
`CurrencyAvatar` so it reads as a contained flag chip (the Family idiom), not
loose inline emoji. Everywhere else the no-emoji rule stands.

**The Plain-Button Rule.** Utility actions (close `xmark`, copy, refresh,
chevron disclosure) use `.buttonStyle(.plain)` with an SF Symbol. They do not
wear glass material unless the symbol genuinely needs the affordance of being
"an interactive surface" (the unit toggle, the lightning address chip). Most
of the time, plain is correct.

**The Singular-Button Rule.** When a button needs a surface, that surface is
Liquid Glass via `.glassButton()` (or, for the home action row, the inline
`.liquidGlass(in: Capsule(), interactive: true)` that matches it). There is no
stroked-capsule outline variant, no inverted-ink fill variant, no
`.buttonStyle(.bordered)`. Hierarchy between two CTAs comes from **order,
copy, and disabled state** — never from a parallel button vocabulary. A
"secondary" Liquid Glass button stacked under a "primary" one is intentional:
they are siblings, not parent-and-child.

**The Text-Link Rule.** A borderless, text-only tertiary action ("Skip",
"Copy", "Add custom mint URL") always goes through
`.textLinkButton()` — `.subheadline.weight(.medium)`, `.secondary`. Never
hand-roll the font/color on a `.buttonStyle(.plain)` text link; that is how
"Skip for now" drifted to `.footnote` while its twins stayed `.subheadline`.
This is a *typography* standard, not a surface — it does not contradict the
Singular-Button Rule, because a text link has no surface. Raw
`.buttonStyle(.plain)` is now reserved for **icon-only** utilities (see the
Plain-Button Rule). A leading SF Symbol on a text link (the "+" on "Add custom
mint URL") is allowed — it lives in the call-site label, not the style.

**The Iconless-CTA Rule.** Primary `glassButton()` CTAs at the bottom of a
sheet are **text-only**. No leading SF Symbol, no `Label(_:systemImage:)`,
no `HStack { Image + Text }`. The verb already lives in the label
("Copy Invoice", "New Request", "Send", "Pay"), so an icon next to it is
visual noise that reduces the typographic weight of the action. Copy controls
do not morph or relabel after activation; the shared top-center confirmation
toast is the only in-app success feedback. Context-menu entries are the exception: they
use `Label(_:systemImage:)` because iOS context menus expect an icon column
and look wrong without one. Small inline copy chips (Settings rows, the
truncated Lightning-address chip on the main wallet) also keep their icons
— there, the SF Symbol *is* the affordance because there is no text label.

**The Iconless-Row Rule.** Two-column detail rows — the metadata list on a
transaction receipt, the confirm-screen facts on a pay/receive flow, and the
preserved payment facts on `PaymentStatusView` (processing → success → failure)
— are **label + value only**. No leading SF Symbol, no `Label(_:systemImage:)`.
The label already names the field, so a glyph beside it is decoration that
competes with the value it is meant to introduce, and a column of unrelated
symbols reads as a toolbar rather than a receipt. Trailing affordances stay:
the `pencil` on an editable row, `arrow.up.right` on an outbound link, the
seal/caution glyph that qualifies a *value* (a locked-ecash key), and the
chevron on a switchable mint. Method/action rows (the Send and Receive entry
sheets, Settings navigation rows) are a different vocabulary and keep their
leading icons — there the glyph identifies a destination, not a field.

Transaction receipts group the status hero and amount with a 16pt/dp gap,
then separate that group from the detail rows by 24pt/dp. Detail rows use
12pt/dp vertical padding and native minimum row heights (44pt on iOS, 48dp on
Android) inside their grouped box (The Grouped-Rows Rule). A 12pt/dp gap
after the box leaves room before the actions. Stacked actions use a
12pt/dp gap, and the content ends with 16pt/dp padding above the native bottom
inset. The QR's size and white border stay unchanged.

**The Grouped-Rows Rule (2026-12-19).** A screen's detail rows sit in one
grouped box, the way each platform's Settings groups its rows. The rows
themselves are unchanged (label and value, the Iconless-Row Rule); the box
gives them an edge, so a receipt or a request reads as one block of facts
rather than loose lines between the amount and the buttons.

- **iOS** draws one rounded box (continuous corners, 26pt from iOS 26, 10pt
  before) on `Color(.tertiarySystemFill)`, with a `Color(.separator)` hairline
  between rows that starts at the text and runs to the box's trailing edge.
  The fill is translucent, so the same box reads on the white or black canvas
  and on the compact sheet's grey. A row that can be tapped turns
  `Color(.systemGray4)` while pressed (`DetailRowButtonStyle`).
- **Android** draws the same single box (2026-12-20, to match iPhone; it was
  Material 3 Expressive's segmented list, a piece per row with gaps): 24dp corners, a 1px `CashuTheme.colors.detailRowDivider`
  line between rows that starts at the text and runs to the box's end edge,
  the content clipped so a ripple stays inside. The fill is `surfaceContainer`
  on the canvas and `surfaceContainerHighest` on a sheet's grey
  (`LocalOnSheetGround`), where `surfaceContainer` would all but vanish.
- **Width.** The screen's content width, so the box lines up with the
  full-width buttons, up to 560pt/dp and centred on wider windows.
- **Rows inside.** The same on every screen: text 16pt/dp in from the box's
  edges, 12pt/dp vertical padding, 44pt / 48dp minimum height.
- **One box per run of rows.** A status line, the Nearby line, Android's Tap
  pill, an amount or a QR is not a row and stays outside. Notes about the
  rows follow the box (The Aligned-Note Rule).

One component per platform: `DetailRowGroup { … }` on iOS (each row its own
subview, so the hairlines fall between them) and `DetailRowGroup { … }` on
Android (each row one child, so the lines fall between them). It holds the rows on the
Cashu, Lightning, BOLT12 and Bitcoin request pages, History receipts and their
Details sheet, the Send, Cashu Request and scanner pay confirms, the sent
token, Receive Ecash, Transfer's review, pending ecash, the payment status
screens and Nearby's pay face. Nearby's discover list is people to choose
from, not facts, so its rows stay bare. The Mint detail page keeps its own sectioned
list, and the Estimated fee line over an any-amount keypad (the scanner's on
iOS, the pay face's on Android) stays a bare row: it belongs to the amount
being typed, not to a block of facts.

**The Aligned-Note Rule (2026-12-04).** A note that follows a screen's detail
rows (New mint on Receive Ecash, a failed payment on a pay confirm, a fee that
changed on Transfer, a failed status check on a receipt) belongs to the rows,
so it is set like them. Before, it was an `InlineNotice` at the page's own
inset, wider than the rows, a size larger, with a glyph at the screen's edge,
and read as a second layout under the first. Now:

- **Same column.** The box's width (the screen's content width, up to
  560pt/dp) and centring, with the text's left edge on the row labels' inside
  the box, 16pt/dp in (`paymentDetailColumn` on iOS, `detailGroupWidth` and
  the row padding on Android).
- **Same type.** The rows' size: iOS `.footnote`, Android the Payment
  `InspectorRow` style (`bodyMedium`). A title is semibold on its own line,
  the body regular in the secondary colour beneath it.
- **No glyph.** The words carry the tier. An error's title is red and a
  caution's is the caution's ink (see Pending Orange); an information title is
  primary. A note with no title takes that colour on its words instead, so an
  error never reads as plain secondary text.
- **Under the box**, like a section footer (2026-12-19; it was one hairline
  under bare rows before the rows went into a box): 8pt/dp below the box,
  12 between notes, no rule.
- **Accessibility holds.** VoiceOver still hears the tier first ("Caution.
  New mint. You haven't used…") and the announcement on appearance. TalkBack
  reads each note as one stop with the same prefix, through a polite live
  region.

One component per platform: `DetailNotes { InlineNotice(…) }` on iOS, which
sets the notices inside it in this style and draws nothing when it holds
none; `DetailNotes(notes = listOf(DetailNote(…)))` on Android. It applies only
where a note follows detail rows: Receive Ecash, the Lightning and Cashu
Request pay confirms (and the scanner's Cashu Request pay sheet on iOS),
Transfer's review, a pending send's recovery page, the Cashu Request page, and
a History receipt. A note under a text field or under an amount, a status
line, and a notice above a screen's rows keep their own look.

**The Retry Rule (2026-12-05).** When Receive Ecash can't reach the mint for
its fee, the page holds still through Retry: the warning stays in the hero and
only the button changes, to "Retrying…", for at least half a second. Swapping
the warning for a spinner flashed the spinner for a frame whenever the retry
failed at once, as it does offline. When the retry is answered, the warning
fades out and the amount fades in where it was (`SharedAxis.fadeThrough` on
iOS, `fadeThrough()` on Android), the first row goes from Amount to Fee the
same way, and the button's word changes in place. Mint, Memo and the New mint
note don't move. *(2026-12-20: a zero fee has no row, so when the retry finds
none the Amount row leaves and the box closes up under it; a fee above zero
still takes the Amount row's place.)* The first load stays a cut: it has
nothing to fade from.
The debug catalog's `receive-ecash-retry` page opens on the warning and
answers Retry, to see it without going offline.
<!-- From review on a phone: "when i tap retry, i see for a fraction of a
second a loading screen flicker and then quickly disappear. it looks super
janky", then "would be nice if the animation between these two states could
be a bit more elegant and graceful". -->

**The Confirmation Toast Rule.** Completed utility actions such as Copy use a
single top-center capsule with a short semantic message (for example, “Copied
Bitcoin address”). It enters with a restrained upward spring/slide and opacity,
exits with opacity only, never stacks, contains no status icon, and auto-dismisses
after roughly 2.2 seconds. Reduced Motion collapses the spatial transition to a
fade. One pass-through global overlay owns the toast for the entire app; screens
and native sheets must not mount competing hosts. The overlay stays at the
physical top center above sheets, their scrims, and any presenting-canvas blur.

**The One-Copy Rule** *(2026-12-10)*. Every copy in the app feels the same:
one light tick (the selection haptic, never a success buzz) and the shared
toast naming what was copied. Both apps route every copy through one helper
(iOS `Clipboard`, Android its equivalent), so no screen picks its own haptic
or skips the toast. A scanned mint URL is a copy like any other: the scanner
closes and the toast says "Copied mint URL".

**The Secret Clipboard Rule** *(2026-12-10)*. A copied seed phrase or private
key (nsec), and the Wallet Connect connection code (it carries a spending
key), stays on the phone and leaves the clipboard after **2 minutes**.
iOS marks it local-only, so Universal Clipboard never hands it to another
device, and gives it an expiry date. Android marks the clip sensitive, so it
is hidden in the clipboard preview and kept off cross-device sync, and clears
it after two minutes if the clipboard still holds it and the app is able to.
Every other copy is an ordinary one.

**The Opaque-String Cut** *(2026-12-10)*. A long machine string shown in a
row is cut to its first 8 and last 6 characters ("npub1abc…x9f2k0"), never
filled to the width or cut 12…12: invoices, addresses, tokens, Cashu
requests, npubs, locking keys, the Wallet Connect code and the text under a
Settings QR. The cut reads the same at every width and on both platforms.
Copy and Share always carry the whole value.

**The Fiat Decimals Rule** *(2026-12-10)*. The currency decides how many
decimals fiat shows, from the platform's currency data: two for
USD and EUR, none for JPY, KRW or VND, three for BHD. Where the two
sources differ (rupiah, forint and 16 others that ISO 4217 gives decimals but
CLDR writes in whole units), both apps follow CLDR, as Apple reads it, so the
same amount reads the same on both. The device's
region decides only the separators and where the symbol goes. Typed fiat on
the keypad has no decimal key for a currency with no minor unit, and the
smallest amount shown (the "under one cent" cut-off) is that currency's
smallest unit. Sats and bitcoin formatting are untouched.

**The Currency-Off Rule** *(2026-12-10)*. With the currency set to Off, no
fiat shows anywhere: no fiat line under an amount, no fiat keypad, and a saved
preference to type in fiat falls back to sats. A price cached while a currency
was on doesn't count as a price: it loads only while a currency is on, and
turning the currency off clears it. The keypad decides its unit through one
rule (fiat only with a currency on and a price loaded), on every amount screen.

**The Waiting-Face Rule** *(2026-12-10)*. A payment the mint hasn't confirmed
shows Waiting for Mint until its outcome is final, and the face follows it
there by itself: it re-checks with the mint every few seconds while it is
open, and moves to the failure face (with Try Again on a fresh quote) or the
success face as soon as the ledger has the answer. A payment the mint accepted
for settlement ("Payment Processing") is followed the same way. The face never
waits for the person to open History.

**The Returned-Funds Failure Rule** *(2026-12-10)*. A Lightning or on-chain
payment that fails after the mint returns the money shows one face on both
apps, whether it fails at once or later from Waiting for Mint: the red
failure glyph, the title Payment Failed (iOS keeps the Title Case of every
title on the status screen; Android writes "Payment failed", like the History
row), and the message "The payment didn't go through, and your funds are back
in your wallet." It offers Try Again as the primary action, which fetches a
fresh quote and returns to the review (the old quote is never sent again),
and Done under it, which closes the flow: nothing was lost, so leaving is as
safe as retrying. Failures before anything was sent keep their own messages,
and the Waiting for Mint face is unchanged.

**The Error-Under-The-Button Rule** *(2026-12-10)*. An error that answers a
button tap appears where it doesn't move that button: under it, or in space
held for it. A notice above a button pushed the button down just as the
finger came back for a second try. This covers the add-mint sheet, mint
detail (the Set as Default and remove errors and the "Couldn't refresh"
block with its Retry), Contactless, Lightning address setup, Import Nostr
key and Recover deposit. In a sheet that fits its content (Add mint), the
error's two lines are held from the first frame, so the sheet keeps its height
and nothing in it moves when the error appears. A notice that sits under a field and explains why
the button can't be used yet stays under the field. Mint error text in a
notice can be selected and copied with a long press, so it can go into a
support message.

**The Mint Card Exception (retired 2026-05-22).** The home screen no longer
carries a horizontal mint-card switcher. Mint browsing, active-mint selection,
and adding mints all live in the Mints tab; the home canvas now renders only
balance + actions + recent activity. With the carve-out gone, the
Flat-By-Default Rule applies uniformly across the app — no card stack is
permitted on any in-app surface. The only home-screen mint-related affordance
that remains is whatever the Mints tab itself surfaces. The home screen's
fixed top section (BTC chip, balance, fiat line, Receive/Send) is pinned via
`.safeAreaInset(edge: .top)` while the recent-activity list scrolls beneath
it, with a `LinearGradient` opacity mask fading rows to clear before they
reach the buttons. See `MainWalletView.swift` for the current implementation.

*Carve-out (Multi-unit balance pager, 2026-07-06).* When the wallet holds a
balance in more than one **unit** (sat + eur/usd/custom — mints can advertise
multiple units, NUT-04/05), the balance hero becomes a horizontal **pager**:
one unit's balance per page, swipeable, with system page dots
(`TabView`/`.tabViewStyle(.page)` in `MainWalletView.unitBalanceHero`). This is a
**deliberate, user-chosen** re-introduction of a horizontal swiper on the home
balance — surfaced against this retired-mint-card precedent with two flat
alternatives (a unit-chip menu, a supplementary sub-line) before the swipe idiom
was picked. It does **not** revive the mint-card switcher: it browses *units of
the same wallet*, not accounts; there is exactly **one hero number visible at a
time** (the Only-Hero-Number rule holds — no stat panel, no card stack); the
canvas underneath stays bare; and the pager appears **only** when the **active
(default) mint** advertises multiple units **and** a non-sat balance is held
(`HomeBalance.showsUnitPager`, 2026-07-06 refinement). A sat-only default mint
renders the single hero verbatim — no pager, no dots — even if a non-sat balance
is held at another mint (that balance still shows on Send + Mint Detail); switching
the default mint chip re-evaluates the gate live. Each page keeps the Tabular
Figure Rule (`.monospacedDigit()` +
`.contentTransition(.numericText())`); the sat page keeps its ₿/sat tap-toggle
and fiat sub-line, non-sat pages show the amount in its own currency (no fiat
conversion — eur is already fiat).

**The Balance Column Rule (2026-12-05).** The home balance runs at most 80%
of the screen's width (`HomeBalanceColumn` on iOS, `HomeBalanceWidthFraction`
on Android). A short balance stays at the full hero size well inside it; a
long one shrinks to fit it, through the platforms' own shrink-to-fit
(`minimumScaleFactor`, Compose `TextAutoSize`), which also covers the largest
text sizes. Before, the shrink only began at the screen's edges, so an
eight-digit balance filled the phone at 64 pt; it now settles near 52 pt on a
390 pt phone, a nine-digit one near 47 pt. One continuous rule, no steps by
digit count, so a balance never jumps a size as it crosses a threshold. The
debug catalog's `tabs-worst` page shows Home with a nine-digit balance.
<!-- From review on a phone, with ₿17,042,542 on Home: "when we have large
amounts like this the font is way too large for the big amount". Chosen from
three drawn side by side: the 80% column, the 28 pt page margin, and today's
edge to edge. -->

**The Private Balance Rule (2026-10-25).** Tapping the home balance steps
through bitcoin → fiat → private → bitcoin on the sat page, skipping fiat when
there's no fiat line (fiat off, no price, under 1¢), and unit → private → unit
on every other unit page, so the hero is always a button. Private
(`settings.hideBalances`) is a device preference that persists across launches
and wallet resets, and one switch for every page; leaving it always lands on
bitcoin. While private:
- the hero shows four fixed asterisks (`****`) and no ₿, sat or currency
  symbol, so neither the length nor the unit hints at the amount;
- the fiat line empties but keeps its slot, and the received beat reads `+****`
  with its usual timing and haptic;
- Recent and History rows show `****` with no sign, in the row's ink (green for
  a receipt), and the fiat line keeps its height without its value.

Screens opened on purpose keep real amounts: transaction detail, the Mints tab
and every pay flow. VoiceOver and TalkBack read "Balance hidden" and name the
next step ("Hide balance", "Show balance in sats"). iOS blurs the lockup into
the asterisks (`.blurReplace`) and Android uses the balance cross-fade; bitcoin ↔
fiat keeps its usual motion, and Reduce Motion fades on both.

**The Bar-Band Rule (2026-08-05).** Onboarding draws no navigation bar, but every
step reserves the same 44 pt band below the status bar, with two positions:
**leading = back** (`OnboardingBackButton`) and **trailing = help**
(`OnboardingInfoButton`, `?`, opening the ecash concept sheet). Neither position
is ever repurposed for anything but one circular glyph, and a step may leave
either empty. Welcome is the only step with the help glyph today.

This is why "What is ecash?" is **not** a chassis text link: as a tertiary it made
Welcome the only three-slot step, so the button stack visibly changed height the
moment you left it. In the bar band the chassis holds a steady two buttons, and
the title lands on the same line on every step either way
(`barTopInset + barHeight + titleGap` == `titleTopInset`). On iOS both
affordances are built from the same private `OnboardingBarButton` so they land on
identical geometry.

**Bar-band icons must set their content color explicitly.** The onboarding canvas
is painted with a background modifier, not a `Surface` — and only a `Surface`
provides an ambient content color. An icon that inherits the ambient value gets
the framework default (**black**) and disappears on the dark canvas. On Android
pass `IconButtonDefaults.iconButtonColors(contentColor = colorScheme.onSurface)`;
on iOS `.foregroundStyle(.primary)` already resolves per appearance. The Android
screenshot frame deliberately mirrors production here (background modifier, no
`Surface`) — wrapping previews in a `Surface` made them render correct while the
real app was black-on-black, which is exactly how this shipped unnoticed.

**The Seed Card Exception (2026-08-05).** The onboarding seed step
(`showMnemonic`) renders its 12 words inside a single container: Liquid Glass on
iOS 26+ / `.quaternary` below (`.liquidGlass(in: RoundedRectangle(cornerRadius:
14))`), `surfaceContainerHigh` at `RoundedCornerShape(14.dp)` on Android. This is
the **only** screen permitted a content container, and the carve-out is narrow on
purpose:

- The phrase is **one object the user must act on**, not screen content. Bare
  words on the canvas read as output; a container reads as a thing to handle.
- The card is **load-bearing for the gesture**. Tap-to-reveal previously targeted
  an invisible rectangle with no edges. The container is what tells you where to
  tap, so it is an affordance, not decoration — exactly the case the
  Glass-As-Surface Rule permits.

The canvas around it stays bare. The Flat-By-Default Rule and the No-Shadow
Absolute still apply to it in full: no shadow, no border, no per-word chrome
inside it. The `Copy` link and the "never share" caution sit **outside** the
card on the bare canvas.

*Amended 2026-08-08 — the entry card.* The exception now covers a second
surface: the word-by-word **seed entry** card on `restoreInput` (and its
Settings twin), which holds one word at a time behind up to two **empty ghost
cards** standing for the words still to come. This is the single place in the
app permitted anything resembling a card stack, and the carve-out is narrower
than it looks:

- The ghosts hold **nothing**. They are the *shape of what is left*, not
  containers for content — the No-Nested-Containers rule is about content
  inside content, and there is none here.
- They earn their place by answering "how much more of this is there?", which
  the rail alone answers abstractly and the deck answers physically.
- **Alpha and scale only, never blur.** Skia renders blur one level differently
  across hosts, so a statically-blurred ghost could never pass Compose golden
  validation on Linux CI — and iOS has to draw the identical thing.
- Everything else holds: no shadow, no border beyond the input hairline, no
  per-word chrome, bare canvas around the block.

Reference: Family's recovery flow. Do not generalise this to any other screen —
if a second surface wants a stack, that is a new argument, not this one.

Reference: Family's Manual Backup screen. Implemented in
`OnboardingView.showMnemonicStage` and `OnboardingScreen.SeedPhraseReveal` — on
Android the surface is drawn *inside* `SeedPhraseReveal` (clip + background
before the clickable, inner padding after) so the whole card is the tap target
and the screenshot previews cannot drift from production.

**The Share-At-Top Rule.** Any sheet that displays a shareable QR artifact —
Lightning Invoice (`ReceiveLightningView`), Cashu Request
(`CashuRequestDetailView`), generated ecash token (`SendView`), historical
transaction (`TransactionDetailView`) — places its Share affordance at
toolbar `.topBarTrailing`. The Share is either a bare `ShareLink(item:)`
(when the artifact ships as a plain string, e.g. a Lightning invoice or a
Cashu Request) or a `Button { showShareSheet = true }` that routes through a
custom share sheet (when the artifact needs URL-scheme formatting, e.g. an
ecash token gets the `cashu:` prefix via `CashuTokenShareSheet`). The QR
additionally carries a `.contextMenu { Copy + Share }` so long-pressers find
the same affordance — the doubled discovery is intentional, not a redundancy.
The bottom row is reserved for primary CTAs (Copy, Continue, New Request,
Send) and **never** carries Share. Aligning Share to one corner across every
artifact-display sheet makes it a learnable habit, not a per-screen guess.

## 6. Motion Vocabulary

Eight named animations carry the entire system. New custom motion must justify
why none of these fit before it earns its own name. All eight honor
`accessibilityReduceMotion` (existing code is not yet uniformly compliant; new
code must be).

1. **Row stagger** — *retired 2026-07-06.* History rows now appear in place with
   no entrance animation. The stagger (`.smooth(0.32).delay(index * 0.035s)`,
   gated on `hasAppearedOnce`) was meant to play once, but the History tab
   remounts on every visit (the `Color.clear` fast-boot swap in
   `MainTabView.tabContent`), so it replayed as a swoop-in on every visit and was
   removed. Left here as one of the seven slots for the record; the entrance
   vocabulary is now "appear in place." See §5 History Rows → Entrance.
2. **Badge symbol-replace** — `.contentTransition(.symbolEffect(.replace.downUp))`
   on the history-row directional badge, `.snappy(0.28)` keyed on
   `transaction.status` and `transaction.type`. Morphs `clock.circle.fill` →
   `arrow.down.circle.fill` / `arrow.up.circle.fill` when a transaction clears.
3. **Chooser cascade** — Receive/Send action sheet options reveal with
   `.smooth(duration: 0.32).delay(index * 0.07s)` on `value: revealed`. Each
   option fades in and slides 12pt from the leading edge. The cascade is the
   *only* place an in-app element animates from a *direction* rather than
   from a *scale or opacity*.
4. **Press feedback** — `PressableButtonStyle` scales to 0.97 on press
   (`.snappy(0.09)`), springs back to 1.0 on release (`.snappy(0.18)`).
   Color/opacity unchanged. Apply only where the glass surface doesn't
   already carry feedback; `glassButton()` ships its own pressed opacity drop.
   *Amended 2026-08-06:* the asymmetry is the point — feedback belongs on
   touch-**down** and must feel immediate, while the release is the system
   responding and can settle. `FullWidthCapsuleButtonStyle` and
   `TextLinkButtonStyle` had been shipping a symmetric `.snappy(0.18)` and now
   share the same 0.09-down / 0.18-up pair. Android states the identical ratio
   in its own measure (`fastSpatialSpec` down / `defaultSpatialSpec` up for
   scale; the effects pair for text-link opacity, which must not carry
   overshoot).
5. **Sheet cross-fade** — in-sheet flow swap, e.g. the home sheet's
   `.sheet(item:)` content morphing between `WalletSheet` cases (Send → Send
   Ecash, Receive → Bitcoin) or a flow flipping between two faces of one task.
   Each branch ships `.transition(.opacity)` and the container animates on the
   discriminator. Use this whenever a sheet has two faces of the same task;
   the alternative (push navigation, modal stacking) breaks the "the sheet is
   the unit of intent" principle in docs/product/PRODUCT.md.
6. **Payment-received celebration** — completed payments use the shared status
   screen: the fixed spinner slot becomes the green check with one restrained
   bounce and one success haptic. The title and amount fade in together; receipt
   details and the secondary Done action follow. The native modal stays mounted,
   with no sideways navigation or dismiss-and-present sequence. Done is explicit;
   successful payments do not auto-dismiss. Home keeps its quieter numeric balance
   update and monochrome received delta for payments outside the active flow.
   *Amended 2026-08-30:* a payment
   terminal **mounted directly at success** (a payment landing while a waiting
   face was up — receive invoice, token claim, ecash claimed) plays the same
   recipe as a **staged entrance**, because transitions and phase-keyed effects
   never fire on a fresh subtree's initial content and the celebration was
   silent there: beat 1 at ~100ms — the check materializes (blur 4→0, scale
   0.92→1 on the celebration spring) with the single bounce and the success
   haptic; beat 2 at ~220ms — title + message, opacity + an 8pt settle-rise on
   `.smooth(0.3)`; beat 3 at ~300ms — detail rows (6pt settle-rise, **no blur —
   money**) and the CTA (opacity only; hit-testable from frame 1 — the stage is
   decorative). The waiting face exits fast (`.easeInOut(0.2)` opacity). Failure
   and settlement-pending mounts stay deliberately still; morph-mounted
   instances never re-stage; Reduce Motion collapses the stage to today's
   single flat fade. The ≤8pt settle-rise is a *settle*, not a directional
   slide — it does not extend the chooser cascade's direction monopoly (#3).
   *Amended 2026-12-19:* on the morph (mounted while processing) the amount
   and the receipt rows are already up, so the payment landing changes only
   the glyph and the title; nothing fades in under them. The staged entrance
   above is unchanged.
7. **Active progress** — a native progress indicator represents work actually
   in flight, such as adding a detected payment to the wallet. Idle QR screens
   have no repeating waiting animation. A background poll or status check is
   not user-visible work and never shows a spinner or "Checking…" (removed
   2026-10-02: it flickered on every poll and jumped the layout). Reduce Motion retains clear state changes
   with opacity and removes decorative spatial movement.
8. **Route swap** *(added 2026-09-30 — Transfer)* — tapping the arrow between
   the From and To mints makes the two identities (avatar + name) travel to each
   other's slot on `.snappy(0.28)`, while the arrow makes one full turn and
   lands pointing down again: the mints trade places, the direction does not.
   *(2026-10-01: the From/To captions now carry the direction, so the control
   is the symmetric `arrow.up.arrow.down` in a Liquid Glass circle and makes a
   half turn on the same `.snappy(0.28)`. No bounce: bounce stays the
   celebration's.)*
   *(2026-10-01, retired: the route swap no longer animates. The mints, their
   names and their balances change places instantly, and a pick from the list
   lands the same way. The cross-slot travel read as a trading-app flourish,
   the digit roll made a different mint's balance look like a changed value,
   and every replacement tried (a directional cross-fade, a fade-through, a
   clipped per-slot push) read as either two names at once, a blink, or too
   much. The glyph holds still; the press scale and the selection haptic are
   the whole answer to the tap. Revisit only with a reason the user would
   notice missing.)*
   *(2026-10-01, reinstated at the user's request, in place and native: when
   a different mint takes a slot, that slot's name and balance line go through
   SwiftUI's own `.blurReplace` on `.snappy(0.28)`, keyed to the mint, so the
   outgoing mint blurs out as the incoming one comes into focus where it
   stands. Nothing travels between the slots and nothing is directional; the
   caption belongs to the slot and stays still, and the chevron keeps its
   place after the name. A pick from the list
   lands the same way. The glyph makes a half turn on `.smooth(duration:
   0.4)` (user-picked from a side-by-side of the options): symmetric, it lands
   on itself, and with no overshoot it settles square. Only the arrows turn,
   not the glass. The SF Symbols effects were compared and passed over: Rotate
   is a full spin on this glyph, Wiggle barely moves it, Draw breaks the arrows
   apart, and Bounce stays the celebration's. The balance is blurred for the
   length of the morph, a deliberate exception to "never on a money value":
   the number is not changing, the mint is. Reduce Motion: an opacity
   cross-fade on `.easeInOut(0.2)`, glyph still. Android: the same morph on
   `fadeIn(defaultEffectsSpec) togetherWith fadeOut(fastEffectsSpec)` with a
   4dp `morphBlur` mask, and the same half turn on a critically damped
   `Spring.StiffnessLow` spring, whose response matches `.smooth(0.4)`; the
   motion scheme's effects specs are faster and its spatial specs
   overshoot.)*
   None of the seven fit: this is the one place a slot's mint is replaced by
   another while the user watches, so the change has to read as a different
   mint rather than a changed number. *(The original recipe above, with
   balances rolling in place and identities travelling between slots, is
   retired; the 2026-10-01 notes describe what ships.)*

**Allowed easings.** `.smooth(duration:)` for entrances and reflows.
`.snappy(duration:)` for state flips and presses (.09 / .18 / .25 / .28 / .35
are the canonical durations). `.easeInOut(duration: 0.2–0.3)` for
cross-fades and value-driven container animations.
`.spring(response: 0.5, dampingFraction: 0.7)` for the celebration only.
`.linear(duration: 2).repeatForever()` for the ActivityOrb rotation only.
No bounce, no elastic, no custom cubic-bezier, no `.interactiveSpring`.

*(2026-11-26: these values now live in
`ios/CashuWallet/DesignSystem/CashuMotion.swift` as named roles: `press`,
`flip`, `settle`, `reflow`, `crossFade`, `stepSwap`, `reducedFade`,
`valueRoll`, `celebration`, `toastEnter` and `toastExit`. A call site names a
role, and `MotionGuardTests` keeps hand-typed curves from spreading. Two values
the list above left out are sanctioned by name. The confirmation toast enters
on `.spring(response: 0.38, dampingFraction: 0.9)`. The bare `.snappy`, which
is SwiftUI's half-second default, is `valueRoll` where a money value rolls to a
new value and `settle` where an error line or banner arrives. A bare `.snappy`
is never typed at a call site: it reads as quick while being the slowest curve
in the app. Anything tapped often takes `flip`, a quarter second; that covers
each digit typed on the number pad, the bitcoin and fiat flip on an amount,
the home balance step and the unit pager dots.)*

**Taps during a swap** *(added 2026-12-09)*. A leaving face, page or button
stops taking taps as soon as it starts to leave (`AnyTransition.leavesInert`).
A control that arrives in the spot the user just tapped ignores taps for the
length of the swap (`settlesBeforeTaps()`, `SharedAxis.duration`, kept under
Reduce Motion), so the second tap of a double tap lands on nothing; it looks
as it always does while it waits.

**Carve-outs** *(added 2026-07-06 — motion audit, design-motion-principles /
Jakub-Krehel production-polish lens; both refine the seven, neither adds a new
curve or a delight beat):*

- **Subtler exits.** Exits are quieter than entrances. An element that *enters*
  with move/scale + opacity *leaves* with opacity alone (or a ≤50% move). This
  applies to transient surfaces — the error banner
  (`.asymmetric(insertion: .move(edge:.bottom)+opacity, removal: .opacity)`),
  the celebration / received badges, and the home received-delta beat. The seven
  named animations keep their **entrance** recipes verbatim; only the removal
  edge changes. Honors `accessibilityReduceMotion` (reduce-motion is a plain
  `.opacity` both ways).
- **Blur-to-sharp materialize.** A blur radius `4 → 0` is an allowed *entrance*
  modifier on **confirmation glyphs only** — the payment-received celebration and
  `PaymentStatusView`'s success check — so the glyph comes *into focus* as it
  scales in, riding the existing `.smooth(0.3)` / celebration curve (no new
  timing). Never on a money value (Numbers Are Sacred), never ambient, always
  dropped under `accessibilityReduceMotion`. Bounce stays reserved for the one
  celebration beat: a failure or historical-review glyph never bounces.
  (`AnyTransition.materializeBlur` lives in `LiquidGlassModifiers.swift`; the
  onboarding exemption below additionally rides it on stage and headline
  entrances — pre-wallet only.)
- **Blur as a cross-fade *mask*** *(added 2026-08-06 — onboarding button-morph
  pass; **onboarding exemption only**, see below).* Distinct from the entrance
  modifier above: a 1.5–4 pt blur may ride **both halves** of a button's content
  or slot cross-fade (label↔label, label↔spinner, slot↔slot). The rationale is
  perceptual, not decorative — in an unmasked cross-fade the eye resolves the
  outgoing and incoming states as two distinct objects overlapping, so the
  change reads as a *replacement*. Blurred, they blend and it reads as one
  object *transforming*, which is what a morph is supposed to be. Because it is
  a mask, the usual "exits subtler than entrances" rule does not strip the blur
  from the outgoing half — a mask on one half only does nothing; the exit is
  instead made subtler by being *shorter* (~160 ms vs ~260 ms) and carrying no
  scale. Radii stay small: this must never be legible as an effect. Primitives:
  `AnyTransition.materializeBlur(radius:)` (iOS, already existed) and
  `AnimatedVisibilityScope.morphBlur(radius:)` (Android, `Materialize.kt` — the
  entrance-only `Modifier.materializeBlur()` cannot blur a child on its way out).
  Both no-op under reduce motion; Android additionally no-ops below API 31.

  **Reach differs by platform, and the asymmetry is deliberate rather than an
  oversight.** On iOS the morph lives entirely in `OnboardingChassis.swift`, so
  it is genuinely pre-wallet-only and stays barred inside the wallet proper
  until deliberately propagated. On Android it lives in the shared
  `PrimaryButton` / `GhostButton` (`ui/components/Buttons.kt`) and therefore
  reaches every CTA in the app. That is the correct call: the thing being fixed
  there is a **label→spinner hard cut**, which is a defect wherever it appears,
  and gating a component's own internal correctness behind a call-site flag
  would be worse than the inconsistency it avoids. Android's wallet-proper CTAs
  consequently gain the blur mask early; iOS's do not until the propagation
  pass, and until then the two platforms' non-onboarding CTAs are knowingly a
  half-step apart.

**Onboarding exemption** *(added 2026-08-05 — onboarding restyle,
docs/product/onboarding-restyle-brief.md, user-directed):* pre-wallet
onboarding surfaces — `OnboardingView`, `OnboardingChassis`, i.e. everything
before `completeOnboarding()` /
`completeRestore()` hands off to the wallet — are **exempt from the
seven-named-animation budget**. Nothing defined under this exemption may be
reused inside the wallet proper. The exemption's terminal beat is the **ASCII
handoff** (`OnboardingHandoff.swift` / `OnboardingHandoff.kt`): a full-screen
terrain curtain that sweeps down over the last onboarding screen, flips the
root gate at full cover, blooms once at center, then **erodes**: the opaque
scrim clears early so the wallet stands behind a terrain that is still there,
and the glyphs then dissolve level by level (`AsciiFieldTerrain.erosionAlpha`,
mirrored and pinned by `AsciiFieldErosionTests`) — the faint dotted plain
thins first, the contour ridgelines hold, and the ₿ peaks are the last things
over the balance. Nothing translates and no edge travels: a moving plane reads
as a slide and a moving edge reads as a wipe, and the last beat of onboarding
is neither. The only motion is the field's own drift and the bloom's release
swirl
— onboarding-owned, mounted at the app root only so it survives the teardown
it conceals, played exactly once, never referenced by wallet code. The wallet
composes beneath it with no entrance animation of its own. Two rules survive the exemption unchanged:
**Numbers Are Sacred** (the restored balance and the recovered-sats total keep
`.monospacedDigit()` + `.contentTransition(.numericText())`; no count-up, no
odometer, no roll) and **Reduce Motion** (every onboarding animation honors
`accessibilityReduceMotion` / `rememberReducedMotion()`; reduced-motion paths
are opacity-or-nothing). The shared cross-platform spec — Android expresses
the same intent with M3 Expressive motion-scheme springs per
docs/android/DESIGN-ANDROID.md rather than copying the tween values:

| Element | Out | In |
| --- | --- | --- |
| Stage swap | blur 0→6, opacity 1→0, ~180 ms ease-out | scale 0.96→1, blur 6→0, opacity 0→1, ~280 ms `.smooth`; overlaps the tail of *out* by ~80 ms |
| Element cascade inside a stage | — | 70 ms stride, reusing `stagger` (iOS) / `Modifier.riseIn` (Android) |
| Chassis container | never animates | never animates |
| CTA content change (label ⇄ label ⇄ spinner) | blur 0→2, opacity 1→0, ~160 ms ease-out | blur 2→0, opacity 0→1, ~260 ms `.smooth` (Android also scales 0.96→1) |
| CTA slot occupancy / style | opacity alone | scale 0.96→1, blur 4→0, opacity 0→1, on the step's own `.easeInOut(0.28)` (Android: M3 `defaultSpatialSpec` height spring, blur 3) |
| Press feedback | existing 0.97 scale, `.snappy(0.09)` down / `.snappy(0.18)` up | — |
| ASCII field vault morph (welcome ⇄ restoreMethod) | terrain deforms into the vault door riding the step's own `.easeInOut(0.28)` (Android: `defaultSpatialSpec`) — per-cell brightness lerp, never a crossfade; the mask's opaque ramp shortens to end at the door's top edge in the same scalar | vault dissolves back into terrain on retreat, same transaction; Reduce Motion snaps — the end states differ (terrain vs vault), so the swap stays legible without motion |

Three notes on that table, all added by the 2026-08-06 button-morph pass:

- **"Chassis container never animates" means the container.** Its padding,
  background, and position are fixed. The *slots inside it* do animate their
  height — that is how the stack grows upward from its fixed bottom edge as a
  step's action set changes, and Android has always done it
  (`SizeTransform` in `OnboardingChassis.kt`). iOS previously had no slot
  transition at all and snapped; it now matches.
- **"CTA content change" is one transition, not two.** Label→label and
  label→spinner are the same morph: iOS keys a `CapsuleContent` enum, Android
  uses a nullable label (`null` == loading) as the `AnimatedContent` target.
  Branching the spinner *outside* the animation — which is what Android shipped
  until now — produces a hard cut, and it was the single most visible snap in
  the flow.
- **The CTA never resizes mid-morph.** iOS reserves the footprint with an
  invisible spacer glyph (the device `PaymentStatusView` already uses for its
  CTA); Android's 64 dp `heightIn` covers both label and spinner already.

The welcome stage carries **no figurative ambient piece**: the note ↔ token
morph that shipped with the restyle was cut on 2026-08-05 (user-directed) — an
idle loop earning nothing after the first launch. What it carries instead is
the **ASCII terrain field** as texture — on welcome it runs tall: clear
behind the header, a long fade to opaque, filling the stage's slack. Since
2026-08-09 (second pass, same day as the extent settle it supersedes) the
pair's screen-change cue is the field's **material**: on restoreMethod the
terrain morphs into a **vault door** (`AsciiFieldVault` — rings, spokes, ₿
bolts, and a ₿ monogram as a procedural brightness field through the same
glyph ramp, its ink modulated by the live terrain field itself so the
ridgelines keep crawling through the door's structure; the brief §4 amendment
is the sanctioned exception that permits it). The drawn layer is full-window on **both** steps and never
moves (glyph positions are a function of layer size — a resizing layer would
make the texture swim and re-hash); one 0…1 morph scalar riding the step
transaction lerps every cell's brightness terrain → vault and shortens the
mask's opaque ramp to end at the door's top edge — the clear line behind the
header never moves. Band mode (the old restoreMethod bottom band) survives in
`AsciiFieldLayout` as pure math and tests; no step rests on it. The vault is
authored at fixed size (outer ring r146, reach 157 grid units), centered in
the free region between header clearance and chassis, and does not scale with
the window. `AsciiFieldLayout` / `AsciiFieldVault` on each platform are the
single statements of that geometry and material, pinned by
`AsciiFieldLayoutTests` / `AsciiFieldLayoutTest`, the vault parity vectors
(`AsciiFieldVaultTests` / `AsciiFieldVaultTest` — generated from the design
mock's Python), and the compose layout-invariant test.

Exits stay subtler than entrances throughout (the carve-out above). The
layout grammar (revised by design review 2026-08-05): **every** step, welcome
included, titles itself at the top (`OnboardingStepHeader`, riding the stage
swap) with its actions anchored to the bottom edge and a circular Liquid Glass
back button
(`OnboardingBackButton`, `.quaternary` pre-26) wherever a retreat exists.
Every step's title lands on the same line whether or not it has a retreat:
the back button fills a bar band below the safe area, and a step without one
(the terminal restore screens) **reserves that band** instead of riding up
against the status bar — the title has to stay put across the stage swap.
`OnboardingMetrics` (`OnboardingChassis.swift`) is the only place that
geometry is stated; no step hand-rolls its own top spacing, and no stage
re-applies the header's gutter. Android states the same rule in its own
measure — see UX_SPEC.md §2.
The indicator slot is resolved as "no indicator" (the flow branches into
paths of different lengths, so page dots would imply a linear path that does
not exist).

"Anchored to the bottom edge" means the bottom of the **available content
area**, which the software keyboard shrinks. `restoreInput` deliberately raises
a keyboard on arrival (see below), and the chassis rides up with it — iOS via
`.safeAreaInset(edge: .bottom)`, Android via `imePadding()`. The UI tests
measure against that edge, not the window, or the invariant would read as
broken on exactly the step that exercises it hardest.

`restoreInput` is the one step that **focuses on arrival**. Word-by-word seed
entry is keyboard-driven from the first frame, so the "land calm — don't pop
the keyboard on arrival" rule that `restoreMints` keeps is suspended here, and
only here. On iOS that also means all smart-substitution traits and
`inlinePredictionType` are off — not for tidiness, but because the predictive
bar changes the keyboard's height, which would move the CTA mid-step. Android
cannot suppress Gboard's strip; `imePadding()` absorbs the difference.

The step's progress rail carries one gesture beyond tap-to-jump: press-and-hold
then drag scrubs through the words, the focused word updating live with one
selection tick per word change, releasing wherever the finger is. The
long-press gate is the whole design — quick taps never satisfy it and plain
drags still scroll, so it adds nothing to either path's cost.

## 7. Do's and Don'ts

### Do

- **Do** reach for system semantic colors first: `Color.primary`,
  `Color.secondary`, `Color.accentColor`, `Color(.systemBackground)`,
  `Color(.separator)`. The only acceptable state colors are `.green`,
  `.orange`, `.red`, and they appear at full opacity for foreground or at the
  stated tints (10% for pending, 18% for error).
- **Do** apply `.monospacedDigit()` and `.contentTransition(.numericText())`
  to every value that represents money, every time. Balance, amount, fee.
- **Do** use `Capsule()` for full-width primary and secondary buttons, and
  `RoundedRectangle(cornerRadius: 12)` for inline chips and notifications.
  Stick to the spacing scale (4, 6, 8, 12, 16, 20, 24, 28).
- **Do** branch with `if #available(iOS 26.0, *)` for Liquid Glass and provide
  a quiet `.thinMaterial` or `.quaternary` fallback. Never ship a Liquid Glass
  surface that breaks on iOS 18.
- **Do** use `CanvasDivider()` when a single-canvas detail needs explicit row
  separation. Home and History transaction activity intentionally omit it.
- **Do** name iOS text styles (`.body`, `.largeTitle`, `.caption`) so Dynamic
  Type scales for free. Pair balance/amount text with `.minimumScaleFactor(0.5)`
  and `.lineLimit(1)` so AX5 doesn't truncate a money value.
- **Don't** add an entrance stagger (or any offset/fade swoop-in) to a list that
  lives on a tab. The History tab remounts on every visit (`Color.clear` fast-boot
  swap), so a "play once" entrance replays as an unwanted swoop every time. Rows
  appear in place; reserve motion for reflows (`.snappy(0.25)` scroll-reset) and
  explicit user actions (the chooser cascade), never for arriving at a tab.
- **Do** swap in-sheet faces with a 0.25s opacity cross-fade
  (`.transition(.opacity)` + `.animation(.easeInOut(duration: 0.25), value:)`)
  rather than pushing a sub-view through a `NavigationLink`. Sheets are units
  of intent; cross-fade keeps the unit intact. Push navigation is for
  content-detail relationships.
- **Do** open small attribute editors (mint, amount on a Cashu Request) as
  nested sheets at `.presentationDetents([.medium])` and dismiss on selection.
  The parent's context never leaves the screen.
- **Do** promote the parent sheet's detent programmatically when its content
  outgrows the current size (e.g. flipping from a paste-token form at
  `.medium` to a freshly-built Cashu Request at `.large`). The detent serves
  the content, not the other way around.
- **Do** honor `accessibilityReduceMotion` on every custom animation. (The
  current named animations are not yet uniformly compliant; new code must be.)

### Don't

- **Don't** define a custom `extension Color`. There is no `Color.cashuOrange`,
  no `Color.brandInk`. If you reach for one, the design has drifted.
- **Don't** use `.black` or `.white` outside the scanner overlay and QR code
  contexts. Use `Color.primary` and `Color(.systemBackground)` instead.
- **Don't** color a pending row green, an outgoing badge green, a chevron
  green, or anything other than a completed-row amount or a confirmed
  *incoming* directional badge. **The One Green Rule.**
- **Don't** ship a loud "PENDING" pill or any full-saturation orange chip. The
  quiet-pending principle is encoded in `clock.circle.fill` over secondary
  text and `.opacity(0.1)` orange backgrounds.
- **Don't** drop a `.shadow(...)` modifier on a card, a button, or a row, ever.
  **The Flat-By-Default Rule** is absolute — there are zero shadows in the app
  (see the No-Shadow Absolute). Depth is materials and hairlines.
- **Don't** ship the **hero-metric SaaS panel**: big number on tinted card,
  small label below, supporting stats around it. The balance is the only
  hero number the wallet gets, and it lives on the bare canvas. *Mint
  cards (see The Mint Card Exception in §5) are not stats — they are
  first-class account surfaces, and they earn the carve-out for that
  reason. No other "supporting tile" pattern qualifies.*
- **Don't** wrap a screen's content in nested cards or in a single full-bleed
  container with `cornerRadius: 16`. Use the bare canvas + `CanvasDivider`.
  *The mint card row on home is a horizontally-scrolling row of Liquid Glass
  tiles, not a container wrapping content — the canvas underneath is still
  bare, and the transactions list below sits on it directly.*
  *The onboarding seed phrase is the one screen with a content container — see
  The Seed Card Exception in §5. It earns it because the card is the
  tap-to-reveal affordance, not decoration. Do not generalize it.*
- **Don't** introduce a display font, a serif pairing, or a custom-loaded
  `.otf` **on iOS**. SF system styles only — see §3 for why this is an
  iOS-specific rule and why Android bundling Inter does not contradict it.
- **Don't** write a bare `.system(size: N)`, a literal `.tracking()`, or a
  reserved height as a constant. Roles carry all three; `TypographyGuardTest`
  fails the build on the Android side and the same rule holds on iOS.
- **Don't** hand a pre-joined amount string to a hero. Pass `AmountParts` so the
  unit can be subordinated.
- **Don't** create a new modal for each state of a payment. Lightning Address
  intentionally uses one native full-screen modal for QR, claim feedback, and
  success. Before showing the QR with checks enabled, capture the IDs of
  invoices already paid or issued. Retain that baseline across foreground changes;
  a positive credit for a new invoice at the same address can confirm receipt
  regardless of the phone clock or an absent server timestamp. Other payment
  flows retain their existing native presentation host.
- **Don't** add bounce, elastic, or new `.spring` parameters outside the
  named eight (see § Motion Vocabulary). The single allowed spring is the
  payment-received celebration at `(0.5, 0.7)`; everything else lives in
  `.smooth(0.32)`, `.snappy(0.09–0.35)`, or `.easeInOut(0.2–0.3)`.
- **Don't** push a sub-view inside a sheet when the inner state is just
  another face of the same task. Use the 0.25s opacity cross-fade. Push
  navigation inside a sheet is reserved for content-detail relationships
  (a history row opening its transaction detail).
- **Don't** spawn a new sheet, full-screen cover, or alert for an attribute
  edit that fits in three rows. The right pattern is a `.medium`-detent
  sub-sheet that closes itself on selection.
- **Don't** echo the anti-references from docs/product/PRODUCT.md: no gamified crypto-app
  confetti, no neon-on-black "crypto default" palette, no mascots, no
  signature gradients, no holographic borders, no glowing rings. Money is not
  a game and the wallet should not fight iOS for attention.

Reusable Invoice request details retain their QR and total received. Stored
payment records remain available, while the payment-count banner is omitted.
Individual settled payment receipts show the success checkmark and do not expose the reusable offer QR, Copy, or Share actions.
