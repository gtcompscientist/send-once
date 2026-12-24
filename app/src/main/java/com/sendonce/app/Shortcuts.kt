package com.sendonce.app

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Process
import org.xmlpull.v1.XmlPullParser

const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

fun Drawable.toBitmap(size: Int, inset: Int = 0, background: Int = Color.TRANSPARENT): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(background)
    setBounds(inset, inset, size - inset, size - inset)
    draw(canvas)
    return bitmap
}

fun destinationIcon(context: Context, destination: Destination): Drawable? {
    val saved = Store(context).iconFile(destination)
    if (saved.exists()) {
        BitmapFactory.decodeFile(saved.path)?.let {
            return android.graphics.drawable.BitmapDrawable(context.resources, it)
        }
    }
    val pm = context.packageManager
    return runCatching {
        destination.component?.let { pm.getActivityIcon(it) }
            ?: pm.getApplicationIcon(destination.packageName)
    }.getOrNull()
}

/** Publishes our destinations so they appear as people/targets in the system share sheet. */
object OwnShortcuts {
    private const val CATEGORY = "com.sendonce.app.category.DESTINATION"

    fun publish(context: Context, destinations: List<Destination>) {
        val manager = context.getSystemService(ShortcutManager::class.java)
        val shortcuts = destinations.take(manager.maxShortcutCountPerActivity)
            .mapIndexed { rank, destination ->
                ShortcutInfo.Builder(context, destination.id)
                    .setShortLabel(destination.label)
                    .setRank(rank)
                    .setCategories(setOf(CATEGORY))
                    .setLongLived(true)
                    .setActivity(ComponentName(context, MainActivity::class.java))
                    .setIntent(
                        Intent(Intent.ACTION_MAIN).setClass(context, MainActivity::class.java)
                    )
                    .apply {
                        destinationIcon(context, destination)?.let {
                            val bitmap = it.toBitmap(216, inset = 40, background = Color.WHITE)
                            setIcon(Icon.createWithAdaptiveBitmap(bitmap))
                        }
                    }
                    .build()
            }
        manager.dynamicShortcuts = shortcuts
    }

    fun disable(context: Context, destination: Destination) {
        val manager = context.getSystemService(ShortcutManager::class.java)
        manager.removeLongLivedShortcuts(listOf(destination.id))
    }

    /** Helps the share sheet rank the destinations that are used most. */
    fun used(context: Context, destination: Destination) {
        context.getSystemService(ShortcutManager::class.java).reportShortcutUsed(destination.id)
    }
}

/** One <share-target> an app declares: shortcuts with all [categories] are sent to [targetClass]. */
data class ShareTarget(val targetClass: String, val categories: Set<String>) {
    fun accepts(shortcutCategories: Set<String>) =
        categories.isNotEmpty() && shortcutCategories.containsAll(categories)

    companion object {
        fun parse(parser: XmlPullParser, packageName: String): List<ShareTarget> {
            val targets = mutableListOf<ShareTarget>()
            var targetClass: String? = null
            val categories = mutableSetOf<String>()
            while (true) {
                when (parser.next()) {
                    XmlPullParser.END_DOCUMENT -> return targets
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "share-target" -> {
                            targetClass = parser.getAttributeValue(ANDROID_NS, "targetClass")
                                ?.let { if (it.startsWith(".")) packageName + it else it }
                            categories.clear()
                        }
                        "category" -> if (targetClass != null) {
                            parser.getAttributeValue(ANDROID_NS, "name")?.let(categories::add)
                        }
                    }
                    XmlPullParser.END_TAG -> if (parser.name == "share-target") {
                        targetClass?.let { targets += ShareTarget(it, categories.toSet()) }
                        targetClass = null
                    }
                }
            }
        }
    }
}

class DeviceShortcut(val destination: Destination, val appLabel: String, val icon: Bitmap?)

/** Reads the share shortcuts of all other apps. Works only while we are the default home app. */
object DeviceShortcuts {
    fun canRead(context: Context) =
        context.getSystemService(LauncherApps::class.java).hasShortcutHostPermission()

    fun load(context: Context): List<DeviceShortcut> {
        val pm = context.packageManager
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val targets = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            PackageManager.GET_META_DATA,
        ).map { it.activityInfo }
            .filter { it.packageName != context.packageName }
            .groupBy(ActivityInfo::packageName) { shareTargets(pm, it) }
            .mapValues { it.value.flatten().distinct() }

        return targets.filterValues { it.isNotEmpty() }.flatMap { (packageName, shareTargets) ->
            val appLabel = pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString()
            val query = LauncherApps.ShortcutQuery().setPackage(packageName).setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_CACHED
            )
            launcherApps.getShortcuts(query, Process.myUserHandle()).orEmpty()
                .filter { it.isEnabled }
                .mapNotNull { shortcut ->
                    val target = shareTargets.find { it.accepts(shortcut.categories.orEmpty()) }
                        ?: return@mapNotNull null
                    val label = shortcut.shortLabel ?: shortcut.longLabel ?: return@mapNotNull null
                    DeviceShortcut(
                        Destination(
                            label = label.toString(),
                            packageName = packageName,
                            className = target.targetClass,
                            shortcutId = shortcut.id,
                        ),
                        appLabel,
                        runCatching { launcherApps.getShortcutIconDrawable(shortcut, 0) }
                            .getOrNull()?.toBitmap(192),
                    )
                }
        }.sortedWith(compareBy({ it.appLabel.lowercase() }, { it.destination.label.lowercase() }))
    }

    private fun shareTargets(pm: PackageManager, activity: ActivityInfo): List<ShareTarget> =
        runCatching {
            activity.loadXmlMetaData(pm, "android.app.shortcuts")?.use {
                ShareTarget.parse(it, activity.packageName)
            }
        }.getOrNull().orEmpty()
}

/** Switches the temporary home app entry on and off. */
object HomeRole {
    private fun alias(context: Context) =
        ComponentName(context.packageName, "com.sendonce.app.HomeAlias")

    fun requestIntent(context: Context): Intent {
        setEnabled(context, true)
        return context.getSystemService(RoleManager::class.java)
            .createRequestRoleIntent(RoleManager.ROLE_HOME)
    }

    fun isEnabled(context: Context) =
        context.packageManager.getComponentEnabledSetting(alias(context)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Stops being a home app, so Android goes back to the real one. */
    fun release(context: Context) {
        if (isEnabled(context)) setEnabled(context, false)
    }

    private fun setEnabled(context: Context, enabled: Boolean) {
        context.packageManager.setComponentEnabledSetting(
            alias(context),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }
}
