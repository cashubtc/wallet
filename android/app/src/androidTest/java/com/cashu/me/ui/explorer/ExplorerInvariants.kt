package com.cashu.me.ui.explorer

/**
 * The property checker. Pure functions from snapshots (and, for the temporal
 * properties, a little state carried across steps) to violations, so the
 * random walk, the sweeps and the regression tests all share one definition.
 *
 * General properties are P1 to P12, numbered the same on iOS. Project rules from
 * docs/product/DESIGN.md and docs/android/DESIGN-ANDROID.md are CP ids.
 */
object ExplorerInvariants {
    const val AppPackage = "com.cashu.me.debug"

    /** System prompts (biometric, device credential) the app may raise on purpose. */
    const val SystemUi = "com.android.systemui"

    private val placeholder = Regex(
        """\bNaN\b|\bInfinity\b|\bnull\b|\bundefined\b|\bTODO\b|\bFIXME\b|%\d*\$?[sdf@]|\{\d\}|\$\{|""" +
            """\bException\b|\bkotlin\.|\bjava\.|@[0-9a-f]{7,}\b|\blateinit\b""",
    )

    /** A monetary value: bitcoin sign, fiat sign, or a number followed by a sat unit. */
    private val money = Regex("""[₿$€£¥]\s?[\d]|[\d]\s?(sat|sats|msat)\b|^\s*[+\-−]?\s?[\d][\d,. ]*\s*$""", RegexOption.IGNORE_CASE)

    /** Owner copy rule: no middle-dot separators, no arrow characters. */
    private val forbiddenCopy = Regex("""[·•→←↗↘↙↖⟶⟵➔➜]""")

    /** Bracket labels like "[ COPY ]". */
    private val bracketLabel = Regex("""^\s*\[[^\]]+\]\s*$""")

    /** Unit joined into a numeral string (DESIGN.md Lockup Rule). */
    private val lockupJoined = Regex("""^\s*[+\-−]?\s?[\d][\d,. ]*\s?(sat|sats)\s*$""", RegexOption.IGNORE_CASE)

    private fun isMoney(text: String) = money.containsMatchIn(text) && text.length <= 40

