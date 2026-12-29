import SwiftUI
import Cdk

// MARK: - QR Speed/Size Settings

enum QRSpeed: String, CaseIterable {
    case fast = "F"
    case medium = "M"
    case slow = "S"
    
    var interval: Double {
        switch self {
        case .fast: return 0.1
        case .medium: return 0.3
        case .slow: return 0.5
        }
    }
    
    var next: QRSpeed {
        switch self {
        case .fast: return .medium
        case .medium: return .slow
        case .slow: return .fast
        }
    }
}

enum QRSize: String, CaseIterable {
    case small = "S"
    case medium = "M"
    case large = "L"
    
    var chunkSize: Int {
        switch self {
        case .small: return 50
        case .medium: return 100
        case .large: return 200
        }
    }
    
    var next: QRSize {
        switch self {
        case .small: return .medium
        case .medium: return .large
        case .large: return .small
        }
    }
}

// MARK: - QR Code View with Controls

/// VoiceOver action names exposed on actionable QR codes. They mirror the
/// Copy / Share entries of the long-press context menu the call site attaches —
/// the same options Android's shared QrCard announces to TalkBack.
enum QRContextAccessibility {
    static let copyActionName = "Copy"
    static let shareActionName = "Share"
}

/// Shared payment-code presentation for Receive and History. Both the context
/// menu and VoiceOver invoke the same actions; the caller owns the payload.
struct PaymentCodeCard: View {
    let content: String
    let size: CGFloat
    var staticOnly = true
    var isLoading = false
    let onCopy: () -> Void
    let onShare: () -> Void
    @Environment(\.isActivityPage) private var isActivityPage
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.displayScale) private var displayScale

    /// On a receipt page in light mode the white card sits on a white page,
    /// so a hairline keeps its edge. A sheet's grey and the dark canvas
    /// already set it apart.
    private var outlinesCard: Bool { isActivityPage && colorScheme == .light }

    var body: some View {
        // A new code fades in over the old one on the same white card, when
        // the caller animates the change (a Cashu Request's New Request).
        ZStack {
            QRCodeView(content: content, showControls: false, staticOnly: staticOnly,
                       onCopy: isLoading ? nil : onCopy, onShare: isLoading ? nil : onShare)
                .id(content)
                .transition(.opacity)
        }
            .opacity(isLoading ? 0.25 : 1)
            .accessibilityHidden(isLoading)
            .frame(width: size, height: size)
            .padding(16)
            .background(Color.white, in: RoundedRectangle(cornerRadius: 20))
            .overlay {
                if outlinesCard {
                    RoundedRectangle(cornerRadius: 20)
                        .strokeBorder(Color(uiColor: .separator), lineWidth: 1 / displayScale)
                }
            }
            .overlay {
                if isLoading {
                    ProgressView()
                        .controlSize(.large)
                        .tint(.black)
                        .accessibilityLabel("Updating QR code")
                }
            }
            .animation(CashuMotion.crossFade, value: isLoading)
            .allowsHitTesting(!isLoading)
            .contextMenu {
                if !isLoading {
                    Button(action: onCopy) { Label("Copy", systemImage: "doc.on.doc") }
                    Button(action: onShare) { Label("Share", systemImage: "square.and.arrow.up") }
                }
            }
    }
}

/// QR Code display view with animation support for large data
/// Includes per-QR speed and size controls like cashu.me
struct QRCodeView: View {
    private nonisolated(unsafe) static let symbolCache: NSCache<NSString, QRSymbol> = {
        let cache = NSCache<NSString, QRSymbol>()
        cache.countLimit = 32
        return cache
    }()

    private struct PlaybackKey: Equatable {
        let content: String
        let staticOnly: Bool
        let size: QRSize
        let speed: QRSpeed
    }

    let content: String
    var showControls: Bool = true
    /// When true, never UR-encode the content. Use for standardized payloads
    /// (BOLT11 invoices, BOLT12 offers, Bitcoin addresses) that other wallets
    /// expect to scan as a single static frame. UR-animated QRs only make
    /// sense for our own long Cashu tokens.
    var staticOnly: Bool = false
    /// VoiceOver Copy action, mirroring the long-press context menu's Copy.
    /// Leave nil on non-actionable QRs so assistive tech never promises an
    /// unavailable action.
    var onCopy: (() -> Void)? = nil
    /// VoiceOver Share action, mirroring the long-press context menu's Share.
    var onShare: (() -> Void)? = nil

