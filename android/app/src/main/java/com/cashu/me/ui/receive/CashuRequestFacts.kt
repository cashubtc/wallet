package com.cashu.me.ui.receive

import androidx.compose.runtime.Immutable
import com.cashu.me.Core.mintDisplayName
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.components.DetailWords

/**
 * Something the request asks for that can be changed: a chip with a pencil,
 * showing what is chosen, or what tapping it does while nothing is.
 *
 * @param isPrompt nothing is chosen, so the title is an action ("Set an amount").
 */
@Immutable
internal data class CashuRequestChoice(
    val field: Field,
    val title: String,
    val isPrompt: Boolean = false,
) {
    /** [label] names the fact for TalkBack. */
    enum class Field(val label: String) { Amount("Amount"), Mint("Mint"), Unit("Unit") }
}

/**
 * What the request page says about a request, apart from Nearby and Tap.
 *
 * @param choices drawn as chips, before Details.
 * @param choicesEnabled false while a payment is arriving: the chips stay, and
 *   can't be tapped.
 * @param line what else there is to know, centred under the chips.
 * @param received the last line, which arrives with the first payment.
 */
@Immutable
internal data class CashuRequestFacts(
    val choices: List<CashuRequestChoice> = emptyList(),
    val choicesEnabled: Boolean = true,
    val line: String? = null,
    val description: String? = null,
    val received: String? = null,
)

/**
 * What [request] shows, and which of it can be changed. Pure, so the rules are
 * tested without the screen. [formatAmount] writes an amount in the request's
 * own unit. iOS: `CashuRequestInspector.facts`.
 */
internal fun cashuRequestFacts(
    request: CashuRequest,
    mints: List<MintInfo>,
    transferActive: Boolean,
    formatAmount: (Long) -> String,
): CashuRequestFacts {
    val amount = request.amount?.takeIf { it > 0L }?.let(formatAmount)
    val mintUrl = request.mints.firstOrNull()
    val mint = mintUrl?.let { mintDisplayName(it, mints) }
    val said = CashuRequestFacts(
        description = request.displayDescription,
        received = request.totalReceived.takeIf { it > 0L }?.let { "${formatAmount(it)} received" },
    )
    // Only the ecash request can rebuild itself in place; the other rails say
    // the same facts in a line.
    if (!request.isEcashRequest) {
        return said.copy(line = DetailWords.parties(amount = amount ?: "Any amount", to = mint).joinToString("\n"))
    }

    // A mint with one unit has nothing to choose between. Sats go without
    // saying; any other unit is worth a line.
    val unit = request.unit.uppercase()
    val choosesUnit = mints.firstOrNull { it.url == mintUrl }?.supportsMultipleMintUnits == true
    return said.copy(
        choices = listOfNotNull(
            CashuRequestChoice(CashuRequestChoice.Field.Amount, amount ?: "Set an amount", isPrompt = amount == null),
            CashuRequestChoice(CashuRequestChoice.Field.Mint, mint ?: "Choose a mint", isPrompt = mint == null),
            CashuRequestChoice(CashuRequestChoice.Field.Unit, unit).takeIf { choosesUnit },
        ),
        choicesEnabled = !transferActive,
        line = "Paid in $unit".takeIf { !choosesUnit && unit != "SAT" },
    )
}
