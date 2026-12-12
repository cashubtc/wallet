package com.cashu.me.Core.Rails

import com.cashu.me.Core.BitcoinAddressChain
import com.cashu.me.Core.BitcoinAddressValidator
import com.cashu.me.Core.PrivacyPreferences
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.Core.Rails.Onchain.OnchainMintNetworkDetector
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainRailActivation
import com.cashu.me.Core.SettingsState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-direction privacy preferences and their migration (§1 "Remembered
 * preference, per direction"), and the per-mint network cache (§1 "Network").
 */
class PrivacyPreferenceAndDetectionTest {

    @Test
    fun `each direction is stored on its own, private unless it says standard`() {
        assertEquals("private", PrivacyPreferences.encode(PaymentPrivacy.Private))
        assertEquals("standard", PrivacyPreferences.encode(PaymentPrivacy.Standard))
        assertEquals(PaymentPrivacy.Standard, PrivacyPreferences.decode("standard"))
        assertEquals(PaymentPrivacy.Private, PrivacyPreferences.decode("private"))
        // Nothing stored (a fresh install) or anything unknown reads private.
        assertEquals(PaymentPrivacy.Private, PrivacyPreferences.decode(null))
        assertEquals(PaymentPrivacy.Private, PrivacyPreferences.decode("garbage"))
        assertEquals(PaymentPrivacy.Private, SettingsState().sendPrivacyPreference)
        assertEquals(PaymentPrivacy.Private, SettingsState().receivePrivacyPreference)
        assertNotEquals(StorageKeys.settingsSendPrivacyPreference, StorageKeys.settingsReceivePrivacyPreference)
    }

    @Test
    fun `the old shared value moves into both directions`() {
        assertEquals(
            PrivacyPreferences.Migration(send = "standard", receive = "standard"),
            PrivacyPreferences.migrate(send = null, receive = null, legacyPrivate = false),
        )
        assertEquals(
            PrivacyPreferences.Migration(send = "private", receive = "private"),
            PrivacyPreferences.migrate(send = null, receive = null, legacyPrivate = true),
        )
        // A direction already set keeps its own value.
        assertEquals(
            PrivacyPreferences.Migration(send = "private", receive = "standard"),
            PrivacyPreferences.migrate(send = "private", receive = null, legacyPrivate = false),
        )
    }

    @Test
    fun `addresses name their chain family only with a valid checksum`() {
        assertEquals(BitcoinAddressChain.Main, BitcoinAddressValidator.chain("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"))
        assertEquals(BitcoinAddressChain.Main, BitcoinAddressValidator.chain("3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy"))
        assertEquals(BitcoinAddressChain.Test, BitcoinAddressValidator.chain("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"))
        assertEquals(BitcoinAddressChain.Test, BitcoinAddressValidator.chain("mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn"))
        assertEquals(BitcoinAddressChain.Regtest, BitcoinAddressValidator.chain("bcrt1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080"))
        assertNull(BitcoinAddressValidator.chain("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t5"))
        assertNull(BitcoinAddressValidator.chain("1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN3"))
        assertNull(BitcoinAddressValidator.chain("alice@example.com"))
    }

    @Test
    fun `a detected network is cached per mint and never asked again`() = runBlocking {
        val cache = HashMap<String, String>()
        val asked = mutableListOf<String>()
        val detector = OnchainMintNetworkDetector(
            depositAddress = { mint ->
                asked += mint
                "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"
            },
            cached = { cache },
            store = { mint, network -> cache[OnchainRailActivation.mintKey(mint)] = network.raw },
        )
        val found = detector.detect(listOf("https://testnet.mint.example", "https://testnet.mint.example/", "https://mutiny.example"))
        assertEquals(
            mapOf("https://testnet.mint.example" to OnchainNetwork.Testnet, "https://mutiny.example" to OnchainNetwork.Signet),
            found,
        )
        // The same mint written two ways is one mint.
        assertEquals(listOf("https://testnet.mint.example", "https://mutiny.example"), asked)
        assertEquals("testnet", cache[OnchainRailActivation.mintKey("https://testnet.mint.example/")])
        // Cached: never asked again.
        assertTrue(detector.detect(listOf("https://mutiny.example")).isEmpty())
        assertEquals(2, asked.size)
    }

    @Test
    fun `an unreadable or invalid address caches nothing, so the mint is asked again`() = runBlocking {
        val cache = HashMap<String, String>()
        val errors = mutableListOf<Throwable>()
        var answer: () -> String = { error("offline") }
        val detector = OnchainMintNetworkDetector(
            depositAddress = { answer() },
            cached = { cache },
            store = { mint, network -> cache[OnchainRailActivation.mintKey(mint)] = network.raw },
            onError = { errors += it },
        )
        assertTrue(detector.detect(listOf("https://mint.example")).isEmpty())
        assertEquals(1, errors.size)
        answer = { "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t5" } // bad checksum
        assertTrue(detector.detect(listOf("https://mint.example")).isEmpty())
        assertTrue(cache.isEmpty())
        answer = { "BITCOIN:BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4?amount=1" }
        assertEquals(OnchainNetwork.Bitcoin, detector.detect(listOf("https://mint.example"))["https://mint.example"])
        assertEquals("bitcoin", cache[OnchainRailActivation.mintKey("https://mint.example")])
    }
}
