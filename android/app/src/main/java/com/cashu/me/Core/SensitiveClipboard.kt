package com.cashu.me.Core

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock

/**
 * Seed phrases and private keys copied from the app.
 *
 * Each such clip is marked sensitive, so Android 13 and later show dots in
 * place of the value in the system's copy preview, and it is taken off the
 * clipboard two minutes after the copy (iOS parity: a local-only pasteboard
 * item that expires).
 *
 * Android lets only the app in front look at the clipboard (Android 10 and
 * later). So when the two minutes run out while the app is in the background,
 * the clip stays until the app is next in front, and is cleared then. It is
 * cleared only if the clipboard still holds this exact clip, recognised by the
 * time it was set rather than by reading the value back, so a later copy is
 * never wiped and Android never reports the app as reading the clipboard.
 *
 * The clip's time and expiry are also kept on disk (two timestamps, never the
 * value), so a clip outlives nothing: if Android ends the process before the
 * two minutes are up, the next launch still clears it.
 */
object SensitiveClipboard {
    const val LIFETIME_MILLIS: Long = 2 * 60 * 1000L

    /** [ClipDescription.EXTRA_IS_SENSITIVE], spelt out so older releases get the same extra (they ignore it). */
    private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    private data class Pending(val clipTimestamp: Long, val expiresAt: Long)

    private const val PREFS = "sensitive_clipboard"
    private const val KEY_CLIP_TIMESTAMP = "clip_timestamp"
    private const val KEY_EXPIRES_AT_WALL = "expires_at_wall"

    private val handler = Handler(Looper.getMainLooper())
    private var pending: Pending? = null
    private var appContext: Context? = null
    private val sweepRunnable = Runnable { appContext?.let(::sweep) }

    /** Marks [clip] sensitive before it is placed on the clipboard. */
    fun markSensitive(clip: ClipData) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(EXTRA_IS_SENSITIVE, true)
        }
    }

    /** Starts the two-minute clock for the clip the app has just set. */
    fun didCopy(context: Context) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val timestamp = runCatching { clipboard.primaryClipDescription?.timestamp }.getOrNull() ?: return
        appContext = context.applicationContext
        pending = Pending(
            clipTimestamp = timestamp,
            expiresAt = SystemClock.elapsedRealtime() + LIFETIME_MILLIS,
        )
        prefs(context).edit()
            .putLong(KEY_CLIP_TIMESTAMP, timestamp)
            .putLong(KEY_EXPIRES_AT_WALL, System.currentTimeMillis() + LIFETIME_MILLIS)
            .apply()
        handler.removeCallbacks(sweepRunnable)
        handler.postDelayed(sweepRunnable, LIFETIME_MILLIS)
    }

    /** Called whenever the app comes back to the front, the first moment it may look again. */
    fun onAppInFront(context: Context) {
        val app = context.applicationContext
        // A fresh process has no clip in memory; one copied before the last
        // process ended is on disk.
        if (pending == null) pending = restored(app) ?: return
        appContext = app
        sweep(app)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The clip recorded before the process last ended, with what is left of its two minutes. */
    private fun restored(context: Context): Pending? {
        val prefs = prefs(context)
        if (!prefs.contains(KEY_CLIP_TIMESTAMP)) return null
        // Bounded both ways, so a clock moved while the app was away can
        // neither keep the clip for longer nor leave it unbounded.
        val remaining = (prefs.getLong(KEY_EXPIRES_AT_WALL, 0L) - System.currentTimeMillis())
            .coerceIn(0L, LIFETIME_MILLIS)
        return Pending(
            clipTimestamp = prefs.getLong(KEY_CLIP_TIMESTAMP, 0L),
            expiresAt = SystemClock.elapsedRealtime() + remaining,
        )
    }

    private fun forget(context: Context) {
        pending = null
        prefs(context).edit().clear().apply()
    }

    private fun sweep(context: Context) {
        val current = pending ?: return
        val now = SystemClock.elapsedRealtime()
        if (now < current.expiresAt) {
            handler.removeCallbacks(sweepRunnable)
            handler.postDelayed(sweepRunnable, current.expiresAt - now)
            return
        }
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val description = runCatching { clipboard.primaryClipDescription }.getOrNull()
        if (description == null) {
            // Either the clipboard is empty, or Android hid it because the app
            // is in the background. Below Android 10 it is never hidden, so
            // an empty answer there is final; otherwise wait for the front.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) forget(context)
            return
        }
        forget(context)
        if (description.timestamp != current.clipTimestamp) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
    }
}
