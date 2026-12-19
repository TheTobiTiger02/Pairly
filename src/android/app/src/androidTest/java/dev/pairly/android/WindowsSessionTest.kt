package dev.pairly.android

import android.app.Activity
import androidx.test.core.app.ActivityScenario
import dev.pairly.android.continuity.remote.WindowsSession
import org.junit.Assert.*
import org.junit.Test

class WindowsSessionTest {
    @Test fun privateNetworksOnly() {
        for (ip in listOf("127.0.0.1", "localhost", "203.0.113.1", "10.1", "192.168.0.0:3389", "100.128.0.1"))
            assertFalse(WindowsSession.privateRoute(ip))
        for (ip in listOf("192.168.1.1", "100.65.0.1", "10.0.0.1", "172.31.0.1"))
            assertTrue(WindowsSession.privateRoute(ip))
    }

    @Test fun nativeClientClosesAnUnavailableSession() {
        System.loadLibrary("pairly_rdp")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var session: WindowsSession
            scenario.onActivity { activity ->
                val ctor = WindowsSession::class.java.getDeclaredConstructor(Activity::class.java)
                ctor.isAccessible = true
                session = ctor.newInstance(activity)
            }
            val bytes = ByteArray::class.java
            val method = WindowsSession::class.java.getDeclaredMethod("connect", bytes, bytes, bytes, bytes, bytes)
            method.isAccessible = true
            val temporary = "fixture".toByteArray()
            assertEquals(false, method.invoke(session, "127.0.0.1".toByteArray(), "fixture".toByteArray(),
                ByteArray(0), temporary, ByteArray(32)))
            assertTrue(temporary.all { it == 0.toByte() })
        }
    }
}
