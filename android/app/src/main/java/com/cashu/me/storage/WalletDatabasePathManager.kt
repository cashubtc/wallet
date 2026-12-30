package com.cashu.me.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.cashu.me.diagnostics.AppLogger
import java.io.File
import java.io.IOException
import java.util.UUID

class WalletDatabasePathManager(context: Context) {
    private val files = WalletDatabaseFiles(context.applicationContext.filesDir)

    /**
     * The on-chain rail's wallet for [networkRaw] (docs/product/onchain-wallet.md §3).
     * Inside the wallet directory, so deleting the wallet deletes it and a
     * restore's replacement moves it with the rest.
     */
    fun onchainDatabaseFile(networkRaw: String): File = files.onchainDatabaseFile(networkRaw)

    internal fun replacementBoundaryFiles(): List<File> = files.walletBoundaryFiles()

    internal fun checkpointBeforeReplacement() {
        val databases = files.walletBoundaryFiles().flatMap { file ->
            if (file.isDirectory) file.listFiles()?.filter { it.name.endsWith(".db") }.orEmpty()
            else listOf(file).filter { it.name.endsWith(".db") }
        }
        databases.filter(File::exists).forEach { file ->
            // Flush WAL before copying. Native wrapper destruction can outlive
            // the repository reference; a busy writer must block replacement.
            SQLiteDatabase.openDatabase(
                file.path,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                android.database.DatabaseErrorHandler {
                    // Android's default corruption handler deletes database files.
                    // Replacement preparation must preserve them on every failure.
                    throw IOException("Cannot checkpoint the wallet database; original files were preserved.")
                },
            ).use { db ->
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                    if (!cursor.moveToFirst() || cursor.getInt(0) != 0) {
                        throw IOException("Wallet database is still busy. Try again in a moment.")
                    }
                }
            }
        }
    }

    val databaseFile: File
        get() = files.databaseFile

    fun databasePathAfterLegacyMigration(): String = files.databasePathAfterLegacyMigration()

    fun removeWalletDatabaseFiles() = files.removeWalletDatabaseFiles()

    fun backupCorruptedDatabase(): File? = files.backupCorruptedDatabase()
}

internal class WalletReplacementFileOperations(
    val exists: (File) -> Boolean,
    val moveItem: (File, File) -> Unit,
    val removeItem: (File) -> Unit,
) {
    companion object {
        val live = WalletReplacementFileOperations(
            exists = File::exists,
            moveItem = { source, destination ->
                if (!source.renameTo(destination)) {
                    throw IOException("Failed to move a wallet boundary item.")
                }
            },
            removeItem = { file ->
                if (file.exists() && !file.deleteRecursively()) {
                    throw IOException("Failed to remove a wallet boundary item.")
                }
            },
        )
    }
}

internal object WalletReplacementFiles {
    fun removeAll(
        files: List<File>,
        operations: WalletReplacementFileOperations = WalletReplacementFileOperations.live,
    ) {
        files.filter(operations.exists).forEach(operations.removeItem)
    }
}

internal data class WalletFileMove(
    val source: File,
    val destination: File,
)

internal object WalletFileMoves {
    private data class StagedDestination(
        val destination: File,
        val displaced: File,
    )

    fun move(
        moves: List<WalletFileMove>,
        operations: WalletReplacementFileOperations = WalletReplacementFileOperations.live,
        displacedFile: (File) -> File,
    ) {
        if (moves.isEmpty()) return
        requireDistinctPaths(moves)
        moves.forEach { move ->
            if (!operations.exists(move.source)) {
                throw IOException("A wallet database move source is missing.")
            }
        }

        val stagedDestinations = mutableListOf<StagedDestination>()
        val completedMoves = mutableListOf<WalletFileMove>()
        try {
            moves.forEach { move ->
                if (!operations.exists(move.destination)) return@forEach
                val staged = StagedDestination(
                    destination = move.destination,
                    displaced = displacedFile(move.destination),
                )
                if (operations.exists(staged.displaced)) {
                    removeChecked(staged.displaced, operations)
                }
                try {
                    moveChecked(staged.destination, staged.displaced, operations)
                    stagedDestinations += staged
                } catch (error: Throwable) {
                    if (operations.exists(staged.displaced)) stagedDestinations += staged
                    throw error
                }
            }

            moves.forEach { move ->
                try {
                    moveChecked(move.source, move.destination, operations)
                    completedMoves += move
                } catch (error: Throwable) {
                    if (operations.exists(move.destination)) completedMoves += move
                    throw error
                }
            }
        } catch (error: Throwable) {
            rollBackMoves(completedMoves, operations, error)
            restoreDestinations(stagedDestinations, operations, error)
            throw error
        }

        stagedDestinations.forEach { staged ->
            if (!operations.exists(staged.displaced)) return@forEach
            try {
                removeChecked(staged.displaced, operations)
            } catch (error: Throwable) {
                reportWalletCleanupFailure(
                    "Failed to remove a displaced wallet database destination",
                    error,
                )
            }
        }
    }

