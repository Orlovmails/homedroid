package dev.homedroid

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import java.io.File

/**
 * A mounted storage volume: internal shared storage, an SD card or a USB drive.
 *
 * Before Android 11, apps can't write outside their own folder on secondary volumes (SD
 * cards, USB drives), even with the storage permission; only [appDir] is writable there. Such
 * volumes are [appDirOnly]. A [privateMount] is a USB disk the root feature "disks" mounted under the app's own
 * folder: usable without any storage permission.
 */
class Volume(val label: String, val root: File, val removable: Boolean, val appDir: File?, val appDirOnly: Boolean, val privateMount: Boolean = false) {
    val free get() = root.freeSpace
}

/**
 * Where apps keep their bulk data (media, photos). By default that is private storage inside
 * the app and needs no permission; a visible folder on any volume needs "All files access"
 * (Android 11+) or the storage permission (Android 10).
 */
object Storage {
    /**
     * Mounted volumes from StorageManager and the public storage directory, with a raw mount
     * fallback on devices that omit the public alias. Recomputed on each refresh.
     */
    fun volumes(ctx: Context): List<Volume> {
        val sm = ctx.systemService(StorageManager::class.java)
        val appDirs = ctx.getExternalFilesDirs(null).filterNotNull().let { dirs ->
            if (Build.VERSION.SDK_INT < 24) dirs + missingLegacyAppDirs(ctx, sm, dirs) else dirs
        }
        // Android 5-6 have no StorageVolume API: derive the volumes from the app's own external dirs.
        val systemVolumes = if (Build.VERSION.SDK_INT >= 24) sm.storageVolumes else emptyList()
        val declared = if (Build.VERSION.SDK_INT < 24) legacyVolumes(appDirs) else systemVolumes.mapNotNull { v ->
            if (!StorageCore.isUsableState(v.state)) return@mapNotNull null
            val root = when {
                Build.VERSION.SDK_INT >= 30 -> v.directory
                v.isPrimary -> @Suppress("DEPRECATION") Environment.getExternalStorageDirectory()
                else -> v.uuid?.let { File("/storage/$it") }
            } ?: return@mapNotNull null
            val desc = v.getDescription(ctx)
            val usb = !v.isPrimary && v.isRemovable && StorageCore.looksLikeUsb(desc)
            VolumeCandidate(root, desc, v.isRemovable, v.isPrimary, usb)
        }
        val scanned = try { StorageCore.scanStorage(File("/storage")) } catch (_: Exception) { emptyList() }
        val rawMounts = if (Build.VERSION.SDK_INT >= 30 && hasAccess(ctx)) {
            val uuids = systemVolumes.filter { !it.isPrimary && it.isRemovable }.mapNotNull { it.uuid }
            StorageCore.scanMediaRw(File("/mnt/media_rw"), uuids) {
                runCatching { File("/proc/self/mountinfo").useLines { StorageCore.rawMountNames(it) } }.getOrDefault(emptyList())
            }
        } else emptyList()
        val system = StorageCore.merge(declared, scanned, rawMounts).mapNotNull { c ->
            val appDir = appDirs.firstOrNull { it.path.startsWith(c.root.path + "/") }
            // Android 5-6 with the SD card write group (a rooted phone's platform.xml) can use the whole card.
            val appDirOnly = Build.VERSION.SDK_INT < 30 && !c.primary && !(Build.VERSION.SDK_INT < 24 && c.root.canWrite())
            if (appDirOnly && appDir == null) return@mapNotNull null
            Volume(StorageCore.label(c.description, c.usb), c.root, c.removable, appDir, appDirOnly)
        }
        return system + RootDisks.volumes(ctx)
    }

