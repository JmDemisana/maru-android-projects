package io.maru.movies.desktop.engine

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
import java.awt.Desktop
import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.nio.channels.FileLock
import java.util.concurrent.atomic.AtomicBoolean

data class MoviesDeviceVolumeState(
    val percent: Int,
    val muted: Boolean
)

private class MoviesComVTableObject(ptr: Pointer) : Unknown(ptr) {
    fun invokeInt(vtableIndex: Int, vararg args: Any?): Int {
        val full = Array<Any?>(args.size + 1) { i -> if (i == 0) pointer else args[i - 1] }
        return _invokeNativeInt(vtableIndex, full)
    }
}

private object MoviesWindowsMasterVolume {
    private val CLSID_MM_DEVICE_ENUMERATOR = Guid.CLSID("BCDE0395-E52F-467C-8E3D-C4579291692E")
    private val IID_IMM_DEVICE_ENUMERATOR = Guid.IID("A95664D2-9614-4F35-A746-DE8DB63617E6")
    private val IID_IAUDIO_ENDPOINT_VOLUME = Guid.IID("5CDF2C82-841E-4546-9722-0CF74078229A")
    private const val CLSCTX_ALL = 23

    private fun <T> withEndpointVolume(block: (MoviesComVTableObject) -> T): T? {
        val hrInit = runCatching { Ole32.INSTANCE.CoInitializeEx(Pointer.NULL, Ole32.COINIT_MULTITHREADED) }.getOrNull()
        val shouldUninit = hrInit != null && (hrInit.intValue() == 0 || hrInit.intValue() == 1)
        var enumerator: MoviesComVTableObject? = null
        var device: MoviesComVTableObject? = null
        var endpoint: MoviesComVTableObject? = null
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
            enumerator = MoviesComVTableObject(enumRef.value)

            val devRef = PointerByReference()
            if (enumerator.invokeInt(4, 0, 0, devRef) < 0 || devRef.value == null) return null
            device = MoviesComVTableObject(devRef.value)

            val epRef = PointerByReference()
            if (device.invokeInt(3, IID_IAUDIO_ENDPOINT_VOLUME, CLSCTX_ALL, Pointer.NULL, epRef) < 0 || epRef.value == null) return null
            endpoint = MoviesComVTableObject(epRef.value)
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

    fun read(): MoviesDeviceVolumeState? = withEndpointVolume { ep ->
        val lvl = FloatByReference()
        val muted = IntByReference()
        if (ep.invokeInt(9, lvl) < 0) return@withEndpointVolume null
        ep.invokeInt(15, muted)
        MoviesDeviceVolumeState(
            percent = kotlin.math.round(lvl.value * 100f).toInt().coerceIn(0, 100),
            muted = muted.value != 0
        )
    }

    fun step(deltaPercent: Int): MoviesDeviceVolumeState? = withEndpointVolume { ep ->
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
        MoviesDeviceVolumeState(percent = nextPct, muted = nextMuted)
    }

    fun setPercent(percent: Int): MoviesDeviceVolumeState? = withEndpointVolume { ep ->
        val clamped = percent.coerceIn(0, 100)
        ep.invokeInt(7, clamped / 100f, Pointer.NULL)
        val muted = clamped == 0
        ep.invokeInt(14, if (muted) 1 else 0, Pointer.NULL)
        MoviesDeviceVolumeState(percent = clamped, muted = muted)
    }

    fun toggleMute(): MoviesDeviceVolumeState? = withEndpointVolume { ep ->
        val lvl = FloatByReference()
        val muted = IntByReference()
        if (ep.invokeInt(9, lvl) < 0) return@withEndpointVolume null
        ep.invokeInt(15, muted)
        val nextMuted = muted.value == 0
        ep.invokeInt(14, if (nextMuted) 1 else 0, Pointer.NULL)
        MoviesDeviceVolumeState(
            percent = kotlin.math.round(lvl.value * 100f).toInt().coerceIn(0, 100),
            muted = nextMuted
        )
    }
}

private interface MoviesWin32VolumeUser32 : StdCallLibrary {
    fun keybd_event(bVk: Byte, bScan: Byte, dwFlags: Int, dwExtraInfo: Pointer?)

    companion object {
        val INSTANCE: MoviesWin32VolumeUser32? by lazy {
            runCatching { Native.load("user32", MoviesWin32VolumeUser32::class.java) }.getOrNull()
        }
        const val VK_VOLUME_DOWN: Byte = 0xAE.toByte()
        const val VK_VOLUME_UP: Byte = 0xAF.toByte()
        const val KEYEVENTF_KEYUP: Int = 0x0002
    }
}

object MoviesDesktopPlatform {
    private var instanceLock: FileLock? = null
    private var lockFile: RandomAccessFile? = null

    private val mediaKeyHookRunning = AtomicBoolean(false)
    @Volatile private var mediaKeyHookHandle: WinUser.HHOOK? = null
    @Volatile private var mediaKeyCallbackRef: WinUser.LowLevelKeyboardProc? = null
    @Volatile private var mediaKeyThreadId: Int = 0
    @Volatile private var onPlayPauseMediaKey: (() -> Unit)? = null
    @Volatile private var onNextMediaKey: (() -> Unit)? = null
    @Volatile private var onPrevMediaKey: (() -> Unit)? = null
    @Volatile private var isPlayerSessionActive: () -> Boolean = { false }

    fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().contains("win", ignoreCase = true)

    fun acquireSingleInstanceLock(): Boolean = runCatching {
        val file = File(MoviesDesktopStore.appDataDir(), ".instance.lock")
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

    fun releaseSingleInstanceLock() {
        runCatching { instanceLock?.release() }
        runCatching { lockFile?.close() }
        instanceLock = null
        lockFile = null
    }

    fun stepSystemVolume(up: Boolean, stepPercent: Int = 4): MoviesDeviceVolumeState? {
        if (!isWindows()) return null
        val updated = MoviesWindowsMasterVolume.step(if (up) stepPercent else -stepPercent)
        if (updated != null) return updated
        runCatching {
            val user32 = MoviesWin32VolumeUser32.INSTANCE ?: return null
            val vk = if (up) MoviesWin32VolumeUser32.VK_VOLUME_UP else MoviesWin32VolumeUser32.VK_VOLUME_DOWN
            user32.keybd_event(vk, 0, 0, null)
            user32.keybd_event(vk, 0, MoviesWin32VolumeUser32.KEYEVENTF_KEYUP, null)
        }
        return MoviesWindowsMasterVolume.read()
    }

    fun setSystemVolumePercent(percent: Int): MoviesDeviceVolumeState? =
        if (isWindows()) MoviesWindowsMasterVolume.setPercent(percent) else null

    fun toggleSystemMute(): MoviesDeviceVolumeState? =
        if (isWindows()) MoviesWindowsMasterVolume.toggleMute() else null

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
                            0xB3 -> {
                                onPlayPauseMediaKey?.invoke()
                                return@LowLevelKeyboardProc WinDef.LRESULT(1)
                            }
                            0xB0 -> {
                                onNextMediaKey?.invoke()
                                return@LowLevelKeyboardProc WinDef.LRESULT(1)
                            }
                            0xB1 -> {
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
        }, "NanamiMoviesMediaKeys").apply {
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
}
