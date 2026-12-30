package com.cashu.me.ui.journeys

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.rails.onchain.FakeOnchainWalletService
import com.cashu.me.rails.onchain.FakeOnchainWalletServiceFactory
import com.cashu.me.rails.onchain.OnchainBalance
import com.cashu.me.test.UiFailureArtifactsRule
import com.cashu.me.test.WalletJourneyRobot
import com.cashu.me.test.fixtures.AppTestFixture
import com.cashu.me.test.fixtures.FakeWalletGateway
import com.cashu.me.test.fixtures.FixtureMode
import com.cashu.me.test.fixtures.LaunchedFixture
import com.cashu.me.ui.bitcoin.SavingsMoveTags
import com.cashu.me.ui.rails.BitcoinReviewTags
import com.cashu.me.ui.testing.UiTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Settings → Savings → Move to Spending (onchain-wallet.md §10): the amount,
 * then the review with Send's quiet rows (From, To, Arrives, Network fee,
 * Total) and "Move". Savings is a fake wallet holding 100,000 sat on signet
 * and the mint a fake whose deposit address is a signet address, so nothing
 * reaches a chain server or a live mint.
 */
@RunWith(AndroidJUnit4::class)
class SavingsMoveJourneyTest {
    @get:Rule(order = 0)
    val compose = createEmptyComposeRule()

    @get:Rule(order = 1)
    val failureArtifacts = UiFailureArtifactsRule(compose) { launched?.close() }

    private val robot by lazy { WalletJourneyRobot(compose) }
    private var launched: LaunchedFixture? = null

    @Test
    fun moveToSpendingReviewsTheMovesRows() {
        val fixture = AppTestFixture.launch(
            FixtureMode.SeededWithMint,
            supportedMintMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Onchain),
            onchainWalletServiceFactory = FakeOnchainWalletServiceFactory { network, server ->
                FakeOnchainWalletService(
                    network = network,
                    server = server,
                    balance = OnchainBalance(confirmedSat = 100_000),
                    addresses = ArrayDeque(listOf(SavingsAddress)),
                )
            },
        ).also { launched = it }
        checkNotNull(fixture.fakeGateway).onchainDepositAddress = DepositAddress
        val settings = fixture.container.settingsManager
        settings.setOnchainMintNetwork(FakeWalletGateway.TestMintUrl, "signet")
        settings.setOnchainSavingsEnabled(true)
        compose.waitUntil(WalletJourneyRobot.DefaultTimeout) {
            val state = fixture.container.onchainRail.state.value
            state.isAvailable && state.balance.spendableSat == 100_000L
        }

        robot.awaitTag(UiTestTags.WalletScreen).tapDescription("Settings")
            .scrollToText(UiTestTags.SettingsList, "Savings")
        robot.tapText("Savings")
            .awaitTag(MoveToSpendingRow)
            .tapTag(MoveToSpendingRow)
            .awaitTag(SavingsMoveTags.Screen)
            .awaitTextWithinTag(SavingsMoveTags.Screen, "Move to Spending")
            .awaitText("Continue")
            .tapText("1").tapText("0").tapText("0").tapText("0").tapText("0")
            .tapText("Continue")
            .awaitTag(SavingsMoveTags.From)
            .awaitTag(SavingsMoveTags.To)
            .awaitTag(BitcoinReviewTags.Speed)
            .awaitTag(BitcoinReviewTags.NetworkFee)
            .awaitTag(BitcoinReviewTags.Total)
            .awaitText("Arrives")
            .awaitText("Network fee")
            .awaitText("Total")
            .awaitText("Spending · Nutshell UI Test Mint")
        compose.onNodeWithTag(SavingsMoveTags.From).assertIsDisplayed()
        compose.onNodeWithTag(SavingsMoveTags.To).assertIsDisplayed()
        // Priced: the move can go.
        compose.waitUntil(WalletJourneyRobot.DefaultTimeout) {
            runCatching { compose.onNodeWithTag(SavingsMoveTags.Commit).assertIsEnabled() }.isSuccess
        }
    }

    private companion object {
        const val MoveToSpendingRow = "settings-savings-move-to-spending"

        /** Signet addresses (BIP173 test vectors): the mint's deposit address and Savings' own. */
        const val DepositAddress = "tb1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3q0sl5k7"
        const val SavingsAddress = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"
    }
}
