package com.cashu.me.Core.Rails

/**
 * Which kind of source a rail is (docs/product/onchain-wallet.md §1). An
 * internal name only: users see the sources as Spending and Savings, never
 * "private".
 *
 * [Private] is Spending: ecash at one of the user's mints (the Cashu rail).
 * [Standard] is Savings: the user's own on-chain Bitcoin, whose payments are
 * public on the Bitcoin network (the on-chain rail).
 */
enum class PaymentPrivacy {
    Private,
    Standard;

    val isPrivate: Boolean get() = this == Private

    companion object {
        fun of(isPrivate: Boolean): PaymentPrivacy = if (isPrivate) Private else Standard
    }
}
