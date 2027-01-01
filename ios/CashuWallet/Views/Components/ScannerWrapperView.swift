import SwiftUI
import AVFoundation
import Cdk
import os

enum ScannerFrameOutcome: Equatable, Sendable {
    case progress(Double, generation: UInt64)
    case frameError(String, generation: UInt64)
    case completed(String, fromAnimatedUR: Bool, generation: UInt64)

    var generation: UInt64 {
        switch self {
        case .progress(_, let generation),
             .frameError(_, let generation),
             .completed(_, _, let generation):
            return generation
        }
    }
}

/// Decodes QR payloads (including NUT-16 `ur:` animated sequences via CDK's
/// `TokenUrDecoder`). Confined to `ScannerViewModel.metadataQueue` so CDK FFI
/// never runs on the main thread; `@unchecked Sendable` reflects that
/// serial-queue confinement.
final class ScannerFrameProcessor: @unchecked Sendable {
    private var decoder: TokenUrDecoder?
    private var isAcceptingFrames = true
    private var generation: UInt64 = 0

    func reset(generation: UInt64) {
        self.generation = generation
        decoder = nil
        isAcceptingFrames = true
    }

    func disarm() {
        isAcceptingFrames = false
    }

    func process(code: String) -> ScannerFrameOutcome? {
        guard isAcceptingFrames else { return nil }
        let content = code.trimmingCharacters(in: .whitespacesAndNewlines)

        if content.lowercased().hasPrefix("ur:") {
            let activeDecoder: TokenUrDecoder
            if let existing = decoder {
                activeDecoder = existing
            } else {
                let created = TokenUrDecoder()
                decoder = created
                activeDecoder = created
            }

            do {
                try activeDecoder.receive(part: content)
            } catch {
                return .frameError("Couldn't read that animated QR frame.", generation: generation)
            }

            let total = activeDecoder.fragmentCount()
            let progress: Double?
            if total > 0, let resolved = activeDecoder.resolvedFragmentCount() {
                progress = min(Double(resolved) / Double(total), 0.99)
            } else {
                progress = nil
            }

            guard activeDecoder.complete() else {
                return progress.map { .progress($0, generation: generation) }
            }

            do {
                guard let token = try activeDecoder.token() else {
                    return progress.map { .progress($0, generation: generation) }
                }
                let encoded = token.encode()
                isAcceptingFrames = false
                return .completed(encoded, fromAnimatedUR: true, generation: generation)
            } catch {
                return .frameError("That animated QR doesn't contain a Cashu token.", generation: generation)
            }
        } else {
            decoder = nil
            isAcceptingFrames = false
            return .completed(content, fromAnimatedUR: false, generation: generation)
        }
    }
}

@MainActor
final class ScannerViewModel: ObservableObject {
    struct CompletedScan: Equatable, Sendable {
        let id = UUID()
        let content: String
        let fromAnimatedUR: Bool
    }

    @Published var scanProgress: Double = 0
    @Published var isScanning = true
    @Published var errorMessage: String?
    /// Severity of `errorMessage`. `.error` paints the alarm-red toast.
    // Caution, not error: a QR that isn't what we wanted didn't break
    // anything. Genuine failures raise this explicitly.
    @Published var noticeSeverity: ErrorSeverity = .caution
    @Published private(set) var completedScan: CompletedScan?

    /// Dedicated serial background queue for `AVCaptureMetadataOutput` callbacks
    /// and `TokenUrDecoder` FFI decoding so neither runs on Main.
    nonisolated let metadataQueue = DispatchQueue(
        label: "com.cashu.me.qr-scanner-metadata",
        qos: .userInitiated
    )

    /// Confined to `metadataQueue`.
    private nonisolated let processor = ScannerFrameProcessor()
    private var scanGeneration: UInt64 = 0
    private var scheduledTask: Task<Void, Never>?

    func reset() {
        scheduledTask?.cancel()
        scheduledTask = nil
        scanGeneration &+= 1
        let generation = scanGeneration
        scanProgress = 0
        isScanning = true
        errorMessage = nil
        noticeSeverity = .caution
        completedScan = nil
        let processor = self.processor
        metadataQueue.async {
            processor.reset(generation: generation)
        }
    }

