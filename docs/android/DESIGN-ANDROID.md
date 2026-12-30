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
  Scroll edges: lists stop above the floating tab bar, with no fade, and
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

### Type — Inter on the M3 scale
*Rewritten 2026-12-22.*

- **Inter, bundled** (`res/font/inter.ttf`, the rsms/inter 4.1 release; SIL OFL
  1.1, surfaced in Settings → Licenses). It is the closest open face to SF Pro,
  which iOS is set in and which Apple does not license for Android, so the two
  apps share letter shapes, figures and the Bitcoin sign. It replaced Geist,
  whose squarer curves and flagged 1 made the apps look like two products, and
  Manrope, which was bundled for the ₿ that Geist lacks.
- **Geist Mono stays** (`res/font/geist_mono.ttf`) for keys, seed words, tokens
  and invoices, where it does the job SF Mono does on iOS.
- **Ship the GitHub release build.** A build with the OpenType tables stripped
  would make `withMonoDigits()` silently no-op and every amount column would
  jitter with no error anywhere. `AppFontTest` parses the shipped files and fails
  the build if `tnum`, the ₿, the `opsz` axis, Geist Mono's `ss09`, or the
  declared cap/ascent ratios are wrong.
- **Two optical sizes.** iOS sets SF Pro's optical size from the text size;
  Android does not, so `CashuFonts` carries `sans` (below 20sp) and `display`
  (20sp and up), two settings of the one file.
- **Sizes match iOS, line boxes stay Material's.** `bodyLarge` and `titleMedium`
  are 17sp in their stock 24sp line, the iOS body size. `bodyMedium` stays 14sp
  because it stands in for two iOS sizes, 15pt subheadline and 13pt footnote.
  `TypographyGuardTest` lists every shared size.
- **Tracking is Inter's, not Material's.** Material's is reading compensation for
  Roboto (+0.5sp at 16sp) and opens visible gaps in another face. Each value in
  `CashuTracking.Inter` is the one at which Inter sets a line as wide as SF Pro
  does at that size and weight, plus the role's delta from the iOS table.
- **Moving a style to mono goes through `inMono(fonts)`**, which drops the
  tracking with the family. A bare `copy(fontFamily = …)` keeps Inter's and
  crowds the string.
- **`ui/theme/Type.kt` owns everything.** `CashuTheme.type.*` supplies twelve
  app roles on top of the Material scale. `TextStyle.atSize(size, leading,
  trackingEm)` is the only sanctioned way to change a size — a bare
  `copy(fontSize = …)` orphans the line height, which is how the entry hero came
  to set 64sp type in a 52sp box, a 0.81× ratio that crops the glyph.
  `TypographyGuardTest` enforces this with an empty allowlist.
- **The amount ladder is four rungs**: `amountHero` 64sp (balance *and* live
  entry — one component, `ui/components/AmountHero.kt`), `amountConfirm` 48sp,
  `amountCompact` 36sp, `amountRow` 17sp, the iOS sizes. Typed by role, never by
  point size.
- **The unit is subordinated, not set at parity.** Formatters return
  `AmountParts`; `AmountHero` composes value and unit as two runs of one string
  (one `Text`, so autosize scales both together) with a unit word at half size,
  one weight down, secondary ink, baseline-aligned.
- Money always chains `withMonoDigits()`. The mono roles add `withSlashedZero()`
  — via **`ss09`**, since Geist Mono ships no standard `zero` feature.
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
  *(2026-12-18: the waiting pulse was named in this charter but missing from
  `CashuMotion`; it is now `CashuMotion.WaitingPulseMs`, first used by the
  Nearby radar.)*
  *(2026-12-22: nothing waits with that pulse any more, so the constant is
  gone. The Nearby rings keep their own period.)*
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
  *(2026-12-10: the full-screen overlays, the scanner and the Receive Ecash
  token page, preview predictive back too: while the gesture is held the
  topmost one shrinks to 90%, leans 8 dp away from the edge and rounds its
  corners, Material's full-screen preview. Let go, it settles back; committed,
  it leaves from that pose. A redeem in flight takes back and shows no
  preview. `CashuApp.kt`.)*
- **Sheet dismissal**: payment flows and mint/unit/currency
  pickers use `CashuModalBottomSheet`. It retains the native Material sheet and
  gestures, but uses a spatial spring for dismissal while Material3 applies an
  effects spring to that translation. Sheet content keeps the normal motion
  scheme. `rememberSheetDismissAction` waits for a completed hide before a
  navigation callback; a picker's plain value choice applies on the tap
  (`SheetDismissAction.choose`) so the screen behind shows it as the sheet
  slides away. Repeated taps cannot dispatch twice and interruption cancels
  the pending action. Activity receipts are pages, not sheets
  *(since 2026-12-21)*: they push on the navigation stack and leave with Back.
- **Sheets that open the keyboard** (2026-12-22): a compact sheet that is there
  to be typed in (Nearby name, Description, Payment limit) uses
  `KeyboardBottomSheet`, so the sheet and the keyboard rise and leave as one
  move, as on iOS. A plain sheet that focuses its own field stays under the
  keyboard until the keyboard has stopped.
