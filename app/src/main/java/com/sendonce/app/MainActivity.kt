package com.sendonce.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    /** Bumped to make the screen re-read the store. */
    private var version by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { MainScreen(version) { version++ } } }
    }

    override fun onResume() {
        super.onResume()
        HomeRole.release(this) // in case an import was abandoned half way
        version++
    }
}

private enum class Adding { MENU, EMAIL, APP }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(version: Int, changed: () -> Unit) {
    val context = LocalContext.current
    val store = remember { Store(context) }
    val destinations = remember(version) { store.destinations }
    var adding by rememberSaveable { mutableStateOf<Adding?>(null) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Send Once") }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { adding = Adding.MENU }) {
                Text("Add destination")
            }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item { Heading("Destinations") }
            if (destinations.isEmpty()) item {
                Text(
                    "Add an email address, an app, or a contact from another app. It then shows " +
                        "up in the Android share sheet, and one tap sends straight to it.",
                    Modifier.padding(16.dp),
                )
            }
            items(destinations, key = { it.id }) { destination ->
                DestinationRow(destination) {
                    var open by remember { mutableStateOf(false) }
                    TextButton(onClick = { open = true }) { Text("Edit") }
                    DropdownMenu(open, onDismissRequest = { open = false }) {
                        DropdownMenuItem(text = { Text("Move to top") }, onClick = {
                            open = false
                            store.moveToTop(destination)
                            changed()
                        })
                        DropdownMenuItem(text = { Text("Remove") }, onClick = {
                            open = false
                            store.remove(destination)
                            changed()
                        })
                    }
                }
            }
            item { HorizontalDivider(Modifier.padding(top = 16.dp)) }
            item { OriginalsSetting(store, version, changed) }
            item { CopiesSetting(store, version, changed) }
            item { Text("", Modifier.padding(48.dp)) } // room for the button
        }
    }

    val done = { adding = null }
    val add = { destination: Destination ->
        store.add(destination)
        changed()
        done()
    }
    when (adding) {
        null -> Unit
        Adding.MENU -> AlertDialog(
            onDismissRequest = done,
            confirmButton = { TextButton(done) { Text("Cancel") } },
            title = { Text("Send to") },
            text = {
                Column {
                    Choice("Email", "A fixed address, or a blank message") { adding = Adding.EMAIL }
                    Choice("App", "Any app in the share sheet") { adding = Adding.APP }
                    Choice("Contact or chat in an app", "Import another app's share shortcuts") {
                        done()
                        context.startActivity(Intent(context, ImportActivity::class.java))
                    }
                }
            },
        )
        Adding.EMAIL -> EmailDialog(done, add)
        Adding.APP -> AppDialog(done, add)
    }
}

@Composable
private fun Heading(text: String) = Text(
    text,
    Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
)

