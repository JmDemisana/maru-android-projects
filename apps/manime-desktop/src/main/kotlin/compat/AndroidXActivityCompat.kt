package androidx.activity.compose

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import io.maru.manime.desktop.engine.DesktopPlatform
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

class ManagedActivityResultLauncher<I, O>(
    private val launcher: (I) -> Unit
) {
    fun launch(input: I) = launcher(input)
}

@Suppress("UNCHECKED_CAST")
@Composable
fun <I, O> rememberLauncherForActivityResult(
    contract: ActivityResultContract<I, O>,
    onResult: (O) -> Unit
): ManagedActivityResultLauncher<I, O> {
    val latestOnResult by rememberUpdatedState(onResult)
    return remember(contract) {
        ManagedActivityResultLauncher { _ ->
            when (contract) {
                is ActivityResultContracts.RequestPermission -> {
                    (latestOnResult as (Boolean) -> Unit)(true)
                }
                is ActivityResultContracts.PickVisualMedia -> {
                    val file = DesktopPlatform.pickImageFile()
                    (latestOnResult as (Uri?) -> Unit)(file?.let { Uri.fromFile(it) })
                }
                is ActivityResultContracts.PickMultipleVisualMedia -> {
                    val file = DesktopPlatform.pickImageFile()
                    val list = if (file != null) listOf(Uri.fromFile(file)) else emptyList()
                    (latestOnResult as (List<Uri>) -> Unit)(list)
                }
                else -> {}
            }
        }
    }
}
