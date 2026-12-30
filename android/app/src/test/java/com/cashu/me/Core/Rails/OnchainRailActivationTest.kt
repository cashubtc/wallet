package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Onchain.OnchainChainServer
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainRailActivation
import com.cashu.me.Core.Rails.Onchain.OnchainRailActivation.Reason
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnchainRailActivationTest {
    private val lightningMint = MintInfo(
        url = "https://mint.example",
        supportedMintMethods = listOf(PaymentMethodKind.Bolt11),
        supportedMeltMethods = listOf(PaymentMethodKind.Bolt11),
    )
    private val signetOnchainMint = MintInfo(
        url = "https://onchain.cashudevkit.org",
        supportedMintMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Onchain),
        supportedMeltMethods = listOf(PaymentMethodKind.Onchain),
    )

    /** What each fixture mint's deposit address said (§1 "Network"). */
    private val detected = mapOf(
        "https://onchain.cashudevkit.org" to OnchainNetwork.Signet,
        "https://mint.example" to OnchainNetwork.Bitcoin,
        "http://regtest.local:3338" to OnchainNetwork.Regtest,
    )

    private fun decide(
        mints: List<MintInfo>,
        ready: Boolean = true,
        savingsEnabled: Boolean? = null,
        onByDefault: Boolean = true,
        networks: Map<String, OnchainNetwork> = detected,
        override: OnchainNetwork? = null,
        defaultNetwork: OnchainNetwork = OnchainNetwork.Bitcoin,
        forced: OnchainNetwork? = null,
        retained: Set<OnchainNetwork> = emptySet(),
        servers: Map<OnchainNetwork, OnchainChainServer> = emptyMap(),
        funded: Set<OnchainNetwork> = emptySet(),
    ) = OnchainRailActivation.decide(
        OnchainRailActivation.Input(
            walletReady = ready,
            savingsEnabled = savingsEnabled,
            savingsOnByDefault = onByDefault,
            mints = mints,
            mintNetworks = networks.mapKeys { OnchainRailActivation.mintKey(it.key) },
            networkOverride = override,
            defaultNetwork = defaultNetwork,
            debugForcedNetwork = forced,
            retainedNetworks = retained,
            customServers = servers,
            fundedNetworks = funded,
        ),
    )

    @Test
    fun `a fresh install without an on-chain mint has Savings on mainnet`() {
        val decision = decide(listOf(lightningMint))
        assertTrue(decision.isAvailable)
        assertEquals(Reason.DefaultOn, decision.reason)
        assertEquals(OnchainNetwork.Bitcoin, decision.network)
        assertEquals(OnchainNetwork.Bitcoin.defaultServer, decision.server)
        assertEquals(OnchainNetwork.Bitcoin, decide(emptyList()).network)
        // Debug builds keep their configurable default.
        assertEquals(OnchainNetwork.Signet, decide(emptyList(), defaultNetwork = OnchainNetwork.Signet).network)
    }

    @Test
    fun `turned off, Savings stays off`() {
        val decision = decide(listOf(lightningMint), savingsEnabled = false)
        assertFalse(decision.isAvailable)
        assertEquals(Reason.Disabled, decision.reason)
        // No network means no wallet opens and no server is contacted.
        assertNull(decision.network)
        assertNull(decision.server)
        // History alone doesn't keep it on.
        assertFalse(decide(emptyList(), savingsEnabled = false, retained = setOf(OnchainNetwork.Bitcoin)).isAvailable)
    }

    @Test
    fun `turned off but funded, Savings stays on`() {
        val decision = decide(emptyList(), savingsEnabled = false, funded = setOf(OnchainNetwork.Bitcoin))
        assertTrue(decision.isAvailable)
        assertEquals(Reason.RetainedFunds, decision.reason)
        assertEquals(OnchainNetwork.Bitcoin, decision.network)
    }

    @Test
    fun `a Cashu-only wallet has no on-chain rail when tests start Savings off`() {
        val decision = decide(listOf(lightningMint), onByDefault = false)
        assertFalse(decision.isAvailable)
        assertEquals(Reason.NoOnchainMint, decision.reason)
        assertNull(decision.network)
        assertNull(decision.server)
        assertEquals(Reason.UserEnabled, decide(emptyList(), savingsEnabled = true, onByDefault = false).reason)
        assertEquals(Reason.OnchainMint, decide(listOf(signetOnchainMint), onByDefault = false).reason)
    }

    @Test
    fun `a mint that advertises onchain turns the rail on for its network`() {
        val decision = decide(listOf(lightningMint, signetOnchainMint))
        assertTrue(decision.isAvailable)
        assertEquals(Reason.OnchainMint, decision.reason)
        assertEquals(OnchainNetwork.Signet, decision.network)
        assertEquals(OnchainChainServer.Esplora("https://mutinynet.com/api"), decision.server)
    }

    @Test
    fun `onchain as a melt method alone also counts`() {
        val meltOnly = MintInfo(url = "https://mint.example", supportedMeltMethods = listOf(PaymentMethodKind.Onchain))
        assertTrue(decide(listOf(meltOnly)).isAvailable)
        assertEquals(OnchainNetwork.Bitcoin, decide(listOf(meltOnly)).network)
    }

    @Test
    fun `mints never fetched are not on-chain mints`() {
        assertFalse(decide(listOf(MintInfo(url = "https://mint.example")), onByDefault = false).isAvailable)
        assertEquals(Reason.DefaultOn, decide(listOf(MintInfo(url = "https://mint.example"))).reason)
    }

    @Test
    fun `nothing activates before the wallet is ready`() {
        val decision = decide(listOf(signetOnchainMint), ready = false)
        assertFalse(decision.isAvailable)
        assertEquals(Reason.WalletNotReady, decision.reason)
    }

    @Test
    fun `the user's network override wins over the mint's`() {
        val decision = decide(listOf(signetOnchainMint), override = OnchainNetwork.Testnet)
        assertEquals(OnchainNetwork.Testnet, decision.network)
        assertEquals(OnchainChainServer.Esplora("https://mempool.space/testnet/api"), decision.server)
    }

    @Test
    fun `funds stay visible after the on-chain mint is removed`() {
        val decision = decide(listOf(lightningMint), retained = setOf(OnchainNetwork.Signet))
        assertTrue(decision.isAvailable)
        assertEquals(Reason.RetainedFunds, decision.reason)
        assertEquals(OnchainNetwork.Signet, decision.network)
    }

    @Test
    fun `enable savings turns on Bitcoin mainnet by default without an on-chain mint`() {
        val decision = decide(listOf(lightningMint), savingsEnabled = true)
        assertTrue(decision.isAvailable)
        assertEquals(Reason.UserEnabled, decision.reason)
        assertEquals(OnchainNetwork.Bitcoin, decision.network)
        assertEquals(OnchainNetwork.Bitcoin.defaultServer, decision.server)
    }

    @Test
    fun `enable savings respects developer default network and debug override`() {
        val devDefault = decide(emptyList(), savingsEnabled = true, defaultNetwork = OnchainNetwork.Signet)
        assertTrue(devDefault.isAvailable)
        assertEquals(Reason.UserEnabled, devDefault.reason)
        assertEquals(OnchainNetwork.Signet, devDefault.network)

        val devOverride = decide(emptyList(), savingsEnabled = true, override = OnchainNetwork.Testnet)
        assertTrue(devOverride.isAvailable)
        assertEquals(Reason.UserEnabled, devOverride.reason)
        assertEquals(OnchainNetwork.Testnet, devOverride.network)
    }

    @Test
    fun `disabling savings turns it off when empty, but never hides funds`() {
        val disabled = decide(listOf(signetOnchainMint), savingsEnabled = false)
        assertFalse(disabled.isAvailable)
        assertEquals(Reason.Disabled, disabled.reason)

        val funded = decide(
            listOf(signetOnchainMint),
            savingsEnabled = false,
            funded = setOf(OnchainNetwork.Bitcoin),
        )
        assertTrue(funded.isAvailable)
        assertEquals(Reason.RetainedFunds, funded.reason)
        assertEquals(OnchainNetwork.Bitcoin, funded.network)
    }

    @Test
    fun `debug launch forcing wins and needs no mint`() {
        val decision = decide(emptyList(), forced = OnchainNetwork.Signet)
        assertTrue(decision.isAvailable)
        assertEquals(Reason.DebugForced, decision.reason)
        assertEquals(OnchainChainServer.Esplora("https://mutinynet.com/api"), decision.server)
    }

    @Test
    fun `a custom server replaces the default for its network only`() {
        val custom = OnchainChainServer.Electrum("ssl://electrum.example:50002")
        val decision = decide(listOf(signetOnchainMint), servers = mapOf(OnchainNetwork.Signet to custom))
        assertEquals(custom, decision.server)
        val other = decide(listOf(signetOnchainMint), servers = mapOf(OnchainNetwork.Bitcoin to custom))
        assertEquals(OnchainNetwork.Signet.defaultServer, other.server)
    }

    @Test
    fun `regtest has no default server`() {
        val regtestMint = signetOnchainMint.copy(url = "http://regtest.local:3338")
        val decision = decide(listOf(regtestMint))
        assertTrue(decision.isAvailable)
        assertEquals(OnchainNetwork.Regtest, decision.network)
        assertNull(decision.server)
    }

    @Test
    fun `a mint on another network never hides coins the wallet holds`() {
        // Coins on signet; the only on-chain mint is a mainnet one.
        val mainnetMint = signetOnchainMint.copy(url = "https://mint.example")
        val decision = decide(listOf(mainnetMint), retained = setOf(OnchainNetwork.Signet), funded = setOf(OnchainNetwork.Signet))
        assertTrue(decision.isAvailable)
        assertEquals(OnchainNetwork.Signet, decision.network)
        assertEquals(Reason.RetainedFunds, decision.reason)
        // Once those coins are spent, the mint's network takes over.
        val emptied = decide(listOf(mainnetMint), retained = setOf(OnchainNetwork.Signet))
        assertEquals(OnchainNetwork.Bitcoin, emptied.network)
        assertEquals(Reason.OnchainMint, emptied.reason)
    }

    @Test
    fun `a held mint on a funded network is preferred`() {
        val mainnetMint = signetOnchainMint.copy(url = "https://mint.example")
        val decision = decide(
            listOf(mainnetMint, signetOnchainMint),
            funded = setOf(OnchainNetwork.Signet),
        )
        assertEquals(OnchainNetwork.Signet, decision.network)
        assertEquals(Reason.OnchainMint, decision.reason)
    }

    @Test
    fun `the user's override still wins over funds elsewhere`() {
        val decision = decide(listOf(signetOnchainMint), override = OnchainNetwork.Testnet, funded = setOf(OnchainNetwork.Bitcoin))
        assertEquals(OnchainNetwork.Testnet, decision.network)
    }

    @Test
    fun `without a mint, a funded network comes before one with only history`() {
        val decision = decide(
            listOf(lightningMint),
            retained = setOf(OnchainNetwork.Bitcoin, OnchainNetwork.Signet),
            funded = setOf(OnchainNetwork.Signet),
        )
        assertEquals(OnchainNetwork.Signet, decision.network)
    }

    @Test
    fun `an on-chain mint whose network isn't known yet doesn't set the network`() {
        // On by default: the default network until the mint's is read.
        val byDefault = decide(listOf(signetOnchainMint), networks = emptyMap())
        assertEquals(Reason.DefaultOn, byDefault.reason)
        assertEquals(OnchainNetwork.Bitcoin, byDefault.network)

        val decision = decide(listOf(signetOnchainMint), networks = emptyMap(), onByDefault = false)
        assertFalse(decision.isAvailable)
        assertEquals(Reason.DetectingNetwork, decision.reason)
        assertNull(decision.network)
        assertNull(decision.server)
    }

    @Test
    fun `the hostname never decides the network`() {
        // A local mint that settles on mainnet is mainnet, whatever its host.
        val local = signetOnchainMint.copy(url = "http://127.0.0.1:3338")
        val decision = decide(listOf(local), networks = mapOf("http://127.0.0.1:3338/" to OnchainNetwork.Bitcoin))
        assertEquals(OnchainNetwork.Bitcoin, decision.network)
        // And a "signet" host with a mainnet address is mainnet.
        val signetNamed = signetOnchainMint.copy(url = "https://signet.mint.example")
        assertEquals(
            OnchainNetwork.Bitcoin,
            decide(listOf(signetNamed), networks = mapOf(signetNamed.url to OnchainNetwork.Bitcoin)).network,
        )
    }

    @Test
    fun `only detected mints count when several are held`() {
        val undetected = signetOnchainMint.copy(url = "https://undetected.example")
        val decision = decide(listOf(undetected, signetOnchainMint))
        assertEquals(OnchainNetwork.Signet, decision.network)
        assertEquals(Reason.OnchainMint, decision.reason)
    }

    @Test
    fun `the override and funds still apply while the network is being read`() {
        assertEquals(
            OnchainNetwork.Testnet,
            decide(listOf(signetOnchainMint), networks = emptyMap(), override = OnchainNetwork.Testnet).network,
        )
        val funded = decide(listOf(signetOnchainMint), networks = emptyMap(), funded = setOf(OnchainNetwork.Bitcoin))
        assertEquals(OnchainNetwork.Bitcoin, funded.network)
        assertEquals(Reason.RetainedFunds, funded.reason)
    }
}
