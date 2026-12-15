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
