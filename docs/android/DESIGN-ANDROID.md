# DESIGN-ANDROID.md — the Android design charter

**Charter (2026-07-08): Android-first, Material 3 Expressive, no iOS constraints.**

The iOS app's `DESIGN.md` governs **what** the product does — screens, flows,
copy intent, feature semantics. It never governs how Android looks, moves, or
feels. Android is a first-class native app: if a choice would make the app feel
like a port, make the Android-native choice instead.

- **Parity is the same result, not the same effect.** Never recreate an iOS system
  effect that Material doesn't have (the scroll edge effect, Liquid Glass) on
  Android with custom drawing. Use Material's pattern for the same job, and if
  Material has none, add nothing.
  Scroll edges: lists meet the navigation bar at its hairline, with no fade, and
  fixed buttons over scrolling content get `scrollEndDivider` (a hairline while
  there's more below, as Material's dialogs and lifted app bars do). Once such a
  page scrolls, it ends with `spacing.section` (24 dp) of room after its last
  line, as on iOS (`minHeightWithEndRoom`, or bottom padding inside the scroll).
  `ScrollEdgeFadeGuardTest` fails on any new `scrollEdgeFade` call; the four
  that predate this rule (Home under the pinned balance, three in the Restore
  flow) are allowed until they are settled on their own.
  Why: use whatever native option Android has.
  <!-- 2026-12-04: "no let's just use whatever android native option they have"; then "yes" to Android being native everywhere -->

---

## 1. Foundations

### Color — monochrome inverted ink
- **Custom zero-chroma scheme** (`LightInkColorScheme` / `DarkInkColorScheme`
  in `ui/theme/Color.kt`, applied in `ui/theme/CashuTheme.kt`): white canvas +
  black ink in light mode, black canvas + white ink in dark mode — the brand
  identity shared with iOS ("inverted ink"). All neutrals are pure grays.
- **No Material You dynamic color** (locked decision, 2026-07-09): the palette
  must never shift with the wallpaper. Brand > Monet.
- Full M3 color roles are still used as designed: filled primary CTAs (black on
  light / white on dark), tonal secondaries, `secondaryContainer` nav
  indicator, tonal surface-container tiers (gray ramp). Components stay stock
  Material — only the palette is branded.
- **Semantic state hues stay fixed** (received green / pending orange / error
  red via `CashuColors` + the `error` role) — chromatic color is reserved
  exclusively for payment state.
- **A caution in words is never red** (2026-12-04): the note under an amount,
  the title of a note after detail rows and a mint's problem on Transfer take
  `CashuColors.cautionText` through `noteColor`: the plain ink in light mode,
  systemOrange (`#FF9F0A`) in dark. `onPendingContainer` (`#96500A`) keeps its
  other jobs, the caution glyphs, pending status values and filled notices.

### Type — Geist on the M3 scale
*Rewritten 2026-08-03.*

- **Geist Sans and Geist Mono, bundled** (`res/font/geist.ttf`,
  `geist_mono.ttf`; SIL OFL 1.1, surfaced in Settings → Licenses). Android-first
  carve-out, user-directed: iOS keeps SF Pro because SF Symbols are metrically
  bound to it and system-presented surfaces cannot be restyled. Neither cost
  applies here — Compose renders its own text and every M3 component reads
  `MaterialTheme.typography`, so the swap is total.
- **Source the GitHub release build, never Google Fonts.** The Google Fonts
  build strips the full OpenType table; if it were substituted,
  `withMonoDigits()` would silently no-op and every amount column would start
  jittering with no error anywhere. `GeistFontTest` parses the shipped files and
  fails the build if `tnum`, `ss09`, the `wght`-only axis set, or the declared
  cap/ascent ratios are wrong.
- **Sizes, line heights and tracking are Material's own.** Geist's cap height
  (0.710) and x-height (0.530) are within a thousandth of Roboto's, so
  Material's Roboto-tuned reading tracking transfers unchanged rather than
  needing a Geist-specific table. Measured, not assumed.
- **`ui/theme/Type.kt` owns everything.** `CashuTheme.type.*` supplies twelve
  app roles on top of the Material scale. `TextStyle.atSize(size, leading,
  trackingEm)` is the only sanctioned way to change a size — a bare
  `copy(fontSize = …)` orphans the line height, which is how the entry hero came
  to set 64sp type in a 52sp box, a 0.81× ratio that crops the glyph.
  `TypographyGuardTest` enforces this with an empty allowlist.
- **The amount ladder is four rungs**: `amountHero` 52sp (balance *and* live
  entry — one component, `ui/components/AmountHero.kt`), `amountConfirm` 40sp,
  `amountCompact` 28sp, `amountRow` 16sp. Typed by role, never by point size.
  52 rather than 56 because Geist sets ~7% wider than Roboto.
- **The unit is subordinated, not set at parity.** Formatters return
  `AmountParts`; `AmountHero` composes value and unit as two runs of one string
  (one `Text`, so autosize scales both together) with a unit word at half size,
  one weight down, secondary ink, baseline-aligned.
