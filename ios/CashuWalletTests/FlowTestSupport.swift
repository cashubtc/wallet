import Foundation

/// An answer a fake wallet gives when the test says so. Waiting for it is not
/// interrupted by cancellation, like a call that is already with CDK, so a
/// test can deliver the late result a flow has to turn away.
@MainActor
final class DeferredAnswer<Value> {
    private var result: Result<Value, Error>?
    private var waiting: [CheckedContinuation<Value, Error>] = []

    func value() async throws -> Value {
        if let result { return try result.get() }
        return try await withCheckedThrowingContinuation { waiting.append($0) }
    }

    func resolve(_ value: Value) { finish(.success(value)) }
    func fail(_ error: Error) { finish(.failure(error)) }

    private func finish(_ result: Result<Value, Error>) {
        self.result = result
        waiting.forEach { $0.resume(with: result) }
        waiting = []
    }
}

/// Lets the tasks a flow has started run until `condition` holds. Everything
/// here is on the main actor, so a few turns are enough.
@MainActor
func settle(until condition: () -> Bool) async {
    for _ in 0..<1_000 where !condition() { await Task.yield() }
}

/// Lets every task that can run now do so.
@MainActor
func settle() async {
    for _ in 0..<50 { await Task.yield() }
}
