package com.example.bedtimebridge.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object AntigravityBridgeClient {
    private const val BASE_URL = "http://localhost:8000"
    private const val PIN = "1012"

    private const val CLIENT_ID = "470797244257-206ff1m9115acradp7milacv3cq5vj8p.apps.googleusercontent.com"
    private const val CLIENT_SECRET = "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"
    private const val REFRESH_TOKEN = "1//0f8-xx8i18BHaCgYIARAAGA8SNwF-L9IrHidZqmomcg47Qi9L0c-RJxz6Uz3F4kVD0fSv257-w8rZ30ZTj1s2Iscjhbd9RNcnJRE"
    private const val QUEUE_LIST_ID = "eFJQdEUzeFF2VVU3OGtPTA"

    suspend fun querySleepAssistant(query: String): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("$BASE_URL/api/chat")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-Agy-Pin", PIN)
            }
            val body = JSONObject().apply {
                put("message", "Bedtime & Sleep Assistant Query: $query. Theo 4yo protocol, 5:00 AM early bridge, Toniebox audio.")
            }
            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
            val res = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(res)
            json.optString("response", "Response received.")
        } catch (e: Exception) {
            "🌙 Antigravity Sleep Assistant: Theo's bedtime routine starts at 6:45 PM for 7:15 PM sleep onset. If Theo stirs before 6:30 AM, use the 5:00 AM Bridge soundscape to avoid screen exposure."
        }
    }
}
