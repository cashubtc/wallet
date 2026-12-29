package com.cashu.me.ui.explorer

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.cashu.me.App.MainActivity
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Reads the whole UI and acts on it without waiting for Compose to go idle.
 *
 * Several screens run continuous animations (the onboarding field, spinners),
 * which keep a Compose test rule's idling resource busy forever. The explorer
 * therefore registers every Compose root itself, reads semantics on the main
 * thread, sends real input through UiDevice, and decides that the UI has
 * settled when two consecutive snapshots have the same structure.
 */
class ExplorerDriver(
    private val scenario: ActivityScenario<MainActivity>,
    private val roots: CopyOnWriteArrayList<WeakReference<ViewRootForTest>>,
) {
    val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    val device: UiDevice = UiDevice.getInstance(instrumentation)
    val targetPackage: String = instrumentation.targetContext.packageName
    val frames = FrameRecorder()
    val blocker = ExternalIntentBlocker(targetPackage)
    private var stepCounter = 0

    @Volatile var activity: Activity? = null
        private set

    fun start() {
        instrumentation.addMonitor(blocker)
        reattach()
    }

    fun reattach() {
        scenario.onActivity { activity = it }
        // If the system relaunched the activity (after a trip out of the app),
        // follow the instance that is actually resumed.
        instrumentation.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .firstOrNull { it is MainActivity }?.let { activity = it }
        }
        activity?.let { a -> instrumentation.runOnMainSync { frames.attach(a.window) } }
    }

    fun close() {
        frames.close()
        instrumentation.removeMonitor(blocker)
    }

    // region Snapshot

    @Volatile var lastViewport: XRect? = null
        private set

    fun snapshot(step: Int = stepCounter): XSnapshot {
        var result: XSnapshot? = null
        instrumentation.runOnMainSync { result = snapshotOnMain(step) }
        lastViewport = result!!.viewport
        val fg = runCatching { device.currentPackageName }.getOrNull()
        return result!!.copy(foregroundPackage = fg)
    }

    private fun liveRoots(): List<ViewRootForTest> = roots.mapNotNull { it.get() }.filter { r ->
        val v = r.view
        v.isAttachedToWindow && v.windowVisibility == View.VISIBLE && v.isShown && v.width > 0 && v.height > 0
    }

    private fun snapshotOnMain(step: Int): XSnapshot {
        val act = activity
        val decor = act?.window?.decorView
        val density = (act ?: instrumentation.targetContext).resources.displayMetrics.density
        val viewport = if (decor != null) XRect(0f, 0f, decor.width.toFloat(), decor.height.toFloat())
        else XRect(0f, 0f, device.displayWidth.toFloat(), device.displayHeight.toFloat())

        val live = liveRoots()
        // The top window is the one holding focus; a sheet or dialog takes
        // focus from the activity. Fall back to the most recently created.
        val focusedIndex = live.indexOfLast { it.view.hasWindowFocus() }
        val topIndex = if (focusedIndex >= 0) focusedIndex else live.lastIndex
        val topRoot = live.getOrNull(topIndex)
        val modal = topRoot != null && decor != null && topRoot.view.rootView !== decor
        val topInsets = topRoot?.let { r -> ViewCompat.getRootWindowInsets(r.view) }
        val keyboard = topInsets?.isVisible(WindowInsetsCompat.Type.ime()) ?: false
        val imeBottom = if (keyboard) topInsets!!.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0

        val merged = mutableListOf<XNode>()
        val unmerged = mutableListOf<XNode>()
        live.forEachIndexed { index, root ->
            val owner = root.semanticsOwner
            walk(owner.rootSemanticsNode, index, null, emptyList(), false, emptyList(), merged, withText = false)
            walk(owner.unmergedRootSemanticsNode, index, null, emptyList(), false, emptyList(), unmerged, withText = true)
        }
        val topMerged = merged.filter { it.window == topIndex }
        val topUnmerged = unmerged.filter { it.window == topIndex }
        val allTags = (topUnmerged.mapNotNull { it.testTag } + topUnmerged.flatMap { it.inAncestorTags }).distinct()
        val screenTag = pickScreenTag(allTags, unmerged.filter { it.window != topIndex }.mapNotNull { it.testTag })
        val title = pickTitle(topUnmerged, viewport)
        val firstControls = topMerged.asSequence()
            .filter { it.clickable && !it.disabled && it.visible != null }
            .sortedWith(compareBy({ it.screen.t }, { it.screen.l }))
            .map { it.testTag ?: it.label.take(16) }
            .take(4).joinToString(",")
        val signature = "$screenTag|t:$title|m:${if (modal) 1 else 0}|kb:${if (keyboard) 1 else 0}|c:$firstControls"
        return XSnapshot(
            step = step, merged = merged, unmerged = unmerged, windows = live.size, topWindow = topIndex,
            modal = modal, keyboard = keyboard, viewport = viewport, density = density,
            screenTag = screenTag, title = title, signature = signature, foregroundPackage = null,
            imeTop = viewport.b - imeBottom,
        )
    }

    private fun pickScreenTag(topTags: List<String>, behindTags: List<String>): String {
        fun pick(tags: List<String>): String? =
            tags.firstOrNull { it.startsWith("cashu.sheet.") } ?: tags.firstOrNull { it.startsWith("cashu.screen.") }
                ?: tags.firstOrNull { it.startsWith("cashu.page.") }
                ?: tags.firstOrNull { it == "cashu.onboarding" || it == "cashu.scanner" }
                ?: tags.firstOrNull { it.startsWith("cashu.receive.") || it.startsWith("cashu.restore.") }
        return pick(topTags) ?: pick(behindTags)?.let { "over:$it" } ?: "unknown"
    }

    /** The largest non-numeric text in the top third of the window: usually the screen or sheet title. */
    private fun pickTitle(nodes: List<XNode>, viewport: XRect): String {
        val candidates = nodes.filter { n ->
            n.textInfo != null && n.visible != null && n.texts.isNotEmpty() && n.editable == null &&
                n.screen.t < viewport.h * 0.4f && n.texts.joinToString("").none { it.isDigit() } &&
                n.texts.joinToString("").length in 2..40
        }
        val best = candidates.maxWithOrNull(compareBy<XNode>({ it.textInfo!!.fontSizeSp }, { -it.screen.t })) ?: return ""
        return best.texts.joinToString(" ").take(28)
    }

    private fun walk(
        node: SemanticsNode,
        window: Int,
        parentId: Int?,
        ancestors: List<Int>,
        inHScroll: Boolean,
        ancestorTags: List<String>,
        out: MutableList<XNode>,
        withText: Boolean,
    ) {
        val c = node.config
        val pos = node.positionOnScreen
        val inWin = node.positionInWindow
        val offX = pos.x - inWin.x
        val offY = pos.y - inWin.y
        val size = node.size
        val screen = XRect(pos.x, pos.y, pos.x + size.width, pos.y + size.height)
        val bw = node.boundsInWindow
        val visibleRect = XRect(bw.left + offX, bw.top + offY, bw.right + offX, bw.bottom + offY)
            .takeUnless { it.isEmpty }
        val hScroll = c.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
        val vScroll = c.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
        val texts = c.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
        val editable = c.getOrNull(SemanticsProperties.EditableText)?.text
        val textInfo = if (withText && (texts.isNotEmpty() || editable != null)) readTextInfo(node) else null
        val tag = c.getOrNull(SemanticsProperties.TestTag)
        val progress = c.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.let {
            if (it.range.start == it.range.endInclusive || it.current.isNaN()) "indeterminate"
            else if (it == androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate) "indeterminate"
            else "${it.current}"
        }
        val x = XNode(
            id = node.id,
            parentId = parentId,
            ancestors = ancestors,
            window = window,
            texts = texts,
            editable = editable,
            contentDescription = c.getOrNull(SemanticsProperties.ContentDescription).orEmpty(),
            testTag = tag,
            role = c.getOrNull(SemanticsProperties.Role)?.toString(),
            clickable = c.getOrNull(SemanticsActions.OnClick) != null,
            clickLabel = c.getOrNull(SemanticsActions.OnClick)?.label,
            disabled = c.contains(SemanticsProperties.Disabled),
            selected = c.getOrNull(SemanticsProperties.Selected),
            focused = c.getOrNull(SemanticsProperties.Focused) == true,
            password = c.contains(SemanticsProperties.Password),
            screen = screen,
            visible = visibleRect,
            scrollX = hScroll,
            scrollY = vScroll,
            setText = c.getOrNull(SemanticsActions.SetText) != null,
            imeAction = c.getOrNull(SemanticsActions.OnImeAction) != null,
            progress = progress,
            heading = c.contains(SemanticsProperties.Heading),
            inHScroll = inHScroll,
            inAncestorTags = ancestorTags,
            textInfo = textInfo,
        )
        out += x
        val childAncestors = ancestors + node.id
        val childTags = if (tag != null) ancestorTags + tag else ancestorTags
        for (child in node.children) {
            walk(child, window, node.id, childAncestors, inHScroll || hScroll, childTags, out, withText)
        }
    }

    private fun readTextInfo(node: SemanticsNode): XTextInfo? {
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        val results = mutableListOf<TextLayoutResult>()
        val ok = runCatching { action(results) }.getOrDefault(false)
        val layout = results.firstOrNull() ?: return null
        if (!ok) return null
        val lines = layout.lineCount
        val text = layout.layoutInput.text.text
        var breaksInsideNumber = false
        for (i in 0 until lines - 1) {
            val end = layout.getLineEnd(i, visibleEnd = false)
            if (end in 1 until text.length) {
                val before = text[end - 1]
                val after = text[end]
                fun numeric(ch: Char) = ch.isDigit() || ch == ',' || ch == '.' || ch == ' ' || ch == ' '
                if (before.isDigit() && numeric(after) || numeric(before) && after.isDigit()) breaksInsideNumber = true
            }
        }
        return XTextInfo(
            lineCount = lines,
            ellipsized = lines > 0 && layout.isLineEllipsized(lines - 1),
            visualOverflow = layout.hasVisualOverflow,
            // didOverflowWidth is true for sub-pixel rounding on almost every
            // text; only a real overflow of more than a pixel and a half counts.
            overflowWidth = (0 until lines).any { i ->
                layout.getLineRight(i) - layout.getLineLeft(i) > layout.size.width + 1.5f
            },
            fontSizeSp = layout.layoutInput.style.fontSize.let { if (it.isSp) it.value else 0f },
            breaksInsideNumber = breaksInsideNumber,
        )
    }

    // endregion

    // region Settle

    /**
     * Polls until two consecutive snapshots share a structure, or the time
     * runs out. Returns the last snapshot and whether it settled.
     */
    fun settle(maxMillis: Long = 3_000, minMillis: Long = 350, step: Int = stepCounter): Pair<XSnapshot, Boolean> {
        val start = SystemClock.uptimeMillis()
        SystemClock.sleep(minMillis / 2)
        var last = snapshot(step)
        var stableSince = SystemClock.uptimeMillis()
        while (true) {
            SystemClock.sleep(140)
            val next = snapshot(step)
            val now = SystemClock.uptimeMillis()
            if (next.structureHash() != last.structureHash()) stableSince = now
            last = next
            // A sheet on its way out keeps its window (and scrim) for a while
            // after its content is gone; that is not a resting state.
            if (now - stableSince >= 260 && now - start >= minMillis && !next.isDismissing()) return last to true
            if (now - start >= maxMillis) return last to false
        }
    }

    fun nextStep(): Int = ++stepCounter

    // endregion

    // region Actions

    fun tap(node: XNode, viewport: XRect? = null) {
        val r = node.visible ?: node.screen
        // A full-window scrim sits under the sheet: tap its uncovered top.
        val y = if (viewport != null && r.area >= viewport.area * 0.85f) r.t + r.h * 0.06f else r.cy
        device.click(r.cx.toInt(), y.toInt())
    }

    fun tapAt(x: Float, y: Float) {
        device.click(x.toInt(), y.toInt())
    }

    fun doubleTap(node: XNode) {
        val r = node.visible ?: node.screen
        device.click(r.cx.toInt(), r.cy.toInt())
        SystemClock.sleep(45)
        device.click(r.cx.toInt(), r.cy.toInt())
    }

    /** Sets a field's text through its semantics, like performTextReplacement. */
    fun type(node: XNode, text: String, ime: Boolean): Boolean {
        var done = false
        instrumentation.runOnMainSync {
            val sn = findLiveNode(node) ?: return@runOnMainSync
            val setText = sn.config.getOrNull(SemanticsActions.SetText)?.action ?: return@runOnMainSync
            sn.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
            done = setText(AnnotatedString(text))
        }
        if (ime) {
            SystemClock.sleep(120)
            instrumentation.runOnMainSync {
                findLiveNode(node)?.config?.getOrNull(SemanticsActions.OnImeAction)?.action?.invoke()
            }
        }
        return done
    }

    private fun findLiveNode(node: XNode): SemanticsNode? {
        val live = liveRoots()
        val root = live.getOrNull(node.window) ?: return null
        fun find(n: SemanticsNode): SemanticsNode? {
            if (n.id == node.id) return n
            for (c in n.children) find(c)?.let { return it }
            return null
        }
        return find(root.semanticsOwner.unmergedRootSemanticsNode)
            ?: find(root.semanticsOwner.rootSemanticsNode)
    }

    fun scroll(node: XNode, down: Boolean) {
        val r = node.visible ?: node.screen
        val x = r.cx.toInt()
        val top = (r.t + r.h * 0.25f).toInt()
        val bottom = (r.t + r.h * 0.75f).toInt()
        if (down) device.swipe(x, bottom, x, top, 18) else device.swipe(x, top, x, bottom, 18)
    }

    fun back() {
        device.pressBack()
    }

    fun recreate() {
        frames.detach()
        scenario.recreate()
        reattach()
    }

    fun backgroundForeground() {
        frames.detach()
        scenario.moveToState(Lifecycle.State.CREATED)
        SystemClock.sleep(300)
        scenario.moveToState(Lifecycle.State.RESUMED)
        reattach()
    }

    /** Brings the app under test back to the front if something else took over. */
    fun bringToFront(): Boolean {
        // Back first: it closes whatever the system put on top (a share
        // sheet, a clipboard preview) and returns to the same activity.
        repeat(3) {
            if (runCatching { device.currentPackageName == targetPackage }.getOrDefault(false)) return true
            device.pressBack()
            SystemClock.sleep(700)
        }
        if (runCatching { device.currentPackageName == targetPackage }.getOrDefault(false)) return true
        val launch = instrumentation.targetContext.packageManager.getLaunchIntentForPackage(targetPackage)
            ?: return false
        // Our own launch, so the blocker lets it through.
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { instrumentation.targetContext.startActivity(launch) }
        SystemClock.sleep(1_200)
        return runCatching { device.currentPackageName == targetPackage }.getOrDefault(false)
    }

    // endregion
}

/**
 * Stops every activity start that would leave the app (browser links, share
 * sheets, system settings, permission prompts) and records it instead.
 */
class ExternalIntentBlocker(private val pkg: String) : Instrumentation.ActivityMonitor() {
    val blocked = CopyOnWriteArrayList<String>()

    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
        val target = intent.component?.packageName ?: intent.`package`
        if (target == pkg || target == "$pkg.test") return null
        blocked += listOfNotNull(intent.action, intent.component?.className, intent.data?.scheme).joinToString(" ")
        return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
    }
}

/** Installs the root registry. Must run before the activity is created. */
fun installRootRegistry(): CopyOnWriteArrayList<WeakReference<ViewRootForTest>> {
    val list = CopyOnWriteArrayList<WeakReference<ViewRootForTest>>()
    ViewRootForTest.onViewCreatedCallback = { root -> list += WeakReference(root) }
    return list
}

fun uninstallRootRegistry() {
    ViewRootForTest.onViewCreatedCallback = null
}
