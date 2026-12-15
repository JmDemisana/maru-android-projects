package io.maru.manime.desktop.engine

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.StdCallLibrary
import com.sun.net.httpserver.HttpServer
import io.maru.manime.AniListClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.channels.FileLock
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JFileChooser

private interface Win32VolumeUser32 : StdCallLibrary {
    fun keybd_event(bVk: Byte, bScan: Byte, dwFlags: Int, dwExtraInfo: Pointer?)

    companion object {
        val INSTANCE: Win32VolumeUser32? by lazy {
            runCatching { Native.load("user32", Win32VolumeUser32::class.java) }.getOrNull()
        }
        const val VK_VOLUME_DOWN: Byte = 0xAE.toByte()
        const val VK_VOLUME_UP: Byte = 0xAF.toByte()
        const val KEYEVENTF_KEYUP: Int = 0x0002
    }
}

object DesktopPlatform {
    private var instanceLock: FileLock? = null
    private var lockFile: RandomAccessFile? = null

    @Volatile
    private var activeOAuthServer: HttpServer? = null

    private val mediaKeyHookRunning = AtomicBoolean(false)
    @Volatile
    private var mediaKeyHookHandle: WinUser.HHOOK? = null
    @Volatile
    private var mediaKeyCallbackRef: WinUser.LowLevelKeyboardProc? = null
    @Volatile
    private var mediaKeyThreadId: Int = 0
    @Volatile
    private var onPlayPauseMediaKey: (() -> Unit)? = null
    @Volatile
    private var onNextMediaKey: (() -> Unit)? = null
    @Volatile
    private var onPrevMediaKey: (() -> Unit)? = null
    @Volatile
    private var isPlayerSessionActive: () -> Boolean = { false }

    private val uploadClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().contains("win", ignoreCase = true)

    fun acquireSingleInstanceLock(): Boolean {
        return runCatching {
            val file = File(DesktopStore.appDataDir(), ".instance.lock")
            val raf = RandomAccessFile(file, "rw")
            val lock = raf.channel.tryLock()
            if (lock == null) {
                raf.close()
                false
            } else {
                lockFile = raf
                instanceLock = lock
                true
            }
        }.getOrDefault(true)
    }

    fun releaseSingleInstanceLock() {
        runCatching { instanceLock?.release() }
        runCatching { lockFile?.close() }
        instanceLock = null
        lockFile = null
    }

    /**
     * Triggers the real Windows hardware master volume rocker (+ / -) for the desktop
     * phone-simulated sidebar dock.
     */
    fun stepSystemVolume(up: Boolean) {
        if (!isWindows()) return
        runCatching {
            val user32 = Win32VolumeUser32.INSTANCE ?: return
            val vk = if (up) Win32VolumeUser32.VK_VOLUME_UP else Win32VolumeUser32.VK_VOLUME_DOWN
            user32.keybd_event(vk, 0, 0, null)
            user32.keybd_event(vk, 0, Win32VolumeUser32.KEYEVENTF_KEYUP, null)
        }
    }

    /**
     * Installs a lightweight Windows WH_KEYBOARD_LL media-key listener so Bluetooth earbuds &
     * keyboard Play/Pause/Next/Prev work whenever Nanami Anime has an active video session.
     */
    fun startMediaKeyListener(
        isActive: () -> Boolean,
        onPlayPause: () -> Unit,
        onNext: () -> Unit,
        onPrev: () -> Unit
    ) {
        isPlayerSessionActive = isActive
        onPlayPauseMediaKey = onPlayPause
        onNextMediaKey = onNext
        onPrevMediaKey = onPrev
        if (!isWindows() || !mediaKeyHookRunning.compareAndSet(false, true)) return

        Thread({
            try {
                mediaKeyThreadId = Kernel32.INSTANCE.GetCurrentThreadId()
                val callback = WinUser.LowLevelKeyboardProc { nCode, wParam, info ->
                    val isKeyDown = wParam.toInt() == WinUser.WM_KEYDOWN || wParam.toInt() == WinUser.WM_SYSKEYDOWN
                    if (nCode >= 0 && isKeyDown && info != null && isPlayerSessionActive()) {
                        when (info.vkCode) {
                            0xB3 -> { // VK_MEDIA_PLAY_PAUSE
                                onPlayPauseMediaKey?.invoke()
                                return@LowLevelKeyboardProc WinDef.LRESULT(1)
                            }
                            0xB0 -> { // VK_MEDIA_NEXT_TRACK
                                onNextMediaKey?.invoke()
                                return@LowLevelKeyboardProc WinDef.LRESULT(1)
                            }
                            0xB1 -> { // VK_MEDIA_PREV_TRACK
                                onPrevMediaKey?.invoke()
                                return@LowLevelKeyboardProc WinDef.LRESULT(1)
                            }
                        }
                    }
                    val infoPtr = info?.pointer?.let { Pointer.nativeValue(it) } ?: 0L
                    User32.INSTANCE.CallNextHookEx(mediaKeyHookHandle, nCode, wParam, WinDef.LPARAM(infoPtr))
                }
                mediaKeyCallbackRef = callback
                val hMod = Kernel32.INSTANCE.GetModuleHandle(null)
                mediaKeyHookHandle = User32.INSTANCE.SetWindowsHookEx(WinUser.WH_KEYBOARD_LL, callback, hMod, 0)
                val msg = WinUser.MSG()
                while (mediaKeyHookRunning.get() && User32.INSTANCE.GetMessage(msg, null, 0, 0) > 0) {
                    User32.INSTANCE.TranslateMessage(msg)
                    User32.INSTANCE.DispatchMessage(msg)
                }
            } catch (_: Throwable) {
            } finally {
                mediaKeyHookHandle?.let { runCatching { User32.INSTANCE.UnhookWindowsHookEx(it) } }
                mediaKeyHookHandle = null
                mediaKeyHookRunning.set(false)
            }
        }, "NanamiMediaKeys").apply {
            isDaemon = true
            start()
        }
    }

