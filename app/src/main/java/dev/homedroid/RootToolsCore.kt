package dev.homedroid

/**
 * Where root scripts find the command-line tools Android 5 and 6 lack (homedroid5.1 port).
 *
 * Their toolbox has no head, stat, cut, sha256sum, nsenter, unshare, chroot, find, printf or tr,
 * its readlink has no `-f`, its chmod no symbolic modes such as `go-rwx`, its mount no `rprivate`
 * or `rbind` (the chroot launcher needs both) and its chcon no `-h`. The app ships a toybox as
 * `libtoybox.so`. As root, [setupScript] links the tools below to it in [binDir], a root-owned
 * folder: below API 24 all of them (the system's versions are missing or too old), from API 24
 * only those the system lacks.
 * Every root script then runs with [pathPrefix] in front, so the plain command names resolve to
 * the system's tool where it has a good one and to toybox otherwise.
 *
 * toybox picks the command from the name it was started as, so each tool is a symlink named after
 * it. The folder is root's, beside [RootChrootCore.ROOT_HOME]'s per-package folder: root must never
 * run something the app (or a module running as the app) can replace, and the toybox binary itself
 * lives in the app's library folder, which belongs to the system.
 */
object RootToolsCore {
    /** File name of the bundled toybox in the app's native library folder. */
    const val LIB = "libtoybox.so"

    /** Below this API level the system's tools are replaced even where they exist. */
    const val TOOLBOX_UNTIL_API = 24

    /** Commands linked to toybox. `toybox` itself lets scripts call `toybox kill` as on newer phones. Keep in step with native/build-toybox.sh. */
    val TOOLS = listOf(
        "basename", "chcon", "chmod", "chroot", "cut", "dirname", "find", "grep", "head", "kill", "mount", "nsenter",
        "printf", "readlink", "sha256sum", "stat", "toybox", "tr", "umount", "unshare", "wc", "which",
    )

    /** The root-owned folder that holds the links. A `-` can't occur in a package name, so it never meets another package's folder. */
    fun binDir(pkg: String): String {
        require(RootChrootCore.validPackage(pkg)) { "bad package name" }
        return "${RootChrootCore.ROOT_HOME}/$pkg-bin"
    }

    /** The folder [RootChrootCore]'s launcher at [launcher] finds the links in: the same rule as [binDir], from its own path. */
    fun binDirOfLauncher(launcher: String): String? {
        val home = launcher.removeSuffix("/${RootChrootCore.DIR}/${RootChrootCore.LAUNCHER_FILE}")
        return if (home == launcher) null else "$home-bin"
    }

    /** Whether every tool is linked, replacing the system's own, or only the missing ones. */
    fun replaceAll(sdk: Int) = sdk < TOOLBOX_UNTIL_API

    /**
     * Root script that (re)creates the links in [binDir] to [toybox]. Old links are removed first, so a
     * tool the system gained (or a toybox that moved with an app update) is picked up. Runs with the
     * system's toolbox only: nothing in it needs a tool from the list.
     */
    fun setupScript(toybox: String, binDir: String, sdk: Int): String {
        val tb = RootCore.quote(toybox)
        val d = RootCore.quote(binDir)
        val loop = if (replaceAll(sdk)) "ln -s $tb $d/\$t || exit 1"
        else "command -v \$t >/dev/null 2>&1 || ln -s $tb $d/\$t || exit 1"
        return "[ -f $tb ] || { echo 'toybox is missing'; exit 1; }\n" +
            "mkdir -p $d && chown 0:0 $d && chmod 700 $d || exit 1\n" +
            // Removed first, so `command -v` below sees only the system's tools even with the folder on PATH.
            "for t in ${TOOLS.joinToString(" ")}; do rm -f $d/\$t; done\n" +
            "for t in ${TOOLS.joinToString(" ")}; do $loop; done\n"
    }

    /** Put in front of each root script: the links win over the system's PATH. */
    fun pathPrefix(binDir: String) = "PATH=${RootCore.quote(binDir)}:\$PATH\n"
}
