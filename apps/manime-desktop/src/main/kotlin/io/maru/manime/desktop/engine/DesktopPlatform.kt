package io.maru.manime.desktop.engine

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.FloatByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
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

data class DeviceVolumeState(
    val percent: Int,
    val muted: Boolean
)

private class ComVTableObject(ptr: Pointer) : Unknown(ptr) {
    fun invokeInt(vtableIndex: Int, vararg args: Any?): Int {
        val full = Array<Any?>(args.size + 1) { i -> if (i == 0) pointer else args[i - 1] }
        return _invokeNativeInt(vtableIndex, full)
    }
}

private object WindowsMasterVolume {
    private val CLSID_MM_DEVICE_ENUMERATOR = Guid.CLSID("BCDE0395-E52F-467C-8E3D-C4579291692E")
    private val IID_IMM_DEVICE_ENUMERATOR = Guid.IID("A95664D2-9614-4F35-A746-DE8DB63617E6")
    private val IID_IAUDIO_ENDPOINT_VOLUME = Guid.IID("5CDF2C82-841E-4546-9722-0CF74078229A")
    private const val CLSCTX_ALL = 23

    private fun <T> withEndpointVolume(block: (ComVTableObject) -> T): T? {
        val hrInit = runCatching { Ole32.INSTANCE.CoInitializeEx(Pointer.NULL, Ole32.COINIT_MULTITHREADED) }.getOrNull()
        val shouldUninit = hrInit != null && (hrInit.intValue() == 0 || hrInit.intValue() == 1)
        var enumerator: ComVTableObject? = null
        var device: ComVTableObject? = null
        var endpoint: ComVTableObject? = null
        return try {
            val enumRef = PointerByReference()
            val hrEnum = Ole32.INSTANCE.CoCreateInstance(
                CLSID_MM_DEVICE_ENUMERATOR,
                Pointer.NULL,
                CLSCTX_ALL,
                IID_IMM_DEVICE_ENUMERATOR,
                enumRef
            )
            if (hrEnum.intValue() < 0 || enumRef.value == null) return null
            enumerator = ComVTableObject(enumRef.value)

            val devRef = PointerByReference()
            // IMMDeviceEnumerator::GetDefaultAudioEndpoint (vtable 4): eRender=0, eConsole=0
            if (enumerator.invokeInt(4, 0, 0, devRef) < 0 || devRef.value == null) return null
            device = ComVTableObject(devRef.value)

            val epRef = PointerByReference()
            // IMMDevice::Activate (vtable 3)
            if (device.invokeInt(3, IID_IAUDIO_ENDPOINT_VOLUME, CLSCTX_ALL, Pointer.NULL, epRef) < 0 || epRef.value == null) return null
            endpoint = ComVTableObject(epRef.value)
            block(endpoint)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { endpoint?.Release() }
            runCatching { device?.Release() }
            runCatching { enumerator?.Release() }
            if (shouldUninit) runCatching { Ole32.INSTANCE.CoUninitialize() }
        }
    }

    fun read(): DeviceVolumeState? = withEndpointVolume { ep ->
        val lvl = FloatByReference()
        val muted = IntByReference()
        if (ep.invokeInt(9, lvl) < 0) return@withEndpointVolume null
        ep.invokeInt(15, muted)
        DeviceVolumeState(
            percent = (lvl.value * 100f).let { kotlin.math.round(it).toInt() }.coerceIn(0, 100),
            muted = muted.value != 0
        )
    }

    fun step(deltaPercent: Int): DeviceVolumeState? = withEndpointVolume { ep ->
        val lvl = FloatByReference()
        val muted = IntByReference()
        if (ep.invokeInt(9, lvl) < 0) return@withEndpointVolume null
        ep.invokeInt(15, muted)
        val curPct = kotlin.math.round(lvl.value * 100f).toInt().coerceIn(0, 100)
        val nextPct = (curPct + deltaPercent).coerceIn(0, 100)
        ep.invokeInt(7, nextPct / 100f, Pointer.NULL)
        var nextMuted = muted.value != 0
        if (deltaPercent > 0 && nextMuted) {
            ep.invokeInt(14, 0, Pointer.NULL)
            nextMuted = false
        }
        DeviceVolumeState(percent = nextPct, muted = nextMuted)
    }

    fun setPercent(percent: Int): DeviceVolumeState? = withEndpointVolume { ep ->
        val clamped = percent.coerceIn(0, 100)
        ep.invokeInt(7, clamped / 100f, Pointer.NULL)
        val muted = clamped == 0
        ep.invokeInt(14, if (muted) 1 else 0, Pointer.NULL)
        DeviceVolumeState(percent = clamped, muted = muted)
    }

    fun toggleMute(): DeviceVolumeState? = withEndpointVolume { ep ->
        val lvl = FloatByReference()
        val muted = IntByReference()
        if (ep.invokeInt(9, lvl) < 0) return@withEndpointVolume null
        ep.invokeInt(15, muted)
        val nextMuted = muted.value == 0
        ep.invokeInt(14, if (nextMuted) 1 else 0, Pointer.NULL)
        DeviceVolumeState(
            percent = kotlin.math.round(lvl.value * 100f).toInt().coerceIn(0, 100),
            muted = nextMuted
        )
    }
}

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
     * Reads or adjusts the real Windows device master volume via CoreAudio (IAudioEndpointVolume),
     * falling back to VK_VOLUME_UP/DOWN media key events if CoreAudio is unavailable.
     */
    fun getDeviceVolume(): DeviceVolumeState? =
        if (isWindows()) WindowsMasterVolume.read() else null

    fun stepSystemVolume(up: Boolean, stepPercent: Int = 4): DeviceVolumeState? {
        if (!isWindows()) return null
        val updated = WindowsMasterVolume.step(if (up) stepPercent else -stepPercent)
        if (updated != null) return updated
        runCatching {
            val user32 = Win32VolumeUser32.INSTANCE ?: return null
            val vk = if (up) Win32VolumeUser32.VK_VOLUME_UP else Win32VolumeUser32.VK_VOLUME_DOWN
            user32.keybd_event(vk, 0, 0, null)
            user32.keybd_event(vk, 0, Win32VolumeUser32.KEYEVENTF_KEYUP, null)
        }
        return WindowsMasterVolume.read()
    }

    fun setSystemVolumePercent(percent: Int): DeviceVolumeState? =
        if (isWindows()) WindowsMasterVolume.setPercent(percent) else null

    fun toggleSystemMute(): DeviceVolumeState? =
        if (isWindows()) WindowsMasterVolume.toggleMute() else null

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
