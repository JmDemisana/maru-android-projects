package io.maru.cam.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.maru.cam.data.SettingsRepository

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            val repo = SettingsRepository(context)
            if (repo.current.autoStartOnBoot) {
                CameraMonitorService.start(context)
            }
        }
    }
}
