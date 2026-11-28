package fluxo.conf.feat

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

internal class PlayDeclaredPermissionsTest {

    @Test
    fun `finds every declaration-form shape and nothing else`() {
        // A merged manifest as AGP writes it: SDK permissions sit beside the app's own.
        val manifest = """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="x">
                <uses-permission android:name="android.permission.INTERNET"/>
                <uses-permission android:name="android.permission.ACCESS_BACKGROUND_LOCATION"/>
                <uses-permission-sdk-23 android:name="android.permission.READ_SMS"/>
                <uses-permission android:name="android.permission.health.READ_STEPS"/>
                <uses-permission android:name="android.permission.QUERY_ALL_PACKAGES"/>
                <permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/>
                <application>
                    <service android:name=".A"
                        android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"/>
                    <service android:name=".B"
                        android:permission="android.permission.BIND_JOB_SERVICE"/>
                </application>
            </manifest>
        """.trimIndent()
        assertEquals(
            mapOf(
                "android.permission.ACCESS_BACKGROUND_LOCATION" to PlayPolicy.BACKGROUND_LOCATION,
                "android.permission.READ_SMS" to PlayPolicy.SMS_CALL_LOG,
                "android.permission.health.READ_STEPS" to PlayPolicy.SENSITIVE,
                "android.permission.BIND_ACCESSIBILITY_SERVICE" to PlayPolicy.SENSITIVE,
            ),
            sensitivePermissions(manifest),
        )
    }
}
