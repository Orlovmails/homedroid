package dev.homedroid

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.DownloadManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.storage.StorageManager
import android.view.accessibility.AccessibilityManager

/*
 * homedroid5.1 port: shims for framework calls newer than Android 5.1 (API 22).
 * Each one uses the platform call where it exists and the older equivalent below it.
 */

private val SERVICE_NAMES: Map<Class<*>, String> = mapOf(
    AccessibilityManager::class.java to Context.ACCESSIBILITY_SERVICE,
    ActivityManager::class.java to Context.ACTIVITY_SERVICE,
    AlarmManager::class.java to Context.ALARM_SERVICE,
    CameraManager::class.java to Context.CAMERA_SERVICE,
    ClipboardManager::class.java to Context.CLIPBOARD_SERVICE,
    ConnectivityManager::class.java to Context.CONNECTIVITY_SERVICE,
    DownloadManager::class.java to Context.DOWNLOAD_SERVICE,
    KeyguardManager::class.java to Context.KEYGUARD_SERVICE,
    NotificationManager::class.java to Context.NOTIFICATION_SERVICE,
    NsdManager::class.java to Context.NSD_SERVICE,
    PowerManager::class.java to Context.POWER_SERVICE,
    StorageManager::class.java to Context.STORAGE_SERVICE,
    WifiManager::class.java to Context.WIFI_SERVICE,
)

/**
 * [Context.getSystemService] by class, which needs API 23. Below that, services missing from
 * [SERVICE_NAMES] (or absent on the device, such as BiometricManager) come back null.
 */
@Suppress("UNCHECKED_CAST")
fun <T> Context.systemService(cls: Class<T>): T =
    if (Build.VERSION.SDK_INT >= 23) getSystemService(cls)
    else SERVICE_NAMES[cls]?.let { (if (cls == WifiManager::class.java) applicationContext else this).getSystemService(it) } as T

/** [Context.startForegroundService] (API 26); a plain started service before that. */
fun Context.startForegroundServiceCompat(intent: Intent): ComponentName? =
    if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)

/**
 * Creates a notification channel on API 26+; earlier Android has no channels. [silent] drops
 * sound and vibration; [description] is shown in the system's channel settings.
 */
fun NotificationManager.createChannelCompat(
    id: String,
    name: CharSequence,
    importance: Int,
    silent: Boolean = false,
    description: String? = null,
) {
    if (Build.VERSION.SDK_INT < 26) return
    createNotificationChannel(NotificationChannel(id, name, importance).apply {
        if (description != null) this.description = description
        if (silent) {
            setSound(null, null)
            enableVibration(false)
        }
    })
}

/** [Notification.Builder] for [channel] on API 26+, the channel-less builder before. */
@Suppress("DEPRECATION")
fun notificationBuilder(ctx: Context, channel: String): Notification.Builder =
    if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel) else Notification.Builder(ctx)

