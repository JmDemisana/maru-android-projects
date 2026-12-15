package android.content

import android.content.pm.DesktopPackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.util.AtomicFile
import io.maru.movies.desktop.MoviesDesktopBuildInfo
import io.maru.movies.desktop.engine.MoviesDesktopPlatform
import io.maru.movies.desktop.engine.MoviesDesktopStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

interface SharedPreferences {
    val all: Map<String, *>
    fun getString(key: String, defValue: String?): String?
    fun getStringSet(key: String, defValues: Set<String>?): Set<String>?
    fun getInt(key: String, defValue: Int): Int
    fun getLong(key: String, defValue: Long): Long
    fun getFloat(key: String, defValue: Float): Float
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun contains(key: String): Boolean
    fun edit(): Editor
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)

    fun interface OnSharedPreferenceChangeListener {
        fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?)
    }

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putStringSet(key: String, values: Set<String>?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun commit(): Boolean
        fun apply()
    }
}

internal class DesktopJsonSharedPreferences(private val file: File) : SharedPreferences {
    private val ioLock = Any()
    private val map = LinkedHashMap<String, Any>()
    private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()

    init {
        loadLocked()
    }

    private fun loadLocked() = synchronized(ioLock) {
        if (!file.isFile) return@synchronized
        runCatching {
            val raw = AtomicFile(file).readFully().toString(Charsets.UTF_8)
            val root = JSONObject(raw)
            for (k in root.keys()) {
                val entry = root.optJSONObject(k) ?: continue
                val type = entry.optString("t", "")
                val value: Any? = when (type) {
                    "s" -> entry.optString("v", "")
                    "i" -> entry.optInt("v", 0)
                    "l" -> entry.optLong("v", 0L)
                    "f" -> entry.optDouble("v", 0.0).toFloat()
                    "b" -> entry.optBoolean("v", false)
                    "set" -> {
                        val arr = entry.optJSONArray("v") ?: JSONArray()
                        (0 until arr.length()).mapNotNull { arr.optString(it) }.toSet()
                    }
                    else -> null
                }
                if (value != null) map[k] = value
            }
        }
    }

    private fun persistLocked() {
        runCatching {
            val root = JSONObject()
            for ((k, v) in map) {
                val box = JSONObject()
                when (v) {
                    is String -> box.put("t", "s").put("v", v)
                    is Int -> box.put("t", "i").put("v", v)
                    is Long -> box.put("t", "l").put("v", v)
                    is Float -> box.put("t", "f").put("v", v.toDouble())
                    is Boolean -> box.put("t", "b").put("v", v)
                    is Set<*> -> box.put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                    else -> continue
                }
                root.put(k, box)
            }
            val af = AtomicFile(file)
            val out = af.startWrite()
            try {
                out.write(root.toString(2).toByteArray(Charsets.UTF_8))
                af.finishWrite(out)
            } catch (e: Exception) {
                af.failWrite(out)
            }
        }
    }

    override val all: Map<String, *>
        get() = synchronized(ioLock) { LinkedHashMap(map) }

    override fun getString(key: String, defValue: String?): String? =
        synchronized(ioLock) { map[key] as? String ?: defValue }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        synchronized(ioLock) { (map[key] as? Set<String>)?.toSet() ?: defValues }

    override fun getInt(key: String, defValue: Int): Int =
        synchronized(ioLock) { (map[key] as? Number)?.toInt() ?: defValue }

    override fun getLong(key: String, defValue: Long): Long =
        synchronized(ioLock) { (map[key] as? Number)?.toLong() ?: defValue }

    override fun getFloat(key: String, defValue: Float): Float =
        synchronized(ioLock) { (map[key] as? Number)?.toFloat() ?: defValue }

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        synchronized(ioLock) { (map[key] as? Boolean) ?: defValue }

    override fun contains(key: String): Boolean =
        synchronized(ioLock) { map.containsKey(key) }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners.add(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners.remove(listener)
    }

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private var clearAll = false
        private val pending = LinkedHashMap<String, Any?>()

