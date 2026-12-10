package com.cashu.me.Core

import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind

/** Community rating from NIP-87 reviews, as aggregated by the Internet Mint Finder. */
data class MintRating(val average: Double, val count: Int) {
    /**
     * Bayesian average. A handful of reviews is pulled toward the prior, so a
     * single 5★ review does not outrank thirty reviews averaging 4.8.
     */
    val score: Double
        get() = (average * count + PRIOR_MEAN * PRIOR_WEIGHT) / (count + PRIOR_WEIGHT)

    companion object {
        const val PRIOR_MEAN = 3.5
        const val PRIOR_WEIGHT = 3.0
    }
}

/**
 * A mint listed by discovery. [auditFailing] means the auditor's last swap
 * through this mint failed.
 */
data class DiscoveredMint(
    val info: MintInfo,
    val rating: MintRating? = null,
    val auditFailing: Boolean = false,
) {
    val url: String get() = info.url
}

object MintDirectoryParser {
    @Serializable
    data class Page(val mints: List<Entry>, val total: Int)

    @Serializable
    data class Entry(
        val url: String,
        val info: String? = null,
        @SerialName("updated_at") val updatedAt: String,
        @SerialName("review_count") val reviewCount: Int = 0,
        @SerialName("review_avg") val reviewAvg: Double? = null,
    )

    @Serializable
    private data class AuditEntry(val url: String, val state: String)

    /**
     * Info older than this, relative to the freshest entry, means the directory
     * has stopped reaching the mint.
     */
    val STALE_AFTER: Duration = Duration.ofDays(3)

    private val json = Json { ignoreUnknownKeys = true }

    fun page(body: String): Page = json.decodeFromString(body)

    /** Mints whose most recent audit swap failed. */
    fun failingAudits(body: String): Set<String> = runCatching {
        json.decodeFromString<List<AuditEntry>>(body)
            .filter { it.state == "ERROR" }
            .mapNotNull { canonicalDiscoveredMintUrl(it.url) }
            .toSet()
    }.getOrDefault(emptySet())

    /** Reachable HTTPS mints that advertise at least one payment method, best rated first. */
    fun mints(entries: List<Entry>, failingAudits: Set<String> = emptySet()): List<DiscoveredMint> {
        val dated = entries.mapNotNull { entry ->
            runCatching { Instant.parse(entry.updatedAt) }.getOrNull()?.let { entry to it }
        }
        val newest = dated.maxOfOrNull { it.second } ?: return emptyList()
        val seen = mutableSetOf<String>()
        return dated.mapNotNull { (entry, updatedAt) ->
            if (Duration.between(updatedAt, newest) > STALE_AFTER) return@mapNotNull null
            val url = canonicalDiscoveredMintUrl(entry.url) ?: return@mapNotNull null
            val info = entry.info?.let { MintPreviewParser.parse(url, it) } ?: return@mapNotNull null
            val hasMethods = !info.supportedMintMethods.isNullOrEmpty() ||
                !info.supportedMeltMethods.isNullOrEmpty()
            if (!hasMethods || !seen.add(url)) return@mapNotNull null
            DiscoveredMint(
                info = info,
                rating = entry.reviewAvg
                    ?.takeIf { entry.reviewCount > 0 }
                    ?.let { MintRating(it, entry.reviewCount) },
                auditFailing = url in failingAudits,
            )
        }.sortedWith(
            compareByDescending<DiscoveredMint> { it.rating?.score ?: MintRating.PRIOR_MEAN }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.info.name },
        )
    }

    /** Well reviewed mints that pass their audits and take Lightning deposits. */
    fun recommendations(mints: List<DiscoveredMint>, limit: Int = 5): List<DiscoveredMint> =
        mints.filter { mint ->
            val rating = mint.rating ?: return@filter false
            rating.count >= 3 &&
                rating.average >= 4 &&
                !mint.auditFailing &&
                mint.info.supportedMintMethods.orEmpty().contains(PaymentMethodKind.Bolt11)
        }.take(limit)
}

fun interface MintDirectorySource {
    suspend fun fetchMints(): List<DiscoveredMint>
}

