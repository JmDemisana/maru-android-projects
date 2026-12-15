package android.os

object Build {
    object VERSION {
        const val SDK_INT: Int = 34
    }

    object VERSION_CODES {
        const val M = 23
        const val P = 28
        const val TIRAMISU = 33
    }
}

object SystemClock {
    fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000L
}
