package com.cashu.me.ui.explorer

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.test.fixtures.AppTestFixture
import com.cashu.me.test.fixtures.FakeWalletGateway
import com.cashu.me.test.fixtures.FixtureMode
import com.cashu.me.test.fixtures.LaunchedFixture
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * Property-based random walk of the real app.
 *
 * Opt-in only: every test here is skipped unless the instrumentation argument
 * `explorer` is `1`, so ordinary connected runs and CI never start it. Run one
 * seed per instrumentation process, because the debug application accepts one
 * fixture container per process:
 *
 * ```
 * adb shell am instrument -w -e class com.cashu.me.ui.explorer.ExplorerTest#exploreWallet \
 *   -e explorer 1 -e explorerSeed 101 -e explorerSteps 80 -e explorerFixture funded \
 *   com.cashu.me.debug.test/com.cashu.me.test.CashuUiTestRunner
 * ```
 *
 * Output (trace.jsonl, summary.json, screenshots) goes to the app's external
 * files directory under `explorer/<run id>`.
 */
@RunWith(AndroidJUnit4::class)
class ExplorerTest {
    private val args get() = InstrumentationRegistry.getArguments()
    private var launched: LaunchedFixture? = null
    private var driver: ExplorerDriver? = null
    private val crash = AtomicReference<Throwable?>(null)
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Before
    fun optIn() {
        Assume.assumeTrue("Explorer runs only with -e explorer 1", args.getString("explorer") == "1")
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            crash.compareAndSet(null, e)
            Log.e(Tag, "Uncaught exception on ${t.name}", e)
            previousHandler?.uncaughtException(t, e)
        }
    }

    @After
    fun tearDown() {
        runCatching { driver?.close() }
        runCatching { launched?.close() }.onFailure { Log.w(Tag, "Scenario close failed", it) }
        // A skipped run installed nothing, so it has nothing to undo.
        if (args.getString("explorer") == "1") {
            uninstallRootRegistry()
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test
    fun exploreWallet() {
        val seed = args.getString("explorerSeed")?.toLongOrNull() ?: 1L
        val steps = args.getString("explorerSteps")?.toIntOrNull() ?: 60
        val fixture = args.getString("explorerFixture") ?: "funded"
        val runId = args.getString("explorerRun") ?: "$fixture-s$seed"
        val out = outputDir(runId)
        val trace = TraceWriter(out)
        val d = launch(fixture)
        val random = Random(seed)
        val planner = ExplorerActionGenerator(random)
        val temporal = ExplorerInvariants.Temporal()
        val seen = HashSet<String>()
        val signatures = LinkedHashSet<String>()
        val reported = HashSet<String>()
        val counts = HashMap<String, Int>()
        val commit = args.getString("explorerCommit") ?: "unknown"

        var (snap, _) = d.settle(maxMillis = 6_000)
        var stoppedFor: String? = null
        for (step in 1..steps) {
            d.nextStep()
            planner.observe(snap)
            signatures += snap.signature
            val action = planner.pick(snap)
            d.frames.drain()
            val t0 = SystemClock.uptimeMillis()
            val actError = runCatching { perform(d, action) }.exceptionOrNull()
            val (after, settled) = d.settle(step = step)
            val elapsed = SystemClock.uptimeMillis() - t0
            val frameSummary = d.frames.drain()

            val violations = mutableListOf<Violation>()
            crash.get()?.let {
                violations += Violation("P1", Severity.Critical, "Uncaught ${it.javaClass.simpleName}", it.message.orEmpty().take(200), after.signature)
            }
            if (actError != null) {
                Log.w(Tag, "Action failed: ${action.describe()}", actError)
            }
            violations += ExplorerInvariants.always(after)
            violations += temporal.check(snap, action, after, settled)
            if (action is XAction.Recreate || action is XAction.BackgroundForeground) {
                violations += ExplorerInvariants.lifecycle(snap, action, after)
            }
            violations += ExplorerInvariants.frames(frameSummary, action, after.signature)
            d.blocker.blocked.toList().also { d.blocker.blocked.clear() }.forEach {
                violations += Violation("DENY", Severity.Info, "Blocked an intent that leaves the app", it, after.signature)
            }

            val fresh = violations.filter { reported.add(it.dedupKey) }
            var shot: String? = null
            if (fresh.isNotEmpty() || seen.add(after.signature)) {
                shot = screenshot(d, out, "s%03d".format(step))
            }
            fresh.forEach { counts.merge(it.severity.name, 1, Int::plus) }
            trace.write(JSONObject().apply {
                put("run", runId); put("seed", seed); put("step", step); put("commit", commit)
                put("before", snap.signature); put("after", after.signature)
                put("action", action.describe()); put("reason", action.reason)
                actError?.let { put("actionError", it.toString().take(160)) }
                put("ms", elapsed); put("settled", settled)
                put("frames", frameSummary.toJson())
                put("violations", fresh.toJsonArray())
                if (violations.size > fresh.size) put("repeatViolations", violations.size - fresh.size)
                shot?.let { put("screenshot", it) }
            })
            snap = after

            if (crash.get() != null) { stoppedFor = "crash"; break }
            if (after.foregroundPackage == ExplorerInvariants.SystemUi) {
                // A system authentication prompt: dismiss it like a user who cancels.
                d.back()
                snap = d.settle(step = step).first
                trace.write(JSONObject().put("step", step).put("note", "dismissed a system prompt"))
            }
            if (snap.foregroundPackage != null && snap.foregroundPackage != ExplorerInvariants.AppPackage &&
                snap.foregroundPackage != ExplorerInvariants.SystemUi
            ) {
                if (!d.bringToFront()) { stoppedFor = "left app: ${after.foregroundPackage}"; break }
                snap = d.settle(step = step).first
            }
        }
        trace.writeSummary(JSONObject().apply {
            put("run", runId); put("seed", seed); put("steps", steps); put("fixture", fixture)
            put("signatures", JSONArray(signatures.toList())); put("violationsBySeverity", JSONObject(counts as Map<*, *>))
            stoppedFor?.let { put("stoppedFor", it) }
        })
        Log.i(Tag, "Explorer $runId finished: ${signatures.size} signatures, violations=$counts, stopped=$stoppedFor")
    }

    /**
     * Deterministic sweep: walks to every listed screen on purpose and runs
     * the same property checker there. Run it once per environment (text
     * size, dark mode, data) with `-e explorerFixture worst` and friends.
     */
    @Test
    fun sweepScreens() {
        val fixture = args.getString("explorerFixture") ?: "worst"
        val runId = args.getString("explorerRun") ?: "sweep-$fixture"
        val only = args.getString("explorerRoutes")?.split(",")?.toSet()
        val out = outputDir(runId)
        val trace = TraceWriter(out)
        val d = launch(fixture)
        d.settle(maxMillis = 6_000)
        val counts = HashMap<String, Int>()
        val reached = mutableListOf<String>()
        val missed = mutableListOf<String>()
        for ((name, steps) in SweepRoutes.all) {
            if (only != null && name !in only) continue
            returnHome(d)
            var failedAt: String? = null
            for (step in steps) {
                if (!SweepRoutes.perform(d, step)) { failedAt = step; break }
                d.settle()
            }
            val (snap, settled) = d.settle()
            d.frames.drain()
            val violations = if (failedAt == null) ExplorerInvariants.always(snap) else emptyList()
            val shot = screenshot(d, out, name)
            if (failedAt == null) reached += name else missed += "$name ($failedAt)"
            violations.forEach { counts.merge(it.severity.name, 1, Int::plus) }
            trace.write(JSONObject().apply {
                put("run", runId); put("route", name); put("signature", snap.signature); put("settled", settled)
                failedAt?.let { put("failedAt", it) }
                put("violations", violations.toJsonArray())
                shot?.let { put("screenshot", it) }
            })
            if (crash.get() != null) break
        }
        trace.writeSummary(JSONObject().apply {
            put("run", runId); put("fixture", fixture)
            put("reached", JSONArray(reached)); put("missed", JSONArray(missed))
            put("violationsBySeverity", JSONObject(counts as Map<*, *>))
        })
    }

    /**
     * P10: at chosen moments where content changes under the user (a digit
     * typed, Max, an over-balance note, a validation error), the controls
     * they did not touch keep their frames.
     */
    @Test
    fun layoutShiftMoments() {
        val fixture = args.getString("explorerFixture") ?: "funded"
        val runId = args.getString("explorerRun") ?: "shift-$fixture"
        val out = outputDir(runId)
        val trace = TraceWriter(out)
        val d = launch(fixture)
        d.settle(maxMillis = 6_000)
        for ((name, route, action) in SweepRoutes.shiftMoments) {
            returnHome(d)
            val reached = route.all { step -> SweepRoutes.perform(d, step).also { d.settle() } }
            val before = d.settle().first
            val acted = reached && SweepRoutes.perform(d, action)
            val after = d.settle().first
            val moved = if (acted) ExplorerInvariants.shift(before, after, action) else emptyList()
            screenshot(d, out, name)
            trace.write(JSONObject().apply {
                put("run", runId); put("moment", name); put("reached", reached); put("acted", acted)
                put("before", before.signature); put("after", after.signature)
                put("violations", moved.toJsonArray())
            })
        }
    }

    private fun returnHome(d: ExplorerDriver) {
        repeat(7) {
            val s = d.snapshot()
            if (s.screenTag == "cashu.screen.wallet" && !s.modal && !s.keyboard) return
            d.back()
            d.settle(maxMillis = 2_000)
        }
    }

    private fun perform(d: ExplorerDriver, action: XAction) {
        when (action) {
            is XAction.Tap -> d.tap(action.node, d.lastViewport)
            is XAction.DoubleTap -> d.doubleTap(action.node)
            is XAction.Type -> d.type(action.node, action.text, action.ime)
            is XAction.Scroll -> d.scroll(action.node, action.down)
            is XAction.Back -> d.back()
            is XAction.Recreate -> d.recreate()
            is XAction.BackgroundForeground -> d.backgroundForeground()
            is XAction.TapEmpty -> d.tapAt(action.x, action.y)
        }
    }

    private fun launch(fixture: String): ExplorerDriver {
        val roots = installRootRegistry()
        val f = when (fixture) {
            "seeded" -> AppTestFixture.launch(FixtureMode.SeededWithoutMint)
            // Onboarding: the ASCII field animates without end, which this
            // driver tolerates because it never waits for Compose to go idle.
            "empty" -> AppTestFixture.launch(FixtureMode.EmptyWallet)
            "seededmint" -> AppTestFixture.launch(FixtureMode.SeededWithMint)
            "multiunit" -> AppTestFixture.launch(FixtureMode.FundedWithHistory, supportedUnits = listOf("sat", "usd", "eur"))
            "methods" -> AppTestFixture.launch(
                FixtureMode.FundedWithHistory,
                supportedMintMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Bolt12, PaymentMethodKind.Onchain),
            )
            "worst" -> AppTestFixture.launch(FixtureMode.FundedWithHistory).also { seedWorstCase(it) }
            else -> AppTestFixture.launch(FixtureMode.FundedWithHistory)
        }
        launched = f
        val d = ExplorerDriver(f.scenario, roots)
        driver = d
        d.start()
        return d
    }

    private fun outputDir(runId: String): File {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        return File(base, "explorer/$runId").apply { deleteRecursively(); mkdirs() }
    }

    private fun screenshot(d: ExplorerDriver, dir: File, name: String): String? {
        val f = File(dir, "$name.png")
        return if (runCatching { d.device.takeScreenshot(f) }.getOrDefault(false)) f.name else null
    }

    companion object {
        const val Tag = "Explorer"

        /** Worst-case data: a ten-digit balance and a long, varied history. */
        fun seedWorstCase(f: LaunchedFixture) {
            val fake = f.fakeGateway ?: return
            val mint = FakeWalletGateway.TestMintUrl
            fake.setBalance(mint, 1_234_567_890L)
            val kinds = TransactionKind.entries
            val statuses = TransactionStatus.entries
            repeat(40) { i ->
                fake.addTransaction(
                    WalletTransaction(
                        id = "worst-$i",
                        amount = if (i % 3 == 0) 987_654_321L else (i + 1) * 1_111L,
                        type = if (i % 2 == 0) TransactionType.Incoming else TransactionType.Outgoing,
                        kind = kinds[i % kinds.size],
                        dateEpochMillis = 1_750_000_000_000 - i * 3_600_000L,
                        memo = if (i % 4 == 0) "A very long memo that keeps going ".repeat(6).trim() else "Memo $i",
                        status = statuses[i % statuses.size],
                        mintUrl = mint,
                        fee = if (i % 5 == 0) 12_345 else 0,
                        invoice = if (kinds[i % kinds.size] == TransactionKind.Lightning) "lnbc${i}n1worstcase" else null,
                    ),
                )
            }
            runBlocking {
                f.container.walletManager.refreshBalance()
                f.container.walletManager.loadTransactions()
            }
        }
    }
}