        override fun putString(key: String, value: String?) = apply { pending[key] = value }
        override fun putStringSet(key: String, values: Set<String>?) = apply { pending[key] = values?.toSet() }
        override fun putInt(key: String, value: Int) = apply { pending[key] = value }
        override fun putLong(key: String, value: Long) = apply { pending[key] = value }
        override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
        override fun remove(key: String) = apply { pending[key] = null }
        override fun clear() = apply { clearAll = true }

        override fun commit(): Boolean {
            val changedKeys = mutableListOf<String>()
            synchronized(ioLock) {
                if (clearAll) {
                    changedKeys.addAll(map.keys)
                    map.clear()
                }
                for ((k, v) in pending) {
                    if (v == null) {
                        if (map.remove(k) != null) changedKeys += k
                    } else {
                        if (map[k] != v) changedKeys += k
                        map[k] = v
                    }
                }
                persistLocked()
            }
            for (k in changedKeys.distinct()) {
                for (l in listeners) {
                    runCatching { l.onSharedPreferenceChanged(this@DesktopJsonSharedPreferences, k) }
                }
            }
            return true
        }

        override fun apply() {
            commit()
        }
    }
}

class ContentResolver {
    fun getType(uri: Uri): String? {
        val file = resolveFile(uri) ?: return null
        val ext = file.extension.lowercase()
        return when (ext) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "jpg", "jpeg" -> "image/jpeg"
            else -> runCatching { Files.probeContentType(file.toPath()) }.getOrNull() ?: "application/octet-stream"
        }
    }

    fun openInputStream(uri: Uri): InputStream? {
        val file = resolveFile(uri) ?: return null
        return if (file.isFile) FileInputStream(file) else null
    }

    private fun resolveFile(uri: Uri): File? {
        val raw = uri.toString()
        return runCatching {
            if (raw.startsWith("file:", ignoreCase = true)) File(URI(raw))
            else File(raw)
        }.getOrNull()
    }
}

class Intent(
    val action: String? = null,
    val data: Uri? = null
) {
    fun addFlags(flags: Int): Intent = this

    companion object {
        const val ACTION_VIEW = "android.intent.action.VIEW"
        const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
    }
}

open class Context {
    val applicationContext: Context get() = this
    val packageName: String = "io.maru.nanamimovies"
    val filesDir: File get() = MoviesDesktopStore.appDataDir()
    val cacheDir: File get() = File(MoviesDesktopStore.appDataDir(), "cache").also { it.mkdirs() }
    val contentResolver: ContentResolver = ContentResolver()
    val packageManager: DesktopPackageManager = DesktopPackageManager(
        versionName = MoviesDesktopBuildInfo.VERSION_NAME,
        versionCode = MoviesDesktopBuildInfo.VERSION_CODE
    )

    fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return prefsRegistry.computeIfAbsent(safeName) {
            val prefsDir = File(filesDir, "prefs").also { it.mkdirs() }
            DesktopJsonSharedPreferences(File(prefsDir, "$safeName.json"))
        }
    }

    fun getExternalFilesDir(type: String?): File =
        if (type.isNullOrBlank()) MoviesDesktopStore.defaultDownloadsDir()
        else File(MoviesDesktopStore.defaultDownloadsDir(), type).also { it.mkdirs() }

    fun getSystemService(name: String): Any? = when (name) {
        CONNECTIVITY_SERVICE -> ConnectivityManager()
        else -> null
    }

    fun startActivity(intent: Intent) {
        val url = intent.data?.toString() ?: return
        if (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
            MoviesDesktopPlatform.openExternalUrl(url)
        }
    }

    companion object {
        const val MODE_PRIVATE = 0
        const val CONNECTIVITY_SERVICE = "connectivity"
        private val prefsRegistry = ConcurrentHashMap<String, DesktopJsonSharedPreferences>()
    }
}

open class ContextWrapper(val baseContext: Context) : Context()
