package com.cashu.me.Core.CDK

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.cashudevkit.WalletSqliteDatabase

/** Issue sagas have no input proofs; all other same-mint operations retain the scan barrier. */
internal fun mintRestoreAllowed(sagas: List<String>, mintUrl: String, hasProtectedProofs: Boolean): Boolean {
    if (hasProtectedProofs) return false
    return sagas.all { raw ->
        runCatching {
            val saga = Json.parseToJsonElement(raw).jsonObject
            val mint = requireNotNull(saga["mint_url"]?.jsonPrimitive?.content)
            val kind = requireNotNull(saga["kind"]?.jsonPrimitive?.content)
            !mintRemovalUrlsMatch(mint, mintUrl) || kind == "mint"
        }.getOrDefault(false)
    }
}

/**
 * Restoring a mint rewrites its proofs, which would orphan an unclaimed send.
 * Raised when that ecash is the only thing holding the restore back, so the
 * screen can offer to manage it instead of a dead end.
 */
class MintRestoreBlockedByPendingEcash(
    val mintUrl: String,
    val unit: String,
    val operationIds: List<String>,
) : IllegalStateException("You have unclaimed ecash from this mint. Reclaim it or wait until it's claimed, then try again.")

/** `ProofState` names, kept as text so the classification runs off-device. */
private val PROTECTED_PROOF_STATES = setOf("RESERVED", "PENDING", "PENDING_SPENT")

/** The parts of a stored proof the restore barrier reads. */
internal data class MintRestoreProof(val mintUrl: String, val usedByOperation: String?, val state: String)

internal suspend fun requireSafeMintRestore(db: WalletSqliteDatabase, mintUrl: String) {
    checkMintRestore(
        db.getIncompleteSagas(),
        mintUrl,
        db.getProofs(null, null, null, null).map { MintRestoreProof(it.mintUrl.url, it.usedByOperation, it.state.name) },
    )
}

internal fun checkMintRestore(sagas: List<String>, mintUrl: String, proofs: List<MintRestoreProof>) {
    // CDK scans all units. A reservation in any unit at this mint must survive.
    // A reclaimed send leaves its inputs SPENT with the operation still set;
    // restore never stores spent proofs, so those need no protection.
    val protected = proofs.filter {
        mintRemovalUrlsMatch(it.mintUrl, mintUrl) &&
            (it.state in PROTECTED_PROOF_STATES || (it.usedByOperation != null && it.state != "SPENT"))
    }
    if (mintRestoreAllowed(sagas, mintUrl, protected.isNotEmpty())) return
    // The barrier stays either way; only the reason shown differs.
    unclaimedEcashBlock(sagas, mintUrl, protected)?.let { throw it }
    error("This mint has an interrupted send or reserved funds. Recover that payment before restoring this mint. Other mints can still be restored.")
}

/**
 * Whether the only holds at this mint are created, unclaimed tokens: every
 * same-mint saga is an issue or a `token_created` send, and every protected
 * proof is one of those sends' pending-spent inputs. Anything else, including
 * a journal entry that does not parse, keeps the generic barrier.
 */
private fun unclaimedEcashBlock(
    sagas: List<String>,
    mintUrl: String,
    protected: List<MintRestoreProof>,
): MintRestoreBlockedByPendingEcash? = runCatching {
    val sends = mutableListOf<Pair<String, String>>()
    for (raw in sagas) {
        val saga = Json.parseToJsonElement(raw).jsonObject
        if (!mintRemovalUrlsMatch(saga.getValue("mint_url").jsonPrimitive.content, mintUrl)) continue
        when (saga.getValue("kind").jsonPrimitive.content) {
            "mint" -> continue
            "send" -> Unit
            else -> return null
        }
        val state = saga.getValue("state").jsonObject
        if (state.getValue("type").jsonPrimitive.content != "send" ||
            state.getValue("state").jsonPrimitive.content != "token_created"
        ) return null
        sends += saga.getValue("id").jsonPrimitive.content to saga.getValue("unit").jsonPrimitive.content
    }
    val ids = sends.map { it.first }.distinct()
    if (ids.isEmpty()) return null
    if (protected.any { it.state != "PENDING_SPENT" || it.usedByOperation !in ids }) return null
    // Recovery opens one account; tokens in several units keep the generic copy.
    val unit = sends.map { it.second }.distinct().singleOrNull() ?: return null
    MintRestoreBlockedByPendingEcash(mintUrl, unit, ids)
}.getOrNull()

/** A seed import must scan an empty account before allocating issuance outputs. */
internal suspend fun prepareEmptyMintAccount(db: WalletSqliteDatabase, wallet: org.cashudevkit.Wallet, mintUrl: String) {
    if (db.getProofs(null, null, null, null).any { mintRemovalUrlsMatch(it.mintUrl.url, mintUrl) }) return
    requireSafeMintRestore(db, mintUrl)
    wallet.restore()
}
