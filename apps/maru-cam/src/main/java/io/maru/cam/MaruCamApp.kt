package io.maru.cam

import android.app.Application
import io.maru.cam.data.SettingsRepository
import io.maru.cam.recorder.ClipStore
import io.maru.cam.service.CameraController

class MaruCamApp : Application() {
    lateinit var settingsRepo: SettingsRepository
        private set
    lateinit var clipStore: ClipStore
        private set
    lateinit var controller: CameraController
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepo = SettingsRepository(this)
        clipStore = ClipStore(this)
        controller = CameraController(this, settingsRepo, clipStore)
    }
}
