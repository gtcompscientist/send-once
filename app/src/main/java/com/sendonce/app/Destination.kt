package com.sendonce.app

import android.content.ComponentName
import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Somewhere a share can be sent without asking again. */
data class Destination(
    val label: String,
    val packageName: String,
    /** The activity to share to. Null for email, where any share activity of the app will do. */
    val className: String? = null,
    /** Email recipients, comma separated. Empty means "compose, no recipient"; null means not email. */
    val email: String? = null,
    /** The other app's own share shortcut (a contact, chat, folder...). */
    val shortcutId: String? = null,
    val id: String = UUID.randomUUID().toString(),
) {
    val component: ComponentName? get() = className?.let { ComponentName(packageName, it) }

    val recipients: List<String>
        get() = email.orEmpty().split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("label", label)
        .put("package", packageName)
        .putOpt("class", className)
        .putOpt("email", email)
        .putOpt("shortcut", shortcutId)

    companion object {
        fun fromJson(o: JSONObject) = Destination(
            id = o.getString("id"),
            label = o.getString("label"),
            packageName = o.getString("package"),
            className = o.stringOrNull("class"),
            email = o.stringOrNull("email"),
            shortcutId = o.stringOrNull("shortcut"),
        )

        private fun JSONObject.stringOrNull(key: String) = if (has(key)) getString(key) else null
    }
}

enum class Originals { KEEP, TRASH, DELETE }

/** Destinations and settings. */
class Store(private val context: Context) {
    private val prefs = context.getSharedPreferences("send_once", Context.MODE_PRIVATE)

    var destinations: List<Destination>
        get() {
            val array = JSONArray(prefs.getString("destinations", "[]"))
            return List(array.length()) { Destination.fromJson(array.getJSONObject(it)) }
        }
        private set(value) {
            val array = JSONArray()
            value.forEach { array.put(it.toJson()) }
            prefs.edit { putString("destinations", array.toString()) }
            OwnShortcuts.publish(context, value)
        }

    fun add(destination: Destination) {
        destinations = destinations + destination
    }

    fun remove(destination: Destination) {
        destinations = destinations.filter { it.id != destination.id }
        iconFile(destination).delete()
        OwnShortcuts.disable(context, destination)
    }

    fun moveToTop(destination: Destination) {
        destinations = listOf(destination) + destinations.filter { it.id != destination.id }
    }

    /** Saved picture for an imported shortcut; other destinations use the app's icon. */
    fun iconFile(destination: Destination) = File(context.filesDir, "icons/${destination.id}.png")

    var originals: Originals
        get() = prefs.getString("originals", null)
            ?.let { name -> Originals.entries.find { it.name == name } } ?: Originals.DELETE
        set(value) = prefs.edit { putString("originals", value.name) }

    /** How long a temporary copy is kept after the receiving app last read it. */
    var keepMinutes: Int
        get() = prefs.getInt("keep_minutes", 15)
        set(value) = prefs.edit { putInt("keep_minutes", value) }

    /** Originals that were shared but whose delete prompt has not been shown yet. */
    var pendingOriginals: Set<String>
        get() = prefs.getStringSet("pending_originals", emptySet())!!.toSet()
        set(value) = prefs.edit { putStringSet("pending_originals", value) }
}