    func disarm() {
        scheduledTask?.cancel()
        scheduledTask = nil
        scanGeneration &+= 1
        isScanning = false
        let processor = self.processor
        metadataQueue.async {
            processor.disarm()
        }
    }

    func scheduleReset(after duration: Duration) {
        scheduledTask?.cancel()
        scheduledTask = Task { [weak self] in
            try? await Task.sleep(for: duration)
            guard !Task.isCancelled else { return }
            self?.reset()
        }
    }

    func cancelScheduledTasks() {
        scheduledTask?.cancel()
        scheduledTask = nil
    }

    /// Invoked directly on `metadataQueue` by `AVCaptureMetadataOutput`; runs
    /// `TokenUrDecoder` FFI off Main and dispatches only UI updates to Main.
    nonisolated func handleMetadataCode(_ code: String) {
        guard let outcome = processor.process(code: code) else { return }
        DispatchQueue.main.async { [weak self] in
            MainActor.assumeIsolated {
                self?.apply(outcome)
            }
        }
    }

    private func apply(_ outcome: ScannerFrameOutcome) {
        guard outcome.generation == scanGeneration else { return }
        switch outcome {
        case .progress(let progress, _):
            scanProgress = progress
            errorMessage = nil
        case .frameError(let message, _):
            noticeSeverity = .caution
            errorMessage = message
        case .completed(let content, let fromAnimatedUR, _):
            guard isScanning else { return }
            completedScan = CompletedScan(content: content, fromAnimatedUR: fromAnimatedUR)
        }
    }
}

enum CameraAuthorizationState: Equatable, Sendable {
    case checking
    case requesting
    case authorized
    case denied
    case restricted

    static func from(
        authorizationStatus: AVAuthorizationStatus,
        usesTestCamera: Bool = false
    ) -> CameraAuthorizationState {
        if usesTestCamera {
            return .authorized
        }
        switch authorizationStatus {
        case .authorized:
            return .authorized
        case .notDetermined:
            return .checking
        case .denied:
            return .denied
        case .restricted:
            return .restricted
        @unknown default:
            return .restricted
        }
    }
}

/// The ways to fill the scanner in without a camera.
private struct ScannerQuickFillButtons: View {
    let fills: [ScannerWrapperView.ScannerQuickFill]
    let onValue: (String) -> Void

    var body: some View {
        ForEach(fills) { fill in
            Button {
                HapticFeedback.selection()
                guard let value = fill.resolveValue()?.trimmingCharacters(in: .whitespacesAndNewlines),
                      !value.isEmpty else {
                    return
                }
                onValue(value)
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: fill.systemImage)
                    Text(fill.title)
                }
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.white)
                .padding(.horizontal, 18)
                .padding(.vertical, 11)
                .background(.ultraThinMaterial, in: Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Use this instead of scanning")
        }
    }
}

private struct ScannerCameraStatusView: View {
    let title: String
    let message: String
    var quickFills: [ScannerWrapperView.ScannerQuickFill] = []
    var onQuickFill: (String) -> Void = { _ in }
    var actionTitle: String?
    var showsProgress = false
    var action: (() -> Void)?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            VStack(spacing: 16) {
                Image(systemName: "camera.fill")
                    .font(.system(size: 42))
                    .accessibilityHidden(true)

                Text(title)
                    .font(.title2.weight(.semibold))

                Text(message)
                    .font(.body)
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.white.opacity(0.75))

                if showsProgress {
                    ProgressView()
                        .tint(.white)
                        .accessibilityLabel("Requesting camera access")
                }

                if let actionTitle, let action {
                    Button(action: action) {
                        Text(actionTitle)
                            .font(.body.weight(.semibold))
                            .foregroundStyle(.black)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 16)
                            .background(.white, in: Capsule())
                    }
                    .buttonStyle(PressableButtonStyle())
                    .frame(maxWidth: 320)
                }

                ScannerQuickFillButtons(fills: quickFills, onValue: onQuickFill)
            }
            .foregroundStyle(.white)
            .padding(32)
            .frame(maxWidth: 440)
            .accessibilityElement(children: .contain)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