- Money always chains `withMonoDigits()`. The mono roles add `withSlashedZero()`
  — via **`ss09`**, since Geist ships no standard `zero` feature.
- **Weight carve-out (2026-07-10, user-directed):** tab titles render **Bold**
  via the shared `ui/components/TabTopBar.kt`, so every top-level tab's
  collapsing title is identical by construction. Native collapse-on-scroll is
  unchanged.

### Shape — stock M3
- `Shapes()` defaults (`ui/theme/Shape.kt`); `CapsuleShape` available.

### Motion — M3 Expressive springs
- `MaterialExpressiveTheme` + `MotionScheme.expressive()`: spring physics drive
  component motion. New motion should use `spring(...)` specs (or motion-scheme
  tokens), not hand-tuned tweens. Choreography constants that are literal iOS
  copies (70ms stagger step, 1100ms waiting-pulse, 900ms spinner period) live
  in `ui/theme/Motion.kt` (`CashuMotion`).
  *(2026-11-26: the two recipes that used to be typed at every call site are
  named there too. `quietSpec()` and `quietFade()` are the spring behind a
  value or label changing in place; `statusSwap()` is a sheet body giving way
  to the payment status screen. iOS holds the same roles in
  `DesignSystem/CashuMotion.swift`.)*
- **Shared motion primitives** (`ui/components/`): `SpinnerRing` (Canvas port
  of the iOS trimmed-arc payment spinner; reduce-motion falls back to
  `CircularProgressIndicator`), `IconSwap` (glyph replacement ≙ iOS
  `.symbolEffect(.replace)`), `rememberBounceScale` (one-shot bounce ≙
  `.symbolEffect(.bounce)`), `Modifier.materializeBlur()` (blur-to-sharp
  success materialize, API 31+ only), `AnimatedVisibilityScope.morphBlur()`
  (cross-fade mask — see below), `SkeletonValue` (redacted-style
  fill-in for pending quote values, no shimmer). Reuse these instead of
  re-deriving per screen.
- **Cross-fade masking** (`morphBlur`, `Materialize.kt`, added 2026-08-06): a
  small blur riding **both** halves of an `AnimatedContent` swap, so the eye
  reads one object transforming instead of two overlapping. `materializeBlur`
  cannot do this — it is a one-shot `LaunchedEffect` and so can only blur the
  incoming child — hence the sibling. Used on `PrimaryButton` / `GhostButton`
  labels (2 / 1.5 dp) and the onboarding chassis slot (3 dp). API 31+ and
  reduce-motion gated; below either, the plain cross-fade still carries the
  change. Rationale in `docs/product/DESIGN.md` §6.
- **Navigation**: shared-axis X (slide + fade) for push/pop; fade-through for
  tab switches (`CashuNavHost.kt`). Predictive back is enabled
  (`android:enableOnBackInvokedCallback`).
- **Sheet dismissal**: payment flows, activity receipts, and mint/unit/currency
  pickers use `CashuModalBottomSheet`. It retains the native Material sheet and
  gestures, but uses a spatial spring for dismissal while Material3 applies an
  effects spring to that translation. Sheet content keeps the normal motion
  scheme. `rememberSheetDismissAction` waits for a completed hide before a
  selection or navigation callback; repeated taps cannot dispatch twice and
  interruption cancels the pending action. Receipt backdrop blur clears when
  dismissal starts and returns if the sheet settles open again.
