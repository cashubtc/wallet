package com.cashu.me.wallet

import com.cashu.me.model.P2PKKeyInfo
import com.cashu.me.nostr.NwcWalletScopedSnapshot
import com.cashu.me.settings.SettingsWalletScopedSnapshot
import com.cashu.me.storage.PreferenceSnapshot
import com.cashu.me.wallet.WalletManager.WalletReplacementSnapshot

/** One place the app keeps data between launches. */
internal data class PersistentStore(
    val kind: Kind,
    val name: String,
    /** The preference file that holds this [Kind.Key]. */
    val preferenceFile: String? = null,
    /** Whether [name] is the start of a name that is completed at run time. */
    val isPrefix: Boolean = false,
) {
    enum class Kind {
        Key, PreferenceFile, File, KeystoreKey,

        /** A file named after another one; the name is what is appended to it. */
        DerivedFile,
    }

    fun covers(other: PersistentStore): Boolean =
        kind == other.kind && preferenceFile == other.preferenceFile &&
            if (isPrefix) other.name.startsWith(name) else !other.isPrefix && other.name == name

    companion object {
        /** Holds every secret, encrypted. */
        const val SECURE_FILE = "secure_store"

        fun key(preferenceFile: String, name: String) = PersistentStore(Kind.Key, name, preferenceFile)
        fun keyPrefix(preferenceFile: String, prefix: String) =
            PersistentStore(Kind.Key, prefix, preferenceFile, isPrefix = true)
        fun secret(name: String) = key(SECURE_FILE, name)
        fun secretPrefix(prefix: String) = keyPrefix(SECURE_FILE, prefix)
        fun preferenceFile(name: String) = PersistentStore(Kind.PreferenceFile, name)
        fun file(name: String) = PersistentStore(Kind.File, name)
        fun derivedFile(suffix: String) = PersistentStore(Kind.DerivedFile, suffix)
        fun derivedFilePrefix(suffix: String) = PersistentStore(Kind.DerivedFile, suffix, isPrefix = true)
        fun keystoreKey(alias: String) = PersistentStore(Kind.KeystoreKey, alias)
    }
}

/** What the replacement journal records about the previous wallet, filled in by [WalletScopedComponent.snapshot]. */
internal class WalletReplacementDraft(private val mnemonic: String?) {
    var nostrPrivateKey: String? = null
    lateinit var wallet: PreferenceSnapshot
    lateinit var settings: PreferenceSnapshot
    lateinit var p2pkKeys: List<P2PKKeyInfo>
    lateinit var pendingP2PKDeletionIds: Set<String>
    lateinit var nwc: NwcWalletScopedSnapshot
    lateinit var npc: PreferenceSnapshot

    fun build() = WalletReplacementSnapshot(
        mnemonic,
        nostrPrivateKey,
        wallet,
        SettingsWalletScopedSnapshot(settings, p2pkKeys, pendingP2PKDeletionIds),
        nwc,
        npc,
    )
}

internal enum class WalletBoundary { Delete, Replace }

/**
 * Something that belongs to one wallet, and its part in deleting or replacing
 * that wallet. Each hook is one step; a component implements the steps it takes
 * part in, and [WalletScopedRegistry] runs them. A hook that throws stops its
 * step, and the caller decides whether to roll back.
 *
 * - Delete: [pause], [delete].
 * - Replace: [pause], [snapshot], [clearBeforeInstall], the next wallet is
 *   installed, [clearAfterInstall], the journal is committed, [discard],
 *   [resume].
 * - Replacement rolled back, now or at the next launch: [restoreStorage],
 *   [restoreService], [reload]. Without a relaunch, [unpause] and [resume]
 *   follow.
 */
internal interface WalletScopedComponent {
    /** What this component keeps on disk for the current wallet. */
    val stores: List<PersistentStore> get() = emptyList()

    /** Stop work that uses the current wallet. */
    suspend fun pause(boundary: WalletBoundary) = Unit

    suspend fun delete() = Unit

    /** Record what [restoreStorage] and [restoreService] need. */
    fun snapshot(draft: WalletReplacementDraft) = Unit

    /** The previous wallet is in the journal; the next one is not installed. */
    suspend fun clearBeforeInstall(restoring: Boolean) = Unit

    /** The next wallet's seed, database and keys are in place, uncommitted. */
    suspend fun clearAfterInstall() = Unit

    /** Put back seeds and preferences that services read. */
    suspend fun restoreStorage(snapshot: WalletReplacementSnapshot) = Unit

    /** Put back a service that has its own part in the snapshot. */
    suspend fun restoreService(snapshot: WalletReplacementSnapshot) = Unit

    /** Read restored storage again. */
    suspend fun reload() = Unit

    /** The replacement is committed: remove what it kept of the previous wallet. */
    suspend fun discard(snapshot: WalletReplacementSnapshot) = Unit

    /** Undo [pause], before the previous wallet's repository opens again. */
    suspend fun unpause() = Unit

    suspend fun resume(startNwc: Boolean, startListener: Boolean) = Unit
}

/**
 * Runs each step over [components], in order. [pause] alone runs backwards:
 * intake stops first and the repository closes last.
 */
internal class WalletScopedRegistry(val components: List<WalletScopedComponent>) {
    suspend fun pause(boundary: WalletBoundary) = components.asReversed().forEach { it.pause(boundary) }

    suspend fun delete() = components.forEach { it.delete() }

    fun snapshot(mnemonic: String?): WalletReplacementSnapshot =
        WalletReplacementDraft(mnemonic).apply { components.forEach { it.snapshot(this) } }.build()

    suspend fun clearBeforeInstall(restoring: Boolean) = components.forEach { it.clearBeforeInstall(restoring) }

    suspend fun clearAfterInstall() = components.forEach { it.clearAfterInstall() }

    suspend fun restore(snapshot: WalletReplacementSnapshot) {
        components.forEach { it.restoreStorage(snapshot) }
        components.forEach { it.restoreService(snapshot) }
        components.forEach { it.reload() }
    }

    suspend fun discard(snapshot: WalletReplacementSnapshot) = components.forEach { it.discard(snapshot) }

    suspend fun unpause() = components.forEach { it.unpause() }

    suspend fun resume(startNwc: Boolean, startListener: Boolean) =
        components.forEach { it.resume(startNwc, startListener) }
}

/** A store that deleting or replacing the wallet leaves alone. */
internal data class DeviceScopedStore(val store: PersistentStore, val reason: String)
