package com.cashu.me.ui.explorer

import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

/** A rectangle in screen pixels. */
data class XRect(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w: Float get() = r - l
    val h: Float get() = b - t
    val area: Float get() = if (w > 0 && h > 0) w * h else 0f
    val cx: Float get() = (l + r) / 2f
    val cy: Float get() = (t + b) / 2f
    val isEmpty: Boolean get() = w <= 0f || h <= 0f

    fun intersect(o: XRect): XRect? {
        val nl = maxOf(l, o.l); val nt = maxOf(t, o.t)
        val nr = minOf(r, o.r); val nb = minOf(b, o.b)
        return if (nr > nl && nb > nt) XRect(nl, nt, nr, nb) else null
    }

    fun rounded(): String = "${l.toInt()},${t.toInt()} ${w.toInt()}x${h.toInt()}"
}

/** What the text layout said about one text node. */
data class XTextInfo(
    val lineCount: Int,
    val ellipsized: Boolean,
    val visualOverflow: Boolean,
    /** The text is wider than its box: cut off at the side, not ellipsized. */
    val overflowWidth: Boolean,
    val fontSizeSp: Float,
    /** A line break falls between two characters of the same number. */
    val breaksInsideNumber: Boolean,
)

/**
 * One flattened semantics node. Frames are in screen pixels: [screen] is the
 * unclipped frame, [visible] the part left after every ancestor clip.
 */
data class XNode(
    val id: Int,
    val parentId: Int?,
    val ancestors: List<Int>,
    val window: Int,
    val texts: List<String>,
    val editable: String?,
    val contentDescription: List<String>,
    val testTag: String?,
    val role: String?,
    val clickable: Boolean,
    /** The accessibility label of the click action, such as "Copy". */
    val clickLabel: String? = null,
    val disabled: Boolean,
    val selected: Boolean?,
    val focused: Boolean,
    val password: Boolean,
    val screen: XRect,
    val visible: XRect?,
    val scrollX: Boolean,
    val scrollY: Boolean,
    val setText: Boolean,
    val imeAction: Boolean,
    val progress: String?,
    val heading: Boolean,
    val inHScroll: Boolean,
    val inAncestorTags: List<String>,
    val textInfo: XTextInfo?,
) {
    val label: String
        get() = (texts + contentDescription + listOfNotNull(editable)).joinToString(" ").trim()

    /** Stable key for the planner's "already tried" memory. */
    val key: String
        get() = testTag ?: "${role ?: "node"}:${label.take(40)}"

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("w", window)
        if (label.isNotEmpty()) put("label", label.take(80))
        testTag?.let { put("tag", it) }
        role?.let { put("role", it) }
        if (clickable) put("click", true)
        if (disabled) put("disabled", true)
        put("frame", screen.rounded())
    }
}

data class XSnapshot(
    val step: Int,
    val merged: List<XNode>,
    val unmerged: List<XNode>,
    val windows: Int,
    val topWindow: Int,
    val modal: Boolean,
    val keyboard: Boolean,
    val viewport: XRect,
    val density: Float,
    val screenTag: String,
    val title: String,
    val signature: String,
    val foregroundPackage: String?,
    /** Top edge of the keyboard in screen pixels (the viewport bottom when it is hidden). */
    val imeTop: Float = viewport.b,
) {
    fun mergedById(): Map<Int, XNode> = merged.associateBy { it.id }

    fun hasTag(tag: String): Boolean = unmerged.any { it.testTag == tag } || merged.any { it.testTag == tag }

    fun hasText(text: String, substring: Boolean = true): Boolean = unmerged.any { n ->
        n.texts.any { if (substring) it.contains(text, ignoreCase = true) else it == text }
    }

    /** A cheap fingerprint used to decide when the UI has settled. */
    fun structureHash(): Int {
        var h = signature.hashCode()
        for (n in merged) {
            h = 31 * h + n.label.hashCode()
            h = 31 * h + (n.screen.l / 4).toInt()
            h = 31 * h + (n.screen.t / 4).toInt()
            h = 31 * h + (n.screen.w / 4).toInt()
            h = 31 * h + (n.screen.h / 4).toInt()
        }
        return h
    }

    fun dp(px: Float): Float = px / density

    /** A modal window holding nothing but its scrim and drag handle: a sheet mid-dismissal. */
    fun isDismissing(): Boolean {
        if (!modal) return false
        // Content already scrolled out of the window still has nodes; count only what shows.
        val labels = merged.filter { it.window == topWindow && it.clickable && it.visible != null }.map { it.label }
        return labels.isNotEmpty() && labels.all { it == "Close sheet" || it == "Drag handle" }
    }
}

enum class Severity { Critical, High, Medium, Info }

data class Violation(
    val property: String,
    val severity: Severity,
    val summary: String,
    val details: String,
    val signature: String,
) {
    val dedupKey: String get() = "$property|$signature|$summary"

    fun toJson(): JSONObject = JSONObject().apply {
        put("property", property)
        put("severity", severity.name.lowercase())
        put("summary", summary)
        put("details", details)
        put("screenSignature", signature)
    }
}

sealed class XAction(val kind: String) {
    abstract val reason: String
    open fun describe(): String = kind

