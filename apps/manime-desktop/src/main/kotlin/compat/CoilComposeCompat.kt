package coil.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import coil.ImageLoader
import coil.request.ImageRequest
import coil3.compose.LocalPlatformContext
import coil3.request.crossfade
import java.io.File
import java.net.URI

private fun normalizeModel(raw: Any?): Any? {
    val unpacked = if (raw is ImageRequest) raw.data else raw
    if (unpacked is android.net.Uri) {
        val str = unpacked.toString()
        if (str.startsWith("file:", ignoreCase = true)) {
            return runCatching { File(URI(str)) }.getOrDefault(str)
        }
        return str
    }
    return unpacked
}

@Composable
fun AsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = DefaultAlpha,
    colorFilter: ColorFilter? = null,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality
) {
    val ctx = LocalPlatformContext.current
    val normalized = remember(model) { normalizeModel(model) }
    val req = remember(normalized, ctx) {
        coil3.request.ImageRequest.Builder(ctx)
            .data(normalized)
            .crossfade(true)
            .build()
    }
    coil3.compose.AsyncImage(
        model = req,
        contentDescription = contentDescription,
        modifier = modifier,
        alignment = alignment,
        contentScale = contentScale,
        alpha = alpha,
        colorFilter = colorFilter,
        filterQuality = filterQuality
    )
}

@Composable
fun AsyncImage(
    model: Any?,
    contentDescription: String?,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = DefaultAlpha,
    colorFilter: ColorFilter? = null,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality
) {
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        modifier = modifier,
        alignment = alignment,
        contentScale = contentScale,
        alpha = alpha,
        colorFilter = colorFilter,
        filterQuality = filterQuality
    )
}
