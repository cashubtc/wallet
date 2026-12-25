package com.cashu.me.wallet

import com.cashu.me.model.MintInfo
import com.cashu.me.storage.WalletStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The published [WalletState], and the one lane it changes in.
 *
 * A change reads the wallet, saves the result and publishes it. The wallet
 * changes on the main thread and off it, so two changes that ran side by side
 * could each start from the same mint list, and the one saved last would undo
 * the other.
 *
 * [change] takes no suspending code. Whatever has to wait for the mint or for
 * CDK happens before it, so the lane never holds up a payment or the UI for
 * longer than a write to the store. A change may use other stores that lock,
 * such as [CashuRequestStore]; those never start a change here.
 */
internal class WalletStateLane(private val walletStore: WalletStore) {
    private val published = MutableStateFlow(WalletState())
    val state: StateFlow<WalletState> = published.asStateFlow()

    /** To start work from. A change reads it again inside [change], where it cannot move. */
    val current: WalletState get() = published.value

    /** Runs with no other change in between. A change may be part of another one. */
    fun <T> change(block: () -> T): T = synchronized(this) { block() }

    fun update(transform: WalletState.() -> WalletState) = change { published.update { it.transform() } }

    fun activeMintFrom(mints: List<MintInfo>): MintInfo? {
        val saved = walletStore.activeMintURL
        return mints.firstOrNull { it.url == saved } ?: mints.firstOrNull()
    }
}

/**
 * Decides which of several overlapping reads is kept. A read waits for CDK
 * between its steps, so one that began before a payment can end after the read
 * that already shows it. Every change is followed by a read of its own, so the
 * read that began last knows the most, and an older one that ends after it is
 * dropped. Used inside [WalletStateLane.change].
 */
internal class LatestRead {
    private var begun = 0L
    private var kept = 0L

    fun begin(): Long = ++begun

    /** False when a read that began later was kept, or [dropBegun] came first. */
    fun keep(read: Long): Boolean = (read > kept).also { if (it) kept = read }

    /** What has begun by now was read for a wallet that is going away. */
    fun dropBegun() { kept = begun }
}
