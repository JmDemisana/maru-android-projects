package android.widget

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

object DesktopToastBus {
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    fun emit(message: String) {
        if (message.isNotBlank()) _messages.tryEmit(message)
    }
}

class Toast private constructor(private val text: CharSequence) {
    fun show() {
        DesktopToastBus.emit(text.toString())
    }

    fun cancel() {}

    companion object {
        const val LENGTH_SHORT = 0
        const val LENGTH_LONG = 1

        fun makeText(context: Context?, text: CharSequence, duration: Int): Toast = Toast(text)
    }
}
