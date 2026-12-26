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
  the title of a note after a screen's details and a mint's problem on Transfer take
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
  (cross-fade mask — see below), `QuietReveal` (a line or note opening or
  closing in place). Reuse these instead of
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
  states and its button fade with the same pair.)*
  *(2026-12-19: every terminal says its facts while processing now (see
  DESIGN.md, "The status screen is one frame"). The hero's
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
- **Notes after a screen's details go through `DetailNotes`** (2026-12-04,
  amended 2026-12-26, iOS parity): a list of `DetailNote(text, severity, title,
  detail)` centred in the lines' column (`detailLineColumn`) and in their
  `bodyMedium`, with no glyph, 16dp below the lines or chips. Each note is one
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
  ("mint.northwind-industr" / "ies"). Detail lines, notes and the Details
  page's values draw through `withHostBreaks`, which adds a zero-width
  space before each dot and after each hyphen inside a host, and keep their
  plain text for TalkBack and tests with `plainTextSemantics`. In a centred line
  or a note an address that fits on a line of its own stays whole
  (`detailLineText`), or `LineBreak.Heading` would split it in the middle.
- **A payment's facts are lines, not rows** (2026-12-26, iOS parity, see The
  Said-in-Words Rule in `docs/product/DESIGN.md`). It replaces the grouped box
  of `InspectorRow`s, which is gone with `ExplorerLinkRow`, `DisclosureRow` and
  `SkeletonValue`. The pieces, in `ui/components/`:
  - `DetailLines { DetailLine(…); DetailQuote(…) }` lays short sentences out in
    one centred column (`detailLineColumn`: up to 560dp wide, 24dp of its own at
    each side). It measures its children itself, so a line that comes and goes in
    a `QuietReveal` opens and closes together with the gap above it, and a stack
    with nothing to say takes no room, its `topGap` included. Each line must be
    one child. The type is `detailLineStyle`: `bodyMedium` with
    `LineBreak.Heading`, so a sentence that wraps breaks into lines of about
    the same length and leaves no word on its own; iOS does this by itself.
  - `DetailWords` holds the sentences, word for word the same as iOS's, and what
    TalkBack hears for them.
  - `DetailChips { DetailChip(…) }` is a centred `FlowRow` of Material's own
    small `FilledTonalButton` with a trailing glyph: 40dp high, `labelLarge`,
    `surfaceContainerHigh` on the canvas and `surfaceContainerHighest` on a
    sheet's grey (`LocalOnSheetGround`, set by `CashuModalBottomSheet` when its
    container is not the canvas colour; `LocalCompactSheetStyle` can't say this,
    because full-height white sheets set it too). Its 48dp touch target reaches
    past the face, so gaps over and under chips are 4dp less than the 20 and 12
    that show. `DetailsChip` and `ExplorerChip` are the two shared ones.
  - `DetailCostLine` goes directly over the button that spends, and brings its
    16dp to that button. `PayReviewScaffold` and `PaymentStatusScreen` keep 12dp
    between whatever is first in the footer and the hairline that shows while
    the content scrolls on under it (`scrollEndDivider`).
  - `DetailParty` is the avatar and name at the top of a review.
  - `DetailRowGroup { DetailFactRow(…); DetailOpenRow(…) }` is for the Details
    page and a mint's Technical details only: a `metadata` label over a
    `bodyLarge` value on the bare page, two short facts to a line up to 1.3×
    text. The rows carry the page's side margin themselves, so a ripple runs the
    whole width: place the group with no horizontal padding. Each row must be
    one child.
- **Worst-case data** (2026-12-10): mint-supplied text has no limit in CDK or
  the NUTs, so rows are built for the worst real value, and the fixtures in
  `screenshotTest/.../ui/worst/` keep them honest (long names, deep-path URLs,
  emoji-first names with no icon, one sat to 21 million BTC, mint error
  sentences, 320 dp and 2× text). The rules they pin: a Mints row's balance
  moves under the address when it would leave the name less room than itself,
  as History's rows do; Cashu Request rows use History's `LedgerRowLayout`;
  picker rows wrap the name and the line under it, and only an address keeps
  to one line, cut in the middle; a line of facts always wraps and a chip cuts
  its words in the middle, or wraps past 1.3× text; the payment status message
  has no line limit, with `scrollEndDivider` over the buttons when it runs on;
  a monogram is the name's first whole character, sized from the avatar; the
  confirmation toast is a capsule on one line and a rounded box when it wraps.
