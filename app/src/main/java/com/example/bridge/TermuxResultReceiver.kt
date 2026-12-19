package com.example.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.json.JSONObject

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

class TermuxResultReceiver : BroadcastReceiver() {

    private data class CommandListenerEntry(
        val listener: (callbackName: String?, resultJson: String) -> Unit,
        val ownerToken: Any?
    )

    companion object {
        private const val TAG = "TermuxResultReceiver"

        private val commandListeners = ConcurrentHashMap<String, CommandListenerEntry>()

        @Volatile
        private var primaryListener: ((callbackName: String?, resultJson: String) -> Unit)? = null
        private val extraListeners = CopyOnWriteArraySet<(callbackName: String?, resultJson: String) -> Unit>()

        fun registerCommandListener(
            commandId: String,
            listener: (callbackName: String?, resultJson: String) -> Unit,
            ownerToken: Any? = null
        ) {
            if (commandId.isBlank()) return
            commandListeners[commandId] = CommandListenerEntry(listener, ownerToken)
        }

        fun unregisterCommandListener(commandId: String) {
            if (commandId.isBlank()) return
            commandListeners.remove(commandId)
        }

        fun unregisterOwnerListeners(ownerToken: Any?) {
            if (ownerToken == null) return
            val iterator = commandListeners.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value.ownerToken === ownerToken) {
                    iterator.remove()
                }
            }
        }

        fun registerActiveListener(listener: (callbackName: String?, resultJson: String) -> Unit) {
            primaryListener = listener
        }

        fun unregisterActiveListener() {
            primaryListener = null
        }

        fun unregisterActiveListener(listener: (callbackName: String?, resultJson: String) -> Unit) {
            if (primaryListener === listener) {
                primaryListener = null
            }
            extraListeners.remove(listener)
        }

        fun addActiveListener(listener: (callbackName: String?, resultJson: String) -> Unit) {
            extraListeners.add(listener)
        }

        fun removeActiveListener(listener: (callbackName: String?, resultJson: String) -> Unit) {
            extraListeners.remove(listener)
        }

        fun dispatchResult(commandId: String?, callbackName: String?, jsonString: String) {
            if (!commandId.isNullOrBlank()) {
                val matched = commandListeners.remove(commandId)
                if (matched != null) {
                    try {
                        matched.listener.invoke(callbackName, jsonString)
                    } catch (e: Exception) {
                        Log.w(TAG, "Error dispatching Termux result for commandId=$commandId", e)
                    }
                    return
                }
            }

            // Fallback only for legacy results without a matching registered commandId
            try {
                primaryListener?.invoke(callbackName, jsonString)
            } catch (e: Exception) {
                Log.w(TAG, "Error dispatching Termux result to primary listener", e)
            }
            for (listener in extraListeners) {
                try {
                    listener.invoke(callbackName, jsonString)
                } catch (e: Exception) {
                    Log.w(TAG, "Error dispatching Termux result to listener", e)
                }
            }
        }

        fun dispatchDirectResult(callbackName: String?, jsonString: String) {
            dispatchResult(null, callbackName, jsonString)
        }
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null) return

        val commandId = intent.getStringExtra(TermuxBridge.EXTRA_COMMAND_ID) ?: ""
        val callbackName = intent.getStringExtra(TermuxBridge.EXTRA_CALLBACK_NAME)

        val resultBundle = intent.getBundleExtra("result")
        val stdout = resultBundle?.getString("stdout") ?: intent.getStringExtra("stdout") ?: ""
        val stderr = resultBundle?.getString("stderr") ?: intent.getStringExtra("stderr") ?: ""
        val exitCode = if (resultBundle != null && resultBundle.containsKey("exitCode")) {
            resultBundle.getInt("exitCode", -1)
        } else {
            intent.getIntExtra("exitCode", -1)
        }
        val errCode = if (resultBundle != null && resultBundle.containsKey("err")) {
            resultBundle.getInt("err", 0)
        } else if (resultBundle != null && resultBundle.containsKey("errCode")) {
            resultBundle.getInt("errCode", 0)
        } else {
            intent.getIntExtra("errCode", 0)
        }
        val errmsg = resultBundle?.getString("errmsg") ?: intent.getStringExtra("errmsg") ?: ""

        Log.d(TAG, "Termux result received: id=$commandId exitCode=$exitCode errCode=$errCode")

        val resultJson = JSONObject().apply {
            put("success", exitCode == 0 && errCode <= 0 && errmsg.isBlank())
            put("commandId", commandId)
            put("exitCode", exitCode)
            put("errCode", errCode)
            put("stdout", stdout)
            put("stderr", stderr)
            if (errmsg.isNotBlank()) {
                put("error", errmsg)
            }
        }.toString()

        dispatchResult(commandId, callbackName, resultJson)
    }
}
