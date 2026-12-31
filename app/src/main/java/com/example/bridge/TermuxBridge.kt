package com.example.bridge

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

object TermuxBridge {
    private const val TAG = "TermuxBridge"
    private val pendingIntentSeq = AtomicInteger(1)

    const val TERMUX_PACKAGE = "com.termux"
    private const val TERMUX_SERVICE = "com.termux.app.RunCommandService"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"

    const val EXTRA_RUN_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_RUN_COMMAND_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_RUN_COMMAND_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_RUN_COMMAND_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_RUN_COMMAND_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

    const val ACTION_TERMUX_RESULT = "com.omerkurdi.miniapprunner.TERMUX_RESULT"
    const val EXTRA_COMMAND_ID = "extra_command_id"
    const val EXTRA_CALLBACK_NAME = "extra_callback_name"

    fun isTermuxInstalled(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(TERMUX_PACKAGE, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun isPermissionGranted(context: Context): Boolean {
        return context.checkSelfPermission(PERMISSION_RUN_COMMAND) == PackageManager.PERMISSION_GRANTED
    }

    fun isReady(context: Context): Boolean {
        return isTermuxInstalled(context) && isPermissionGranted(context)
    }

    fun tryAutoGrantPermissionViaShizuku(context: Context): Boolean {
        return try {
            if (isPermissionGranted(context)) return true
            if (ShizukuBridge.isPermissionGranted()) {
                val pkg = context.packageName
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    CoroutineScope(Dispatchers.IO).launch {
                        ShizukuBridge.executeCommand("pm grant $pkg $PERMISSION_RUN_COMMAND")
                    }
                    false
                } else {
                    runBlocking(Dispatchers.IO) {
                        ShizukuBridge.executeCommand("pm grant $pkg $PERMISSION_RUN_COMMAND")
                    }
                    isPermissionGranted(context)
                }
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to auto-grant RUN_COMMAND via Shizuku", e)
            false
        }
    }

    fun executeSilent(
        context: Context,
        executable: String,
        arguments: Array<String>,
        workDir: String? = null,
        callbackName: String? = null,
        onResult: ((callbackName: String?, resultJson: String) -> Unit)? = null,
        ownerToken: Any? = null,
        redactArgsInLog: Boolean = false
    ): String {
        val commandId = UUID.randomUUID().toString()
        if (onResult != null) {
            TermuxResultReceiver.registerCommandListener(commandId, onResult, ownerToken)
        }

        // Verify and auto-heal RUN_COMMAND permission via Shizuku if lost
        if (!isPermissionGranted(context)) {
            tryAutoGrantPermissionViaShizuku(context)
        }

        if (!isPermissionGranted(context)) {
            val errorMsg = "Permission com.termux.permission.RUN_COMMAND is not granted. Please authorize it in Runner Settings."
            Log.e(TAG, errorMsg)
            val errorJson = JSONObject().apply {
                put("success", false)
                put("commandId", commandId)
                put("exitCode", -1)
                put("errCode", -1)
                put("stdout", "")
                put("stderr", "")
                put("error", errorMsg)
            }
            TermuxResultReceiver.dispatchResult(commandId, callbackName, errorJson.toString())
            return commandId
        }

        val intent = Intent().apply {
            component = ComponentName(TERMUX_PACKAGE, TERMUX_SERVICE)
            action = ACTION_RUN_COMMAND
            putExtra(EXTRA_RUN_COMMAND_PATH, executable)
            putExtra(EXTRA_RUN_COMMAND_ARGUMENTS, arguments)
            putExtra(EXTRA_RUN_COMMAND_WORKDIR, workDir ?: "/data/data/com.termux/files/home")
            putExtra(EXTRA_RUN_COMMAND_BACKGROUND, true)
            putExtra(EXTRA_RUN_COMMAND_SESSION_ACTION, "0")

            // Attach PendingIntent for two-way output callback
            val resultIntent = Intent(context, TermuxResultReceiver::class.java).apply {
                action = ACTION_TERMUX_RESULT
                putExtra(EXTRA_COMMAND_ID, commandId)
                if (!callbackName.isNullOrBlank()) {
                    putExtra(EXTRA_CALLBACK_NAME, callbackName)
                }
            }

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }

            val pendingIntent = PendingIntent.getBroadcast(
                context,
                pendingIntentSeq.getAndIncrement() and 0x7fffffff,
                resultIntent,
                flags
            )
            putExtra(EXTRA_PENDING_INTENT, pendingIntent)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            val loggedArgs = if (redactArgsInLog) "[redacted args]" else arguments.joinToString(" ")
            Log.d(TAG, "Termux RUN_COMMAND dispatched: $executable $loggedArgs")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start Termux service", e)
            val errorJson = JSONObject().apply {
                put("success", false)
                put("commandId", commandId)
                put("exitCode", -1)
                put("errCode", -1)
                put("stdout", "")
                put("stderr", "")
                put("error", e.message ?: "Failed to dispatch Termux command")
            }
            TermuxResultReceiver.dispatchResult(commandId, callbackName, errorJson.toString())
        }

        return commandId
    }
}