struct ScannerWrapperView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase

    /// Handles a scanned or quick-filled payload in a single pass. `.accept`
    /// dismisses the scanner; `.reject` shows the message inline and re-arms
    /// (junk QR stays scannable); `.notice` shows a neutral toast and closes
    /// (any side effect, e.g. copying a mint URL, belongs to the handler).
    private let handleIntake: (String) -> ScanIntake

    /// Optional override for the instruction shown under the viewfinder.
    private let promptText: String?

    /// Optional quick-fill chips rendered over the camera (e.g. "Lock to my
    /// key", "Paste key"). Evaluated on appear (and foreground return) using
    /// presence checks only; each chip resolves its payload lazily on tap so
    /// opening the scanner never reads the clipboard.
    private let quickFills: (() -> [ScannerQuickFill])?

    struct ScannerQuickFill: Identifiable {
        let id = UUID()
        let title: String
        let systemImage: String
        let resolveValue: () -> String?

        init(title: String, systemImage: String, value: String) {
            self.title = title
            self.systemImage = systemImage
            self.resolveValue = { value }
        }

        init(title: String, systemImage: String, resolveValue: @escaping () -> String?) {
            self.title = title
            self.systemImage = systemImage
            self.resolveValue = resolveValue
        }
    }

    @StateObject private var scannerModel = ScannerViewModel()
    @State private var resolvedQuickFills: [ScannerQuickFill] = []
    @State private var cameraAuthorizationState: CameraAuthorizationState
    @State private var cameraFailureMessage: String?

    private static var defaultUsesTestCamera: Bool {
        #if DEBUG
        AppRuntime.current.test.isEnabled
        #else
        false
        #endif
    }

    private var usesTestCamera: Bool { Self.defaultUsesTestCamera }

    init(
        onScanned: @escaping (String) -> Void,
        promptText: String? = nil,
        quickFills: (() -> [ScannerQuickFill])? = nil
    ) {
        self.handleIntake = { content in
            onScanned(content)
            return .accept
        }
        self.promptText = promptText
        self.quickFills = quickFills
        _cameraAuthorizationState = State(
            initialValue: CameraAuthorizationState.from(
                authorizationStatus: AVCaptureDevice.authorizationStatus(for: .video),
                usesTestCamera: Self.defaultUsesTestCamera
            )
        )
    }

    init(
        onIntake: @escaping (String) -> ScanIntake,
        promptText: String? = nil,
        quickFills: (() -> [ScannerQuickFill])? = nil
    ) {
        self.handleIntake = onIntake
        self.promptText = promptText
        self.quickFills = quickFills
        _cameraAuthorizationState = State(
            initialValue: CameraAuthorizationState.from(
                authorizationStatus: AVCaptureDevice.authorizationStatus(for: .video),
                usesTestCamera: Self.defaultUsesTestCamera
            )
        )
    }

    var body: some View {
        NavigationStack {
            ZStack {
                Color.black.ignoresSafeArea()

                switch cameraAuthorizationState {
                case .checking, .requesting:
                    ScannerCameraStatusView(
                        title: "Camera Access",
                        message: "Waiting for permission to use the camera.",
                        showsProgress: true
                    )
                case .authorized:
                    if let cameraFailureMessage {
                        ScannerCameraStatusView(
                            title: "Camera Unavailable",
                            message: cameraFailureMessage,
                            quickFills: resolvedQuickFills,
                            onQuickFill: processCompleteContent,
                            actionTitle: "Try Again",
                            action: retryCamera
                        )
                    } else if usesTestCamera {
                        // Keep native scanner controls and routing; substitute
                        // only hardware capture in simulator UI journeys.
                        Text("Camera Ready").foregroundStyle(.white)
                    } else {
                        LegacyQRScannerView(
                            metadataQueue: scannerModel.metadataQueue,
                            onResult: { [scannerModel] code in
                                scannerModel.handleMetadataCode(code)
                            },
                            onFailure: { error in
                                cameraFailureMessage = error
                            },
                            onAppear: {
                                // A visible scanner must be an armed scanner.
                                // The camera surface can (re)appear without a
                                // fresh model — a cancelled interactive sheet
                                // dismissal, a stacked cover closing, or SwiftUI
                                // reusing retained sheet state — and without this
                                // reset the preview looks live while `isScanning`
                                // stays false and every scan is silently dropped.
                                scannerModel.reset()
                            }
                        )
                        .ignoresSafeArea()
                    }
                case .denied:
                    ScannerCameraStatusView(
                        title: "Camera Access Needed",
                        message: "Camera access is turned off. Enable it in Settings to scan QR codes.",
                        quickFills: resolvedQuickFills,
                        onQuickFill: processCompleteContent,
                        actionTitle: "Open Settings",
                        action: openCameraSettings
                    )
                case .restricted:
                    ScannerCameraStatusView(
                        title: "Camera Unavailable",
                        message: "Camera access is restricted on this device. Check Screen Time or device-management settings.",
                        quickFills: resolvedQuickFills,
                        onQuickFill: processCompleteContent
                    )
                }

                // Overlay
                if cameraAuthorizationState == .authorized && cameraFailureMessage == nil {
                    VStack {
                        Spacer()

                        if scannerModel.scanProgress > 0 && scannerModel.scanProgress < 1.0 {
                            // Progress UI for animated QR
                            VStack(spacing: 8) {
                                Text("Scanning Animated QR…")
                                    .font(.headline)
                                    .foregroundStyle(.white)

                                ProgressView(value: scannerModel.scanProgress, total: 1.0)
                                    .progressViewStyle(LinearProgressViewStyle(tint: .accentColor))
                                    .frame(height: 8)
                                    .padding(.horizontal)

                                Text("\(Int(scannerModel.scanProgress * 100))%")
                                    .font(.caption)
                                    .monospacedDigit()
                                    .foregroundStyle(.white.opacity(0.8))
                            }
                            .padding()
                            .background(Color.black.opacity(0.8))
                            .clipShape(.rect(cornerRadius: 16))
                            .padding(.bottom, 50)
                            .padding(.horizontal, 40)
                        } else {
                            VStack(spacing: 12) {
                                ScannerQuickFillButtons(fills: resolvedQuickFills, onValue: processCompleteContent)

                                Text(promptText ?? "Scan Cashu Token, Payment Request, or Bitcoin Address")
                                    .foregroundStyle(.white)
                                    .font(.caption)
                                    .padding()
                                    .background(Color.black.opacity(0.6))
                                    .clipShape(.rect(cornerRadius: 20))
                            }
                            .padding(.horizontal, 24)
                            .padding(.bottom, 50)
                        }
                    }
                }
                
                if let error = scannerModel.errorMessage {
                    VStack {
                        Spacer()
                        // Floats over the camera preview, so it is the floating
                        // channel's own component. This screen used to hand-roll
                        // the banner's exact body — material, glyph, combined
                        // accessibility element — which is how it drifted to a
                        // solid red slab in the first place. Position it; don't
                        // restyle it.
                        ErrorBannerView(
                            message: error,
                            severity: scannerModel.noticeSeverity
                        )
                        .padding(.horizontal)
                        .padding(.bottom, 100)
                    }
                }
            }
            // The scanner canvas is always dark, independent of the app's
            // appearance. Resolve materials and semantic foregrounds against
            // that surface so light mode cannot produce dark-on-dark labels.
            .environment(\.colorScheme, .dark)
            .navigationTitle("Scan QR Code")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarColorScheme(.dark, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    SheetCloseButton()
                        .foregroundStyle(.white)
                }
            }
            .onAppear {
                resolvedQuickFills = quickFills?() ?? []
                refreshCameraAuthorization()
            }
            .onDisappear {
                scannerModel.cancelScheduledTasks()
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active {
                    resolvedQuickFills = quickFills?() ?? []
                    refreshCameraAuthorization()
                }
            }
            .onChange(of: scannerModel.completedScan) { _, completed in
                guard let completed else { return }
                if completed.fromAnimatedUR {
                    let generator = UIImpactFeedbackGenerator(style: .medium)
                    generator.impactOccurred()
                }
                processCompleteContent(completed.content)
            }
        }
        // The camera keeps reading while the scanner closes. A code that lands
        // then (the last frames of an animated QR) is dropped, so nothing
        // opens after the user has put the scanner away; a swipe let go of
        // arms it again, as a scanner that reappears always is.
        .onSheetClosingChange { closing in
            if closing { scannerModel.disarm() } else { scannerModel.reset() }
        }
    }

    private func refreshCameraAuthorization() {
        let nextState = CameraAuthorizationState.from(
            authorizationStatus: AVCaptureDevice.authorizationStatus(for: .video),
            usesTestCamera: usesTestCamera
        )
        if nextState == .checking {
            requestCameraAuthorization()
        } else {
            cameraAuthorizationState = nextState
        }
    }

    private func requestCameraAuthorization() {
        guard cameraAuthorizationState != .requesting else { return }
        cameraAuthorizationState = .requesting
        Task { @MainActor in
            let granted = await AVCaptureDevice.requestAccess(for: .video)
            cameraAuthorizationState = granted ? .authorized : .denied
        }
    }

    private func openCameraSettings() {
        guard let settingsURL = URL(string: UIApplication.openSettingsURLString) else { return }
        openURL(settingsURL)
    }

    private func retryCamera() {
        cameraFailureMessage = nil
        refreshCameraAuthorization()
    }

    private func processCompleteContent(_ content: String) {
        guard scannerModel.isScanning else { return }
        scannerModel.disarm()

        switch handleIntake(content) {
        case .accept:
            let generator = UINotificationFeedbackGenerator()
            generator.notificationOccurred(.success)
            dismiss()
        case .reject(let message):
            scannerModel.errorMessage = message
            HapticFeedback.notification(.error)
            scannerModel.scheduleReset(after: .seconds(2))
        case .notice(let message):
            // A copy, confirmed the way every copy is: the app's toast, which
            // stays up above the scanner as it closes. The copy itself gave
            // the haptic.
            ConfirmationToast.show(message)
            dismiss()
        }
    }
}

