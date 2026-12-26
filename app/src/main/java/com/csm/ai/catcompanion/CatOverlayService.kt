package com.csm.ai.catcompanion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.csm.ai.MainActivity
import com.csm.ai.R
import kotlin.math.abs

class CatOverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null
    private var messages: LinearLayout? = null
    private var messageScroll: ScrollView? = null
    private var input: EditText? = null
    private var status: TextView? = null
    private var sending = false
    private var webButton: TextView? = null
    private var textTarget: TextView? = null
    private var sendTarget: TextView? = null
    private var assistPanel: LinearLayout? = null
    private var incomingField: EditText? = null
    private var replyField: EditText? = null
    private var assistStatus: TextView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val automationPrefs by lazy {
        getSharedPreferences(TwostrangersAccessibilityService.PREFS, MODE_PRIVATE)
    }
    private val automationPrefsListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            when (key) {
                TwostrangersAccessibilityService.WEBSITE_HOST_ACTIVE_KEY -> updateAssistControlVisibility()
                TwostrangersAccessibilityService.ASSIST_RESULT_KEY -> assistStatus?.text =
                    prefs.getString(key, "").orEmpty()
            }
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(NOTIFICATION_ID, buildNotification())
        automationPrefs.registerOnSharedPreferenceChangeListener(automationPrefsListener)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(ENABLED_KEY, true).apply()
        showBubble()
        showAssistControls()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        automationPrefs.unregisterOnSharedPreferenceChangeListener(automationPrefsListener)
        hideAssistPanel()
        hidePanel()
        bubble?.let { runCatching { windowManager?.removeView(it) } }
        bubble = null
        removeAssistControls()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(ENABLED_KEY, false).apply()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun shape(color: Int, radiusDp: Int, stroke: Int = Color.TRANSPARENT) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
        }

    private fun overlayParams(width: Int, height: Int, flags: Int, gravity: Int) =
        WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            this.gravity = gravity
            x = dp(16)
            y = dp(180)
        }

    private fun showBubble() {
        if (bubble != null) return
        val view = TextView(this).apply {
            text = "AI"
            textSize = 17f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF6847D7.toInt())
                setStroke(dp(2), 0xFFE0D7FF.toInt())
            }
            contentDescription = "Open AI chat"
        }
        val params = overlayParams(
            dp(BUBBLE_SIZE_DP),
            dp(BUBBLE_SIZE_DP),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            Gravity.TOP or Gravity.START
        )
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        params.x = (startX + dx).coerceIn(0, resources.displayMetrics.widthPixels - dp(BUBBLE_SIZE_DP))
                        params.y = (startY + dy).coerceIn(0, resources.displayMetrics.heightPixels - dp(BUBBLE_SIZE_DP))
                        runCatching { windowManager?.updateViewLayout(v, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) v.performClick()
                    true
                }
                else -> true
            }
        }
        view.setOnClickListener { showPanel() }
        runCatching {
            windowManager?.addView(view, params)
            bubble = view
        }
    }

    private fun showAssistControls() {
        if (webButton != null) return
        webButton = createTarget("WEB", dp(16), dp(240)) { showAssistPanel() }
        textTarget = createTarget(
            "TEXT",
            dp(16),
            resources.displayMetrics.heightPixels - dp(250),
            ::requestFillComposer
        )
        sendTarget = createTarget(
            "SEND",
            resources.displayMetrics.widthPixels - dp(88),
            resources.displayMetrics.heightPixels - dp(250),
            ::requestSendAtTarget
        )
        listOfNotNull(webButton, textTarget, sendTarget).forEach { view ->
            runCatching { windowManager?.addView(view, view.tag as WindowManager.LayoutParams) }
        }
        updateAssistControlVisibility()
    }

    private fun createTarget(label: String, x: Int, y: Int, action: () -> Unit): TextView {
        val params = overlayParams(
            dp(64),
            dp(48),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            Gravity.TOP or Gravity.START
        ).apply {
            this.x = x.coerceIn(0, resources.displayMetrics.widthPixels - dp(64))
            this.y = y.coerceIn(0, resources.displayMetrics.heightPixels - dp(48))
        }
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val key = when (label) {
            "TEXT" -> POSITION_TEXT_KEY
            "SEND" -> POSITION_SEND_KEY
            else -> POSITION_WEB_KEY
        }
        if (prefs.contains("${key}_x")) params.x = prefs.getInt("${key}_x", params.x)
        if (prefs.contains("${key}_y")) params.y = prefs.getInt("${key}_y", params.y)
        params.x = params.x.coerceIn(0, resources.displayMetrics.widthPixels - dp(64))
        params.y = params.y.coerceIn(0, resources.displayMetrics.heightPixels - dp(48))
        val view = TextView(this).apply {
            text = label
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = shape(if (label == "SEND") 0xFF168D68.toInt() else 0xFF6847D7.toInt(), 14, Color.WHITE)
            elevation = dp(8).toFloat()
            contentDescription = when (label) {
                "TEXT" -> "Fill website message box with AI reply; drag to the website composer"
                "SEND" -> "Send website reply; drag over the website send button"
                else -> "Open manual website reply helper"
            }
            tag = params
            setOnClickListener { action() }
        }
        var downX = 0f
        var downY = 0f
        var startX = params.x
        var startY = params.y
        var moved = false
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        params.x = (startX + dx).coerceIn(0, resources.displayMetrics.widthPixels - dp(64))
                        params.y = (startY + dy).coerceIn(0, resources.displayMetrics.heightPixels - dp(48))
                        runCatching { windowManager?.updateViewLayout(v, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        prefs.edit().putInt("${key}_x", params.x).putInt("${key}_y", params.y).apply()
                    } else {
                        v.performClick()
                    }
                    true
                }
                else -> true
            }
        }
        return view
    }

    private fun updateAssistControlVisibility() {
        val hostActive = automationPrefs.getBoolean(
            TwostrangersAccessibilityService.WEBSITE_HOST_ACTIVE_KEY,
            false
        )
        listOfNotNull(webButton, textTarget, sendTarget).forEach {
            it.visibility = if (hostActive) View.VISIBLE else View.GONE
        }
    }

    private fun removeAssistControls() {
        listOfNotNull(webButton, textTarget, sendTarget).forEach {
            runCatching { windowManager?.removeView(it) }
        }
        webButton = null
        textTarget = null
        sendTarget = null
    }

    private fun showAssistPanel() {
        if (assistPanel != null) return
        if (!CatAI.isAuthenticated(this)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val manager = windowManager ?: return
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = shape(0xFF171522.toInt(), 20, 0xFF7659D6.toInt())
            elevation = dp(12).toFloat()
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = "Manual website reply"
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = "×"
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = "Close website reply helper"
            setOnClickListener { hideAssistPanel() }
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        card.addView(header)
        card.addView(TextView(this).apply {
            text = "Website থেকে message copy করে এখানে paste করুন; AI reply বানান। TEXT control-টি composer-এ drag/tap, SEND-টি send arrow-এ drag/tap করুন।"
            textSize = 12f
            setTextColor(0xFFB4B1C2.toInt())
        })

        val incoming = assistEditText("Copy/paste stranger message")
        incomingField = incoming
        card.addView(incoming, fieldParams())
        val generate = TextView(this).apply {
            text = "Generate AI reply"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = shape(0xFF6847D7.toInt(), 14)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { generateWebsiteReply() }
        }
        card.addView(generate, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        val reply = assistEditText("AI reply (you can edit before sending)")
        replyField = reply
        card.addView(reply, fieldParams())
        card.addView(TextView(this).apply {
            text = "Drag TEXT over the chat input. Drag SEND over the site's send arrow."
            textSize = 12f
            setTextColor(0xFFB4B1C2.toInt())
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        assistStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFB8E5C5.toInt())
            text = automationPrefs.getString(TwostrangersAccessibilityService.ASSIST_RESULT_KEY, "").orEmpty()
        }
        card.addView(assistStatus)
        val params = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.92f).toInt().coerceAtMost(dp(420)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        runCatching {
            manager.addView(card, params)
            assistPanel = card
            automationPrefs.getString(TwostrangersAccessibilityService.ASSIST_REPLY_KEY, null)?.let {
                replyField?.setText(it)
            }
        }.onFailure {
            assistStatus?.text = "Website helper খুলতে পারিনি।"
        }
    }

    private fun assistEditText(hintText: String) = EditText(this).apply {
        hint = hintText
        setHintTextColor(0xFFAAA7B8.toInt())
        setTextColor(Color.WHITE)
        textSize = 14f
        minLines = 2
        maxLines = 4
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        background = shape(0xFF242231.toInt(), 12)
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    private fun fieldParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(8) }

    private fun generateWebsiteReply() {
        val incoming = incomingField?.text?.toString()?.trim().orEmpty()
        if (incoming.isBlank() || sending) {
            assistStatus?.text = "আগে stranger-এর message paste করুন।"
            return
        }
        if (!CatAI.online(this)) {
            assistStatus?.text = "Internet, Worker URL বা sign-in session check করুন।"
            return
        }
        sending = true
        assistStatus?.text = "AI reply তৈরি হচ্ছে…"
        CatAI.askWebsite(this, incoming, emptyList(), false) { result ->
            sending = false
            result.onSuccess { reply ->
                replyField?.setText(reply)
                automationPrefs.edit()
                    .putString(TwostrangersAccessibilityService.ASSIST_REPLY_KEY, reply)
                    .putString(TwostrangersAccessibilityService.ASSIST_RESULT_KEY, "Reply তৈরি হয়েছে; edit করে TEXT control চাপুন।")
                    .apply()
            }.onFailure { error ->
                assistStatus?.text = "AI reply হয়নি: ${error.message?.take(160).orEmpty()}"
            }
        }
    }

    private fun requestFillComposer() {
        val reply = replyField?.text?.toString()?.trim()
            ?.takeIf(String::isNotBlank)
            ?: automationPrefs.getString(TwostrangersAccessibilityService.ASSIST_REPLY_KEY, null).orEmpty()
        if (reply.isBlank()) {
            automationPrefs.edit()
                .putString(TwostrangersAccessibilityService.ASSIST_RESULT_KEY, "আগে WEB control-এ message দিয়ে AI reply তৈরি করুন।")
                .apply()
            return
        }
        val params = textTarget?.tag as? WindowManager.LayoutParams ?: return
        val view = textTarget ?: return
        val x = params.x + maxOf(view.width, dp(64)) / 2
        val y = params.y + maxOf(view.height, dp(48)) / 2
        automationPrefs.edit()
            .putString(TwostrangersAccessibilityService.ASSIST_REPLY_KEY, reply)
            .putInt(TwostrangersAccessibilityService.ASSIST_TEXT_X_KEY, x)
            .putInt(TwostrangersAccessibilityService.ASSIST_TEXT_Y_KEY, y)
            .putString(TwostrangersAccessibilityService.ASSIST_ACTION_KEY, TwostrangersAccessibilityService.ASSIST_FILL_ACTION)
            .apply()
        runCatching { windowManager?.removeView(view) }
        sendBroadcast(Intent(TwostrangersAccessibilityService.ACTION_ASSIST_COMMAND).setPackage(packageName))
        mainHandler.postDelayed({
            textTarget?.let { target ->
                runCatching {
                    if (target.parent == null) {
                        windowManager?.addView(target, target.tag as WindowManager.LayoutParams)
                    }
                }
            }
        }, 1_000L)
    }

    private fun requestSendAtTarget() {
        val params = sendTarget?.tag as? WindowManager.LayoutParams ?: return
        val view = sendTarget ?: return
        val x = params.x + maxOf(view.width, dp(64)) / 2
        val y = params.y + maxOf(view.height, dp(48)) / 2
        automationPrefs.edit()
            .putInt(TwostrangersAccessibilityService.ASSIST_SEND_X_KEY, x)
            .putInt(TwostrangersAccessibilityService.ASSIST_SEND_Y_KEY, y)
            .putString(TwostrangersAccessibilityService.ASSIST_ACTION_KEY, TwostrangersAccessibilityService.ASSIST_SEND_ACTION)
            .apply()
        runCatching { windowManager?.removeView(view) }
        sendBroadcast(Intent(TwostrangersAccessibilityService.ACTION_ASSIST_COMMAND).setPackage(packageName))
        mainHandler.postDelayed({
            sendTarget?.let { target ->
                runCatching {
                    if (target.parent == null) {
                        windowManager?.addView(target, target.tag as WindowManager.LayoutParams)
                    }
                }
            }
        }, 1_000L)
    }

    private fun hideAssistPanel() {
        assistPanel?.let { runCatching { windowManager?.removeView(it) } }
        assistPanel = null
        incomingField = null
        replyField = null
        assistStatus = null
    }

    private fun showPanel() {
        if (panel != null) return
        if (!CatAI.isAuthenticated(this)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val manager = windowManager ?: return
        val panelWidth = (resources.displayMetrics.widthPixels * 0.92f).toInt().coerceAtMost(dp(420))
        val panelHeight = (resources.displayMetrics.heightPixels * 0.72f).toInt().coerceAtMost(dp(680))

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(12))
            background = shape(0xFF171522.toInt(), 24, 0xFF7659D6.toInt())
            elevation = dp(12).toFloat()
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "AI Chat"
            textSize = 19f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = "−"
            textSize = 27f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = "Minimize chat"
            setOnClickListener { hidePanel() }
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        card.addView(header)

        val transcript = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(8), dp(2), dp(8))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(transcript)
        }
        card.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = dp(4); bottomMargin = dp(8) })
        messages = transcript
        messageScroll = scroll

        val state = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFFFB8B8.toInt())
        }
        status = state
        card.addView(state, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(5) })

        val composer = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = shape(0xFF242231.toInt(), 18)
            setPadding(dp(8), dp(4), dp(6), dp(4))
        }
        val editor = EditText(this).apply {
            hint = "মেসেজ লিখুন…"
            setHintTextColor(0xFFAAA7B8.toInt())
            setTextColor(Color.WHITE)
            textSize = 15f
            maxLines = 4
            minLines = 1
            background = null
            setPadding(dp(8), dp(8), dp(8), dp(8))
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEND) {
                    sendMessage()
                    true
                } else false
            }
        }
        input = editor
        composer.addView(editor, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        composer.addView(TextView(this).apply {
            text = "➤"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = shape(0xFF6847D7.toInt(), 16)
            setOnClickListener { sendMessage() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        card.addView(composer)

        val params = WindowManager.LayoutParams(
            panelWidth,
            panelHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(24)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        runCatching {
            manager.addView(card, params)
            panel = card
            renderHistory()
        }.onFailure {
            status?.text = "Floating chat খুলতে পারিনি। আবার চেষ্টা করুন।"
        }
    }

    private fun renderHistory() {
        val box = messages ?: return
        box.removeAllViews()
        CatAI.history(this).forEach { (role, text) ->
            val mine = role == "user"
            val bubble = TextView(this).apply {
                this.text = text
                textSize = 15f
                setTextColor(Color.WHITE)
                setPadding(dp(12), dp(9), dp(12), dp(9))
                maxWidth = dp(280)
                background = shape(if (mine) 0xFF6847D7.toInt() else 0xFF2A2937.toInt(), 16)
            }
            box.addView(bubble, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (mine) Gravity.END else Gravity.START
                topMargin = dp(5)
                bottomMargin = dp(5)
            })
        }
        messageScroll?.post { messageScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun sendMessage() {
        val text = input?.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() || sending) return
        if (!CatAI.online(this)) {
            status?.text = "ইন্টারনেট সংযোগ না থাকলে AI উত্তর দিতে পারবে না।"
            status?.setTextColor(0xFFFFB8B8.toInt())
            return
        }

        input?.text?.clear()
        CatAI.recordUserMessage(this, text)
        renderHistory()
        sending = true
        status?.text = "AI উত্তর তৈরি করছে…"
        status?.setTextColor(0xFFB8B3C9.toInt())
        input?.isEnabled = false
        CatAI.ask(this, text) { result ->
            sending = false
            input?.isEnabled = true
            result.onSuccess {
                status?.text = ""
                renderHistory()
            }.onFailure { error ->
                status?.text = error.message?.take(180)
                    ?.takeIf(String::isNotBlank)
                    ?: "Cloudflare AI-তে সংযোগ করা যায়নি। আবার চেষ্টা করুন।"
                status?.setTextColor(0xFFFFB8B8.toInt())
            }
        }
    }

    private fun hidePanel() {
        panel?.let { runCatching { windowManager?.removeView(it) } }
        panel = null
        messages = null
        messageScroll = null
        input = null
        status = null
        sending = false
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Floating AI chat", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder.setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("AI chat is active")
            .setContentText("Tap the floating AI button to chat")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val PREFS = "floating_chat"
        const val ENABLED_KEY = "enabled"
        private const val POSITION_TEXT_KEY = "website_text_target"
        private const val POSITION_SEND_KEY = "website_send_target"
        private const val POSITION_WEB_KEY = "website_web_target"
        private const val CHANNEL_ID = "floating_ai_chat"
        private const val NOTIFICATION_ID = 23
        private const val BUBBLE_SIZE_DP = 56

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, CatOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CatOverlayService::class.java))
        }
    }
}
