package com.adetkov.droid

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Optional rootless shell access through Shizuku (`moe.shizuku.privileged.api`).
 * When Shizuku is running and permitted, Droid starts its exact same [Bridge] process as the shell user
 * without needing Wi-Fi, Wireless debugging, or a pairing code.
 */
object ShizukuHelper {
    const val PACKAGE = "moe.shizuku.privileged.api"
    private const val TAG = "DroidShizuku"
    private const val REQ_CODE = 4207

    /** Whether the Shizuku app is installed on this phone. */
    fun isInstalled(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(PACKAGE, 0)
        true
    }.getOrDefault(false)

    /** Whether the Shizuku binder is currently alive (service running). */
    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** Whether Shizuku is running and Droid holds its permission. */
    fun isGranted(): Boolean = isRunning() && runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Whether Droid can run shell commands via Shizuku right now. */
    fun isAvailable(): Boolean = isGranted()

    /** Opens the Shizuku app if installed. */
    fun openApp(ctx: Context): Boolean = runCatching {
        val intent = ctx.packageManager.getLaunchIntentForPackage(PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        true
    }.getOrDefault(false)

    /** Registers listeners for Shizuku binder start/death so the app can react immediately. Returns an unregister callback. */
    fun watchBinder(onChanged: () -> Unit): () -> Unit {
        val received = Shizuku.OnBinderReceivedListener { onChanged() }
        val dead = Shizuku.OnBinderDeadListener { onChanged() }
        runCatching { Shizuku.addBinderReceivedListenerSticky(received) }
        runCatching { Shizuku.addBinderDeadListener(dead) }
        return {
            runCatching { Shizuku.removeBinderReceivedListener(received) }
            runCatching { Shizuku.removeBinderDeadListener(dead) }
        }
    }

    /**
     * Prompts the user for Shizuku permission via Shizuku's system dialog.
     * Calls [onResult] with `true` if granted, `false` otherwise.
     */
    fun requestPermission(onResult: (Boolean) -> Unit) {
        if (!isRunning()) {
            onResult(false)
            return
        }
        if (isGranted()) {
            onResult(true)
            return
        }
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != REQ_CODE) return
                runCatching { Shizuku.removeRequestPermissionResultListener(this) }
                onResult(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        runCatching {
            Shizuku.addRequestPermissionResultListener(listener)
            Shizuku.requestPermission(REQ_CODE)
        }.onFailure {
            runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
            Log.w(TAG, "requestPermission failed", it)
            onResult(false)
        }
    }

    /**
     * Runs `sh -c [cmd]` through Shizuku's shell process (via `Shizuku.newProcess`).
     * Returns `(exitCode, combinedOutput)`. Throws [IOException] if Shizuku isn't available or the call fails.
     */
    fun execShell(cmd: String, timeoutS: Long = 45): Pair<Int, String> {
        if (!isAvailable()) throw IOException("Shizuku is not running or not permitted.")
        val process: ShizukuRemoteProcess = try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            )
            method.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as ShizukuRemoteProcess
        } catch (t: Throwable) {
            Log.w(TAG, "Shizuku.newProcess failed", t)
            throw IOException("Shizuku failed to start shell command: ${t.message ?: t}", t)
        }
        val out = StringBuilder()
        val reader = Thread {
            runCatching { process.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }
        }.apply { isDaemon = true; start() }
        val errReader = Thread {
            runCatching { process.errorStream.bufferedReader().forEachLine { out.appendLine(it) } }
        }.apply { isDaemon = true; start() }
        return try {
            runCatching { process.outputStream.close() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutS)
            var eofAt = 0L
            var exitCode: Int? = null
            while (exitCode == null) {
                try {
                    exitCode = process.exitValue()
                } catch (_: IllegalThreadStateException) {
                    val now = System.nanoTime()
                    if (!reader.isAlive && !errReader.isAlive) {
                        if (eofAt == 0L) eofAt = now
                        else if (now - eofAt >= TimeUnit.SECONDS.toNanos(2)) {
                            exitCode = 0
                            break
                        }
                    }
                    if (now >= deadline) {
                        runCatching { process.destroy() }
                        throw IOException("Shizuku shell command timed out after ${timeoutS}s")
                    }
                    Thread.sleep(50)
                }
            }
            reader.join(3_000)
            errReader.join(3_000)
            (exitCode ?: 0) to out.toString()
        } catch (e: IOException) {
            throw e
        } catch (t: Throwable) {
            runCatching { process.destroy() }
            throw IOException("Shizuku shell command failed: ${t.message ?: t}", t)
        }
    }
}
