package com.cashu.me.bitchat.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Schedules delayed retries for small idempotent control messages (e.g. `CASHU_PAYMENT_RECEIPT`,
 * `CASHU_PAYMENT_CANCEL`) after the initial synchronous transmission.
 *
 * Because Android BLE writes (`WRITE_TYPE_NO_RESPONSE`) and notifications (`confirm = false`)
 * are unacknowledged at the application layer, sending fresh retries spaced apart lets both
 * direct links and intermediate mesh relays deliver the message if the first attempt dropped.
 */
internal class RetryingPacketSender(
    private val scope: CoroutineScope,
    private val retryCount: Int = 2,
    private val retryDelayMs: Long = 350L,
) {
    private val jobs = ConcurrentHashMap<String, Job>()

    fun scheduleRetries(
        key: String,
        sendRetry: () -> Unit,
    ) {
        jobs.remove(key)?.cancel()
        if (retryCount <= 0) return
        lateinit var job: Job
        job = scope.launch {
            try {
                for (attempt in 0 until retryCount) {
                    delay(retryDelayMs)
                    if (!isActive) break
                    sendRetry()
                }
            } finally {
                jobs.remove(key, job)
            }
        }
        jobs[key] = job
    }

    fun cancel(key: String) {
        jobs.remove(key)?.cancel()
    }

    fun cancelAll() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }
}
