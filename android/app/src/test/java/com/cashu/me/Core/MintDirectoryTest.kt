package com.cashu.me.Core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.cashu.me.Models.PaymentMethodKind

class MintDirectoryTest {
    private val nuts =
        """{\"4\":{\"methods\":[{\"method\":\"bolt11\",\"unit\":\"sat\"}]},""" +
            """\"5\":{\"methods\":[{\"method\":\"bolt11\",\"unit\":\"sat\"}]},""" +
            """\"29\":{\"methods\":[\"bolt11\"]}}"""

    private fun entry(
        url: String,
        info: Boolean = true,
        updatedAt: String = "2026-12-08T10:00:00Z",
        reviews: Int = 0,
        average: Double? = null,
    ): String {
        val infoValue = if (info) "\"{\\\"name\\\":\\\"$url\\\",\\\"nuts\\\":$nuts}\"" else "null"
        return """{"id":"x","url":"$url","info":$infoValue,"name":"","updated_at":"$updatedAt",""" +
            """"review_count":$reviews,"review_avg":${average ?: "null"}}"""
    }

    private fun mints(vararg entries: String, failing: Set<String> = emptySet()): List<DiscoveredMint> {
        val page = MintDirectoryParser.page("""{"mints":[${entries.joinToString(",")}],"total":${entries.size}}""")
        return MintDirectoryParser.mints(page.mints, failing)
    }

    @Test
    fun fewReviewsDoNotOutrankManyGoodOnes() {
        val listed = mints(
            entry("https://one.example", reviews = 1, average = 5.0),
            entry("https://many.example", reviews = 31, average = 4.77),
            entry("https://unrated.example"),
            entry("https://poor.example", reviews = 6, average = 1.2),
        )

        assertEquals(
            listOf("https://many.example", "https://one.example", "https://unrated.example", "https://poor.example"),
            listed.map { it.url },
        )
        assertEquals(MintRating(4.77, 31), listed.first().rating)
        assertNull(listed[2].rating)
    }

    @Test
    fun unreachableStaleAndInsecureMintsAreDropped() {
        val listed = mints(
            entry("https://live.example"),
            entry("https://no-info.example", info = false),
            entry("https://stale.example", updatedAt = "2026-12-01T10:00:00Z"),
            entry("http://plain.example"),
        )

        assertEquals(listOf("https://live.example"), listed.map { it.url })
        assertEquals(listOf(PaymentMethodKind.Bolt11), listed.single().info.supportedMintMethods)
    }

    @Test
    fun recommendationsNeedReviewsAndPassingAudits() {
        val listed = mints(
            entry("https://best.example", reviews = 31, average = 4.8),
            entry("https://failing.example", reviews = 20, average = 4.9),
            entry("https://few.example", reviews = 2, average = 5.0),
            entry("https://low.example", reviews = 10, average = 3.4),
            entry("https://good.example", reviews = 5, average = 4.4),
            failing = setOf("https://failing.example"),
        )

        assertEquals(
            listOf("https://best.example", "https://good.example"),
            MintDirectoryParser.recommendations(listed).map { it.url },
        )
        assertTrue(listed.first { it.url == "https://failing.example" }.auditFailing)
    }

    @Test
    fun failingAuditsReadOnlyErrorStates() {
        val body = """[{"url":"https://ok.example","state":"OK"},""" +
            """{"url":"https://warn.example","state":"WARN"},""" +
            """{"url":"https://Down.example/","state":"ERROR"}]"""

        assertEquals(setOf("https://down.example"), MintDirectoryParser.failingAudits(body))
    }

    @Test
    fun unreachableDirectoryFallsBackToTheBundledShortlist() = runBlocking {
        val directory = MintDirectory(source = { error("offline") })

        directory.loadRecommendations()

        assertEquals(MintDirectory.FallbackRecommendations, directory.recommendations.value)
    }

    @Test
    fun discoveryFallsBackToNostrOnlyWhenTheDirectoryFails() = runBlocking {
        val settings = object : MintDiscoverySettings {
            override val useWebsockets = false
            override val nostrRelays = emptyList<String>()
        }
        val live = listOf(DiscoveredMint(com.cashu.me.Models.MintInfo("https://live.example", "Live")))

        val listing = MintDiscoveryManager(settings, MintDirectory(source = { live }))
        assertEquals(live, listing.discoverMints())
        assertEquals(false, listing.state.value.usedNostrFallback)

        val failing = MintDiscoveryManager(settings, MintDirectory(source = { error("offline") }))
        assertEquals(emptyList<DiscoveredMint>(), failing.discoverMints())
        assertTrue(failing.state.value.usedNostrFallback)
        assertTrue(failing.state.value.hasCompletedDiscovery)
    }
}