- **No hard cuts**: full-screen overlays (scanner, contactless) slide over the
  shell (`CashuApp.kt`). The tab bar stays where it is when a page pushes,
  as on iPhone, still showing the tab the page came from, and the page ends
  above it; only Restore hides it, with a fade so it never moves
  (`WalletScaffold.kt`, 2026-12-21). Tapping that tab pops back to its main
  screen, as the iPhone tab bar does.
  The payment terminal's entrance splits by mount:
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
- **Presses during a swap**: a face, page or sheet stops taking presses as
  soon as it starts to leave (`inertWhileLeaving`). A control that arrives in
  the spot the user just tapped ignores presses for the length of the swap
  (`settlesBeforePresses`), so the second tap of a double tap lands on nothing.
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
  *(2026-12-19: every terminal shows its rows while processing now (see
  DESIGN.md, "The status screen is one frame"), so the flag became
  `rowsContinueFromReview`: it only says the review below had the same rows
  in the same place, and keeps the entrance to the fade alone. The hero's
  top is `PayFlowTopSpacer`, a share of the window's height less the face's
  height and the bottom insets its host consumed (`onConsumedWindowInsetsChanged`),
  read in measure; never `positionInWindow`, which follows a sheet as it slides.)*
- **Numbers move as they do on iOS** *(rewritten 2026-12-22, replacing the rule
  that every amount but Home's cross-fades)*. Timings are measured from iOS, and
  `RollingAmountText` draws all of it:
  - *Typing on a keypad* (`AmountHero(typed = true)`, iOS `isEntry`): each digit
    keeps its place in the typing. The new one fades in at the end, a deleted one
    fades out, the others slide aside, and a separator that moves fades from one
    place to the other, on `quietSpec()`. A key pressed mid-change carries on
    from what is drawn. A flip between bitcoin and fiat holds the digits both
    share, and an amount that runs out of room shrinks in place. `typedMoves`
    plans it.
  - *The converted line under a typed amount* is simply there with each key. It
    cross-fades only when the units trade places.
  - *An amount that takes a new value while on screen* (`rollDigits = true`): only
    the digits that changed roll, up as it grows and down as it shrinks, one after
    another from the left, 80ms apart and never more than 240ms in all. A second
    value landing mid-roll turns only its own digits and the rest finish, unless
    the amount is changing length, which fades. Home's
    balance and fiat line, amounts under a price flip, receipts, deposits, History
    and request rows, and the request page's Amount and Total received.
  - *Everything else* cross-fades (`quietSpec()`): hiding the balance, a flip
    between bitcoin and fiat away from a keypad, and a value that auto-sizes to
    another step off the keypad. Reduced motion uses this for all of them, and rows then
    change in place.
  - The earlier odometer, which spun every digit, read as too much and stays
    retired (2026-07-10). A digit that did not change never moves up or down.
  - Home's received-delta beat still swaps into the fiat slot for 2.5s with the
    sanctioned celebration spring (`BalanceDisplay`).
- **Private balance** (2026-10-25): the home balance's tap cycle ends in a
  private step that masks the hero, Recent rows and History rows with fixed asterisks.
  It uses the same `AmountText` cross-fade as every other amount swap, and the
  hero and rows keep their heights. The hidden hero's asterisks drop two weights
  (semibold to regular), because Inter's asterisk is heavier than SF's; at
  regular the two platforms' masks are closest. Scope and wording follow DESIGN.md, The
  Private Balance Rule.
- **Reduce-motion**: decorative loops (waiting pulses, spinner ring, bounces,
  cascades) render their resting state when system animations are off.
  `rememberReducedMotion()` is reactive — it observes
  `ANIMATOR_DURATION_SCALE` and updates mid-session.
  *(2026-12-10: Android has no separate reduce-motion flag; Remove animations
  sets the animator scale to 0, and Compose then runs every animation in one
  frame. So the iOS rule that Reduce Motion keeps a fade cannot apply here: a
  reduced path that swaps a slide for a fade still lands at once. What matters
  is that each element rests in the right state when it does.)*
- **Blocks that arrive under an amount** (2026-12-10): Send Ecash's "Locked
  to" key opens and closes its height on a spring with no bounce, with the
  effects fade, so the amount above glides to its new centre (iOS moves and
  fades the chip on `reflow`). Receive Lightning's settlement line scales in
  only for "Ready for another payment", the one line that says the money is
  in. "Adding to wallet…" (iOS "Payment detected"), the spinner, retry and
  not-added-yet lines fade alone, as on iOS. The not-added-yet line is a
  retry button with a full 48 dp tap height.
  *(2026-12-10: the in-sheet empty states (Send, Transfer, discovery) arrive
  on the standard block arrival: fade, scale from 0.96 and an 8 dp rise on a
  spring with no bounce, about 0.3 s, and the glyph does not bounce.
  `EmptyState.kt`.)*
  *(2026-12-10: the "Checking…" line under a pending token's amount opens and
  closes on the notes' reveal (`NoteRevealSpec`, `NoteDismissSpec`), so it
  closes faster than it came. The Import Nostr key sheet changes face with
  `fadeThrough()`, the staged fade the other sheets use.)*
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
  *(2026-12-10, button sweep: a text action in the top bar (the unit
  selector on Send Ecash and Receive Lightning) and the animated QR's Speed
  and Size toggles are `GhostButton` `.Compact`, not a raw `TextButton`. A
  recovery in a payment's button slot (Send's Change Amount, Choose Another
  Mint, Retry Quote, and the amountless invoice's Transfer) is the
  `SecondaryButton`, as on Transfer's review and on iOS.)*
  *(2026-12-10, button picks, both apps where marked:*
  - *A reveal sheet's Reveal is the main button and its Copy is the quiet
    `SecondaryButton`. The recovery-phrase sheet now matches the private-key
    sheet: Reveal Recovery Phrase in inverted ink, Copy Recovery Phrase as
    the second choice, cross-fading between the two.*
  - *A sheet's "Got it" that only dismisses is the `SecondaryButton`: the
    onboarding explainers (What is ecash, the mint-list backup) now match
    the Locked Ecash explainer.*
  - *Inverted ink stays only where `PrimaryButton`'s doc lists it (Add Mint
    and the key and recovery-phrase reveal sheets). Wallet Connect's Save,
    the reusable invoice description's Save, and restore progress's
    Continue use the default main colours.*
  - *Grey, `onSurfaceVariant`, is the colour of a minor text link that
    opens another way in: Add by URL on onboarding and on Connect a mint,
    and Discover mints beside it, as iOS draws its text links.*
  - *A text action whose label holds its width for a spinner or cross-fades
    between states uses `GhostButton`'s content overload, which gives the
    text the context's font: Retry on a mint that couldn't refresh, Send
    Max, Max on the balance line, and Transfer's Max pill, all `.Compact`.
    They set their own padding and colours, never a font.)*
- Bottom sheets (`ModalBottomSheet`) for choosers/pickers/inspectors; pushed
  destinations for flows. The tabs sit in a floating capsule
  (`CashuNavigationBar` in `WalletScaffold.kt`), drawn flat to the iPhone's
  iOS 26 tab bar: 275 by 62 dp, 21 dp above the bottom edge (or above
  three-button navigation), icon over name, the chosen tab on a grey pill that
  slides on Material's fast spatial spring, colours from `CashuTheme.colors.tabBar*`.
  It is the one bar the app draws itself instead of Material's `NavigationBar`
  (2026-12-15, to look like the iPhone's, as felt's Android bar does); no glass
  and no scroll edge effect, as the parity rule at the top asks. Simple confirmations use
  `ActionConfirmationSheet`; destructive actions use a red primary button
  with white text. Every sheet passes `scrimColor = CashuTheme.colors.sheetScrim`:
  black at 20% in light, the amount iOS dims its sheets by, and Material's 32%
  in dark. `SheetScrimGuardTest` fails on a sheet that omits it.
- **Notes after detail rows go through `DetailNotes`** (2026-12-04, iOS
  parity): a list of `DetailNote(text, severity, title, detail)` set under the
  rows' `DetailRowGroup` (`detailGroupWidth`, text 16dp in, lined up with the
  row text) and in their `bodyMedium`, with no glyph, 8dp below the box like a
  section footer (2026-12-19; a `CanvasDivider` over bare rows before). Each note is one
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
  reserved check slot, optional links under a `CanvasDivider` (title,
  value, chevron) and one footnote. Custom fee, Coins and Speed up are
  `CashuModalBottomSheet`s.
  Why: the wallet decides and says so in one quiet row; a list of sources
  with their balance and fee is Android's native picker for this, holds a
  third rail without new UI, and never asks the user a yes/no question about
  "privacy".
