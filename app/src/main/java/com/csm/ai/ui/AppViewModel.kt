package com.csm.ai.ui

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.csm.ai.BuildConfig
import com.csm.ai.catcompanion.CatAI
import com.csm.ai.catcompanion.TwostrangersAccessibilityService
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val automationPrefs =
        app.getSharedPreferences(TwostrangersAccessibilityService.PREFS, 0)
    private val automationPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        when (key) {
            TwostrangersAccessibilityService.STATUS_KEY ->
                automationStatus = prefs.getString(TwostrangersAccessibilityService.STATUS_KEY, null)
            TwostrangersAccessibilityService.DIAGNOSTICS_KEY ->
                automationDiagnostics = readAutomationDiagnostics(prefs)
            TwostrangersAccessibilityService.AUTO_REPLY_KEY,
            TwostrangersAccessibilityService.AUTO_ENABLED_AT_KEY -> refreshAutomationState()
        }
    }

    var signedIn by mutableStateOf(CatAI.isAuthenticated(app))
        private set
    var messages by mutableStateOf<List<Pair<String, String>>>(emptyList())
        private set
    var signingIn by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var authDiagnostics by mutableStateOf<List<String>>(emptyList())
        private set
    var websiteAutoReply by mutableStateOf(
        app.getSharedPreferences(TwostrangersAccessibilityService.PREFS, 0)
            .getBoolean(TwostrangersAccessibilityService.AUTO_REPLY_KEY, false)
    )
        private set
    var accessibilityEnabled by mutableStateOf(TwostrangersAccessibilityService.isEnabled(app))
        private set
    var automationStatus by mutableStateOf<String?>(null)
        private set
    var automationDiagnostics by mutableStateOf<List<String>>(emptyList())
        private set

    init {
        automationPrefs.registerOnSharedPreferenceChangeListener(automationPrefsListener)
        addAuthDiagnostic("App package: ${app.packageName}")
        addAuthDiagnostic("Cloudflare Worker URL: ${if (BuildConfig.CAT_WORKER_URL.isNotBlank()) "configured" else "missing"}")
        addAuthDiagnostic(if (signedIn) "Worker session: stored" else "Ready for access-password login")
        refreshAutomationState()
        automationDiagnostics = readAutomationDiagnostics(automationPrefs)
        if (signedIn) messages = CatAI.history(app)
    }

    override fun onCleared() {
        automationPrefs.unregisterOnSharedPreferenceChangeListener(automationPrefsListener)
        super.onCleared()
    }

    fun signIn(password: String) {
        if (signingIn) return
        if (password.isBlank()) {
            status = "Worker access password লিখুন।"
            return
        }
        viewModelScope.launch {
            signingIn = true
            status = null
            addAuthDiagnostic("Sending password to configured HTTPS Worker")
            CatAI.login(getApplication(), password) { result ->
                signingIn = false
                result.onSuccess {
                    signedIn = true
                    messages = CatAI.history(getApplication())
                    status = null
                    addAuthDiagnostic("Worker accepted access password; session issued")
                }.onFailure { error ->
                    val detail = diagnosticError(error)
                    status = "Sign-in failed: $detail"
                    addAuthDiagnostic("Worker login failed: $detail")
                    Log.e("CSMAuth", "Worker login failed (${error.javaClass.simpleName})")
                }
            }
        }
    }

    private fun diagnosticError(error: Throwable): String {
        val message = (error.localizedMessage ?: error.javaClass.simpleName)
            .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "[email]")
            .replace(Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"), "[token]")
            .take(240)
        return message
    }

    private fun addAuthDiagnostic(message: String) {
        authDiagnostics = (authDiagnostics + message).takeLast(12)
    }

    fun signOut() {
        updateWebsiteAutoReply(false)
        CatAI.signOut(getApplication())
        signedIn = false
        messages = emptyList()
        addAuthDiagnostic("Worker session cleared")
    }

    fun refreshAutomationState() {
        val context = getApplication<Application>()
        accessibilityEnabled = TwostrangersAccessibilityService.isEnabled(context)
        val prefs = context.getSharedPreferences(TwostrangersAccessibilityService.PREFS, 0)
        websiteAutoReply = prefs.getBoolean(TwostrangersAccessibilityService.AUTO_REPLY_KEY, false)
        automationStatus = prefs.getString(TwostrangersAccessibilityService.STATUS_KEY, null)
        automationDiagnostics = readAutomationDiagnostics(prefs)
        if (websiteAutoReply && !accessibilityEnabled) updateWebsiteAutoReply(false)
    }

    fun updateWebsiteAutoReply(enabled: Boolean) {
        val context = getApplication<Application>()
        accessibilityEnabled = TwostrangersAccessibilityService.isEnabled(context)
        if (enabled && !signedIn) {
            automationStatus = "আগে access password দিয়ে sign in করুন।"
            return
        }
        if (enabled && !accessibilityEnabled) {
            automationStatus = "Auto-reply চালুর আগে Accessibility service enable করুন।"
            return
        }
        val prefs = context.getSharedPreferences(TwostrangersAccessibilityService.PREFS, 0)
        val timestamp = if (enabled) System.currentTimeMillis() else 0L
        prefs.edit()
            .putBoolean(TwostrangersAccessibilityService.AUTO_REPLY_KEY, enabled)
            .putLong(TwostrangersAccessibilityService.AUTO_ENABLED_AT_KEY, timestamp)
            .apply()
        websiteAutoReply = enabled
        automationStatus = if (enabled) {
            "Auto-reply চালু। শুধু Chrome-এর twostrangers.bd chat-এ message পাঠাবে।"
        } else {
            "Auto-reply বন্ধ।"
        }
        prefs.edit().putString(TwostrangersAccessibilityService.STATUS_KEY, automationStatus).apply()
        TwostrangersAccessibilityService.recordDiagnostic(
            context,
            "${System.currentTimeMillis()}|app_toggle|enabled=$enabled accessibility=$accessibilityEnabled signedIn=$signedIn"
        )
    }

    private fun readAutomationDiagnostics(prefs: SharedPreferences): List<String> {
        val entries = runCatching {
            JSONArray(prefs.getString(TwostrangersAccessibilityService.DIAGNOSTICS_KEY, "[]"))
        }.getOrDefault(JSONArray())
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        return (0 until entries.length()).mapNotNull { index ->
            val parts = entries.optString(index).split('|', limit = 3)
            if (parts.size < 3) return@mapNotNull null
            val time = parts[0].toLongOrNull()?.let { formatter.format(Date(it)) } ?: "--:--:--"
            "$time  ${parts[1]}: ${parts[2]}"
        }.takeLast(20).reversed()
    }

    fun send(text: String): Boolean {
        val clean = text.trim()
        if (clean.isBlank() || sending || !signedIn) return false
        if (!CatAI.online(getApplication())) {
            status = "Cloudflare AI chat-এর জন্য ইন্টারনেট সংযোগ দরকার।"
            return false
        }

        status = null
        sending = true
        CatAI.recordUserMessage(getApplication(), clean)
        messages = CatAI.history(getApplication())
        CatAI.ask(getApplication(), clean) { result ->
            sending = false
            messages = CatAI.history(getApplication())
            status = result.exceptionOrNull()?.localizedMessage
                ?.takeIf(String::isNotBlank)
                ?.let { "AI-তে সংযোগ করা যায়নি: $it" }
        }
        return true
    }
}