    private fun requireDistinctPaths(moves: List<WalletFileMove>) {
        val sources = moves.map { it.source.absolutePath }
        val destinations = moves.map { it.destination.absolutePath }
        if (sources.distinct().size != sources.size || destinations.distinct().size != destinations.size) {
            throw IOException("Wallet database moves contain duplicate paths.")
        }
        if (sources.toSet().intersect(destinations.toSet()).isNotEmpty()) {
            throw IOException("Wallet database moves contain overlapping source and destination paths.")
        }
    }

    private fun rollBackMoves(
        moves: List<WalletFileMove>,
        operations: WalletReplacementFileOperations,
        originalError: Throwable,
    ) {
        moves.asReversed().forEach { move ->
            if (!operations.exists(move.destination)) return@forEach
            try {
                if (operations.exists(move.source)) {
                    removeChecked(move.destination, operations)
                } else {
                    moveChecked(move.destination, move.source, operations)
                }
            } catch (rollbackError: Throwable) {
                originalError.addSuppressed(rollbackError)
            }
        }
    }

    private fun restoreDestinations(
        destinations: List<StagedDestination>,
        operations: WalletReplacementFileOperations,
        originalError: Throwable,
    ) {
        destinations.asReversed().forEach { staged ->
            if (!operations.exists(staged.displaced)) return@forEach
            try {
                if (!operations.exists(staged.destination)) {
                    moveChecked(staged.displaced, staged.destination, operations)
                }
            } catch (rollbackError: Throwable) {
                originalError.addSuppressed(rollbackError)
            }
        }
    }

    private fun moveChecked(
        source: File,
        destination: File,
        operations: WalletReplacementFileOperations,
    ) {
        if (!operations.exists(source) || operations.exists(destination)) {
            throw IOException("A wallet database move has invalid source or destination state.")
        }
        operations.moveItem(source, destination)
        if (operations.exists(source) || !operations.exists(destination)) {
            throw IOException("A wallet database move did not reach its destination.")
        }
    }

    private fun removeChecked(
        file: File,
        operations: WalletReplacementFileOperations,
    ) {
        operations.removeItem(file)
        if (operations.exists(file)) {
            throw IOException("A wallet database file could not be removed.")
        }
    }
}

private fun reportWalletCleanupFailure(message: String, error: Throwable) {
    // Cleanup runs after the new database state has committed. Neither cleanup
    // nor diagnostics may make that successful transaction appear to fail.
    runCatching { AppLogger.wallet.error(message, error) }
}

internal class WalletDatabaseFiles(
    private val filesDir: File,
    private val walletDirectoryName: String = "cashu-kotlin",
    private val walletDatabaseFilename: String = "wallet.db",
    private val legacyDatabaseFilename: String = "cashu_wallet.db",
    private val sidecars: List<String> = listOf("-wal", "-shm", "-journal"),
    private val operations: WalletReplacementFileOperations = WalletReplacementFileOperations.live,
) {
    private val walletDirectoryFile: File
        get() = File(filesDir, walletDirectoryName)

    val walletDirectory: File
        get() = walletDirectoryFile.also { directory ->
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("Failed to create the wallet database directory.")
            }
        }

    val databaseFile: File
        get() = File(walletDirectory, walletDatabaseFilename)

    fun onchainDatabaseFile(networkRaw: String): File = File(walletDirectory, "onchain/bdk-$networkRaw.sqlite")

    fun databasePathAfterLegacyMigration(): String {
        migrateLegacyDatabaseIfNeeded()
        return databaseFile.absolutePath
    }

    fun removeWalletDatabaseFiles() {
        WalletReplacementFiles.removeAll(walletBoundaryFiles(), operations)
    }

    fun backupCorruptedDatabase(): File? {
        val database = databaseFile
        if (!operations.exists(database)) return null
        val backup = File(walletDirectory, "$walletDatabaseFilename.corrupt.${System.currentTimeMillis() / 1000}")
        val moves = buildList {
            add(WalletFileMove(database, backup))
            sidecars.forEach { suffix ->
                val sidecar = File(database.absolutePath + suffix)
                if (operations.exists(sidecar)) {
                    add(WalletFileMove(sidecar, File(backup.absolutePath + suffix)))
                }
            }
        }
        WalletFileMoves.move(
            moves = moves,
            operations = operations,
            displacedFile = ::displacedMoveDestination,
        )
        return backup
    }

    private fun migrateLegacyDatabaseIfNeeded() {
        val legacy = File(filesDir, legacyDatabaseFilename)
        val current = databaseFile
        if (!operations.exists(legacy) || operations.exists(current)) return
        val moves = buildList {
            add(WalletFileMove(legacy, current))
            sidecars.forEach { suffix ->
                val legacySidecar = File(legacy.absolutePath + suffix)
                if (operations.exists(legacySidecar)) {
                    add(WalletFileMove(legacySidecar, File(current.absolutePath + suffix)))
                }
            }
        }
        WalletFileMoves.move(
            moves = moves,
            operations = operations,
            displacedFile = ::displacedMoveDestination,
        )
    }

    private fun displacedMoveDestination(destination: File): File = File(
        destination.parentFile,
        "${destination.name}.move-displaced.${UUID.randomUUID()}",
    )

    internal fun walletBoundaryFiles(): List<File> {
        val legacy = File(filesDir, legacyDatabaseFilename)
        return listOf(walletDirectoryFile, legacy) + sidecars.map { File(legacy.absolutePath + it) }
    }
}
