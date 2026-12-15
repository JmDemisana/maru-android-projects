package android.net

import java.io.File
import java.net.URI

class Uri private constructor(private val raw: String) {
    val scheme: String?
        get() = runCatching { URI(raw).scheme }.getOrNull()

    val path: String?
        get() = runCatching {
            if (raw.startsWith("file:", ignoreCase = true)) File(URI(raw)).absolutePath
            else URI(raw).path
        }.getOrNull()

    val lastPathSegment: String?
        get() = path?.substringAfterLast('/')?.substringAfterLast('\\')

    override fun toString(): String = raw

    override fun equals(other: Any?): Boolean = other is Uri && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()

    companion object {
        fun parse(uriString: String): Uri = Uri(uriString)
        fun fromFile(file: File): Uri = Uri(file.toURI().toString())
    }
}

class Network

class NetworkCapabilities(
    private val hasInternet: Boolean = true
) {
    fun hasCapability(cap: Int): Boolean = hasInternet

    companion object {
        const val NET_CAPABILITY_INTERNET = 12
        const val NET_CAPABILITY_VALIDATED = 16
        const val TRANSPORT_WIFI = 1
        const val TRANSPORT_CELLULAR = 0
        const val TRANSPORT_ETHERNET = 3
    }
}

class NetworkRequest private constructor() {
    class Builder {
        fun addCapability(cap: Int): Builder = this
        fun build(): NetworkRequest = NetworkRequest()
    }
}

class ConnectivityManager {
    val activeNetwork: Network? = Network()

    fun getNetworkCapabilities(network: Network?): NetworkCapabilities? =
        NetworkCapabilities(hasInternet = true)

    fun registerNetworkCallback(request: NetworkRequest, callback: NetworkCallback) {}
    fun unregisterNetworkCallback(callback: NetworkCallback) {}

    open class NetworkCallback {
        open fun onAvailable(network: Network) {}
        open fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {}
        open fun onLost(network: Network) {}
    }
}
