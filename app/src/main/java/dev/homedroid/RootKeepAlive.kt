package dev.homedroid

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * "Keep modules alive": stops Android killing Homedroid's child processes and the app in the
 * background. The values found before the first apply are kept in [RootKeepAliveCore.STATE_FILE]
 * (in the app's files, not in the feature settings) and [revert] puts exactly those back.
 */
object RootKeepAlive : RootFeature {
    override val id = "keep-alive"
    @Volatile private var appliedAt = 0L
    /** Daemons given a lower oom_score_adj on the last apply (Android 5 only), or -1. */
    @Volatile private var protectedProcesses = -1
    /**
     * Android 5: modules start in the background after an apply and the supervisor restarts the ones
     * that exit, so new processes get the lower score on this timer while the feature is on.
     */
    private var oomTimer: ScheduledExecutorService? = null

    @Synchronized private fun startOomTimer(ctx: Context) {
        if (!RootKeepAliveCore.usesOomScore(Build.VERSION.SDK_INT) || oomTimer != null) return
        val app = ctx.applicationContext
        val script = RootKeepAliveCore.oomScript(android.os.Process.myUid(), android.os.Process.myPid(), RootKeepAliveCore.OOM_PROTECT)
        oomTimer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "keep-alive-oom").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({
                runCatching { RootKeepAliveCore.oomCount(Root.get(app).run(script).output).takeIf { n -> n >= 0 }?.let { n -> protectedProcesses = n } }
            }, RootKeepAliveCore.OOM_REPEAT_S, RootKeepAliveCore.OOM_REPEAT_S, TimeUnit.SECONDS)
        }
    }

    @Synchronized private fun stopOomTimer() { oomTimer?.shutdownNow(); oomTimer = null }

    private fun stateFile(ctx: Context) = File(ctx.filesDir, RootKeepAliveCore.STATE_FILE)
    private fun saved(ctx: Context) = RootKeepAliveCore.Snapshot.fromJson(stateFile(ctx).takeIf { it.isFile }?.readText() ?: "")

    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val pkg = ctx.packageName
        if (!RootKeepAliveCore.validPackage(pkg)) return RootCore.Outcome.failed("Unexpected package name")
        val sdk = Build.VERSION.SDK_INT
        if (saved(ctx) == null) {
            val snap = shell.run(RootKeepAliveCore.snapshotScript(sdk, pkg), RootCore.COMMAND_TIMEOUT_MS)
            if (!snap.ok) return snap.outcome
            stateFile(ctx).writeText(RootKeepAliveCore.parseSnapshot(snap.output).json().toString())
        }
        val r = shell.run(RootKeepAliveCore.applyScript(sdk, pkg, android.os.Process.myUid(), android.os.Process.myPid()), RootCore.COMMAND_TIMEOUT_MS)
        if (r.code == RootCore.TIMEOUT_CODE || r.code == RootCore.NO_SHELL_CODE) return r.outcome
        val failed = RootKeepAliveCore.failedSteps(r.output)
        if (failed.isNotEmpty()) return RootCore.Outcome.failed("Could not set: ${failed.joinToString(", ")}")
        protectedProcesses = RootKeepAliveCore.oomCount(r.output)
        startOomTimer(ctx)
        appliedAt = System.currentTimeMillis()
        return RootCore.Outcome.OK
    }

    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        stopOomTimer()
        val snap = saved(ctx)
        if (snap == null) { stateFile(ctx).delete(); appliedAt = 0; return RootCore.Outcome.OK }
        val r = shell.run(RootKeepAliveCore.revertScript(Build.VERSION.SDK_INT, ctx.packageName, snap, android.os.Process.myUid(), android.os.Process.myPid()), RootCore.COMMAND_TIMEOUT_MS)
        if (r.code == RootCore.TIMEOUT_CODE || r.code == RootCore.NO_SHELL_CODE) return r.outcome
        val failed = RootKeepAliveCore.failedSteps(r.output)
        if (failed.isNotEmpty()) return RootCore.Outcome.failed("Could not restore: ${failed.joinToString(", ")}")
        stateFile(ctx).delete(); appliedAt = 0
        return RootCore.Outcome.OK
    }

    override fun status(ctx: Context, settings: JSONObject): JSONObject = JSONObject()
        .put("applied", appliedAt > 0)
        .put("time", appliedAt / 1000)
        .put("package", ctx.packageName)
        .put("sdk", Build.VERSION.SDK_INT)
        .put("phantom", RootKeepAliveCore.hasPhantomLimit(Build.VERSION.SDK_INT))
        .put("oomProtected", protectedProcesses)
}
