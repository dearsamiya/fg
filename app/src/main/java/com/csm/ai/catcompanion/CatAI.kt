package com.csm.ai.catcompanion

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.csm.ai.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object CatAI {
    private const val HISTORY_LIMIT = 80
    private const val WORKER_HISTORY_LIMIT = 14
    private const val REGISTRY_REFRESH_MS = 5 * 60_000L
    private const val MAX_REGISTRY_BYTES = 16_384
    private const val PREFS = "ai_chat"
    private const val SESSION_KEY = "worker_session"
    private const val SESSION_EXPIRY_KEY = "worker_session_expiry"
    private const val HISTORY_KEY = "history_local"

    private val workerUrls by lazy {
        listOf(
            BuildConfig.CAT_WORKER_URL,
            BuildConfig.CAT_WORKER_BACKUP_URL,
            BuildConfig.CSM_AI_URL_V3,
            BuildConfig.CSM_AI_URL_V4,
            BuildConfig.CSM_AI_URL_V5,
            BuildConfig.CSM_AI_URL_V6,
            BuildConfig.CSM_AI_URL_V7,
            BuildConfig.CSM_AI_URL_V8,
            BuildConfig.CSM_AI_URL_V9
        ).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    private val registryUrl by lazy { BuildConfig.CSM_AI_REGISTRY_URL.trim() }

    fun online(context: Context): Boolean {
        if (sessionToken(context) == null || (workerUrls.isEmpty() && registryUrl.isBlank())) return false
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun isAuthenticated(context: Context): Boolean = sessionToken(context) != null

    fun login(context: Context, password: String, done: (Result<Unit>) -> Unit) {
        if (workerUrls.firstOrNull()?.let(::validWorkerUrl) != true) {
            done(Result.failure(IllegalStateException("Primary Cloudflare Worker URL is not configured in this build")))
            return
        }
        thread(name = "cloudflare-access-login") {
            val result = runCatching {
                val response = requestWorker(
                    context.applicationContext,
                    JSONObject().put("type", "login").put("password", password),
                    primaryOnly = true
                )
                val token = response.optString("sessionToken")
                if (token.isBlank()) throw IOException("Worker did not return a login session")
                val expiresIn = response.optLong("expiresIn", 0L)
                if (expiresIn <= 0L) throw IOException("Worker returned an invalid session lifetime")
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(SESSION_KEY, token)
                    .putLong(SESSION_EXPIRY_KEY, System.currentTimeMillis() + expiresIn * 1000L)
                    .apply()
            }
            Handler(Looper.getMainLooper()).post { done(result) }
        }
    }

    fun signOut(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(SESSION_KEY).remove(SESSION_EXPIRY_KEY).apply()
    }

    private fun sessionToken(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).let { prefs ->
            if (prefs.getLong(SESSION_EXPIRY_KEY, 0L) <= System.currentTimeMillis()) {
                prefs.edit().remove(SESSION_KEY).remove(SESSION_EXPIRY_KEY).apply()
                null
            } else {
                prefs.getString(SESSION_KEY, null)?.takeIf(String::isNotBlank)
            }
        }

    fun history(context: Context): List<Pair<String, String>> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(HISTORY_KEY, "[]")
        return runCatching {
            val entries = JSONArray(raw)
            (0 until entries.length()).mapNotNull { index ->
                val entry = entries.optJSONObject(index) ?: return@mapNotNull null
                val role = entry.optString("role")
                val text = entry.optString("text")
                if (role !in setOf("user", "assistant") || text.isBlank()) null else role to text
            }
        }.getOrDefault(emptyList())
    }

    fun recordUserMessage(context: Context, text: String) {
        val clean = text.trim().take(4000)
        if (clean.isBlank()) return
        append(context, "user", clean)
    }

    fun ask(context: Context, said: String, done: (Result<String>) -> Unit) {
        val token = sessionToken(context)
        if (token == null) {
            done(Result.failure(IllegalStateException("Access password sign-in required")))
            return
        }

        val past = history(context).let { current ->
            if (current.lastOrNull() == ("user" to said.trim())) current.dropLast(1) else current
        }.takeLast(WORKER_HISTORY_LIMIT)
        val messages = JSONArray().apply {
            past.forEach { (role, text) ->
                put(JSONObject().put("r", role).put("t", text.take(600)))
            }
        }

        thread(name = "cloudflare-ai-chat") {
            val result = runCatching {
                val payload = JSONObject()
                    .put("type", "cat")
                    .put("sessionToken", token)
                    .put("history", messages)
                    .put("said", said.trim().take(4000))
                val reply = requestWorker(context.applicationContext, payload)
                    .optString("reply").trim()
                if (reply.isBlank()) throw IOException("Cloudflare Worker returned an empty reply")
                append(context.applicationContext, "assistant", reply)
                reply
            }
            Handler(Looper.getMainLooper()).post { done(result) }
        }
    }

    fun askWebsite(
        context: Context,
        said: String,
        history: List<Pair<String, String>>,
        firstAutoReply: Boolean,
        done: (Result<String>) -> Unit
    ) {
        val token = sessionToken(context)
        if (token == null) {
            done(Result.failure(IllegalStateException("Access password sign-in required")))
            return
        }
        val clean = said.trim().take(4000)
        if (clean.isBlank()) {
            done(Result.failure(IllegalArgumentException("Message is empty")))
            return
        }
        val messages = JSONArray().apply {
            history.takeLast(WORKER_HISTORY_LIMIT).forEach { (role, text) ->
                if (role in setOf("user", "assistant") && text.isNotBlank()) {
                    put(JSONObject().put("r", role).put("t", text.take(600)))
                }
            }
        }
        val appContext = context.applicationContext
        thread(name = "twostrangers-ai-reply") {
            val result = runCatching {
                val payload = JSONObject()
                    .put("type", "cat")
                    .put("source", "twostrangers")
                    .put("sessionToken", token)
                    .put("history", messages)
                    .put("firstAutoReply", firstAutoReply)
                    .put("said", clean)
                val reply = requestWorker(appContext, payload).optString("reply").trim()
                if (reply.isBlank()) throw IOException("Cloudflare Worker returned an empty reply")
                reply
            }
            Handler(Looper.getMainLooper()).post { done(result) }
        }
    }

    private fun append(context: Context, role: String, text: String) {
        synchronized(this) {
            val entries = JSONArray()
            history(context).forEach { (oldRole, oldText) ->
                entries.put(JSONObject().put("role", oldRole).put("text", oldText))
            }
            entries.put(JSONObject().put("role", role).put("text", text))
            while (entries.length() > HISTORY_LIMIT) entries.remove(0)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(HISTORY_KEY, entries.toString()).apply()
        }
    }

    private fun validWorkerUrl(value: String): Boolean = runCatching {
        val url = URL(value.trim())
        url.protocol.equals("https", ignoreCase = true) &&
            url.host.lowercase().endsWith(".workers.dev") &&
            url.userInfo == null && (url.port == -1 || url.port == 443) &&
            url.query == null && url.ref == null
    }.getOrDefault(false)

    private fun cachedRegistryUrls(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("worker_registry_urls", null) ?: return emptyList()
        return runCatching {
            val urls = JSONArray(raw)
            (0 until urls.length()).mapNotNull { urls.optString(it).trim().takeIf(::validWorkerUrl) }.distinct()
        }.getOrDefault(emptyList())
    }

    private fun registryUrls(context: Context, refresh: Boolean = false): List<String> {
        val cached = cachedRegistryUrls(context)
        if (registryUrl.isBlank() || !validWorkerUrl(registryUrl)) return cached

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!refresh && now - prefs.getLong("registry_checked_at", 0L) < REGISTRY_REFRESH_MS) return cached
        prefs.edit().putLong("registry_checked_at", now).apply()

        var connection: HttpURLConnection? = null
        return try {
            connection = URL(registryUrl).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.instanceFollowRedirects = false
            if (connection.responseCode !in 200..299) throw IOException("Worker registry returned HTTP ${connection.responseCode}")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            if (body.toByteArray().size > MAX_REGISTRY_BYTES) throw IOException("Worker registry response is too large")
            val workers = JSONObject(body).optJSONArray("workers")
                ?: throw IOException("Worker registry response has no workers list")
            if (workers.length() > 32) throw IOException("Worker registry contains too many Workers")
            val urls = (0 until workers.length())
                .map { workers.optString(it).trim() }
                .filter(::validWorkerUrl)
                .distinct()
            prefs.edit().putString("worker_registry_urls", JSONArray(urls).toString()).apply()
            urls
        } catch (_: Exception) {
            cached
        } finally {
            connection?.disconnect()
        }
    }

    private fun requestWorker(context: Context, payload: JSONObject, primaryOnly: Boolean = false): JSONObject {
        val attempted = linkedSetOf<String>()
        var lastError: Exception? = null

        fun tryUrls(urls: List<String>): JSONObject? {
            for (url in urls) {
                if (!validWorkerUrl(url) || !attempted.add(url)) continue
                var connection: HttpURLConnection? = null
                try {
                    connection = URL(url).openConnection() as HttpURLConnection
                    connection.requestMethod = "POST"
                    connection.connectTimeout = 8000
                    connection.readTimeout = 25_000
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                    val status = connection.responseCode
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText().take(4096) }.orEmpty()
                    val response = runCatching { JSONObject(body) }.getOrNull()
                    if (status !in 200..299) {
                        throw IOException(response?.optString("error")?.takeIf(String::isNotBlank) ?: "Worker returned HTTP $status")
                    }
                    response ?: throw IOException("Worker returned invalid JSON")
                    if (response.has("error")) throw IOException(response.optString("error").take(300))
                    return response
                } catch (error: Exception) {
                    lastError = error
                } finally {
                    connection?.disconnect()
                }
            }
            return null
        }

        val initial = if (primaryOnly) workerUrls.take(1) else (registryUrls(context) + workerUrls).distinct()
        tryUrls(initial)?.let { return it }
        if (primaryOnly) {
            throw IOException(lastError?.message ?: "Primary Cloudflare Worker is not configured", lastError)
        }
        val refreshed = (registryUrls(context, refresh = true) + workerUrls).distinct()
        tryUrls(refreshed)?.let { return it }
        throw IOException(
            lastError?.message ?: "No Cloudflare AI Worker is configured",
            lastError
        )
    }
}