/** Reads the Internet Mint Finder directory and the auditor's health states. */
class ImfMintDirectorySource(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build(),
) : MintDirectorySource {
    override suspend fun fetchMints(): List<DiscoveredMint> = coroutineScope {
        // Health is supplementary: without it the directory is still usable.
        val failingAudits = async {
            runCatching { MintDirectoryParser.failingAudits(get(AUDIT_URL)) }.getOrDefault(emptySet())
        }
        val first = MintDirectoryParser.page(get(pageUrl(0)))
        val pageSize = first.mints.size.coerceAtLeast(1)
        val pageCount = ((first.total + pageSize - 1) / pageSize).coerceAtMost(MAX_PAGES)
        val rest = (1 until pageCount)
            .map { index -> async { MintDirectoryParser.page(get(pageUrl(index))).mints } }
            .awaitAll()
        MintDirectoryParser.mints(first.mints + rest.flatten(), failingAudits.await())
    }

    private fun pageUrl(index: Int): String = DIRECTORY_URL.toHttpUrl().newBuilder()
        .addQueryParameter("sort", "RatingHigh")
        .addQueryParameter("page", index.toString())
        .build()
        .toString()

    private suspend fun get(url: String): String {
        val request = Request.Builder().url(url).header("Accept", "application/json").get().build()
        val result = CompletableDeferred<String>()
        val call = client.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.completeExceptionally(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val body = response.body?.string()
                    if (response.isSuccessful && body != null) {
                        result.complete(body)
                    } else {
                        result.completeExceptionally(IOException("HTTP ${response.code} from $url"))
                    }
                }
            }
        })
        return try {
            result.await()
        } finally {
            if (!result.isCompleted) call.cancel()
        }
    }

    private companion object {
        const val DIRECTORY_URL = "https://imf.gg/api/mints"
        const val AUDIT_URL = "https://audit.imf.gg/api/mints/?limit=500"
        const val MAX_PAGES = 10
    }
}

class MintDirectory(
    private val source: MintDirectorySource = ImfMintDirectorySource(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutableRecommendations = MutableStateFlow<List<DiscoveredMint>?>(null)

    /** The onboarding and add-mint shortlist. Null until the first load settles. */
    val recommendations: StateFlow<List<DiscoveredMint>?> = mutableRecommendations.asStateFlow()

    private val fetchLock = Mutex()
    private var cache: List<DiscoveredMint>? = null
    private var cachedAt = 0L
    @Volatile private var showingFallback = false

    suspend fun mints(refresh: Boolean = false): List<DiscoveredMint> = fetchLock.withLock {
        val cached = cache
        if (!refresh && cached != null && clock() - cachedAt < CACHE_LIFETIME_MILLIS) {
            return@withLock cached
        }
        source.fetchMints().also {
            cache = it
            cachedAt = clock()
        }
    }

    /**
     * Loads the shortlist once. A fallback list is replaced only when asked, so
     * rows never change under a user who is already choosing.
     */
    suspend fun loadRecommendations(retryingFallback: Boolean = false) {
        if (mutableRecommendations.value != null && !(showingFallback && retryingFallback)) return
        val ranked = try {
            MintDirectoryParser.recommendations(mints())
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }
        if (ranked.isNotEmpty()) {
            mutableRecommendations.value = ranked
            showingFallback = false
        } else if (mutableRecommendations.value == null) {
            mutableRecommendations.value = FallbackRecommendations
            showingFallback = true
        }
    }

    companion object {
        private const val CACHE_LIFETIME_MILLIS = 10 * 60 * 1000L

        /** Offered only when the directory cannot be reached. */
        val FallbackRecommendations = listOf(
            MintInfo("https://mint.minibits.cash/Bitcoin", "Minibits", iconUrl = "https://minibits.cash/icon-192.png"),
            MintInfo("https://mint.chorus.community", "Chorus OFF Mint", iconUrl = "https://chorus.community/apple-touch-icon.png"),
            MintInfo("https://mint.macadamia.cash", "Macadamia", iconUrl = "https://cypherbase.cc/images/logo_w256.png"),
        ).map(::DiscoveredMint)
    }
}