@Composable
private fun Choice(title: String, detail: String, onClick: () -> Unit) = Column(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp)
) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Text(detail, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun OriginalsSetting(store: Store, version: Int, changed: () -> Unit) {
    val current = remember(version) { store.originals }
    Column {
        Heading("Original after sending")
        for ((value, text) in listOf(
            Originals.DELETE to "Delete",
            Originals.TRASH to "Move to trash (30 days)",
            Originals.KEEP to "Keep",
        )) {
            ListItem(
                colors = rowColors(),
                headlineContent = { Text(text) },
                leadingContent = { RadioButton(value == current, onClick = null) },
                modifier = Modifier.clickable {
                    store.originals = value
                    if (value == Originals.KEEP) store.pendingOriginals = emptySet()
                    changed()
                },
            )
        }
        Text(
            "Works for photos, videos and audio on this device. Android asks you to confirm " +
                "when you return from the app you sent with. Other originals are kept.",
            Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun CopiesSetting(store: Store, version: Int, changed: () -> Unit) {
    val context = LocalContext.current
    val current = remember(version) { store.keepMinutes }
    val copies = remember(version) { Outbox.shares(context).size }
    Column {
        Heading("Delete temporary copy")
        Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            for ((minutes, text) in listOf(15 to "15 min", 60 to "1 hour", 1440 to "1 day")) {
                FilterChip(current == minutes, label = { Text(text) }, onClick = {
                    store.keepMinutes = minutes
                    changed()
                })
            }
        }
        Text(
            "Counted from the last time the receiving app read the file. Copies that are never " +
                "read are deleted after a day.",
            Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        if (copies > 0) {
            val size = Formatter.formatShortFileSize(context, Outbox.sizeBytes(context))
            ListItem(
                colors = rowColors(),
                headlineContent = { Text("Waiting to be deleted: $copies ($size)") },
                trailingContent = {
                    TextButton(onClick = {
                        Outbox.deleteAll(context)
                        changed()
                    }) { Text("Delete now") }
                },
            )
        }
    }
}

/** An activity the user can pick, already loaded for display. */
private data class AppChoice(val label: String, val appLabel: String, val packageName: String, val className: String)

private fun loadApps(context: Context, intent: Intent): List<AppChoice> {
    val pm = context.packageManager
    return pm.queryIntentActivities(intent, 0)
        .map { it to it.activityInfo }
        .filter { (_, activity) -> activity.exported && activity.packageName != context.packageName }
        .map { (info, activity) ->
            AppChoice(
                info.loadLabel(pm).toString(),
                activity.applicationInfo.loadLabel(pm).toString(),
                activity.packageName,
                activity.name,
            )
        }
        .sortedWith(compareBy({ it.appLabel.lowercase() }, { it.label.lowercase() }))
}

@Composable
private fun rememberApps(load: (Context) -> List<AppChoice>): List<AppChoice>? {
    val context = LocalContext.current
    val apps by produceState<List<AppChoice>?>(null) {
        value = withContext(Dispatchers.IO) { load(context) }
    }
    return apps
}

@Composable
private fun EmailDialog(cancel: () -> Unit, add: (Destination) -> Unit) {
    val apps = rememberApps { context ->
        loadApps(context, Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))).distinctBy { it.packageName }
    }
    var address by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var chosenPackage by rememberSaveable { mutableStateOf<String?>(null) }
    val app = apps?.find { it.packageName == chosenPackage } ?: apps?.firstOrNull()

    val draft = Destination(
        label = name.trim().ifEmpty { address.trim().ifEmpty { "Email" } },
        packageName = app?.packageName.orEmpty(),
        email = address.trim(),
    )
    val valid = draft.recipients.all { Patterns.EMAIL_ADDRESS.matcher(it).matches() }

    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("Email destination") },
        text = {
            LazyColumn {
                item {
                    OutlinedTextField(
                        address, { address = it },
                        label = { Text("Address") },
                        supportingText = {
                            Text(
                                if (valid) "Leave empty to fill it in each time. Separate several with commas."
                                else "Check the address"
                            )
                        },
                        isError = !valid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    )
                }
                item {
                    OutlinedTextField(name, { name = it }, label = { Text("Name (optional)") }, singleLine = true)
                }
                if (apps?.isEmpty() == true) item {
                    Text("No email app found", Modifier.padding(top = 16.dp))
                }
                items(apps.orEmpty()) {
                    ListItem(
                        colors = rowColors(),
                        headlineContent = { Text(it.appLabel) },
                        leadingContent = { RadioButton(it == app, onClick = null) },
                        modifier = Modifier.clickable { chosenPackage = it.packageName },
                    )
                }
            }
        },
        dismissButton = { TextButton(cancel) { Text("Cancel") } },
        confirmButton = {
            TextButton({ add(draft) }, enabled = valid && app != null) { Text("Add") }
        },
    )
}

@Composable
private fun AppDialog(cancel: () -> Unit, add: (Destination) -> Unit) {
    val apps = rememberApps { loadApps(it, Intent(Intent.ACTION_SEND).setType("*/*")) }
    var search by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("App destination") },
        text = {
            Column {
                OutlinedTextField(search, { search = it }, label = { Text("Search") }, singleLine = true)
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(apps.orEmpty().filter {
                        it.label.contains(search.trim(), ignoreCase = true) ||
                            it.appLabel.contains(search.trim(), ignoreCase = true)
                    }) { app ->
                        val destination = Destination(app.label, app.packageName, app.className)
                        ListItem(
                            colors = rowColors(),
                            headlineContent = { Text(app.label) },
                            supportingContent = { if (app.appLabel != app.label) Text(app.appLabel) },
                            leadingContent = {
                                AsyncIcon(app) { destinationIcon(it, destination)?.toBitmap(128) }
                            },
                            modifier = Modifier.clickable { add(destination) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(cancel) { Text("Cancel") } },
    )
}
