package android.content.pm

object PackageManager {
    const val PERMISSION_GRANTED = 0
    const val PERMISSION_DENIED = -1
    const val GET_SIGNING_CERTIFICATES = 0x08000000
    const val GET_SIGNATURES = 0x00000040
    const val FEATURE_LEANBACK = "android.software.leanback"
}

class PackageInfo(
    val versionName: String? = null,
    val longVersionCode: Long = 1L
)

class DesktopPackageManager(
    private val versionName: String,
    private val versionCode: Long
) {
    fun getPackageInfo(packageName: String, flags: Int): PackageInfo =
        PackageInfo(versionName = versionName, longVersionCode = versionCode)

    fun hasSystemFeature(name: String): Boolean = false
}