- **Nearby payments** (2026-12-18): paying a phone close by over the
  Bitchat Bluetooth mesh. On screen it is only ever "Nearby" (Send's method
  row "Nearby" / "Pay a phone close by", the sheet title, Settings ›
  "Nearby payments"); Bitchat, Noise and hops are never named. Every string
  lives in `BitchatCopy` (`ui/bitchat/BitchatCopy.kt`), the contract in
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
    Request page" below.)*
    *(2026-12-20: the status line and the setup row become the radar,
    `NearbyReceiveRadar`, as on iOS: the pay radar's two hairline rings at
    84dp (`NearbyReceiveRings`) with your ink dot at the centre and one
    `bodyMedium` line under it. Visible, a ring leaves you every 1.3 s (the
    same curve as iOS, counted from the moment you turn visible) and
    the line reads "Visible nearby as" your name; connected, the rings rest,
    the payer is a dot on the outer ring and "{sender name} connected" takes
    the line; without Bluetooth (or Location) the rings dim and hold
    still, the line reads "Nearby is off." and the underlined fix, and the
    picture and line are one button. The name row shows only while visible;
    since 2026-12-26 there is no such row, and the line itself, with a pencil
    after the name, opens the name sheet.)*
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
    are bare rows; connecting there is a `LoadingIndicator` in the tapped row's
    amount slot, the other rows stepping back, never a face of its own.
  - *Paying reuses Send's faces.* `ui/send/PayFaces.kt` holds Send's pinned
    `ToRow`, `AmountFace` (keypad) and `PayReviewScaffold` (review skeleton);
    Send and Nearby both draw from it, and `UnifiedSendScreen` knows nothing
    of Bitchat. Nearby passes its own recipient slot (monogram, name, trust
    glyph). A fixed-amount request opens on the review; an open one on the
    keypad first. Pay is the `SecondaryButton`, as every Cashu Request Pay
    is. Back steps review → keypad → list, with Transfer's predictive-back
    lean. *(2026-12-26: the review, and the face for a request that can't be
    paid, put the recipient on top instead of in the To row: a 64dp monogram,
    the name and the trust glyph, `NearbyRecipientHero`. The keypad keeps the
    row.)*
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
- **The Cashu Request page** (2026-12-19, amended 2026-12-26); iOS draws the
  same page. Under the unchanged top bar: the QR card (it gives way first,
  down to 120dp, so a 360×800 phone fits without scrolling), then these, top
  to bottom, and the Copy / New Request footer.
  `CashuRequestDetailBody.kt` draws it from one `CashuRequestDetailModel`, so
  previews and screenshots render the real page.
  - *The delivery notice* (the wallet won't hear this request's payments),
    said first, under the code it is about, in the detail-note style: no
    glyph, the lines' `bodyMedium`, the caution said in the title's ink
    (`DetailNoteText`).
  - *How a payer can reach this phone*, one centred line each, both drawn by
    `ReachLine`: a small glyph at the line's height, then the words, with no
    fill. A line that can be tapped is one button with its words underlined or
    a pencil after the name.
    - Nearby: the rings and "Visible nearby as" your name, "{sender name}
      connected" (or "Sender connected") while a payer is on the line, or
      "Nearby is off." and the underlined fix.
    - Tap: `Icons.Outlined.Nfc` and one line from the NFC phase
      (`TapReceiveCopy`): "Ask the sender to hold their phone near yours";
      "Add an amount to receive by tap" (opens the amount editor); "Turn on NFC
      to receive by tap" (opens NFC settings, else wireless settings); "Choose a
      default mint to receive by tap". No HCE hides it; a transfer keeps the
      ready look under its overlay. *(2026-12-26: it was a grey pill, the one
      surface on the page that wasn't a button.)*
  - *The request*, as `DetailChip`s with a pencil: the amount or "Set an
    amount", the mint or "Choose a mint", the unit when the mint has several,
    then Details. They dim while a payment arrives.
  - *What there is to know*, as `DetailLine`s under the chips: "Paid in USD"
    when the unit isn't sats and can't be changed, the description in quotes,
    and "₿2,100 received" once something has arrived. Created is only on
    Details.
  - *A failed New Request* is a `DetailNotes` note after the lines.
  - *Motion, all from the existing vocabulary.* A line that comes
    or goes (Nearby, Tap, the unit, the description and what was received)
    is `QuietReveal`: a fade plus expand or shrink
    from the top on the quiet spring (`quietSpec()`, `quietSizeSpec()`).
    A line's words change in place with `fadeThrough()` and `morphBlur()`, a
    fact's with `quietFade()` and no blur, since it may be money; an amount on
    its chip rolls its digits. The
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
  the funds back (`SendStatus.resolvedBy`). The screen asks the mint again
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
  `QrSymbolImage` (`Views/Components/QrSymbolStyle.kt`) draws ZXing's module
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
the system's copy preview, and `Core/SensitiveClipboard.kt` takes it off the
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

- QR pipeline internals (`Views/Components/QRCodeView.kt`,
  `Core/AnimatedUrDecoder.kt`) are off-limits; style around them. The module
  drawing lives in `QrSymbolStyle.kt` and follows DESIGN.md → QR codes; any
  change to it needs the scanner checks described in
  `docs/product/qr-style-scan-compatibility.md`.
- The Nostr/P2PK seed is `sha256(mnemonic utf8)` on both platforms — never
  change unilaterally.
