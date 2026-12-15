package io.maru.movies.desktop.engine

import io.maru.manime.readResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object MoviesDesktopStore {
    fun appDataDir(): File {
        val base = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("user.home")
        return File(base, "NanamiMovies").also { it.mkdirs() }
    }

    fun defaultDownloadsDir(): File {
        val home = System.getProperty("user.home") ?: "."
        return File(File(home, "Videos"), "Nanami Movies/Downloads").also { it.mkdirs() }
    }

    fun clipsDir(): File {
        val home = System.getProperty("user.home") ?: "."
        return File(File(home, "Videos"), "Nanami Movies/Clips").also { it.mkdirs() }
    }
}

data class MoviesDesktopReleaseCheck(
    val available: Boolean,
    val tag: String,
    val version: String,
    val downloadUrl: String?,
    val expectedSha256: String?,
    val notes: String?
)

object MoviesDesktopUpdater {
    private const val REPO = "JmDemisana/maru-multiplatform-projects"
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    internal fun compareSemver(a: String, b: String): Int {
        fun parse(v: String): List<Long> {
            val clean = v.trim().removePrefix("v").removePrefix("V").substringBefore('+')
            val core = clean.substringBefore('-')
            val pre = clean.substringAfter('-', "")
            val nums = core.split('.').map { it.toLongOrNull() ?: 0L }
            val stableFlag = if (pre.isEmpty()) 1L else 0L
            val preNum = pre.split('.', '-', '_').lastOrNull()?.toLongOrNull() ?: 0L
            return listOf(
                nums.getOrElse(0) { 0L },
                nums.getOrElse(1) { 0L },
                nums.getOrElse(2) { 0L },
                stableFlag,
                preNum
            )
        }
        val pa = parse(a)
        val pb = parse(b)
        for (i in pa.indices) {
            val cmp = pa[i].compareTo(pb[i])
            if (cmp != 0) return cmp
        }
        return 0
    }

    suspend fun checkForUpdate(
        currentVersion: String,
        rotatorChannel: Boolean
    ): MoviesDesktopReleaseCheck = withContext(Dispatchers.IO) {
        val tag = if (rotatorChannel) "nanami-movies-desktop-rotator" else "nanami-movies-desktop-latest"
        val req = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/tags/$tag")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "NanamiMoviesDesktop/$currentVersion")
            .build()
        val body = client.newCall(req).readResponse { resp ->
            if (!resp.isSuccessful) error("Release check returned HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val json = JSONObject(body)
        val assets = json.optJSONArray("assets") ?: JSONArray()
        var exeUrl: String? = null
        var updateJsonUrl: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name", "")
            val url = a.optString("browser_download_url", "")
            if (name.endsWith("-setup.exe", ignoreCase = true) || name.endsWith(".exe", ignoreCase = true)) {
                exeUrl = url
            } else if (name.equals("update.json", ignoreCase = true)) {
                updateJsonUrl = url
            }
        }
        var remoteVersion = json.optString("name", "").substringAfter('(').substringBefore(')').trim()
        var expectedSha: String? = null
        if (!updateJsonUrl.isNullOrBlank()) {
            runCatching {
                val metaRaw = client.newCall(
                    Request.Builder().url(updateJsonUrl).header("User-Agent", "NanamiMoviesDesktop/$currentVersion").build()
                ).readResponse { if (it.isSuccessful) it.body?.string() else null }
                if (!metaRaw.isNullOrBlank()) {
                    val meta = JSONObject(metaRaw)
                    meta.optString("version", "").takeIf { it.isNotBlank() }?.let { remoteVersion = it }
                    meta.optString("sha256", "").takeIf { it.length == 64 }?.let { expectedSha = it.lowercase() }
                }
            }
        }
        val newer = if (rotatorChannel) {
            remoteVersion.isNotBlank() && remoteVersion != currentVersion
        } else {
            remoteVersion.isNotBlank() && compareSemver(remoteVersion, currentVersion) > 0
        }
        MoviesDesktopReleaseCheck(
            available = newer && !exeUrl.isNullOrBlank(),
            tag = tag,
            version = remoteVersion.ifBlank { tag },
            downloadUrl = exeUrl,
            expectedSha256 = expectedSha,
            notes = json.optString("body", "").takeIf { it.isNotBlank() }
        )
    }

    suspend fun downloadAndRunInstaller(
        downloadUrl: String,
        expectedSha256: String?,
        onProgress: (Int, String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "NanamiMoviesUpdate").also { it.mkdirs() }
        val installer = File(tempDir, "NanamiMovies-update-setup.exe")
        onProgress(5, "Downloading installer...")
        val req = Request.Builder().url(downloadUrl).header("User-Agent", "NanamiMoviesDesktop").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
            val body = resp.body ?: error("Empty installer body")
            val total = body.contentLength()
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            body.byteStream().use { input ->
                installer.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            val pct = ((downloaded * 90L) / total).toInt().coerceIn(5, 95)
                            onProgress(pct, "Downloading update ($pct%)...")
                        }
                    }
                }
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
                installer.delete()
                error("Installer SHA-256 verification failed.")
            }
        }
        onProgress(100, "Launching installer...")
        ProcessBuilder(installer.absolutePath, "/S").start()
        true
    }
}
