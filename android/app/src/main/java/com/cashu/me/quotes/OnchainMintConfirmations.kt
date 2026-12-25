package com.cashu.me.quotes

import com.cashu.me.diagnostics.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

/**
 * How many confirmations a mint waits for before it credits an on-chain
 * deposit, as it publishes in NUT-04 (`options.confirmations` on its onchain
 * method). CDK's mint info does not carry the field, so it is read from
 * `/v1/info` directly (iOS `OnchainMintConfirmations` parity).
 */
object OnchainMintConfirmations {
    private val json = Json { ignoreUnknownKeys = true }

    /** Null when the mint does not say, or the body is not mint info. */
    fun parse(infoJson: String): Int? = runCatching {
        val methods = json.parseToJsonElement(infoJson).jsonObject["nuts"]?.jsonObject
            ?.get("4")?.jsonObject?.get("methods")?.jsonArray.orEmpty()
            .mapNotNull { runCatching { it.jsonObject }.getOrNull() }
            .filter { it.string("method") == "onchain" }
        val method = methods.firstOrNull { it.string("unit")?.lowercase() == "sat" } ?: methods.firstOrNull()
        val confirmations = method?.let {
            (it["options"] as? JsonObject)?.get("confirmations") ?: it["confirmations"]
        }
        confirmations?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
    }.getOrNull()

    suspend fun fetch(mintUrl: String): Int? = withContext(Dispatchers.IO) {
        val connection = runCatching {
            URL("${mintUrl.trimEnd('/')}/v1/info").openConnection() as HttpURLConnection
        }.getOrNull() ?: return@withContext null
        connection.requestMethod = "GET"
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        try {
            if (connection.responseCode !in 200..299) return@withContext null
            parse(connection.inputStream.bufferedReader().use { it.readText() })
        } catch (error: Throwable) {
            AppLogger.wallet.error("Failed to read on-chain confirmations for $mintUrl", error)
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
}
