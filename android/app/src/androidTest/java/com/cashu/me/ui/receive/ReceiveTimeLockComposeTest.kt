package com.cashu.me.ui.receive

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.TimeLock
import com.cashu.me.Models.TokenInfo
import com.cashu.me.ui.setCashuContent
import java.util.Base64
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Time-locked ecash read from real tokens by CDK, and its receive rows (iOS
 * `TimeLockTests` parity: the JVM unit tests cover the rules on CDK's
 * spending-condition records; these check CDK's decoding feeds them).
 */
@RunWith(AndroidJUnit4::class)
class ReceiveTimeLockComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = 1_800_000_000_000L

    @Test
    fun cdkDecodingFeedsTheTimeLockRules() {
        assertEquals(TimeLock.None, lock(token(plain = true)))
        // A lock that never runs out.
        assertEquals(TimeLock.None, lock(token()))
        val locktime = now / 1_000 + 3 * 86_400
        assertEquals(
            TimeLock.Until(locktime * 1_000 + TimeLock.MintClockMarginMillis),
            lock(token(locktime = locktime)),
        )
        assertEquals(TimeLock.Open, lock(token(locktime = now / 1_000 - 3_600)))
        assertEquals(TimeLock.None, lock(token(locktime = locktime, refund = OtherKey)))
        assertEquals(TimeLock.None, lock(token(locktime = locktime), ownKey = Nobody))
    }

    @Test
    fun stillLockedShowsWhenItArrivesInsteadOfWhoItIsLockedTo() {
        compose.setCashuContent {
            Column {
                TokenInspectorRows(
                    info = TokenInfo(amount = 16, mint = "https://testnut.cashu.space", unit = "sat", memo = null, proofCount = 1),
                    fee = 0,
                    p2pkLock = P2PKLockState.Locked(targets = listOf(Nobody), claimable = false),
                    formatter = AmountFormatter(),
                    useBitcoinSymbol = false,
                    timeLock = TimeLock.Until(System.currentTimeMillis() + 3 * 86_400_000L),
                )
                TimeLockedNotice(alreadyKept = false)
            }
        }

        compose.onNodeWithText("Arrives").assertIsDisplayed()
        compose.onNodeWithText("Locked until it arrives").assertIsDisplayed()
        compose.onNodeWithText("Locked to").assertDoesNotExist()
        compose.onNodeWithText("Unclaimable · Key unavailable").assertDoesNotExist()
    }

    private fun lock(token: String, ownKey: String? = null): TimeLock =
        TimeLock.of(token, nowEpochMillis = now, isOwnKey = { it == ownKey })

    private fun token(locktime: Long? = null, refund: String? = null, plain: Boolean = false): String {
        val secret = if (plain) {
            "407915bc212be61a77e3e6d2aeb4c727980bda51cd06a6afc29e2861768a7837"
        } else {
            val tags = buildJsonArray {
                if (locktime != null) add(buildJsonArray { add("locktime"); add(locktime.toString()) })
                if (refund != null) add(buildJsonArray { add("refund"); add(refund) })
            }
            buildJsonArray {
                add("P2PK")
                add(
                    buildJsonObject {
                        put("nonce", "5d11913ee0f92fefdc82a6764fd2457a")
                        put("data", Nobody)
                        put("tags", tags)
                    },
                )
            }.toString()
        }
        val proof = buildJsonObject {
            put("amount", 16)
            put("id", "009a1f293253e41e")
            put("secret", secret)
            put("C", OtherKey)
        }
        val json = buildJsonObject {
            put(
                "token",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("mint", "https://testnut.cashu.space")
                            put("proofs", buildJsonArray { add(proof) })
                        },
                    )
                },
            )
            put("unit", "sat")
        }
        return "cashuA" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(json.toString().toByteArray(Charsets.UTF_8))
    }

    private companion object {
        /** hash_to_curve of a phrase: a point whose private key nobody knows (the key magical.cash locks to). */
        const val Nobody = "02f0f27f710c79ade73873120146fe0b4c9a32dd34895f6571905470d59246c730"

        /** secp256k1's generator: any other valid point, standing in for a key of our own or a refund key. */
        const val OtherKey = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    }
}
