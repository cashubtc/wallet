package com.cashu.me.bitchat

import com.cashu.me.bitchat.ble.ActiveClientLinkSnapshot
import com.cashu.me.bitchat.ble.BleConnectionBudgetPolicy
import com.cashu.me.bitchat.ble.ConnectDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BleConnectionBudgetPolicyTest {

    @Test
    fun `enforces client cap including pending connects, pending concurrency cap, and total link cap`() {
        var now = 1_000L
        val policy = BleConnectionBudgetPolicy(
            maxClientConnections = 4,
            maxTotalLinks = 5,
            maxPendingConnects = 2,
            clockMs = { now },
        )

        // 2 active + 2 pending = 4 (at client cap AND pending cap)
        val active2 = listOf(
            ActiveClientLinkSnapshot("AA:01", rssi = -55, connectedAtMs = 900L, lastInboundFrameMs = 950L),
            ActiveClientLinkSnapshot("AA:02", rssi = -60, connectedAtMs = 900L, lastInboundFrameMs = 950L),
        )
        assertEquals(
            ConnectDecision.Skip,
            policy.evaluateCandidate(
                candidateAddress = "AA:05",
                candidateRssi = -40,
                activeClients = active2,
                pendingClientAddresses = setOf("AA:03", "AA:04"),
                subscribedServerAddresses = emptySet(),
            ),
        )

        // 3 active + 1 pending = 4 (at client cap even though pending < 2)
        val active3 = active2 + ActiveClientLinkSnapshot("AA:03", rssi = -58, connectedAtMs = 900L, lastInboundFrameMs = 950L)
        assertEquals(
            ConnectDecision.Skip,
            policy.evaluateCandidate(
                candidateAddress = "AA:05",
                candidateRssi = -40,
                activeClients = active3,
                pendingClientAddresses = setOf("AA:04"),
                subscribedServerAddresses = emptySet(),
            ),
        )

        // 2 active clients + 3 subscribed servers = 5 unique peers (at total link cap)
        assertEquals(
            ConnectDecision.Skip,
            policy.evaluateCandidate(
                candidateAddress = "AA:99",
                candidateRssi = -40,
                activeClients = active2,
                pendingClientAddresses = emptySet(),
                subscribedServerAddresses = setOf("BB:01", "BB:02", "BB:03"),
            ),
        )

        // 2 active clients + 2 subscribed servers = 4 unique peers (< 5) -> Connect
        assertEquals(
            ConnectDecision.Connect,
            policy.evaluateCandidate(
                candidateAddress = "AA:99",
                candidateRssi = -60,
                activeClients = active2,
                pendingClientAddresses = emptySet(),
                subscribedServerAddresses = setOf("BB:01", "BB:02"),
            ),
        )
    }

    @Test
    fun `skips duplicate outbound connect when address is already active, pending, or subscribed server`() {
        val policy = BleConnectionBudgetPolicy(clockMs = { 10_000L })
        val active = listOf(ActiveClientLinkSnapshot("AA:01", -55, 5_000L, 9_000L))

        assertEquals(
            ConnectDecision.Skip,
            policy.evaluateCandidate("AA:01", -50, active, emptySet(), emptySet()),
        )
        assertEquals(
            ConnectDecision.Skip,
            policy.evaluateCandidate("AA:02", -50, active, setOf("AA:02"), emptySet()),
        )
        assertEquals(
            ConnectDecision.Skip,
            policy.evaluateCandidate("AA:03", -50, active, emptySet(), setOf("AA:03")),
        )
        assertEquals(
            ConnectDecision.Connect,
            policy.evaluateCandidate("AA:04", -50, active, emptySet(), setOf("AA:03")),
        )
    }

    @Test
    fun `exponential backoff grows 4s to 8s to 16s to 30s cap and resets on success`() {
        var now = 10_000L
        val policy = BleConnectionBudgetPolicy(
            initialBackoffMs = 4_000L,
            maxBackoffMs = 30_000L,
            clockMs = { now },
        )

        // Initial attempt sets 4s cooldown
        policy.recordAttemptStarted("AA:11")
        now += 3_999L
        assertEquals(ConnectDecision.Skip, policy.evaluateCandidate("AA:11", -50, emptyList(), emptySet(), emptySet()))
        now += 1L
        assertEquals(ConnectDecision.Connect, policy.evaluateCandidate("AA:11", -50, emptyList(), emptySet(), emptySet()))

        // Failure #1 -> 8s backoff
        policy.recordPreActivationFailure("AA:11")
        now += 7_999L
        assertEquals(ConnectDecision.Skip, policy.evaluateCandidate("AA:11", -50, emptyList(), emptySet(), emptySet()))
        now += 1L
        assertEquals(ConnectDecision.Connect, policy.evaluateCandidate("AA:11", -50, emptyList(), emptySet(), emptySet()))

        // Failure #2 -> 16s backoff
        policy.recordPreActivationFailure("AA:11")
        now += 15_999L
        assertEquals(ConnectDecision.Skip, policy.evaluateCandidate("AA:11", -50, emptyList(), emptySet(), emptySet()))
        now += 1L
        assertEquals(ConnectDecision.Connect, policy.evaluateCandidate("AA:11", -50, emptyList(), emptySet(), emptySet()))

        // Failure #3 -> capped at 30s
        policy.recordPreActivationFailure("AA:11")
        now += 29_999L
        assertEquals(ConnectDecision.Skip, policy.evaluateCandidate("AA:11", -50, emptyList(), emptySet(), emptySet()))
        now += 1L
        assertEquals(ConnectDecision.Connect, policy.evaluateCandidate("AA:11", -50, emptyList(), emptySet(), emptySet()))

        // Successful connection clears backoff immediately
        policy.recordPreActivationFailure("AA:11")
        policy.recordConnected("AA:11")
        assertEquals(ConnectDecision.Connect, policy.evaluateCandidate("AA:11", -50, emptyList(), emptySet(), emptySet()))
    }

    @Test
    fun `evicts zombie zero-traffic link or weaker idle link when at capacity`() {
        var now = 40_000L
        val policy = BleConnectionBudgetPolicy(
            maxClientConnections = 2,
            maxTotalLinks = 4,
            zombieNoTrafficMs = 15_000L,
            idleEvictGraceMs = 12_000L,
            rssiEvictMarginDbm = 8,
            clockMs = { now },
        )

        // Priority 1: evict oldest zombie link (>15s with 0 inbound frames)
        val linksWithZombie = listOf(
            ActiveClientLinkSnapshot("AA:LIVE", rssi = -50, connectedAtMs = 10_000L, lastInboundFrameMs = 39_000L),
            ActiveClientLinkSnapshot("AA:ZOMBIE", rssi = -45, connectedAtMs = 20_000L, lastInboundFrameMs = null),
        )
        assertEquals(
            ConnectDecision.EvictAndConnect("AA:ZOMBIE"),
            policy.evaluateCandidate("AA:NEW", -70, linksWithZombie, emptySet(), emptySet()),
        )

        // Priority 2: no zombies, all had traffic; evict weaker idle link (>12s idle, >= +8 dBm weaker)
        val linksWithWeakIdle = listOf(
            ActiveClientLinkSnapshot("AA:ACTIVE", rssi = -80, connectedAtMs = 10_000L, lastInboundFrameMs = 38_000L),
            ActiveClientLinkSnapshot("AA:IDLE_WEAK", rssi = -75, connectedAtMs = 10_000L, lastInboundFrameMs = 20_000L),
        )
        // Candidate at -70 is only +5 dBm stronger than -75 -> Skip
        assertEquals(
            ConnectDecision.Skip,
            policy.evaluateCandidate("AA:NEW", -70, linksWithWeakIdle, emptySet(), emptySet()),
        )
        // Candidate at -65 is +10 dBm stronger than -75 -> evicts AA:IDLE_WEAK (never AA:ACTIVE!)
        assertEquals(
            ConnectDecision.EvictAndConnect("AA:IDLE_WEAK"),
            policy.evaluateCandidate("AA:NEW", -65, linksWithWeakIdle, emptySet(), emptySet()),
        )
    }

    @Test
    fun `scan retry backoff is bounded and resets on healthy scan`() {
        val policy = BleConnectionBudgetPolicy(
            maxScanRetryAttempts = 3,
            initialScanRetryDelayMs = 2_000L,
        )

        assertEquals(2_000L, policy.nextScanRetryDelayMs())
        assertEquals(4_000L, policy.nextScanRetryDelayMs())
        assertEquals(8_000L, policy.nextScanRetryDelayMs())
        assertNull(policy.nextScanRetryDelayMs())

        policy.recordScanHealthy()
        assertEquals(2_000L, policy.nextScanRetryDelayMs())
    }
}
