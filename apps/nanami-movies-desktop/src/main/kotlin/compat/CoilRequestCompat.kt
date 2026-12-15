package coil.request

import android.content.Context

class ImageRequest private constructor(
    val data: Any?,
    val crossfadeEnabled: Boolean,
    val headers: Map<String, String>
) {
    class Builder(private val context: Context) {
        private var data: Any? = null
        private var crossfadeEnabled: Boolean = true
        private val headers = LinkedHashMap<String, String>()

        fun data(data: Any?): Builder = apply { this.data = data }
        fun addHeader(name: String, value: String): Builder = apply { headers[name] = value }
        fun crossfade(enable: Boolean): Builder = apply { this.crossfadeEnabled = enable }
        fun crossfade(durationMillis: Int): Builder = apply { this.crossfadeEnabled = durationMillis > 0 }
        fun build(): ImageRequest = ImageRequest(data, crossfadeEnabled, headers.toMap())
    }
}