/** [Context.checkSelfPermission] (API 23); below it, install-time grants decide. */
fun Context.hasPermission(permission: String): Boolean =
    if (Build.VERSION.SDK_INT >= 23) checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    else checkPermission(permission, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED

/**
 * [android.app.Activity.requestPermissions] (API 23). Before that, permissions are granted at
 * install, so the result is reported straight back from the install-time state.
 */
fun android.app.Activity.requestPermissionsCompat(permissions: Array<String>, requestCode: Int) {
    if (Build.VERSION.SDK_INT >= 23) requestPermissions(permissions, requestCode)
    else {
        val results = IntArray(permissions.size) {
            if (hasPermission(permissions[it])) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        }
        // Activity has no onRequestPermissionsResult before API 23, so call the app's own override.
        runCatching {
            javaClass.getMethod("onRequestPermissionsResult", Int::class.javaPrimitiveType, Array<String>::class.java, IntArray::class.java)
                .invoke(this, requestCode, permissions, results)
        }
    }
}

/*
 * java.lang.Process gained isAlive, destroyForcibly and a timed waitFor in Java 8, which Android
 * ships from API 26. These call them where they exist (any JVM, Android 8+, and subclasses that
 * override them) and fall back only when the runtime lacks the method.
 */

/** [java.lang.Process.isAlive]: a running process has no exit value yet. */
val java.lang.Process.aliveCompat: Boolean
    @android.annotation.SuppressLint("NewApi")
    get() = try {
        isAlive
    } catch (_: NoSuchMethodError) {
        try {
            exitValue(); false
        } catch (_: IllegalThreadStateException) {
            true
        }
    }

/** [java.lang.Process.destroyForcibly]; Android's [java.lang.Process.destroy] already sends SIGKILL. */
@android.annotation.SuppressLint("NewApi")
fun java.lang.Process.destroyForciblyCompat() {
    try {
        destroyForcibly()
    } catch (_: NoSuchMethodError) {
        destroy()
    }
}

/** [java.lang.Process.waitFor] with a timeout: true once the process has exited. */
@android.annotation.SuppressLint("NewApi")
fun java.lang.Process.waitForCompat(timeout: Long, unit: java.util.concurrent.TimeUnit): Boolean {
    try {
        return waitFor(timeout, unit)
    } catch (_: NoSuchMethodError) {
    }
    val deadline = System.nanoTime() + unit.toNanos(timeout)
    while (aliveCompat) {
        val left = deadline - System.nanoTime()
        if (left <= 0) return false
        Thread.sleep(minOf(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(left) + 1, 50))
    }
    return true
}

/** [java.net.URLConnection.getContentLengthLong] (API 24); -1 when unknown. */
val java.net.URLConnection.contentLengthCompat: Long
    get() = if (Build.VERSION.SDK_INT >= 24) contentLengthLong else getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L

/** [android.view.View.setTooltipText] (API 26); older Android has no tooltips, so it is dropped. */
var android.view.View.tooltipCompat: CharSequence?
    get() = if (Build.VERSION.SDK_INT >= 26) tooltipText else null
    set(value) {
        if (Build.VERSION.SDK_INT >= 26) tooltipText = value
    }

/** The first configured locale ([android.content.res.Configuration.getLocales] needs API 24). */
@Suppress("DEPRECATION")
val android.content.res.Configuration.primaryLocale: java.util.Locale
    get() = if (Build.VERSION.SDK_INT >= 24) locales[0] else locale

/** A notification action with no icon ([Notification.Action.Builder] taking an Icon needs API 23). */
@Suppress("DEPRECATION")
fun notificationAction(title: CharSequence, intent: android.app.PendingIntent): Notification.Action.Builder =
    if (Build.VERSION.SDK_INT >= 23) Notification.Action.Builder(null as android.graphics.drawable.Icon?, title, intent)
    else Notification.Action.Builder(0, title, intent)

/** [ConnectivityManager.getActiveNetwork] (API 23): before it, the connected network of the active type. */
@Suppress("DEPRECATION")
fun ConnectivityManager.activeNetworkCompat(): android.net.Network? {
    if (Build.VERSION.SDK_INT >= 23) return activeNetwork
    val type = activeNetworkInfo?.takeIf { it.isConnected }?.type ?: return null
    return allNetworks.firstOrNull { getNetworkInfo(it)?.let { i -> i.isConnected && i.type == type } == true }
}

/** [CameraManager.setTorchMode] (API 23). Older Android can only light the torch from an open camera. */
fun CameraManager.setTorchCompat(cameraId: String, on: Boolean) {
    if (Build.VERSION.SDK_INT >= 23) setTorchMode(cameraId, on)
    else if (on) throw UnsupportedOperationException("Flashlight control needs Android 6.0 or newer")
}

/** [PowerManager.isIgnoringBatteryOptimizations] (API 23); Android 5 has no Doze, so always true. */
fun PowerManager.ignoresBatteryOptimizationsCompat(pkg: String): Boolean =
    Build.VERSION.SDK_INT < 23 || isIgnoringBatteryOptimizations(pkg)

/** [PackageManager.canRequestPackageInstalls] (API 26); before it, the "Unknown sources" setting. */
@Suppress("DEPRECATION")
fun Context.canInstallPackagesCompat(): Boolean =
    if (Build.VERSION.SDK_INT >= 26) packageManager.canRequestPackageInstalls()
    else android.provider.Settings.Secure.getInt(contentResolver, android.provider.Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1

/** A concurrent set ([java.util.concurrent.ConcurrentHashMap.newKeySet] returns a type missing before API 24). */
fun <T> concurrentSet(): MutableSet<T> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<T, Boolean>())

/** Package and version of the WebView in use ([android.webkit.WebView.getCurrentWebViewPackage] needs API 26). */
fun Context.webViewPackageCompat(): android.content.pm.PackageInfo? {
    if (Build.VERSION.SDK_INT >= 26) return android.webkit.WebView.getCurrentWebViewPackage()
    for (name in listOf("com.google.android.webview", "com.android.webview", "com.android.chrome")) {
        try {
            return packageManager.getPackageInfo(name, 0)
        } catch (_: PackageManager.NameNotFoundException) {
        }
    }
    return null
}
