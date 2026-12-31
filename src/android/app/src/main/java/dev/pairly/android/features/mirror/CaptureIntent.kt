package dev.pairly.android.features.mirror

import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build

/**
 * Android 14 and newer offer "a single app" first, which would show the PC one app and stop when
 * it closes. Mirroring and sound always mean the whole phone, so that is the only choice asked for.
 */
fun MediaProjectionManager.wholeScreenIntent(): Intent =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
    else createScreenCaptureIntent()
