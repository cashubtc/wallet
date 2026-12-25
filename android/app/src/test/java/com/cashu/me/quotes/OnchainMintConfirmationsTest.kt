package com.cashu.me.quotes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnchainMintConfirmationsTest {
    private fun info(methods: String) = """{"name":"m","nuts":{"4":{"methods":[$methods],"disabled":false}}}"""

    @Test
    fun readsTheOnchainMethodsOptions() {
        assertEquals(
            3,
            OnchainMintConfirmations.parse(
                info("""{"method":"bolt11","unit":"sat"},{"method":"onchain","unit":"sat","options":{"confirmations":3}}"""),
            ),
        )
    }

    @Test
    fun prefersTheSatMethodAndAcceptsATopLevelField() {
        assertEquals(
            6,
            OnchainMintConfirmations.parse(
                info("""{"method":"onchain","unit":"usd","options":{"confirmations":2}},{"method":"onchain","unit":"sat","confirmations":6}"""),
            ),
        )
    }

    @Test
    fun saysNothingWhenTheMintDoesNot() {
        assertNull(OnchainMintConfirmations.parse(info("""{"method":"bolt11","unit":"sat"}""")))
        assertNull(OnchainMintConfirmations.parse(info("""{"method":"onchain","unit":"sat"}""")))
        assertNull(OnchainMintConfirmations.parse(info("""{"method":"onchain","unit":"sat","options":{"confirmations":0}}""")))
        assertNull(OnchainMintConfirmations.parse("""{"name":"m"}"""))
        assertNull(OnchainMintConfirmations.parse("not json"))
    }
}
