package com.grandsphere.papercut.data

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class StoredSignature(
    val id: String,
    val name: String,
    val file: File,
)

class SignatureStore(context: Context) {
    private val dir = AppFiles.signaturesDir(context)
    private val index = File(dir, "index.json")

    fun list(): List<StoredSignature> {
        val arr = read()
        val out = ArrayList<StoredSignature>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            if (id.isBlank()) continue
            val file = File(dir, "$id.png")
            if (!file.exists()) continue
            out += StoredSignature(id, obj.optString("name").ifBlank { "Signature" }, file)
        }
        return out
    }

    fun create(name: String, bitmap: Bitmap): StoredSignature {
        val id = UUID.randomUUID().toString()
        val file = File(dir, "$id.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val arr = read()
        arr.put(JSONObject().put("id", id).put("name", name.ifBlank { "Signature" }))
        write(arr)
        return StoredSignature(id, name.ifBlank { "Signature" }, file)
    }

    fun replace(id: String, name: String, bitmap: Bitmap?) {
        val arr = read()
        var found = false
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("id") != id) continue
            obj.put("name", name.ifBlank { "Signature" })
            found = true
            break
        }
        if (!found) return
        if (bitmap != null) {
            File(dir, "$id.png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        write(arr)
    }

    fun rename(id: String, name: String) {
        replace(id, name, null)
    }

    fun nextName(): String {
        val used = list().map { it.name }.toSet()
        var n = 1
        while ("Signature $n" in used) n++
        return "Signature $n"
    }

    fun reorder(ids: List<String>) {
        val byId = list().associateBy { it.id }
        val arr = JSONArray()
        ids.forEach { id ->
            val item = byId[id] ?: return@forEach
            arr.put(JSONObject().put("id", item.id).put("name", item.name))
        }
        byId.values.forEach { item ->
            if (item.id !in ids) {
                arr.put(JSONObject().put("id", item.id).put("name", item.name))
            }
        }
        write(arr)
    }

    fun delete(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val drop = ids.toSet()
        val arr = read()
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            if (id in drop) {
                File(dir, "$id.png").delete()
            } else {
                next.put(obj)
            }
        }
        write(next)
    }

    private fun read(): JSONArray {
        if (!index.exists()) return JSONArray()
        return runCatching { JSONArray(index.readText()) }.getOrDefault(JSONArray())
    }

    private fun write(arr: JSONArray) {
        index.writeText(arr.toString())
    }
}
