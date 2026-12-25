import SwiftUI

struct QRPayload: Identifiable {
    let id = UUID()
    let title: String
    let content: String
    /// The toast after Copy names what was copied ("Copied key"), since the
    /// sheet's title ("Your Key", "Receive Locked Ecash") doesn't read as one.
    let copiedMessage: String
}

// MARK: - QR Code Detail Sheet

struct QRCodeDetailSheet: View {
    let title: String
    let content: String
    /// Names what was copied ("Copied connection code"). The title can't stand
    /// in for it: "Copied wallet connect" or "Copied your key" read wrong.
    let copiedMessage: String
    /// The content can spend or sign (a Wallet Connect code), so a copy stays
    /// on this phone and expires, as seed phrases and private keys do.
    var secret = false
    @State private var contentHeight: CGFloat = 0

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                Text(title)
                    .font(.title2.weight(.semibold))
                    .multilineTextAlignment(.center)

                QRCodeView(content: content, showControls: false, staticOnly: true)
                    .padding()
                    .frame(width: 280, height: 280)
                    .background(Color.white)
                    .clipShape(.rect(cornerRadius: 16))
                    // Every shareable QR answers a long press with Copy and
                    // Share, as the payment QRs do (`PaymentCodeCard`).
                    .contextMenu {
                        Button(action: copyToClipboard) {
                            Label("Copy", systemImage: "doc.on.doc")
                        }
                        ShareLink(item: content) {
                            Label("Share", systemImage: "square.and.arrow.up")
                        }
                    }
                    .padding(.top, 24)

                // The fixed 8…6 cut every opaque string uses; Copy and
                // Share carry the whole value.
                Text(PaymentRequestDecoder.middleTruncated(content))
                    .cashuText(.monoDisplay)
                    // Two codes can share their first 8 and last 6 characters
                    // (a Wallet Connect code before and after a reset), so
                    // automation tells them apart by a short fingerprint. The
                    // value itself stays off the screen and out of the tree.
                    .accessibilityIdentifier("qr-sheet-content-" + contentFingerprint)
                    .padding(.top, 16)

                HStack(spacing: 12) {
                    Button(action: copyToClipboard) {
                        Text("Copy")
                    }
                    .flatSheetSecondaryButton()

                    ShareLink(item: content) {
                        Text("Share")
                    }
                    .glassButton()
                }
                .padding(.top, 24)
            }
            .padding(.horizontal, 24)
            .padding(.top, 20)
            .padding(.bottom, 16)
            .contentFitMeasured { contentHeight = $0 }
        }
        .scrollBounceBehavior(.basedOnSize)
        .contentFitDetent(contentHeight, estimate: 480, navigationBar: false)
        .compactBottomSheetSurface()
        .presentationDragIndicator(.visible)
    }

    private var contentFingerprint: String {
        String(Data(content.utf8).sha256().hexEncodedString.prefix(12))
    }

    private func copyToClipboard() {
        if secret {
            Clipboard.copySecret(content, confirmation: copiedMessage)
        } else {
            Clipboard.copy(content, confirmation: copiedMessage)
        }
    }
}
