import Foundation

/// What the wallet knows about a watched quote. Facts only: the screen decides
/// what to show for them.
struct WatchedMintQuote: Equatable {
    let quote: MintQuoteInfo
    var retryStatus = MintQuoteRetryStatus()
    /// A payment has arrived and its ecash is being issued right now.
    var isIssuing = false
    /// The latest block explorer sighting of an on-chain deposit.
    var deposit: OnchainPaymentObservation?

    /// A payment has arrived. Its ecash may still have to be issued.
    var isPaid: Bool { quote.mintableAmount > 0 || quote.hasSettledPayment }
}

/// Follows the quotes that are on screen: has this one been paid, and has it
/// been minted? Every screen gets the same policy.
///
/// A quote is checked at once, again whenever its mint reports a change, and on
/// a timer all the while, because a subscription can go quiet without failing.
/// Checking a quote, and issuing what has been paid, is the wallet's work: it
/// finishes even when the watch ends with its screen.
@MainActor
final class FocusedMintQuoteMonitor {
    /// One quote and everyone who watches it.
    private final class Focus {
        var latest: WatchedMintQuote?
        var observers: [UUID: (WatchedMintQuote) -> Void] = [:]
        var isSettled: Bool { latest.map { MintQuoteSchedulePolicy.isSettled($0.quote) } ?? false }
    }

    private let now: () -> Date
    private var focused: [String: Focus] = [:]

    init(now: @escaping () -> Date = Date.init) {
        self.now = now
    }

    var isActive: Bool { !focused.isEmpty }

    /// The quotes a sweep can leave alone, because their screen is checking them.
    var watchedQuoteIDs: Set<String> { Set(focused.keys) }

    /// Every result of checking a quote comes through here in the order the
    /// checks ran, whoever asked for one, so all watchers of the quote see it.
    func publish(_ quote: MintQuoteInfo, retryStatus: MintQuoteRetryStatus, isIssuing: Bool) {
        update(quote.id) {
            WatchedMintQuote(quote: quote, retryStatus: retryStatus, isIssuing: isIssuing, deposit: $0?.deposit)
        }
    }

    func publishDeposit(_ deposit: OnchainPaymentObservation, for quote: MintQuoteInfo) {
        update(quote.id) {
            var watched = $0 ?? WatchedMintQuote(quote: quote)
            watched.deposit = deposit
            return watched
        }
    }

    /// `monitor` for as long as someone reads the stream, which carries what is
    /// known about the quote. It finishes when nothing more can happen to it.
    func watch(
        quoteID: String,
        changes: [AsyncStream<Void>],
        refresh: @escaping @MainActor (String) async -> MintQuoteInfo?,
        sleep: @escaping @MainActor (Duration) async throws -> Void = { try await Task.sleep(for: $0) }
    ) -> AsyncStream<WatchedMintQuote> {
        AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
            let task = Task {
                await self.monitor(
                    quoteID: quoteID,
                    refresh: refresh,
                    sleep: sleep,
                    changes: changes,
                    onUpdate: { continuation.yield($0) }
                )
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// Checks the quote until nothing more can happen to it. `refresh` issues
    /// whatever has been paid and returns the quote as its mint just reported
    /// it, or nil when the mint gave no answer; it applies the persisted failure
    /// backoff, so asking early costs nothing. The `changes` only say that
    /// asking is worth it; any of them may finish or never say anything.
    func monitor(
        quoteID: String,
        refresh: @MainActor (String) async -> MintQuoteInfo?,
        sleep: @escaping @MainActor (Duration) async throws -> Void = { try await Task.sleep(for: $0) },
        changes: [AsyncStream<Void>] = [],
        onUpdate: @escaping (WatchedMintQuote) -> Void = { _ in }
    ) async {
        guard !Task.isCancelled else { return }
        // Newest one only: whatever arrives during a check leads to one more.
        let (wakeUps, wake) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))

        let focus = focused[quoteID] ?? Focus()
        focused[quoteID] = focus
        let session = UUID()
        focus.observers[session] = { watched in
            onUpdate(watched)
            // Another watcher or a sweep may be the one that finishes it.
            if MintQuoteSchedulePolicy.isSettled(watched.quote) { wake.yield() }
        }
        let signals = changes.map { changes in
            Task { for await _ in changes { wake.yield() } }
        }
        defer {
            signals.forEach { $0.cancel() }
            focus.observers[session] = nil
            if focus.observers.isEmpty { focused[quoteID] = nil }
        }
        if let latest = focus.latest { onUpdate(latest) }

        var wakeUp = wakeUps.makeAsyncIterator()
        var interval: Duration?
        while !focus.isSettled {
            let askedAt = now()
            let checked = await refresh(quoteID)
            if let checked, MintQuoteSchedulePolicy.isComplete(checked, now: askedAt) { return }

            let wait = Self.pollInterval(for: focus.latest?.quote ?? checked, after: interval)
            interval = wait
            let timer = Task {
                do {
                    try await sleep(wait)
                    wake.yield()
                } catch {
                    // Cut short by an earlier wake-up, or over for good.
                    if !Task.isCancelled { wake.finish() }
                }
            }
            defer { timer.cancel() }
            guard await wakeUp.next() != nil else { return }
        }
    }

    private static let firstInterval = Duration.seconds(5)
    private static let longestInterval = Duration.seconds(15)
    private static let onchainInterval = Duration.seconds(30)

    /// How long to wait for a signal before asking again. A Lightning payment
    /// lands in seconds or not for a while, so the wait grows by a second each
    /// time; a block takes minutes. While a payment waits to be issued, the wait
    /// stays short enough to retry as soon as that is due.
    static func pollInterval(for quote: MintQuoteInfo?, after previous: Duration?) -> Duration {
        if let quote, quote.mintableAmount > 0 { return firstInterval }
        if quote?.paymentMethod == .onchain { return onchainInterval }
        guard let previous else { return firstInterval }
        return min(previous + .seconds(1), longestInterval)
    }

    private func update(_ quoteID: String, _ change: (WatchedMintQuote?) -> WatchedMintQuote) {
        guard let focus = focused[quoteID] else { return }
        let updated = change(focus.latest)
        guard updated != focus.latest else { return }
        focus.latest = updated
        for observer in focus.observers.values { observer(updated) }
    }
}
