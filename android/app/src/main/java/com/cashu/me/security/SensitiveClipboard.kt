package com.cashu.me.security

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import java.util.UUID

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
 * cleared only if the clipboard still holds this exact clip, recognised by a
 * per-copy ID stored in the clip's extras rather than by reading the value back
 * (or reading `primaryClipDescription` during the copy, which returns `null`
 * while SystemUI's biometric prompt still owns focus).
 *
 * The clip's ID and expiry are also kept on disk (never the value), so a clip
 * outlives nothing: if Android ends the process before the two minutes are up,
 * the next launch still clears it.
 */
object SensitiveClipboard {
    const val LIFETIME_MILLIS: Long = 2 * 60 * 1000L

    /** [ClipDescription.EXTRA_IS_SENSITIVE], spelt out so older releases get the same extra (they ignore it). */
    private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    private const val EXTRA_CLIP_ID = "com.cashu.me.EXTRA_SENSITIVE_CLIP_ID"

    private data class Pending(val clipId: String, val expiresAt: Long)

    private const val PREFS = "sensitive_clipboard"
    private const val KEY_CLIP_ID = "clip_id"
    private const val KEY_EXPIRES_AT_WALL = "expires_at_wall"

    private val handler = Handler(Looper.getMainLooper())
    private var pending: Pending? = null
    private var appContext: Context? = null
    private val sweepRunnable = Runnable { appContext?.let { sweep(it, fromForeground = false) } }

    /** Marks [clip] sensitive and tags it with a unique ID before it is placed on the clipboard. */
    fun markSensitive(clip: ClipData): String {
        val clipId = UUID.randomUUID().toString()
        clip.description.extras = PersistableBundle().apply {
            putBoolean(EXTRA_IS_SENSITIVE, true)
            putString(EXTRA_CLIP_ID, clipId)
        }
        return clipId
    }

    /** Starts the two-minute clock for the clip tagged with [clipId]. */
    fun didCopy(context: Context, clipId: String) {
        if (clipId.isBlank()) return
        appContext = context.applicationContext
        pending = Pending(
            clipId = clipId,
            expiresAt = SystemClock.elapsedRealtime() + LIFETIME_MILLIS,
        )
        prefs(context).edit()
            .putString(KEY_CLIP_ID, clipId)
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
        sweep(app, fromForeground = true)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The clip recorded before the process last ended, with what is left of its two minutes. */
    private fun restored(context: Context): Pending? {
        val prefs = prefs(context)
        val clipId = prefs.getString(KEY_CLIP_ID, null)?.takeIf { it.isNotBlank() } ?: return null
        // Bounded both ways, so a clock moved while the app was away can
        // neither keep the clip for longer nor leave it unbounded.
        val remaining = (prefs.getLong(KEY_EXPIRES_AT_WALL, 0L) - System.currentTimeMillis())
            .coerceIn(0L, LIFETIME_MILLIS)
        return Pending(
            clipId = clipId,
            expiresAt = SystemClock.elapsedRealtime() + remaining,
        )
    }

    private fun forget(context: Context) {
        pending = null
        prefs(context).edit().clear().apply()
    }

    private fun sweep(context: Context, fromForeground: Boolean) {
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
            // is in the background. When in the foreground (or below Android 10),
            // an empty answer is final; otherwise wait for the app to return.
            if (fromForeground || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) forget(context)
            return
        }
        forget(context)
        val clipId = description.extras?.getString(EXTRA_CLIP_ID)
        if (clipId != current.clipId) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
    }
}
