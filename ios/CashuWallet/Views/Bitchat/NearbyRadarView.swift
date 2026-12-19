import SwiftUI

/// The picture on the discover face: you at the centre as the monogram of your
/// name, two hairline rings around you, and a monogram for each phone asking to
/// be paid with its name underneath, nearer the centre when its signal is
/// strong. Each angle is a pure function of the peer, so a refresh never moves
/// a phone. While scanning, a soft sweep turns once every 6 s and each phone
/// pulses as the sweep passes it; Reduce Motion hides both.
///
/// Past four phones the names go and the monograms shrink, so a busy room stays
/// legible. Names stop growing at the largest standard text size (about 1.3×):
/// they repeat the rows below, which carry every name in full.
///
/// Decoration only: the card or rows below carry names, amounts, and taps, so
/// VoiceOver hears the radar once as a count.
struct NearbyRadarView: View {
    let requests: [NearbyPaymentRequest]
    let localName: String
    var scanning: Bool = true

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var initialIds: Set<String> = []
    @State private var capturedInitial = false

    private static let ringFractions: [CGFloat] = [0.5, 0.9]
    private static let maxWidth: CGFloat = 300
    private static let centreSize: CGFloat = 52
    private static let nodeSize: CGFloat = 48
    private static let crowdedNodeSize: CGFloat = 40
    /// Room under a node for its name.
    private static let nameHeight: CGFloat = 20
    /// The sweep's trailing glow, in degrees.
    private static let sweepTrail: Double = 70

    private var animates: Bool { scanning && !reduceMotion }

    var body: some View {
        let placements = NearbyPresentation.radarPlacements(for: requests)
        let byId = Dictionary(requests.map { ($0.requestId, $0) }, uniquingKeysWith: { first, _ in first })
        let showsNames = NearbyPresentation.radarShowsNames(count: placements.count)
        let nodeSize = showsNames ? Self.nodeSize : Self.crowdedNodeSize

        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            let radius = side / 2
            let center = CGPoint(x: geo.size.width / 2, y: geo.size.height / 2)

            TimelineView(.animation(paused: !animates)) { timeline in
                let seconds = timeline.date.timeIntervalSinceReferenceDate
                let sweep = NearbyPresentation.radarSweepDegrees(seconds: seconds)

                ZStack {
                    Canvas { context, size in
                        drawRings(in: &context, size: size)
                        if animates {
                            drawSweep(in: &context, size: size, sweepDegrees: sweep)
                        }
                    }

                    MintAvatarView(iconUrl: nil, name: localName, size: Self.centreSize)
                        .position(center)

                    ForEach(placements, id: \.requestId) { placement in
                        if let request = byId[placement.requestId] {
                            let point = nodePoint(
                                for: placement,
                                center: center,
                                radius: radius,
                                bounds: geo.size,
                                nodeSize: nodeSize,
                                nameHeight: showsNames ? Self.nameHeight : 0
                            )
                            let pulse = animates
                                ? NearbyPresentation.radarPulse(sweepDegrees: sweep, nodeDegrees: placement.angleDegrees)
                                : 0
                            NearbyRadarNodeView(
                                name: request.displayName,
                                size: nodeSize,
                                showsName: showsNames,
                                pulse: pulse,
                                arrivesAtOnce: reduceMotion || initialIds.contains(placement.requestId)
                            )
                            .position(point)
                            .animation(reduceMotion ? nil : CashuMotion.reflow, value: placement)
                        }
                    }
                }
            }
        }
        .aspectRatio(1, contentMode: .fit)
        .frame(maxWidth: Self.maxWidth)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(NearbyCopy.radarSummary(count: requests.count))
        .onAppear {
            if !capturedInitial {
                initialIds = Set(requests.map(\.requestId))
                capturedInitial = true
            }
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
    /// a hairline at the edge itself. Monochrome: ink at low opacity.
    private func drawSweep(in context: inout GraphicsContext, size: CGSize, sweepDegrees: Double) {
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
            context.fill(wedge, with: .color(Color.primary.opacity(0.14 * fade * fade)))
        }
        let edgeRadians = sweepDegrees * .pi / 180
        var edge = Path()
        edge.move(to: c)
        edge.addLine(to: CGPoint(x: c.x + cos(edgeRadians) * r, y: c.y + sin(edgeRadians) * r))
        context.stroke(edge, with: .color(Color.primary.opacity(0.3)), lineWidth: 0.75)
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

/// One phone on the radar: its monogram, a soft ring that swells as the sweep
/// passes, and its name underneath (hung below so the circle sits on the ring)
/// unless the radar is crowded. The name stops growing at `.xxxLarge`.
private struct NearbyRadarNodeView: View {
    let name: String
    let size: CGFloat
    let showsName: Bool
    let pulse: Double
    let arrivesAtOnce: Bool

    @State private var appeared: Bool

    init(name: String, size: CGFloat, showsName: Bool, pulse: Double, arrivesAtOnce: Bool) {
        self.name = name
        self.size = size
        self.showsName = showsName
        self.pulse = pulse
        self.arrivesAtOnce = arrivesAtOnce
        self._appeared = State(initialValue: arrivesAtOnce)
    }

    var body: some View {
        MintAvatarView(iconUrl: nil, name: name, size: size)
            .background(
                Circle()
                    .stroke(Color.primary.opacity(0.28 * pulse), lineWidth: 1)
                    .frame(width: size + 18 * (1 - pulse) + 4, height: size + 18 * (1 - pulse) + 4)
            )
            .scaleEffect(1 + 0.06 * pulse)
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
                }
            }
            .opacity(appeared ? 1 : 0)
            .scaleEffect(appeared ? 1 : 0.92)
            .onAppear {
                guard !appeared else { return }
                withAnimation(CashuMotion.reflow) {
                    appeared = true
                }
            }
    }
}
