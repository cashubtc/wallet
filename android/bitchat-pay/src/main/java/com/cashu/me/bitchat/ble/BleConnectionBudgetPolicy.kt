package com.cashu.me.bitchat.ble

/**
 * Snapshot of an active GATT client link used for budget & zombie-eviction decisions.
 */
internal data class ActiveClientLinkSnapshot(
    val address: String,
    val rssi: Int?,
    val connectedAtMs: Long,
    val lastInboundFrameMs: Long?,
) {
    val hasInboundTraffic: Boolean get() = lastInboundFrameMs != null
}

/**
 * Decision returned by [BleConnectionBudgetPolicy.evaluateCandidate] when a bitchat
 * BLE advertiser is discovered during scanning.
 */
internal sealed interface ConnectDecision {
    data object Skip : ConnectDecision
    data object Connect : ConnectDecision
    data class EvictAndConnect(val victimAddress: String) : ConnectDecision
}

/**
 * Pure, thread-safe BLE GATT connection budget, exponential backoff, zombie eviction,
 * and scan-retry policy designed to respect Android's system-wide 8-slot
 * `GATT_MAX_PHY_CHANNEL` ceiling while leaving headroom for inbound GATT connections,
 * background bitchat, and system BLE peripherals.
 */
internal class BleConnectionBudgetPolicy(
    val maxClientConnections: Int = DEFAULT_MAX_CLIENT_CONNECTIONS,
    val maxTotalLinks: Int = DEFAULT_MAX_TOTAL_LINKS,
    val maxPendingConnects: Int = DEFAULT_MAX_PENDING_CONNECTS,
    private val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    private val zombieNoTrafficMs: Long = DEFAULT_ZOMBIE_NO_TRAFFIC_MS,
    private val idleEvictGraceMs: Long = DEFAULT_IDLE_EVICT_GRACE_MS,
    private val rssiEvictMarginDbm: Int = DEFAULT_RSSI_EVICT_MARGIN_DBM,
    private val maxScanRetryAttempts: Int = DEFAULT_MAX_SCAN_RETRY_ATTEMPTS,
    private val initialScanRetryDelayMs: Long = DEFAULT_INITIAL_SCAN_RETRY_DELAY_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class AddressBackoff(
        val failureCount: Int,
        val lastAttemptMs: Long,
        val nextAllowedMs: Long,
    )

    private val lock = Any()
    private val backoffByAddress = LinkedHashMap<String, AddressBackoff>()
    private var scanRetryAttempt = 0

    /**
     * Evaluates whether the central scanner should initiate a GATT client connection to
     * [candidateAddress] (with [candidateRssi]) given the currently active client links,
     * in-flight pending client addresses, and subscribed server link addresses.
     */
    fun evaluateCandidate(
        candidateAddress: String,
        candidateRssi: Int?,
        activeClients: Collection<ActiveClientLinkSnapshot>,
        pendingClientAddresses: Set<String>,
        subscribedServerAddresses: Set<String>,
    ): ConnectDecision = synchronized(lock) {
        val now = clockMs()

        // 1. Never duplicate an existing client, pending client, or live bidirectional server link.
        if (candidateAddress in pendingClientAddresses) return ConnectDecision.Skip
        if (activeClients.any { it.address == candidateAddress }) return ConnectDecision.Skip
        if (candidateAddress in subscribedServerAddresses) return ConnectDecision.Skip

        // 2. Cap concurrent in-flight handshakes so we never storm the BT controller.
        if (pendingClientAddresses.size >= maxPendingConnects) return ConnectDecision.Skip

        // 3. Respect per-address cooldown / exponential backoff.
        val backoff = backoffByAddress[candidateAddress]
        if (backoff != null && now < backoff.nextAllowedMs) return ConnectDecision.Skip

        // 4. Enforce both client-slot and total-link budgets (counting active + pending clients).
        val effectiveClientCount = activeClients.size + pendingClientAddresses.size
        val uniquePeerAddresses = HashSet<String>(
            activeClients.size + pendingClientAddresses.size + subscribedServerAddresses.size,
        ).apply {
            activeClients.forEach { add(it.address) }
            addAll(pendingClientAddresses)
            addAll(subscribedServerAddresses)
        }
        val atClientCap = effectiveClientCount >= maxClientConnections
        val atTotalCap = uniquePeerAddresses.size >= maxTotalLinks

        if (!atClientCap && !atTotalCap) {
            return ConnectDecision.Connect
        }

        // 5. At capacity: only evict if there is a clear zombie (zero traffic) or a weaker idle
        //    client link that should make room for a meaningfully closer advertiser.
        val victim = pickEvictionVictimLocked(
            activeClients = activeClients,
            candidateRssi = candidateRssi,
            nowMs = now,
        ) ?: return ConnectDecision.Skip

        return ConnectDecision.EvictAndConnect(victim.address)
    }

    /** Records the start of a connect attempt so rapid scan callbacks don't re-fire within cooldown. */
    fun recordAttemptStarted(address: String) = synchronized(lock) {
        val now = clockMs()
        pruneBackoffIfNeededLocked(now)
        val existing = backoffByAddress[address]
        val failures = existing?.failureCount ?: 0
        val cooldown = computeBackoffMs(failures)
        backoffByAddress[address] = AddressBackoff(
            failureCount = failures,
            lastAttemptMs = now,
            nextAllowedMs = now + cooldown,
        )
    }

    /** Records a pre-activation failure (e.g., GATT 133, immediate remote status=19, setup timeout). */
    fun recordPreActivationFailure(address: String) = synchronized(lock) {
        val now = clockMs()
        pruneBackoffIfNeededLocked(now)
        val nextFailures = ((backoffByAddress[address]?.failureCount ?: 0) + 1).coerceAtMost(MAX_BACKOFF_EXPONENT)
        val cooldown = computeBackoffMs(nextFailures)
        backoffByAddress[address] = AddressBackoff(
            failureCount = nextFailures,
            lastAttemptMs = now,
            nextAllowedMs = now + cooldown,
        )
    }

    /** Resets backoff for [address] once a connection fully activates and subscribes. */
    fun recordConnected(address: String) {
        synchronized(lock) {
            backoffByAddress.remove(address)
        }
    }

    /** Returns the next bounded scan retry delay, or `null` if max scan retries are exhausted. */
    fun nextScanRetryDelayMs(): Long? = synchronized(lock) {
        if (scanRetryAttempt >= maxScanRetryAttempts) return null
        val shift = scanRetryAttempt.coerceAtMost(4)
        scanRetryAttempt++
        (initialScanRetryDelayMs shl shift).coerceAtMost(maxBackoffMs)
    }

    /** Resets scan retry backoff once a scan result arrives. */
    fun recordScanHealthy() = synchronized(lock) {
        scanRetryAttempt = 0
    }

    fun clear() = synchronized(lock) {
        backoffByAddress.clear()
        scanRetryAttempt = 0
    }

    private fun computeBackoffMs(failureCount: Int): Long {
        if (failureCount <= 0) return initialBackoffMs
        // failureCount 1 -> initialBackoffMs * 2 (8s), 2 -> 16s, 3+ -> 30s cap
        val shift = failureCount.coerceAtMost(MAX_BACKOFF_EXPONENT)
        return (initialBackoffMs shl shift).coerceAtMost(maxBackoffMs)
    }

    private fun pickEvictionVictimLocked(
        activeClients: Collection<ActiveClientLinkSnapshot>,
        candidateRssi: Int?,
        nowMs: Long,
    ): ActiveClientLinkSnapshot? {
        if (activeClients.isEmpty()) return null

        // Priority 1: Zombie client link that has been connected > zombieNoTrafficMs with 0 inbound frames.
        val zombie = activeClients
            .filter { !it.hasInboundTraffic && nowMs - it.connectedAtMs >= zombieNoTrafficMs }
            .minByOrNull { it.connectedAtMs }
        if (zombie != null) return zombie

        // Priority 2: Idle client link (no inbound frames for > idleEvictGraceMs) whose RSSI is
        // meaningfully weaker than the newly discovered advertiser.
        if (candidateRssi != null) {
            val weakestIdle = activeClients
                .filter { link ->
                    val lastActivity = link.lastInboundFrameMs ?: link.connectedAtMs
                    nowMs - lastActivity >= idleEvictGraceMs
                }
                .filter { link ->
                    val linkRssi = link.rssi ?: Int.MIN_VALUE
                    candidateRssi >= linkRssi + rssiEvictMarginDbm
                }
                .minWithOrNull(
                    compareBy<ActiveClientLinkSnapshot> { it.rssi ?: Int.MIN_VALUE }
                        .thenBy { it.lastInboundFrameMs ?: it.connectedAtMs },
                )
            if (weakestIdle != null) return weakestIdle
        }

        return null
    }

    private fun pruneBackoffIfNeededLocked(nowMs: Long) {
        if (backoffByAddress.size < MAX_BACKOFF_ENTRIES) return
        val iter = backoffByAddress.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (nowMs >= entry.value.nextAllowedMs) {
                iter.remove()
            }
        }
        while (backoffByAddress.size >= MAX_BACKOFF_ENTRIES) {
            val oldest = backoffByAddress.keys.firstOrNull() ?: break
            backoffByAddress.remove(oldest)
        }
    }

    companion object {
        const val DEFAULT_MAX_CLIENT_CONNECTIONS = 4
        const val DEFAULT_MAX_TOTAL_LINKS = 5
        const val DEFAULT_MAX_PENDING_CONNECTS = 2
        const val DEFAULT_INITIAL_BACKOFF_MS = 4_000L
        const val DEFAULT_MAX_BACKOFF_MS = 30_000L
        const val DEFAULT_ZOMBIE_NO_TRAFFIC_MS = 15_000L
        const val DEFAULT_IDLE_EVICT_GRACE_MS = 12_000L
        const val DEFAULT_RSSI_EVICT_MARGIN_DBM = 8
        const val DEFAULT_MAX_SCAN_RETRY_ATTEMPTS = 4
        const val DEFAULT_INITIAL_SCAN_RETRY_DELAY_MS = 2_000L
        private const val MAX_BACKOFF_EXPONENT = 4
        private const val MAX_BACKOFF_ENTRIES = 256
    }
}
