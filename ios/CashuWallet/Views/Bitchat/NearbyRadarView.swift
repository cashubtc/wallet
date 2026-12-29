import SwiftUI

/// The picture on the discover face: you at the centre as a dot, like a map's
/// "you are here" (a dot, never a monogram, so the centre never
/// repeats a phone's initial), two hairline rings around you, and a monogram
/// for each phone asking to be paid with its name underneath, nearer the centre when its signal is
/// strong. Each angle is a pure function of the peer, so a refresh never moves
/// a phone. While scanning, a soft sweep turns once every 6 s and each phone
/// pings as it passes (`NearbyPresentation.radarPing`); Reduce Motion hides
/// both. Phones arrive and leave with a fade from 92% size. While one is being
/// connected to, the sweep fades out and the others step back.
///
/// Past four phones the names go and the monograms shrink, so a busy room stays
/// legible. Names stop growing at the largest standard text size (about 1.3×):
/// they repeat the rows below, which carry every name in full.
///
/// Decoration only: the card or rows below carry names, amounts, and taps, so
/// VoiceOver hears the radar once as a count.
struct NearbyRadarView: View {
    let requests: [NearbyPaymentRequest]
    var scanning: Bool = true
    /// The phone being connected to, if any. The sweep and its pings fade
    /// out and every other phone steps back, as the rows below do.
    var focusedRequestId: String? = nil

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.colorScheme) private var colorScheme
    /// When the sweep last started fading out or back in.
    @State private var sweepFade: RadarSweepFade
    /// The sweep has finished fading out, so the frame clock can rest.
    @State private var sweepResting: Bool

    init(requests: [NearbyPaymentRequest], scanning: Bool = true, focusedRequestId: String? = nil) {
        self.requests = requests
        self.scanning = scanning
        self.focusedRequestId = focusedRequestId
        // Opened while a phone is already connecting: the sweep starts away,
        // as it would be had the radar watched the connection begin.
        _sweepFade = State(initialValue: focusedRequestId == nil ? .shown : .hidden)
        _sweepResting = State(initialValue: focusedRequestId != nil)
    }

    private static let ringFractions: [CGFloat] = [0.5, 0.9]
    private static let maxWidth: CGFloat = 300
    /// You: a 12 pt ink dot over a 28 pt halo of the same ink.
    private static let youDotSize: CGFloat = 12
    private static let youHaloSize: CGFloat = 28
    private static let youHaloOpacity: Double = 0.12
    private static let nodeSize: CGFloat = 48
    /// Past four phones the monograms shrink to 40 pt, by scaling, so the
    /// change can ease.
    private static let crowdedScale: CGFloat = 40 / 48
    /// Room under a node for its name.
    private static let nameHeight: CGFloat = 20
    /// The sweep's trailing glow, in degrees.
    private static let sweepTrail: Double = 70
    /// The wedge's strength at its edge, falling off to nothing at the tail.
    /// Dark ink on white reads far heavier than white ink on black, so light
    /// mode uses half the strength for the same faint glow.
    private var sweepPeakOpacity: Double { colorScheme == .dark ? 0.12 : 0.06 }
    private var sweepEdgeOpacity: Double { colorScheme == .dark ? 0.24 : 0.16 }
    /// Phones other than the one connecting step back to this, as their rows do.
    static let waitingOpacity: Double = 0.38

    private var clockRuns: Bool { scanning && !reduceMotion && !sweepResting }
    private var motion: Animation { reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow }

    var body: some View {
        let placements = NearbyPresentation.radarPlacements(for: requests)
        let byId = Dictionary(requests.map { ($0.requestId, $0) }, uniquingKeysWith: { first, _ in first })
        let showsNames = NearbyPresentation.radarShowsNames(count: placements.count)
        let visualNodeSize = showsNames ? Self.nodeSize : Self.nodeSize * Self.crowdedScale

        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            let radius = side / 2
            let center = CGPoint(x: geo.size.width / 2, y: geo.size.height / 2)

            TimelineView(.animation(paused: !clockRuns)) { timeline in
                let sweep = NearbyPresentation.radarSweepDegrees(seconds: timeline.date.timeIntervalSinceReferenceDate)
                // How much of the sweep is showing: it fades as a phone is
                // being connected to, and its pings with it.
                let visibility = (scanning && !reduceMotion) ? sweepFade.value(at: timeline.date) : 0

                ZStack {
                    Canvas { context, size in
                        drawRings(in: &context, size: size)
                        if visibility > 0 {
                            drawSweep(in: &context, size: size, sweepDegrees: sweep, visibility: visibility)
                        }
                    }

                    ZStack {
                        Circle()
                            .fill(Color.primary.opacity(Self.youHaloOpacity))
                            .frame(width: Self.youHaloSize, height: Self.youHaloSize)
                        Circle()
                            .fill(Color.primary)
                            .frame(width: Self.youDotSize, height: Self.youDotSize)
                    }
                    .position(center)

                    ForEach(placements, id: \.requestId) { placement in
                        if let request = byId[placement.requestId] {
                            let point = nodePoint(
                                for: placement,
                                center: center,
                                radius: radius,
                                bounds: geo.size,
                                nodeSize: visualNodeSize,
                                nameHeight: showsNames ? Self.nameHeight : 0
                            )
                            let ping = visibility > 0
                                ? NearbyPresentation.radarPing(
                                    behindDegrees: NearbyPresentation.radarDegreesBehind(
                                        sweepDegrees: sweep,
                                        nodeDegrees: placement.angleDegrees
                                    )
                                )
                                : (envelope: 0, ring: 0)
                            let stepsBack = focusedRequestId != nil && focusedRequestId != placement.requestId
                            NearbyRadarNodeView(
                                name: request.displayName,
                                size: Self.nodeSize,
                                crowdedScale: showsNames ? 1 : Self.crowdedScale,
                                showsName: showsNames,
                                envelope: ping.envelope * visibility,
                                ring: ping.ring
                            )
                            .opacity(stepsBack ? Self.waitingOpacity : 1)
                            .animation(motion, value: stepsBack)
                            .position(point)
                            .animation(reduceMotion ? nil : CashuMotion.reflow, value: point)
                            // A phone arrives and leaves fading, from 92% of its
                            // size about its own centre. Under Reduce Motion it
                            // only fades.
                            .transition(
                                reduceMotion
                                    ? .opacity
                                    : AnyTransition.opacity.combined(with: .scale(
                                        scale: 0.92,
                                        anchor: UnitPoint(
                                            x: point.x / max(geo.size.width, 1),
                                            y: point.y / max(geo.size.height, 1)
                                        )
                                    ))
                            )
                        }
                    }
                }
            }
        }
        .aspectRatio(1, contentMode: .fit)
        .frame(maxWidth: Self.maxWidth)
        .frame(maxWidth: .infinity)
        // Phones come, go and change size on the page's reflow (a fade under
        // Reduce Motion). Those already there when the radar opens are
        // simply there: nothing has changed yet, so nothing animates.
        .animation(motion, value: requests.map(\.requestId))
        .animation(motion, value: showsNames)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(NearbyCopy.radarSummary(count: requests.count))
        .onChange(of: focusedRequestId) { _, focused in
            let now = Date()
            sweepFade = RadarSweepFade(start: now, from: sweepFade.value(at: now), to: focused == nil ? 1 : 0)
            sweepResting = false
        }
        .task(id: sweepFade) {
            // Once the sweep has faded out, let the frame clock rest.
            guard sweepFade.to == 0 else { return }
            try? await Task.sleep(for: .seconds(RadarSweepFade.duration + 0.05))
            guard !Task.isCancelled else { return }
            sweepResting = true
        }
    }

    private func drawRings(in context: inout GraphicsContext, size: CGSize) {
        let r = min(size.width, size.height) / 2
        let c = CGPoint(x: size.width / 2, y: size.height / 2)
        for fraction in Self.ringFractions {
            let ringR = r * fraction
            let rect = CGRect(x: c.x - ringR, y: c.y - ringR, width: ringR * 2, height: ringR * 2)
            context.stroke(Path(ellipseIn: rect), with: .color(Color(.separator)), lineWidth: 0.5)
        }
    }

    /// A wedge that fades from the leading edge back over `sweepTrail`, plus
    /// a hairline at the edge itself. Monochrome: ink at low opacity, scaled
    /// by `visibility` while it fades out or back in. Android draws the same.
    private func drawSweep(in context: inout GraphicsContext, size: CGSize, sweepDegrees: Double, visibility: Double) {
        let r = min(size.width, size.height) / 2 * (Self.ringFractions.last ?? 0.9)
        let c = CGPoint(x: size.width / 2, y: size.height / 2)
        let steps = 28
        let stepDegrees = Self.sweepTrail / Double(steps)
        for i in 0..<steps {
            let end = sweepDegrees - Double(i) * stepDegrees
            let start = end - stepDegrees
            // A thin triangle per step: at 2.5° the chord is the arc.
            let a0 = start * .pi / 180
            let a1 = end * .pi / 180
            var wedge = Path()
            wedge.move(to: c)
            wedge.addLine(to: CGPoint(x: c.x + cos(a0) * r, y: c.y + sin(a0) * r))
            wedge.addLine(to: CGPoint(x: c.x + cos(a1) * r, y: c.y + sin(a1) * r))
            wedge.closeSubpath()
            let fade = 1 - Double(i) / Double(steps)
            context.fill(wedge, with: .color(Color.primary.opacity(sweepPeakOpacity * fade * fade * visibility)))
        }
        let edgeRadians = sweepDegrees * .pi / 180
        var edge = Path()
        edge.move(to: c)
        edge.addLine(to: CGPoint(x: c.x + cos(edgeRadians) * r, y: c.y + sin(edgeRadians) * r))
        context.stroke(edge, with: .color(Color.primary.opacity(sweepEdgeOpacity * visibility)), lineWidth: 0.75)
    }

    /// The node's monogram centre: on its ring, clamped so the circle and the
    /// name under it stay inside the radar.
    private func nodePoint(
        for placement: NearbyRadarPlacement,
        center: CGPoint,
        radius: CGFloat,
        bounds: CGSize,
        nodeSize: CGFloat,
        nameHeight: CGFloat
    ) -> CGPoint {
        let radians = placement.angleDegrees * .pi / 180.0
        let idx = min(max(placement.ring, 0), Self.ringFractions.count - 1)
        let fraction = Self.ringFractions[idx]
        let x = center.x + cos(radians) * fraction * radius
        let y = center.y + sin(radians) * fraction * radius
        let half = nodeSize / 2
        return CGPoint(
            x: min(max(x, half), max(bounds.width - half, half)),
            y: min(max(y, half), max(bounds.height - half - nameHeight, half))
        )
    }
}

