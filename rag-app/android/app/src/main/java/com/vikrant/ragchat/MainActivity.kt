package com.vikrant.ragchat

import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.input.KeyboardCapitalization
import android.os.Bundle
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
import androidx.compose.ui.unit.dp
import androidx.activity.viewModels
import androidx.compose.runtime.saveable.rememberSaveable

class MainActivity : ComponentActivity() {
    private val vm: ChatViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= 33)
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        setContent {
            val colors = if (isSystemInDarkTheme())
                darkColorScheme(background = Color(0xFF141218), surface = Color(0xFF141218), primary = Color(0xFF7FD6C8), primaryContainer = Color(0xFF14524C))
            else lightColorScheme(primary = Color(0xFF17605A), primaryContainer = Color(0xFFCDEBE5),
                background = Color(0xFFF6FAF9), surface = Color(0xFFF6FAF9))
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) { Chat() }
            }
        }
    }

    @Composable
    private fun Chat() {
        val lines = vm.lines
        val busy = vm.busy
        val list = rememberLazyListState()
        var input by rememberSaveable { mutableStateOf("") }
        var settings by rememberSaveable { mutableStateOf(vm.prefs.getString("url", "").isNullOrBlank()) }
        var confirmClear by rememberSaveable { mutableStateOf(false) }
        var menu by remember { mutableStateOf(false) }

        fun send(q: String) {
            input = ""
            vm.send(q)
        }

        LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.animateScrollToItem(lines.lastIndex) }

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) vm.upload(uri)
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("RAG Chat", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Box {
                    TextButton(onClick = { menu = true }) { Text("⋮", style = MaterialTheme.typography.headlineSmall) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        @Composable
                        fun item(label: String, enabled: Boolean, action: () -> Unit) =
                            DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = { menu = false; action() })
                        item("Upload file", !busy) { picker.launch("*/*") }
                        item("Saved files", !busy) { vm.showFiles() }
                        item("Clear chat", !busy) { confirmClear = true }
                        item("Settings", true) { settings = true }
                        vm.update?.let { v -> item("Install update", !busy) { vm.download(v) } }
                    }
                }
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
                text = { Text("“This phone” keeps the server history, which is still used as context for replies. Saved files and notes are never deleted here.") },
                confirmButton = {
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = { confirmClear = false; vm.clearLocal() }) { Text("This phone only") }
                        TextButton(onClick = { confirmClear = false; vm.clearEverywhere() }) { Text("Phone and server") }
                        TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
                    }
                })
        }

        if (settings) {
            var url by remember { mutableStateOf(vm.prefs.getString("url", "")!!) }
            var key by remember { mutableStateOf(vm.prefs.getString("key", "")!!) }
            AlertDialog(onDismissRequest = { settings = false }, title = { Text("Server") },
                text = {
                    Column {
                        OutlinedTextField(url, { url = it }, label = { Text("Render URL (https://…)") })
                        OutlinedTextField(key, { key = it }, label = { Text("API key") })
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        vm.prefs.edit().putString("url", url).putString("key", key).apply()
                        settings = false
                        vm.loadHistory()
                    }) { Text("Save") }
                })
        }

        vm.files?.let { names ->
            AlertDialog(onDismissRequest = { vm.files = null }, title = { Text("Saved data") },
                text = {
                    LazyColumn {
                        if (names.isEmpty()) item { Text("Nothing saved yet. Use Upload or type: save <note>") }
                        items(names) { n ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(n, Modifier.weight(1f))
                                TextButton(onClick = {
                                    vm.delete(n)
                                }) { Text("Delete") }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { vm.files = null }) { Text("Close") } })
        }
    }
}
