package com.cashu.me.ui.explorer

/**
 * Short scripted paths to each screen, for the sweep. A step is one of:
 * `tag:<test tag>`, `text:<visible text>` (an exact clickable label first,
 * then a substring), `desc:<content description>`, `tagprefix:<prefix>`,
 * `type:<test tag>=<text>`, or `back`.
 */
object SweepRoutes {
    private val receive = listOf("tag:cashu.wallet.receive")
    private val send = listOf("tag:cashu.wallet.send")
    private val nineDigits = (1..9).map { "text:$it" }
    private val settings = listOf("desc:Settings")
    private val history = listOf("text:History")
    private val mints = listOf("text:Mints")

    val all: List<Pair<String, List<String>>> = listOf(
        "home" to emptyList(),
        "home-private" to listOf("tagprefix:cashu.home.balance|desc:Balance"),
        "receive" to receive,
        "receive-bitcoin" to receive + "text:Bitcoin",
        "receive-bitcoin-9digits" to receive + "text:Bitcoin" + nineDigits,
        "receive-ecash-request" to receive + "text:Ecash",
        "send" to send,
        "send-invoice" to send + "type:cashu.send.destination=lnbc120n1fixture",
        "send-ecash" to send + "text:Ecash",
        "send-ecash-9digits" to send + "text:Ecash" + nineDigits,
        "history" to history,
        "history-search" to history + "desc:Search history",
        "history-filter" to history + "desc:Filter transactions",
        "history-bottom" to history + "scroll:down" + "scroll:down" + "scroll:down",
        "receipt" to history + "tagprefix:cashu.history.",
        "receipt-details" to history + "tagprefix:cashu.history." + "tag:cashu.history.details",
        "mints" to mints,
        "mint-detail" to mints + "tagprefix:cashu.mint.",
        "mint-detail-bottom" to mints + "tagprefix:cashu.mint." + "scroll:down" + "scroll:down",
        "add-mint" to mints + "text:Add mint",
        "add-mint-long-url" to mints + "text:Add mint" + "type:cashu.sheet.add-mint.url=https://${"m".repeat(120)}.test",
        "settings" to settings,
        "settings-bottom" to settings + "scroll:down" + "scroll:down",
        "settings-currency" to settings + "text:Currency",
        "settings-backup" to settings + "text:Backup & Restore",
        "settings-applock" to settings + "text:App Lock",
        "settings-contactless" to settings + "text:Contactless",
        "settings-lightning" to settings + "text:Lightning",
        "settings-p2pk" to settings + "text:Locked Ecash",
        "settings-nostr" to settings + "text:Nostr",
        // Below the fold now that the tab bar stays over Settings.
        "settings-privacy" to settings + "scroll:down" + "text:Privacy",
        "scanner" to listOf("tag:cashu.wallet.scan"),
    )

    /** Layout-shift moments: name, path to the screen, the one change to make. */
    val shiftMoments: List<Triple<String, List<String>, String>> = listOf(
        Triple("home-balance-cycle", emptyList(), "tagprefix:desc:Balance"),
        Triple("send-ecash-first-digit", send + "text:Ecash", "text:5"),
        Triple("send-ecash-max", send + "text:Ecash", "text:Max"),
        Triple("send-ecash-over-balance", send + "text:Ecash" + "text:6" + "text:0", "text:0"),
        Triple("receive-bitcoin-first-digit", receive + "text:Bitcoin", "text:7"),
        Triple("receive-bitcoin-delete-to-zero", receive + "text:Bitcoin" + "text:7", "desc:Delete. Long press to clear"),
        Triple("add-mint-bad-url", mints + "text:Add mint" + "type:cashu.sheet.add-mint.url=ftp://nope", "tag:cashu.sheet.add-mint.submit"),
        Triple("history-search-no-match", history + "desc:Search history", "type:cashu.history.search=zzzz"),
        Triple("send-bad-destination", send, "type:cashu.send.destination=not a payment"),
    )

    fun perform(d: ExplorerDriver, step: String): Boolean {
        val s = d.snapshot()
        val top = s.merged.filter { it.window == s.topWindow && it.visible != null && !it.disabled }
        fun tapFirst(pred: (XNode) -> Boolean): Boolean {
            val n = top.firstOrNull { it.clickable && pred(it) } ?: return false
            d.tap(n, s.viewport); return true
        }
        val (kind, arg) = step.substringBefore(':') to step.substringAfter(':', "")
        return when (kind) {
            "tag" -> tapFirst { it.testTag == arg }
            "tagprefix" -> arg.split('|').any { a ->
                if (a.startsWith("desc:")) tapFirst { n -> n.contentDescription.any { it.startsWith(a.removePrefix("desc:")) } }
                else tapFirst { it.testTag?.startsWith(a) == true }
            }
            "desc" -> tapFirst { n -> n.contentDescription.any { it == arg } } ||
                tapFirst { n -> n.label.contains(arg) && n.role == "Button" }
            "text" -> tapFirst { n -> n.texts.any { it == arg } || n.contentDescription.any { it == arg } } ||
                tapFirst { n -> n.texts.any { it.contains(arg) } }
            "type" -> {
                val tag = arg.substringBefore('=')
                val value = arg.substringAfter('=')
                val all = s.unmerged.filter { it.window == s.topWindow }
                val field = all.firstOrNull { it.testTag == tag && it.setText }
                    ?: all.firstOrNull { it.setText && tag in it.inAncestorTags }
                    ?: return false
                d.type(field, value, ime = false)
            }
            "scroll" -> {
                val sc = top.filter { it.scrollY }.maxByOrNull { it.visible!!.area } ?: return false
                d.scroll(sc, arg != "up"); true
            }
            "back" -> { d.back(); true }
            else -> false
        }
    }
}