- **Possibly sent** (2026-12-10): when an on-chain broadcast fails without the
  server confirming a refusal, Send shows `PaymentStatusScreen` in its pending
  face (`awaitingMint`, the pending clock) titled "Checking Payment", as on
  iOS (onchain-wallet.md §5). While it asks the server by transaction id and
  resends the same signed transaction, the line says so and "Check Again"
  steps aside; then "Check Again" (the secondary button under Done), "View in
  explorer" and Done. Move uses the same words (`OnchainSendCopy`). There is
  no "Try Again": that would build a second payment. The coins stay reserved, the payment shows as pending in History,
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
- **Settings → Savings** (2026-12-10, renamed 2026-12-11, simplified
  2026-12-30, the same layout as iOS): listed under Payments as a plain
  `NavRow` "Savings" (no subtitle), always. A pushed screen of `ListItem` rows
  in a `PullToRefreshBox`, no `SettingsFooterText` anywhere. First, with no
  header: a "Savings" `ToggleRow` (on by default; hidden while Savings holds
  Bitcoin), then "Balance", "Incoming" (only when above zero) and "Last
  updated" ("Just now", "2 min ago", "Updating…"; after a failed sync
  "Couldn't update" with a trailing refresh icon, the row retries on tap).
  An empty `savingsMoveItems()` slot follows for the coming Move group. Then
  Defaults ("Pay from" and "Receive to", each a `NavRow` with a leading icon
  (`CallMade` / `CallReceived`, auto-mirrored) and the current source as its
  trailing value, opening a `CashuModalBottomSheet` with `SelectionRow`s for
  Spending and Savings), Wallet (Server with its host as the trailing value,
  and Coins) and Backup ("Public descriptor" with Receive and Change blocks,
  and "Rescan", whose `ActionConfirmationSheet` stacks "Rescan", "Deep rescan"
  and Cancel). `BuildConfig.DEBUG` builds add a Developer section with one
  Network row (and accept `-PonchainNetwork=signet` in Gradle). Coins are
  `ListItem`s with a trailing lock `FilterChip` ("Freeze" / "Frozen"); empty
  shows "No coins yet".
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
- **Detail rows sit in one `DetailRowGroup`** (2026-12-19, iOS parity, see
  The Grouped-Rows Rule in `docs/product/DESIGN.md`): one box with 24dp
  corners, as on iPhone (2026-12-20; before, each row was its own Material 3
  Expressive segment with gaps). Between visible rows runs a 1px line in
  `CashuTheme.colors.detailRowDivider` (black 20% light, white 15% dark;
  `outlineVariant` all but vanished on a sheet's grey), from 16dp in to the
  end edge; a row with no height (closed) takes no room, and its line fades
  with it, so no line is doubled or left at an edge. The group draws the
  fill, so a row's cross-fading text keeps a solid box, and clips its content
  so a ripple stays inside. Fill: `surfaceContainer` on the canvas,
  `surfaceContainerHighest` on a sheet's grey (`LocalOnSheetGround`, set by
  `CashuModalBottomSheet` when its container is not the canvas colour;
  `LocalCompactSheetStyle` can't say this, because full-height white sheets
  set it too). Width: the content width, up to 560dp, centred
  (`detailGroupWidth`). Inside a group `InspectorRow`, `DescriptionDetailRow`,
  `ExplorerLinkRow`, `DisclosureRow` and `OnchainDepositStatusRow` fill their
  row with 16dp sides, 12dp top and bottom and at least 48dp height,
  whatever their style; outside one (the Mint detail page) they are as
  before. Each row must be one child: a helper that stacks rows in one
  `Column` would make them one row.
