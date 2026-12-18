package com.grandsphere.papercut.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest

object FormCopy {
    fun fileFor(context: Context, key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }.take(32) + ".pdf"
        return File(AppFiles.formDir(context), name)
    }

    suspend fun ensure(context: Context, key: String, source: Uri): File {
        val dest = fileFor(context, key)
        if (dest.exists() && dest.length() > 0L) return dest
        val tmp = File(dest.parentFile, dest.name + ".part")
        val copied = copyAtomically(dest, tmp) {
            when (source.scheme) {
                "file" -> source.path?.let { File(it).inputStream() }
                else -> context.contentResolver.openInputStream(source)
            }
        }
        if (!copied) error("OPEN")
        return dest
    }
}
