package com.cashu.me.Core

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal data class Nut18PaymentPayload(val token: String, val requestId: String?) {
    fun encoded(): String {
        require(token.startsWith("cashuB")) { "Expected a V4 Cashu token." }
        return buildJsonObject {
            requestId?.let { put("id", it) }
            put("token", token)
        }.toString()
    }

    companion object {
        fun decode(content: String): Nut18PaymentPayload {
            val fields = Json.parseToJsonElement(content).jsonObject
            fun string(key: String): String? = when (val value = fields[key]) {
                null, JsonNull -> null
                else -> {
                    require(value is JsonPrimitive && value.isString)
                    value.content
                }
            }
            val id = string("id")
            if ("token" in fields) {
                val token = requireNotNull(string("token"))
                require(token.startsWith("cashuB"))
                require(listOf("mint", "proofs", "unit", "memo").none { it in fields })
                return Nut18PaymentPayload(token, id)
            }

            // Deprecated receive-only fallback. Remove when legacy NUT-18 senders retire.
            val entry = buildJsonObject {
                put("mint", requireNotNull(string("mint")))
                put("proofs", requireNotNull(fields["proofs"]).jsonArray)
            }
            val legacy = buildJsonObject {
                put("token", JsonArray(listOf(entry)))
                put("unit", string("unit") ?: "sat")
                string("memo")?.let { put("memo", it) }
            }
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(legacy.toString().toByteArray())
            return Nut18PaymentPayload("cashuA$encoded", id)
        }
    }
}