    fun always(s: XSnapshot): List<Violation> {
        val out = mutableListOf<Violation>()
        val sig = s.signature
        val dp = s.density

        // P1: alive and in front.
        if (s.foregroundPackage != null && s.foregroundPackage != AppPackage && s.foregroundPackage != SystemUi) {
            out += Violation("P1", Severity.High, "App not in foreground", "foreground=${s.foregroundPackage}", sig)
        }

        val top = s.merged.filter { it.window == s.topWindow }
        val topUnmerged = s.unmerged.filter { it.window == s.topWindow }

        // P2: not blank.
        val meaningful = topUnmerged.count { n ->
            val v = n.visible ?: return@count false
            v.w > 2 * dp && v.h > 2 * dp && (n.texts.isNotEmpty() || n.contentDescription.isNotEmpty() || n.clickable || n.editable != null)
        }
        if (meaningful == 0 && (s.foregroundPackage == null || s.foregroundPackage == AppPackage)) {
            out += Violation("P2", Severity.Critical, "Blank screen", "windows=${s.windows} top=${s.topWindow} nodes=${topUnmerged.size}", sig)
        }

        for (n in s.unmerged) {
            val v = n.visible ?: continue
            if (n.window != s.topWindow) continue
            val text = n.texts.joinToString(" ")
            if (text.isEmpty() || n.password) continue

            // P3: placeholder or corrupt text (labels only, never user input).
            if (n.editable == null) {
                placeholder.find(text)?.let { m ->
                    out += Violation("P3", Severity.High, "Placeholder text '${m.value}'", "text=${text.take(80)} frame=${v.rounded()}", sig)
                }
            }

            val info = n.textInfo
            // P4: money is never cut short or split mid-number.
            if (info != null && n.editable == null && isMoney(text)) {
                if (info.ellipsized) {
                    out += Violation("P4", Severity.High, "Amount truncated '${text.take(30)}'", "lines=${info.lineCount} frame=${v.rounded()}", sig)
                } else if (info.breaksInsideNumber) {
                    out += Violation("P4", Severity.High, "Amount split mid-number '${text.take(30)}'", "lines=${info.lineCount} frame=${v.rounded()}", sig)
                }
            }
            // P4b: text that overflows its box without an ellipsis is cut off silently.
            if (info != null && info.overflowWidth && !info.ellipsized && n.editable == null && !n.inHScroll) {
                out += Violation("P4b", Severity.Medium, "Text clipped without ellipsis '${text.take(30)}'", "lines=${info.lineCount} font=${info.fontSizeSp}sp frame=${n.screen.rounded()}", sig)
            }

            // CP1: owner copy rules.
            // A run of bullets is a masked secret, not a separator.
            if (!text.all { it == '•' || it.isWhitespace() }) forbiddenCopy.find(text)?.let { m ->
                out += Violation("CP1", Severity.Info, "Forbidden character '${m.value}' in copy", "text=${text.take(80)}", sig)
            }
            if (bracketLabel.matches(text)) {
                out += Violation("CP1", Severity.Info, "Square-bracket label", "text=${text.take(80)}", sig)
            }
            // CP2: unit word joined into a numeral string in a large amount.
            if (info != null && info.fontSizeSp >= 24f && lockupJoined.matches(text)) {
                out += Violation("CP2", Severity.Info, "Unit joined into numeral '${text.take(30)}'", "font=${info.fontSizeSp}sp", sig)
            }
        }

        // P5: nothing clips off the side.
        for (n in top) {
            if (n.inHScroll || n.scrollX) continue
            val isLeaf = n.texts.isNotEmpty() || n.clickable || n.editable != null
            if (!isLeaf) continue
            val f = n.screen
            if (f.r <= s.viewport.l || f.l >= s.viewport.r) continue // fully off-canvas
            if (f.b <= s.viewport.t || f.t >= s.viewport.b) continue // vertical scroll explains it
            if (n.visible == null) continue
            val leftOver = s.viewport.l - f.l
            val rightOver = f.r - s.viewport.r
            val limit = 2.5f * dp
            if (leftOver > limit || rightOver > limit) {
                out += Violation(
                    "P5", Severity.Medium, "Horizontal clipping (${n.key.take(40)})",
                    "frame=${f.rounded()} viewportW=${s.viewport.w.toInt()} leftOver=${(leftOver / dp).toInt()}dp rightOver=${(rightOver / dp).toInt()}dp", sig,
                )
            }
        }

        // P6: distinct controls do not overlap.
        // A sheet's scrim is a full-window "Close sheet" control under the
        // sheet; it overlaps everything by design, so it is not a peer control.
        val controls = top.filter { it.clickable && !it.disabled && it.visible != null && !it.inHScroll }
            .filter { s.viewport.intersect(it.visible!!) != null }
            .filterNot { it.visible!!.area >= s.viewport.area * 0.85f }
            // A list row scrolled almost out of view under a pinned header keeps a
            // sliver of reported bounds that the next row also covers; it is not
            // a peer control the user can hit.
            .filterNot { it.visible!!.h < it.screen.h * 0.3f }
            .take(80)
        for (i in controls.indices) for (j in i + 1 until controls.size) {
            val a = controls[i]; val b = controls[j]
            if (a.id in b.ancestors || b.id in a.ancestors) continue
            val inter = a.visible!!.intersect(b.visible!!) ?: continue
            if (inter.w < 6 * dp || inter.h < 6 * dp) continue
            val smaller = minOf(a.visible.area, b.visible.area)
            if (smaller <= 0 || inter.area < smaller * 0.25f) continue
            if (near(a.visible, b.visible, dp) && (a.label == b.label)) continue
            out += Violation(
                "P6", Severity.High, "Controls overlap (${a.key.take(30)} / ${b.key.take(30)})",
                "a=${a.visible.rounded()} b=${b.visible.rounded()} overlap=${(inter.area / smaller * 100).toInt()}%", sig,
            )
        }

        // P7: interactive things are announced as interactive.
        for (n in top) {
            if (!n.clickable || n.disabled || n.visible == null) continue
            // A labelled click action ("Hide seed phrase") names the control
            // even when its subtree stays separately traversable.
            if (n.role == null && n.label.isBlank() && n.clickLabel.isNullOrBlank()) {
                out += Violation("P7", Severity.Medium, "Clickable without role or label", "frame=${n.screen.rounded()} tag=${n.testTag}", sig)
            }
        }
        return out
    }

    private fun near(a: XRect, b: XRect, dp: Float) =
        kotlin.math.abs(a.l - b.l) < dp && kotlin.math.abs(a.t - b.t) < dp &&
            kotlin.math.abs(a.r - b.r) < dp && kotlin.math.abs(a.b - b.b) < dp

    /** State carried across steps for P8 and P9. */
    class Temporal {
        private var loadingRun = 0
        private var lastModalSig: String? = null
        private var modalRun = 0

