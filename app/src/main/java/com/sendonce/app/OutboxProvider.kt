package com.sendonce.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException

/** Hands copies to the receiving app, read-only, and tells [Outbox] when they are read. */
class OutboxProvider : ContentProvider() {
    private val closeHandler by lazy {
        Handler(HandlerThread("outbox-close").apply { start() }.looper)
    }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Read only")
        val context = requireContext()
        val file = Outbox.fileFor(context, uri) ?: throw FileNotFoundException("Already deleted")
        Outbox.opened(context, uri)
        try {
            return ParcelFileDescriptor.open(
                file, ParcelFileDescriptor.MODE_READ_ONLY, closeHandler
            ) { Outbox.closed(context, uri) }
        } catch (e: Exception) {
            Outbox.closed(context, uri)
            throw e
        }
    }

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?,
        selectionArgs: Array<String>?, sortOrder: String?,
    ): Cursor {
        val file = Outbox.fileFor(requireContext(), uri)
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        val cursor = MatrixCursor(columns.toTypedArray(), 1)
        if (file != null) {
            cursor.addRow(columns.map { if (it == OpenableColumns.SIZE) file.length() else file.name })
        }
        return cursor
    }

    override fun getType(uri: Uri): String {
        val extension = uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int =
        throw UnsupportedOperationException()
}
