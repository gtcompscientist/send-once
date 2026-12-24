package com.sendonce.app

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ShortcutManager
import android.net.Uri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SendOnceTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val source = Uri.parse("content://other.app/photo.jpg")

    private fun offer(uri: Uri = source, bytes: ByteArray = byteArrayOf(1, 2, 3)) =
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }

    private fun installApp(packageName: String, vararg activities: Pair<String, String>) {
        val pm = shadowOf(context.packageManager)
        for ((name, action) in activities) {
            val component = ComponentName(packageName, name)
            pm.addActivityIfNotPresent(component).exported = true
            pm.addIntentFilterForActivity(component, IntentFilter(action).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataType("*/*")
            })
        }
    }

    // --- Outbox

    @Test fun `copy is readable, then deleted once it has been idle`() {
        offer()
        val copy = Outbox.copyIn(context, listOf(source)).single()
        val file = Outbox.fileFor(context, copy)!!
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())

        Outbox.opened(context, copy)
        val late = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(3)
        assertTrue("kept while open", Outbox.sweep(context, late))

        Outbox.closed(context, copy)
        val now = System.currentTimeMillis()
        assertTrue("kept just after reading", Outbox.sweep(context, now + TimeUnit.MINUTES.toMillis(14)))
        assertFalse(Outbox.sweep(context, now + TimeUnit.MINUTES.toMillis(16)))
        assertNull(Outbox.fileFor(context, copy))
    }

    @Test fun `unread copy is kept for a day`() {
        offer()
        Outbox.copyIn(context, listOf(source))
        val now = System.currentTimeMillis()
        assertTrue(Outbox.sweep(context, now + TimeUnit.HOURS.toMillis(23)))
        assertFalse(Outbox.sweep(context, now + TimeUnit.HOURS.toMillis(25)))
    }

    @Test fun `failed copy leaves nothing behind`() {
        offer()
        val broken = Uri.parse("content://other.app/broken")
        shadowOf(context.contentResolver).registerInputStreamSupplier(broken) {
            object : java.io.InputStream() {
                override fun read(): Int = throw IOException("broken")
            }
        }
        try {
            Outbox.copyIn(context, listOf(source, broken))
            fail()
        } catch (_: IOException) {
        }
        assertTrue(Outbox.shares(context).isEmpty())
    }

    @Test fun `names and URIs cannot escape the outbox`() {
        assertEquals("passwd", Outbox.safeName("../../etc/passwd"))
        assertEquals("file", Outbox.safeName(".."))
        assertEquals("file", Outbox.safeName(""))
        assertTrue(Outbox.safeName("é".repeat(400) + ".jpeg").endsWith(".jpeg"))
        assertTrue(Outbox.safeName("é".repeat(400) + ".jpeg").toByteArray().size < 255)

        File(context.filesDir, "secret").writeText("x")
        assertNull(Outbox.fileFor(context, Uri.parse("content://a/..%2Fsecret/%2E/%2E")))
        assertNull(Outbox.fileFor(context, Uri.parse("content://a/x/../..%2Fsecret")))
    }

    // --- Payload

    @Test fun `only foreign content URIs are accepted`() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(
            Intent.EXTRA_STREAM,
            arrayListOf(
                source,
                Uri.parse("file:///data/data/com.sendonce.app/shared_prefs/send_once.xml"),
                Uri.parse("content://${Outbox.authority(context)}/a/0/b"),
            ),
        )
        assertEquals(listOf(source), Payload.from(context, intent).files)
    }

    @Test fun `text is passed on`() {
        val incoming = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "hello").putExtra(Intent.EXTRA_SUBJECT, "hi")
        val out = Sender.baseIntent(context, Payload.from(context, incoming))
        assertEquals(Intent.ACTION_SEND, out.action)
        assertEquals("text/plain", out.type)
        assertEquals("hello", out.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("hi", out.getStringExtra(Intent.EXTRA_SUBJECT))
    }

    // --- Sender

    private val files = Payload("image/jpeg", listOf(Uri.parse("content://o/a/0/1.jpg")))
    private val twoFiles = files.copy(files = files.files + Uri.parse("content://o/a/1/2.jpg"))

    @Test fun `email destination fills in the recipients and grants access`() {
        installApp("mail", "mail.Compose" to Intent.ACTION_SEND)
        val out = Sender.intentFor(
            context, Destination("Boss", "mail", email = "a@example.com, b@example.com"), files,
        )!!
        assertEquals(ComponentName("mail", "mail.Compose"), out.component)
        assertArrayEquals(
            arrayOf("a@example.com", "b@example.com"), out.getStringArrayExtra(Intent.EXTRA_EMAIL),
        )
        assertTrue(out.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(1, out.clipData!!.itemCount)
    }

    @Test fun `app destination uses the app's activity for several files`() {
        installApp("app", "app.One" to Intent.ACTION_SEND, "app.Many" to Intent.ACTION_SEND_MULTIPLE)
        val destination = Destination("App", "app", "app.One")
        assertEquals("app.One", Sender.intentFor(context, destination, files)!!.component!!.className)
        val many = Sender.intentFor(context, destination, twoFiles)!!
        assertEquals("app.Many", many.component!!.className)
        assertEquals(2, many.clipData!!.itemCount)
    }

    @Test fun `shortcut destination passes the ID to its own activity only`() {
        installApp("chat", "chat.Share" to Intent.ACTION_SEND, "chat.Other" to Intent.ACTION_SEND_MULTIPLE)
        val destination = Destination("Mum", "chat", "chat.Share", shortcutId = "42")
        assertEquals(
            "42", Sender.intentFor(context, destination, files)!!.getStringExtra(Intent.EXTRA_SHORTCUT_ID),
        )
        assertNull(Sender.intentFor(context, destination, twoFiles))
    }

    @Test fun `missing app gives no intent`() {
        assertNull(Sender.intentFor(context, Destination("Gone", "gone", "gone.Share"), files))
    }

    // --- Originals

    @Test fun `media URIs are recognised`() {
        fun find(uri: String, type: String? = null) =
            OriginalMedia.normalize(Uri.parse(uri), type)?.toString()

        val image = "content://media/external/images/media/7"
        assertEquals(image, find(image))
        assertEquals(image, find("content://media/external/file/7", "image/png"))
        assertNull(find("content://media/external/file/7", "application/pdf"))
        assertNull(find("content://media/picker/0/com.example.provider/media/7", "image/png"))

        val wrapped = "content://com.google.android.apps.photos.contentprovider/-1/1/" +
            Uri.encode(image) + "/ORIGINAL/NONE/image%2Fjpeg/123"
        assertEquals(image, OriginalMedia.find(context, Uri.parse(wrapped)).toString())
        assertNull(OriginalMedia.find(context, Uri.parse("content://evil/" + Uri.encode(image))))
    }

    // --- Shortcuts

    @Test fun `destinations are stored and published to the share sheet`() {
        val store = Store(context)
        val a = Destination("A", "a", "a.A")
        val b = Destination("B", "b", email = "")
        store.add(a)
        store.add(b)
        assertEquals(listOf(a, b), Store(context).destinations)
        store.moveToTop(b)
        val published = context.getSystemService(ShortcutManager::class.java).dynamicShortcuts
        assertEquals(setOf(a.id, b.id), published.map { it.id }.toSet())
        assertEquals(setOf("com.sendonce.app.category.DESTINATION"), published[0].categories)
        store.remove(b)
        assertEquals(listOf(a), store.destinations)
    }

    @Test fun `share targets are parsed and matched by category`() {
        val targets = context.resources.getXml(R.xml.share_targets).use { ShareTarget.parse(it, "p") }
        val target = targets.single()
        assertEquals("com.sendonce.app.ShareActivity", target.targetClass)
        assertTrue(target.accepts(target.categories + "extra"))
        assertFalse(target.accepts(setOf("extra")))
    }

    // --- The whole way through

    @Test fun `picking a shortcut in the share sheet sends without asking`() {
        offer()
        installApp("mail", "mail.Compose" to Intent.ACTION_SEND)
        val destination = Destination("Boss", "mail", email = "a@example.com")
        Store(context).add(destination)

        val incoming = Intent(Intent.ACTION_SEND).setType("image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, source)
            .putExtra(Intent.EXTRA_SHORTCUT_ID, destination.id)
        val controller = Robolectric.buildActivity(ShareActivity::class.java, incoming).setup()
        var started: Intent? = null
        for (i in 1..100) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            started = shadowOf(controller.get()).nextStartedActivity
            if (started != null) break
            Thread.sleep(50)
        }
        assertNotNull(started)
        assertEquals("mail", started!!.component!!.packageName)
        assertArrayEquals(arrayOf("a@example.com"), started.getStringArrayExtra(Intent.EXTRA_EMAIL))
        @Suppress("DEPRECATION")
        val sent = started.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals(Outbox.authority(context), sent.authority)
        assertArrayEquals(byteArrayOf(1, 2, 3), Outbox.fileFor(context, sent)!!.readBytes())
        assertTrue("not media, so nothing to wait for", controller.get().isFinishing)
    }
}
