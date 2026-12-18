package com.giber.mediasystem

import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GiberInstallationTest {
    @Test
    fun applicationIdentityAndBackupPolicy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.giber.mediasystem", context.packageName)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }
}