    // Local settings per QR instance
    @State private var speed: QRSpeed = .fast
    @State private var size: QRSize = .large

    @State private var totalParts: Int = 1

    // Encoding the QR on every body pass rebuilt the symbol each time; inside
    // an animated update (a quote refresh while the invoice is showing) the
    // old and new codes cross-dissolved and the modules went grey for a
    // frame. Cache per source string so re-renders reuse the same symbol.
    @State private var renderedQR: (source: String, symbol: QRSymbol)?

    private var isDirectlyStatic: Bool {
        staticOnly || content.count <= size.chunkSize
    }

    private var displayedSymbol: QRSymbol? {
        if isDirectlyStatic {
            if let renderedQR, renderedQR.source == content { return renderedQR.symbol }
            return Self.cachedSymbol(for: content)
        }
        return renderedQR?.symbol
    }

    private var playbackKey: PlaybackKey {
        PlaybackKey(content: content, staticOnly: staticOnly, size: size, speed: speed)
    }

    var body: some View {
        VStack(spacing: 8) {
            // QR Code
            Group {
                if let symbol = displayedSymbol {
                    QRSymbolView(symbol: symbol)
                        .accessibilityElement(children: .ignore)
                        .accessibilityAddTraits(.isImage)
                        .accessibilityLabel("QR code")
                        .accessibilityHint("Contains scannable payment data")
                        .accessibilityActions {
                            if let onCopy {
                                Button(QRContextAccessibility.copyActionName, action: onCopy)
                            }
                            if let onShare {
                                Button(QRContextAccessibility.shareActionName, action: onShare)
                            }
                        }
                } else {
                    Rectangle()
                        .fill(.tertiary)
                        .overlay(
                            Image(systemName: "qrcode")
                                .font(.title)
                                .foregroundStyle(.secondary)
                        )
                        .accessibilityLabel("QR code loading")
                }
            }
            
            // Controls row (Speed & Size toggles)
            if showControls && totalParts > 1 {
                controlsRow
            }
        }
        .task(id: playbackKey) {
            await runPlayback(
                content: content,
                staticOnly: staticOnly,
                chunkSize: size.chunkSize,
                interval: speed.interval
            )
        }
        // An animated QR is read over several seconds by a camera held
        // still, so the screen must not dim or lock part way through.
        // Brightness is left alone.
        .keepsScreenAwake(totalParts > 1)
    }
    
    // MARK: - Controls Row
    
    private var controlsRow: some View {
        HStack(spacing: 24) {
            // Speed toggle
            Button(action: {
                speed = speed.next
            }) {
                HStack(spacing: 6) {
                    Image(systemName: "bolt.fill")
                        .font(.caption)
                        .accessibilityHidden(true)
                    Text("SPEED: \(speed.rawValue)")
                        .font(.caption)
                        .fontWeight(.medium)
                }
                .foregroundStyle(.secondary)
            }
            .accessibilityLabel("QR animation speed: \(speed.rawValue)")
            .accessibilityHint("Cycles through fast, medium, and slow animation speeds")

            // Size toggle
            Button(action: {
                size = size.next
            }) {
                HStack(spacing: 6) {
                    Image(systemName: "magnifyingglass")
                        .font(.caption)
                        .accessibilityHidden(true)
                    Text("SIZE: \(size.rawValue)")
                        .font(.caption)
                        .fontWeight(.medium)
                }
                .foregroundStyle(.secondary)
            }
            .accessibilityLabel("QR chunk size: \(size.rawValue)")
            .accessibilityHint("Cycles through small, medium, and large QR code chunk sizes")
        }
        .padding(.top, 4)
    }
    
    // MARK: - Encoder & Rendering