/// The sweep's fade as a phone is connected to and back, on the clock the
/// sweep already runs on, so the wedge and the pings fade together. Eases
/// out over the page's reflow length (`CashuMotion.reflowDuration`).
private struct RadarSweepFade: Equatable {
    static let duration: Double = CashuMotion.reflowDuration
    static let shown = RadarSweepFade(start: .distantPast, from: 1, to: 1)
    static let hidden = RadarSweepFade(start: .distantPast, from: 0, to: 0)

    let start: Date
    let from: Double
    let to: Double

    func value(at date: Date) -> Double {
        let t = min(max(date.timeIntervalSince(start) / Self.duration, 0), 1)
        let eased = 1 - pow(1 - t, 3)
        return from + (to - from) * eased
    }
}

/// One phone on the radar: its monogram, its ping as the sweep passes (a
/// small swell and a ring that spreads and fades), and its name underneath
/// (hung below so the circle sits on the ring) unless the radar is crowded.
/// The name stops growing at `.xxxLarge`.
private struct NearbyRadarNodeView: View {
    let name: String
    let size: CGFloat
    let crowdedScale: CGFloat
    let showsName: Bool
    /// The ping's strength, 0 to 1.
    let envelope: Double
    /// How far the ping's ring has spread, 0 to 1.
    let ring: Double

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let ringSide = size + 4 + 18 * ring
        MintAvatarView(iconUrl: nil, name: name, size: size)
            .background(
                Circle()
                    .stroke(Color.primary.opacity(0.28 * envelope), lineWidth: 1)
                    .frame(width: ringSide, height: ringSide)
            )
            .scaleEffect(1 + 0.06 * envelope)
            .scaleEffect(crowdedScale)
            // The size eases when a fifth phone arrives; under Reduce Motion
            // it changes at once and only the names fade.
            .animation(reduceMotion ? nil : CashuMotion.reflow, value: crowdedScale)
            .overlay(alignment: .top) {
                if showsName {
                    Text(name)
                        .cashuText(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.tail)
                        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                        .frame(width: size * 2.2)
                        .offset(y: size + 4)
                        .transition(.opacity)
                }
            }
    }
}
