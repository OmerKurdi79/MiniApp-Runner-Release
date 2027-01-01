package com.example

import com.example.bridge.BridgeAccessResult
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgeSecurityPolicy
import com.example.bridge.NativeAppsBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeAppsBridgePolicyTest {

    @Test
    fun appsPermissionGroupIsOffByDefaultAndBlockedOnRemoteOrigins() {
        assertEquals(BridgePermissionGroup.APPS, BridgePermissionGroup.fromPrefSuffix("apps"))
        assertFalse(BridgePermissionGroup.APPS.defaultAllowWhenUnset)

        assertEquals(
            BridgeAccessResult.PROMPT_REQUIRED,
            BridgeSecurityPolicy.evaluatePermission(
                isLocalOrigin = true,
                storedDecision = BridgePermissionDecision.UNSET,
                trustLocalByDefault = false,
                defaultAllowWhenUnset = BridgePermissionGroup.APPS.defaultAllowWhenUnset
            )
        )
        assertEquals(
            BridgeAccessResult.DENY_REMOTE_ORIGIN,
            BridgeSecurityPolicy.evaluatePermission(
                isLocalOrigin = false,
                storedDecision = BridgePermissionDecision.ALLOW,
                trustLocalByDefault = true,
                defaultAllowWhenUnset = BridgePermissionGroup.APPS.defaultAllowWhenUnset
            )
        )
    }

    @Test
    fun packageNameValidationRejectsMalformedInputs() {
        assertTrue(NativeAppsBridge.isValidPackageName("com.android.settings"))
        assertTrue(NativeAppsBridge.isValidPackageName("org.mozilla.firefox_beta"))
        assertTrue(NativeAppsBridge.isValidPackageName("io.app1.sub_2"))

        assertFalse(NativeAppsBridge.isValidPackageName(null))
        assertFalse(NativeAppsBridge.isValidPackageName(""))
        assertFalse(NativeAppsBridge.isValidPackageName("settings"))
        assertFalse(NativeAppsBridge.isValidPackageName("../etc/passwd"))
        assertFalse(NativeAppsBridge.isValidPackageName("com.example..bad"))
        assertFalse(NativeAppsBridge.isValidPackageName("com.example/foo"))
        assertFalse(NativeAppsBridge.isValidPackageName("com.example.foo?bar=1"))
    }

    @Test
    fun iconSizeIsClampedToSafeBounds() {
        assertEquals(NativeAppsBridge.MIN_ICON_SIZE, NativeAppsBridge.clampIconSize(-10))
        assertEquals(NativeAppsBridge.MIN_ICON_SIZE, NativeAppsBridge.clampIconSize(8))
        assertEquals(96, NativeAppsBridge.clampIconSize(96))
        assertEquals(NativeAppsBridge.MAX_ICON_SIZE, NativeAppsBridge.clampIconSize(2048))
    }
}