- **Worst-case data** (2026-12-10): mint-supplied text has no limit in CDK or
  the NUTs, so rows are built for the worst real value, and the fixtures in
  `screenshotTest/.../ui/worst/` keep them honest (long names, deep-path URLs,
  emoji-first names with no icon, one sat to 21 million BTC, mint error
  sentences, 320 dp and 2× text). The rules they pin: a Mints row's balance
  moves under the address when it would leave the name less room than itself,
  as History's rows do; Cashu Request rows use History's `LedgerRowLayout`;
  picker rows wrap the name and the line under it, and only an address keeps
  to one line, cut in the middle; mint detail rows stack at large text and
  whenever an amount can't fit beside its label; the payment status message
  has no line limit, with `scrollEndDivider` over the buttons when it runs on;
  a monogram is the name's first whole character, sized from the avatar; the
  confirmation toast is a capsule on one line and a rounded box when it wraps.
- **Nearby payments** (2026-12-18): paying a phone close by over the
  Bitchat Bluetooth mesh. On screen it is only ever "Nearby" (Send's method
  row "Nearby" / "Pay a phone close by", the sheet title, Settings ›
  "Nearby payments"); Bitchat, Noise and hops are never named. Every string
  lives in `BitchatCopy` (`nearby/BitchatCopy.kt`), the contract in
  `docs/product/copy-guidance.md`, Nearby.
  - *One glyph.* Material's `Radar` (`NearbyIcon`) marks Nearby wherever it
    appears: Send's method row and Settings › Nearby payments. It previews the radar sheet it opens, names no transport, and
    shares no arcs with Tap's contactless glyph beside it. Bluetooth glyphs
    stay only where Bluetooth itself is the problem (Allow Bluetooth,
    Bluetooth off, unavailable).
  - *Trust without colour.* A remembered receiver says "Remembered" under
    its saved name in `onSurfaceVariant`, with any memo on the line below;
    a new one shows nothing on its row; a phone that uses a saved
    receiver's name with another key shows the caution glyph
    (`onPendingContainer`) and says so in `cautionText`. Trust has no check
    glyph, which would read as "selected" or "paid". No green or
    orange dots, no tinted names. Monograms come from `NameMonogram`, the
    mint avatar's grey disc.
  - *Who you are, first.* The sheet opens on "You appear as" over your
    name in `headlineSmall` SemiBold, with a Compact `GhostButton` "Edit"
    (`NearbyNameLockup`). The receiver shows the same lockup in a
    `surfaceContainer` card ("Visible nearby as", a breathing dot on
    `CashuMotion.WaitingPulseMs`) on its Cashu Request, in place of the old
    pill; only the setup states (Allow Bluetooth, Bluetooth off) stay pills.
    While a payer is connected or paying, "{sender name} connected" (or
    "Sender connected") expands under the name in `bodyMedium`, secondary
    ink: the receiver's only sign of a remembered payer, which skips the
    emoji check.
    *(2026-12-19: on the Cashu Request the card is gone. Nearby is a
    centred status line under the QR, the breathing dot and "Visible
    nearby", which becomes "{sender name} connected" with the dot still
    while a payer is on the line, and a "Nearby name" row among the
    request's rows, with the pencil while the name can change. Allow
    Bluetooth and Bluetooth off take that row's place; see "The Cashu
    Request uses the shared detail rows" below.)*
    *(2026-12-20: the status line and the setup row become the radar,
    `NearbyReceiveRadar`, as on iOS: the pay radar's two hairline rings at
    84dp (`NearbyReceiveRings`) with your ink dot at the centre and one
    `bodyMedium` line under it. Visible, a ring leaves you every 1.3 s (the
    same curve as iOS, counted from the moment you turn visible) and
    the line reads "Visible nearby as" your name; connected, the rings rest,
    the payer is a dot on the outer ring and "{sender name} connected" takes
    the line; without Bluetooth (or Location) the rings dim and hold
    still, the line reads "Nearby is off." and the underlined fix, and the
    picture and line are one button. The name row shows only while visible.)*
    *(2026-12-22: the rings sit before the line on every phone, at the
    `bodyMedium` line's height and scaled with the text, instead of at 84dp
    over it, so they never take room from the QR; as on iOS. The line's
    words fade through (`fadeThrough`, blurring), and the payer's slow ping
    is gone: at this size it ran over your own dot.)*
  - *The discover faces fade through.* The empty line, the one phone's card
    and the list land in one spot, so what leaves is gone before what arrives
    shows (`fadeThrough`), while the height eases on `nearbySizeSpec`. In the
    list a phone's row opens as it turns up and closes where it was as it
    leaves. A tapped row's amount goes before
    its spinner comes. *(2026-12-22)*
  - *The radar is decoration.* At most 320dp, giving up size on a
    short phone or at large text, never under 200dp; its band depends on the
    page and the header only, so it never moves as phones come and go
    (`NearbyDiscoverPage`, 2026-12-25). Two hairline rings
    (`Stroke.HairlineWidth`), a dot marking you at the centre (a 12dp ink
    dot in a 28dp halo of ink at 12%, since 2026-12-19; your monogram there
    read as one more phone), and a
    52dp monogram with its name (`labelMedium`) per receiver, nearer the
    centre when its signal is strong (RSSI only). Angles are a pure
    function of the receivers: same-ring nodes keep 70° / 42° apart and an
    outer node keeps `CrossRingGapDegrees` (48°) from every inner one, so a
    name never lands on a monogram. Past four phones the names go and the
    monograms shrink to 40dp; names stop growing at 1.3× font scale (they
    repeat the rows in full). A soft sweep turns once every
    `CashuMotion.NearbySweepMs` (6 s) and each phone swells a little as it
    passes; both rest under reduced motion, and previews catch the sweep
    at one o'clock. TalkBack hears it once, as a count.
    *(2026-12-19, same as iOS: the pass is a ping from
    `BitchatPresentation.radarPing`, rising over about 67 ms instead of in
    one frame and settling over about 1 s, a 6% swell plus a thin ring that
    ripples out from the monogram. A phone that leaves fades and shrinks to
    92%, the reverse of its arrival. Past four phones the monograms ease
    down and the names fade instead of snapping. While a phone is
    connecting the sweep fades out and the other phones step back to the
    rows' `WaitingRowAlpha`.)*
  - *One phone is a card, several are rows.* A single receiver gets a
    `surfaceContainer` card docked at the bottom, 12dp from the edges with
    36dp corners: 48dp monogram, name in `titleLarge` (with the
    caution glyph when it borrows a saved name), "Remembered" / "New" or
    the caution line, the amount in
    `amountCompact` ("Any amount" in `onSurfaceVariant` when open) with the
    memo right under it, and a `PrimaryButton` in solid ink (`ButtonDefaults.buttonColors()`;
    a grey fill vanishes on the grey card),
    "Pay {name}", that shows its loading state while connecting. Two or more
    are bare rows, with no `DetailRowGroup` around them; connecting there is a `LoadingIndicator` in the tapped row's
    amount slot, the other rows stepping back, never a face of its own.
  - *Paying reuses Send's faces.* `ui/send/PayFaces.kt` holds Send's pinned
    `ToRow`, `AmountFace` (keypad) and `PayReviewScaffold` (review skeleton);
    Send and Nearby both draw from it, and `UnifiedSendScreen` knows nothing
    of Bitchat. Nearby passes its own recipient slot (monogram, name, trust
    glyph). A fixed-amount request opens on the review; an open one on the
    keypad first. Pay is the `SecondaryButton`, as every Cashu Request Pay
    is. Back steps review → keypad → list, with Transfer's predictive-back
    lean.
  - *The emoji check, once per receiver.* The protocol is
    `docs/product/nearby-pairing.md`. The first time this phone pays a
    receiver it has not remembered, both phones show "Check the emojis" and
    the same four emojis (96dp at every text size, label in `bodyLarge`
    under each) before any amount. They sit on a circle in code order,
    clockwise from twelve, turning once every 240 s with the angle taken
    from the wall clock so two phones agree; each springs in
    `CashuMotion.NearbyEmojiStaggerMs` (80 ms) after the last with a
    `SegmentTick`. The circle only appears where its tiles clear each other
    at every angle; reduced motion, a narrow phone or large text get a still
    grid in code order (2×2, or one column when a label's longest word
    would not fit). TalkBack hears the four labels in order. The payer's
    `PrimaryButton` "They match" gathers the emojis into the status
    screen's success check (`PaymentSuccessGlyph(ink = true)`, with its
    entrance on `successGrowSpec()` and the `Confirm` haptic; 2026-12-19). It
    is drawn in ink, `onSurface` with the mark cut out, not the payment
    green, since nothing has been paid yet (2026-12-20). The title reads
    "Matched" and the impersonation caution, the prompt and both buttons
    fade out in place, as on the receiver's side and on iOS. It remembers the receiver under its
    advertised name, then moves on to the amount; "They don't match" (`GhostButton`) on either phone stops both,
    and the payer lands on "Stopped" / "Nothing was sent." A phone borrowing
    a saved receiver's name always checks, with the caution line above the
    emojis. The receiver's side is a full-screen overlay over its request
    that can only stop, and reads "Matched" for a moment when the payer
    confirms. Remembered receivers skip the check. There is no safety code
    anywhere, and no remember checkbox: matching is remembering.
  - *Default names.* A phone with no saved name is called by two words,
    adjective and noun ("Quiet Otter"), from SHA-256 of its 32-byte Noise
    static public key: `adjectives[digest[0] & 63] + " " + nouns[digest[1]
    & 63]`, over the two fixed 64-word lists in `BitchatDefaultNames`
    (`:bitchat-pay`). A peer id is the first 8 bytes of that digest, so the
    name also follows from a peer id's first four hex digits. iOS must use
    the same lists in the same order. A name the user saves always wins.
- **The Cashu Request uses the shared detail rows** (2026-12-19), as the
  Lightning and on-chain requests, History and the reviews do; iOS draws the
  same page. Under the unchanged top bar: the QR card (it gives way first,
  down to 120dp, so a 360×800 phone fits without scrolling), then these, top
  to bottom, and the Copy / New Request footer.
  `CashuRequestDetailBody.kt` draws it from one `CashuRequestDetailModel`, so
  previews and screenshots render the real page.
  - *The delivery notice* (the wallet won't hear this request's payments),
    said first, under the code it is about, in the detail-note style: no
    glyph, the rows' `bodyMedium`, the caution said in the title's ink
    (`DetailNoteText`).
  - *Nearby's status line*, centred and unboxed: `BreathingDot` and "Visible
    nearby" in `bodyMedium`, secondary ink. While a payer is connected or
    paying the words become "{sender name} connected" (or "Sender
    connected") and the dot holds still. Only while this phone is visible.
  - *The Tap pill*, as main drew it: a small `surfaceContainer` pill with
    `Icons.Outlined.Nfc` and one line from the NFC phase (`TapReceiveCopy`):
    "Ask the sender to hold their phone near yours"; "Add an amount to turn
    it on" (opens the amount editor); "Turn on NFC to use it" (opens NFC
    settings, else wireless settings); "Choose a default mint to use it".
    It is a button only when it can fix something. No HCE hides it; a
    transfer keeps the ready look under its overlay.
  - *The rows*, `InspectorRow` with the label on the left and the value on
    the right, a pencil on what can change, all in one `DetailRowGroup`: "Nearby name" while this phone is
    visible (no pencil while a payer is connected; without Bluetooth the
    radar above asks for it, and TalkBack hears "Allow Bluetooth for Nearby"
    / "Turn on Bluetooth for Nearby" as its action); Amount (the
    amount, or "Set an amount"), Mint (or "Choose a mint"; "Any amount" and
    "Any mint" while the rows can't be edited), Unit, Description when
    set, Total received when above zero, and Details, which opens the
    technical sheet. Created is only on that sheet.
  - *A failed New Request* is a `DetailNotes` note after the rows.
  - *Motion, all from the existing vocabulary.* A line or row that comes
    or goes (the status line, the Tap pill, the Nearby, Unit, Description
    and Total received rows) is `QuietReveal`: a fade plus expand or shrink
    from the top on the quiet spring (`quietSpec()`, `quietSizeSpec()`); in
    the box its hairline fades with its height. A row that trades faces
    (Nearby's setup prompt and name, Amount's "Set an amount" and its value)
    cross-fades in place with `quietFade()`. Text that changes in
    place is an `AnimatedContent` with `quietFade()` and `morphBlur()`; the
    QR cross-fades on New Request. Looks are held across the coordinators'
    Inactive pause (an edit, a resume), and anything that settles in the
    first 300ms (`rememberEntranceSettled()`, wrapping `awaitSwapSettled()`) lands without motion, so the page
    opens in place. No entrance stagger (retired, product DESIGN.md §6,
    item 1).
  - *Scroll.* At 200% text the page scrolls: `PaymentDetailContent`'s
    `endsAboveButtons` draws `scrollEndDivider` and adds `spacing.section`
    of end room once the QR is at its floor. `PaymentDetailContent`
    measures the details before sizing the QR (`SubcomposeLayout`), which
    also removes the one-frame QR jump on Transaction detail and Receive
    Lightning.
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
- **Private keys and seed words open the keyboard in incognito**
  (2026-12-10, both apps). The keyboard must never learn an nsec or a seed
  word, or it offers the value back later as a suggestion in another app.
  `IncognitoKeyboard { … }` (`ui/components/IncognitoKeyboard.kt`) adds
  `EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING` to the field's keyboard
  request (Gboard shows its incognito icon), since `KeyboardOptions` has no
  switch for it. It wraps the nsec import fields (Nostr, Locked Ecash) and the
  seed word card (restore and onboarding). The password keyboard is not used:
  it invites password managers to offer to save the value and hides it as
  dots.

### Layout invariants (kept from the structural pass)
- Measure, never assume, overlay heights (Home pinned header is pre-measured
  via `SubcomposeLayout`, so the first frame lays out with the correct list
  inset and fade mask — no hide-first-frame hacks).
- Consume the shell scaffold's window insets exactly once
  (`.consumeWindowInsets(contentPadding)` on every tab).
- Bottom inset spacers use `windowInsetsBottomHeight(WindowInsets.navigationBars)`.
- Dimension parameters are `Dp`, never raw `Int`.
- **Nothing moves while work runs in place** (2026-12-10). A number that
  ticks on its own (an invoice's "Expires in", the animated-QR scan
  percentage) chains `withMonoDigits()`. A control that swaps between states
  holds the size of its largest state: `PrimaryButton` keeps its label laid
  out, unseen, under the spinner, so it never shrinks at a large font scale;
  a spinner standing in for an icon button sits in the button's own 48 dp
  box; a text button whose label changes reserves the wider label. A check
  the user started shows its progress in its own button only, not in a second
  line that pushes the rows. Single-line slots (the Home fiat line, its "+N"
  and "Preparing wallet…") shrink to fit rather than wrap.
- **The keyboard is an inset, never a pan** (2026-12-10). `MainActivity` is
  `adjustResize`; left unset, Android panned the whole window and slid the top
  bar under the status bar. So every screen with a field pads for it itself:
  `.padding(padding).consumeWindowInsets(padding).imePadding()` on the scroll
  column (consumed first, or the navigation bar is counted twice above the
  keyboard). Sheets run in their own window and are unaffected.
- **Each field asks for the keyboard its value needs** (2026-12-10, iOS
  parity). Mint and relay addresses: `KeyboardType.Uri`. Tokens, invoices,
  destinations, nsec keys and seed words: `KeyboardType.Ascii`. All of these
  turn off autocorrect and capitals. The enter key does the screen's action
  (Add, Import, Review Import) and does nothing on an empty field; on a
  multi-line paste field it closes the keyboard instead of adding a line.
- **Opaque strings use the fixed 8…6 cut** (2026-12-10, both apps). A key,
  token, request or connection code shows its first 8 and last 6 characters
  around one ellipsis, never as much as fits the width: the Wallet Connect
  code row, the text under a Settings QR, npubs and locking keys
  (`P2PKKeyDisplay.shortLabel`), the Send To row and receipts
  (`PaymentRequestDecoder.middleTruncated`). Mint URLs are not opaque and keep
  the width-filled middle cut.
- **Fiat: the currency sets the decimals, the region the rest** (2026-12-10,
  both apps). `FiatDecimals.of(code)` reads ISO 4217 through Java's
  `Currency` (two for dollars and euros, none for yen or won), except for
  the 18 currencies CLDR writes in whole units though ISO lists decimals
  (rupiah, forint and others). Those are listed in `FiatDecimals` so Android
  shows what iOS shows. `AmountFormatter` formats with that
  many decimals in the device's region, and less than the smallest step is
  dust and not shown. The keypad's fiat entry takes the same count, so yen
  and won show no decimal key. Sats and BTC are unchanged.
- **Currency Off means no fiat anywhere** (2026-12-10, both apps). With the
  Currency setting Off, `PriceService` publishes no price, cached or not, so
  no fiat line shows, the keypad can't be in fiat, and a saved fiat keypad
  preference falls back to sats until a currency is chosen again. The
  Currency setting is the one switch: a stale `price.enabled` flag does not
  turn prices on behind it. The list offers USD and EUR first, then the
  rest alphabetically; every code must be one Coinbase's spot price answers.
- **A waiting payment reaches its outcome on the same screen** (2026-12-10,
  both apps). Send's "Payment processing" and "Waiting for mint" faces stay
  until the outcome is final, then follow the ledger: the check when the
  mint pays, the same failure face an immediate failure gets when it gives
  the funds back (`Step.Status.resolvedBy`). The screen asks the mint again
  every 10 s while it waits, and the glyph crossfades from the clock.
- **A refunded payment is a plain failure** (2026-12-10, both apps). When a
  Lightning or on-chain payment fails and the mint gives the funds back,
  at once or later from "Waiting for mint", Send shows "Payment failed"
  with the red X, the same words as the History row, and "The payment
  didn't go through, and your funds are back in your wallet." Try Again is
  the main button and asks the mint for a new quote on the review, since
  the old one is spent and is never sent again (`retryNeedsFreshQuote`);
  Done sits under it as the quiet filled `SecondaryButton`, the same
  second-choice button as Change Amount and Retry Quote (and iOS's
  `flatSheetSecondaryButton`), and closes the flow. Android keeps
  the title in sentence case. The "Waiting for mint" face and every other
  failure keep their own words.
- **Same-name mints show their address in pickers** (2026-12-10, both apps).
  When two mints in `MintPickerSheet` share a name, each row adds its host
  under the name, or host and path when the hosts match too, on one line cut
  in the middle (`sameNameAddresses`).
- **Errors that answer a tap sit below the button** (2026-12-10, both apps).
  A notice that a button's tap produced goes under that button, so the button
  never moves under the finger: mint detail (Set as Default, Remove, and the
  "Couldn't refresh" block with its Retry, `MintRefreshRecovery`), Add mint
  (Paste and Add mint), Connect a mint (a failed quick add under Add by URL
  and Discover), Lightning address setup's retry, and Contactless limits.
  On the compact add-mint sheets (Add mint, and Connect a mint's picker) the
  notice fills room held for it from the start (`ReservedNoticeSlot`, sized
  to the longest usual message), since a bottom sheet that grew pushed the
  title, field and buttons up as the error arrived.
  An error that a toggle produced already sits in the footer below it. Mint
  detail shows the mint's saved report (message, capabilities, contact,
  software) at once and refreshes it from the live fetch; with nothing saved,
  Capabilities keeps its room while the first fetch runs. A re-check of a
  token keeps the last result on screen until the new one arrives, and
  TalkBack is told again when the new result is the same
  (`rememberAccessibilityAnnouncer`). An error or caution notice and a failed
  payment's message are selectable, so a mint's words can be copied; nothing
  there dismisses on a tap.
- **Keep the screen awake for an animated QR** (2026-12-10, both apps).
  While a QR is cycling through animated frames, `Modifier.keepScreenOn()`
  holds the screen on; brightness is left alone.
- **QR codes use the shared rounded style** (2026-12-20, both apps).
  `QrSymbolImage` (`ui/components/QrSymbolStyle.kt`) draws ZXing's module
  grid as one even-odd vector path: rounded-square modules, rounded finder
  markers, square alignment markers, black on white. Geometry matches iOS
  `QRCodeStyle.swift`; see DESIGN.md → QR codes.
- **System bar icons follow what is under them.** The scanner is black in both
  themes, so it turns the status bar icons light while it is up and gives them
  back as it starts to leave.

### Haptics
`LocalHapticFeedback`: selection-class ticks on taps/toggles, `Confirm`/`Reject`
on payment terminal outcomes, `LongPress` where a long-press acts. Never
double-buzz one gesture.

**Every copy is one light tick** (2026-12-10, both apps). Copies go through
`rememberCopyAction()` (`ui/components/CopyAction.kt`): the value lands on the
clipboard, `WalletHaptic.Selection` ticks, and the toast names what was
copied. No copy buzzes for success or stays silent. Receive's Paste with an
empty clipboard gives the same tick and no notice.

**Copied seeds, private keys and the Wallet Connect code are sensitive and expire** (2026-12-10, both
apps). `copy(…, sensitive = true)` marks the clip with
`ClipDescription.EXTRA_IS_SENSITIVE`, so Android 13 and later show dots in
the system's copy preview, and `security/SensitiveClipboard.kt` takes it off the
clipboard two minutes later. Android lets only the app in front look at the
clipboard, so if the two minutes end while the app is in the background the
clip stays until the app is next in front, and is cleared then. It is
cleared only if the clipboard still holds that same clip, matched by the time
it was set, so a later copy is never wiped and the app never reads the value
back. The clip's time and expiry are also kept on disk (never the value),
so if Android ends the app's process first, the next launch still clears
it. iOS marks the
item local-only with the same expiry.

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

- QR pipeline internals (`ui/components/QRCodeView.kt`,
  `requests/AnimatedUrDecoder.kt`) are off-limits; style around them. The module
  drawing lives in `QrSymbolStyle.kt` and follows DESIGN.md → QR codes; any
  change to it needs the scanner checks described in
  `docs/product/qr-style-scan-compatibility.md`.
- The Nostr/P2PK seed is `sha256(mnemonic utf8)` on both platforms — never
  change unilaterally.
