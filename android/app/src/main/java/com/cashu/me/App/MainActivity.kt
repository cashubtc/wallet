package com.cashu.me.App

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import com.cashu.me.security.SensitiveClipboard
import com.cashu.me.ui.shell.CashuApp

/** Launchers store this class name for the app's icon, so it can't be renamed or moved. */
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Replaces the default circular launcher-icon splash with a solid canvas
        // that matches the Compose LoadingScreen (light/dark via values-night).
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A consumed launch link must not navigate again when Android recreates
        // the activity (rotation, theme change, or process state restoration).
        // New links delivered to the running activity are handled below.
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            CashuApp(containerFlow = (application as CashuWalletApplication).container)
        }
    }

    override fun onResume() {
        super.onResume()
        // When returning directly into a ModalBottomSheet dialog window,
        // `onWindowFocusChanged` does not fire on the activity until the sheet
        // closes. Post a foreground check once focus settles.
        window.decorView.post { SensitiveClipboard.onAppInFront(this) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The first moment Android lets the app look at the clipboard again,
        // so a copied seed or key that outlived its two minutes is cleared.
        if (hasFocus) SensitiveClipboard.onAppInFront(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            (application as CashuWalletApplication).handleDeepLink(intent.dataString)
        }
    }
}
