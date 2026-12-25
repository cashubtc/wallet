import Foundation

struct WalletReplacementFileOperations {
    let fileExists: (URL) -> Bool
    let moveItem: (URL, URL) throws -> Void
    let removeItem: (URL) throws -> Void

    static func using(_ fileManager: FileManager) -> WalletReplacementFileOperations {
        WalletReplacementFileOperations(
            fileExists: { fileManager.fileExists(atPath: $0.path) },
            moveItem: { try fileManager.moveItem(at: $0, to: $1) },
            removeItem: { try fileManager.removeItem(at: $0) }
        )
    }

    static let live = WalletReplacementFileOperations.using(.default)
}

struct WalletFileMove: Equatable {
    let sourceURL: URL
    let destinationURL: URL
}

enum WalletFileMoves {
    private struct StagedDestination {
        let destinationURL: URL
        let displacedURL: URL
    }

    static func move(
        _ moves: [WalletFileMove],
        operations: WalletReplacementFileOperations = .live,
        displacedURL: (URL) -> URL
    ) throws {
        guard !moves.isEmpty else { return }
        try requireDistinctPaths(moves)
        guard moves.allSatisfy({ operations.fileExists($0.sourceURL) }) else {
            throw CocoaError(.fileNoSuchFile)
        }

        var stagedDestinations: [StagedDestination] = []
        var completedMoves: [WalletFileMove] = []
        do {
            for move in moves where operations.fileExists(move.destinationURL) {
                let staged = StagedDestination(
                    destinationURL: move.destinationURL,
                    displacedURL: displacedURL(move.destinationURL)
                )
                if operations.fileExists(staged.displacedURL) {
                    try removeChecked(staged.displacedURL, operations: operations)
                }
                do {
                    try moveChecked(
                        staged.destinationURL,
                        staged.displacedURL,
                        operations: operations
                    )
                    stagedDestinations.append(staged)
                } catch {
                    if operations.fileExists(staged.displacedURL) {
                        stagedDestinations.append(staged)
                    }
                    throw error
                }
            }

            for move in moves {
                do {
                    try moveChecked(
                        move.sourceURL,
                        move.destinationURL,
                        operations: operations
                    )
                    completedMoves.append(move)
                } catch {
                    if operations.fileExists(move.destinationURL) {
                        completedMoves.append(move)
                    }
                    throw error
                }
            }
        } catch {
            rollBackMoves(completedMoves, operations: operations)
            restoreDestinations(stagedDestinations, operations: operations)
            throw error
        }

        for staged in stagedDestinations where operations.fileExists(staged.displacedURL) {
            do {
                try removeChecked(staged.displacedURL, operations: operations)
            } catch {
                AppLogger.wallet.error("Failed to remove a displaced wallet database destination: \(error)")
                SentryService.capture(error)
            }
        }
    }

    private static func requireDistinctPaths(_ moves: [WalletFileMove]) throws {
        let sources = moves.map { $0.sourceURL.standardizedFileURL.path }
        let destinations = moves.map { $0.destinationURL.standardizedFileURL.path }
        guard Set(sources).count == sources.count,
              Set(destinations).count == destinations.count,
              Set(sources).isDisjoint(with: Set(destinations)) else {
            throw CocoaError(.fileWriteUnknown)
        }
    }

    private static func rollBackMoves(
        _ moves: [WalletFileMove],
        operations: WalletReplacementFileOperations
    ) {
        for move in moves.reversed() where operations.fileExists(move.destinationURL) {
            do {
                if operations.fileExists(move.sourceURL) {
                    try removeChecked(move.destinationURL, operations: operations)
                } else {
                    try moveChecked(
                        move.destinationURL,
                        move.sourceURL,
                        operations: operations
                    )
                }
            } catch {
                AppLogger.wallet.error("Failed to roll back a wallet database move: \(error)")
                SentryService.capture(error)
            }
        }
    }

    private static func restoreDestinations(
        _ destinations: [StagedDestination],
        operations: WalletReplacementFileOperations
    ) {
        for staged in destinations.reversed() where operations.fileExists(staged.displacedURL) {
            do {
                if !operations.fileExists(staged.destinationURL) {
                    try moveChecked(
                        staged.displacedURL,
                        staged.destinationURL,
                        operations: operations
                    )
                }
            } catch {
                AppLogger.wallet.error("Failed to restore a displaced wallet database destination: \(error)")
                SentryService.capture(error)
            }
        }
    }

    private static func moveChecked(
        _ sourceURL: URL,
        _ destinationURL: URL,
        operations: WalletReplacementFileOperations
    ) throws {
        guard operations.fileExists(sourceURL), !operations.fileExists(destinationURL) else {
            throw CocoaError(.fileWriteUnknown)
        }
        try operations.moveItem(sourceURL, destinationURL)
        guard !operations.fileExists(sourceURL), operations.fileExists(destinationURL) else {
            throw CocoaError(.fileWriteUnknown)
        }
    }

    private static func removeChecked(
        _ url: URL,
        operations: WalletReplacementFileOperations
    ) throws {
        try operations.removeItem(url)
        guard !operations.fileExists(url) else {
            throw CocoaError(.fileWriteUnknown)
        }
    }
}
