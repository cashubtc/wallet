package com.cashu.me.ui.bitcoin

/**
 * The words of a Bitcoin payment whose broadcast has no definite answer
 * (onchain-wallet.md §5, iOS `OnchainSendCopy`): the pending clock titled
 * "Checking Payment" with Check Again and Done, never Try Again. Send and
 * Move use the same.
 */
object OnchainSendCopy {
    const val CheckingTitle = "Checking Payment"
    const val CheckAgainAction = "Check Again"
}