    /**
     * Volumes on Android 5-6 (homedroid5.1 port): each external files dir sits on one volume, at
     * <root>/Android/data/<package>/files; the first is the primary (internal) storage.
     */
    private fun legacyVolumes(appDirs: List<File>): List<VolumeCandidate> = appDirs.mapIndexedNotNull { i, dir ->
        if (!StorageCore.isUsableState(Environment.getExternalStorageState(dir))) return@mapIndexedNotNull null
        val root = dir.path.substringBefore("/Android/data/", "").takeIf { it.isNotEmpty() }?.let(::File)
            ?: return@mapIndexedNotNull null
        val primary = i == 0
        val removable = !primary && Environment.isExternalStorageRemovable(dir)
        val desc = when {
            primary -> "Internal storage"
            root.name.contains("usb", ignoreCase = true) || root.name.contains("otg", ignoreCase = true) -> "USB storage"
            else -> "SD card"
        }
        VolumeCandidate(root, desc, removable, primary, !primary && StorageCore.looksLikeUsb(desc))
    }

    /**
     * Android 5-6 build getExternalFilesDirs from the SECONDARY_STORAGE variable, which some
     * firmwares (MediaTek ones with swappable storage, such as the Lenovo P1ma40) leave empty, so
     * the SD card is missing (homedroid5.1 port). StorageManager's hidden volume list still has it.
     */
    private fun legacyRemovableRoots(sm: StorageManager): List<File> = try {
        val volumes = sm.javaClass.getMethod("getVolumeList").invoke(sm) as Array<*>
        val state = sm.javaClass.getMethod("getVolumeState", String::class.java)
        volumes.filterNotNull().mapNotNull { v ->
            val path = v.javaClass.getMethod("getPath").invoke(v) as? String ?: return@mapNotNull null
            val primary = v.javaClass.getMethod("isPrimary").invoke(v) as? Boolean ?: true
            if (primary || !StorageCore.isUsableState(state.invoke(sm, path) as? String)) null else File(path)
        }
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * The app's folder on each card that getExternalFilesDirs left out. The mount service shares the
     * missing variable and refuses to create it ("Invalid mkdirs path"), so the folder is used only
     * if it already exists; `adb shell mkdir -p <card>/Android/data/dev.homedroid/files` makes it.
     */
    private fun missingLegacyAppDirs(ctx: Context, sm: StorageManager, known: List<File>): List<File> =
        legacyRemovableRoots(sm).filter { root -> known.none { it.path.startsWith(root.path + "/") } }
            .map { File(it, "Android/data/${ctx.packageName}/files") }
            .filter { dir ->
                if (!dir.isDirectory) dir.mkdirs() // works where the card is writable (see appDirOnly)
                if (!dir.isDirectory) runCatching { askMountServiceToCreate(ctx, sm, dir) }
                dir.isDirectory
            }

    /** What getExternalFilesDirs does on a healthy firmware; a no-op where it is refused. */
    private fun askMountServiceToCreate(ctx: Context, sm: StorageManager, dir: File) {
        val mount = StorageManager::class.java.getDeclaredField("mMountService").apply { isAccessible = true }.get(sm) ?: return
        mount.javaClass.getMethod("mkdirs", String::class.java, String::class.java).invoke(mount, ctx.packageName, dir.absolutePath)
    }

    /**
     * Whole cards on Android 5-6: readable with the storage permission but usually writable only
     * inside the app's folder, so Files lists them read-only (beside that folder, when it exists).
     * A writable card is a regular volume instead.
     */
    fun readOnlyLegacyCards(ctx: Context): List<File> =
        if (Build.VERSION.SDK_INT >= 24) emptyList()
        else legacyRemovableRoots(ctx.systemService(StorageManager::class.java)).filter { it.canRead() && !it.canWrite() }

    fun hasAccess(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)

    fun requestAccess(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            activity.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${activity.packageName}"),
                )
            )
        } else {
            activity.requestPermissionsCompat(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_CODE,
            )
        }
    }

    /** The folder [app] would use on [volume]. */
    fun folderOn(volume: Volume, app: AppDef) =
        if (volume.appDirOnly) File(volume.appDir, app.storageFolder)
        else File(volume.root, "Homedroid/${app.storageFolder}")

    /** Whether using [volume] needs [requestAccess] first. */
    fun needsAccess(volume: Volume) = !volume.appDirOnly && !volume.privateMount

    const val REQUEST_CODE = 42
}
