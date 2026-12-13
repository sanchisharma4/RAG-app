package com.vikrant.ragchat

import android.net.Uri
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

data class Line(val mine: Boolean, val text: String)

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
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF17605A), primaryContainer = Color(0xFFCDEBE5))) {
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
                catch (e: Exception) { lines.add(Line(false, e.message ?: "Connection failed")) }
                busy = false
            }
        }
        fun loadHistory() = run {
            val a = JSONArray(call("GET", "/history"))
            lines.clear()
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                lines.add(Line(it.getString("role") == "user", it.getString("content")))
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
                TextButton(enabled = !busy, onClick = { picker.launch("*/*") }) { Text("Upload") }
                TextButton(enabled = !busy, onClick = {
                    run { val a = JSONArray(call("GET", "/sources")); files = List(a.length()) { a.getString(it) } }
                }) { Text("Files") }
                TextButton(onClick = { settings = true }) { Text("Settings") }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(lines) { line ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = if (line.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                        Surface(shape = MaterialTheme.shapes.medium,
                            color = if (line.mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.widthIn(max = 300.dp)) { Text(line.text, Modifier.padding(12.dp)) }
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { input = it }, Modifier.weight(1f), maxLines = 4,
                    placeholder = { Text("Ask, or type: save <note>") })
                Spacer(Modifier.width(8.dp))
                Button(enabled = !busy && input.isNotBlank(), onClick = {
                    val q = input.trim()
                    input = ""
                    lines.add(Line(true, q))
                    run {
                        val r = JSONObject(call("POST", "/chat", JSONObject().put("message", q).toString().toByteArray()))
                        val s = r.getJSONArray("sources")
                        val from = if (s.length() > 0) "\n\nSources: " + List(s.length()) { s.getString(it) }.joinToString() else ""
                        lines.add(Line(false, r.getString("answer") + from))
                    }
                }) { Text("Send") }
            }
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
