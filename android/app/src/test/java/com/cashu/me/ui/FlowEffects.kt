package com.cashu.me.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/**
 * A screen's `LaunchedEffect`s for a test without a screen: each one starts
 * again when its key changes, which cancels the run before it, and all of them
 * end with [scope].
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FlowEffects(private val test: TestScope, private val scope: CoroutineScope) {
    private inner class Effect(val key: () -> Any?, val run: suspend CoroutineScope.() -> Unit) {
        private var started: Any? = this
        private var job: Job? = null

        fun compose(): Boolean {
            val key = key()
            if (key == started) return false
            started = key
            job?.cancel()
            job = scope.launch(block = run)
            return true
        }
    }

    private val effects = mutableListOf<Effect>()

    fun launchedEffect(key: () -> Any?, run: suspend CoroutineScope.() -> Unit) {
        effects += Effect(key, run)
    }

    /** Composes until nothing changes, running everything that is ready to run. */
    fun settle() {
        do {
            val composed = effects.count { it.compose() } > 0
            test.runCurrent()
        } while (composed)
    }
}

/**
 * Waits for an answer without being interrupted by cancellation, like a call
 * that is already with CDK, so a test can deliver the late result a flow has to
 * turn away.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun <T> CompletableDeferred<T>.awaitUninterrupted(): T = suspendCoroutine { continuation ->
    invokeOnCompletion { failure ->
        if (failure == null) continuation.resume(getCompleted()) else continuation.resumeWithException(failure)
    }
}
