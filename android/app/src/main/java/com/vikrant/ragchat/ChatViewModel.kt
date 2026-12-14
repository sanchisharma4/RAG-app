package com.vikrant.ragchat

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Line(val mine: Boolean, val text: String, val error: Boolean = false)

// Survives screen rotation. Chat messages are also saved on the phone in chat.json.
class ChatViewModel(private val app: Application) : AndroidViewModel(app) {
    val prefs = app.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    val lines = mutableStateListOf<Line>()
    var busy by mutableStateOf(false)
        private set
    var files by mutableStateOf<List<String>?>(null)
    var update by mutableStateOf<Int?>(null)
        private set
    private val store = File(app.filesDir, "chat.json")

    init {
        if (store.exists()) readLocal() else if (!prefs.getString("url", "").isNullOrBlank()) loadHistory()
        checkUpdate()
    }

    private fun readLocal() {
        try {
            val a = JSONArray(store.readText())
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                lines.add(Line(it.getBoolean("mine"), it.getString("text")))
            }
        } catch (e: Exception) { }
    }

    private fun persist() {
        val a = JSONArray()
        lines.filter { !it.error }.takeLast(200).forEach { a.put(JSONObject().put("mine", it.mine).put("text", it.text)) }
        store.writeText(a.toString())
    }

    private fun add(line: Line) {
        lines.add(line)
        if (!line.error) persist()
    }

    private fun baseUrl() = prefs.getString("url", "")!!.trim().trimEnd('/')

    private suspend fun call(method: String, path: String, body: ByteArray? = null): String =
        withContext(Dispatchers.IO) {
            val c = URL(baseUrl() + path).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.connectTimeout = 90_000
                c.readTimeout = 200_000
                c.setRequestProperty("x-api-key", prefs.getString("key", ""))
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", if (path == "/chat") "application/json" else "application/octet-stream")
                    c.outputStream.use { it.write(body) }
                }
                val ok = c.responseCode < 300
                val res = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
                if (!ok) error("Server error ${c.responseCode}: $res")
                res
            } finally { c.disconnect() }
        }

    private fun launchBusy(block: suspend () -> Unit) {
        busy = true
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { add(Line(false, e.message ?: "Connection failed", true)) }
            busy = false
        }
    }

    // Only used when this phone has no saved chat yet
    fun loadHistory() {
        if (store.exists()) return
        launchBusy {
            val a = JSONArray(call("GET", "/history"))
            lines.clear()
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                lines.add(Line(it.getString("role") == "user", it.getString("content")))
            }
            persist()
        }
    }

    fun send(q: String) {
        if (busy) return
        add(Line(true, q))
        val reminder = Reminders.handle(app, q)
        if (reminder != null) {
            add(Line(false, reminder))
            return
        }
        launchBusy {
            val r = JSONObject(call("POST", "/chat", JSONObject().put("message", q).toString().toByteArray()))
            val a = r.getJSONArray("sources")
            val from = if (a.length() > 0) "\n\nSources: " + List(a.length()) { a.getString(it) }.joinToString() else ""
            add(Line(false, r.getString("answer") + from))
        }
    }

    fun upload(uri: Uri) = launchBusy {
        val (name, bytes) = withContext(Dispatchers.IO) {
            val resolver = app.contentResolver
            val name = resolver.query(uri, null, null, null, null)?.use {
                if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
            } ?: "file.txt"
            name to resolver.openInputStream(uri)!!.use { it.readBytes() }
        }
        call("POST", "/upload?name=" + Uri.encode(name), bytes)
        add(Line(false, "Saved $name"))
    }

    fun showFiles() = launchBusy {
        val a = JSONArray(call("GET", "/sources"))
        files = List(a.length()) { a.getString(it) }
    }

    fun delete(name: String) {
        files = null
        launchBusy {
            call("DELETE", "/sources?name=" + Uri.encode(name))
            add(Line(false, "Deleted $name"))
        }
    }

    fun clearLocal() {
        lines.clear()
        persist()
    }

    fun clearEverywhere() = launchBusy {
        call("DELETE", "/history")
        clearLocal()
    }

    private fun checkUpdate() {
        viewModelScope.launch {
            try {
                val latest = JSONObject(call("GET", "/update")).getInt("version")
                @Suppress("DEPRECATION")
                val mine = app.packageManager.getPackageInfo(app.packageName, 0).versionCode
                if (latest > mine) update = latest
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { }
        }
    }

    fun download(version: Int) = launchBusy {
        val req = DownloadManager.Request(Uri.parse(baseUrl() + "/update/apk"))
            .addRequestHeader("x-api-key", prefs.getString("key", ""))
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "ragchat-$version.apk")
        app.getSystemService(DownloadManager::class.java).enqueue(req)
        add(Line(false, "Downloading update. When it finishes, tap the notification to install."))
    }
}
