package com.cashu.me.Core.Rails

import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.Rails.Cashu.cashuCanPay
import com.cashu.me.Core.Rails.Cashu.cashuCanReceive
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.WalletState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Switch visibility per destination type (§1 "No dead control"). */
class PaymentRouterTest {
    private val mainnetAddress = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val signetAddress = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"

    private val onchainMeltMint = MintInfo(
        url = "https://mint.example",
        supportedMintMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Onchain),
        supportedMeltMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Onchain),
    )
    private val lightningOnlyMint = MintInfo(
        url = "https://ln.example",
        supportedMintMethods = listOf(PaymentMethodKind.Bolt11),
        supportedMeltMethods = listOf(PaymentMethodKind.Bolt11),
    )

    /** A rail that behaves like the real ones for routing, without their machinery. */
    private class StubRail(
        override val id: PaymentRailID,
        override val privacy: PaymentPrivacy,
        available: Boolean,
        private val pays: (PaymentDestination) -> Boolean,
        private val receives: (ReceiveKind) -> Boolean = { false },
    ) : PaymentRail {
        override val isAvailable: StateFlow<Boolean> = MutableStateFlow(available)
        override val balance: StateFlow<RailBalance> = MutableStateFlow(RailBalance.Zero)
        override val activity: StateFlow<List<RailActivity>> = MutableStateFlow(emptyList())
        override fun canPay(destination: PaymentDestination) = pays(destination)
        override fun canReceive(kind: ReceiveKind) = receives(kind)
        override suspend fun refresh() = Unit
    }

    private fun cashu(vararg mints: MintInfo) = StubRail(
        id = PaymentRailID.Cashu,
        privacy = PaymentPrivacy.Private,
        available = true,
        pays = { cashuCanPay(WalletState(isRuntimeReady = true, mints = mints.toList()), it) },
        receives = { cashuCanReceive(WalletState(isRuntimeReady = true, mints = mints.toList()), it) },
    )

    /** Mirrors `OnchainPaymentRail.canPay`: sat, available, and the address of its network. */
    private fun onchain(network: OnchainNetwork?, available: Boolean = network != null) = StubRail(
        id = PaymentRailID.Onchain,
        privacy = PaymentPrivacy.Standard,
        available = available,
        pays = { destination ->
            destination is PaymentDestination.BitcoinAddress && destination.unit == "sat" &&
                network?.accepts(destination.address) == true
        },
        receives = { it == ReceiveKind.Onchain && available },
    )

    private fun router(vararg rails: PaymentRail) = PaymentRouter { rails.toList() }

    @Test
    fun `a bc1 address both rails can pay shows the switch`() {
        val router = router(cashu(onchainMeltMint), onchain(OnchainNetwork.Bitcoin))
        val destination = PaymentDestination.BitcoinAddress(mainnetAddress)
        assertEquals(setOf(PaymentPrivacy.Private, PaymentPrivacy.Standard), router.privacyChoice(destination))
        assertTrue(router.showsPrivacySwitch(destination))
        assertEquals(PaymentRailID.Onchain, router.rail(destination, PaymentPrivacy.Standard)?.id)
        assertEquals(PaymentRailID.Cashu, router.rail(destination, PaymentPrivacy.Private)?.id)
    }

    @Test
    fun `lightning and Cashu destinations never show the switch`() {
        val router = router(cashu(onchainMeltMint), onchain(OnchainNetwork.Bitcoin))
        listOf(
            PaymentDestination.LightningInvoice("lnbc1..."),
            PaymentDestination.LightningOffer("lno1..."),
            PaymentDestination.LightningAddress("alice@example.com"),
            PaymentDestination.CashuRequest("creqA...", "sat"),
            PaymentDestination.EcashToken("cashuB..."),
        ).forEach { destination ->
            assertFalse("$destination", router.showsPrivacySwitch(destination))
            assertFalse("$destination", PaymentPrivacy.Standard in router.privacyChoice(destination))
        }
    }

    @Test
    fun `without an available on-chain rail an address keeps today's mint flow`() {
        val router = router(cashu(onchainMeltMint), onchain(null))
        val destination = PaymentDestination.BitcoinAddress(mainnetAddress)
        assertEquals(setOf(PaymentPrivacy.Private), router.privacyChoice(destination))
        assertFalse(router.showsPrivacySwitch(destination))
    }

    @Test
    fun `an address no mint can pay goes on-chain with no switch`() {
        val router = router(cashu(lightningOnlyMint), onchain(OnchainNetwork.Bitcoin))
        val destination = PaymentDestination.BitcoinAddress(mainnetAddress)
        assertEquals(setOf(PaymentPrivacy.Standard), router.privacyChoice(destination))
        assertFalse(router.showsPrivacySwitch(destination))
        assertEquals(
            PaymentPrivacy.Standard,
            PaymentRouter.effectivePrivacy(router.privacyChoice(destination), preferred = PaymentPrivacy.Private),
        )
    }

    @Test
    fun `an address of another network is not offered on-chain`() {
        val router = router(cashu(onchainMeltMint), onchain(OnchainNetwork.Bitcoin))
        val destination = PaymentDestination.BitcoinAddress(signetAddress)
        assertFalse(router.showsPrivacySwitch(destination))
    }

    @Test
    fun `a non-sat unit hides the switch`() {
        val router = router(cashu(onchainMeltMint), onchain(OnchainNetwork.Bitcoin))
        val destination = PaymentDestination.BitcoinAddress(mainnetAddress, unit = "usd")
        assertFalse(router.showsPrivacySwitch(destination))
    }

    @Test
    fun `the remembered privacy applies when possible`() {
        val both = setOf(PaymentPrivacy.Private, PaymentPrivacy.Standard)
        assertEquals(PaymentPrivacy.Standard, PaymentRouter.effectivePrivacy(both, PaymentPrivacy.Standard))
        assertEquals(PaymentPrivacy.Private, PaymentRouter.effectivePrivacy(both, PaymentPrivacy.Private))
        assertEquals(PaymentPrivacy.Private, PaymentRouter.effectivePrivacy(setOf(PaymentPrivacy.Private), PaymentPrivacy.Standard))
        assertNull(PaymentRouter.effectivePrivacy(emptySet(), PaymentPrivacy.Private))
    }

    @Test
    fun `receiving on-chain offers both rails only when both can`() {
        assertEquals(
            setOf(PaymentPrivacy.Private, PaymentPrivacy.Standard),
            router(cashu(onchainMeltMint), onchain(OnchainNetwork.Signet)).receivePrivacyChoice(ReceiveKind.Onchain),
        )
        assertEquals(
            setOf(PaymentPrivacy.Standard),
            router(cashu(lightningOnlyMint), onchain(OnchainNetwork.Signet)).receivePrivacyChoice(ReceiveKind.Onchain),
        )
        assertEquals(
            setOf(PaymentPrivacy.Private),
            router(cashu(onchainMeltMint), onchain(null)).receivePrivacyChoice(ReceiveKind.Onchain),
        )
        assertEquals(
            setOf(PaymentPrivacy.Private),
            router(cashu(onchainMeltMint), onchain(OnchainNetwork.Signet)).receivePrivacyChoice(ReceiveKind.Lightning),
        )
    }

    @Test
    fun `decoded send destinations map to routing destinations`() {
        val bip21 = "bitcoin:$mainnetAddress?amount=0.0001"
        val decoded = PaymentRequestDecodeResult.Onchain(mainnetAddress)
        assertEquals(
            PaymentDestination.BitcoinAddress(mainnetAddress, amountSat = 10_000),
            PaymentDestination.from(bip21, decoded),
        )
        assertEquals(
            PaymentDestination.LightningAddress("alice@example.com"),
            PaymentDestination.from("alice@example.com", PaymentRequestDecodeResult.LightningAddress("alice@example.com")),
        )
        assertNull(PaymentDestination.from("x", PaymentRequestDecodeResult.Unrecognized))
    }
}
