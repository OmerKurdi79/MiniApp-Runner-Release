package com.example.bridge

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArraySet

object ShizukuBridge {
    private const val TAG = "ShizukuBridge"
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val SHIZUKU_REQUEST_CODE = 8001

    private val stateListeners = CopyOnWriteArraySet<() -> Unit>()
    private val permissionCallbacks = CopyOnWriteArraySet<(Int, Int) -> Unit>()
    private var listenersInitialized = false

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        Log.d(TAG, "Shizuku binder received")
        notifyStateChanged()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        Log.d(TAG, "Shizuku binder dead")
        notifyStateChanged()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            Log.d(TAG, "Shizuku permission result: requestCode=$requestCode, grantResult=$grantResult")
            notifyStateChanged()
            for (cb in permissionCallbacks) {
                try {
                    cb(requestCode, grantResult)
                } catch (e: Throwable) {
                    Log.w(TAG, "Error in permission callback", e)
                }
            }
            permissionCallbacks.clear()
        }

    @Synchronized
    fun initListeners(context: Context? = null) {
        if (!listenersInitialized) {
            try {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionResultListener)
                listenersInitialized = true
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to register Shizuku listeners", e)
            }
        }
        if (context != null && !isShizukuAvailable()) {
            requestBinderRefresh(context)
        }
    }

    fun requestBinderRefresh(context: Context) {
        try {
            ShizukuProvider.requestBinderForNonProviderProcess(context.applicationContext)
        } catch (e: Throwable) {
            Log.d(TAG, "requestBinderForNonProviderProcess skipped: ${e.message}")
        }
    }

    fun addStateListener(listener: () -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: () -> Unit) {
        stateListeners.remove(listener)
    }

    private fun notifyStateChanged() {
        for (listener in stateListeners) {
            try {
                listener()
            } catch (e: Throwable) {
                Log.w(TAG, "Error notifying Shizuku state listener", e)
            }
        }
    }

    fun isShizukuInstalled(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    SHIZUKU_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun isShizukuAvailable(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (e: Throwable) {
            false
        }
    }

    fun isPermissionGranted(): Boolean {
        return try {
            if (!isShizukuAvailable()) return false
            if (Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        } catch (e: Throwable) {
            false
        }
    }

    fun requestPermission(onResult: ((Int, Int) -> Unit)? = null) {
        try {
            initListeners()
            if (!isShizukuAvailable()) {
                onResult?.invoke(SHIZUKU_REQUEST_CODE, PackageManager.PERMISSION_DENIED)
                return
            }
            if (isPermissionGranted()) {
                onResult?.invoke(SHIZUKU_REQUEST_CODE, PackageManager.PERMISSION_GRANTED)
                notifyStateChanged()
                return
            }
            if (onResult != null) {
                permissionCallbacks.add(onResult)
            }
            Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to request Shizuku permission", e)
            onResult?.invoke(SHIZUKU_REQUEST_CODE, PackageManager.PERMISSION_DENIED)
        }
    }

    fun openShizukuApp(context: Context): Boolean {
        return try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            if (launchIntent != null) {
                launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    private val newProcessMethod: Method? by lazy {
        try {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply {
                isAccessible = true
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku newProcess method reflection lookup failed", e)
            null
        }
    }

    private const val MAX_OUTPUT_CHARS = 2 * 1024 * 1024 // 2 MB cap per stream
    private const val COMMAND_TIMEOUT_SECONDS = 60L

    private fun readBoundedStream(stream: InputStream): String {
        val sb = StringBuilder()
        var truncated = false
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                if (!truncated) {
                    val l = line ?: ""
                    if (sb.length + l.length + 1 <= MAX_OUTPUT_CHARS) {
                        sb.append(l).append('\n')
                    } else {
                        val remaining = (MAX_OUTPUT_CHARS - sb.length).coerceAtLeast(0)
                        if (remaining > 0) sb.append(l.take(remaining))
                        sb.append("\n[output truncated]")
                        truncated = true
                    }
                }
            }
        }
        return sb.toString().trimEnd()
    }

    suspend fun executeCommand(command: String): String = withContext(Dispatchers.IO) {
        val result = JSONObject()
        if (!isShizukuAvailable()) {
            result.put("success", false)
            result.put("error", "Shizuku service is not running or binder not connected.")
            return@withContext result.toString()
        }

        if (!isPermissionGranted()) {
            result.put("success", false)
            result.put("error", "Shizuku permission not granted. Request permission first.")
            return@withContext result.toString()
        }

        val method = newProcessMethod
        if (method == null) {
            result.put("success", false)
            result.put("error", "Shizuku process runner is unavailable in this environment.")
            return@withContext result.toString()
        }

        var process: Process? = null
        try {
            process = method.invoke(
                null,
                arrayOf("sh", "-c", command),
                null,
                null
            ) as Process

            val proc = process
            val (stdout, stderr, exitCode, timedOut) = coroutineScope {
                val outDeferred = async(Dispatchers.IO) {
                    try { readBoundedStream(proc.inputStream) } catch (_: Exception) { "" }
                }
                val errDeferred = async(Dispatchers.IO) {
                    try { readBoundedStream(proc.errorStream) } catch (_: Exception) { "" }
                }
                val waitDeferred = async(Dispatchers.IO) {
                    try {
                        proc.waitFor()
                    } catch (_: InterruptedException) {
                        null
                    }
                }
                val waitResult = withTimeoutOrNull(COMMAND_TIMEOUT_SECONDS * 1000L) {
                    waitDeferred.await()
                }
                val finished = waitResult != null
                if (!finished) {
                    try { proc.destroy() } catch (_: Exception) {}
                    waitDeferred.cancel()
                }
                val code = if (finished) proc.exitValue() else -1
                Quad(outDeferred.await(), errDeferred.await(), code, !finished)
            }

            if (timedOut) {
                result.put("success", false)
                result.put("error", "Command timed out after ${COMMAND_TIMEOUT_SECONDS}s")
                result.put("exitCode", -1)
                result.put("stdout", stdout)
                result.put("stderr", stderr)
            } else {
                result.put("success", exitCode == 0)
                result.put("exitCode", exitCode)
                result.put("stdout", stdout)
                result.put("stderr", stderr)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Error executing Shizuku command: $command", e)
            result.put("success", false)
            result.put("error", e.message ?: "Execution failed")
            result.put("exitCode", -1)
            result.put("stdout", "")
            result.put("stderr", e.stackTraceToString())
        } finally {
            try { process?.destroy() } catch (_: Exception) {}
        }

        result.toString()
    }

    private data class Quad(val stdout: String, val stderr: String, val exitCode: Int, val timedOut: Boolean)
}
