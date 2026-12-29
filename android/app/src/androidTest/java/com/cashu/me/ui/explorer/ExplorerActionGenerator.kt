package com.cashu.me.ui.explorer

import com.cashu.me.test.fixtures.FakeWalletGateway
import kotlin.random.Random

/**
 * Lists what can be done on the current snapshot and picks one action by
 * weight. Controls not yet tried on this screen weigh far more than tried
 * ones, which is what lets a few hundred steps cover the app.
 */
class ExplorerActionGenerator(private val random: Random) {
    private val tried = HashMap<String, Int>()
    private var sameSignatureRun = 0
    private var lastSignature: String? = null

    /**
     * Controls the walk must not press: anything that leaves the app, deletes
     * or replaces wallet data, reads or overwrites the phone's clipboard, or
     * wakes the NFC radio. Those flows are covered by scripted journeys.
     */
    private val denied = listOf(
        "share", "open in", "browser", "website", "view on", "explorer", "mempool", "email", "e-mail",
        "github", "twitter", "telegram", "contact", "privacy policy", "terms of", "learn about",
        // Discovery reads public Nostr relays and real mints; the run stays offline.
        "discover",
        "delete", "remove", "reset", "erase", "wipe", "sign out", "log out", "replace", "forget",
        "copy", "paste", "tap to pay", "contactless", "nfc", "system settings", "open settings",
    )
    private val deniedTags = setOf(
        "cashu.sheet.add-mint.paste", "cashu.restore.seed.paste",
        "cashu.history.details.copy-all",
    )

    fun isDenied(n: XNode): Boolean {
        if (n.testTag in deniedTags) return true
        // Every row of the transaction details page copies its value on tap,
        // which overwrites the phone's clipboard and raises the system's
        // clipboard preview (whose share chip leaves the app). Its top bar's
        // Back is the way out, as Done was on the sheet.
        if ("cashu.sheet.transaction-details" in n.inAncestorTags && n.label != "Back" && n.label != "Done") return true
        val label = (n.label + " " + (n.clickLabel ?: "")).lowercase()
        return denied.any { label.contains(it) }
    }

    fun observe(s: XSnapshot) {
        if (s.signature == lastSignature) sameSignatureRun++ else { sameSignatureRun = 0; lastSignature = s.signature }
    }

    private fun triedKey(s: XSnapshot, what: String) = "${s.screenTag}|${s.title}|$what"

    fun pick(s: XSnapshot): XAction {
        val dp = s.density
        val candidates = mutableListOf<Pair<XAction, Double>>()
        val top = s.merged.filter { it.window == s.topWindow }
        val stuck = sameSignatureRun >= 4

        for (n in top) {
            val v = n.visible ?: continue
            if (s.viewport.intersect(v) == null || v.w < 4 * dp || v.h < 4 * dp) continue
            if (v.cy >= s.imeTop) continue // under the keyboard
            if (n.disabled || isDenied(n)) continue
            if (n.clickable) {
                val k = triedKey(s, "tap:${n.key}")
                val count = tried[k] ?: 0
                val w = if (count == 0) 10.0 else 1.0 / (1 + count)
                candidates += XAction.Tap(n, if (count == 0) "untried" else "tried x$count") to w
                if (random.nextDouble() < 0.08) candidates += XAction.DoubleTap(n, "double tap race") to 0.6
            }
            if (n.setText) {
                val k = triedKey(s, "type:${n.key}")
                val count = tried[k] ?: 0
                val text = InputPools.pick(random, n)
                val ime = n.imeAction && random.nextDouble() < 0.4
                candidates += XAction.Type(n, text, ime, if (count == 0) "untried field" else "hostile input") to
                    (if (count == 0) 8.0 else 2.0)
            }
            if (n.scrollY) {
                candidates += XAction.Scroll(n, random.nextDouble() < 0.7, "scroll") to 1.5
            }
        }
        // Back on Home's root leaves the app, which ends the walk's usefulness.
        // The onboarding welcome is the other root (its steps show their own Back).
        val atRoot = (s.screenTag == "cashu.screen.wallet" || s.title.startsWith("Private cash")) && !s.modal && !s.keyboard
        if (!atRoot) candidates += XAction.Back(if (stuck) "escape" else "back") to (if (stuck) 12.0 else 1.2)
        candidates += XAction.Recreate("chaos: recreate") to 0.5
        candidates += XAction.BackgroundForeground("chaos: background") to 0.35
        // A tap on a spot that holds no control: overlays must not pass it through.
        candidates += XAction.TapEmpty(
            s.viewport.w * (0.1f + 0.8f * random.nextFloat()),
            s.viewport.h * (0.15f + 0.7f * random.nextFloat()),
            "empty tap",
        ) to 0.3

        val total = candidates.sumOf { it.second }
        var r = random.nextDouble() * total
        val chosen = candidates.firstOrNull { (_, w) -> r -= w; r <= 0 }?.first ?: candidates.last().first
        when (chosen) {
            is XAction.Tap -> tried.merge(triedKey(s, "tap:${chosen.node.key}"), 1, Int::plus)
            is XAction.Type -> tried.merge(triedKey(s, "type:${chosen.node.key}"), 1, Int::plus)
            else -> Unit
        }
        return chosen
    }
}

/** Inputs chosen to hurt, per kind of field. */
object InputPools {
    private val general = listOf(
        "",
        "   ",
        "a".repeat(320),
        "ñandú 日本語 مرحبا 🙂",
        "%s %d {0} \${x}",
        "trailing newline\n",
        "<b>bold</b>",
    )
    private val url = listOf(
        "https://", "mint.test", FakeWalletGateway.TestMintUrl, "${FakeWalletGateway.TestMintUrl}/",
        "http://", "ftp://mint.test", "https://" + "m".repeat(200) + ".test", " https://mint.test \n",
    )
    private val payment = listOf(
        "lnbc1", "lnbc120n1fixture", FakeWalletGateway.DeterministicToken, "cashuBgarbage", "cashuA",
        "user@domain.com", "bc1qxyz", "creqA", "npub1", "0", "-1", "99999999999999999999",
    )
    private val numeric = listOf("0", "-1", "1e309", "99999999999999999999", "0.0000001", "1,000", " ")

    fun pick(random: Random, n: XNode): String {
        val hint = (n.label + " " + (n.testTag ?: "")).lowercase()
        val pool = when {
            "url" in hint || "mint" in hint || "relay" in hint -> url + general
            "amount" in hint || "sat" in hint -> numeric + general
            "invoice" in hint || "token" in hint || "address" in hint || "destination" in hint ||
                "pay" in hint || "send" in hint || "request" in hint -> payment + general
            else -> general + payment.take(4) + url.take(2)
        }
        return pool[random.nextInt(pool.size)]
    }
}
