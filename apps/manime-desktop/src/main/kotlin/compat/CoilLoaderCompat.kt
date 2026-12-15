package coil

import android.content.Context
import coil.decode.Decoder

class ComponentRegistry {
    class Builder {
        fun add(factory: Decoder.Factory): Builder = this
    }
}

class ImageLoader private constructor() {
    class Builder(private val context: Context) {
        fun components(block: ComponentRegistry.Builder.() -> Unit): Builder = this
        fun crossfade(enable: Boolean): Builder = this
        fun crossfade(durationMillis: Int): Builder = this
        fun build(): ImageLoader = ImageLoader()
    }
}
