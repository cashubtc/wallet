package com.cashu.me.test

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.runner.AndroidJUnitRunner
import com.cashu.me.App.UiTestApplication
import java.util.Locale

/**
 * Instrumentation runner that gives app-level tests control of container
 * creation. Android Test Orchestrator launches a fresh process for every test,
 * so an installed fixture can never bleed into the next journey.
 */
class CashuUiTestRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle?) {
        Locale.setDefault(Locale.US)
        super.onCreate(arguments)
    }

    override fun onStart() {
        suppressSystemErrorDialogsOnEmulator()
        super.onStart()
    }

    override fun newApplication(
        classLoader: ClassLoader?,
        className: String?,
        context: Context?,
    ): Application = super.newApplication(
        classLoader,
        UiTestApplication::class.java.name,
        context,
    )

    /**
     * A loaded CI emulator can raise "System UI isn't responding". That dialog
     * takes window focus from the app under test, and every later Espresso or
     * UiAutomator step fails with RootViewWithoutFocusException until someone
     * dismisses it. Hiding system error dialogs makes the framework restart the
     * stalled process instead. Limited to emulators so a developer's own phone
     * keeps its normal crash and ANR dialogs.
     */
    private fun suppressSystemErrorDialogsOnEmulator() {
        if (Build.HARDWARE != "ranchu" && Build.HARDWARE != "goldfish") return
        runCatching {
            val output = uiAutomation.executeShellCommand("settings put global hide_error_dialogs 1")
            // Drain the output so the setting is applied before the first test starts.
            ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
        }.onFailure { Log.w(TAG, "Could not hide system error dialogs", it) }
    }

    private companion object {
        const val TAG = "CashuUiTestRunner"
    }
}
