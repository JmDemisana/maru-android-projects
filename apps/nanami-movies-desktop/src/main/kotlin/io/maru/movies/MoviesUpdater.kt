package io.maru.movies

import android.content.Context
import io.maru.movies.desktop.MoviesDesktopBuildInfo
import io.maru.movies.desktop.engine.MoviesDesktopUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal data class MoviesUpdate(
    val tag: String,
    val name: String,
    val code: Long,
    val sha256: String,
    val downloadUrl: String? = null
)

internal object MoviesUpdater {
    fun installedCode(context: Context): Long = MoviesDesktopBuildInfo.VERSION_CODE
    fun installedVersionName(context: Context): String = MoviesDesktopBuildInfo.VERSION_NAME
    fun isRotatorChannel(context: Context): Boolean =
        MoviesDesktopBuildInfo.CHANNEL.equals("rotator", ignoreCase = true)

    suspend fun checkStableUpdate(): MoviesUpdate? = withContext(Dispatchers.IO) {
        val res = runCatching {
            MoviesDesktopUpdater.checkForUpdate(MoviesDesktopBuildInfo.VERSION_NAME, rotatorChannel = false)
        }.getOrNull() ?: return@withContext null
        if (!res.available) return@withContext null
        MoviesUpdate(
            tag = res.tag,
            name = res.version,
            code = MoviesDesktopBuildInfo.VERSION_CODE + 1L,
            sha256 = res.expectedSha256.orEmpty(),
            downloadUrl = res.downloadUrl
        )
    }

    suspend fun checkRotatorUpdate(): MoviesUpdate? = withContext(Dispatchers.IO) {
        val res = runCatching {
            MoviesDesktopUpdater.checkForUpdate(MoviesDesktopBuildInfo.VERSION_NAME, rotatorChannel = true)
        }.getOrNull() ?: return@withContext null
        if (!res.available) return@withContext null
        MoviesUpdate(
            tag = res.tag,
            name = res.version,
            code = MoviesDesktopBuildInfo.VERSION_CODE + 1L,
            sha256 = res.expectedSha256.orEmpty(),
            downloadUrl = res.downloadUrl
        )
    }

    suspend fun checkUpdate(context: Context): MoviesUpdate? =
        if (isRotatorChannel(context)) checkRotatorUpdate() else checkStableUpdate()

    suspend fun download(
        context: Context,
        update: MoviesUpdate,
        allowSameCode: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val url = update.downloadUrl ?: error("Missing installer URL")
        MoviesDesktopUpdater.downloadAndRunInstaller(
            downloadUrl = url,
            expectedSha256 = update.sha256.takeIf { it.length == 64 }
        ) { pct, _ -> onProgress(pct / 100f) }
        File(System.getProperty("java.io.tmpdir"), "NanamiMoviesUpdate/NanamiMovies-update-setup.exe")
    }
}
