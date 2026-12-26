package com.csm.ai.catcompanion

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.csm.ai.BuildConfig
import org.json.JSONArray
import java.util.Locale

class TwostrangersAccessibilityService : AccessibilityService() {
    private data class PageMessage(val role: String, val text: String)

    private data class NodeText(
        val text: String,
        val description: String,
        val hint: String,
        val className: String,
        val viewId: String,
        val bounds: Rect,
        val visible: Boolean,
        val editable: Boolean
    )

    private data class PageSnapshot(
        val chatId: String,
        val messages: List<PageMessage>
    )

    private data class PendingReply(
        val chatId: String,
        val generation: Int,
        val said: String,
        val history: List<Pair<String, String>>
    )

    private val handler = Handler(Looper.getMainLooper())
    private val seenIncoming = linkedSetOf<String>()
    private var activeChatId: String? = null
    private var previousMessages = emptyList<PageMessage>()
    private var baselineReady = false
    private var enabledSince = Long.MIN_VALUE
    private var conversationGeneration = 0
    private var autoRepliesInChat = 0
    private var lastReplySentAt = 0L
    private var requestInFlight = false
    private var queuedReply: PendingReply? = null
    private var lastScanFailure: String? = null
    private var lastHostFailure: String? = null
    private var lastHostCheckDetail = "address bar not inspected"
    private var lastWindowDetail: String? = null
    private var lastTreeDetail: String? = null
    private var firstChromeEventRecorded = false
    private var assistReceiverRegistered = false
    private val assistCommandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            handler.post { processAssistCommand() }
        }
    }
    private val scanTask = Runnable { scanCurrentPage() }
    private val throttledReplyTask = Runnable { sendQueuedReply() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val filter = IntentFilter(ACTION_ASSIST_COMMAND)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(assistCommandReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(assistCommandReceiver, filter)
        }
        assistReceiverRegistered = true
        trace("service_connected", "Chrome-only accessibility service connected")
        writeStatus("Accessibility service চালু। Chrome-এ twostrangers.bd খুলুন।")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() != CHROME_PACKAGE) return
        if (isAutoReplyEnabled() && !firstChromeEventRecorded) {
            trace("chrome_event_received", "type=${event.eventType}")
            firstChromeEventRecorded = true
        }
        handler.removeCallbacks(scanTask)
        handler.postDelayed(scanTask, SCAN_DEBOUNCE_MS)
    }

    override fun onInterrupt() {
        queuedReply = null
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        queuedReply = null
        setWebsiteHostActive(false)
        if (assistReceiverRegistered) {
            unregisterReceiver(assistCommandReceiver)
            assistReceiverRegistered = false
        }
        super.onDestroy()
    }

    private fun processAssistCommand() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val action = prefs.getString(ASSIST_ACTION_KEY, null) ?: return
        val reply = prefs.getString(ASSIST_REPLY_KEY, null).orEmpty().trim().take(MAX_REPLY_CHARS)
        val textX = prefs.getInt(ASSIST_TEXT_X_KEY, -1)
        val textY = prefs.getInt(ASSIST_TEXT_Y_KEY, -1)
        val targetX = prefs.getInt(ASSIST_SEND_X_KEY, -1)
        val targetY = prefs.getInt(ASSIST_SEND_Y_KEY, -1)
        prefs.edit().remove(ASSIST_ACTION_KEY).apply()

        if (reply.isBlank()) {
            setAssistResult("AI reply খালি—আগে message থেকে reply তৈরি করুন।")
            return
        }
        if (!isEnabled(this)) {
            setAssistResult("Accessibility service চালু নেই।")
            return
        }
        val root = chromeWindowRoot()
        if (root == null) {
            setAssistResult("Chrome window পাওয়া যায়নি; Chrome chat সামনে আনুন।")
            return
        }
        try {
            if (!hasVerifiedTwostrangersAddress(root)) {
                setAssistResult("Chrome address bar-এ twostrangers.bd নেই।")
                return
            }
            val nodes = collectNodeText(root)
            val snapshot = makeSnapshot(nodes)
            if (action == ASSIST_FILL_ACTION) {
                var accepted = false
                walk(root) { node ->
                    if (!isComposer(node, resources.displayMetrics.heightPixels)) return@walk false
                    val args = Bundle().apply {
                        putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            reply
                        )
                    }
                    accepted = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    if (accepted) {
                        trace(
                            "assist_reply_filled",
                            "chat=${snapshot?.chatId ?: "unknown"} replyLength=${reply.length} bounds=${Rect().also(node::getBoundsInScreen).flattenToString()}"
                        )
                    }
                    accepted
                }
                if (accepted) {
                    trace("assist_reply_filled", "chat=${snapshot?.chatId ?: "unknown"} replyLength=${reply.length}")
                    setAssistResult("AI reply message box-এ বসানো হয়েছে। SEND control-এ tap করুন।")
                    return
                }
                trace("assist_fill_fallback", "composerCandidates=${nodes.count { isComposer(it, resources.displayMetrics.heightPixels) }}")
                if (textX !in 0 until resources.displayMetrics.widthPixels ||
                    textY !in 0 until resources.displayMetrics.heightPixels
                ) {
                    setAssistResult("Composer accessibility-তে ধরা পড়েনি; TEXT control-টি box-এর উপর drag করে আবার tap করুন।")
                    return
                }
                dispatchAssistFillAt(textX, textY, reply)
                return
            }
            if (action != ASSIST_SEND_ACTION) {
                trace("assist_unknown_action", action)
                return
            }
            if (snapshot == null) {
                setAssistResult("Chat ID বা message box পড়তে পারিনি; SEND করা হয়নি।")
                return
            }

            val composerTexts = nodes.asSequence()
                .filter { isComposer(it, resources.displayMetrics.heightPixels) }
                .map { it.text.trim() }
                .filter(String::isNotBlank)
                .toList()
            if (reply !in composerTexts) {
                trace(
                    "assist_send_blocked",
                    "composerMismatch replyLength=${reply.length} candidateLengths=${composerTexts.map(String::length).take(4)}"
                )
                setAssistResult("Composer-এ AI reply নেই—SEND বন্ধ রাখা হয়েছে। TEXT control-এ tap করুন।")
                return
            }
            if (targetX !in 0 until resources.displayMetrics.widthPixels ||
                targetY !in 0 until resources.displayMetrics.heightPixels
            ) {
                setAssistResult("SEND control-এর position ঠিক নয়; control-টি website-এর send icon-এর উপর রাখুন।")
                return
            }
            trace("assist_send_tap", "chat=${snapshot.chatId} x=$targetX y=$targetY replyLength=${reply.length}")
            dispatchAssistSend(targetX, targetY, snapshot.chatId, reply)
        } finally {
            root.recycle()
        }
    }

    private fun dispatchAssistFillAt(x: Int, y: Int, reply: String) {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, SEND_TAP_DURATION_MS))
            .build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                val root = chromeWindowRoot()
                if (root == null) {
                    setAssistResult("Composer tap হয়েছে, কিন্তু Chrome field পড়া যায়নি।")
                    return
                }
                var typed = false
                try {
                    walk(root) { node ->
                        val isFocusedEditable = node.isFocused &&
                            (node.isEditable || node.className?.toString()?.endsWith("EditText") == true)
                        if (!isFocusedEditable &&
                            !isComposer(node, resources.displayMetrics.heightPixels)
                        ) return@walk false
                        val args = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                reply
                            )
                        }
                        typed = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                        typed
                    }
                } finally {
                    root.recycle()
                }
                trace("assist_reply_filled_by_tap", "typed=$typed replyLength=${reply.length}")
                setAssistResult(
                    if (typed) "AI reply message box-এ বসানো হয়েছে। SEND control-এ tap করুন।"
                    else "Composer-এ tap করেছি, কিন্তু reply বসেনি; Chrome field support নাও করতে পারে।"
                )
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                trace("assist_fill_tap_cancelled", "x=$x y=$y")
                setAssistResult("Composer tap cancel হয়েছে; TEXT control আবার tap করুন।")
            }
        }, null)
        trace("assist_fill_tap_dispatched", "accepted=$accepted x=$x y=$y")
        if (!accepted) setAssistResult("Android tap গ্রহণ করেনি; Accessibility permission check করুন।")
    }

    private fun dispatchAssistSend(x: Int, y: Int, chatId: String, reply: String) {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, SEND_TAP_DURATION_MS))
            .build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                trace("assist_send_gesture_completed", "chat=$chatId x=$x y=$y")
                setAssistResult("Send tap হয়েছে; chat-এ পৌঁছেছে কি না যাচাই করছি…")
                verifyManualReply(chatId, reply, 0)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                trace("assist_send_gesture_cancelled", "chat=$chatId x=$x y=$y")
                setAssistResult("Send tap cancel হয়েছে; আবার চেষ্টা করুন।")
            }
        }, null)
        trace("assist_send_gesture_dispatched", "accepted=$accepted x=$x y=$y")
        if (!accepted) setAssistResult("Android gesture tap গ্রহণ করেনি; Accessibility permission check করুন।")
    }

    private fun verifyManualReply(chatId: String, reply: String, attempt: Int) {
        handler.postDelayed({
            val root = chromeWindowRoot()
            if (root == null) {
                retryManualVerification(chatId, reply, attempt)
                return@postDelayed
            }
            val sent = try {
                if (!hasVerifiedTwostrangersAddress(root)) {
                    false
                } else {
                    val snapshot = makeSnapshot(collectNodeText(root))
                    snapshot?.chatId == chatId &&
                        snapshot.messages.lastOrNull()?.let {
                            it.role == "assistant" && it.text == reply
                        } == true
                }
            } finally {
                root.recycle()
            }
            if (sent) {
                trace("assist_reply_confirmed", "chat=$chatId replyLength=${reply.length}")
                setAssistResult("Reply chat-এ দেখা গেছে ✓")
            } else {
                retryManualVerification(chatId, reply, attempt)
            }
        }, SEND_VERIFY_DELAY_MS)
    }

    private fun retryManualVerification(chatId: String, reply: String, attempt: Int) {
        if (attempt + 1 < SEND_VERIFY_ATTEMPTS) {
            verifyManualReply(chatId, reply, attempt + 1)
        } else {
            trace("assist_reply_unconfirmed", "chat=$chatId replyLength=${reply.length}")
            setAssistResult("Tap হয়েছে, কিন্তু reply chat-এ confirm হয়নি; diagnostics দেখুন।")
        }
    }

    private fun setAssistResult(message: String) {
        trace("assist_result", message)
        getSharedPreferences(PREFS, MODE_PRIVATE)
            .edit().putString(ASSIST_RESULT_KEY, message).apply()
    }

    private fun scanCurrentPage() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val autoReplyEnabled = prefs.getBoolean(AUTO_REPLY_KEY, false)
        if (!autoReplyEnabled) {
            baselineReady = false
            queuedReply = null
        }

        if (autoReplyEnabled) {
            val currentEnabledSince = prefs.getLong(AUTO_ENABLED_AT_KEY, 0L)
            if (currentEnabledSince != enabledSince) {
                resetConversation()
                enabledSince = currentEnabledSince
            }
        }

        val root = chromeWindowRoot()
        if (root == null) {
            setWebsiteHostActive(false)
            writeStatus("Chrome active window পড়তে পারিনি।")
            scheduleScanPoll()
            return
        }
        try {
            if (!hasVerifiedTwostrangersAddress(root)) {
                setWebsiteHostActive(false)
                if (!autoReplyEnabled) return
                baselineReady = false
                queuedReply = null
                conversationGeneration++
                if (lastHostFailure != "hostNotVerified") {
                    trace("host_not_verified", lastHostCheckDetail)
                    lastHostFailure = "hostNotVerified"
                }
                writeStatus("Auto-reply শুধু Chrome-এর twostrangers.bd page-এ কাজ করে।")
                return
            }
            setWebsiteHostActive(true)
            if (!autoReplyEnabled) return
            lastHostFailure = null

            val nodes = collectNodeText(root)
            val snapshot = makeSnapshot(nodes)
            recordTreeDetail(nodes, snapshot)
            if (snapshot == null) {
                val hasChatId = nodes.any { CHAT_ID.containsMatchIn("${it.text} ${it.description}") }
                val composerCount = nodes.count { isComposer(it, resources.displayMetrics.heightPixels) }
                val detail = "snapshot missing: chatId=$hasChatId composerCandidates=$composerCount nodes=${nodes.size}"
                if (detail != lastScanFailure) {
                    trace("snapshot_not_ready", detail)
                    lastScanFailure = detail
                }
                writeStatus(if (!hasChatId) "Chat ID accessibility-তে পাওয়া যায়নি।" else "Message box accessibility-তে পাওয়া যায়নি।")
                return
            }
            lastScanFailure = null
            writeStatus("Twostrangers.bd chat দেখা হচ্ছে; নতুন incoming message এলে auto-reply হবে।")
            processSnapshot(snapshot)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not read the active chat page", error)
            trace("page_scan_exception", error.javaClass.simpleName)
            writeStatus("Chat page পড়তে সমস্যা হয়েছে। Chrome page আবার খুলুন।")
        } finally {
            root.recycle()
            if (autoReplyEnabled) scheduleScanPoll()
        }
    }

    private fun setWebsiteHostActive(active: Boolean) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(WEBSITE_HOST_ACTIVE_KEY, false) == active) return
        prefs.edit().putBoolean(WEBSITE_HOST_ACTIVE_KEY, active).apply()
        trace("website_host_active", "active=$active")
    }

    private fun processSnapshot(snapshot: PageSnapshot) {
        if (snapshot.chatId != activeChatId) {
            activeChatId = snapshot.chatId
            conversationGeneration++
            previousMessages = snapshot.messages
            baselineReady = true
            autoRepliesInChat = 0
            lastReplySentAt = 0L
            seenIncoming.clear()
            queuedReply = null
            trace(
                "chat_baseline",
                "chat=${snapshot.chatId} bubbles=${snapshot.messages.size} incoming=${snapshot.messages.count { it.role == "user" }} outgoing=${snapshot.messages.count { it.role == "assistant" }} layout=${snapshot.messages.joinToString(",") { "${it.role}:${it.text.length}" }}"
            )
            queueLatestUnansweredIncoming(snapshot)
            return
        }
        if (!baselineReady) {
            previousMessages = snapshot.messages
            baselineReady = true
            trace("baseline_ready", "chat=${snapshot.chatId} bubbles=${snapshot.messages.size}")
            queueLatestUnansweredIncoming(snapshot)
            return
        }

        val commonPrefix = previousMessages.zip(snapshot.messages)
            .takeWhile { (old, current) -> old == current }
            .size
        if (commonPrefix != previousMessages.size) {
            val previousCount = previousMessages.size
            conversationGeneration++
            previousMessages = snapshot.messages
            autoRepliesInChat = 0
            lastReplySentAt = 0L
            seenIncoming.clear()
            queuedReply = null
            trace(
                "transcript_rebased",
                "chat=${snapshot.chatId} previous=$previousCount current=${snapshot.messages.size}; checking latest unanswered incoming"
            )
            queueLatestUnansweredIncoming(snapshot)
            return
        }

        val additions = snapshot.messages.drop(commonPrefix)
        previousMessages = snapshot.messages
        val latestIncoming = additions.lastOrNull { it.role == "user" }
        if (latestIncoming == null) {
            sendQueuedReply()
            return
        }
        trace(
            "incoming_detected",
            "chat=${snapshot.chatId} newBubbles=${additions.size} incomingCount=${additions.count { it.role == "user" }} textLength=${latestIncoming.text.length}"
        )
        queueIncoming(snapshot, latestIncoming)
        sendQueuedReply()
    }

    private fun queueLatestUnansweredIncoming(snapshot: PageSnapshot) {
        val latest = snapshot.messages.lastOrNull()
        if (latest?.role != "user") {
            trace("baseline_no_pending_incoming", "chat=${snapshot.chatId} lastRole=${latest?.role ?: "none"}")
            return
        }
        trace(
            "baseline_pending_incoming",
            "chat=${snapshot.chatId} bubbles=${snapshot.messages.size} latestTextLength=${latest.text.length}"
        )
        queueIncoming(snapshot, latest)
        sendQueuedReply()
    }

    private fun queueIncoming(snapshot: PageSnapshot, latestIncoming: PageMessage) {
        val incomingCount = snapshot.messages.count { it.role == "user" }
        val key = "${snapshot.chatId}|$incomingCount|${latestIncoming.text}"
        if (!seenIncoming.add(key)) {
            sendQueuedReply()
            return
        }
        while (seenIncoming.size > MAX_SEEN_MESSAGES) {
            seenIncoming.remove(seenIncoming.first())
        }

        val lastIndex = snapshot.messages.indexOfLast { it == latestIncoming }
        val history = snapshot.messages.take(lastIndex)
            .map { it.role to it.text }
        queuedReply = PendingReply(snapshot.chatId, conversationGeneration, latestIncoming.text, history)
        trace("reply_queued", "chat=${snapshot.chatId} historyItems=${history.size} incomingLength=${latestIncoming.text.length}")
    }

    private fun sendQueuedReply() {
        if (requestInFlight) return
        val pending = queuedReply ?: return
        if (!isAutoReplyEnabled() || !isEnabled(this) || pending.chatId != activeChatId ||
            pending.generation != conversationGeneration
        ) {
            trace(
                "request_cancelled",
                "autoReply=${isAutoReplyEnabled()} accessibility=${isEnabled(this)} sameChat=${pending.chatId == activeChatId} sameGeneration=${pending.generation == conversationGeneration}"
            )
            queuedReply = null
            return
        }
        if (!CatAI.online(this)) {
            trace(
                "request_blocked",
                "session=${CatAI.isAuthenticated(this)} workerConfigured=${BuildConfig.CAT_WORKER_URL.isNotBlank()} networkValidated=${isNetworkValidated()}"
            )
            writeStatus("AI reply পাঠাতে internet, Worker access-password sign-in ও Cloudflare Worker দরকার।")
            return
        }
        val wait = MIN_SEND_INTERVAL_MS - (System.currentTimeMillis() - lastReplySentAt)
        if (wait > 0) {
            handler.removeCallbacks(throttledReplyTask)
            handler.postDelayed(throttledReplyTask, wait)
            return
        }

        queuedReply = null
        requestInFlight = true
        val firstAutoReply = autoRepliesInChat == 0
        trace(
            "ai_request_start",
            "chat=${pending.chatId} firstReply=$firstAutoReply historyItems=${pending.history.size} messageLength=${pending.said.length}"
        )
        CatAI.askWebsite(this, pending.said, pending.history, firstAutoReply) { result ->
            requestInFlight = false
            val reply = result.getOrElse { error ->
                trace("ai_request_failed", error.localizedMessage ?: error.javaClass.simpleName)
                writeStatus("AI reply তৈরি হয়নি: ${error.localizedMessage ?: "Worker error"}")
                sendQueuedReply()
                return@askWebsite
            }
            if (!isAutoReplyEnabled() || pending.chatId != activeChatId ||
                pending.generation != conversationGeneration
            ) {
                trace(
                    "reply_discarded",
                    "autoReply=${isAutoReplyEnabled()} sameChat=${pending.chatId == activeChatId} sameGeneration=${pending.generation == conversationGeneration}"
                )
                writeStatus("Chat বদলে গেছে বা Auto-reply বন্ধ; reply পাঠানো হয়নি।")
                sendQueuedReply()
                return@askWebsite
            }
            typeAndSend(reply, pending.chatId, pending.generation) { sent ->
                if (sent) {
                    if (firstAutoReply) autoRepliesInChat++
                    lastReplySentAt = System.currentTimeMillis()
                    verifyReplyInTranscript(pending.chatId, pending.generation, reply, 0)
                } else {
                    trace("send_failed", "typeOrClickDidNotComplete")
                    writeStatus("Send action সম্পন্ন হয়নি; diagnostics দেখুন।")
                }
                sendQueuedReply()
            }
        }
    }

    private fun typeAndSend(
        reply: String,
        expectedChatId: String,
        expectedGeneration: Int,
        done: (Boolean) -> Unit
    ) {
        val root = chromeWindowRoot()
        if (root == null) {
            trace("type_aborted", "activeWindowMissing")
            writeStatus("Chrome chat আর active নেই; reply পাঠানো হয়নি।")
            done(false)
            return
        }

        val composerBounds = Rect()
        var typed = false
        try {
            if (!isEnabled(this) || !isAutoReplyEnabled()) {
                trace("type_aborted", "accessibilityOrAutoReplyDisabled")
                done(false)
                return
            }
            if (!hasVerifiedTwostrangersAddress(root)) {
                trace("type_aborted", "hostNoLongerVerified")
                writeStatus("Twostrangers chat বদলে গেছে; reply পাঠানো হয়নি।")
                done(false)
                return
            }
            val nodes = collectNodeText(root)
            val snapshot = makeSnapshot(nodes)
            if (snapshot?.chatId != expectedChatId) {
                trace("type_aborted", "chatIdChangedOrSnapshotMissing")
                writeStatus("Twostrangers chat বদলে গেছে; reply পাঠানো হয়নি।")
                done(false)
                return
            }

            val screenHeight = resources.displayMetrics.heightPixels
            trace(
                "type_attempt",
                "chat=$expectedChatId replyLength=${reply.length} composerCandidates=${nodes.count { isComposer(it, screenHeight) }}"
            )
            walk(root) { node ->
                if (!isComposer(node, screenHeight)) return@walk false
                node.getBoundsInScreen(composerBounds)
                val focused = node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        reply.take(MAX_REPLY_CHARS)
                    )
                }
                typed = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                trace(
                    "composer_set_text",
                    "focused=$focused typed=$typed class=${node.className} viewId=${node.viewIdResourceName.orEmpty().take(80)} bounds=${composerBounds.flattenToString()}"
                )
                true
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not type the AI reply", error)
            trace("type_exception", error.javaClass.simpleName)
            writeStatus("Message box চালাতে সমস্যা হয়েছে; reply পাঠানো হয়নি।")
            done(false)
            return
        } finally {
            root.recycle()
        }

        if (!typed) {
            trace("type_failed", "noComposerAcceptedSetText")
            writeStatus("Message box-এ AI reply বসাতে পারিনি; send করা হয়নি।")
            done(false)
            return
        }

        handler.postDelayed({
            if (!isEnabled(this) || !isAutoReplyEnabled() || expectedChatId != activeChatId ||
                expectedGeneration != conversationGeneration
            ) {
                clearComposer()
                trace("send_cancelled", "autoReplyOrChatChangedBeforeSend")
                writeStatus("Auto-reply বন্ধ হয়েছে; draft মুছে দেওয়া হয়েছে।")
                done(false)
            } else {
                try {
                    clickSendIfStillOnChat(expectedChatId, composerBounds, reply) { sent ->
                        if (!sent) {
                            trace("send_failed", "clickAndGestureUnavailable")
                        }
                        done(sent)
                    }
                } catch (error: RuntimeException) {
                    Log.w(TAG, "Could not click the website send button", error)
                    trace("send_button_not_found", "chat=$expectedChatId composer=${composerBounds.flattenToString()}")
                    writeStatus("Send button খুঁজে পাইনি; message draft হিসেবে আছে।")
                    done(false)
                }
            }
        }, SEND_DELAY_MS)
    }

    private fun clickSendIfStillOnChat(
        expectedChatId: String,
        composerBounds: Rect,
        expectedReply: String,
        done: (Boolean) -> Unit
    ) {
        val root = chromeWindowRoot()
        if (root == null) {
            trace("send_aborted", "chromeWindowMissing")
            done(false)
            return
        }
        try {
            if (root.packageName?.toString() != CHROME_PACKAGE) {
                trace("send_aborted", "activeWindowNotChrome")
                done(false)
                return
            }
            if (!hasVerifiedTwostrangersAddress(root)) {
                trace("send_aborted", "hostNoLongerVerified")
                done(false)
                return
            }
            val nodes = collectNodeText(root)
            if (makeSnapshot(nodes)?.chatId != expectedChatId) {
                trace("send_aborted", "chatIdChangedOrSnapshotMissing")
                done(false)
                return
            }
            val expectedText = expectedReply.take(MAX_REPLY_CHARS).trim()
            val composerTexts = nodes.asSequence()
                .filter { isComposer(it, resources.displayMetrics.heightPixels) }
                .map { it.text.trim() }
                .filter(String::isNotBlank)
                .toList()
            if (expectedText !in composerTexts) {
                trace(
                    "send_aborted",
                    "composerTextMismatch expectedLength=${expectedText.length} candidateLengths=${composerTexts.map(String::length).take(4)}"
                )
                writeStatus("Message box-এ reply-এর text ঠিকমতো নেই; send করা হয়নি।")
                done(false)
                return
            }

            var clicked = false
            var labelledCandidates = 0
            walk(root) { node ->
                if (!node.isClickable || !isSendLabel(node)) return@walk false
                labelledCandidates++
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val sameRow = kotlin.math.abs(bounds.centerY() - composerBounds.centerY()) <=
                    maxOf(composerBounds.height(), dp(36))
                val rightOfInput = bounds.left >= composerBounds.right - dp(4)
                if (!sameRow || !rightOfInput) return@walk false
                clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (clicked) {
                    trace(
                        "send_label_click",
                        "labelledCandidates=$labelledCandidates labelLength=${(node.text?.length ?: 0) + (node.contentDescription?.length ?: 0)} bounds=${bounds.flattenToString()}"
                    )
                }
                clicked
            }
            if (clicked) {
                trace("send_button_clicked", "method=accessibilityLabel")
                done(true)
                return
            }

            var compactCandidates = 0
            walk(root) { node ->
                if (!node.isClickable) return@walk false
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val sameRow = kotlin.math.abs(bounds.centerY() - composerBounds.centerY()) <=
                    maxOf(composerBounds.height(), dp(36))
                val rightOfInput = bounds.left >= composerBounds.right - dp(4)
                val compactButton = bounds.width() in 1..dp(100) && bounds.height() in 1..dp(80)
                if (!sameRow || !rightOfInput || !compactButton) return@walk false
                compactCandidates++
                clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (clicked) {
                    trace(
                        "send_fallback_click",
                        "candidate=$compactCandidates bounds=${bounds.flattenToString()} composer=${composerBounds.flattenToString()}"
                    )
                }
                clicked
            }
            if (clicked) {
                trace("send_button_clicked", "method=nearComposerClickable")
                done(true)
                return
            } else {
                trace(
                    "send_candidates_missing",
                    "labelled=$labelledCandidates compact=$compactCandidates composer=${composerBounds.flattenToString()} clickableNodes=${nodes.count { it.visible && it.viewId.contains("send", true) }}"
                )
            }
            tapSendButton(composerBounds, done)
        } finally {
            root.recycle()
        }
    }

    private fun tapSendButton(composerBounds: Rect, done: (Boolean) -> Unit) {
        val width = resources.displayMetrics.widthPixels
        val height = resources.displayMetrics.heightPixels
        val x = minOf(width - dp(24), composerBounds.right + dp(28))
        val y = composerBounds.centerY()
        if (x <= composerBounds.right || y !in 0 until height) {
            trace("send_gesture_skipped", "invalidTarget x=$x y=$y composer=${composerBounds.flattenToString()}")
            done(false)
            return
        }

        val path = Path().apply {
            moveTo(x.toFloat(), y.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, SEND_TAP_DURATION_MS))
            .build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                trace("send_gesture_completed", "x=$x y=$y")
                writeStatus("Send button tap করা হয়েছে; chat-এ reply পৌঁছেছে কি না যাচাই করুন।")
                done(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                trace("send_gesture_cancelled", "x=$x y=$y")
                done(false)
            }
        }, null)
        trace("send_gesture_dispatched", "accepted=$accepted x=$x y=$y")
        if (!accepted) done(false)
    }

    private fun scheduleScanPoll() {
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (!isAutoReplyEnabled() || power?.isInteractive != true) return
        handler.removeCallbacks(scanTask)
        handler.postDelayed(scanTask, SCAN_POLL_MS)
    }

    private fun verifyReplyInTranscript(
        expectedChatId: String,
        expectedGeneration: Int,
        expectedReply: String,
        attempt: Int
    ) {
        handler.postDelayed({
            if (!isAutoReplyEnabled() || activeChatId != expectedChatId ||
                conversationGeneration != expectedGeneration
            ) {
                trace("send_verification_cancelled", "chatOrAutoReplyChanged")
                return@postDelayed
            }
            val root = chromeWindowRoot()
            if (root == null) {
                retryReplyVerification(expectedChatId, expectedGeneration, expectedReply, attempt)
                return@postDelayed
            }
            val confirmed = try {
                if (!hasVerifiedTwostrangersAddress(root)) {
                    false
                } else {
                    val snapshot = makeSnapshot(collectNodeText(root))
                    snapshot?.chatId == expectedChatId &&
                        snapshot.messages.lastOrNull()?.let {
                            it.role == "assistant" && it.text == expectedReply.take(MAX_REPLY_CHARS).trim()
                        } == true
                }
            } finally {
                root.recycle()
            }
            if (confirmed) {
                trace("reply_confirmed_in_transcript", "chat=$expectedChatId replyLength=${expectedReply.length}")
                writeStatus("AI reply chat-এ দেখা গেছে।")
            } else {
                retryReplyVerification(expectedChatId, expectedGeneration, expectedReply, attempt)
            }
        }, SEND_VERIFY_DELAY_MS)
    }

    private fun retryReplyVerification(
        expectedChatId: String,
        expectedGeneration: Int,
        expectedReply: String,
        attempt: Int
    ) {
        if (attempt + 1 < SEND_VERIFY_ATTEMPTS) {
            trace("send_verification_retry", "attempt=${attempt + 1}")
            verifyReplyInTranscript(expectedChatId, expectedGeneration, expectedReply, attempt + 1)
        } else {
            trace("reply_not_confirmed", "chat=$expectedChatId replyLength=${expectedReply.length}")
            writeStatus("Send tap হয়েছে, কিন্তু chat-এ reply দেখা যায়নি; diagnostics দেখুন।")
        }
    }

    private fun clearComposer() {
        val root = chromeWindowRoot() ?: return
        try {
            walk(root) { node ->
                if (!isComposer(node, resources.displayMetrics.heightPixels)) return@walk false
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
        } finally {
            root.recycle()
        }
    }

    private fun makeSnapshot(nodes: List<NodeText>): PageSnapshot? {
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val composerTop = nodes.asSequence()
            .filter { isComposer(it, screenHeight) }
            .minOfOrNull { it.bounds.top } ?: return null
        val chatHeaderBottom = nodes.firstOrNull {
            it.text.contains("chatting with a stranger", ignoreCase = true)
        }?.bounds?.bottom ?: (screenHeight * 0.16f).toInt()
        val chatId = nodes.asSequence()
            .flatMap { sequenceOf(it.text, it.description) }
            .mapNotNull { CHAT_ID.find(it)?.groupValues?.getOrNull(1) }
            .firstOrNull() ?: return null

        val messages = nodes.asSequence()
            .filter { it.visible && (it.text.isNotBlank() || it.description.isNotBlank()) && !it.editable }
            .filter { (it.text.ifBlank { it.description }).length <= MAX_MESSAGE_CHARS }
            .filter { it.bounds.top > chatHeaderBottom + dp(8) }
            .filter { it.bounds.bottom < composerTop - dp(6) }
            .filter { it.bounds.width() in 1..(screenWidth * 0.90f).toInt() }
            .filterNot { isStaticPageText(it.text.ifBlank { it.description }) }
            .mapNotNull { node ->
                val leftGap = node.bounds.left
                val rightGap = screenWidth - node.bounds.right
                val role = when {
                    leftGap <= dp(40) && rightGap >= dp(24) -> "user"
                    rightGap <= dp(40) && leftGap >= dp(24) -> "assistant"
                    else -> null
                } ?: return@mapNotNull null
                val text = node.text.ifBlank { node.description }.replace(WHITESPACE, " ").trim()
                if (text.isBlank()) return@mapNotNull null
                Triple(node.bounds.top, node.bounds.left, PageMessage(role, text))
            }
            .distinctBy { (top, left, message) -> "$top|$left|${message.role}|${message.text}" }
            .sortedWith(compareBy<Triple<Int, Int, PageMessage>> { it.first }.thenBy { it.second })
            .map { it.third }
            .toList()

        return PageSnapshot(chatId, messages)
    }

    private fun chromeWindowRoot(): AccessibilityNodeInfo? {
        val activeRoot = rootInActiveWindow
        if (activeRoot?.packageName?.toString() == CHROME_PACKAGE) {
            recordWindowDetail("source=activeRoot package=$CHROME_PACKAGE windowCount=${windows.size}")
            return activeRoot
        }
        activeRoot?.recycle()

        val windowDetails = mutableListOf<String>()
        val orderedWindows = windows.sortedByDescending { it.isActive || it.isFocused }
        for (window in orderedWindows) {
            val root = window.root ?: continue
            val packageName = root.packageName?.toString().orEmpty()
            windowDetails += "${window.type}:active=${window.isActive}:focused=${window.isFocused}:$packageName"
            if (packageName == CHROME_PACKAGE) {
                recordWindowDetail("source=windowList count=${orderedWindows.size} selected=${windowDetails.last()}")
                return root
            }
            root.recycle()
        }
        recordWindowDetail("source=windowList count=${orderedWindows.size} roots=${windowDetails.joinToString(",")}")
        return null
    }

    private fun recordWindowDetail(detail: String) {
        if (detail == lastWindowDetail) return
        lastWindowDetail = detail
        trace("accessibility_windows", detail)
    }

    private fun collectNodeText(root: AccessibilityNodeInfo): List<NodeText> {
        val nodes = mutableListOf<NodeText>()
        walk(root) { node ->
            if (nodes.size >= MAX_PAGE_NODES) return@walk true
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            nodes += NodeText(
                text = node.text?.toString()?.trim().orEmpty(),
                description = node.contentDescription?.toString()?.trim().orEmpty(),
                hint = node.hintText?.toString()?.trim().orEmpty(),
                className = node.className?.toString().orEmpty(),
                viewId = node.viewIdResourceName.orEmpty(),
                bounds = bounds,
                visible = node.isVisibleToUser,
                editable = node.isEditable
            )
            false
        }
        return nodes
    }

    private fun recordTreeDetail(nodes: List<NodeText>, snapshot: PageSnapshot?) {
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val textNodes = nodes.filter { it.visible && (it.text.isNotBlank() || it.description.isNotBlank()) }
        val candidateTextNodes = textNodes.count {
            !it.editable && it.bounds.top > screenHeight * 0.16f &&
                it.bounds.bottom < screenHeight * 0.90f &&
                it.bounds.width() in 1..(screenWidth * 0.90f).toInt()
        }
        val chatCandidates = nodes.count {
            CHAT_ID.containsMatchIn("${it.text} ${it.description}")
        }
        val incoming = snapshot?.messages?.count { it.role == "user" } ?: 0
        val outgoing = snapshot?.messages?.count { it.role == "assistant" } ?: 0
        val detail = "nodes=${nodes.size} textNodes=${textNodes.size} editable=${nodes.count { it.editable }} " +
            "chatCandidates=$chatCandidates " +
            "composerCandidates=${nodes.count { isComposer(it, screenHeight) }} " +
            "chatAreaTextCandidates=$candidateTextNodes snapshotMessages=${snapshot?.messages?.size ?: 0} " +
            "incoming=$incoming outgoing=$outgoing"
        if (detail == lastTreeDetail) return
        lastTreeDetail = detail
        trace("accessibility_tree", detail)
    }

    private fun walk(
        node: AccessibilityNodeInfo,
        depth: Int = 0,
        action: (AccessibilityNodeInfo) -> Boolean
    ): Boolean {
        if (depth > MAX_TREE_DEPTH || action(node)) return depth <= MAX_TREE_DEPTH
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val stopped = try {
                walk(child, depth + 1, action)
            } finally {
                child.recycle()
            }
            if (stopped) return true
        }
        return false
    }

    private fun isComposer(node: AccessibilityNodeInfo, screenHeight: Int): Boolean {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.top <= screenHeight * 0.25f || bounds.height() <= 0) return false
        val identity = listOf(node.hintText, node.text, node.contentDescription)
            .joinToString(" ")
            .lowercase(Locale.ROOT)
        val isEditable = node.isEditable || node.className?.toString()?.endsWith("EditText") == true
        return isEditable && (
            identity.contains("type a message") ||
                identity.contains("message") ||
                bounds.top >= screenHeight * 0.42f
            )
    }

    private fun isComposer(node: NodeText, screenHeight: Int): Boolean {
        if (!node.editable && !node.className.endsWith("EditText")) return false
        if (node.bounds.top <= screenHeight * 0.25f || node.bounds.height() <= 0) return false
        val identity = "${node.hint} ${node.text} ${node.description}".lowercase(Locale.ROOT)
        return identity.contains("type a message") ||
            identity.contains("message") ||
            node.bounds.top >= screenHeight * 0.42f
    }

    private fun isSendLabel(node: AccessibilityNodeInfo): Boolean {
        val label = "${node.text ?: ""} ${node.contentDescription ?: ""}".trim()
        return SEND_LABEL.containsMatchIn(label)
    }

    private fun isStaticPageText(text: String): Boolean {
        val normalized = text.lowercase(Locale.ROOT).replace(WHITESPACE, " ").trim()
        return normalized == "ai" ||
            STATIC_TEXT.any { normalized.contains(it) } ||
            normalized.matches(ONLINE_COUNT)
    }

    private fun hasVerifiedTwostrangersAddress(root: AccessibilityNodeInfo): Boolean {
        val width = resources.displayMetrics.widthPixels
        val height = resources.displayMetrics.heightPixels
        var verified = false
        var candidates = 0
        var matchingHost = false
        walk(root) { node ->
            if (!node.isVisibleToUser) return@walk false
            val viewId = node.viewIdResourceName.orEmpty()
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val addressBar = viewId.contains("url_bar", ignoreCase = true) ||
                viewId.contains("location_bar", ignoreCase = true)
            val addressBarRegion = bounds.top >= height * 0.06f &&
                bounds.bottom <= height * 0.20f &&
                bounds.centerX() in (width * 0.20f).toInt()..(width * 0.90f).toInt()
            if (!addressBar && !addressBarRegion) return@walk false

            val value = "${node.text ?: ""} ${node.contentDescription ?: ""}"
            candidates++
            if (TWOSTRANGERS_HOST.containsMatchIn(value)) {
                verified = true
                matchingHost = true
            }
            verified
        }
        lastHostCheckDetail = "addressCandidates=$candidates hostMatch=$matchingHost viewport=${width}x$height"
        return verified
    }

    private fun resetConversation() {
        conversationGeneration++
        activeChatId = null
        previousMessages = emptyList()
        baselineReady = false
        autoRepliesInChat = 0
        seenIncoming.clear()
        queuedReply = null
        lastReplySentAt = 0L
    }

    private fun isAutoReplyEnabled(): Boolean =
        getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(AUTO_REPLY_KEY, false)

    private fun isNetworkValidated(): Boolean {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun trace(event: String, detail: String) {
        val safeDetail = detail.replace(Regex("[\\r\\n]+"), " ").take(180)
        val line = "${System.currentTimeMillis()}|$event|$safeDetail"
        Log.i(TAG, "$event: $safeDetail")
        recordDiagnostic(this, line)
    }

    private fun writeStatus(status: String) {
        val clean = status.take(220)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.getString(STATUS_KEY, null) == clean) return
        prefs.edit().putString(STATUS_KEY, clean).apply()
        trace("status", clean)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val PREFS = "twostrangers_automation"
        const val AUTO_REPLY_KEY = "auto_reply_enabled"
        const val AUTO_ENABLED_AT_KEY = "auto_reply_enabled_at"
        const val STATUS_KEY = "auto_reply_status"
        const val DIAGNOSTICS_KEY = "auto_reply_diagnostics"
        const val ASSIST_REPLY_KEY = "website_assist_reply"
        const val ASSIST_TEXT_X_KEY = "website_assist_text_x"
        const val ASSIST_TEXT_Y_KEY = "website_assist_text_y"
        const val ASSIST_ACTION_KEY = "website_assist_action"
        const val ASSIST_RESULT_KEY = "website_assist_result"
        const val ASSIST_SEND_X_KEY = "website_assist_send_x"
        const val ASSIST_SEND_Y_KEY = "website_assist_send_y"
        const val WEBSITE_HOST_ACTIVE_KEY = "website_host_active"
        const val ACTION_ASSIST_COMMAND = "com.csm.ai.action.WEBSITE_ASSIST"
        const val ASSIST_FILL_ACTION = "fill_reply"
        const val ASSIST_SEND_ACTION = "send_reply"

        private const val TAG = "TwostrangersA11y"
        private const val CHROME_PACKAGE = "com.android.chrome"
        private const val SCAN_DEBOUNCE_MS = 300L
        private const val SCAN_POLL_MS = 2_500L
        private const val SEND_DELAY_MS = 450L
        private const val SEND_TAP_DURATION_MS = 100L
        private const val SEND_VERIFY_DELAY_MS = 900L
        private const val SEND_VERIFY_ATTEMPTS = 3
        private const val MIN_SEND_INTERVAL_MS = 4_000L
        private const val MAX_TREE_DEPTH = 60
        private const val MAX_PAGE_NODES = 2_000
        private const val MAX_MESSAGE_CHARS = 1600
        private const val MAX_REPLY_CHARS = 1200
        private const val MAX_SEEN_MESSAGES = 80
        private const val MAX_DIAGNOSTICS = 60
        private val WHITESPACE = Regex("\\s+")
        private val CHAT_ID = Regex("""(?i)\bchat\s+([a-z0-9][a-z0-9-]{2,30})\b""")
        private val TWOSTRANGERS_HOST = Regex(
            """(?i)(?:^|[\s])(?:https?://)?(?:www\.)?twostrangers\.bd(?:[/:?#\s]|$)"""
        )
        private val SEND_LABEL = Regex("""(?i)\bsend(?:\s+message)?\b|➤|➜|➧""")
        private val ONLINE_COUNT = Regex("""[\d,.]+\s+online""")
        private val STATIC_TEXT = listOf(
            "chatting with a stranger",
            "you are now chatting with a stranger",
            "you are anonymous",
            "type a message",
            "say hi!"
        )

        fun recordDiagnostic(context: Context, line: String) {
            synchronized(TwostrangersAccessibilityService::class.java) {
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val entries = runCatching {
                    JSONArray(prefs.getString(DIAGNOSTICS_KEY, "[]"))
                }.getOrDefault(JSONArray())
                entries.put(line.take(260))
                while (entries.length() > MAX_DIAGNOSTICS) entries.remove(0)
                prefs.edit().putString(DIAGNOSTICS_KEY, entries.toString()).apply()
            }
        }

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, TwostrangersAccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            return enabledServices.split(':').any {
                ComponentName.unflattenFromString(it) == expected
            }
        }
    }
}