- **No hard cuts**: full-screen overlays (scanner, contactless) slide over the
  shell (`CashuApp.kt`); the bottom bar animates away on push
  (`WalletScaffold.kt`). The payment terminal's entrance splits by mount:
  processing/failure mounts fade + settle in as one unit
  (`PaymentStatusScreen.kt`'s root layer), while a terminal **mounted directly
  at success** (payment landed while a waiting face was up) plays the staged
  celebration — check materializes at ~100ms (bounce + blur + 0.92 grow, with
  the success haptic), title band at ~220ms (opacity + 8dp settle-rise), rows
  + Done at ~300ms (6dp rise on rows only — never blur, they're money; Done is
  tappable from frame 1). The success check carries the one celebration beat;
  failures stay deliberately still; reduce-motion collapses the stage to a
  flat fade. **Every** completion routes through the shared
  `PaymentStatusScreen` — including Receive Lightning (paid invoice) and a
  fresh Cashu Request's first payment, which swap the sheet body to the
  terminal with the standard `fadeIn(200)/fadeOut(150)` pair and keep an
  explicit Done (both platforms; an older note claimed a ~1.8s auto-dismiss
  carve-out that never shipped). A Cashu Request opened from *history* stays
  inline/persistent — it's reusable and multi-payment.
- **Touch responds physically**: CTAs and number-pad keys spring-scale on press
  (`Buttons.kt`, `NumberPad.kt`); text buttons dim to 0.6 while pressed
  (iOS `TextLinkButtonStyle`). The response is **asymmetric** — a spring carries
  no direction, so the spec is selected on the press edge instead:
  `fastEffectsSpec` compressing, `defaultEffectsSpec` releasing. *Effects*, not
  spatial, even for scale: Expressive's spatial springs are under-damped
  (0.6–0.8) and a press must not overshoot — it is a state flip, not a reflow,
  and no gesture momentum preceded it.
  *(2026-11-26, correction: number-pad keys do not scale. A key has no surface
  to compress, so it dims to 0.4 over 100 ms and returns the same way
  (`NumberPad.kt`). Only CTAs spring-scale.)*
- Lists animate placement (`Modifier.animateItem()` — History, Home recent,
  Mint discovery), reveals expand/shrink, page dots stretch into pills.
- **Route swap (Transfer, 2026-09-30)**: *(the original recipe in this first
  paragraph is retired; the dated notes after it describe what ships: no
  avatars, no travel, an in-place morph.)* The arrow between the From and To
  mints makes the two identities (avatar + name) travel to each other's slot on
  `defaultSpatialSpec`; the balance lines belong to the slots and change in
  place, and the arrow turns once and lands pointing down again. It is the one
  place two elements exchange positions, so the travel is what says which mint
  went where. A mint picked from the list has no old place to travel from and
  fades in. Reduced motion cross-fades the identities where they sit.
  Transfer rows use avatar rows instead of the pay screens' centered From/To
  line (`MintTransferRouteBlock.kt`; see `docs/product/DESIGN.md`).
  *(2026-10-01: each slot carries a `labelMedium` "From" / "To" caption that
  stays with the slot, so the control is now the symmetric `SwapVert` and makes
  a half turn on `slowEffectsSpec`, which is critically damped: the Expressive
  spatial springs overshoot a half turn visibly. The identity rows keep the standard bounded
  ripple. On Review, predictive back previews and then returns to the amount
  face instead of closing the sheet, as UX_SPEC.md's two-face rule asks.)*
  *(2026-10-01, retired: the swap no longer animates. The mints change places
  instantly; the press morph and the tick are the feedback. The slots show
  the mint's name and balance only, no avatar. iOS parity: DESIGN.md §6
  animation 8.)*
  *(2026-10-01, reinstated at the user's request: when a different mint
  takes a slot, its name and balance line morph in place through
  `AnimatedContent` keyed to the mint URL: `fadeIn(defaultEffectsSpec)
  togetherWith fadeOut(fastEffectsSpec)`, unclipped, with a 4dp `morphBlur`
  mask, so the outgoing mint blurs out as the incoming one comes into focus
  (iOS `.blurReplace`). Nothing travels between the slots. Beside the press
  morph, the `SwapVert` glyph makes a half turn on
  `spring(DampingRatioNoBouncy, StiffnessLow)`, matched to iOS
  `.smooth(duration: 0.4)`: the motion scheme's effects specs run faster and
  its Expressive spatial specs overshoot a half turn visibly. Reduce motion
  holds the glyph still; it and API 26–30 drop the blur and keep the fade.)*
  *(2026-10-18: Transfer's status screen is no longer a third `TwoFaceScreen`
  face. Like `UnifiedSendScreen`, it sits in an outer `AnimatedContent` over
  the faces with the standard `fadeIn(200)/fadeOut(150)` pair and one content
  key, so commit and Try Again fade instead of sliding. The review's quote
  states and its button fade with the same pair. Later the same day the status
  rows became the review's own (From, To, Network fee, Total): at success the
  Total row leaves with `fadeOut(150) + shrinkVertically()` while the fee row
  cross-fades, and a terminal that shows its rows while processing
  (`showRowsDuringProcessing`) enters with the fade alone, without the 0.96
  settle, so those rows land where the review's were.)*
- **Numbers are quiet**: `AmountText` cross-fades the whole string on change
  (`Spring.StiffnessMedium`, no per-digit slide) — the same restrained
  transition every other amount swap uses (`AmountFlipDisplay`, `BalanceDisplay`).
  The earlier per-digit odometer roll read as too much and was retired
  (2026-07-10). Home's received-delta beat still swaps into the fiat slot for
  2.5s with the sanctioned celebration spring (`BalanceDisplay`).
  *(2026-11-26, correction: the home balance and its fiat line are the
  exception. Since the payment-arrival work they roll only the digits that
  changed (`RollingAmountText`, a critically damped `Spring.StiffnessMediumLow`),
  the twin of iOS `.numericText`, so an arriving payment reads as the balance
  changing. A change of unit still cross-fades, as does every other amount.)*
- **Private balance** (2026-10-25): the home balance's tap cycle ends in a
  private step that masks the hero, Recent rows and History rows with fixed asterisks.
  It uses the same `AmountText` cross-fade as every other amount swap, and the
  hero and rows keep their heights. The hidden hero's asterisks drop one weight
  (semibold to medium), because Geist's asterisk is heavier than SF's; at
  medium the two platforms' masks carry about the same ink. Scope and wording follow DESIGN.md, The
  Private Balance Rule.
- **Reduce-motion**: decorative loops (waiting pulses, spinner ring, bounces,
  cascades) render their resting state when system animations are off.
  `rememberReducedMotion()` is reactive — it observes
  `ANIMATOR_DURATION_SCALE` and updates mid-session.
- **Onboarding exemption (2026-08-05, onboarding restyle, user-directed):**
  pre-wallet onboarding surfaces (`ui/onboarding/` — the chassis and stages,
  everything before `completeOnboarding()`/`completeRestore()`)
  carry their own motion spec, shared with iOS via the table in
  `docs/product/DESIGN.md` §6 and expressed here as motion-scheme springs
  (`motionScheme.defaultEffectsSpec/defaultSpatialSpec/fastEffectsSpec`), the
  gated `Modifier.materializeBlur()`, and `Modifier.riseIn` (70 ms
  `CashuMotion.StaggerStepMs` stride). **Nothing defined under this exemption
  may be reused inside the wallet proper.** Numbers stay quiet (the
  recovered-sats total keeps mono digits, no roll) and every onboarding
  animation is `rememberReducedMotion()`-gated to opacity-or-nothing. The
  exemption's terminal beat is the ASCII handoff (`OnboardingHandoff.kt`): a
  full-screen terrain curtain over the last onboarding screen that flips the
  app gate at full cover, then erodes: the scrim clears early so the wallet
  stands behind a terrain still substantially there, and the glyphs dissolve
  level by level (`AsciiFieldTerrain.erosionAlpha`, mirrored on iOS and pinned
  by `AsciiFieldErosionTest`) — faint plain first, ₿ peaks last. Nothing
  translates and no edge travels; the only motion is the field's own drift and
  the bloom's release swirl — onboarding-owned,
  hosted above the gate in `CashuApp` only so it survives the teardown it
  conceals, played once, never referenced by wallet code. The gate's own
  `transitionSpec` is untouched and plays unseen beneath it (plan 008 stays
  orthogonal); under Reduce Motion the curtain never mounts and the gate
  crossfade is the entire transition. The welcome ⇄ restoreMethod pair's
  screen-change cue is the ASCII backdrop's **vault morph**
  (`OnboardingAsciiBackdrop`, 2026-08-09, superseding that morning's extent
  settle): the full-window layer never moves; one 0…1 scalar on
  `motionScheme.defaultSpatialSpec` lerps every cell's brightness between
  welcome's tall terrain and restore's vault door (`AsciiFieldVault` — rings,
  spokes, ₿ bolts, ₿ monogram stencil; parity-pinned by
  `AsciiFieldVaultTest` against vectors from the design mock's Python) and
  shortens the mask's opaque ramp to end at the door's top edge; the clear
  line behind the header never moves, and the whole thing snaps under Reduce
  Motion — the iOS register is the step's own `.easeInOut(0.28)` transaction.
  Band mode survives in `AsciiFieldLayout` as math and tests only.
- **Onboarding system back (2026-08-05):** `OnboardingScreen` registers a
  `BackHandler` mirroring the on-screen back buttons exactly (seed reveal →
  welcome, method chooser → welcome, seed entry → welcome, mint staging →
  seed entry with the staged list cleared). Retreat-capable steps show an M3
  `ArrowBack` icon button (`OnboardingBackButton`) above their header; steps
  with no back affordance keep the platform default. Closes the gap where
  system back exited the app from every onboarding step.

### Components — expressive first
- Loaders are the expressive `LoadingIndicator` / `LinearWavyProgressIndicator`
  — never the classic circular/linear spinners. One carve-out: the payment
  terminal uses the custom `SpinnerRing` (cross-platform brand parity with the
  iOS pay-flow spinner).
- Tab screens use `LargeFlexibleTopAppBar` (big collapsing titles).
- Settings rows are M3 `ListItem`.
- Button hierarchy: filled `Button` (primary action) → `FilledTonalButton`
  (secondary) → `TextButton` (inline). See `PrimaryButton` / `SecondaryButton`
  / `GhostButton` / `DestructiveTextButton` in `Buttons.kt`.
- Button typography is owned by `Type.kt` and the shared components. Primary
  and secondary buttons use `buttonLabel` (18sp semibold); screen text actions
  use `textButtonLabel` (the same metrics, regular weight). Every `GhostButton`
  and `DestructiveTextButton` must specify `TextButtonContext.Screen` for
  standalone actions and alternatives below a CTA, or `.Compact` for field
  helpers, row actions, and dialogs (Material `labelLarge`). Screen code must
  not override button text styles. Destructive actions use the same component
  and sizing rules with error-colored text and an accessible warning.
- Bottom sheets (`ModalBottomSheet`) for choosers/pickers/inspectors; pushed
  destinations for flows. `NavigationBar` for tabs. Simple confirmations use
  `ActionConfirmationSheet`; destructive actions use a red primary button
  with white text. Every sheet passes `scrimColor = CashuTheme.colors.sheetScrim`:
  black at 20% in light, the amount iOS dims its sheets by, and Material's 32%
  in dark. `SheetScrimGuardTest` fails on a sheet that omits it.
- **Notes after detail rows go through `DetailNotes`** (2026-12-04, iOS
  parity): a list of `DetailNote(text, severity, title, detail)` set in the
  rows' column (`paymentDetailWidth`, or full width for
  `InspectorRowStyle.History`) and their `bodyMedium`, with no glyph, under one
  `CanvasDivider(leadingInset = 0.dp, trailingInset = 0.dp)`. Each note is one
  TalkBack stop that says its tier first ("Caution. New mint. …") through a
  polite live region; the group fades in and out with the motion scheme.
  `InlineNotice` stays the component for a note under a field or an amount.
  Rationale in `docs/product/DESIGN.md`, The Aligned-Note Rule.
- **Laid out left to right, as its text reads** (2026-12-04, iOS parity):
  `CashuTheme` provides `LocalLayoutDirection` as `AppLayoutDirection`, left to
  right while all of the app's text is English. Following an Arabic or Hebrew
  phone mirrored English sentences: values swapped sides with their labels and
  a note's closing period landed at the start of its line. iOS lays out an app
  that is only in English left to right by itself. When the app is translated
  into a right-to-left language, make it follow that language.
- **A web address wraps at its dots and hyphens** (2026-12-04): Android's line
  breaker splits a long host wherever the line runs out
  ("mint.northwind-industr" / "ies"). Notes after detail rows and stacked
  `InspectorRow` values draw through `withHostBreaks`, which adds a zero-width
  space before each dot and after each hyphen inside a host, and keep their
  plain text for TalkBack and tests with `plainTextSemantics`.
- **Route row and source list** (2026-12-11, on-chain wallet; replaces the
  Private switch): money sits in **Spending** (ecash at your mints) or
  **Savings** (your own on-chain Bitcoin), and the wallet picks which one a
  Bitcoin-address payment uses (onchain-wallet.md §1, §7). Send → Review shows
  the pick as the first row under the hero, "From" with "Spending · <mint>" or
  "Savings"; Receive (Bitcoin address) shows "To" under the QR.
  `ui/rails/RouteRow` is the shared `BitcoinValueRow` (same height as every
  other detail row) with a trailing chevron, one TalkBack stop read as "Pay
  from, Spending, Testnut" / "Receive to, Savings", and the action "show where
  this payment can come from" / "can go" (TalkBack says it after "Double tap
  to", so §1's hint is worded as an action). Tapping it opens
  `SourceListSheet`, built on `ui/rails/PaymentChoiceSheet` (2026-12-12): a
  `CashuModalBottomSheet` (Material `ModalBottomSheet`) titled "Pay from" /
  "Receive to" with one `ListItem` per source, each of your mints that can
  pay (or receive) on-chain as "Spending · <mint>", then "Savings". Rows are
  `selectable` with `Role.RadioButton` in a `selectableGroup`; the one
  supporting line is the balance, then the fee from a real quote only, in
  words ("849,719 sat available · fee up to 1,022 sat", "79,438 sat
  available · fee 281 sat"; Receive: "Arrives at your mint", "Your own
  address"); the trade-off is said once in the sheet's footnote ("Spending
  pays through your mint. Savings pays from your own Bitcoin, and its
  payments are public on the Bitcoin network."); nothing trails a row but
  the check slot, reserved on
  every row. A source the router marked unaffordable or failed stays listed,
  disabled (content at 38%), its reason replacing the supporting text ("Not
  enough · N sat available", or the failure's first sentence); a mint the
  router hasn't asked is judged by its balance and shows no fee. Picking a
  row hides the sheet, then re-plans for this payment only (a Spending mint
  re-prices the ecash rail at that mint, rows pending in place; Savings
  re-decides the same quotes). With one source the row still names it, with
  no chevron and no action. The row isn't composed for Lightning, ecash or
  while Savings is unavailable: there the Bitcoin review's last row "Mint"
  keeps its chevron to the mint picker (more than one mint), and Receive's
  "To" row names the mint, inert. `PaymentChoiceSheet` is the one sheet for
  every payment choice (source, speed): centred title, `ListItem` rows at
  least 56 dp tall with one supporting line, an optional trailing fact and a
  reserved check slot, optional links under a `HorizontalDivider` (title,
  value, chevron) and one footnote. Custom fee, Coins and Speed up are
  `CashuModalBottomSheet`s.
  Why: the wallet decides and says so in one quiet row; a list of sources
  with their balance and fee is Android's native picker for this, holds a
  third rail without new UI, and never asks the user a yes/no question about
  "privacy".
- **On-chain Review layout** (2026-12-10): the recipient is the sheet's pinned
  "To" row only (no second "To" row in the body), the hero sits at
  `OnchainReviewTopFraction` with `OnchainReviewHeroMinHeight` (shorter than the
  mint review's), and "Custom" is a compact `GhostButton` at the end of the
  "Network fee" line. The line under the tiers reads "~1 hr · 2 sat/vB" once
  estimates load and the arrival hint alone before, with the fee as a skeleton:
  no rate is ever shown before the server's estimates. When estimates fail or the
  server gives none, the standard `FeeTierRates.Fallback` rates are used with a
  caution `InlineNotice` saying so (and "Try again" after a failure).
  Why: Fee, Total and Coins must be visible above Send on a Pixel-size phone at
  the default font scale without scrolling; an invented rate must never look
  like an estimate.
- **Possibly sent** (2026-12-10): when an on-chain broadcast fails without the
  server confirming a refusal, Send shows `PaymentStatusScreen` in its pending
  face (`awaitingMint`, the pending clock), "Checking payment…" while it asks
  the server by transaction id and resends the same signed transaction, then
  "Payment may have been sent" with "Check again" (`GhostButton`), "View in
  explorer" and Done. There is no "Try again": that would build a second
  payment. The coins stay reserved, the payment shows as pending in History,
  and the rail keeps checking after the sheet closes.
  Why: an ambiguous broadcast must never read as a failure that invites paying
  twice.
- **Speed up** (2026-12-10): every tier is at least the payment's rate plus
  1 sat/vB (`FeeTierRates.forSpeedUp`), so flat estimates (mutinynet's ~1.2
  sat/vB everywhere) still offer rates that replace it; the sheet states the
  current rate and Custom refuses anything lower than that minimum.
  While an unconfirmed on-chain payment's detail is open the rail syncs every
  30 s (15 s with Speed up open); once it confirms, the Speed up button goes
  and an open sheet swaps to a quiet "Already confirmed" face with Done
  instead of offering a Speed up that can only fail.
- **Send routing** (2026-12-10, docs/product/onchain-wallet.md §7): Send never
  branches on a rail. For every melt destination (Bitcoin address, BOLT11,
  BOLT12, Lightning address) Confirm asks `PaymentRouter.plan` (for Lightning
  the status spinner stands in while it is priced; a Bitcoin address shows its
  review with pending rows), renders the selected quote through
  `ui/rails/RailReview`, which picks the rail's values by the quote's detail
  type (Lightning: `CashuMeltReview`, today's mint confirm face; a Bitcoin
  address: the shared anatomy below), and pays with `router.pay`. Picking
  another source re-decides the same quotes (`router.replan`), so the face
  swaps at once (another Spending mint is re-priced, `router.requote`); a
  fee tier, Custom rate or coin choice re-prices only the on-chain rail
  (`router.requote`), the picker showing the choice at once and the fee and
  Total waiting for the new quote. Routing notes are caution `DetailNote`s
  under the rows (`ui/rails/routeNoteText`): "Not enough in Spending. Pay from
  Savings instead (N sat available).", the mint's failure's first sentence
  followed by "Pay from Savings instead.", and "Not enough in Savings, paying
  from Spending." A source that can't pay at all has no note; the source list
  says why. When no source can pay, the note is the selected source's own
  shortfall, "Not enough in Spending. N sat available" / "Not enough in
  Savings. N sat available".
  `SendRailGuardTest` fails if `ui/send/**` names `OnchainPaymentRail`,
  `rails.onchain`, `BdkOnchain` or `org.bitcoindevkit`.
  Why: the router, not the screen, decides how money moves; a third rail
  joins the ordering and the generic review without screen changes.
- **One look for both sources** (2026-12-10, rebuilt 2026-12-12,
  onchain-wallet.md §8 and §9): a Bitcoin address reviews in one anatomy,
  `ui/rails/BitcoinAddressReview`, whichever source pays: the compact hero
  (`BitcoinReviewTopFraction`, `BitcoinReviewHeroHeight`), then four rows,
  From (the route row; Mint without Savings), Arrives, Network fee and
  Total, one note line and "Send <amount>". There is no segmented control,
  no Custom button and no Coins or Mint last row. Each rail only supplies
  values (`cashuBitcoinReviewModel`, `onchainBitcoinReviewModel`), rendered
  from one call site. Arrives says when ("~1 hr", "Custom · 5 sat/vB",
  "Checking…", "Set a fee rate") and, when there is something to choose,
  opens `SpeedSheet` (a `PaymentChoiceSheet` titled "Speed"): Fast, Normal,
  Slow, fastest first, each "Arrives in ~10 min" with the wallet's rate ("5
  sat/vB") or the mint's reserve for its cheapest option at that speed ("Fee
  up to 900 sat"; the mint's `fee_options` by `estimated_blocks`, ≤ 2 Fast,
  ≤ 12 Normal, else Slow; a speed it doesn't offer isn't listed); for
  Savings the links Custom and Coins ("Automatic" / "N coins"), and the
  footnote "A higher fee confirms sooner." / "Your mint sets these fees."
  Every row is one line at a fixed height (`BitcoinValueRow`, the chevron's
  place reserved so the values share one right edge; the note line is always
  two lines tall), values cross-fade
  (`AnimatedContent` + `quietFade`), and a pending value is a `SkeletonValue`
  in its row: planning, another source, a speed, mint or coin choice never
  show a spinner face, never reflow, never resize the sheet. The note line
  holds the §7 notes, the source's shortfall (caution) or failure (error,
  with Retry; "Try again" when fee estimates failed).
  While the mint isn't the selected source it is only evaluated from its
  balance, never asked (it never learns the destination, §7 step 2); picking
  it fetches its quote then, its rows pending in place
  (`PaymentRouter.resolve`).
  The status face reads "Bitcoin sent" for both, with the pending glyph and
  "Confirming" (on-chain) or "Processing" (mint settling), and the same rows
  in order: Amount, To, Network fee, Total, From ("Spending · <mint>" /
  "Savings"), then the transaction ID and "View in explorer" for Savings.
  Receive uses `BitcoinAddressReceiveFace` both ways (QR, the To route row,
  Address, Amount or "Any amount", View in explorer, "Copy address"), with the
  mint's Created and
  Details behind the ⋯ menu, and `TwoFaceScreen(crossFade = …)` swaps the two
  faces with a cross-fade in place instead of the shared-axis slide.
  History's receipt for a mint's on-chain withdrawal and a wallet send has
  the same title and rows too (`TransactionDisplay.detailFields`): Amount,
  To, Network fee, Total, From, Status, Date, then the source's extras (fee
  rate and block height; the transaction ID). There is no "Private" row.
  `BitcoinAddressLayoutStabilityTest` (instrumented) picks the other source
  through the source list on Send review and on Receive and checks the height
  and every row's position stay within 1 dp, opens the list in both states
  and checks it has the same rows at the same height, and checks a source
  that can't pay is listed disabled with its reason.
  Why: the source is one value of the payment, not another screen.
- **Send amount step** (2026-12-10): the balance line shows the source the
  payment starts on (the preferred source's first candidate). For a Bitcoin
  address it is one "N available · Max" line (`AmountEntryMintSelector(showsMint
  = false)`) whichever rail, the rail named on review's From row, and the
  shortfall note is "Insufficient balance" for both; the on-chain rail's Max
  drains it. Lightning destinations keep the mint selector. Continue is
  blocked only when no candidate source can afford the amount, so the user
  can reach review and the source list. A BIP21 URI's "To" row shows the shortened
  address, never the `bitcoin:` URI.
- **History titles** (2026-12-10, updated 2026-12-11): Savings' rows use the
  mint's on-chain titles, "Bitcoin received" / "Bitcoin sent"
  (`TransactionDisplay.title`). The source shows only in the detail's From
  (sent) / To (received) row: "Spending · <mint>" or "Savings" (a Cashu-only
  wallet's receipt names just the mint). A payment received to Savings lists
  the wallet's own address as "Address".
  Why: one wallet, one vocabulary; users shouldn't notice which source moved it.
- **Coin control** (2026-12-10): unconfirmed coins received from others are
  listed but disabled, subtitled "Spendable once confirmed"; our own
  unconfirmed change stays selectable.
- **Remembered source, per direction** (2026-12-10): Send and Receive each
  start from their own preference (`sendPrivacyPreference`,
  `receivePrivacyPreference`, Spending by default; the old shared
  `privatePaymentsDefault` is migrated into both on launch). A pick in the
  source list changes only the payment on screen; Send saves it when Pay is tapped,
  Receive when the shown on-chain address is copied (button, Address row, QR
  menu) or shared, or a payment to it arrives.
  Why: a one-off on-chain payment shouldn't silently change every later one.
- **Settings → Savings** (2026-12-10, renamed 2026-12-11): listed under
  Payments as "Savings", supporting text "Your own Bitcoin: server, coins,
  backup". A pushed screen of `ListItem` rows: "Savings balance" (Savings'
  spendable balance), Defaults ("Pay from" and "Receive to", each a
  `NavRow` with a leading icon (`CallMade` / `CallReceived`, auto-mirrored)
  and the current source as its trailing value, like Network; it opens a
  single-choice `AlertDialog` of `RadioButton` rows, Spending and Savings; a
  tap picks and closes, Cancel is a compact `GhostButton`) with the footer
  "Spending pays through your mint. Savings uses your own Bitcoin; its
  payments are public on the Bitcoin network. You can change it on each
  payment.", Server, Coins, Export public descriptor, Advanced; listed only
  while Savings is available; debug
  builds always list it so "Use on-chain without an on-chain mint" can be
  reached (a `ToggleRow` with `BugReport`). The switch has no network of
  its own: it uses Network above, and Automatic means Signet (mutinynet).
  Coins are `ListItem`s with a trailing Frozen `Switch`. While an
  on-chain mint's network is still being read off its deposit address, the
  status line says "Asking your mint which Bitcoin network it uses…".
  Why: a Cashu-only wallet shows no settings for a feature it doesn't have.
- **Home balance, spoken** (2026-12-11, onchain-wallet.md §2): once Savings
  is available, the balance hero's TalkBack label adds the split after the
  amount, "Spending 849,719 sats, Savings 79,438 sats"
  (`HomeBalance.sourceSplitSpoken`, `BalanceDisplay(accessibilityDetail)`);
  nothing visible changes, and the hidden balance still reads "Balance
  hidden".
- **No "Private" in the UI** (2026-12-11): `NoPrivateCopyGuardTest` fails on
  any string literal under `ui/` that contains "Private" (comments,
  identifiers and template expressions are ignored). Allowed: the key names
  "Copy Private Key", "Reveal Private Key", "Nostr Private Key", and the
  onboarding headline "Private cash. In your pocket.", none of which is about
  where a payment comes from.
- Text inputs go through `CashuTextField`. **One carve-out (2026-08-08):** the
  seed-entry card in `SeedWordEntry.kt` uses a bare `BasicTextField`, because
  `CashuTextField`'s job is to supply the container and here the *card is* the
  container — a second surface inside it would be a nested container.
- The seed-entry ghost cards use **alpha and scale, never `Modifier.blur`**.
  Skia renders blur one level differently across hosts, so a statically blurred
  element can never pass `validateDebugScreenshotTest` on Linux CI (the goldens
  are generated on macOS). Animated blur that settles to 0 is fine — previews
  are never captured mid-transition.
- **Accepted asymmetry:** iOS switches off inline predictions on the seed field
  so the keyboard's height stays constant for the whole step. Gboard's
  suggestion strip cannot be suppressed; `imePadding()` absorbs the difference
  instead.

### Layout invariants (kept from the structural pass)
- Measure, never assume, overlay heights (Home pinned header is pre-measured
  via `SubcomposeLayout`, so the first frame lays out with the correct list
  inset and fade mask — no hide-first-frame hacks).
- Consume the shell scaffold's window insets exactly once
  (`.consumeWindowInsets(contentPadding)` on every tab).
- Bottom inset spacers use `windowInsetsBottomHeight(WindowInsets.navigationBars)`.
- Dimension parameters are `Dp`, never raw `Int`.

### Haptics
`LocalHapticFeedback`: selection-class ticks on taps/toggles, `Confirm`/`Reject`
on payment terminal outcomes, `LongPress` where a long-press acts. Never
double-buzz one gesture.

---

## 2. Feature parity map (iOS = feature reference)

Screens and flows mirror iOS **functionally**: Home (balance, mint chip,
Receive/Send, recent activity), History (search/filter/pull-to-refresh),
Mints (+detail/discovery), Settings (+Backup, Lightning, Locked Ecash hub,
Nostr, Privacy), unified Send, Receive (ecash/lightning/requests), scanner,
contactless, onboarding. See git history for the parity passes.

## 3. Ranked gap backlog (features, not design)

1. **App Lock** — BiometricPrompt gate + `FLAG_SECURE` privacy scrim + Settings
   toggle. Also unlocks auth-gating for the nsec reveal sheets.
2. **Cloud seed backup** — Auto Backup / Blockstore / Drive decision pending.
3. **Cashu Request editing UI** — ✅ Mint / Amount / Unit inspector sub-sheets
   shipped; quote-backed receive artifacts remain correctly read-only.
4. **NFC tap-to-pay parity check** — verify `ContactlessPayView` against iOS
   coordinator flow and restyle to the new charter.
5. **Restore-over-units hardening** — loop restore across `mint.units` (do with
   iOS together).
6. **Home received-delta beat** — ✅ visual beat shipped (`BalanceDisplay`
   `receivedDelta`, driven by a balance-rise watch in `HomeScreen`). Still
   open: the success haptic for background receives, which needs a real
   receive-event signal from WalletManager to avoid double-buzzing in-flow
   receives.
7. **Non-sat History** — ✅ transaction loading now enumerates every tracked
   mint/unit wallet and preserves native-unit formatting in rows and details.
8. **Shared-element transitions** — transaction row → detail, QR card flows
   (`SharedTransitionLayout`), once nav-level motion has settled.
9. **Expressive `ButtonGroup` / shape-morph press states** — evaluate for the
   Receive/Send pair and number pad when the APIs stabilize.

## 4. Protected areas

- QR pipeline internals (`Views/Components/QRCodeView.kt`,
  `Core/AnimatedUrDecoder.kt`) are off-limits; style around them.
- The Nostr/P2PK seed is `sha256(mnemonic utf8)` on both platforms — never
  change unilaterally.
