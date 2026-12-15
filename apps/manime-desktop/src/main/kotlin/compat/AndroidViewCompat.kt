package android.view

class Window {
    fun setSoftInputMode(mode: Int) {}
}

object WindowManager {
    object LayoutParams {
        const val SOFT_INPUT_ADJUST_RESIZE = 16
        const val SOFT_INPUT_ADJUST_NOTHING = 48
    }
}
