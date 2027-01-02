package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayText
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.displayText
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** The small amount under Home's balance fades where it stands as the balance is hidden and shown. */
@RunWith(AndroidJUnit4::class)
class BalanceStatusLineComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val shown = AmountFormatter(Locale.US).displayText(15_296L, AmountDisplayContext(useBitcoinSymbol = true, btcPrice = 100_000.0))
    private var amount by mutableStateOf<AmountDisplayText>(shown)

    @Test
    fun smallAmountStaysCentredWhileTheBalanceIsHiddenAndShown() {
        compose.mainClock.autoAdvance = false
        compose.setCashuContent {
            Box(Modifier.width(390.dp)) {
                BalanceDisplay(
                    amount = amount,
                    hidden = amount == AmountFormatter.HiddenBalance,
                    primaryMaxWidth = 312.dp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        val resting = centre()

        amount = AmountFormatter.HiddenBalance
        repeat(4) {
            compose.mainClock.advanceTimeBy(16)
            assertEquals("hiding, frame $it", resting, centre(), 1f)
        }
        compose.mainClock.advanceTimeBy(1_000)

        amount = shown
        compose.mainClock.advanceTimeBy(16)
        repeat(10) {
            compose.mainClock.advanceTimeBy(16)
            assertEquals("showing, frame $it", resting, centre(), 1f)
        }
    }

    private fun centre(): Float = compose.onNodeWithText(shown.secondary!!, useUnmergedTree = true)
        .getUnclippedBoundsInRoot()
        .let { (it.left.value + it.right.value) / 2f }
}
