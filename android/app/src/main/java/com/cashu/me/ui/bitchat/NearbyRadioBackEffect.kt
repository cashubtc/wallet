package com.cashu.me.ui.bitchat

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import com.cashu.me.Core.Bitchat.BitchatBleAvailability
import com.cashu.me.Core.Bitchat.BitchatPermissions

/**
 * Calls [onReady] when Bluetooth (or, on older Android, Location) is switched back on while the
 * screen is in front. Quick Settings doesn't pause the app, so no resume event would tell.
 */
@Composable
internal fun NearbyRadioBackEffect(onReady: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val currentOnReady by rememberUpdatedState(onReady)
    LifecycleStartEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (BitchatPermissions.evaluate(context) == BitchatBleAvailability.Ready) currentOnReady()
            }
        }
        val changes = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply {
            addAction(LocationManager.MODE_CHANGED_ACTION)
        }
        // Both are sent by the system itself.
        ContextCompat.registerReceiver(context, receiver, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
        onStopOrDispose { context.unregisterReceiver(receiver) }
    }
}
