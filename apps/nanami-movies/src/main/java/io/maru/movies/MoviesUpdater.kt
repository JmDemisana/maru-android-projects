package io.maru.movies

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import io.maru.manime.readResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class MoviesUpdateFileProvider : FileProvider()

internal data class MoviesUpdate(
    val tag: String,
    val name: String,
    val code: Long,
    val bytes: Long,
    val sha256: String,
    val apkFileName: String,
    val headline: String? = null,
    val notes: List<String> = emptyList(),
)

internal object MoviesUpdater {
    private const val REPO = "JmDemisana/maru-android-projects"
    private const val ROTATOR_TAG = "nanami-movies-rotator"
    private const val ROTATOR_APK = "nanami-movies-rotator.apk"
    private const val LATEST_TAG = "nanami-movies-latest"
    private const val LATEST_APK = "nanami-movies-latest.apk"
    private const val MAX_APK_BYTES = 160L * 1024L * 1024L

    private val validVersionPattern = Regex("[0-9.]+(?:-rotator\\.[0-9]+)?")
    private val sha256Pattern = Regex("[a-f0-9]{64}")

    private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
    private val downloadClient = client.newBuilder().callTimeout(3, TimeUnit.MINUTES).build()

    private fun assetUrl(tag: String, file: String) =
        "https://github.com/$REPO/releases/download/$tag/$file"

    @Suppress("DEPRECATION")
    private fun PackageInfo.code(): Long =
        if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

    @Suppress("DEPRECATION")
    fun installedCode(context: Context): Long =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).code() }
            .getOrDefault(BuildConfig.VERSION_CODE.toLong())

    @Suppress("DEPRECATION")
    fun installedVersionName(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
            .getOrDefault(BuildConfig.VERSION_NAME)

    fun isRotatorChannel(context: Context): Boolean =
        installedVersionName(context).contains("-rotator.", ignoreCase = true) || installedCode(context) <= 1L

    suspend fun checkStableUpdate(): MoviesUpdate? = withContext(Dispatchers.IO) {
        readChannelMetadata(LATEST_TAG, LATEST_APK)
    }

    suspend fun checkRotatorUpdate(): MoviesUpdate? = withContext(Dispatchers.IO) {
        readChannelMetadata(ROTATOR_TAG, ROTATOR_APK)
    }

    suspend fun checkUpdate(context: Context): MoviesUpdate? = withContext(Dispatchers.IO) {
        if (isRotatorChannel(context)) {
            val rotator = runCatching { readChannelMetadata(ROTATOR_TAG, ROTATOR_APK) }.getOrNull()
            val stable = runCatching { readChannelMetadata(LATEST_TAG, LATEST_APK) }.getOrNull()
            listOfNotNull(rotator, stable).maxByOrNull { it.code }
        } else {
            checkStableUpdate()
        }
    }

    private suspend fun readChannelMetadata(tag: String, apkFileName: String): MoviesUpdate? {
        val request = Request.Builder()
            .url(assetUrl(tag, "update.json"))
            .header("User-Agent", "NanamiMovies-Updater")
            .build()
        val value = client.newCall(request).readResponse { response ->
            if (response.code == 404) return@readResponse null
            if (!response.isSuccessful) throw IOException("GitHub returned HTTP ${response.code}.")
            JSONObject(response.body?.string() ?: error("The update manifest is empty."))
        } ?: return null

        val name = value.getString("versionName").trim()
        val code = value.getLong("versionCode")
        val bytes = value.getLong("apkSize")
        val sha256 = value.getString("sha256").lowercase()
        require(
            validVersionPattern.matches(name) &&
                code > 0L &&
                bytes in 1L..MAX_APK_BYTES &&
                sha256Pattern.matches(sha256),
        ) { "The release manifest is invalid." }

        val headline = value.optString("headline").trim().takeIf { it.isNotEmpty() }
        val notesArr = value.optJSONArray("notes")
        val notes = buildList {
            if (notesArr != null) {
                for (i in 0 until notesArr.length()) {
                    notesArr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
        }
        return MoviesUpdate(
            tag = tag,
            name = name,
            code = code,
            bytes = bytes,
            sha256 = sha256,
            apkFileName = apkFileName,
            headline = headline,
            notes = notes,
        )
    }

    suspend fun download(
        context: Context,
        update: MoviesUpdate,
        allowSameCode: Boolean = false,
    ): File = withContext(Dispatchers.IO) {
        val currentCode = installedCode(context)
        require(if (allowSameCode) update.code >= currentCode else update.code > currentCode) {
            "This update is already installed or older than your current build."
        }
        val directory = File(context.cacheDir, "movies-updates")
        check(directory.isDirectory || directory.mkdirs()) { "Couldn't prepare update storage." }
        val temporary = File.createTempFile("part-", ".apk", directory)
        try {
            val request = Request.Builder().url(assetUrl(update.tag, update.apkFileName)).build()
            downloadClient.newCall(request).readResponse { response ->
                if (!response.isSuccessful) throw IOException("The download returned HTTP ${response.code}.")
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                val body = response.body ?: error("The update is empty.")
                body.byteStream().use { input ->
                    temporary.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            size += count
                            check(size <= update.bytes) { "The update size changed. Check again." }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                    }
                }
                val checksum = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                check(size == update.bytes && checksum == update.sha256) { "The update checksum changed. Check again." }
            }
            verify(context, temporary, update, allowSameCode = allowSameCode)
            val verified = File(directory, "nanami-movies-${update.code}.apk")
            check(temporary.renameTo(verified)) { "Couldn't stage the verified APK." }
            directory.listFiles()?.filter { it != verified && it.name.startsWith("nanami-movies-") }?.forEach { it.delete() }
            verified
        } finally {
            temporary.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun verify(
        context: Context,
        file: File,
        update: MoviesUpdate,
        allowSameCode: Boolean = false,
    ) {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val current = manager.getPackageInfo(context.packageName, flags)
        val candidate = manager.getPackageArchiveInfo(file.absolutePath, flags) ?: error("Android couldn't read the update APK.")
        fun PackageInfo.signers() = (if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures)
            .orEmpty().map { it.toCharsString() }.toSet()
        val codeOk = if (allowSameCode) candidate.code() >= current.code() else candidate.code() > current.code()
        check(
            candidate.packageName == current.packageName &&
                candidate.versionName == update.name &&
                candidate.code() == update.code &&
                codeOk,
        ) { "The APK version doesn't match the release." }
        val trusted = current.signers()
        check(trusted.isNotEmpty() && trusted == candidate.signers()) { "The APK signing certificate doesn't match." }
    }

    fun install(context: Context, apk: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
        return true
    }
}
