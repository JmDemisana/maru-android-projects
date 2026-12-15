package androidx.activity.compose

import androidx.compose.runtime.*
import java.util.concurrent.CopyOnWriteArrayList

object DesktopBackDispatcher {
    private class Entry(val onBack: () -> Unit)
    private val stack = CopyOnWriteArrayList<Entry>()
    private var dispatching = false

    internal fun register(onBack: () -> Unit): () -> Unit {
        val entry = Entry(onBack)
        stack.add(entry)
        return { stack.remove(entry) }
    }

    fun dispatchBack(): Boolean {
        if (dispatching) return false
        val top = stack.lastOrNull() ?: return false
        dispatching = true
        return try {
            top.onBack()
            true
        } finally {
            dispatching = false
        }
    }
}

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val currentOnBack by rememberUpdatedState(onBack)
    DisposableEffect(enabled) {
        if (!enabled) return@DisposableEffect onDispose {}
        val unregister = DesktopBackDispatcher.register { currentOnBack() }
        onDispose { unregister() }
    }
}
