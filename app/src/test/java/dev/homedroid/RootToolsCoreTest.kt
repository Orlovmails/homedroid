package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RootToolsCoreTest {
    @Rule @JvmField val tmp = TemporaryFolder()

    private val toybox = "/data/app/dev.homedroid-1/lib/arm64/libtoybox.so"

    @Test fun theLinksLiveInARootFolderNoPackageCanShare() {
        assertEquals("/data/adb/homedroid/dev.homedroid-bin", RootToolsCore.binDir("dev.homedroid"))
        // Package names have no '-': never the folder of a package called dev.homedroid.bin or the like.
        assertFalse(RootChrootCore.validPackage("dev.homedroid-bin"))
        assertFalse(runCatching { RootToolsCore.binDir("../etc") }.isSuccess)
        assertFalse(runCatching { RootToolsCore.binDir("dev.homedroid; rm") }.isSuccess)
    }

    @Test fun theLauncherFindsTheSameFolderFromItsOwnPath() {
        for (pkg in listOf("dev.homedroid", "dev.homedroid.debug")) {
            assertEquals(RootToolsCore.binDir(pkg), RootToolsCore.binDirOfLauncher(RootChrootCore.rootLauncherPath(pkg)))
        }
        assertNull(RootToolsCore.binDirOfLauncher("/data/adb/homedroid/launcher.sh"))
        // The launcher derives it the same way in shell: ${RUN%/run/chroot}-bin, with RUN its own folder.
        val launcher = File("src/main/assets/chroot-launcher.sh").readText()
        assertEquals("run/chroot", RootChrootCore.DIR)
        assertTrue(launcher.contains("PATH=\${RUN%/run/chroot}-bin:/system/bin:"))
        assertTrue("the old phones' toolbox comes from the links too", launcher.contains("toybox kill"))
        assertFalse(launcher.contains("/system/bin/toybox"))
    }

    @Test fun oldAndroidsUseToyboxForEveryToolNewerOnlyForMissingOnes() {
        assertTrue(RootToolsCore.replaceAll(22))
        assertTrue(RootToolsCore.replaceAll(23))
        assertFalse(RootToolsCore.replaceAll(24))
        assertFalse(RootToolsCore.replaceAll(35))
        val old = RootToolsCore.setupScript(toybox, RootToolsCore.binDir("dev.homedroid"), 22)
        assertFalse(old.contains("command -v"))
        val new = RootToolsCore.setupScript(toybox, RootToolsCore.binDir("dev.homedroid"), 30)
        assertTrue(new.contains("command -v \$t >/dev/null 2>&1 || ln -s '$toybox'"))
        for (s in listOf(old, new)) {
            assertTrue(s.contains("[ -f '$toybox' ]"))
            assertTrue("root-owned and private", s.contains("chown 0:0 '/data/adb/homedroid/dev.homedroid-bin' && chmod 700"))
            assertTrue(s.contains("for t in ${RootToolsCore.TOOLS.joinToString(" ")}; do rm -f"))
        }
    }

    @Test fun everyToolTheRootScriptsNeedIsLinked() {
        for (t in listOf("head", "stat", "cut", "sha256sum", "nsenter", "unshare", "chroot", "find", "which", "basename", "dirname", "wc", "printf", "tr", "readlink", "chmod", "chcon", "mount", "umount")) {
            assertTrue(t, t in RootToolsCore.TOOLS)
        }
        // The old toolbox's chmod takes no `go-rwx`, its mount no `rprivate`, its chcon no `-h`. chown, ls and the like stay the system's own.
        for (t in listOf("chown", "ls", "cat", "rm", "ln", "mkdir")) assertFalse(t, t in RootToolsCore.TOOLS)
    }

    @Test fun theToolListMatchesWhatTheBuildPutsInToybox() {
        val build = listOf(File("../native/build-toybox.sh"), File("native/build-toybox.sh")).first(File::isFile).readText()
        val toys = Regex("""(?m)^TOYS="([^"]*)"""").find(build)!!.groupValues[1].split(' ').filter { it.isNotEmpty() }
        assertEquals(RootToolsCore.TOOLS.filter { it != "toybox" }.sorted(), toys.sorted())
    }

    @Test fun thePathPrefixPutsTheLinksFirstAndIsQuoted() {
        assertEquals("PATH='/data/adb/homedroid/dev.homedroid-bin':\$PATH\n", RootToolsCore.pathPrefix("/data/adb/homedroid/dev.homedroid-bin"))
        assertEquals("PATH='/a b'\\''c':\$PATH\n", RootToolsCore.pathPrefix("/a b'c"))
    }

    @Test fun theChrootLaunchPutsTheLinksOnPathForUnshare() {
        val launcher = RootChrootCore.rootLauncherPath("dev.homedroid")
        val bin = RootToolsCore.binDir("dev.homedroid")
        val cmd = RootChrootCore.launchCommand("/system/xbin/su", launcher, "x", "/r", "/root", emptyList(), emptyList(), listOf("true"), bin)
        assertEquals("PATH='$bin':\$PATH; exec unshare -m /system/bin/sh '$launcher' 'x'", cmd[4])
        assertTrue(RootChrootCore.isChroot(cmd))
    }

    /** Runs the setup script for real, as "root" in a user namespace (skipped where unshare -r isn't allowed). */
    @Test fun setupLinksTheToolsAndReplacesStaleLinks() {
        if (!File("/bin/sh").exists() || runCatching { ProcessBuilder("unshare", "-r", "true").start().waitFor() }.getOrNull() != 0) return
        val base = tmp.newFolder("tools")
        val fake = File(base, "libtoybox.so").apply { writeText("#!/bin/sh\necho \"\${0##*/} \$*\"\n"); setExecutable(true) }
        val bin = File(base, "adb/homedroid/dev.homedroid-bin")
        bin.mkdirs()
        File(bin, "head").writeText("stale")
        fun setup(sdk: Int, path: String = "/usr/bin:/bin"): Int =
            ProcessBuilder("unshare", "-r", "/bin/sh", "-c", RootToolsCore.setupScript(fake.path, bin.path, sdk))
                .apply { environment()["PATH"] = path }.redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() }

        assertEquals(0, setup(22))
        for (t in RootToolsCore.TOOLS) assertEquals(t, fake.path, java.nio.file.Files.readSymbolicLink(File(bin, t).toPath()).toString())
        // A script with the prefix runs toybox under the tool's name.
        val p = ProcessBuilder("/bin/sh", "-c", RootToolsCore.pathPrefix(bin.path) + "head -1 x").redirectErrorStream(true).start()
        assertEquals("head -1 x", p.inputStream.bufferedReader().readText().trim())

        // Newer Android: only what the system lacks. A Linux host has `head`; a desktop distribution has no `toybox`.
        assertEquals(0, setup(30))
        assertFalse(File(bin, "head").exists())
        assertTrue(java.nio.file.Files.isSymbolicLink(File(bin, "toybox").toPath()))

        fake.delete()
        assertEquals("no toybox, no links", 1, setup(22))
    }
}
