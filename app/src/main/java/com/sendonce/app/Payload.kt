package com.sendonce.app

import android.content.ClipData
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore

/** What another app shared with us: text, files, or both. */
data class Payload(
    val type: String,
    val files: List<Uri> = emptyList(),
    val text: CharSequence? = null,
    val html: String? = null,
    val subject: String? = null,
    val title: String? = null,
) {
    val isEmpty get() = files.isEmpty() && text.isNullOrEmpty() && html.isNullOrEmpty()

    companion object {
        fun from(context: Context, intent: Intent): Payload {
            @Suppress("DEPRECATION") // the typed versions crash on some Android 13 builds
            val streams: List<Uri> = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty().filterNotNull()
            } else {
                listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM))
            }
            // Only content URIs, and never our own: otherwise another app could name one of our
            // private files and have us send it somewhere.
            val files = streams.filter {
                it.scheme == ContentResolver.SCHEME_CONTENT && it.authority != Outbox.authority(context)
            }
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
                ?: intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)?.joinToString("\n")
            var type = intent.type ?: "*/*"
            if (files.isEmpty() && !type.startsWith("text/")) type = "text/plain"
            if (files.size == 1 && '*' in type) {
                type = runCatching { context.contentResolver.getType(files[0]) }.getOrNull() ?: type
            }
            return Payload(
                type = type,
                files = files,
                text = text,
                html = intent.getStringExtra(Intent.EXTRA_HTML_TEXT),
                subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
                title = intent.getStringExtra(Intent.EXTRA_TITLE),
            )
        }
    }
}

/** Builds the second share. */
object Sender {
    /** A share with no target yet, for the system share sheet. */
    fun baseIntent(context: Context, payload: Payload): Intent {
        val several = payload.files.size > 1
        return Intent(if (several) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
            type = payload.type
            payload.text?.let { putExtra(Intent.EXTRA_TEXT, it) }
            payload.html?.let { putExtra(Intent.EXTRA_HTML_TEXT, it) }
            payload.subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
            payload.title?.let { putExtra(Intent.EXTRA_TITLE, it) }
            if (payload.files.isNotEmpty()) {
                if (several) putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(payload.files))
                else putExtra(Intent.EXTRA_STREAM, payload.files[0])
                clipData = ClipData.newUri(context.contentResolver, null, payload.files[0]).apply {
                    payload.files.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    /** The share aimed at [destination], or null if that app is gone or cannot take this content. */
    fun intentFor(context: Context, destination: Destination, payload: Payload): Intent? {
        val intent = baseIntent(context, payload)
        val candidates = context.packageManager
            .queryIntentActivities(Intent(intent).setPackage(destination.packageName), 0)
            .map { it.activityInfo }
            .filter { it.exported }
        val match = candidates.find { it.name == destination.className }
            // Apps may use another activity for several files or for text. Not for a shortcut
            // though: only its own activity understands the ID.
            ?: candidates.firstOrNull().takeIf { destination.shortcutId == null }
            ?: return null
        intent.setClassName(match.packageName, match.name)
        if (destination.recipients.isNotEmpty()) {
            intent.putExtra(Intent.EXTRA_EMAIL, destination.recipients.toTypedArray())
        }
        destination.shortcutId?.let { intent.putExtra(Intent.EXTRA_SHORTCUT_ID, it) }
        return intent
    }
}

/** Finds the photo, video or audio item behind a shared URI, which is all Android lets us delete. */
object OriginalMedia {
    private const val PHOTOS_AUTHORITY = "com.google.android.apps.photos.contentprovider"
    private const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"

    fun find(context: Context, uri: Uri): Uri? {
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return when (uri.authority) {
            MediaStore.AUTHORITY -> normalize(uri, type)
            // Google Photos wraps the real URI of on-device items in one of its path segments.
            PHOTOS_AUTHORITY -> uri.pathSegments
                .firstOrNull { it.startsWith("content://${MediaStore.AUTHORITY}/") }
                ?.let { normalize(Uri.parse(it), type) }
            MEDIA_DOCUMENTS_AUTHORITY ->
                runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
                    ?.let { normalize(it, type) }
            else -> null
        }
    }

    /** Delete requests accept only images/video/audio URIs, so turn file and download ones into those. */
    fun normalize(uri: Uri, type: String?): Uri? {
        val segments = uri.pathSegments
        val volume = segments.firstOrNull() ?: return null
        val id = segments.last().toLongOrNull() ?: return null
        val kind = when {
            segments.size == 4 && segments[2] == "media" -> segments[1]
            segments.size == 3 && segments[1] in setOf("file", "downloads") -> type?.substringBefore('/')
            else -> null // includes photo picker URIs, which cannot be deleted
        }
        val collection = when (kind) {
            "images", "image" -> MediaStore.Images.Media.getContentUri(volume)
            "video" -> MediaStore.Video.Media.getContentUri(volume)
            "audio" -> MediaStore.Audio.Media.getContentUri(volume)
            else -> return null
        }
        return ContentUris.withAppendedId(collection, id)
    }
}
