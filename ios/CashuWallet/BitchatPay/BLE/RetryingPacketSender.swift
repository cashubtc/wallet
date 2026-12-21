import Foundation

/// Schedules delayed retries for small idempotent control messages (e.g. `CASHU_PAYMENT_RECEIPT`,
/// `CASHU_PAYMENT_CANCEL`) after the initial synchronous transmission.
final class RetryingPacketSender: @unchecked Sendable {
    private let retryCount: Int
    private let retryDelayMs: Int64
    private let lock = NSLock()
    private var tasks: [String: (id: UUID, task: Task<Void, Never>)] = [:]

    init(retryCount: Int = 2, retryDelayMs: Int64 = 350) {
        self.retryCount = retryCount
        self.retryDelayMs = retryDelayMs
    }

    func scheduleRetries(key: String, sendRetry: @escaping @Sendable () -> Void) {
        let existing = lock.withLock { tasks.removeValue(forKey: key) }
        existing?.task.cancel()
        guard retryCount > 0 else { return }

        let delayNs = UInt64(max(retryDelayMs, 1)) * 1_000_000
        let count = retryCount
        let tokenId = UUID()
        let task = Task.detached(priority: .utility) { [weak self] in
            defer {
                self?.lock.withLock {
                    if self?.tasks[key]?.id == tokenId {
                        self?.tasks.removeValue(forKey: key)
                    }
                }
            }
            for _ in 0..<count {
                try? await Task.sleep(nanoseconds: delayNs)
                if Task.isCancelled { break }
                sendRetry()
            }
        }
        lock.withLock { tasks[key] = (tokenId, task) }
    }

    func cancel(key: String) {
        let existing = lock.withLock { tasks.removeValue(forKey: key) }
        existing?.task.cancel()
    }

    func cancelAll() {
        let running = lock.withLock { () -> [Task<Void, Never>] in
            let all = tasks.values.map(\.task)
            tasks.removeAll()
            return all
        }
        running.forEach { $0.cancel() }
    }
}