    @MainActor
    private func runPlayback(
        content: String,
        staticOnly: Bool,
        chunkSize: Int,
        interval: Double
    ) async {
        // Static-only and short payloads stay a single standard QR frame and
        // reuse the symbol cache with no background encoding work.
        if staticOnly || content.count <= chunkSize {
            totalParts = 1
            if renderedQR?.source != content {
                renderedQR = Self.cachedSymbol(for: content).map { (content, $0) }
            }
            return
        }

        let disableAnimations = IntegrationTestConfig.shouldDisableAnimations
        let publish: @MainActor (String, QRSymbol?, Int) -> Void = { source, symbol, parts in
            self.totalParts = parts
            if let symbol {
                self.renderedQR = (source, symbol)
            } else {
                self.renderedQR = nil
            }
        }

        // Decode tokens, step the NUT-16 fountain encoder, and build each frame's
        // symbol off the main actor so animated QR playback never stalls UI interaction.
        let worker = Task.detached(priority: .userInitiated) {
            if let token = try? Token.decode(encodedToken: content),
               let urEncoder = try? token.urEncoder(maxFragmentLength: UInt32(chunkSize)),
               !urEncoder.isSingleFragment() {
                let parts = max(1, Int(urEncoder.fragmentCount()))
                let firstPart = (try? urEncoder.nextPart()) ?? content
                let firstSymbol = QRSymbol(encoding: firstPart)
                guard !Task.isCancelled else { return }
                await publish(firstPart, firstSymbol, parts)

                // Keep the initial encoded frame in deterministic UI journeys. Updating
                // it every 100 ms prevents XCTest accessibility snapshots from settling.
                guard !disableAnimations else { return }

                let sleepNanos = UInt64(interval * 1_000_000_000)
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: sleepNanos)
                    guard !Task.isCancelled else { break }
                    guard let part = try? urEncoder.nextPart(),
                          let symbol = QRSymbol(encoding: part) else {
                        continue
                    }
                    guard !Task.isCancelled else { break }
                    await publish(part, symbol, parts)
                }
            } else {
                let symbol = Self.cachedSymbol(for: content)
                guard !Task.isCancelled else { return }
                await publish(content, symbol, 1)
            }
        }

        await withTaskCancellationHandler {
            await worker.value
        } onCancel: {
            worker.cancel()
        }
    }

    private nonisolated static func cachedSymbol(for string: String) -> QRSymbol? {
        guard !string.isEmpty else { return nil }
        let key = string as NSString
        if let cached = symbolCache.object(forKey: key) {
            return cached
        }
        guard let symbol = QRSymbol(encoding: string) else { return nil }
        symbolCache.setObject(symbol, forKey: key)
        return symbol
    }
}

// MARK: - Keep the screen awake

/// Counts the views that need the screen kept on, so one leaving doesn't let
/// the screen sleep while another still shows.
@MainActor
enum ScreenAwake {
    private static var holders = 0

    static func acquire() {
        holders += 1
        UIApplication.shared.isIdleTimerDisabled = true
    }

    static func release() {
        holders = max(0, holders - 1)
        if holders == 0 { UIApplication.shared.isIdleTimerDisabled = false }
    }
}

private struct KeepsScreenAwake: ViewModifier {
    let active: Bool
    @State private var holding = false

    func body(content: Content) -> some View {
        content
            .onAppear { sync(active) }
            .onChange(of: active) { _, newValue in sync(newValue) }
            .onDisappear { sync(false) }
    }

    private func sync(_ wanted: Bool) {
        guard wanted != holding else { return }
        holding = wanted
        if wanted { ScreenAwake.acquire() } else { ScreenAwake.release() }
    }
}

extension View {
    /// Keeps the screen from dimming and locking while `active` is true and
    /// this view is on screen.
    func keepsScreenAwake(_ active: Bool) -> some View {
        modifier(KeepsScreenAwake(active: active))
    }
}

// MARK: - Previews

#Preview("Static QR") {
    ZStack {
        Color.black
            .ignoresSafeArea()
        
        QRCodeView(content: "cashuAeyJwcm9vZnMiOlt7InByb29mIjoiIn1d")
            .frame(width: 250, height: 280)
            .padding()
            .background(Color.white)
            .clipShape(.rect(cornerRadius: 12))
    }
}

#Preview("Animated QR") {
    ZStack {
        Color.black
            .ignoresSafeArea()
        
        // Long content to trigger animation
        QRCodeView(content: String(repeating: "cashuAeyJwcm9vZnMiOlt7InByb29mIjoiIn1d", count: 10))
            .frame(width: 250, height: 300)
            .padding()
            .background(Color.white)
            .clipShape(.rect(cornerRadius: 12))
    }
}
