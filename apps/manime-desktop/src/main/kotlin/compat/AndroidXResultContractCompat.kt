package androidx.activity.result.contract

import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest

abstract class ActivityResultContract<I, O>

object ActivityResultContracts {
    class RequestPermission : ActivityResultContract<String, Boolean>()

    class PickVisualMedia : ActivityResultContract<PickVisualMediaRequest, Uri?>() {
        sealed interface VisualMediaType
        data object ImageOnly : VisualMediaType
        data object ImageAndVideo : VisualMediaType
    }

    class PickMultipleVisualMedia(val maxItems: Int = 4) : ActivityResultContract<PickVisualMediaRequest, List<Uri>>()
}
