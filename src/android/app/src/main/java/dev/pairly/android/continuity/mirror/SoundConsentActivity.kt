package dev.pairly.android.continuity.mirror

import dev.pairly.android.continuity.Access
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle

class SoundConsentActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 1)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK && data != null &&
            dev.pairly.android.continuity.ContinuitySession.grants and Access.AUDIO != 0) {
            startForegroundService(Intent(this, SoundService::class.java).setAction(SoundService.ACTION_START)
                .putExtra("result", resultCode).putExtra("projection", data))
        }
        finish()
    }
}