    fun stopMediaKeyListener() {
        mediaKeyHookRunning.set(false)
        val tid = mediaKeyThreadId
        if (tid != 0 && isWindows()) {
            runCatching {
                User32.INSTANCE.PostThreadMessage(tid, WinUser.WM_QUIT, WinDef.WPARAM(0), WinDef.LPARAM(0))
            }
        }
    }

    fun openExternalUrl(url: String) {
        if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return
        runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI(url))
            } else if (isWindows()) {
                ProcessBuilder("cmd", "/c", "start", "", url).start()
            }
        }
    }

    fun revealInExplorer(file: File) {
        runCatching {
            if (isWindows()) {
                if (file.isFile) {
                    ProcessBuilder("explorer.exe", "/select,${file.absolutePath}").start()
                } else {
                    ProcessBuilder("explorer.exe", file.absolutePath).start()
                }
            } else if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(if (file.isDirectory) file else file.parentFile)
            }
        }
    }

    fun pickFolder(initialDir: File): File? {
        return runCatching {
            val chooser = JFileChooser(initialDir).apply {
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                dialogTitle = "Select Downloads Folder"
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
        }.getOrNull()
    }

    fun pickImageFile(): File? {
        return runCatching {
            val dlg = FileDialog(null as Frame?, "Choose Image to Upload", FileDialog.LOAD).apply {
                setFilenameFilter { _, name ->
                    val low = name.lowercase()
                    low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".gif") || low.endsWith(".webp")
                }
                isVisible = true
            }
            val dir = dlg.directory
            val file = dlg.file
            if (dir != null && file != null) File(dir, file) else null
        }.getOrNull()
    }

    suspend fun uploadImageToCatbox(file: File): String = withContext(Dispatchers.IO) {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("reqtype", "fileupload")
            .addFormDataPart(
                "fileToUpload",
                file.name,
                file.asRequestBody("application/octet-stream".toMediaTypeOrNull())
            )
            .build()
        val req = Request.Builder()
            .url("https://catbox.moe/user/api.php")
            .post(body)
            .build()
        uploadClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string()?.trim().orEmpty()
            if (!resp.isSuccessful || !text.startsWith("https://")) {
                error(text.ifBlank { "Image upload failed (HTTP ${resp.code})" })
            }
            text
        }
    }

    fun cancelAniListOAuth() {
        runCatching { activeOAuthServer?.stop(0) }
        activeOAuthServer = null
    }

    /**
     * Starts a local 127.0.0.1 callback server, opens AniList OAuth in the default browser
     * using maruchan.pages.dev/anilist-integration desktop state handoff, and exchanges the code.
     */
    suspend fun signInWithAniListBrowser(): String = withContext(Dispatchers.IO) {
        cancelAniListOAuth()
        val nonceBytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val nonce = nonceBytes.joinToString("") { "%02x".format(it) }
        val deferred = CompletableDeferred<String>()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val expectedState = "desktop_${port}_$nonce"
        activeOAuthServer = server
        server.executor = Executors.newSingleThreadExecutor()
        server.createContext("/oauth-callback") { ex ->
            val params = parseQueryParams(ex.requestURI.rawQuery.orEmpty())
            val code = params["code"].orEmpty()
            val state = params["state"].orEmpty()
            val err = params["error"].orEmpty()
            val html = if (err.isBlank() && code.isNotBlank() && state == expectedState) {
                "<html><body style='background:#08090c;color:#f7f8fc;font-family:sans-serif;text-align:center;padding:60px'>" +
                    "<h2 style='color:#f47521'>Signed in to Nanami Anime!</h2><p>You can close this browser tab and return to the app.</p></body></html>"
            } else {
                "<html><body style='background:#08090c;color:#f7f8fc;font-family:sans-serif;text-align:center;padding:60px'>" +
                    "<h2 style='color:#e74c3c'>Sign-in could not be verified</h2><p>Return to Nanami Anime and try again.</p></body></html>"
            }
            val bytes = html.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }

            when {
                err.isNotBlank() -> deferred.completeExceptionally(IllegalStateException(err))
                code.isBlank() || state != expectedState ->
                    deferred.completeExceptionally(IllegalStateException("OAuth state verification failed"))
                else -> deferred.complete(code)
            }
        }
        server.start()

        val redirectEncoded = URLEncoder.encode(AniListClient.REDIRECT_URI, "UTF-8")
        val authorizeUrl = "https://anilist.co/api/v2/oauth/authorize" +
            "?client_id=${AniListClient.MASTER_CLIENT_ID}" +
            "&redirect_uri=$redirectEncoded" +
            "&response_type=code&state=$expectedState"
        openExternalUrl(authorizeUrl)

        try {
            val code = deferred.await()
            val token = AniListClient.exchangeAuthCode(code)
                ?: error("Could not exchange AniList authorization code.")
            token
        } catch (e: CancellationException) {
            throw e
        } finally {
            cancelAniListOAuth()
        }
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
            val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            k to v
        }.toMap()
    }
}
