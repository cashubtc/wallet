package com.cashu.me.Core.Rails

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.Core.Rails.Onchain.BdkOnchainWalletService
import com.cashu.me.Core.Rails.Onchain.BdkOnchainWalletServiceFactory
import com.cashu.me.Core.Rails.Onchain.OnchainChainServer
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainSendDraft
import com.cashu.me.Core.Rails.Onchain.OnchainWalletException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real BDK wallet, in memory and offline (docs/product/onchain-wallet.md
 * §6): the BIP84 test vector, and a watch-only export with no private keys.
 * Nothing here contacts a server.
 */
@RunWith(AndroidJUnit4::class)
class BdkOnchainWalletServiceInstrumentedTest {
    private val abandonAbout = List(11) { "abandon" }.joinToString(" ") + " about"

    // Never reached: these tests make no chain requests.
    private val unusedServer = OnchainChainServer.Esplora("https://example.invalid/api")

    private fun wallet(network: OnchainNetwork) = BdkOnchainWalletServiceFactory().create(
        network = network,
        server = unusedServer,
        databaseFile = null,
        mnemonic = { abandonAbout },
    ) as BdkOnchainWalletService

    @Test
    fun bip84TestVectorMatches() = runBlocking {
        val service = wallet(OnchainNetwork.Bitcoin)
        try {
            // A new wallet has never seen the chain, so it full scans first.
            assertTrue(service.open())
            assertEquals("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", service.peekAddress(change = false, index = 0))
            assertEquals("bc1q8c6fshw2dlwun7ekn9qwf37cu2rn755upcp6el", service.peekAddress(change = true, index = 0))
            // The next unused receive address is the first one.
            assertEquals("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", service.nextReceiveAddress())
        } finally {
            service.close()
        }
    }

    @Test
    fun testNetworksUseCoinTypeOne() = runBlocking {
        val service = wallet(OnchainNetwork.Signet)
        try {
            service.open()
            val address = service.nextReceiveAddress()
            assertTrue(address, address.startsWith("tb1q"))
            assertTrue(service.publicDescriptors().external.contains("/84'/1'/0'"))
        } finally {
            service.close()
        }
    }

    @Test
    fun descriptorExportHasNoPrivateKeyMaterial() = runBlocking {
        val service = wallet(OnchainNetwork.Bitcoin)
        try {
            service.open()
            val descriptors = service.publicDescriptors()
            listOf(descriptors.external, descriptors.change).forEach { descriptor ->
                assertFalse(descriptor, descriptor.contains("prv"))
                assertTrue(descriptor, descriptor.startsWith("wpkh("))
                assertTrue(descriptor, descriptor.contains("xpub"))
            }
            assertTrue(descriptors.external.contains("/0/*"))
            assertTrue(descriptors.change.contains("/1/*"))
        } finally {
            service.close()
        }
    }

    @Test
    fun addressesAreCheckedAgainstTheNetwork() = runBlocking {
        val service = wallet(OnchainNetwork.Bitcoin)
        try {
            service.open()
            assertTrue(service.isValidAddress("bc1q8c6fshw2dlwun7ekn9qwf37cu2rn755upcp6el"))
            assertFalse(service.isValidAddress("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"))
            assertFalse(service.isValidAddress("not an address"))
        } finally {
            service.close()
        }
    }

    @Test
    fun anEmptyWalletReportsTheShortfall() = runBlocking {
        val service = wallet(OnchainNetwork.Bitcoin)
        try {
            service.open()
            assertEquals(0L, service.balance().totalSat)
            assertTrue(service.transactions().isEmpty())
            try {
                service.preview(
                    OnchainSendDraft(
                        address = "bc1q8c6fshw2dlwun7ekn9qwf37cu2rn755upcp6el",
                        amountSat = 10_000,
                        sendMax = false,
                        feeRateSatPerVb = 2.0,
                    ),
                )
                fail("an empty wallet can't pay")
            } catch (shortfall: OnchainWalletException.InsufficientFunds) {
                assertEquals(0L, shortfall.availableSat)
            }
        } finally {
            service.close()
        }
    }
}
