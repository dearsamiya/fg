package com.csm.ai

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import com.csm.ai.catcompanion.CatOverlayService
import com.csm.ai.catcompanion.TwostrangersAccessibilityService
import com.csm.ai.ui.AppRoot
import com.csm.ai.ui.AppViewModel

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val overlayEnabled = mutableStateOf(false)
    private val accessibilityEnabled = mutableStateOf(false)
    private var enableAfterPermission = false

    private val overlaySettingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            resumeOverlayRequest()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppRoot(
                vm = vm,
                overlayEnabled = overlayEnabled.value,
                accessibilityEnabled = accessibilityEnabled.value,
                onAccessibilitySettings = ::openAccessibilitySettings,
                onWebsiteAutoReplyToggle = vm::updateWebsiteAutoReply,
                onOverlayToggle = ::toggleOverlay,
                onSignOut = ::signOut
            )
        }
    }

    override fun onResume() {
        super.onResume()
        resumeOverlayRequest()
        accessibilityEnabled.value = TwostrangersAccessibilityService.isEnabled(this)
        vm.refreshAutomationState()
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun toggleOverlay() {
        if (overlayEnabled.value) {
            getSharedPreferences(CatOverlayService.PREFS, MODE_PRIVATE)
                .edit().putBoolean(CatOverlayService.ENABLED_KEY, false).apply()
            CatOverlayService.stop(this)
            overlayEnabled.value = false
            return
        }

        if (Settings.canDrawOverlays(this)) {
            enableOverlay()
        } else {
            enableAfterPermission = true
            overlaySettingsLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
    }

    private fun resumeOverlayRequest() {
        val allowed = Settings.canDrawOverlays(this)
        if (enableAfterPermission) {
            enableAfterPermission = false
            if (allowed) enableOverlay()
            return
        }

        val savedEnabled = getSharedPreferences(CatOverlayService.PREFS, MODE_PRIVATE)
            .getBoolean(CatOverlayService.ENABLED_KEY, false)
        if (savedEnabled && allowed) {
            overlayEnabled.value = true
            CatOverlayService.start(this)
        } else {
            overlayEnabled.value = false
        }
    }

    private fun enableOverlay() {
        getSharedPreferences(CatOverlayService.PREFS, MODE_PRIVATE)
            .edit().putBoolean(CatOverlayService.ENABLED_KEY, true).apply()
        CatOverlayService.start(this)
        overlayEnabled.value = true
    }

    private fun signOut() {
        getSharedPreferences(CatOverlayService.PREFS, MODE_PRIVATE)
            .edit().putBoolean(CatOverlayService.ENABLED_KEY, false).apply()
        CatOverlayService.stop(this)
        overlayEnabled.value = false
        vm.signOut()
    }
}