    data class Tap(val node: XNode, override val reason: String) : XAction("tap") {
        override fun describe() = "tap ${node.key}"
    }
    data class DoubleTap(val node: XNode, override val reason: String) : XAction("doubleTap") {
        override fun describe() = "doubleTap ${node.key}"
    }
    data class Type(val node: XNode, val text: String, val ime: Boolean, override val reason: String) : XAction("type") {
        override fun describe() = "type ${node.key} <- ${JSONObject.quote(text.take(40))}${if (ime) " +ime" else ""}"
    }
    data class Scroll(val node: XNode, val down: Boolean, override val reason: String) : XAction("scroll") {
        override fun describe() = "scroll ${if (down) "down" else "up"} ${node.key}"
    }
    data class Back(override val reason: String) : XAction("back")
    data class Recreate(override val reason: String) : XAction("recreate")
    data class BackgroundForeground(override val reason: String) : XAction("backgroundForeground")
    data class TapEmpty(val x: Float, val y: Float, override val reason: String) : XAction("tapEmpty") {
        override fun describe() = "tapEmpty ${x.toInt()},${y.toInt()}"
    }
}

/** Collects frame metrics for the activity window and summarises them per step. */
class FrameRecorder {
    data class Sample(
        val totalMs: Double, val layoutMs: Double, val drawMs: Double, val syncMs: Double,
        val animMs: Double, val delayMs: Double, val renderMs: Double, val gpuMs: Double,
        val firstDraw: Boolean,
    )

    data class Summary(
        val count: Int, val p95: Double, val max: Double, val over32: Int, val frozen: Int,
        val maxLayout: Double, val maxDraw: Double, val maxSync: Double, val maxAnim: Double,
        val maxDelay: Double, val maxRender: Double, val maxGpu: Double,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("frames", count); put("p95", round(p95)); put("max", round(max))
            put("over32", over32); put("frozen", frozen)
            put("maxLayout", round(maxLayout)); put("maxDraw", round(maxDraw)); put("maxSync", round(maxSync))
            put("maxAnim", round(maxAnim)); put("maxDelay", round(maxDelay)); put("maxRender", round(maxRender))
            put("maxGpu", round(maxGpu))
        }
        private fun round(v: Double) = (v * 10).toInt() / 10.0
    }

    private val samples = ConcurrentLinkedQueue<Sample>()
    private val thread = HandlerThread("explorer-frames").apply { start() }
    private val handler = Handler(thread.looper)
    private var window: Window? = null

    private val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
        fun ms(id: Int) = m.getMetric(id) / 1_000_000.0
        samples += Sample(
            totalMs = ms(FrameMetrics.TOTAL_DURATION),
            layoutMs = ms(FrameMetrics.LAYOUT_MEASURE_DURATION),
            drawMs = ms(FrameMetrics.DRAW_DURATION),
            syncMs = ms(FrameMetrics.SYNC_DURATION),
            animMs = ms(FrameMetrics.ANIMATION_DURATION),
            delayMs = ms(FrameMetrics.UNKNOWN_DELAY_DURATION),
            renderMs = ms(FrameMetrics.COMMAND_ISSUE_DURATION) + ms(FrameMetrics.SWAP_BUFFERS_DURATION),
            gpuMs = if (android.os.Build.VERSION.SDK_INT >= 31) ms(FrameMetrics.GPU_DURATION) else 0.0,
            firstDraw = m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L,
        )
    }

    fun attach(w: Window) {
        detach()
        window = w
        w.addOnFrameMetricsAvailableListener(listener, handler)
    }

    fun detach() {
        runCatching { window?.removeOnFrameMetricsAvailableListener(listener) }
        window = null
    }

    fun drain(): Summary {
        val list = mutableListOf<Sample>()
        while (true) list += samples.poll() ?: break
        val counted = list.filterNot { it.firstDraw }
        if (counted.isEmpty()) return Summary(0, 0.0, 0.0, 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val sorted = counted.map { it.totalMs }.sorted()
        return Summary(
            count = counted.size,
            p95 = sorted[((sorted.size - 1) * 0.95).toInt()],
            max = sorted.last(),
            over32 = counted.count { it.totalMs > 32 },
            frozen = counted.count { it.totalMs >= 700 },
            maxLayout = counted.maxOf { it.layoutMs },
            maxDraw = counted.maxOf { it.drawMs },
            maxSync = counted.maxOf { it.syncMs },
            maxAnim = counted.maxOf { it.animMs },
            maxDelay = counted.maxOf { it.delayMs },
            maxRender = counted.maxOf { it.renderMs },
            maxGpu = counted.maxOf { it.gpuMs },
        )
    }

    fun close() {
        detach()
        thread.quitSafely()
    }
}

/** Appends one flushed JSON line per step, so a crash still leaves the trace. */
class TraceWriter(val dir: File) {
    private val file = File(dir, "trace.jsonl")

    init {
        dir.mkdirs()
    }

    fun write(obj: JSONObject) {
        file.appendText(obj.toString() + "\n")
    }

    fun writeSummary(obj: JSONObject) {
        File(dir, "summary.json").writeText(obj.toString(2))
    }
}

fun List<Violation>.toJsonArray(): JSONArray = JSONArray().also { a -> forEach { a.put(it.toJson()) } }
