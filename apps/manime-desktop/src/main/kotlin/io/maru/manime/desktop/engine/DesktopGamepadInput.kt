package io.maru.manime.desktop.engine

import com.sun.jna.Native
import com.sun.jna.Structure
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.atomic.AtomicBoolean

@Structure.FieldOrder("wButtons", "bLeftTrigger", "bRightTrigger", "sThumbLX", "sThumbLY", "sThumbRX", "sThumbRY")
open class XInputGamepad : Structure() {
    @JvmField var wButtons: Short = 0
    @JvmField var bLeftTrigger: Byte = 0
    @JvmField var bRightTrigger: Byte = 0
    @JvmField var sThumbLX: Short = 0
    @JvmField var sThumbLY: Short = 0
    @JvmField var sThumbRX: Short = 0
    @JvmField var sThumbRY: Short = 0
}

@Structure.FieldOrder("dwPacketNumber", "Gamepad")
open class XInputState : Structure() {
    @JvmField var dwPacketNumber: Int = 0
    @JvmField var Gamepad: XInputGamepad = XInputGamepad()
}

private interface XInputApi : StdCallLibrary {
    fun XInputGetState(dwUserIndex: Int, pState: XInputState): Int

    companion object {
        val INSTANCE: XInputApi? by lazy {
            listOf("xinput1_4", "xinput1_3", "xinput9_1_0").firstNotNullOfOrNull { dll ->
                runCatching { Native.load(dll, XInputApi::class.java) }.getOrNull()
            }
        }

        const val ERROR_SUCCESS = 0
        const val DPAD_UP = 0x0001
        const val DPAD_DOWN = 0x0002
        const val DPAD_LEFT = 0x0004
        const val DPAD_RIGHT = 0x0008
        const val START = 0x0010
        const val BACK = 0x0020
        const val LEFT_SHOULDER = 0x0100
        const val RIGHT_SHOULDER = 0x0200
        const val BUTTON_A = 0x1000
        const val BUTTON_B = 0x2000
        const val BUTTON_X = 0x4000
        const val BUTTON_Y = 0x8000
    }
}

enum class GamepadAction {
    UP, DOWN, LEFT, RIGHT,
    CONFIRM, BACK,
    PREV_TAB_OR_REWIND, NEXT_TAB_OR_FORWARD,
    PLAY_PAUSE, SKIP_INTRO,
    TOGGLE_DRAWER, TOGGLE_FULLSCREEN
}

/**
 * Pure-JNA Windows XInput poller supporting Xbox, 8BitDo, ROG Ally, Legion Go, and XInput-mapped
 * PlayStation/Switch controllers with low-CPU idle polling when no gamepad is connected.
 */
object DesktopGamepadInput {
    private val running = AtomicBoolean(false)
    @Volatile
    private var thread: Thread? = null

    fun start(onAction: (GamepadAction) -> Unit) {
        if (!System.getProperty("os.name").orEmpty().contains("win", ignoreCase = true)) return
        val api = XInputApi.INSTANCE ?: return
        if (!running.compareAndSet(false, true)) return

        thread = Thread({
            val state = XInputState()
            var prevButtons = 0
            var prevDir: GamepadAction? = null
            var nextRepeatAt = 0L
            var activeSlot = -1

            while (running.get()) {
                try {
                    var connected = false
                    if (activeSlot in 0..3 && api.XInputGetState(activeSlot, state) == XInputApi.ERROR_SUCCESS) {
                        connected = true
                    } else {
                        activeSlot = -1
                        for (i in 0..3) {
                            if (api.XInputGetState(i, state) == XInputApi.ERROR_SUCCESS) {
                                activeSlot = i
                                connected = true
                                break
                            }
                        }
                    }

                    if (!connected) {
                        prevButtons = 0
                        prevDir = null
                        Thread.sleep(600L)
                        continue
                    }

                    val buttons = state.Gamepad.wButtons.toInt() and 0xFFFF
                    val lx = state.Gamepad.sThumbLX.toInt()
                    val ly = state.Gamepad.sThumbLY.toInt()
                    val now = System.currentTimeMillis()
                    val deadzone = 14_000

                    val dir: GamepadAction? = when {
                        (buttons and XInputApi.DPAD_UP) != 0 || ly > deadzone -> GamepadAction.UP
                        (buttons and XInputApi.DPAD_DOWN) != 0 || ly < -deadzone -> GamepadAction.DOWN
                        (buttons and XInputApi.DPAD_LEFT) != 0 || lx < -deadzone -> GamepadAction.LEFT
                        (buttons and XInputApi.DPAD_RIGHT) != 0 || lx > deadzone -> GamepadAction.RIGHT
                        else -> null
                    }

                    if (dir != null) {
                        if (dir != prevDir) {
                            onAction(dir)
                            nextRepeatAt = now + 310L
                        } else if (now >= nextRepeatAt) {
                            onAction(dir)
                            nextRepeatAt = now + 115L
                        }
                    }
                    prevDir = dir

                    val newlyPressed = buttons and prevButtons.inv()
                    if ((newlyPressed and XInputApi.BUTTON_A) != 0) onAction(GamepadAction.CONFIRM)
                    if ((newlyPressed and XInputApi.BUTTON_B) != 0) onAction(GamepadAction.BACK)
                    if ((newlyPressed and XInputApi.BUTTON_X) != 0) onAction(GamepadAction.TOGGLE_DRAWER)
                    if ((newlyPressed and XInputApi.BUTTON_Y) != 0) onAction(GamepadAction.TOGGLE_FULLSCREEN)
                    if ((newlyPressed and XInputApi.LEFT_SHOULDER) != 0) onAction(GamepadAction.PREV_TAB_OR_REWIND)
                    if ((newlyPressed and XInputApi.RIGHT_SHOULDER) != 0) onAction(GamepadAction.NEXT_TAB_OR_FORWARD)
                    if ((newlyPressed and XInputApi.START) != 0) onAction(GamepadAction.PLAY_PAUSE)
                    if ((newlyPressed and XInputApi.BACK) != 0) onAction(GamepadAction.SKIP_INTRO)

                    prevButtons = buttons
                    Thread.sleep(24L)
                } catch (_: InterruptedException) {
                    break
                } catch (_: Throwable) {
                    runCatching { Thread.sleep(400L) }
                }
            }
            running.set(false)
        }, "NanamiXInputGamepad").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        runCatching { thread?.interrupt() }
        thread = null
    }
}
