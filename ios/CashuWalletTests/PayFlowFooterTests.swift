import SwiftUI
import XCTest
@testable import CashuWallet

/// Pinned buttons stand on the canvas, so nothing that scrolls behind them can
/// be read through them, and a page without buttons is left uncovered.
@MainActor
final class PayFlowFooterTests: XCTestCase {
    private let footerHeight: CGFloat = 120

    func testNothingShowsThroughTheFooter() async throws {
        let page = PayFlowScaffold {
            Color.red.frame(height: 3_000)
        } footer: {
            Color.clear.frame(height: footerHeight)
        }
        for scheme in [ColorScheme.light, .dark] {
            let shot = try await render(page, in: scheme)
            let footerTop = shot.height - shot.bottomInset - footerHeight
            XCTAssertTrue(shot.isRed(at: footerTop - 60), "The content runs up to the footer (\(scheme))")
            XCTAssertFalse(shot.isRed(at: footerTop + footerHeight / 2), "Content shows through the footer (\(scheme))")
            XCTAssertFalse(shot.isRed(at: shot.height - 4), "Content shows under the footer (\(scheme))")
        }
    }

    func testAPageWithoutButtonsIsNotCovered() async throws {
        let shot = try await render(
            PayFlowScaffold {
                Color.red.frame(height: 300)
            } footer: {
                EmptyView()
            },
            in: .dark
        )
        XCTAssertTrue(shot.isRed(at: shot.height * PayFlowAnchor.screenFraction + 150), "The page is covered")
    }

    // MARK: - Rendering

    /// What the screen shows down its middle.
    private struct Shot {
        let image: CGImage
        let height: CGFloat
        let bottomInset: CGFloat

        func isRed(at y: CGFloat) -> Bool {
            let scale = CGFloat(image.height) / height
            var pixel = [UInt8](repeating: 0, count: 4)
            guard let one = image.cropping(to: CGRect(x: CGFloat(image.width) / 2, y: (y * scale).rounded(), width: 1, height: 1)),
                  let context = CGContext(
                      data: &pixel, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                      space: CGColorSpaceCreateDeviceRGB(),
                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
                  ) else { return false }
            context.draw(one, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            return pixel[0] > 150 && pixel[1] < 110 && pixel[2] < 110
        }
    }

    private func render<Page: View>(_ page: Page, in scheme: ColorScheme) async throws -> Shot {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.first as? UIWindowScene)
        let previous = scene.windows.first(where: \.isKeyWindow)
        let window = UIWindow(windowScene: scene)
        window.overrideUserInterfaceStyle = scheme == .dark ? .dark : .light
        window.rootViewController = UIHostingController(rootView: page)
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
            previous?.makeKeyAndVisible()
        }
        try await Task.sleep(for: .milliseconds(400))
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let attachment = XCTAttachment(image: image)
        attachment.name = "Pay flow footer - \(scheme)"
        attachment.lifetime = .keepAlways
        add(attachment)
        return Shot(
            image: try XCTUnwrap(image.cgImage),
            height: window.bounds.height,
            bottomInset: window.safeAreaInsets.bottom
        )
    }
}
