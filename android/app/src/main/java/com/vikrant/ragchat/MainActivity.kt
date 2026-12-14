package com.vikrant.ragchat

import android.app.DownloadManager
import android.net.Uri
import android.os.Environment
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.input.KeyboardCapitalization
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Line(val mine: Boolean, val text: String, val error: Boolean = false)

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    private suspend fun call(method: String, path: String, body: ByteArray? = null): String =
        withContext(Dispatchers.IO) {
            val c = URL(prefs.getString("url", "")!!.trim().trimEnd('/') + path).openConnection() as HttpURLConnection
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

    private fun fileName(uri: Uri): String =
        contentResolver.query(uri, null, null, null, null)?.use {
            if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        } ?: "file.txt"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= 33)
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        setContent {
            val colors = if (isSystemInDarkTheme())
                darkColorScheme(primary = Color(0xFF7FD6C8), primaryContainer = Color(0xFF14524C))
            else lightColorScheme(primary = Color(0xFF17605A), primaryContainer = Color(0xFFCDEBE5),
                background = Color(0xFFF6FAF9), surface = Color(0xFFF6FAF9))
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) { Chat() }
            }
        }
    }

    @Composable
    private fun Chat() {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val lines = remember { mutableStateListOf<Line>() }
        val list = rememberLazyListState()
        var input by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var settings by remember { mutableStateOf(prefs.getString("url", "").isNullOrBlank()) }
        var files by remember { mutableStateOf<List<String>?>(null) }

        fun run(block: suspend () -> Unit) {
            busy = true
            scope.launch {
                try { block() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { lines.add(Line(false, e.message ?: "Connection failed", true)) }
                busy = false
            }
        }
        var confirmClear by remember { mutableStateOf(false) }
        var update by remember { mutableStateOf<Int?>(null) }
        LaunchedEffect(Unit) {
            try {
                val latest = JSONObject(call("GET", "/update")).getInt("version")
                @Suppress("DEPRECATION")
                val mine = packageManager.getPackageInfo(packageName, 0).versionCode
                if (latest > mine) update = latest
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { }
        }
        fun download(version: Int) = run {
            val req = DownloadManager.Request(Uri.parse(prefs.getString("url", "")!!.trim().trimEnd('/') + "/update/apk"))
                .addRequestHeader("x-api-key", prefs.getString("key", ""))
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "ragchat-$version.apk")
            getSystemService(DownloadManager::class.java).enqueue(req)
            lines.add(Line(false, "Downloading update. When it finishes, tap the notification to install."))
        }

        fun loadHistory() = run {
            val a = JSONArray(call("GET", "/history"))
            lines.clear()
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                lines.add(Line(it.getString("role") == "user", it.getString("content")))
            }
        }

        fun send(q: String) {
            input = ""
            lines.add(Line(true, q))
            val reminder = Reminders.handle(this, q)
            if (reminder != null) {
                lines.add(Line(false, reminder))
                return
            }
            run {
                val r = JSONObject(call("POST", "/chat", JSONObject().put("message", q).toString().toByteArray()))
                val a = r.getJSONArray("sources")
                val from = if (a.length() > 0) "\n\nSources: " + List(a.length()) { a.getString(it) }.joinToString() else ""
                lines.add(Line(false, r.getString("answer") + from))
            }
        }

        LaunchedEffect(Unit) { if (!settings) loadHistory() }
        LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.animateScrollToItem(lines.lastIndex) }

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) run {
                val name = fileName(uri)
                val bytes = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
                call("POST", "/upload?name=" + Uri.encode(name), bytes)
                lines.add(Line(false, "Saved $name"))
            }
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("RAG Chat", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                update?.let { v -> Button(enabled = !busy, onClick = { download(v) }) { Text("Update") } }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(enabled = !busy, onClick = { confirmClear = true }) { Text("Clear chat") }
                TextButton(enabled = !busy, onClick = { picker.launch("*/*") }) { Text("Upload") }
                TextButton(enabled = !busy, onClick = {
                    run { val a = JSONArray(call("GET", "/sources")); files = List(a.length()) { a.getString(it) } }
                }) { Text("Files") }
                TextButton(onClick = { settings = true }) { Text("Settings") }
            }
            HorizontalDivider()
            if (lines.isEmpty() && !busy) {
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Ask about anything you've saved", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(12.dp))
                    listOf("What do you know about me?", "Summarise my saved files").forEach {
                        SuggestionChip(onClick = { send(it) }, label = { Text(it) })
                    }
                    SuggestionChip(onClick = { input = "save " }, label = { Text("Save a note") })
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
                    contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(lines) { line ->
                        Box(Modifier.fillMaxWidth(), contentAlignment = if (line.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                            Surface(shape = RoundedCornerShape(18.dp, 18.dp, if (line.mine) 4.dp else 18.dp, if (line.mine) 18.dp else 4.dp),
                                color = when {
                                    line.error -> MaterialTheme.colorScheme.errorContainer
                                    line.mine -> MaterialTheme.colorScheme.primaryContainer
                                    else -> MaterialTheme.colorScheme.surfaceVariant
                                },
                                modifier = Modifier.widthIn(max = 300.dp)) {
                                SelectionContainer { Text(line.text, Modifier.padding(14.dp, 10.dp)) }
                            }
                        }
                    }
                }
            }
            if (busy) {
                Text("Working…", style = MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { input = it }, Modifier.weight(1f), maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    placeholder = { Text("Message") })
                Spacer(Modifier.width(8.dp))
                Button(enabled = !busy && input.isNotBlank(), onClick = { send(input.trim()) }) { Text("Send") }
            }
        }

        if (confirmClear) {
            AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Clear chat?") },
                text = { Text("Messages are deleted. Saved files, notes and details about you stay.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmClear = false
                        run { call("DELETE", "/history"); lines.clear() }
                    }) { Text("Clear") }
                },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } })
        }

        if (settings) {
            var url by remember { mutableStateOf(prefs.getString("url", "")!!) }
            var key by remember { mutableStateOf(prefs.getString("key", "")!!) }
            AlertDialog(onDismissRequest = { settings = false }, title = { Text("Server") },
                text = {
                    Column {
                        OutlinedTextField(url, { url = it }, label = { Text("Render URL (https://…)") })
                        OutlinedTextField(key, { key = it }, label = { Text("API key") })
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        prefs.edit().putString("url", url).putString("key", key).apply()
                        settings = false
                        loadHistory()
                    }) { Text("Save") }
                })
        }

        files?.let { names ->
            AlertDialog(onDismissRequest = { files = null }, title = { Text("Saved data") },
                text = {
                    LazyColumn {
                        if (names.isEmpty()) item { Text("Nothing saved yet. Use Upload or type: save <note>") }
                        items(names) { n ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(n, Modifier.weight(1f))
                                TextButton(onClick = {
                                    files = null
                                    run { call("DELETE", "/sources?name=" + Uri.encode(n)); lines.add(Line(false, "Deleted $n")) }
                                }) { Text("Delete") }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { files = null }) { Text("Close") } })
        }
    }
}
