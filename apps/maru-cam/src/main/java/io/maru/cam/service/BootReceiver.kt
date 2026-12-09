package io.maru.cam.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.maru.cam.data.SettingsRepository

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val repo = SettingsRepository(context)
            if (repo.current.autoStartOnBoot) {
                CameraMonitorService.start(context)
            }
        }
    }
}