struct LegacyQRScannerView: UIViewControllerRepresentable {
    var metadataQueue: DispatchQueue
    var onResult: @Sendable (String) -> Void
    var onFailure: @MainActor (String) -> Void
    /// Fires every time the camera surface (re)appears — including the cases
    /// SwiftUI can't see: cancelled interactive dismissals and stacked covers
    /// closing. Callers use it to re-arm scan intake.
    var onAppear: @MainActor () -> Void

    func makeUIViewController(context: Context) -> QRScannerViewController {
        let controller = QRScannerViewController(metadataQueue: metadataQueue)
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ uiViewController: QRScannerViewController, context: Context) {
        context.coordinator.update(
            onResult: onResult,
            onFailure: onFailure,
            onAppear: onAppear
        )
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(onResult: onResult, onFailure: onFailure, onAppear: onAppear)
    }

    private struct MetadataHandlerBox: Sendable {
        var handler: @Sendable (String) -> Void
    }

    final class Coordinator: NSObject, QRScannerViewControllerDelegate, @unchecked Sendable {
        private let onResultLock: OSAllocatedUnfairLock<MetadataHandlerBox>
        @MainActor private var onFailure: (String) -> Void
        @MainActor private var onAppear: () -> Void

        @MainActor
        init(
            onResult: @escaping @Sendable (String) -> Void,
            onFailure: @escaping @MainActor (String) -> Void,
            onAppear: @escaping @MainActor () -> Void
        ) {
            self.onResultLock = OSAllocatedUnfairLock(initialState: MetadataHandlerBox(handler: onResult))
            self.onFailure = onFailure
            self.onAppear = onAppear
        }

