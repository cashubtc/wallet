package com.cashu.me.Core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.cashu.me.Models.TokenInfo
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelsParityTest {
    @Test
    fun walletTransactionCarriesCashuRequestIdAndDefaultsToNull() {
        val transaction = WalletTransaction(
            id = "tx1",
            amount = 21,
            type = TransactionType.Incoming,
            kind = TransactionKind.Ecash,
            dateEpochMillis = 1_000,
            status = TransactionStatus.Completed,
            cashuRequestId = "request1",
        )

        val encoded = Json.encodeToString(transaction)
        assertEquals("request1", Json.decodeFromString<WalletTransaction>(encoded).cashuRequestId)

        val legacy = """
            {
              "id":"tx2",
              "amount":21,
              "type":"Incoming",
              "kind":"Ecash",
              "dateEpochMillis":1000,
              "status":"Completed"
            }
        """.trimIndent()
        assertNull(Json.decodeFromString<WalletTransaction>(legacy).cashuRequestId)
    }

    @Test
    fun tokenInfoParseDelegatesToTokenParser() {
        assertNull(TokenInfo.parse("not-a-token"))
    }
}
