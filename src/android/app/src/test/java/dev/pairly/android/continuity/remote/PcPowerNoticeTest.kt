package dev.pairly.android.continuity.remote

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.pairly.android.R
import dev.pairly.android.continuity.link.PcHelper
import dev.pairly.android.continuity.link.UpSnap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PcPowerNoticeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun aPcThatComesBackByItselfIsReportedAndStays() {
        context.getSharedPreferences("continuity_power", Context.MODE_PRIVATE).edit().putLong("offAt", System.currentTimeMillis() - 45_000).commit()
        PcPower.onConnected(context)
        assertTrue(PcPower.state.value is PcPower.State.CameBack)
        val shown = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals(context.getString(R.string.power_back_title), shadowOf(shown).contentTitle.toString())
        assertEquals("doesn't disappear by itself", 0L, shown.timeoutAfter)
        PcPower.dismiss()
        PcPower.onConnected(context)
        assertEquals("said once", PcPower.State.Idle, PcPower.state.value)
    }

    @Test fun anUpSnapSetupStaysWithItsPc() {
        context.getSharedPreferences("continuity_upsnap", Context.MODE_PRIVATE).edit().putString("password", "x").commit()
        UpSnap.onHost(context, "first")
        UpSnap.onHost(context, "first")
        assertTrue(UpSnap.isSetUp(context))
        UpSnap.onHost(context, "second")
        assertFalse(UpSnap.isSetUp(context))
    }

    @Test fun unlockingStaysWithItsPcAndLearnsWhereItIs() {
        val prefs = context.getSharedPreferences("continuity_remote", Context.MODE_PRIVATE)
        prefs.edit().putString("token", "x").putString("addresses", "192.168.1.4").commit()
        PcHelper.onHost(context, "first", "100.64.0.2")
        PcHelper.onHost(context, "first", "8.8.8.8")
        PcHelper.onHost(context, "first", "pc.local")
        assertEquals("100.64.0.2,192.168.1.4", prefs.getString("addresses", null))
        PcHelper.onHost(context, "second", "192.168.1.9")
        assertFalse(PcHelper.isSetUp(context))
    }
}
