package com.desmond.gptwake

import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import android.os.Process
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.PermissionChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], qualifiers = "en-rUS-w360dp-h740dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainActivityTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        @Suppress("DEPRECATION") // This setup runs only below API 33.
        override fun before() {
            if (Build.VERSION.SDK_INT >= 33 || !BuildConfig.CORE_PLANNING) return
            val app = RuntimeEnvironment.getApplication()
            val permission = "${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
            val manager = app.packageManager
            val declaration = manager.getPermissionInfo(permission, 0)
            assertEquals(app.packageName, declaration.packageName)
            assertEquals(PermissionInfo.PROTECTION_SIGNATURE, declaration.protection)
            val manifest = manager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
            assertTrue(permission in manifest.requestedPermissions.orEmpty())

            // Model the same-package signature grant before the activity registers its receiver.
            if (PermissionChecker.checkSelfPermission(app, permission) != PermissionChecker.PERMISSION_GRANTED) {
                shadowOf(app).grantPermissions(Process.myPid(), Process.myUid(), permission)
            }
            assertEquals(PermissionChecker.PERMISSION_GRANTED, PermissionChecker.checkSelfPermission(app, permission))
        }
    }).around(compose)

    @Test
    fun launchAndPermissionSetupLeaveSettingsReachable() {
        compose.onNodeWithText("Start").assertIsDisplayed()
        compose.onNodeWithText("Recent events").performScrollTo().assertIsDisplayed()
    }
}