        @MainActor
        func update(
            onResult: @escaping @Sendable (String) -> Void,
            onFailure: @escaping @MainActor (String) -> Void,
            onAppear: @escaping @MainActor () -> Void
        ) {
            onResultLock.withLock { $0.handler = onResult }
            self.onFailure = onFailure
            self.onAppear = onAppear
        }

        nonisolated func didFound(code: String) {
            let handler = onResultLock.withLock { $0.handler }
            handler(code)
        }

        @MainActor func didFail(error: String) {
            onFailure(error)
        }

        @MainActor func scannerDidAppear() {
            onAppear()
        }
    }
}

protocol QRScannerViewControllerDelegate: AnyObject, Sendable {
    nonisolated func didFound(code: String)
    @MainActor func didFail(error: String)
    @MainActor func scannerDidAppear()
}

private struct WeakScannerDelegateBox: @unchecked Sendable {
    weak var value: (any QRScannerViewControllerDelegate)?
}

private struct FrameBoundsHandlerBox: Sendable {
    var handler: (@MainActor @Sendable (CGRect?) -> Void)?
}

/// Owns `AVCaptureSession` configuration and start/stop lifecycle off the main
/// thread. All capture-session mutations execute serially on `sessionQueue`,
/// while `AVCaptureMetadataOutput` delivers callbacks on `metadataQueue`.
private final class CaptureSessionController: NSObject, AVCaptureMetadataOutputObjectsDelegate, @unchecked Sendable {
    let captureSession = AVCaptureSession()
    private let sessionQueue = DispatchQueue(label: "com.cashu.me.qr-scanner-session", qos: .userInitiated)
    private let metadataQueue: DispatchQueue
    private let desiredRunning = OSAllocatedUnfairLock(initialState: false)
    private let onFrameBoundsLock = OSAllocatedUnfairLock(initialState: FrameBoundsHandlerBox(handler: nil))
    private let onMetadata: @Sendable (String) -> Void

