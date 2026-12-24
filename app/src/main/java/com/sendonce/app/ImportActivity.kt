package com.sendonce.app

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lets the user pick contacts, chats and other share shortcuts that belong to other apps.
 *
 * Android shows these only to the default home app, so Send Once becomes that for the length of
 * the import. Afterwards the shortcut's ID is enough to share to it.
 */
class ImportActivity : ComponentActivity() {
    private var loading by mutableStateOf(false)
    private var shortcuts by mutableStateOf<List<DeviceShortcut>?>(null)
    private var added by mutableStateOf<Set<Pair<String, String?>>>(emptySet())
    private var refused by mutableStateOf(false)

    private val requestHome =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (DeviceShortcuts.canRead(this)) load()
            else {
                refused = true
                HomeRole.release(this)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        added = Store(this).destinations.map { it.key }.toSet()
        setContent { AppTheme { ImportScreen() } }
        if (HomeRole.isEnabled(this) && DeviceShortcuts.canRead(this)) load()
    }

    private val Destination.key get() = packageName to shortcutId

    private fun load() {
        if (loading) return
        loading = true
        lifecycleScope.launch {
            shortcuts = withContext(Dispatchers.IO) {
                runCatching { DeviceShortcuts.load(this@ImportActivity) }.getOrDefault(emptyList())
            }
            loading = false
        }
    }

    private fun add(shortcut: DeviceShortcut) {
        val store = Store(this)
        shortcut.icon?.let { icon ->
            val file = store.iconFile(shortcut.destination)
            file.parentFile?.mkdirs()
            file.outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        store.add(shortcut.destination)
        added = added + shortcut.destination.key
    }

    private fun done() {
        HomeRole.release(this)
        // Pressing Home may have opened this screen as a task of its own, so go back explicitly.
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
        finish()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ImportScreen() {
        androidx.activity.compose.BackHandler { done() }
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Import share shortcuts") },
                    actions = { TextButton(::done) { Text("Done") } },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                val found = shortcuts
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    found == null -> Introduction()
                    else -> ShortcutList(found)
                }
            }
        }
    }

    @Composable
    private fun Introduction() = Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(16.dp),
    ) {
        Text(
            "Android shows other apps' contacts and chats only to the default home app. To read " +
                "them, Send Once has to be your home app for a moment."
        )
        Text(
            "Choose Send Once in the next window, pick your shortcuts, then tap Done. Your usual " +
                "home app comes back. If Android asks which home app to use, choose your usual one."
        )
        if (refused) Text("Send Once was not set as home app, so nothing was imported.")
        Button(onClick = {
            refused = false
            requestHome.launch(HomeRole.requestIntent(this@ImportActivity))
        }) { Text("Continue") }
        TextButton(onClick = { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }) {
            Text("Home app settings")
        }
    }

    @Composable
    private fun ShortcutList(found: List<DeviceShortcut>) {
        var search by remember { mutableStateOf("") }
        if (found.isEmpty()) {
            Text(
                "No app on this device offers share shortcuts right now. Most apps add them after " +
                    "you have used a chat or contact.",
                Modifier.padding(16.dp),
            )
            return
        }
        OutlinedTextField(
            search, { search = it },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text("Search") }, singleLine = true,
        )
        LazyColumn {
            items(found.filter {
                it.destination.label.contains(search.trim(), ignoreCase = true) ||
                    it.appLabel.contains(search.trim(), ignoreCase = true)
            }, key = { it.destination.id }) { shortcut ->
                val isAdded = shortcut.destination.key in added
                ListItem(
                    colors = rowColors(),
                    headlineContent = { Text(shortcut.destination.label) },
                    supportingContent = { Text(shortcut.appLabel) },
                    leadingContent = {
                        AsyncIcon(shortcut) { context ->
                            shortcut.icon
                                ?: destinationIcon(context, shortcut.destination)?.toBitmap(128)
                        }
                    },
                    trailingContent = { Text(if (isAdded) "Added" else "Add") },
                    modifier = Modifier.clickable(enabled = !isAdded) { add(shortcut) },
                )
            }
        }
    }
}
