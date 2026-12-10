package com.cashu.me.Core.Rails

/**
 * The one choice the user makes between rails (docs/product/onchain-wallet.md §1).
 *
 * [Private] pays or receives through the mint as ecash (the Cashu rail).
 * [Standard] pays or receives on-chain from this wallet and is visible on the
 * blockchain (the on-chain rail).
 */
enum class PaymentPrivacy {
    Private,
    Standard;

    val isPrivate: Boolean get() = this == Private

    companion object {
        fun of(isPrivate: Boolean): PaymentPrivacy = if (isPrivate) Private else Standard
    }
}