    // Accessed exclusively on `sessionQueue`.
    private var isConfigured = false

    // Accessed exclusively on `metadataQueue`.
    private var hasVisibleFrame = false

    init(
        metadataQueue: DispatchQueue,
        onMetadata: @escaping @Sendable (String) -> Void
    ) {
        self.metadataQueue = metadataQueue
        self.onMetadata = onMetadata
        super.init()
    }

    func configure(
        onConfigured: @escaping @MainActor @Sendable () -> Void,
        onFrameBounds: @escaping @MainActor @Sendable (CGRect?) -> Void,
        onFailure: @escaping @MainActor @Sendable (String) -> Void
    ) {
        onFrameBoundsLock.withLock { $0.handler = onFrameBounds }

        sessionQueue.async { [weak self] in
            guard let self, !isConfigured else { return }

            captureSession.beginConfiguration()
            let failureMessage = configureInputsAndOutputs()
            captureSession.commitConfiguration()

            if let failureMessage {
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        onFailure(failureMessage)
                    }
                }
                return
            }

            isConfigured = true
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    onConfigured()
                }
            }
        }
    }

    func setRunning(_ shouldRun: Bool) {
        desiredRunning.withLock { $0 = shouldRun }
        if shouldRun {
            sessionQueue.async { [weak self] in
                guard let self,
                      isConfigured,
                      desiredRunning.withLock({ $0 }),
                      !captureSession.isRunning else { return }
                captureSession.startRunning()
            }
        } else {
            sessionQueue.async { [self] in
                guard isConfigured,
                      !desiredRunning.withLock({ $0 }),
                      captureSession.isRunning else { return }
                captureSession.stopRunning()
            }
        }
    }

    /// Runs exclusively on `sessionQueue` inside `beginConfiguration()` / `commitConfiguration()`.
    private func configureInputsAndOutputs() -> String? {
        guard let videoCaptureDevice = AVCaptureDevice.default(for: .video) else {
            return "Your device doesn't support video capture."
        }

        let videoInput: AVCaptureDeviceInput
        do {
            videoInput = try AVCaptureDeviceInput(device: videoCaptureDevice)
        } catch {
            return error.localizedDescription
        }

        guard captureSession.canAddInput(videoInput) else {
            return "Could not add video input."
        }
        captureSession.addInput(videoInput)

        let metadataOutput = AVCaptureMetadataOutput()
        guard captureSession.canAddOutput(metadataOutput) else {
            return "Could not add metadata output."
        }
        captureSession.addOutput(metadataOutput)
        metadataOutput.setMetadataObjectsDelegate(self, queue: metadataQueue)

        guard metadataOutput.availableMetadataObjectTypes.contains(.qr) else {
            return "Your device doesn't support QR code scanning."
        }
        metadataOutput.metadataObjectTypes = [.qr]
        return nil
    }

    func metadataOutput(
        _ output: AVCaptureMetadataOutput,
        didOutput metadataObjects: [AVMetadataObject],
        from connection: AVCaptureConnection
    ) {
        if let readableObject = metadataObjects.first as? AVMetadataMachineReadableCodeObject,
           let stringValue = readableObject.stringValue {
            hasVisibleFrame = true
            let normalizedBounds = readableObject.bounds
            if let onFrameBounds = onFrameBoundsLock.withLock({ $0.handler }) {
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        onFrameBounds(normalizedBounds)
                    }
                }
            }
            onMetadata(stringValue)
        } else if hasVisibleFrame {
            hasVisibleFrame = false
            if let onFrameBounds = onFrameBoundsLock.withLock({ $0.handler }) {
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        onFrameBounds(nil)
                    }
                }
            }
        }
    }
}

