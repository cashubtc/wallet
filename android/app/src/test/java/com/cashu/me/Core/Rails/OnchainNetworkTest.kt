package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Onchain.OnchainChainServer
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.ServerValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnchainNetworkTest {
    @Test
    fun `the network comes from the mint's address, the host only splits test networks`() {
        // The hostname alone no longer decides: a local mint can be mainnet.
        assertEquals(
            OnchainNetwork.Bitcoin,
            OnchainNetwork.detectForMint("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", "http://127.0.0.1:3338"),
        )
        assertEquals(
            OnchainNetwork.Testnet,
            OnchainNetwork.detectForMint("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", "https://testnet.mint.example/"),
        )
        assertEquals(
            OnchainNetwork.Signet,
            OnchainNetwork.detectForMint("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", "https://onchain.cashudevkit.org"),
        )
        // An unparsable URL has no host: a test address reads as signet.
        assertEquals(OnchainNetwork.Signet, OnchainNetwork.detectForMint("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", "not a url"))
        // Test base58 prefixes are test networks too.
        assertEquals(OnchainNetwork.Signet, OnchainNetwork.detect("mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn", "mint.example"))
        assertEquals(OnchainNetwork.Testnet, OnchainNetwork.detect("2MzQwSSnBHWHqSAqtTVQ6v47XtaisrJa1Vc", "testnet.example"))
    }

    @Test
    fun `default servers per network follow the spec table`() {
        assertEquals(OnchainChainServer.Esplora("https://mempool.space/api"), OnchainNetwork.Bitcoin.defaultServer)
        assertEquals(OnchainChainServer.Esplora("https://mutinynet.com/api"), OnchainNetwork.Signet.defaultServer)
        assertEquals(OnchainChainServer.Esplora("https://mempool.space/testnet/api"), OnchainNetwork.Testnet.defaultServer)
        assertNull(OnchainNetwork.Regtest.defaultServer)
    }

    @Test
    fun `explorer links follow the network`() {
        assertEquals("https://mempool.space/tx/abc", OnchainNetwork.Bitcoin.explorerTransactionUrl("abc"))
        assertEquals("https://mutinynet.com/tx/abc", OnchainNetwork.Signet.explorerTransactionUrl("abc"))
        assertEquals("https://mempool.space/testnet/address/tb1q", OnchainNetwork.Testnet.explorerAddressUrl("tb1q"))
        assertNull(OnchainNetwork.Regtest.explorerTransactionUrl("abc"))
    }

    @Test
    fun `coin type is 0 on bitcoin and 1 elsewhere`() {
        assertEquals(0, OnchainNetwork.Bitcoin.coinType)
        OnchainNetwork.entries.filter { it != OnchainNetwork.Bitcoin }.forEach { assertEquals(1, it.coinType) }
    }

    @Test
    fun `addresses are accepted only on their own network`() {
        val mainnet = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
        val testnet = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"
        assertTrue(OnchainNetwork.Bitcoin.accepts(mainnet))
        assertTrue(OnchainNetwork.Bitcoin.accepts("bitcoin:$mainnet?amount=0.001"))
        assertTrue(OnchainNetwork.Bitcoin.accepts("1BoatSLRHtKNngkdXEeobR76b53LETtpyT"))
        assertFalse(OnchainNetwork.Bitcoin.accepts(testnet))
        assertTrue(OnchainNetwork.Signet.accepts(testnet))
        assertTrue(OnchainNetwork.Testnet.accepts(testnet))
        assertFalse(OnchainNetwork.Signet.accepts(mainnet))
        assertFalse(OnchainNetwork.Regtest.accepts(mainnet))
        assertTrue(OnchainNetwork.Regtest.accepts("bcrt1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080"))
        assertFalse(OnchainNetwork.Signet.accepts("bcrt1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080"))
        assertFalse(OnchainNetwork.Bitcoin.accepts("bc1qnotavalidaddress"))
    }

    @Test
    fun `stored network names round trip`() {
        OnchainNetwork.entries.forEach { assertEquals(it, OnchainNetwork.fromRaw(it.raw)) }
        assertNull(OnchainNetwork.fromRaw("liquid"))
        assertNull(OnchainNetwork.fromRaw(null))
    }
}

class OnchainChainServerTest {
    @Test
    fun `servers round trip through their stored form`() {
        val esplora = OnchainChainServer.Esplora("https://example.com/api")
        val electrum = OnchainChainServer.Electrum("ssl://example.com:50002")
        assertEquals(esplora, OnchainChainServer.decode(esplora.encoded()))
        assertEquals(electrum, OnchainChainServer.decode(electrum.encoded()))
        assertNull(OnchainChainServer.decode("ftp|x"))
        assertNull(OnchainChainServer.decode("esplora|"))
        assertNull(OnchainChainServer.decode(null))
    }

    @Test
    fun `esplora needs https unless cleartext is allowed`() {
        val valid = OnchainChainServer.validate(OnchainChainServer.Kind.Esplora, "https://mutinynet.com/api/", false)
        assertEquals(ServerValidation.Valid(OnchainChainServer.Esplora("https://mutinynet.com/api")), valid)
        assertTrue(OnchainChainServer.validate(OnchainChainServer.Kind.Esplora, "http://10.0.2.2:3002", false) is ServerValidation.Invalid)
        assertTrue(OnchainChainServer.validate(OnchainChainServer.Kind.Esplora, "http://10.0.2.2:3002", true) is ServerValidation.Valid)
        // A bare host gets the secure scheme.
        assertEquals(
            ServerValidation.Valid(OnchainChainServer.Esplora("https://example.com/api")),
            OnchainChainServer.validate(OnchainChainServer.Kind.Esplora, "example.com/api", false),
        )
    }

    @Test
    fun `electrum needs ssl and a port`() {
        assertTrue(OnchainChainServer.validate(OnchainChainServer.Kind.Electrum, "ssl://electrum.example:50002", false) is ServerValidation.Valid)
        assertTrue(OnchainChainServer.validate(OnchainChainServer.Kind.Electrum, "ssl://electrum.example", false) is ServerValidation.Invalid)
        assertTrue(OnchainChainServer.validate(OnchainChainServer.Kind.Electrum, "tcp://electrum.example:50001", false) is ServerValidation.Invalid)
        assertTrue(OnchainChainServer.validate(OnchainChainServer.Kind.Electrum, "https://electrum.example:50002", false) is ServerValidation.Invalid)
        assertTrue(OnchainChainServer.validate(OnchainChainServer.Kind.Electrum, " ", false) is ServerValidation.Invalid)
    }
}
