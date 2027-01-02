package com.cashu.me.format

import com.cashu.me.settings.SettingsState
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceServiceTest {
    @Test
    fun staleUsdResponseCannotOverwriteNewerEurPrice() = runBlocking {
        val settings = FakePriceSettings(priceEnabled = true, priceCurrencyCode = "USD")
        val fetcher = ControlledPriceFetcher()
        val service = PriceService(
            settingsStore = settings,
            priceFetcher = fetcher::fetch,
            nowEpochMillis = { 1_234L },
            scope = this,
            enableAutoRefresh = false,
        )

        val usdRequest = async { service.refreshBitcoinPrice() }
        assertEquals("USD", fetcher.started.receive())
        settings.priceCurrencyCode = "EUR"
        val eurRequest = async { service.refreshBitcoinPrice() }
        assertEquals("EUR", fetcher.started.receive())

        fetcher.complete("EUR", 90_000.0)
        assertEquals(90_000.0, requireNotNull(eurRequest.await()), 0.0)
        fetcher.complete("USD", 100_000.0)
        assertNull(usdRequest.await())

        assertEquals("EUR", service.state.value.currencyCode)
        assertEquals(90_000.0, service.state.value.btcPrice, 0.0)
        assertEquals(1_234L, service.state.value.lastUpdatedEpochMillis)
        assertEquals(90_000.0, settings.cachedPrice("EUR") ?: 0.0, 0.0)
        assertNull(settings.cachedPrice("USD"))
        assertFalse(service.state.value.isFetching)
    }

    @Test
    fun responseIsIgnoredAfterPricesAreDisabled() = runBlocking {
        val settings = FakePriceSettings(priceEnabled = true, priceCurrencyCode = "USD")
        val fetcher = ControlledPriceFetcher()
        val service = PriceService(
            settingsStore = settings,
            priceFetcher = fetcher::fetch,
            scope = this,
            enableAutoRefresh = false,
        )

        val request = async { service.refreshBitcoinPrice() }
        assertEquals("USD", fetcher.started.receive())
        settings.priceEnabled = false
        service.syncFromSettings()

        assertFalse(service.state.value.isEnabled)
        assertFalse(service.state.value.isFetching)
        fetcher.complete("USD", 100_000.0)
        assertNull(request.await())

        assertFalse(service.state.value.isEnabled)
        assertEquals(0.0, service.state.value.btcPrice, 0.0)
        assertNull(settings.cachedPrice("USD"))
    }

    @Test
    fun cachedPriceIsNotPublishedWhileFiatIsOff() {
        val settings = FakePriceSettings(priceEnabled = true, priceCurrencyCode = "USD")
        settings.setCachedPrice(100_000.0, "USD")
        settings.setCachedPriceDate(1_234L, "USD")
        val scope = CoroutineScope(SupervisorJob())
        val service = PriceService(settingsStore = settings, scope = scope, enableAutoRefresh = false)
        assertEquals(100_000.0, service.state.value.btcPrice, 0.0)

        settings.showFiatBalance = false
        service.syncFromSettings()

        assertFalse(service.state.value.isEnabled)
        assertEquals(0.0, service.state.value.btcPrice, 0.0)
        assertNull(service.state.value.lastUpdatedEpochMillis)
        // A fiat keypad preference falls back to sats once no price is published.
        assertEquals(
            AmountDisplayPrimary.Sats,
            AmountDisplayContext.of(
                SettingsState(showFiatBalance = true, amountDisplayPrimary = "fiat"),
                service.state.value,
            ).primary,
        )

        // A relaunch with fiat off starts without the cached price too.
        val relaunched = PriceService(settingsStore = settings, scope = scope, enableAutoRefresh = false)
        assertEquals(0.0, relaunched.state.value.btcPrice, 0.0)

        // Turning fiat back on shows the cached price again until a refresh.
        settings.showFiatBalance = true
        service.syncFromSettings()
        assertEquals(100_000.0, service.state.value.btcPrice, 0.0)
    }

    @Test
    fun cancellingRefreshRemainsCancellationAndClearsFetchingState() = runBlocking {
        val settings = FakePriceSettings(priceEnabled = true, priceCurrencyCode = "USD")
        val started = CompletableDeferred<Unit>()
        val service = PriceService(
            settingsStore = settings,
            priceFetcher = {
                started.complete(Unit)
                awaitCancellation()
            },
            scope = this,
            enableAutoRefresh = false,
        )

        val request = async { service.refreshBitcoinPrice() }
        started.await()
        request.cancel()
        request.join()

        assertTrue(request.isCancelled)
        assertFalse(service.state.value.isFetching)
        assertNull(service.state.value.errorMessage)
    }

    @Test(timeout = 10_000)
    fun stopAutoRefreshPausesPollingAndStartAutoRefreshResumesIdempotently() = runBlocking {
        val settings = FakePriceSettings(priceEnabled = true, priceCurrencyCode = "USD")
        val fetched = Channel<String>(Channel.UNLIMITED)
        val testScope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
        val service = PriceService(
            settingsStore = settings,
            priceFetcher = { currency ->
                fetched.trySend(currency)
                100_000.0
            },
            scope = testScope,
            enableAutoRefresh = true,
            initialRefreshDelayMillis = 10L,
            refreshIntervalMillis = 15L,
        )
        try {
            assertEquals("USD", fetched.receive())

            // Stopping is idempotent and halts periodic polling.
            service.stopAutoRefresh()
            service.stopAutoRefresh()
            while (fetched.tryReceive().isSuccess) {
                // Drain any in-flight emission that completed before cancel.
            }
            delay(50)
            assertTrue(fetched.tryReceive().isFailure)

            // Settings sync while backgrounded must not restart polling.
            service.syncFromSettings(refresh = false)
            delay(50)
            assertTrue(fetched.tryReceive().isFailure)

            // Returning to foreground resumes polling idempotently.
            service.startAutoRefresh()
            service.startAutoRefresh()
            assertEquals("USD", fetched.receive())
        } finally {
            service.stopAutoRefresh()
            testScope.cancel()
        }
    }

    private class ControlledPriceFetcher {
        val started = Channel<String>(Channel.UNLIMITED)
        private val responses = ConcurrentHashMap<String, CompletableDeferred<Double>>()

        suspend fun fetch(currency: String): Double {
            started.send(currency)
            return responses.getOrPut(currency) { CompletableDeferred() }.await()
        }

        fun complete(currency: String, price: Double) {
            responses.getOrPut(currency) { CompletableDeferred() }.complete(price)
        }
    }

    private class FakePriceSettings(
        override var priceEnabled: Boolean,
        override var priceCurrencyCode: String,
    ) : PriceSettingsStore {
        // SettingsManager writes both flags together; the fake keeps them as one.
        override var showFiatBalance: Boolean
            get() = priceEnabled
            set(value) {
                priceEnabled = value
            }
        override var bitcoinPriceCurrency: String = priceCurrencyCode
        private val prices = mutableMapOf<String, Double>()
        private val dates = mutableMapOf<String, Long>()

        override fun cachedPrice(currency: String): Double? = prices[currency]

        override fun setCachedPrice(price: Double, currency: String) {
            prices[currency] = price
        }

        override fun cachedPriceDate(currency: String): Long? = dates[currency]

        override fun setCachedPriceDate(epochMillis: Long, currency: String) {
            dates[currency] = epochMillis
        }
    }
}
