import SwiftUI

/// The picture above the Nearby list: two hairline rings around you, and a
/// monogram for each phone asking to be paid, nearer the centre when its
/// signal is strong. Each angle is a pure function of the peer, so a refresh
/// never moves a dot. While scanning, one quiet pulse leaves the centre every
/// 1.1 s; under Reduce Motion it rests.
///
/// Decoration only: the rows below carry names, amounts, and taps, so VoiceOver
/// hears the radar once as a count.
struct NearbyRadarView: View {
    let requests: [NearbyPaymentRequest]
    var scanning: Bool = true

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var initialIds: Set<String> = []
    @State private var capturedInitial = false

    private static let ringFractions: [CGFloat] = [0.5, 0.9]
    private static let maxWidth: CGFloat = 280
    private static let centreDotSize: CGFloat = 12
    private static let nodeSize: CGFloat = 40
    private static let pulseDuration: Double = 1.1

    var body: some View {
        let placements = NearbyPresentation.radarPlacements(for: requests)
        let byId = Dictionary(uniqueKeysWithValues: requests.map { ($0.requestId, $0) })

        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            let radius = side / 2
            let center = CGPoint(x: geo.size.width / 2, y: geo.size.height / 2)

            ZStack {
                TimelineView(.animation(paused: !scanning || reduceMotion)) { timeline in
                    let progress: CGFloat = {
                        guard scanning && !reduceMotion else { return 0 }
                        let t = timeline.date.timeIntervalSinceReferenceDate
                        return CGFloat(t.truncatingRemainder(dividingBy: Self.pulseDuration) / Self.pulseDuration)
                    }()

                    Canvas { context, size in
                        let r = min(size.width, size.height) / 2
                        let c = CGPoint(x: size.width / 2, y: size.height / 2)
                        let hairline: CGFloat = 0.5

                        for fraction in Self.ringFractions {
                            let ringR = r * fraction
                            let rect = CGRect(x: c.x - ringR, y: c.y - ringR, width: ringR * 2, height: ringR * 2)
                            context.stroke(
                                Path(ellipseIn: rect),
                                with: .color(Color(.separator)),
                                lineWidth: hairline
                            )
                        }

                        let dotR = Self.centreDotSize / 2
                        if scanning && !reduceMotion {
                            let outer = r * (Self.ringFractions.last ?? 0.9)
                            let pulseR = dotR + (outer - dotR) * progress
                            let pulseRect = CGRect(x: c.x - pulseR, y: c.y - pulseR, width: pulseR * 2, height: pulseR * 2)
                            context.stroke(
                                Path(ellipseIn: pulseRect),
                                with: .color(Color.primary.opacity(0.4 * (1 - progress))),
                                lineWidth: hairline
                            )
                        }

                        let dotRect = CGRect(x: c.x - dotR, y: c.y - dotR, width: Self.centreDotSize, height: Self.centreDotSize)
                        context.fill(Path(ellipseIn: dotRect), with: .color(.primary))
                    }
                }

                // Receiver monogram dots positioned deterministically by ring + angle.
                ForEach(placements, id: \.requestId) { placement in
                    if let request = byId[placement.requestId] {
                        let offset = unitOffset(for: placement)
                        let x = center.x + offset.x * radius
                        let y = center.y + offset.y * radius
                        NearbyRadarNodeView(
                            name: request.displayName,
                            size: Self.nodeSize,
                            arrivesAtOnce: reduceMotion || initialIds.contains(placement.requestId)
                        )
                        .position(
                            x: min(max(x, Self.nodeSize / 2), max(geo.size.width - Self.nodeSize / 2, Self.nodeSize / 2)),
                            y: min(max(y, Self.nodeSize / 2), max(geo.size.height - Self.nodeSize / 2, Self.nodeSize / 2))
                        )
                        .animation(reduceMotion ? nil : CashuMotion.reflow, value: placement)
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

    private func unitOffset(for placement: NearbyRadarPlacement) -> CGPoint {
        let radians = placement.angleDegrees * .pi / 180.0
        let idx = min(max(placement.ring, 0), Self.ringFractions.count - 1)
        let fraction = Self.ringFractions[idx]
        return CGPoint(x: cos(radians) * fraction, y: sin(radians) * fraction)
    }
}

private struct NearbyRadarNodeView: View {
    let name: String
    let size: CGFloat
    let arrivesAtOnce: Bool

    @State private var appeared: Bool

    init(name: String, size: CGFloat, arrivesAtOnce: Bool) {
        self.name = name
        self.size = size
        self.arrivesAtOnce = arrivesAtOnce
        self._appeared = State(initialValue: arrivesAtOnce)
    }

    var body: some View {
        MintAvatarView(iconUrl: nil, name: name, size: size)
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
