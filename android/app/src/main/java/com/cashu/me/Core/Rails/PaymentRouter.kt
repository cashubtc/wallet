package com.cashu.me.Core.Rails

/**
 * Picks the rail for a payment (§3). The Private switch is shown only when
 * [privacyChoice] offers both privacies; otherwise the one rail that can
 * handle the payment is used and there is no control to show.
 */
class PaymentRouter(private val rails: () -> List<PaymentRail>) {

    /** The privacies some available rail can pay [destination] with. */
    fun privacyChoice(destination: PaymentDestination): Set<PaymentPrivacy> =
        privacyChoice(rails(), destination)

    /** The privacies some available rail can receive [kind] with. */
    fun receivePrivacyChoice(kind: ReceiveKind): Set<PaymentPrivacy> =
        receivePrivacyChoice(rails(), kind)

    fun showsPrivacySwitch(destination: PaymentDestination): Boolean = privacyChoice(destination).size > 1

    /** The rail to pay [destination] with at [privacy], when one can. */
    fun rail(destination: PaymentDestination, privacy: PaymentPrivacy): PaymentRail? =
        rails().firstOrNull { it.privacy == privacy && it.isAvailable.value && it.canPay(destination) }

    companion object {
        fun privacyChoice(rails: List<PaymentRail>, destination: PaymentDestination): Set<PaymentPrivacy> =
            rails.filter { it.isAvailable.value && it.canPay(destination) }.mapTo(LinkedHashSet()) { it.privacy }

        fun receivePrivacyChoice(rails: List<PaymentRail>, kind: ReceiveKind): Set<PaymentPrivacy> =
            rails.filter { it.isAvailable.value && it.canReceive(kind) }.mapTo(LinkedHashSet()) { it.privacy }

        /**
         * The privacy a payment runs with: the user's [preferred] one when it
         * is possible, otherwise the only one there is. Null when nothing can.
         */
        fun effectivePrivacy(choice: Set<PaymentPrivacy>, preferred: PaymentPrivacy): PaymentPrivacy? = when {
            preferred in choice -> preferred
            else -> choice.firstOrNull()
        }
    }
}
