import CoreGraphics
import XCTest
@testable import CashuWallet

/// Verifies the iOS optimizations added to PR #510:
/// - `PayFlowBottomScrollFade.fadeBand` (isolated scroll-fade calculation for pre-iOS 26)
/// - `ReceiveTokenDetailView.awaitFeePreview` (retry hold + cancellation on dismiss)
final class UiCleanupOptimizationsTests: XCTestCase {
    func testPayFlowBottomScrollFadeBandClampsBetweenZeroAndFadeBand() {
        let band = ScrollFadeMetrics.band

        // Content fits without scrolling: no fade.
        XCTAssertEqual(
            PayFlowBottomScrollFade.fadeBand(
                contentOffsetY: 0,
                containerHeight: 600,
                contentHeight: 500,
                bottomInset: 0
            ),
            0
        )

        // Plenty of content below the viewport: full fade band.
        XCTAssertEqual(
            PayFlowBottomScrollFade.fadeBand(
                contentOffsetY: 0,
                containerHeight: 600,
                contentHeight: 900,
                bottomInset: 0
            ),
            band
        )

        // Within the last 24 pt of scroll: shrinks smoothly with remaining distance.
        XCTAssertEqual(
            PayFlowBottomScrollFade.fadeBand(
                contentOffsetY: 290,
                containerHeight: 600,
                contentHeight: 900,
                bottomInset: 0
            ),
            10
        )

        // At exact bottom and overscrolled past bottom: zero.
        XCTAssertEqual(
            PayFlowBottomScrollFade.fadeBand(
                contentOffsetY: 300,
                containerHeight: 600,
                contentHeight: 900,
                bottomInset: 0
            ),
            0
        )
        XCTAssertEqual(
            PayFlowBottomScrollFade.fadeBand(
                contentOffsetY: 340,
                containerHeight: 600,
                contentHeight: 900,
                bottomInset: 0
            ),
            0
        )

        // Bottom content inset is included in contentBottom.
        XCTAssertEqual(
            PayFlowBottomScrollFade.fadeBand(
                contentOffsetY: 300,
                containerHeight: 600,
                contentHeight: 900,
                bottomInset: 12
            ),
            12
        )
    }

    func testReceiveFeePreviewFirstLoadDoesNotWaitForRetryHold() async {
        let start = ContinuousClock.now
        let success = await ReceiveTokenDetailView.awaitFeePreview(
            isRetry: false,
            retryHold: .seconds(5),
            fetch: { 42 }
        )
        let elapsed = start.duration(to: .now)

        XCTAssertLessThan(elapsed, .milliseconds(500))
        if case .success(let value)? = success {
            XCTAssertEqual(value, 42)
        } else {
            XCTFail("Expected .success(42), got \(String(describing: success))")
        }

        let failureStart = ContinuousClock.now
        let failure = await ReceiveTokenDetailView.awaitFeePreview(
            isRetry: false,
            retryHold: .seconds(5),
            fetch: { () throws -> Int in throw URLError(.notConnectedToInternet) }
        )
        XCTAssertLessThan(failureStart.duration(to: .now), .milliseconds(500))
        if case .failure(let error)? = failure {
            XCTAssertEqual((error as? URLError)?.code, .notConnectedToInternet)
        } else {
            XCTFail("Expected .failure, got \(String(describing: failure))")
        }
    }

    func testReceiveFeePreviewRetryHoldsInstantOutcomeForMinimumDuration() async {
        let hold: Duration = .milliseconds(150)

        let failStart = ContinuousClock.now
        let failure = await ReceiveTokenDetailView.awaitFeePreview(
            isRetry: true,
            retryHold: hold,
            fetch: { () throws -> Int in throw URLError(.notConnectedToInternet) }
        )
        XCTAssertGreaterThanOrEqual(failStart.duration(to: .now), .milliseconds(130))
        if case .failure? = failure {
            // expected
        } else {
            XCTFail("Expected .failure, got \(String(describing: failure))")
        }

        let successStart = ContinuousClock.now
        let success = await ReceiveTokenDetailView.awaitFeePreview(
            isRetry: true,
            retryHold: hold,
            fetch: { 7 }
        )
        XCTAssertGreaterThanOrEqual(successStart.duration(to: .now), .milliseconds(130))
        if case .success(let value)? = success {
            XCTAssertEqual(value, 7)
        } else {
            XCTFail("Expected .success(7), got \(String(describing: success))")
        }
    }

    func testReceiveFeePreviewRetryReturnsNilImmediatelyWhenCancelledDuringHold() async {
        let start = ContinuousClock.now
        let task = Task<Result<Int, Error>?, Never> {
            await ReceiveTokenDetailView.awaitFeePreview(
                isRetry: true,
                retryHold: .seconds(5),
                fetch: { () throws -> Int in throw URLError(.notConnectedToInternet) }
            )
        }

        try? await Task.sleep(for: .milliseconds(40))
        task.cancel()
        let result = await task.value

        XCTAssertNil(result, "Cancelled retry must return nil so dismissed sheets don't announce stale errors")
        XCTAssertLessThan(start.duration(to: .now), .seconds(1), "Cancellation must wake the retry hold immediately")
    }

    func testReceiveFeePreviewRetryReturnsNilWhenCancelledDuringFetch() async {
        let start = ContinuousClock.now
        let task = Task<Result<Int, Error>?, Never> {
            await ReceiveTokenDetailView.awaitFeePreview(
                isRetry: true,
                retryHold: .seconds(5),
                fetch: {
                    try await Task.sleep(for: .seconds(5))
                    return 1
                }
            )
        }

        try? await Task.sleep(for: .milliseconds(40))
        task.cancel()
        let result = await task.value

        XCTAssertNil(result)
        XCTAssertLessThan(start.duration(to: .now), .seconds(1))
    }
}
