package android.util

import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class AtomicFile(val baseFile: File) {
    private val tmpFile = File(baseFile.parentFile, "${baseFile.name}.tmp")

    fun readFully(): ByteArray {
        if (!baseFile.isFile) throw FileNotFoundException(baseFile.absolutePath)
        return baseFile.readBytes()
    }

    fun startWrite(): FileOutputStream {
        baseFile.parentFile?.mkdirs()
        return FileOutputStream(tmpFile)
    }

    fun finishWrite(str: FileOutputStream?) {
        runCatching {
            str?.flush()
            str?.fd?.sync()
        }
        runCatching { str?.close() }
        if (tmpFile.isFile) {
            runCatching {
                Files.move(tmpFile.toPath(), baseFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.onFailure {
                Files.move(tmpFile.toPath(), baseFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    fun failWrite(str: FileOutputStream?) {
        runCatching { str?.close() }
        runCatching { tmpFile.delete() }
    }
}

object Log {
    fun d(tag: String, msg: String): Int = 0
    fun i(tag: String, msg: String): Int = 0
    fun w(tag: String, msg: String, tr: Throwable? = null): Int {
        System.err.println("W/$tag: $msg" + (tr?.let { " (${it.message})" } ?: ""))
        return 0
    }
    fun e(tag: String, msg: String, tr: Throwable? = null): Int {
        System.err.println("E/$tag: $msg" + (tr?.let { " (${it.message})" } ?: ""))
        return 0
    }
}

object Base64 {
    const val DEFAULT = 0
    const val NO_WRAP = 2
    const val URL_SAFE = 8

    fun encodeToString(input: ByteArray, flags: Int): String {
        val encoder = if ((flags and URL_SAFE) != 0) java.util.Base64.getUrlEncoder() else java.util.Base64.getEncoder()
        return encoder.encodeToString(input)
    }

    fun decode(str: String, flags: Int): ByteArray {
        val decoder = if ((flags and URL_SAFE) != 0) java.util.Base64.getUrlDecoder() else java.util.Base64.getDecoder()
        return decoder.decode(str.trim())
    }
}

open class LruCache<K : Any, V : Any>(private val maxSize: Int) {
    private val map = LinkedHashMap<K, V>(0, 0.75f, true)
    private var currentSize = 0

    protected open fun sizeOf(key: K, value: V): Int = 1

    operator fun get(key: K): V? = synchronized(this) { map[key] }

    fun put(key: K, value: V): V? {
        val previous: V?
        synchronized(this) {
            currentSize += sizeOf(key, value)
            previous = map.put(key, value)
            if (previous != null) currentSize -= sizeOf(key, previous)
            trimToSizeLocked(maxSize)
        }
        return previous
    }

    fun remove(key: K): V? = synchronized(this) {
        val previous = map.remove(key)
        if (previous != null) currentSize -= sizeOf(key, previous)
        previous
    }

    fun evictAll() = synchronized(this) {
        map.clear()
        currentSize = 0
    }

    private fun trimToSizeLocked(limit: Int) {
        while (currentSize > limit && map.isNotEmpty()) {
            val eldest = map.entries.iterator().next()
            map.remove(eldest.key)
            currentSize -= sizeOf(eldest.key, eldest.value)
        }
    }
}
