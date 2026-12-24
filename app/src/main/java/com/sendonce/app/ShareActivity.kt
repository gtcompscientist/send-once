package com.sendonce.app

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Receives a share, copies its files, and shares the copies to the chosen destination.
 *
 * It then stays underneath the receiving app. When the user comes back, the send is done as far
 * as anyone can tell, and that is when it asks Android to delete the originals.
 */
class ShareActivity : ComponentActivity() {
    private enum class Step { PREPARING, SENT, DELETING }

    private lateinit var store: Store
    private var step = Step.PREPARING
    private var isInFront = false

    private var payload by mutableStateOf<Payload?>(null)
    private var destination by mutableStateOf<Destination?>(null)
    private var useShareSheet = false
    private var picking by mutableStateOf(false)
    private var originals: List<Uri> = emptyList()

    private val deleteRequest =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            // Declining counts as an answer too: do not ask about the same files again.
            store.pendingOriginals = emptySet()
            if (it.resultCode == Activity.RESULT_OK) toast("Original deleted")
            finish()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store = Store(this)
        step = savedInstanceState?.getString("step")?.let(Step::valueOf) ?: Step.PREPARING
        if (step != Step.PREPARING) return // already sent; onResume carries on

        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) {
            finish() // reopened from recents, not a new share
            return
        }
        val incoming = Payload.from(this, intent)
        if (incoming.isEmpty) {
            toast("Nothing to send")
            finish()
            return
        }
        // Set when the user picked one of our shortcuts in the share sheet: no second question.
        val shortcutId = intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)
        val destinations = store.destinations
        destination = destinations.find { it.id == shortcutId }
        picking = destination == null

        setContent {
            AppTheme { ShareSheet(destinations) }
        }
        prepare(incoming)
    }

    private fun prepare(incoming: Payload) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val copies = if (incoming.files.isEmpty()) emptyList()
                    else Outbox.copyIn(this@ShareActivity, incoming.files) { !isActive }
                    if (store.originals != Originals.KEEP) {
                        originals = incoming.files
                            .mapNotNull { OriginalMedia.find(this@ShareActivity, it) }
                    }
                    incoming.copy(files = copies)
                }
            }
            result.onSuccess {
                payload = it
                sendIfReady()
            }.onFailure {
                toast("Could not read the shared file: ${it.message}")
                finish()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isInFront = true
        when (step) {
            Step.PREPARING -> sendIfReady()
            Step.SENT -> deleteOriginals()
            Step.DELETING -> Unit
        }
    }

    override fun onPause() {
        isInFront = false
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("step", step.name)
    }

    /** Android blocks starting activities from the background, so this waits until we are in front. */
    private fun sendIfReady() {
        val payload = payload ?: return
        if (step != Step.PREPARING || !isInFront || isFinishing) return
        if (destination == null && !useShareSheet) return

        val direct = destination?.let { Sender.intentFor(this, it, payload) }
        if (destination != null && direct == null) {
            toast("${destination?.label} can't receive this. Pick another app.")
        }
        val sent = direct != null && start(direct) || start(shareSheet(payload))
        if (!sent) {
            toast("No app can receive this")
            finish()
            return
        }
        if (direct != null) destination?.let { OwnShortcuts.used(this, it) }
        picking = false
        step = Step.SENT

        if (store.originals != Originals.KEEP) {
            store.pendingOriginals += originals.map(Uri::toString)
            if (originals.size < payload.files.size) {
                toast("Temporary copy will be deleted. The original stays: Android only lets Send Once delete photos, videos and audio.")
            }
        }
        if (originals.isEmpty()) finish()
    }

    private fun start(intent: Intent) = try {
        startActivity(intent)
        true
    } catch (_: android.content.ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun shareSheet(payload: Payload): Intent =
        Intent.createChooser(Sender.baseIntent(this, payload), null).putExtra(
            Intent.EXTRA_EXCLUDE_COMPONENTS,
            arrayOf(ComponentName(this, ShareActivity::class.java)),
        )

    private fun deleteOriginals() {
        // Includes files from earlier shares the user never came back from.
        val uris = store.pendingOriginals.map(Uri::parse)
        val request = if (uris.isEmpty()) null else runCatching {
            if (store.originals == Originals.TRASH) {
                MediaStore.createTrashRequest(contentResolver, uris, true)
            } else {
                MediaStore.createDeleteRequest(contentResolver, uris)
            }
        }.getOrNull()
        if (request == null) {
            store.pendingOriginals = emptySet()
            finish()
            return
        }
        step = Step.DELETING
        deleteRequest.launch(IntentSenderRequest.Builder(request.intentSender).build())
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    @androidx.compose.runtime.Composable
    private fun ShareSheet(destinations: List<Destination>) {
        val chosen = destination != null || !picking
        // Nothing to show once a destination is known, except progress while a big file copies.
        if (chosen && payload != null) return
        Box(
            Modifier.fillMaxSize().clickable(
                remember { MutableInteractionSource() }, indication = null,
            ) { finish() },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                Modifier.fillMaxWidth().statusBarsPadding().clickable(
                    remember { MutableInteractionSource() }, indication = null,
                ) {},
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(Modifier.navigationBarsPadding().padding(vertical = 16.dp)) {
                    Text(
                        destination?.let { "Sending to ${it.label}…" } ?: "Send once to",
                        Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (payload == null) {
                        LinearProgressIndicator(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)
                        )
                    }
                    if (!chosen) LazyColumn {
                        items(destinations, key = { it.id }) {
                            DestinationRow(it, Modifier.clickable {
                                destination = it
                                sendIfReady()
                            })
                        }
                        item {
                            ListItem(
                                colors = rowColors(),
                                headlineContent = { Text("Other app…") },
                                supportingContent = { Text("Open the Android share sheet") },
                                modifier = Modifier.clickable {
                                    useShareSheet = true
                                    picking = false
                                    sendIfReady()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
