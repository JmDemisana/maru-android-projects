package io.maru.manime

import android.content.Context
import io.maru.manime.desktop.DesktopBuildInfo
import io.maru.manime.desktop.engine.DesktopUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal data class NanamiRelease(
    val tag: String,
    val version: String,
    val code: Long,
    val sha256: String,
    val bytes: Long,
    val apkFileName: String = "NanamiAnime-rotator-x64-setup.exe",
    val downloadUrl: String? = null,
    val headline: String? = null,
    val notes: List<String> = emptyList()
)

internal object NanamiUpdater {
    fun installedCode(context: Context): Long = DesktopBuildInfo.VERSION_CODE
    fun installedVersionName(context: Context): String = DesktopBuildInfo.VERSION_NAME
    fun isRotatorChannel(context: Context): Boolean =
        DesktopBuildInfo.CHANNEL.equals("rotator", ignoreCase = true)

    suspend fun checkStableUpdate(): NanamiRelease? = withContext(Dispatchers.IO) {
        val res = runCatching {
            DesktopUpdater.checkForUpdate(DesktopBuildInfo.VERSION_NAME, rotatorChannel = false)
        }.getOrNull() ?: return@withContext null
        if (!res.available) return@withContext null
        NanamiRelease(
            tag = res.tag,
            version = res.version,
            code = DesktopBuildInfo.VERSION_CODE + 1L,
            sha256 = res.expectedSha256.orEmpty(),
            bytes = 0L,
            downloadUrl = res.downloadUrl
        )
    }

    suspend fun checkRotatorUpdate(): NanamiRelease? = withContext(Dispatchers.IO) {
        val res = runCatching {
            DesktopUpdater.checkForUpdate(DesktopBuildInfo.VERSION_NAME, rotatorChannel = true)
        }.getOrNull() ?: return@withContext null
        if (!res.available) return@withContext null
        NanamiRelease(
            tag = res.tag,
            version = res.version,
            code = DesktopBuildInfo.VERSION_CODE + 1L,
            sha256 = res.expectedSha256.orEmpty(),
            bytes = 0L,
            downloadUrl = res.downloadUrl
        )
    }

    suspend fun checkUpdate(context: Context): NanamiRelease? =
        if (isRotatorChannel(context)) checkRotatorUpdate() else checkStableUpdate()

    suspend fun download(
        context: Context,
        release: NanamiRelease,
        allowSameCode: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val url = release.downloadUrl ?: error("Missing installer URL")
        DesktopUpdater.downloadAndRunInstaller(
            downloadUrl = url,
            expectedSha256 = release.sha256.takeIf { it.length == 64 }
        ) { pct, _ -> onProgress(pct / 100f) }
        File(System.getProperty("java.io.tmpdir"), "NanamiAnimeUpdate/NanamiAnime-update-setup.exe")
    }

    fun openInstaller(context: Context, file: File): Boolean = true
}
