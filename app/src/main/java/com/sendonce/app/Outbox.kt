package com.sendonce.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Private, temporary copies of shared files: outbox/<share id>/<index>/<file name>.
 *
 * Android never tells the sender when a receiving app has finished with a file, so the outbox
 * watches the reads instead. A copy is deleted once nobody has it open and it has not been read
 * for [Store.keepMinutes]. A copy that was never read is deleted after [UNREAD_MILLIS].
 */
object Outbox {
    val UNREAD_MILLIS = TimeUnit.HOURS.toMillis(24)
    private const val READ_MARKER = "last_read"

    private val openCounts = ConcurrentHashMap<String, Int>()

    fun root(context: Context) = File(context.filesDir, "outbox")

    /** Copies [sources] and returns URIs of the copies. All or nothing: a failure leaves no files. */
    @Throws(IOException::class)
    fun copyIn(context: Context, sources: List<Uri>, isCancelled: () -> Boolean = { false }): List<Uri> {
        val shareId = UUID.randomUUID().toString()
        val shareDir = File(root(context), shareId)
        openCounts.merge(shareId, 1, Int::plus) // keeps the sweeper away while copying
        try {
            return sources.mapIndexed { index, source ->
                val file = File(shareDir, "$index/${fileName(context, source)}")
                if (!file.parentFile!!.mkdirs()) throw IOException("Cannot create ${file.parent}")
                val input = context.contentResolver.openInputStream(source)
                    ?: throw IOException("Nothing to read")
                input.use {
                    file.outputStream().use { output ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            if (isCancelled()) throw IOException("Cancelled")
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                    }
                }
                Uri.Builder().scheme("content").authority(authority(context))
                    .appendPath(shareId).appendPath(index.toString()).appendPath(file.name).build()
            }.also { SweepJob.schedule(context) }
        } catch (e: Throwable) {
            shareDir.deleteRecursively()
            throw e
        } finally {
            released(shareId)
        }
    }

    fun authority(context: Context) = "${context.packageName}.outbox"

    /** The file behind one of our URIs, or null if it is gone or the URI is not well formed. */
    fun fileFor(context: Context, uri: Uri): File? {
        val segments = uri.pathSegments
        if (segments.size != 3) return null
        val root = root(context).canonicalFile
        val file = File(root, segments.joinToString("/")).canonicalFile
        return file.takeIf { it.path.startsWith(root.path + File.separator) && it.isFile }
    }

    fun opened(context: Context, uri: Uri) {
        val shareId = uri.pathSegments[0]
        openCounts.merge(shareId, 1, Int::plus)
        markRead(context, shareId)
    }

    fun closed(context: Context, uri: Uri) {
        val shareId = uri.pathSegments[0]
        markRead(context, shareId)
        released(shareId)
    }

    private fun released(shareId: String) {
        openCounts.computeIfPresent(shareId) { _, n -> if (n > 1) n - 1 else null }
    }

    private fun markRead(context: Context, shareId: String) {
        val dir = File(root(context), shareId)
        if (dir.isDirectory) runCatching { File(dir, READ_MARKER).writeText("") }
    }

    /** Deletes finished copies. Returns true if some copies are still being kept. */
    fun sweep(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val keepMillis = TimeUnit.MINUTES.toMillis(Store(context).keepMinutes.toLong())
        for (dir in shares(context)) {
            if (openCounts.containsKey(dir.name)) continue
            val marker = File(dir, READ_MARKER)
            val expiry = if (marker.exists()) marker.lastModified() + keepMillis
            else dir.lastModified() + UNREAD_MILLIS
            if (now >= expiry) dir.deleteRecursively()
        }
        return shares(context).isNotEmpty()
    }

    fun deleteAll(context: Context) {
        shares(context).forEach { it.deleteRecursively() }
    }

    fun shares(context: Context): List<File> = root(context).listFiles()?.toList().orEmpty()

    fun sizeBytes(context: Context): Long =
        root(context).walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    private fun fileName(context: Context, uri: Uri): String {
        val shown = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        val name = safeName(shown ?: uri.lastPathSegment.orEmpty())
        if (name.substringAfterLast('.', "").isNotEmpty()) return name
        val extension = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(context.contentResolver.getType(uri))
        return if (extension == null) name else "$name.$extension"
    }

    /** The name comes from another app, so it must not be able to point outside our folder. */
    fun safeName(name: String): String {
        val cleaned = name.substringAfterLast('/').filter { it >= ' ' && it !in "\\:*?\"<>|" }.trim()
        if (cleaned.trim('.').isEmpty()) return "file"
        // The file system limit is 255 bytes; a character can take up to 4 of them.
        val extension = cleaned.substringAfterLast('.', "").take(10)
        return if (cleaned.length <= 60) cleaned
        else cleaned.take(48).trimEnd('.') + if (extension.isEmpty()) "" else ".$extension"
    }
}

/** Runs [Outbox.sweep] every 15 minutes for as long as there are copies to look after. */
class SweepJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "sweep") {
            val more = Outbox.sweep(this)
            jobFinished(params, false)
            if (!more) getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val JOB_ID = 1

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(JOB_ID) != null) return
            scheduler.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, SweepJob::class.java))
                    .setPeriodic(TimeUnit.MINUTES.toMillis(15))
                    .setPersisted(true)
                    .build()
            )
        }
    }
}
