package com.example.bridge

import android.content.Context
import android.content.SharedPreferences

/**
 * SharedPreferences-backed storage for the global "Trust Local MiniApps by Default" toggle
 * and per-MiniApp bridge permission decisions keyed by stable `MiniAppStorageManager` storageId.
 */
object BridgePermissionManager {
    private const val PREFS_NAME = "miniapp_runner_prefs"
    const val KEY_TRUST_LOCAL_BY_DEFAULT = "trust_local_miniapps_by_default"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isTrustLocalByDefault(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TRUST_LOCAL_BY_DEFAULT, false)

    fun isTrustLocalByDefault(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_TRUST_LOCAL_BY_DEFAULT, false)

    fun setTrustLocalByDefault(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TRUST_LOCAL_BY_DEFAULT, enabled).apply()
    }

    fun getDecision(
        context: Context,
        storageId: String,
        group: BridgePermissionGroup
    ): BridgePermissionDecision {
        val raw = prefs(context).getString(BridgeSecurityPolicy.decisionPrefKey(storageId, group), null)
        return BridgePermissionDecision.fromStored(raw)
    }

    fun getAllDecisions(
        context: Context,
        storageId: String
    ): Map<BridgePermissionGroup, BridgePermissionDecision> {
        val sp = prefs(context)
        return BridgePermissionGroup.entries.associateWith { group ->
            BridgePermissionDecision.fromStored(
                sp.getString(BridgeSecurityPolicy.decisionPrefKey(storageId, group), null)
            )
        }
    }

    fun setDecision(
        context: Context,
        storageId: String,
        group: BridgePermissionGroup,
        decision: BridgePermissionDecision
    ) {
        val key = BridgeSecurityPolicy.decisionPrefKey(storageId, group)
        val editor = prefs(context).edit()
        val stored = decision.toStoredValue()
        if (stored == null) {
            editor.remove(key)
        } else {
            editor.putString(key, stored)
        }
        editor.apply()
    }

    fun clearDecisions(context: Context, storageId: String) {
        val editor = prefs(context).edit()
        BridgePermissionGroup.entries.forEach { group ->
            editor.remove(BridgeSecurityPolicy.decisionPrefKey(storageId, group))
        }
        editor.apply()
    }
}
