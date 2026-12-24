package com.sendonce.app

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= 31 ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colors, content = content)
}

/** Lets the sheet or dialog behind a row show through. */
@Composable
fun rowColors() = ListItemDefaults.colors(containerColor = Color.Transparent)

/** Loads an icon off the main thread. */
@Composable
fun AsyncIcon(key: Any, load: (Context) -> Bitmap?) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, key) {
        value = withContext(Dispatchers.IO) { runCatching { load(context) }.getOrNull() }
    }
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))) {
        bitmap?.let { Image(it.asImageBitmap(), contentDescription = null, Modifier.size(40.dp)) }
    }
}

fun appLabel(context: Context, packageName: String): String? = runCatching {
    val pm = context.packageManager
    pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString()
}.getOrNull()

@Composable
fun DestinationRow(
    destination: Destination,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val app = appLabel(LocalContext.current, destination.packageName) ?: "App not installed"
    val recipients = destination.recipients.joinToString()
    ListItem(
        colors = rowColors(),
        headlineContent = { Text(destination.label) },
        supportingContent = { Text(if (recipients.isEmpty()) app else "$recipients · $app") },
        leadingContent = {
            AsyncIcon(destination.id) { destinationIcon(it, destination)?.toBitmap(128) }
        },
        trailingContent = trailing,
        modifier = modifier,
    )
}
