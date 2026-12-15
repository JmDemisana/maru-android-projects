package android.content

import android.content.pm.DesktopPackageManager
import android.net.ConnectivityManager
import android.net.Uri
import io.maru.manime.desktop.DesktopBuildInfo
import io.maru.manime.desktop.engine.DesktopPlatform
import io.maru.manime.desktop.engine.DesktopStore
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URI
import java.nio.file.Files

class ContentResolver {
    fun getType(uri: Uri): String? {
        val file = resolveFile(uri) ?: return null
        val ext = file.extension.lowercase()
        return when (ext) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "jpg", "jpeg" -> "image/jpeg"
            else -> runCatching { Files.probeContentType(file.toPath()) }.getOrNull() ?: "application/octet-stream"
        }
    }

    fun openInputStream(uri: Uri): InputStream? {
        val file = resolveFile(uri) ?: return null
        return if (file.isFile) FileInputStream(file) else null
    }

    private fun resolveFile(uri: Uri): File? {
        val raw = uri.toString()
        return runCatching {
            if (raw.startsWith("file:", ignoreCase = true)) File(URI(raw))
            else File(raw)
        }.getOrNull()
    }
}

class Intent(
    val action: String? = null,
    val data: Uri? = null
) {
    fun addFlags(flags: Int): Intent = this

    companion object {
        const val ACTION_VIEW = "android.intent.action.VIEW"
        const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
    }
}

open class Context {
    val applicationContext: Context get() = this
    val packageName: String = "io.maru.nanamianime"
    val filesDir: File get() = DesktopStore.appDataDir()
    val cacheDir: File get() = File(DesktopStore.appDataDir(), "cache").also { it.mkdirs() }
    val contentResolver: ContentResolver = ContentResolver()
    val packageManager: DesktopPackageManager = DesktopPackageManager(
        versionName = DesktopBuildInfo.VERSION_NAME,
        versionCode = DesktopBuildInfo.VERSION_CODE
    )

    fun getExternalFilesDir(type: String?): File =
        if (type.isNullOrBlank()) DesktopStore.defaultDownloadsDir()
        else File(DesktopStore.defaultDownloadsDir(), type).also { it.mkdirs() }

    fun getSystemService(name: String): Any? = when (name) {
        CONNECTIVITY_SERVICE -> ConnectivityManager()
        else -> null
    }

    fun startActivity(intent: Intent) {
        val url = intent.data?.toString() ?: return
        if (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
            DesktopPlatform.openExternalUrl(url)
        }
    }

    companion object {
        const val CONNECTIVITY_SERVICE = "connectivity"
    }
}

open class ContextWrapper(val baseContext: Context) : Context()