class QRScannerViewController: UIViewController {
    weak var delegate: (any QRScannerViewControllerDelegate)? {
        didSet {
            let current = delegate
            metadataDelegate.withLock { $0.value = current }
        }
    }
    var previewLayer: AVCaptureVideoPreviewLayer!
    var qrCodeFrameView: UIView?

    private let metadataDelegate: OSAllocatedUnfairLock<WeakScannerDelegateBox>
    private nonisolated let sessionController: CaptureSessionController

    init(metadataQueue: DispatchQueue) {
        let delegateBox = OSAllocatedUnfairLock(initialState: WeakScannerDelegateBox())
        self.metadataDelegate = delegateBox
        self.sessionController = CaptureSessionController(
            metadataQueue: metadataQueue,
            onMetadata: { code in
                delegateBox.withLock { $0.value }?.didFound(code: code)
            }
        )
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        sessionController.setRunning(false)
    }

    override func viewDidLoad() {
        super.viewDidLoad()

        view.backgroundColor = UIColor.black

        // Attach the preview layer on Main immediately; session input/output
        // configuration runs asynchronously on `sessionQueue`.
        previewLayer = AVCaptureVideoPreviewLayer(session: sessionController.captureSession)
        previewLayer.frame = view.layer.bounds
        previewLayer.videoGravity = .resizeAspectFill
        view.layer.addSublayer(previewLayer)

        // Initialize QR Code Frame View
        let frameView = UIView()
        frameView.layer.borderColor = UIColor.tintColor.cgColor
        frameView.layer.borderWidth = 2
        view.addSubview(frameView)
        view.bringSubviewToFront(frameView)
        qrCodeFrameView = frameView

        sessionController.configure(
            onConfigured: { [weak self] in
                self?.updatePreviewOrientation()
            },
            onFrameBounds: { [weak self] normalizedBounds in
                self?.updateQRCodeFrame(normalizedBounds: normalizedBounds)
            },
            onFailure: { [weak self] error in
                self?.delegate?.didFail(error: error)
            }
        )
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        if let previewLayer = previewLayer {
            previewLayer.frame = view.layer.bounds
        }
        updatePreviewOrientation()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)

        // Re-arm intake on every (re)appearance: a consumed scan sets
        // `isScanning = false`, and appearances that don't rebuild the view
        // (cancelled interactive dismissal, a stacked cover closing, a reused
        // sheet) would otherwise leave a live camera that silently drops scans.
        delegate?.scannerDidAppear()

        // A cancelled interactive sheet dismissal fires viewWillDisappear (which
        // stops the session) and then viewWillAppear without reloading the view,
        // so the session must be restarted here or the preview stays frozen.
        sessionController.setRunning(true)
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)

        sessionController.setRunning(false)
    }

    private func updatePreviewOrientation() {
        if let connection = previewLayer?.connection, connection.isVideoRotationAngleSupported(90) {
            connection.videoRotationAngle = 90
        }
    }

    private func updateQRCodeFrame(normalizedBounds: CGRect?) {
        guard let normalizedBounds else {
            qrCodeFrameView?.frame = .zero
            return
        }
        if let converted = previewLayer?.layerRectConverted(fromMetadataOutputRect: normalizedBounds) {
            qrCodeFrameView?.frame = converted
        }
    }

    override var prefersStatusBarHidden: Bool {
        return true
    }

    override var supportedInterfaceOrientations: UIInterfaceOrientationMask {
        return .portrait
    }
}
