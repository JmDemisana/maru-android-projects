package androidx.core.content

import android.content.Context
import android.content.pm.PackageManager

object ContextCompat {
    fun checkSelfPermission(context: Context, permission: String): Int =
        PackageManager.PERMISSION_GRANTED
}