        fun check(before: XSnapshot?, action: XAction?, after: XSnapshot, settled: Boolean): List<Violation> {
            val out = mutableListOf<Violation>()
            val sig = after.signature
            val top = after.unmerged.filter { it.window == after.topWindow }

            // P8a: a blocking loading state ends.
            val spinner = top.any { it.progress == "indeterminate" && it.visible != null }
            val content = top.count { it.visible != null && (it.texts.isNotEmpty() || it.clickable) }
            val blocking = spinner && content <= 3 || after.screenTag == "unknown" && content <= 1
            loadingRun = if (blocking) loadingRun + 1 else 0
            if (loadingRun == 5) {
                out += Violation("P8", Severity.High, "Stuck loading for 5 steps", "content=$content", sig)
            }

            // P8b: the same modal is not stuck.
            if (after.modal) {
                if (after.signature == lastModalSig) modalRun++ else { modalRun = 1; lastModalSig = after.signature }
                if (modalRun == 9) {
                    out += Violation("P8", Severity.High, "Same modal stuck for 9 steps", "", sig)
                }
            } else {
                modalRun = 0; lastModalSig = null
            }

            // P8c: the UI never settles (continuous layout churn).
            if (!settled && action != null) {
                out += Violation("P8", Severity.Info, "UI did not settle within 3 s after ${action.kind}", "", sig)
            }

            // P9: Back works.
            if (before != null && action is XAction.Back) {
                val hadField = before.keyboard || before.unmerged.any { it.focused && it.editable != null }
                if (!hadField && !before.isDismissing()) {
                    if (before.modal && after.screenTag == "unknown" && after.title.isEmpty()) {
                        out += Violation("P9", Severity.High, "Back from a sheet left an unknown screen", "before=${before.signature}", sig)
                    }
                    val wasRootTab = before.screenTag in RootScreens && !before.modal
                    if (!wasRootTab && before.signature == after.signature && before.structureHash() == after.structureHash()) {
                        out += Violation("P9", Severity.High, "Back did nothing", "before=${before.signature}", sig)
                    }
                }
            }
            return out
        }
    }

    /** Back on these leaves the app or goes to Home, which the walk does not judge. */
    val RootScreens = setOf("cashu.screen.wallet", "cashu.screen.history", "cashu.screen.mints", "cashu.onboarding")

    /** P11: state survives an activity recreation or a trip to the background. */
    fun lifecycle(before: XSnapshot, action: XAction, after: XSnapshot): List<Violation> {
        val out = mutableListOf<Violation>()
        val sig = after.signature
        fun keyOf(s: XSnapshot) = "${s.screenTag}|${s.title}|m:${s.modal}"
        if (before.isDismissing()) return out
        if (keyOf(before) != keyOf(after)) {
            out += Violation(
                "P11", Severity.Medium, "Screen changed across ${action.kind}",
                "before=${before.signature} after=${after.signature}", sig,
            )
            return out
        }
        val beforeFields = before.unmerged.filter { it.editable != null && it.window == before.topWindow && !it.password }
            .map { (it.testTag ?: it.contentDescription.joinToString()) to it.editable }
        val afterFields = after.unmerged.filter { it.editable != null && it.window == after.topWindow && !it.password }
            .map { (it.testTag ?: it.contentDescription.joinToString()) to it.editable }
        if (beforeFields.size == afterFields.size) {
            beforeFields.zip(afterFields).forEach { (b, a) ->
                if (b.second != a.second && !b.second.isNullOrEmpty()) {
                    out += Violation(
                        "P11", Severity.Medium, "Typed text lost across ${action.kind}",
                        "field=${b.first} before='${b.second?.take(30)}' after='${a.second?.take(30)}'", sig,
                    )
                }
            }
        }
        return out
    }

    /**
     * P10: controls the user did not touch keep their frames across a change.
     * Compares every control whose key appears exactly once in both snapshots.
     */
    fun shift(before: XSnapshot, after: XSnapshot, action: String): List<Violation> {
        if (before.screenTag != after.screenTag || before.modal != after.modal) return emptyList()
        // A sheet rising with the keyboard moves everything on purpose.
        if (before.keyboard != after.keyboard) return emptyList()
        fun controls(s: XSnapshot) = s.merged
            .filter { it.window == s.topWindow && it.clickable && it.visible != null && it.label != "Close sheet" }
            .groupBy { it.key }.filterValues { it.size == 1 }.mapValues { it.value.single() }
        val a = controls(before); val b = controls(after)
        val limit = 1.5f * before.density
        val out = mutableListOf<Violation>()
        for ((key, n0) in a) {
            val n1 = b[key] ?: continue
            val dx = n1.screen.l - n0.screen.l; val dy = n1.screen.t - n0.screen.t
            val dh = n1.screen.h - n0.screen.h; val dw = n1.screen.w - n0.screen.w
            if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy), kotlin.math.abs(dh), kotlin.math.abs(dw)) > limit) {
                out += Violation(
                    "P10", Severity.Medium, "Control moved after $action (${key.take(40)})",
                    "dx=${(dx / before.density).toInt()}dp dy=${(dy / before.density).toInt()}dp dw=${(dw / before.density).toInt()}dp dh=${(dh / before.density).toInt()}dp",
                    after.signature,
                )
            }
        }
        return out
    }

    /** P12: frames stay in budget. */
    fun frames(summary: FrameRecorder.Summary, action: XAction?, sig: String): List<Violation> {
        val out = mutableListOf<Violation>()
        // Recreation and lifecycle trips always draw a cold first frame.
        if (action is XAction.Recreate || action is XAction.BackgroundForeground) return out
        if (summary.frozen > 0) {
            out += Violation("P12", Severity.High, "Frozen frame after ${action?.kind}", summary.toJson().toString(), sig)
        } else if (summary.over32 >= 3 && summary.max > 65) {
            out += Violation("P12", Severity.Info, "Hitch after ${action?.kind}", summary.toJson().toString(), sig)
        }
        return out
    }
}
