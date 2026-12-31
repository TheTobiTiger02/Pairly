package dev.pairly.android.continuity.mirror

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import dev.pairly.android.continuity.Access
import dev.pairly.android.features.mirror.wholeScreenIntent

class SoundConsentActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (!allowed()) return finish()
        if (state == null) {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                askCapture()
            else requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 2)
        }
    }

    private fun allowed() = dev.pairly.android.continuity.ContinuitySession.grants and Access.AUDIO != 0 &&
        intent.getStringExtra("host") == dev.pairly.android.continuity.link.Link.hostId &&
        dev.pairly.android.continuity.stream.MediaChannel.isOpen

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 2 && results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED && allowed())
            askCapture()
        else finish()
    }

    private fun askCapture() {
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).wholeScreenIntent(), 1)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK && data != null && allowed()) {
            startForegroundService(Intent(this, SoundService::class.java).setAction(SoundService.ACTION_START)
                .putExtra("host", intent.getStringExtra("host")).putExtra("result", resultCode).putExtra("projection", data))
        }
        finish()
    }
}
